package com.nexo.app.ai

import android.content.Context
import android.util.Log
import com.nexo.app.auth.AuthManager
import com.nexo.app.bot.BotActionExecutor
import com.nexo.app.bot.BotPacketListener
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
 * [LlmAction], run it through [GameplayPlanner] + [GameplayActionGate] +
 * [SafetyMonitor] (fail-closed), and only then dispatch to [BotActionExecutor].
 *
 * Autonomous actions are skipped/yielded during manual override. Consequential
 * actions are held in [BotWorldStateStore.pendingConfirmationAction] until
 * confirmed via [confirmPendingAction] / [rejectPendingAction].
 *
 * Start/stop is keyed by botId; a [sessionId] wires the packet listener and
 * action executor to the matching BedrockBotClient session.
 */
class BotBrainRunner private constructor(
    private val botClient: BedrockBotClient,
    private val store: BotWorldStateStore,
    private val context: Context,
    private val configStore: AiBrainConfigStore,
    /** Current auth manager; nullable until set by the runtime. Null => not authenticated (fail-closed). */
    var authManager: AuthManager? = null,
    private val broadcast: ((String) -> Unit)? = null,
) : CoroutineScope {

    override val coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.IO

    /** Safety monitor for autonomous execution (fail-closed). */
    private val safetyMonitor = SafetyMonitor()

    /** Bots that have been user-confirmed for one pending consequential action. */
    private val userConfirmedFlags = mutableMapOf<String, Boolean>()

    /** Consequential actions awaiting user confirmation, keyed by botId. */
    private val pendingActions = mutableMapOf<String, LlmAction>()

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
        gatedExecute(botId, action)
    }

    /** Parse a raw JSON action command and dispatch it to the running bot's executor. */
    suspend fun executeExternal(botId: String, commandJson: String) = withContext(coroutineContext) {
        val action = parseLlmAction(commandJson)
        gatedExecute(botId, action)
    }

    /**
     * Confirm a pending consequential action for [botId]. Executes the held action
     * after confirmation.
     */
    fun confirmPendingAction(botId: String) {
        val action = pendingActions.remove(botId)
        store.setPendingConfirmation(botId, null)
        userConfirmedFlags[botId] = true
        if (action != null) {
            // Re-dispatch the held action now that the user has confirmed.
            launch {
                gatedExecute(botId, action)
            }
        }
        Log.i("Nexo", "Confirmed pending action for bot $botId")
    }

    /** Reject and clear the pending confirmation and held action for [botId]. */
    fun rejectPendingAction(botId: String) {
        pendingActions.remove(botId)
        store.setPendingConfirmation(botId, null)
        userConfirmedFlags[botId] = false
        Log.i("Nexo", "Rejected pending action for bot $botId")
    }

    /** Emergency-stop a single bot: all autonomous actions are denied until cleared. */
    suspend fun emergencyStop(botId: String) {
        store.setEmergencyStop(botId, stopped = true)
        store.setPendingConfirmation(botId, null)
        brains[botId]?.executor?.let { it.stop() }
        Log.w("Nexo", "Emergency STOP for bot $botId")
    }

    /** Emergency-stop every running bot. */
    suspend fun emergencyStopAll() {
        brains.keys.toList().forEach { emergencyStop(it) }
        Log.w("Nexo", "Emergency STOP for all bots")
    }

    /** Clear emergency stop for a single bot, allowing autonomous actions to resume. */
    fun clearEmergencyStop(botId: String) {
        store.setEmergencyStop(botId, stopped = false)
        Log.i("Nexo", "Cleared emergency stop for bot $botId")
    }

    /**
     * Fail-closed gate for an [LlmAction]: plan → safety assess → gate → execute.
     *
     * Returns without executing if any check fails (DENIED / AWAITING_CONFIRMATION /
     * ENGINE_NOT_READY). Consequential actions that need confirmation are stored
     * in [BotWorldStateStore.pendingConfirmationAction] and await
     * [confirmPendingAction] / [rejectPendingAction].
     */
    private suspend fun gatedExecute(botId: String, action: LlmAction) {
        val brain = brains[botId] ?: return
        val state = store.stateFor(botId)
        val nowMs = System.currentTimeMillis()

        // Manual override: autonomous actions yield while the user is driving.
        if (state.manualControlActiveUntilMs > nowMs) {
            store.recordDecision(botId, DecisionEntry(
                source = "gate",
                observation = "manual override active",
                action = "yield: manual_override_active",
            ))
            return
        }

        // Safety assessment (fail-closed).
        val assessment = safetyMonitor.assess(
            sessionClosed = !brainRunnerConnected(botId),
            worldSpawned = state.worldReady,
            position = state.position,
            lastPositionAtMs = state.lastPositionAtMs,
            safetyHold = state.safetyHold,
            emergencyStopped = state.emergencyStopped,
            health = state.health,
            manualOverrideActive = state.manualControlActiveUntilMs > nowMs,
            nowMs = nowMs,
        )
        store.setSafetyBlockers(botId, assessment.blockers)
        if (!assessment.safe) {
            store.recordDecision(botId, DecisionEntry(
                source = "gate",
                observation = "unsafe: ${assessment.blockers.joinToString(",")}",
                action = "yield: ${assessment.blockers.joinToString(",")}",
            ))
            return
        }

        // Plan the action through the deterministic planner.
        val plan = GameplayPlanner.plan(GameplayPlanner.VERSION, actionName(action), actionTarget(action))

        // Build gate context from available state.
        val context = GameplayActionGate.GateContext(
            connected = isRunning(botId),
            authenticated = authManager?.getCurrentTokens != null,
            worldReady = state.worldReady,
            userConfirmed = userConfirmedFlags.remove(botId) ?: false, // consume one-shot confirmation
            emergencyStopped = state.emergencyStopped,
            manualOverrideActive = state.manualControlActiveUntilMs > nowMs,
        )

        val decision = GameplayActionGate.evaluate(plan, context)
        when (decision) {
            GameplayActionGate.Decision.DENIED -> {
                store.recordDecision(botId, DecisionEntry(
                    source = "gate",
                    observation = "plan denied: ${plan.message}",
                    action = "denied: ${plan.action}",
                ))
            }
            GameplayActionGate.Decision.AWAITING_CONFIRMATION -> {
                // Hold the actual action so it can be executed after user confirmation.
                pendingActions[botId] = action
                store.setPendingConfirmation(botId, "${plan.action}:${plan.target}")
                store.recordDecision(botId, DecisionEntry(
                    source = "gate",
                    observation = "consequential action awaits confirmation",
                    action = "awaiting_confirmation: ${plan.action}",
                ))
            }
            GameplayActionGate.Decision.ENGINE_NOT_READY -> {
                store.recordDecision(botId, DecisionEntry(
                    source = "gate",
                    observation = "engine not ready (connected/auth/worldReady/manualOverride)",
                    action = "yield: engine_not_ready",
                ))
            }
            GameplayActionGate.Decision.ELIGIBLE -> {
                dispatchAction(brain.executor, action)
                store.recordDecision(botId, DecisionEntry(
                    source = "external",
                    observation = "gate eligible",
                    action = "executed: ${actionToString(action)}",
                ))
            }
        }
    }

    /** Whether a session is currently connected for [botId] (brain running ⇒ connected). */
    private fun brainRunnerConnected(botId: String): Boolean = isRunning(botId)

    /** Map an [LlmAction] to a planner action name. */
    private fun actionName(action: LlmAction): String = when (action) {
        is LlmAction.Say -> "say"
        is LlmAction.WalkTo -> "walk_to"
        is LlmAction.Follow -> "follow"
        is LlmAction.LookAt -> "look_at"
        LlmAction.Jump -> "jump"
        is LlmAction.Interact -> "interact"
        is LlmAction.Attack -> "attack"
        LlmAction.Idle -> "idle"
    }

    /** Map an [LlmAction] to a planner target string. */
    private fun actionTarget(action: LlmAction): String = when (action) {
        is LlmAction.Say -> action.text
        is LlmAction.WalkTo -> "${action.x},${action.y},${action.z}"
        is LlmAction.Follow -> action.name
        is LlmAction.LookAt -> "${action.x},${action.y},${action.z}"
        LlmAction.Jump -> ""
        is LlmAction.Interact -> action.entityId.toString()
        is LlmAction.Attack -> action.entityId.toString()
        LlmAction.Idle -> ""
    }

    /** Dispatch an already-gated [LlmAction] to the executor. */
    private suspend fun dispatchAction(executor: BotActionExecutor, action: LlmAction) = withContext(coroutineContext) {
        when (action) {
            is LlmAction.Say -> launch { executor.say(action.text) }
            is LlmAction.WalkTo -> launch { executor.walkToward(action.x, action.y, action.z) }
            is LlmAction.Follow -> launch { executor.followPlayer(action.name) }
            is LlmAction.LookAt -> launch { executor.lookAt(action.x, action.y, action.z) }
            LlmAction.Jump -> launch { executor.jump() }
            is LlmAction.Interact -> launch { executor.interact(action.entityId) }
            is LlmAction.Attack -> launch { executor.attack(action.entityId) }
            LlmAction.Idle -> { /* do nothing */ }
        }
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
            authManager: AuthManager? = null,
        ): BotBrainRunner =
            BotBrainRunner(botClient, store, context, configStore, authManager)
    }
}
