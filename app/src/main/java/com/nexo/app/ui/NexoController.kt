package com.nexo.app.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import android.util.Log
import com.nexo.app.ai.AiBrainConfig
import com.nexo.app.ai.AiBrainConfigStore
import com.nexo.app.ai.BotBrainRunner
import com.nexo.app.ai.LocalWebSocketBridge
import com.nexo.app.auth.AuthManager
import com.nexo.app.auth.TokenStorage
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxLoginInfo
import com.nexo.app.model.XboxTokens
import com.nexo.app.network.BedrockBotClient
import com.nexo.app.network.FriendWorldDiscovery
import com.nexo.app.network.LanDiscovery
import com.nexo.app.network.MpsdAdapter
import com.nexo.app.network.NetherNetSignalingAdapter
import com.nexo.app.network.OkHttpMpsdAdapter
import com.nexo.app.network.OkHttpNetherNetSignaling
import com.nexo.app.runtime.NexoRuntime
import com.nexo.app.service.BotForegroundService
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private val TAG = "Nexo.Controller"

/**
 * Holds the app's managers and exposes UI-friendly StateFlows.
 *
 * The Activity owns a single [NexoController] for the lifetime of the process.
 * Starting/stopping bots goes through [BotForegroundService] (foreground service)
 * so bots survive the UI going to the background; the controller mirrors the
 * resulting sessions into [sessions] for the UI.
 *
 * Shares ONE BedrockBotClient.Instance, ONE BotWorldStateStore, and ONE
 * BotBrainRunner with BotForegroundService via [NexoRuntime] — no split-brain.
 */
class NexoController(private val context: Context) : CoroutineScope {

    override val coroutineContext = Dispatchers.IO + SupervisorJob()

    // ---- Managers (shared via NexoRuntime) ----
    val config = AppConfig()
    val tokenStorage = TokenStorage(context.applicationContext)
    val authManager = AuthManager(context, config, tokenStorage)
    val botClient: BedrockBotClient by lazy { NexoRuntime.botClient }
    val worldState: BotWorldStateStore by lazy { NexoRuntime.worldState }
    val aiConfigStore = AiBrainConfigStore(context.applicationContext)
    val brainRunner: BotBrainRunner by lazy { NexoRuntime.brainRunner }
    val wsBridge = LocalWebSocketBridge.create(8765) { command ->
        launch {
            val botId = JsonParser.parseString(command)
                .asJsonObject.get("botId")?.asString.orEmpty()
            if (botId.isNotEmpty()) {
                brainRunner.executeExternal(botId, command)
            } else {
                Log.w(TAG, "WebSocket command missing botId: $command")
            }
        }
    }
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
    val friendSessionsState = MutableStateFlow<List<FriendSession>>(emptyList())
    val realmsWorldsState = MutableStateFlow<List<RealmsWorld>>(emptyList())
    val aiConfigState = MutableStateFlow(AiBrainConfig())
    val wsBridgeState = MutableStateFlow(WsBridgeState(false, 8765))
    val selectedBotIdState = MutableStateFlow<String?>(null)

    /** Whether an Xbox Live session is currently authenticated. */
    val isLoggedIn: StateFlow<Boolean> = tokensState
        .map { it != null }
        .stateIn(this, SharingStarted.WhileSubscribed(5000), false)

    init {
        NexoRuntime.init(context.applicationContext)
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
            if (result is AuthManager.AuthResult.InProgress) {
                loginInfoState.value = result.loginInfo
            } else if (result is AuthManager.AuthResult.Failure) {
                Log.e(TAG, "Login failed", result.exception)
            }
        } catch (e: Exception) {
            Log.e(TAG, "beginLogin crashed", e)
        }
    }

    /** Complete device-code login with the user code. */
    fun completeLogin(deviceCode: String) = launch {
        val result = authManager.completeLogin(deviceCode)
        if (result is AuthManager.AuthResult.Success) {
            tokensState.value = result.tokens
            loginInfoState.value = null
        } else if (result is AuthManager.AuthResult.Failure) {
            Log.e(TAG, "completeLogin failed", result.exception)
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
        isLanScanningState.value = true
        lanDiscovery.startScanning().collect { info ->
            lanServersState.value = lanServersState.value + info
        }
        isLanScanningState.value = false
    }

    fun stopLanScan() = launch { lanDiscovery.stop(); isLanScanningState.value = false }

    /** Load Xbox Live friends via MPSD. */
    fun loadFriends() = launch {
        val tokens = tokensState.value ?: return@launch
        friendSessionsState.value = friendDiscovery.discoverFriends(tokens.accessToken)
    }

    /** Load Realms worlds. */
    fun loadRealms() = launch {
        val result = authManager.listRealms()
        if (result is AuthManager.AuthResult.RealmsList) {
            realmsWorldsState.value = result.worlds
        }
    }

    /** Start a RakNet bot session (dedicated server / LAN). */
    fun startRakNetBot(botId: String, host: String, port: Int) = launch {
        val sessionId = "bot_${botClient.getSessions().size}"
        ContextCompat.startForegroundService(
            context,
            intentForBot(sessionId, botId, "raknet", host = host, port = port)
        )
        selectedBotIdState.value = botId
    }

    /** Start a NetherNet bot session (Xbox Live friend world). */
    fun startNetherNetBot(botId: String, friend: FriendSession) = launch {
        val tokens = tokensState.value ?: return@launch
        val sessionId = "bot_${botClient.getSessions().size}"
        ContextCompat.startForegroundService(
            context,
            intentForBot(sessionId, botId, "nethernet", friendXuid = friend.xuid, accessToken = tokens.accessToken)
        )
        selectedBotIdState.value = botId
    }

    /** Start a Realms bot session. */
    fun startRealmsBot(botId: String, world: RealmsWorld) = launch {
        val tokens = tokensState.value ?: return@launch
        val sessionId = "bot_${botClient.getSessions().size}"
        ContextCompat.startForegroundService(
            context,
            intentForBot(sessionId, botId, "realms", realmsWorldId = world.worldId.toInt(), accessToken = tokens.accessToken)
        )
        selectedBotIdState.value = botId
    }

    /** Stop a bot session by session id. */
    fun stopBot(sessionId: String) = launch {
        // Use startService (not startForegroundService) for stop commands — the
        // service should already be running if there is an active session.
        context.startService(
            Intent(context, BotForegroundService::class.java).apply {
                action = "com.nexo.app.action.STOP_BOT"
                putExtra("sessionId", sessionId)
            }
        )
        selectedBotIdState.value = null
    }

    /** Toggle the local WebSocket bridge. */
    fun toggleWsBridge(enabled: Boolean) = launch {
        val current = wsBridgeState.value
        if (enabled && !current.enabled) {
            wsBridge.start()
            wsBridgeState.value = WsBridgeState(true, current.port)
        } else if (!enabled && current.enabled) {
            wsBridge.stop()
            wsBridgeState.value = WsBridgeState(false, current.port)
        }
    }

    fun setWsPort(port: Int) = launch {
        wsBridgeState.value = wsBridgeState.value.copy(port = port)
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

    private fun intentForBot(
        sessionId: String,
        botId: String,
        botType: String,
        host: String = "",
        port: Int = 0,
        friendXuid: String? = null,
        accessToken: String? = null,
        realmsWorldId: Int = -1,
    ): Intent = Intent(context, BotForegroundService::class.java).apply {
        action = "com.nexo.app.action.START_BOT"
        putExtra("sessionId", sessionId)
        putExtra("botId", botId)
        putExtra("botType", botType)
        putExtra("host", host)
        putExtra("port", port)
        putExtra("friendXuid", friendXuid)
        putExtra("accessToken", accessToken)
        putExtra("realmsWorldId", realmsWorldId.toLong())
    }
}

data class WsBridgeState(val enabled: Boolean, val port: Int)
