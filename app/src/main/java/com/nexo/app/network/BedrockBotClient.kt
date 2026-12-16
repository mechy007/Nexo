package com.nexo.app.network

import android.util.Log
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxTokens
import net.raphimc.minecraftauth.extra.realms.model.RealmsJoinInformation
import java.security.KeyPair
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Result of a bot connection attempt.
 */
sealed class BotConnectionResult {
    data class Connected(val sessionId: String) : BotConnectionResult()
    data class Disconnected(val reason: String?) : BotConnectionResult()
    data class Failed(val exception: Throwable, val retryable: Boolean) : BotConnectionResult()
}

/** A single BedrockBotClient session (one connection to one server/world). */
data class BotSession(
    val id: String,
    val type: BotType,
    val target: String, // "host:port" (RakNet/LAN), friend xuid (NetherNet), or realms world id
    val state: BotState = BotState.Idle,
    val startedAtMs: Long = System.currentTimeMillis()
)

enum class BotState { Idle, Connecting, Connected, Disconnecting, Failed }

enum class BotType { RakNet, NetherNet, Realms }

/**
 * Adapter over Cloudburst bedrock-connection + netty-transport-raknet /
 * netty-transport-nethernet.
 */
interface BedrockTransport {
    /** Connect and return [BotConnectionResult.Connected] on success or [BotConnectionResult.Failed]. */
    suspend fun connect(connectInfo: ConnectInfo): BotConnectionResult
    suspend fun disconnect()
    fun isConnected(): Boolean
    /** Send a raw Bedrock packet (already codec-encoded bytes). */
    suspend fun sendPacket(packet: ByteArray)
    /** Register a callback for inbound codec-encoded packet bytes. */
    fun onPacketReceived(callback: (ByteArray) -> Unit)
    /** Register a callback for disconnection events. */
    fun onDisconnected(callback: (String?) -> Unit)
}

data class ConnectInfo(
    val type: BotType,
    val host: String,
    val port: Int,
    val accessToken: String? = null,    // Xbox Live token (NetherNet/Realms)
    val friendXuid: String? = null,     // target friend (NetherNet)
    val realmsWorldId: Long? = null,    // target world (Realms)
    val mctoken: String? = null,        // Minecraft session "MCToken ..." (NetherNet signaling auth)
    val certificateChain: String? = null, // Mojang JWT + identity JWT (RakNet LoginPacket auth payload)
    val multiplayerToken: String? = null, // Modern TokenPayload JWT (RakNet LoginPacket auth payload)
    // ---- Friend-world join parameters (MPSD + XUID selection + nonce) ----
    val networkId: String? = null,          // NetherNet ID (uint64 as string) from SupportedConnections
    val peerId: String? = null,             // PmsgId (UUID) for JSON-RPC, or NetherNet ID for legacy
    val signallingProtocol: String? = null, // "jsonrpc" | "legacy"
    val connectionType: Int? = null,        // 7 = JSON-RPC, 3 = legacy
    val worldNonce: String? = null,         // World join nonce from properties.custom.nonces[xuid]
    // ---- Bedrock protocol version + authenticated session key pair ----
    /** Bedrock protocol version (matched to a [BedrockCodecRegistry] codec). Defaults to 975 / 1.26.20. */
    val protocolVersion: Int = BedrockCodecRegistry.DEFAULT_PROTOCOL_VERSION,
    /**
     * [BedrockAuthManager.sessionKeyPair] bound to the authenticated session. Used to sign the
     * LoginPacket clientJwt (ES384) and to derive the ECDH encryption key. When null, the
     * transport generates a throwaway keypair (offline / self-signed login only).
     */
    val sessionKeyPair: KeyPair? = null,
)

/**
 * Real transport factory wired to RakNet (Dedicated Server & LAN) and NetherNet
 * (Xbox Live friend worlds & NetherNet Realms/LAN) implementations.
 *
 * RakNet is available immediately; NetherNet uses the libdatachannel-java-android
 * custom Netty channel. Select per [ConnectInfo.type].
 */
object BedrockTransportFactory {
    fun create(type: BotType): BedrockTransport = when (type) {
        BotType.RakNet -> RakNetBedrockTransport()
        BotType.NetherNet -> NetherNetBedrockTransport()
        BotType.Realms -> NetherNetBedrockTransport() // Realms worlds join via NetherNet signaling
    }
}

/**
 * BedrockBotClient: manages multiple concurrent connections to Bedrock servers /
 * friend worlds / Realms worlds.
 *
 * Each session owns its own [BedrockTransport] (created by [transportFactory]),
 * so bots run concurrently and disconnecting one session does not affect the
 * others. Session state is reported through [sessions].
 *
 * Exposes clean packet/event callbacks and packet sending for Task #5 (world
 * state + AI brain): set [onPacket] / [onDisconnected] to handle inbound events,
 * and call [sendPacket] to send to a session.
 *
 * All session state is guarded by a [Mutex] so concurrent connect/disconnect
 * from multiple coroutines is safe.
 */
class BedrockBotClient(
    private val config: AppConfig,
    private val transportFactory: (BotType) -> BedrockTransport = BedrockTransportFactory::create,
) {

    private val stateLock = Any()

    private val sessions = mutableMapOf<String, BotSession>()
    private val transports = mutableMapOf<String, BedrockTransport>()
    private val jobs = mutableMapOf<String, Job>()

    /** Emits the current session list whenever sessions connect/disconnect/fail. */
    private val _sessionsFlow = MutableStateFlow(emptyList<BotSession>())
    /** All known sessions and their current state, as a StateFlow for UI observation. */
    val sessionsFlow: StateFlow<List<BotSession>> = _sessionsFlow.asStateFlow()

    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor)

    /** All known sessions and their current state. */
    fun getSessions(): List<BotSession> = synchronized(stateLock) { sessions.values.toList() }

    /** Transport for a session, if any. */
    fun transportFor(sessionId: String): BedrockTransport? = synchronized(stateLock) { transports[sessionId] }

    /** Callback for inbound packet bytes (codec-encoded), keyed by session id. */
    val onPacket = mutableMapOf<String, (ByteArray) -> Unit>()

    /** Callback for session disconnection, keyed by session id. */
    val onDisconnected = mutableMapOf<String, (String?) -> Unit>()

    /** Callback for successful session connection, keyed by session id. */
    val onConnected = mutableMapOf<String, () -> Unit>()

    /**
     * Connect to a RakNet dedicated server (host:port) or a discovered LAN server.
     *
     * @param sessionKeyPair the authenticated [BedrockAuthManager.sessionKeyPair] (optional); used
     *        to sign the LoginPacket clientJwt and derive the ECDH key.
     * @param protocolVersion the Bedrock protocol version to negotiate (resolved via
     *        [BedrockCodecRegistry]); defaults to 975 / 1.26.20.
     */
    fun connectRakNet(
        sessionId: String,
        host: String,
        port: Int,
        sessionKeyPair: KeyPair? = null,
        protocolVersion: Int = BedrockCodecRegistry.DEFAULT_PROTOCOL_VERSION,
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                startSession(sessionId, BotType.RakNet, "$host:$port") {
                    connect(ConnectInfo(
                        type = BotType.RakNet, host = host, port = port,
                        sessionKeyPair = sessionKeyPair, protocolVersion = protocolVersion,
                    ))
                }
            }
        }
    }

    /**
     * Connect to an Xbox Live friend world via NetherNet WebRTC signaling.
     *
     * Reads the resolved connection route (networkId, peerId, signallingProtocol,
     * connectionType) and world nonce from [friend.route] when available, falling
     * back to the friend's own fields. The Bedrock protocol version is taken from
     * [FriendWorldRoute.targetProtocol] (resolved via [BedrockCodecRegistry]).
     *
     * @param sessionKeyPair the authenticated [BedrockAuthManager.sessionKeyPair] (optional).
     */
    fun connectNetherNet(
        sessionId: String,
        friend: FriendSession,
        tokens: XboxTokens,
        sessionKeyPair: KeyPair? = null,
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val route = friend.route
                startSession(sessionId, BotType.NetherNet, friend.xuid ?: friend.gamertag ?: friend.joinInfo) {
                    connect(ConnectInfo(
                        type = BotType.NetherNet,
                        host = "", port = 0,
                        accessToken = tokens.xboxLiveToken ?: tokens.accessToken,
                        friendXuid = friend.xuid,
                        mctoken = tokens.mctoken,
                        multiplayerToken = tokens.multiplayerToken,
                        networkId = route?.networkId ?: friend.joinInfo.takeIf { it.isNotBlank() },
                        peerId = route?.peerId,
                        signallingProtocol = route?.signallingProtocol,
                        connectionType = route?.connectionType,
                        worldNonce = friend.worldNonce,
                        // Match whatever protocol the friend session advertised; fall back to the
                        // default codec when the advertised version isn't supported.
                        protocolVersion = if (route?.targetProtocol != null && BedrockCodecRegistry.isSupported(route.targetProtocol)) {
                            route.targetProtocol
                        } else {
                            BedrockCodecRegistry.DEFAULT_PROTOCOL_VERSION
                        },
                        sessionKeyPair = sessionKeyPair,
                    ))
                }
            }
        }
    }

    /**
     * Connect to a Minecraft Realms world.
     *
     * Resolves the world's join information (via [AuthManager.joinRealmsWorld] / the caller-supplied
     * [address] and [networkProtocol]) and dispatches to the correct transport:
     *   - `DEFAULT` / null -> [address] is parsed as `host:port` and joined via [RakNetBedrockTransport].
     *   - `NETHERNET` -> joined via [NetherNetBedrockTransport] legacy signaling using [address] as the network ID.
     *   - `NETHERNET_JSONRPC` -> joined via [NetherNetBedrockTransport] JSON-RPC signaling using [address]
     *     (the host PmsgId) as the peer player ID.
     *
     * @param address the realm's join address (`host:port` for DEFAULT, network ID for NETHERNET,
     *        or host PmsgId for NETHERNET_JSONRPC).
     * @param networkProtocol one of [RealmsJoinInformation.PROTOCOL_DEFAULT / _NETHERNET / _NETHERNET_JSONRPC].
     * @param sessionKeyPair the authenticated [BedrockAuthManager.sessionKeyPair] (optional).
     */
    fun connectRealms(
        sessionId: String,
        world: RealmsWorld,
        tokens: XboxTokens,
        address: String? = null,
        networkProtocol: String? = null,
        sessionKeyPair: KeyPair? = null,
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val route = when (networkProtocol) {
                    null, RealmsJoinInformation.PROTOCOL_DEFAULT -> {
                        // DEFAULT: Java and Bedrock realms; address is "host:port" for RakNet.
                        val (host, port) = parseHostPort(address)
                        RealmsRoute(BotType.RakNet, host, port, null, null, null)
                    }
                    RealmsJoinInformation.PROTOCOL_NETHERNET -> {
                        RealmsRoute(BotType.NetherNet, "", 0, address, null, null)
                    }
                    RealmsJoinInformation.PROTOCOL_NETHERNET_JSONRPC -> {
                        RealmsRoute(BotType.NetherNet, "", 0, null, address, "jsonrpc")
                    }
                    else -> throw IllegalArgumentException("Unsupported Realms network protocol: $networkProtocol")
                }
                startSession(sessionId, route.type, world.worldId.toString()) {
                    connect(ConnectInfo(
                        type = route.type,
                        host = route.host, port = route.port,
                        accessToken = tokens.xboxLiveToken ?: tokens.accessToken,
                        realmsWorldId = world.worldId,
                        mctoken = tokens.mctoken,
                        multiplayerToken = tokens.multiplayerToken,
                        networkId = route.networkId,
                        peerId = route.peerId,
                        signallingProtocol = route.signallingProtocol,
                        sessionKeyPair = sessionKeyPair,
                        protocolVersion = BedrockCodecRegistry.DEFAULT_PROTOCOL_VERSION,
                    ))
                }
            }
        }
    }

    private data class RealmsRoute(
        val type: BotType,
        val host: String,
        val port: Int,
        val networkId: String?,
        val peerId: String?,
        val signallingProtocol: String?,
    )

    /** Split "host:port" into (host, port), defaulting the port to 19132 when absent. */
    private fun parseHostPort(address: String?): Pair<String, Int> {
        val host = address?.substringBeforeLast(':') ?: address ?: ""
        val port = address?.substringAfterLast(':')?.toIntOrNull() ?: 19132
        return host to port
    }

    /**
     * Send a codec-encoded Bedrock packet to a connected session.
     */
    suspend fun sendPacket(sessionId: String, packet: ByteArray) = withContext(Dispatchers.IO) {
        synchronized(stateLock) { transports[sessionId] }?.let { it.sendPacket(packet) }
    }

    private suspend fun startSession(
        sessionId: String,
        type: BotType,
        target: String,
        connectBlock: suspend BedrockTransport.() -> BotConnectionResult
    ) {
        // Tear down any existing session under the lock, snapshot old job + transport.
        val (oldJob, oldTransport) = synchronized(stateLock) {
            jobs.remove(sessionId) to transports.remove(sessionId)
        }
        // Stop the old session outside the lock: cancellation + network disconnect suspend.
        oldJob?.cancelAndJoin()
        oldTransport?.disconnect()

        val t = transportFactory(type)
        synchronized(stateLock) {
            sessions.remove(sessionId)
            onPacket.remove(sessionId)
            onDisconnected.remove(sessionId)

            val session = BotSession(sessionId, type, target, BotState.Connecting)
            sessions[sessionId] = session
            refreshSessionsFlowLocked()
            transports[sessionId] = t

            // Capture the callback under the lock, invoke it outside the lock.
            t.onPacketReceived { bytes ->
                val cb = synchronized(stateLock) { onPacket[sessionId] }
                cb?.invoke(bytes)
            }
            // Remove session state under the lock, then invoke the callback outside it.
            t.onDisconnected { reason ->
                scope.launch {
                    synchronized(stateLock) {
                        sessions.remove(sessionId)
                        transports.remove(sessionId)
                        jobs.remove(sessionId)
                        refreshSessionsFlowLocked()
                    }
                    synchronized(stateLock) { onDisconnected[sessionId] }?.invoke(reason)
                }
            }
        }

        val job = scope.launch {
            try {
                val result = t.connectBlock()
                when (result) {
                    is BotConnectionResult.Connected -> {
                        synchronized(stateLock) {
                            sessions[sessionId]?.let { sessions[sessionId] = it.copy(state = BotState.Connected) }
                            refreshSessionsFlowLocked()
                        }
                        synchronized(stateLock) { onConnected[sessionId] }?.invoke()
                    }
                    is BotConnectionResult.Failed -> {
                        Log.e("Nexo", "BedrockBotClient session $sessionId failed: ${result.exception.message}")
                        // Clean up on failure so brain/session bookkeeping doesn't stay stale.
                        synchronized(stateLock) {
                            sessions.remove(sessionId)
                            transports.remove(sessionId)
                            jobs.remove(sessionId)
                            refreshSessionsFlowLocked()
                        }
                        synchronized(stateLock) { onDisconnected[sessionId] }?.invoke(result.exception.message ?: "connection failed")
                    }
                    is BotConnectionResult.Disconnected -> {
                        synchronized(stateLock) {
                            sessions[sessionId]?.let { sessions[sessionId] = it.copy(state = BotState.Disconnecting) }
                            refreshSessionsFlowLocked()
                        }
                        synchronized(stateLock) { onDisconnected[sessionId] }?.invoke("disconnected")
                    }
                }
            } catch (e: Exception) {
                Log.e("Nexo", "BedrockBotClient session $sessionId crashed", e)
                synchronized(stateLock) {
                    sessions.remove(sessionId)
                    transports.remove(sessionId)
                    jobs.remove(sessionId)
                    refreshSessionsFlowLocked()
                }
                synchronized(stateLock) { onDisconnected[sessionId] }?.invoke(e.message)
            }
        }
        synchronized(stateLock) { jobs[sessionId] = job }
    }

    private fun refreshSessionsFlowLocked() {
        _sessionsFlow.value = sessions.values.toList()
    }

    /** Disconnect one session (its own transport only — other bots keep running). */
    suspend fun disconnect(sessionId: String) = withContext(Dispatchers.IO) {
        stopSessionLocked(sessionId)
    }

    /** Disconnect all sessions and release every transport. */
    suspend fun disconnectAll() = withContext(Dispatchers.IO) {
        val ids = synchronized(stateLock) { sessions.keys.toList() }
        ids.forEach { stopSessionLocked(it) }
    }

    private suspend fun stopSessionLocked(sessionId: String) {
        val job = synchronized(stateLock) { jobs.remove(sessionId) }
        job?.cancelAndJoin()
        val transport = synchronized(stateLock) { transports.remove(sessionId) }
        transport?.disconnect()
        synchronized(stateLock) {
            sessions.remove(sessionId)
            onPacket.remove(sessionId)
            onDisconnected.remove(sessionId)
            refreshSessionsFlowLocked()
        }
    }

    companion object {
        /** Shared client instance used by both the UI controller and BotForegroundService. */
        val Instance: BedrockBotClient = BedrockBotClient(AppConfig())

        /** Global coroutine exception handler so a single bot failure never kills the service. */
        val handler = CoroutineExceptionHandler { _, exception ->
            Log.e("Nexo", "BedrockBotClient coroutine failure", exception)
        }
    }
}
