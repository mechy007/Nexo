package com.nexo.app.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import android.util.Log
import com.nexo.app.ai.AiBrainConfig
import com.nexo.app.ai.AiBrainConfigStore
import com.nexo.app.ai.BotBrainRunner
import com.nexo.app.auth.AuthManager
import com.nexo.app.auth.AuthResult
import com.nexo.app.auth.TokenStorage
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.bot.CodecSelfTest
import com.nexo.app.bot.CodecSelfTest.CodecDiagnosticReport
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxLoginInfo
import com.nexo.app.model.XboxTokens
import com.nexo.app.network.BedrockBotClient
import com.nexo.app.network.FriendWorldDiscovery
import com.nexo.app.network.LanDiscovery
import com.nexo.app.network.MpsdAdapter
import com.nexo.app.model.MpsdJoinResult
import com.nexo.app.network.NetherNetSignalingAdapter
import com.nexo.app.network.OkHttpMpsdAdapter
import com.nexo.app.network.OkHttpNetherNetSignaling
import com.nexo.app.runtime.NexoRuntime
import com.nexo.app.runtime.WsBridgeState
import com.nexo.app.service.BotForegroundService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.UUID

private val TAG = "Nexo.Controller"

/** Top-level exception handler so async failures in controller-launched coroutines
 *  are logged instead of crashing the process. */
private val controllerExceptionHandler = CoroutineExceptionHandler { _, exception ->
    Log.e(TAG, "NexoController coroutine failure", exception)
}

/**
 * Holds the app's managers and exposes UI-friendly StateFlows.
 *
 * The Activity owns a single [NexoController] for the lifetime of the process
 * (retained via NexoApplication across configuration changes).
 * ...
 */
class NexoController(private val context: Context) : CoroutineScope {

    override val coroutineContext = Dispatchers.IO + SupervisorJob() + controllerExceptionHandler

    // ---- Managers (shared via NexoRuntime) ----
    val config = AppConfig()
    val tokenStorage = TokenStorage(context.applicationContext)
    val authManager = AuthManager(context, config, tokenStorage)
    val botClient: BedrockBotClient by lazy { NexoRuntime.botClient }
    val worldState: BotWorldStateStore by lazy { NexoRuntime.worldState }
    val aiConfigStore = AiBrainConfigStore(context.applicationContext)
    val brainRunner: BotBrainRunner by lazy { NexoRuntime.brainRunner }
    val okHttpClient = OkHttpClient()
    val lanDiscovery = LanDiscovery(context, config)
    val mpsdAdapter: MpsdAdapter = OkHttpMpsdAdapter(okHttpClient, config)
    val signalingAdapter: NetherNetSignalingAdapter = OkHttpNetherNetSignaling(okHttpClient, config)
    val friendDiscovery = FriendWorldDiscovery(context, config, mpsdAdapter, signalingAdapter)

    // ---- UI state ----
    val tokensState = MutableStateFlow<XboxTokens?>(null)
    val loginInfoState = MutableStateFlow<XboxLoginInfo?>(null)
    private val _sessionsState = MutableStateFlow<List<com.nexo.app.network.BotSession>>(emptyList())
    val sessionsState: StateFlow<List<com.nexo.app.network.BotSession>> = _sessionsState
    val lanServersState = MutableStateFlow<List<com.nexo.app.model.LanServerInfo>>(emptyList())
    val isLanScanningState = MutableStateFlow(false)
    /** Active LAN scan job, so a new scan can cancel the previous one. */
    private var lanScanJob: Job? = null
    /** Serializes start/stop so concurrent scans cannot overwrite each other's job or socket. */
    private val lanScanMutex = Mutex()
    val friendSessionsState = MutableStateFlow<List<FriendSession>>(emptyList())
    val realmsWorldsState = MutableStateFlow<List<RealmsWorld>>(emptyList())
    val aiConfigState = MutableStateFlow(AiBrainConfig())
    val wsBridgeState = NexoRuntime.wsBridgeState
    val selectedBotIdState = MutableStateFlow<String?>(null)
    private val sessionToBotId = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Returns the [botId] associated with a [sessionId], falling back to [sessionId]. */
    fun botIdForSession(sessionId: String): String = sessionToBotId[sessionId] ?: sessionId

    /** Whether a friend world join is currently in progress (loading indicator). */
    val isJoiningFriendState = MutableStateFlow(false)

    /** Whether the friends list is currently being loaded (loading indicator). */
    val isLoadingFriendsState = MutableStateFlow(false)

    /** Last friend join status message (null = none). */
    val friendJoinStatusState = MutableStateFlow<String?>(null)

    /** Last codec self-test report (null = not yet run). */
    val codecDiagnosticState = MutableStateFlow<CodecDiagnosticReport?>(null)

    /** Current Xbox login phase (signed_out / signing_in / awaiting_code / signed_in / failed). */
    val loginPhase: StateFlow<com.nexo.app.model.XboxLoginPhase> = authManager.loginPhase

    /** Last classified login error (safe message only — never tokens). */
    val loginError: StateFlow<com.nexo.app.model.XboxLoginError?> = authManager.loginError

    /** Whether an Xbox Live session is currently authenticated. */
    val isLoggedIn: StateFlow<Boolean> = tokensState
        .map { it != null }
        .stateIn(this, SharingStarted.WhileSubscribed(5000), false)

    /** Current Xbox login phase (signed_out / signing_in / awaiting_code / signed_in / failed). */
    val loginPhaseState: StateFlow<com.nexo.app.model.XboxLoginPhase> = authManager.loginPhase

    /** Last classified login error (safe message only — never tokens). */
    val loginErrorState: StateFlow<com.nexo.app.model.XboxLoginError?> = authManager.loginError

    init {
        NexoRuntime.init(context.applicationContext)
        // Wire the auth manager into the brain runner so the gate can derive
        // authenticated state from real tokens (fail-closed when null).
        brainRunner.authManager = authManager
        launch {
            authManager.initialize()
            val loaded = tokenStorage.loadTokens()
            tokensState.value = loaded
            refreshSessions()
        }
        // Mirror the shared client's sessionsFlow into the UI state so the
        // UI stays in sync whenever sessions connect/disconnect/fail.
        launch {
            botClient.sessionsFlow.collect { sessions ->
                _sessionsState.value = sessions
            }
        }
    }

    /** Refresh the sessions snapshot from the shared bot client. */
    fun refreshSessions() = launch {
        _sessionsState.value = botClient.getSessions()
    }

    /** Start the device-code login flow. Emits [XboxLoginInfo] for the UI to show. */
    fun beginLogin() = launch {
        try {
            val result = authManager.beginLogin()
            if (result is AuthResult.InProgress) {
                loginInfoState.value = result.loginInfo
            } else if (result is AuthResult.Failure) {
                Log.e(TAG, "Login failed", result.exception)
            }
        } catch (e: Exception) {
            Log.e(TAG, "beginLogin crashed", e)
        }
    }

    /** Complete device-code login with the user code. */
    fun completeLogin(deviceCode: String) = launch {
        try {
            val result = authManager.completeLogin(deviceCode)
            if (result is AuthResult.Success) {
                tokensState.value = result.tokens
                loginInfoState.value = null
            } else if (result is AuthResult.Failure) {
                Log.e(TAG, "completeLogin failed", result.exception)
            }
        } catch (e: Exception) {
            Log.e(TAG, "completeLogin crashed", e)
        }
    }

    /** Sign out. */
    fun signOut() = launch {
        authManager.signOut()
        tokensState.value = null
        loginInfoState.value = null
    }

    /** Refresh tokens and update state. */
    fun ensureValidTokens() = launch {
        val refreshed = authManager.ensureValidTokens()
        refreshed?.let { tokensState.value = it }
    }

    /** Start scanning for LAN Bedrock servers. Emits discoveries until [stopLanScan]. */
    fun startLanScan() = launch {
        lanScanMutex.lock()
        try {
            // Cancel and fully await any previous scan so its finally block cannot clobber
            // the new job's lanScanJob reference or close the replacement scan's socket.
            lanScanJob?.cancel()
            lanScanJob?.join()
            lanScanJob = null
            lanDiscovery.stop() // ensure a clean socket/lock state before a new scan
            lanServersState.value = emptyList()
            isLanScanningState.value = true
            lanScanJob = launch {
                try {
                    lanDiscovery.startScanning()
                        .catch { e ->
                            Log.e(TAG, "LAN scan failed", e)
                            emitAll(emptyFlow())
                        }
                        .collect { info ->
                            val current = lanServersState.value
                            val exists = current.any { it.address == info.address && it.port == info.port }
                            lanServersState.value = if (exists) {
                                // Upsert by address + port: replace the stale entry with the latest.
                                current.map { if (it.address == info.address && it.port == info.port) info else it }
                            } else {
                                current + info
                            }
                        }
                } catch (e: Exception) {
                    Log.e(TAG, "startLanScan crashed", e)
                } finally {
                    isLanScanningState.value = false
                    lanScanJob = null
                }
            }
        } finally {
            lanScanMutex.unlock()
        }
    }

    fun stopLanScan() = launch {
        lanScanMutex.lock()
        try {
            lanScanJob?.cancel()
            lanScanJob?.join()
            lanScanJob = null
            lanDiscovery.stop()
            isLanScanningState.value = false
        } finally {
            lanScanMutex.unlock()
        }
    }

    /** Load Xbox Live friends via MPSD. */
    fun loadFriends() = launch {
        try {
            val tokens = tokensState.value ?: return@launch
            friendSessionsState.value = friendDiscovery.discoverFriends(tokens)
        } catch (e: Exception) {
            Log.e(TAG, "loadFriends failed", e)
        }
    }

    /** Load Realms worlds. */
    fun loadRealms() = launch {
        try {
            val result = authManager.listRealms()
            if (result is AuthResult.RealmsList) {
                realmsWorldsState.value = result.worlds
            }
        } catch (e: Exception) {
            Log.e(TAG, "loadRealms failed", e)
        }
    }

    /** Load joinable friend sessions (MPSD activity handles + route selection). */
    fun loadJoinableSessions() = launch {
        isLoadingFriendsState.value = true
        try {
            val tokens = tokensState.value ?: return@launch
            friendSessionsState.value = friendDiscovery.discoverJoinableSessions(tokens)
        } catch (e: Exception) {
            Log.e(TAG, "loadJoinableSessions failed", e)
        } finally {
            isLoadingFriendsState.value = false
        }
    }

    /** Run the offline codec self-test on Dispatchers.Default and publish the report. */
    fun runCodecSelfTest() = launch {
        withContext(Dispatchers.Default) {
            val report = CodecSelfTest.run()
            codecDiagnosticState.value = report
        }
    }

    /**
     * Send direct manual input to a running bot's executor.
     * Delegates to [BotBrainRunner.executorFor] on [Dispatchers.IO].
     */
    fun sendManualInput(
        botId: String,
        strafe: Float,
        forward: Float,
        yawDelta: Float = 0f,
        pitchDelta: Float = 0f,
        jump: Boolean = false,
        sprint: Boolean = false,
        sneak: Boolean = false,
    ) = launch {
        withContext(Dispatchers.IO) {
            brainRunner.executorFor(botId)?.applyManualInput(
                strafe = strafe,
                forward = forward,
                yawDelta = yawDelta,
                pitchDelta = pitchDelta,
                jump = jump,
                sprint = sprint,
                sneak = sneak,
            )
        }
    }

    /** Release manual control for a bot, clearing the override so autonomous actions may resume. */
    fun releaseManualControl(botId: String) = launch {
        withContext(Dispatchers.IO) {
            brainRunner.executorFor(botId)?.releaseManualControl()
        }
    }

    /**
     * Join a friend world and, on success, start a NetherNet bot for it.
     * Runs the MPSD join on [Dispatchers.IO] and publishes status to [friendJoinStatusState].
     */
    fun joinAndStartFriendWorld(botId: String, friend: FriendSession) = launch {
        isJoiningFriendState.value = true
        friendJoinStatusState.value = null
        try {
            val result = withContext(Dispatchers.IO) { joinFriendWorld(friend) }
            if (result == null) {
                friendJoinStatusState.value = "No joinable session for ${friend.gamertag}"
                return@launch
            }
            val route = friend.route
            if (route == null) {
                friendJoinStatusState.value = "No connection route for ${friend.gamertag}"
                return@launch
            }
            startNetherNetBot(
                botId = botId,
                friend = friend.withNonce(result.nonce ?: ""),
            )
            friendJoinStatusState.value = "Joined ${friend.gamertag}'s world"
        } catch (e: Exception) {
            friendJoinStatusState.value = "Join failed: ${e.message}"
        } finally {
            isJoiningFriendState.value = false
        }
    }

    /**
     * Join a friend world: MPSD session PUT + world nonce polling, then return
     * the join result. The caller can pass the result to [startNetherNetBot].
     */
    suspend fun joinFriendWorld(friend: FriendSession): MpsdJoinResult? {
        val tokens = tokensState.value ?: return null
        val connectionId = java.lang.Long.toString(System.currentTimeMillis())
        val subscriptionId = UUID.randomUUID().toString().uppercase()
        return friendDiscovery.joinFriendWorld(tokens, friend, connectionId, subscriptionId)
    }

    /** Start a RakNet bot session (dedicated server / LAN). */
    fun startRakNetBot(botId: String, host: String, port: Int) = launch {
        val tokens = tokensState.value
        val sessionId = "bot_${botClient.getSessions().size}"
        sessionToBotId[sessionId] = botId
        ContextCompat.startForegroundService(
            context,
            intentForBot(sessionId, botId, "raknet", host = host, port = port, tokens = tokens)
        )
        selectedBotIdState.value = botId
    }

    /** Start a NetherNet bot session (Xbox Live friend world). */
    fun startNetherNetBot(botId: String, friend: FriendSession) = launch {
        val tokens = tokensState.value ?: return@launch
        val sessionId = "bot_${botClient.getSessions().size}"
        sessionToBotId[sessionId] = botId
        val route = friend.route
        ContextCompat.startForegroundService(
            context,
            intentForBot(
                sessionId, botId, "nethernet",
                friendXuid = friend.xuid,
                tokens = tokens,
                networkId = route?.networkId,
                peerId = route?.peerId,
                signallingProtocol = route?.signallingProtocol,
                connectionType = route?.connectionType,
                worldNonce = friend.worldNonce,
            )
        )
        selectedBotIdState.value = botId
    }

    /** Start a Realms bot session. Resolves the realm's join information (address +
     *  networkProtocol) so [BotForegroundService] can dispatch to the correct transport. */
    fun startRealmsBot(botId: String, world: RealmsWorld) = launch {
        val tokens = tokensState.value ?: return@launch
        val sessionId = "bot_${botClient.getSessions().size}"
        sessionToBotId[sessionId] = botId
        // Resolve join info for the selected world (one joinWorld call, not N+1).
        val joinInfo = withContext(Dispatchers.IO) { authManager.joinRealmsWorld(world.worldId) }
        if (joinInfo == null) {
            Log.w(TAG, "Could not resolve Realms join info for world ${world.worldId}; not starting bot")
            sessionToBotId.remove(sessionId)
            return@launch
        }
        ContextCompat.startForegroundService(
            context,
            intentForBot(
                sessionId, botId, "realms",
                realmsWorldId = world.worldId,
                realmsAddress = joinInfo.address,
                realmsNetworkProtocol = joinInfo.networkProtocol,
                tokens = tokens,
            )
        )
        selectedBotIdState.value = botId
    }

    /** Stop a bot session by session id. */
    fun stopBot(sessionId: String) = launch {
        sessionToBotId.remove(sessionId)
        // Use startService (not startForegroundService) for stop commands — the
        // service should already be running if there is an active session. Guard
        // against IllegalStateException on backgrounded apps where the service
        // may no longer be running.
        try {
            context.startService(
                Intent(context, BotForegroundService::class.java).apply {
                    action = "com.nexo.app.action.STOP_BOT"
                    putExtra("sessionId", sessionId)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "stopBot startService failed for $sessionId", e)
        }
        selectedBotIdState.value = null
    }

    /** Toggle the local WebSocket bridge. */
    fun toggleWsBridge(enabled: Boolean) = launch {
        try {
            val current = wsBridgeState.value
            if (enabled && !current.enabled) {
                NexoRuntime.startWsBridge(current.port)
            } else if (!enabled && current.enabled) {
                NexoRuntime.stopWsBridge()
            }
        } catch (e: Exception) {
            Log.e(TAG, "toggleWsBridge failed", e)
        }
    }

    fun setWsPort(port: Int) = launch {
        try {
            NexoRuntime.setWsPort(port)
        } catch (e: Exception) {
            Log.e(TAG, "setWsPort failed", e)
        }
    }

    /** Save AI brain config for the selected bot. */
    fun saveAiConfig(botId: String, config: AiBrainConfig) = launch {
        aiConfigStore.saveConfig(botId, config)
        if (selectedBotIdState.value == botId) {
            aiConfigState.value = config
        }
    }

    /** Load AI brain config for a bot. */
    fun loadAiConfig(botId: String) = launch {
        aiConfigState.value = aiConfigStore.loadConfig(botId)
    }

    // ------------------------------------------------------------------
    // Safety / emergency stop (wired to BotBrainRunner)
    // ------------------------------------------------------------------

    /** Emergency-stop a single bot (fail-closed: all autonomous actions denied). */
    fun emergencyStop(botId: String) = launch {
        brainRunner.emergencyStop(botId)
    }

    /** Emergency-stop every running bot. */
    fun emergencyStopAll() = launch {
        brainRunner.emergencyStopAll()
    }

    /** Clear emergency stop for a single bot, allowing autonomous actions to resume. */
    fun clearEmergencyStop(botId: String) = launch {
        brainRunner.clearEmergencyStop(botId)
    }

    /** Confirm a pending consequential action for a bot. */
    fun confirmPendingAction(botId: String) = launch {
        brainRunner.confirmPendingAction(botId)
    }

    /** Reject a pending consequential action for a bot. */
    fun rejectPendingAction(botId: String) = launch {
        brainRunner.rejectPendingAction(botId)
    }

    private fun intentForBot(
        sessionId: String,
        botId: String,
        botType: String,
        host: String = "",
        port: Int = 0,
        friendXuid: String? = null,
        tokens: XboxTokens? = null,
        realmsWorldId: Long = -1L,
        realmsAddress: String? = null,
        realmsNetworkProtocol: String? = null,
        networkId: String? = null,
        peerId: String? = null,
        signallingProtocol: String? = null,
        connectionType: Int? = null,
        worldNonce: String? = null,
    ): Intent = Intent(context, BotForegroundService::class.java).apply {
        action = "com.nexo.app.action.START_BOT"
        putExtra("sessionId", sessionId)
        putExtra("botId", botId)
        putExtra("botType", botType)
        putExtra("host", host)
        putExtra("port", port)
        putExtra("friendXuid", friendXuid)
        putExtra("accessToken", tokens?.accessToken)
        putExtra("mctoken", tokens?.mctoken)
        putExtra("multiplayerToken", tokens?.multiplayerToken)
        putExtra("xboxLiveToken", tokens?.xboxLiveToken)
        putExtra("userHash", tokens?.userHash)
        putExtra("xuid", tokens?.xuid)
        putExtra("gamertag", tokens?.gamertag)
        putExtra("realmsWorldId", realmsWorldId)
        putExtra("realmsAddress", realmsAddress)
        putExtra("realmsNetworkProtocol", realmsNetworkProtocol)
        putExtra("networkId", networkId)
        putExtra("peerId", peerId)
        putExtra("signallingProtocol", signallingProtocol)
        putExtra("connectionType", connectionType ?: -1)
        putExtra("worldNonce", worldNonce)
    }
}


