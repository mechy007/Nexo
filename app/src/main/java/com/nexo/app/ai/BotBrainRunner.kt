package com.nexo.app.ai

import android.content.Context
import android.util.Log
import com.nexo.app.bot.BotActionExecutor
import com.nexo.app.bot.BotPacketListener
import com.nexo.app.bot.BotWorldState
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.bot.DecisionEntry
import com.nexo.app.network.BedrockBotClient
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs one AI brain loop per active bot inside [BotForegroundService].
 *
 * Each loop: load [AiBrainConfig], build a compact observation from
 * [BotWorldStateStore], ask [LlmBrainClient] (or the rule-based fallback) for an
 * [LlmAction], and dispatch it to [BotActionExecutor]. The loop runs at
 * [AiBrainConfig.decisionIntervalMs] on [Dispatchers.IO] — never the main thread.
 *
 * Start/stop is keyed by botId; a [sessionId] wires the packet listener and
 * action executor to the matching BedrockBotClient session.
 */
class BotBrainRunner private constructor(
    private val botClient: BedrockBotClient,
    private val store: BotWorldStateStore,
    private val context: Context,
    private val configStore: AiBrainConfigStore,
    private val broadcast: ((String) -> Unit)? = null,
) : CoroutineScope {

    override val coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.IO

    /** One entry per running brain: job + attached listener + executor. */
    private data class BotBrain(
        val job: Job,
        val listener: BotPacketListener,
        val executor: BotActionExecutor,
    )

    private val brains = mutableMapOf<String, BotBrain>()

    /** Start the brain loop for a bot on a session. Idempotent per botId. */
    fun start(botId: String, sessionId: String) {
        if (brains.containsKey(botId)) return
        Log.i("Nexo", "Starting AI brain for bot $botId on session $sessionId")
        val job = launch {
            runBrainLoop(botId, sessionId)
        }
        val listener = BotPacketListener.attach(botClient, store, sessionId, botId, broadcast)
        val executor = BotActionExecutor.attach(botClient, store, sessionId, botId, broadcast)
        brains[botId] = BotBrain(job, listener, executor)
    }

    /** Stop the brain loop for a bot and detach its listener/executor. */
    suspend fun stop(botId: String) {
        brains.remove(botId)?.let { brain ->
            brain.job.cancelAndJoin()
            brain.listener.detach()
            brain.executor.detach()
            Log.i("Nexo", "Stopped AI brain for bot $botId")
        }
    }

    /** Stop every running brain. */
    suspend fun stopAll() {
        brains.keys.toList().forEach { stop(it) }
    }

    /** The action executor for a running bot, or null if the brain is not running. */
    fun executorFor(botId: String): BotActionExecutor? = brains[botId]?.executor

    /** True if a brain loop is running for [botId]. */
    fun isRunning(botId: String): Boolean = brains.containsKey(botId)

    /** True if any brain loop is running. */
    fun isAnyRunning(): Boolean = brains.isNotEmpty()

    /** Dispatch a parsed [LlmAction] to the running bot's executor (main-safe to call). */
    suspend fun executeAction(botId: String, action: LlmAction) = withContext(coroutineContext) {
        val brain = brains[botId] ?: return@withContext
        when (action) {
            is LlmAction.Say -> launch { brain.executor.say(action.text) }
            is LlmAction.WalkTo -> launch { brain.executor.walkToward(action.x, action.y, action.z) }
            is LlmAction.Follow -> launch { brain.executor.followPlayer(action.name) }
            is LlmAction.LookAt -> launch { brain.executor.lookAt(action.x, action.y, action.z) }
            LlmAction.Jump -> launch { brain.executor.jump() }
            is LlmAction.Interact -> launch { brain.executor.interact(action.entityId) }
            is LlmAction.Attack -> launch { brain.executor.attack(action.entityId) }
            LlmAction.Idle -> { /* do nothing */ }
        }
        store.recordDecision(botId, DecisionEntry(
            source = "external",
            observation = "external command",
            action = actionToString(action),
        ))
    }

    /** Parse a raw JSON action command and dispatch it to the running bot's executor. */
    suspend fun executeExternal(botId: String, commandJson: String) = withContext(coroutineContext) {
        val action = parseLlmAction(commandJson)
        executeAction(botId, action)
    }

    // ------------------------------------------------------------------
    // Per-bot loop
    // ------------------------------------------------------------------

    private suspend fun runBrainLoop(botId: String, sessionId: String) {
        val config = configStore.loadConfig(botId)
        val client = LlmBrainClient.create(config)
        var intervalMs = config.decisionIntervalMs.coerceAtLeast(1000)

        while (isActive) {
            try {
                // Refresh config each turn so UI changes (prompt, interval, provider) take effect.
                val fresh = configStore.loadConfig(botId)
                intervalMs = fresh.decisionIntervalMs.coerceAtLeast(1000)

                val state = store.stateFor(botId)
                val recentChat = state.chatLog.takeLast(10).map { it.message }
                val observation = client.observationFor(state, recentChat)

                val action = client.decide(observation)
                executeAction(botId, action)

                store.recordDecision(botId, DecisionEntry(
                    source = if (config.provider == AiBrainProvider.RULE_BASED) "rule" else "llm",
                    observation = observation.take(200),
                    action = actionToString(action),
                ))
                broadcast?.let { it("""{"type":"brain","botId":"$botId","action":"${actionToString(action)}","observation":$observation}""") }
            } catch (e: Exception) {
                Log.w("Nexo", "Brain loop error for bot $botId", e)
            }
            delay(intervalMs)
        }
    }

    private fun actionToString(action: LlmAction): String = when (action) {
        is LlmAction.Say -> "say: ${action.text}"
        is LlmAction.WalkTo -> "walk_to: ${action.x},${action.y},${action.z}"
        is LlmAction.Follow -> "follow: ${action.name}"
        is LlmAction.LookAt -> "look_at: ${action.x},${action.y},${action.z}"
        LlmAction.Jump -> "jump"
        is LlmAction.Interact -> "interact: ${action.entityId}"
        is LlmAction.Attack -> "attack: ${action.entityId}"
        LlmAction.Idle -> "idle"
    }

    companion object {
        fun create(
            botClient: BedrockBotClient,
            store: BotWorldStateStore,
            context: Context,
            configStore: AiBrainConfigStore,
        ): BotBrainRunner =
            BotBrainRunner(botClient, store, context, configStore)
    }
}
