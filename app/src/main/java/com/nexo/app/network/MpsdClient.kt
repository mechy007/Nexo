package com.nexo.app.network

import android.content.Context
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.XboxTokens
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Xbox Live MPSD (session directory) client.
 *
 * Queries presence/friends and sessiondirectory.xboxlive.com to enumerate
 * joinable friend sessions. The exact MPSD request/response shapes for the
 * "joinable sessions" endpoint are service-side and unverified, so this client
 * exposes a clean [MpsdAdapter] contract. Default implementations return empty
 * results until the real endpoint shapes are verified (COMPILE_CHECKS.md MPSD-01).
 */
interface MpsdAdapter {
    /** List the authenticated user's Xbox Live friends (XUID + gamertag). */
    suspend fun listFriends(accessToken: String): List<FriendSession>

    /**
     * Query joinable friend sessions (title / presence / joinability) from MPSD.
     * Returns sessions that can be joined via NetherNet signaling.
     */
    suspend fun listJoinableSessions(accessToken: String): List<FriendSession>
}

/** OkHttp-based MPSD implementation. */
class OkHttpMpsdAdapter(
    private val client: OkHttpClient,
    private val config: AppConfig,
) : MpsdAdapter {

    override suspend fun listFriends(accessToken: String): List<FriendSession> = withContext(Dispatchers.IO) {
        // MPSD friends/presence endpoint shape is service-side and unverified (MPSD-01).
        emptyList()
    }

    override suspend fun listJoinableSessions(accessToken: String): List<FriendSession> = withContext(Dispatchers.IO) {
        // MPSD sessions directory endpoint shape is service-side and unverified (MPSD-01).
        emptyList()
    }
}

/**
 * NetherNet WebRTC signaling bridge.
 *
 * Bridges the NetherNet signaling WebSocket (wss://signal.franchise.minecraft-services.net)
 * into netty-transport-nethernet, so BedrockBotClient can open WebRTC data channels
 * to Xbox Live friend worlds. The signaling message schema (offer/answer/ice
 * candidate framing) is unverified, so message serialization is abstracted behind
 * [NetherNetSignalingAdapter]. See docs/COMPILE_CHECKS.md item NETHERNET-01.
 */
interface NetherNetSignalingAdapter {
    /** Open the signaling WebSocket and listen for messages. */
    fun connect(accessToken: String, listener: SignalingListener)

    /** Send a signaling message to the peer. */
    suspend fun send(message: SignalingMessage)

    /** Close the signaling connection. */
    suspend fun close()
}

data class SignalingMessage(
    val type: String, // "offer", "answer", "ice-candidate", "join", "leave", ...
    val payload: String, // JSON or opaque payload
    val targetXuid: String? = null,
) {
    /** Minimal JSON serialization for the signaling wire format. */
    fun toJson(): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"type\":\"").append(type.escapeJson()).append("\"")
        sb.append(",\"payload\":\"").append(payload.escapeJson()).append("\"")
        targetXuid?.let {
            val escaped = it.escapeJson()
            sb.append(",\"targetXuid\":\"").append(escaped).append("\"")
        }
        sb.append("}")
        return sb.toString()
    }

    companion object {
        /** Minimal JSON deserialization for the signaling wire format. */
        fun fromJson(json: String): SignalingMessage? {
            try {
                var type = ""
                var payload = ""
                var targetXuid: String? = null
                val tokens = json.substring(1, json.length - 1).split(",")
                for (token in tokens) {
                    val kv = token.split(":", limit = 2)
                    if (kv.size != 2) continue
                    val key = kv[0].trim().removeSurrounding("\"")
                    val value = kv[1].trim().removeSurrounding("\"")
                    when (key) {
                        "type" -> type = value
                        "payload" -> payload = value
                        "targetXuid" -> targetXuid = value
                    }
                }
                return SignalingMessage(type, payload, targetXuid)
            } catch (_: Exception) {
                return null
            }
        }

        private fun String.removeSurrounding(quote: String): String =
            if (startsWith(quote) && endsWith(quote)) substring(1, length - 1) else this
    }
}

/** Minimal JSON escaping for strings. */
private fun String.escapeJson(): String =
    replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

interface SignalingListener {
    fun onMessage(message: SignalingMessage)
    fun onConnected()
    fun onDisconnected(reason: String?)
    fun onError(throwable: Throwable)
}

/** Default OkHttp WebSocket-based signaling implementation. */
class OkHttpNetherNetSignaling(
    private val client: OkHttpClient,
    private val config: AppConfig,
) : NetherNetSignalingAdapter {

    private var webSocket: WebSocket? = null

    override fun connect(accessToken: String, listener: SignalingListener) {
        val url = "${config.nethernetSignalingUrl}?access_token=$accessToken"
        val signaling = this
        webSocket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    signaling.webSocket = webSocket
                    listener.onConnected()
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    SignalingMessage.fromJson(text)?.let { listener.onMessage(it) }
                        ?: run { listener.onMessage(SignalingMessage(type = "raw", payload = text)) }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    listener.onMessage(SignalingMessage(type = "binary", payload = bytes.base64()))
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onDisconnected(reason)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    listener.onError(t)
                }
            })
    }

    override suspend fun send(message: SignalingMessage) {
        val text = message.toJson()
        webSocket?.send(text)
            ?: throw IllegalStateException("NetherNet signaling WebSocket not connected")
    }

    override suspend fun close() {
        webSocket?.close(1000, "client closed")
        webSocket = null
    }
}

/**
 * Top-level Xbox Live friend-world discovery + signaling glue.
 *
 * Combines [MpsdAdapter] (friends + joinable sessions) with
 * [NetherNetSignalingAdapter] (WebRTC signaling over WSS) so the UI can list and
 * join friend worlds.
 */
class FriendWorldDiscovery(
    private val context: Context,
    private val config: AppConfig,
    private val mpsd: MpsdAdapter,
    private val signaling: NetherNetSignalingAdapter,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun discoverFriends(accessToken: String): List<FriendSession> =
        withContext(dispatcher) { mpsd.listFriends(accessToken) }

    suspend fun discoverJoinableSessions(accessToken: String): List<FriendSession> =
        withContext(dispatcher) { mpsd.listJoinableSessions(accessToken) }

    suspend fun openSignaling(accessToken: String, listener: SignalingListener) =
        withContext(dispatcher) { signaling.connect(accessToken, listener) }

    suspend fun sendSignaling(message: SignalingMessage) =
        withContext(dispatcher) { signaling.send(message) }

    suspend fun closeSignaling() =
        withContext(dispatcher) { signaling.close() }
}
