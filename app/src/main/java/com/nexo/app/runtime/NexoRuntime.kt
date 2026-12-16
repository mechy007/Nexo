package com.nexo.app.runtime

import android.app.Application
import android.content.Context
import android.util.Log
import com.google.gson.JsonParser
import com.nexo.app.ai.AiBrainConfigStore
import com.nexo.app.ai.BotBrainRunner
import com.nexo.app.ai.LocalWebSocketBridge
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.network.BedrockBotClient
import com.nexo.app.ui.NexoController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Shared WebSocket bridge state (enabled + port). */
data class WsBridgeState(val enabled: Boolean, val port: Int)

/**
 * Shared runtime holding the single instances of [BedrockBotClient], [BotWorldStateStore],
 * and [BotBrainRunner] used by both [BotForegroundService] and [NexoController].
 *
 * Also owns the single [LocalWebSocketBridge] on port 8765 so the UI and the foreground
 * service operate on one bridge instance — no duplicate port binds, no split-brain.
 *
 * Initialize once from [NexoApplication.onCreate] (or from the service/controller
 * as a fallback) so the UI and the foreground service operate on the same bot
 * sessions, world state, and brain loops — no split-brain.
 */
object NexoRuntime {
    /** The single BedrockBotClient managing all sessions. */
    lateinit var botClient: BedrockBotClient
        private set

    /** The single per-bot world-state store. */
    lateinit var worldState: BotWorldStateStore
        private set

    /** The single per-bot AI brain runner. */
    lateinit var brainRunner: BotBrainRunner
        private set

    /** The single LocalWebSocketBridge shared by the UI and the foreground service. */
    lateinit var wsBridge: LocalWebSocketBridge
        private set

    /** Coroutine scope for launching suspending work from the WebSocket bridge callback. */
    private val wsBridgeExceptionHandler = CoroutineExceptionHandler { _, exception ->
        Log.e("Nexo", "WebSocket bridge coroutine failure", exception)
    }
    private val wsBridgeScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + wsBridgeExceptionHandler)

    /** Shared WebSocket bridge state. */
    private val _wsBridgeState = MutableStateFlow(WsBridgeState(false, 8765))
    val wsBridgeState: StateFlow<WsBridgeState> = _wsBridgeState

    /** Whether [init] has been called. */
    val isInitialized: Boolean
        get() = ::botClient.isInitialized

    /** Create a bridge on [port] whose callback routes valid botId JSON commands to the brain runner. */
    private fun createWsBridge(port: Int): LocalWebSocketBridge =
        LocalWebSocketBridge.create(port) { command ->
            val botId = JsonParser.parseString(command)
                .asJsonObject.get("botId")?.asString.orEmpty()
            if (botId.isNotEmpty()) {
                wsBridgeScope.launch {
                    brainRunner.executeExternal(botId, command)
                }
            } else {
                Log.w("Nexo", "WebSocket command missing botId: $command")
            }
        }

    /**
     * Initialize the shared runtime from an Android [Context]. Safe to call multiple
     * times — subsequent calls are no-ops.
     */
    fun init(context: Context) {
        if (::botClient.isInitialized) return
        val appContext = context.applicationContext
        botClient = BedrockBotClient.Instance
        worldState = BotWorldStateStore()
        brainRunner = BotBrainRunner.create(
            botClient,
            worldState,
            appContext,
            AiBrainConfigStore(appContext),
        )
        // Single bridge instance, shared by NexoController (UI) and BotForegroundService.
        wsBridge = createWsBridge(8765)
    }

    /** Start the shared WebSocket bridge on [port] (default 8765). */
    suspend fun startWsBridge(port: Int = 8765) {
        val current = _wsBridgeState.value
        if (current.enabled && current.port != port) {
            // Rebinding to a different port: stop, recreate, start.
            wsBridge.stop()
            wsBridge = createWsBridge(port)
        } else if (!current.enabled) {
            wsBridge = createWsBridge(port)
        }
        wsBridge.start()
        _wsBridgeState.value = WsBridgeState(true, port)
    }

    /** Stop the shared WebSocket bridge. */
    suspend fun stopWsBridge() {
        wsBridge.stop()
        _wsBridgeState.value = WsBridgeState(false, _wsBridgeState.value.port)
    }

    /** Change the bridge port, restarting if it is currently enabled. */
    suspend fun setWsPort(port: Int) {
        val current = _wsBridgeState.value
        if (current.enabled) {
            wsBridge.stop()
            wsBridge = createWsBridge(port)
            wsBridge.start()
        }
        _wsBridgeState.value = current.copy(port = port)
    }
}

/**
 * Application subclass that initializes [NexoRuntime] on process start so the
 * shared instances exist before the foreground service or UI needs them.
 */
class NexoApplication : Application() {

    /** Retained across configuration changes so the UI keeps one NexoController
     *  (and its coroutines/UI state) across rotation instead of recreating it. */
    val controller: NexoController by lazy { NexoController(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        NexoRuntime.init(this)
    }
}
