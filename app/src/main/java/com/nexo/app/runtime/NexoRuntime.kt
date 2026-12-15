package com.nexo.app.runtime

import android.app.Application
import android.content.Context
import com.nexo.app.ai.AiBrainConfigStore
import com.nexo.app.ai.BotBrainRunner
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.network.BedrockBotClient

/**
 * Shared runtime holding the single instances of [BedrockBotClient], [BotWorldStateStore],
 * and [BotBrainRunner] used by both [BotForegroundService] and [NexoController].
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

    /** Whether [init] has been called. */
    val isInitialized: Boolean
        get() = ::botClient.isInitialized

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
    }
}

/**
 * Application subclass that initializes [NexoRuntime] on process start so the
 * shared instances exist before the foreground service or UI needs them.
 */
class NexoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        NexoRuntime.init(this)
    }
}
