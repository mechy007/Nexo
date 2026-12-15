package com.nexo.app.ai

import com.nexo.app.bot.Vec3

/**
 * Deterministic offline gameplay intent gate.
 *
 * Pure Kotlin — no Android or networking types — so it can be unit-tested on the
 * JVM. Produces validated plans, NEVER executes world actions or claims success.
 *
 * Mirrors MinePilot-AI's GameplayPlanner with an expanded allowlist matching
 * Nexo's [LlmAction] set.
 */
object GameplayPlanner {
    const val VERSION = "nexo.gameplay.v1"

    /** Actions the planner will allow through. Anything else is rejected. */
    private val ALLOWED = setOf(
        "follow", "come", "protect", "mine", "gather", "craft", "build", "explore",
        "return", "say", "walk_to", "look_at", "jump", "interact", "attack", "use_item", "idle",
    )

    /** Consequential actions that require user confirmation before execution. */
    private val CONFIRMATION_REQUIRED = setOf(
        "mine", "build", "craft", "protect", "attack", "interact", "use_item",
    )

    enum class Status { READY_FOR_ENGINE, REJECTED, UNSUPPORTED }

    data class Plan(
        val status: Status,
        val action: String,
        val target: String,
        val message: String,
        val requiresConfirmation: Boolean,
    )

    /**
     * Validate and normalize an offline intent into a [Plan].
     *
     * @param version must equal [VERSION] (caller pins the contract version).
     * @param action raw action verb; trimmed/lowercased and allowlisted.
     * @param target raw target; trimmed, length-capped, charset-restricted.
     */
    fun plan(version: String, action: String, target: String): Plan {
        if (version != VERSION) {
            return Plan(Status.REJECTED, "", "", "Unsupported plan version", false)
        }
        if (action.isBlank() || action.length > 32) {
            return Plan(Status.REJECTED, "", "", "Invalid action", false)
        }
        val normalized = action.trim().lowercase()
        if (!ALLOWED.contains(normalized)) {
            return Plan(Status.UNSUPPORTED, "", "", "Action not allowlisted", false)
        }
        val safeTarget = sanitizeTarget(target)
        if (safeTarget == null) {
            return Plan(Status.REJECTED, "", "", "Invalid target", false)
        }
        val confirm = normalized in CONFIRMATION_REQUIRED
        return Plan(
            status = Status.READY_FOR_ENGINE,
            action = normalized,
            target = safeTarget,
            message = "Validated offline intent; execution gated by GameplayActionGate",
            requiresConfirmation = confirm,
        )
    }

    /** Trim and charset-restrict the target; null means invalid. Max 64 chars. Allows coords like "10,64,-12" and names. */
    private fun sanitizeTarget(target: String?): String? {
        val t = target?.trim().orEmpty()
        if (t.length > 64) return null
        // Allow alphanumerics plus the characters used by coords and names: space, comma, dot, minus, underscore, hyphen.
        if (!t.matches(Regex("^[A-Za-z0-9 _,.-]*$"))) return null
        return t
    }
}

/**
 * Fail-closed boundary between an offline AI plan and the game executor.
 *
 * Cannot send packets or claim an action was performed. Returns [Decision].
 */
object GameplayActionGate {
    enum class Decision { DENIED, AWAITING_CONFIRMATION, ENGINE_NOT_READY, ELIGIBLE }

    data class GateContext(
        /** Is the Bedrock session connected? */
        val connected: Boolean,
        /** Is the user authenticated (Xbox Live)? */
        val authenticated: Boolean,
        /** Has the world spawned (StartGamePacket received)? */
        val worldReady: Boolean,
        /** Did the user confirm the pending consequential action? */
        val userConfirmed: Boolean,
        /** Is emergency stop active? Fail-closed override. */
        val emergencyStopped: Boolean,
        /** Is manual control active? Autonomous actions yield while true. */
        val manualOverrideActive: Boolean,
    )

    /**
     * Evaluate a [GameplayPlanner.Plan] against the current gate context.
     *
     * Order is fail-closed:
     * 1. DENIED if plan/context missing, emergency stopped, or plan not ready.
     * 2. AWAITING_CONFIRMATION if a consequential action awaits user confirmation.
     * 3. ENGINE_NOT_READY if not connected/authenticated/world-ready or manual override active.
     * 4. ELIGIBLE otherwise.
     */
    fun evaluate(plan: GameplayPlanner.Plan?, context: GateContext?): Decision {
        if (plan == null || context == null) return Decision.DENIED
        if (context.emergencyStopped) return Decision.DENIED
        if (plan.status != GameplayPlanner.Status.READY_FOR_ENGINE) return Decision.DENIED
        if (plan.requiresConfirmation && !context.userConfirmed) {
            return Decision.AWAITING_CONFIRMATION
        }
        if (!context.connected || !context.authenticated || !context.worldReady || context.manualOverrideActive) {
            return Decision.ENGINE_NOT_READY
        }
        return Decision.ELIGIBLE
    }
}

/**
 * Safety monitor for autonomous execution.
 *
 * Evaluates vitals, position freshness, world state, and override state before
 * every autonomous action. Critical conditions block all actions except emergency
 * stop. Mirrors MinePilot-AI's SafetyMonitor.
 *
 * Pure Kotlin — unit-testable on the JVM.
 */
class SafetyMonitor(
    private val positionStaleMs: Long = 7000,
    private val criticalHealth: Float = 6f,
    private val maxHealth: Float = 20f,
    private val criticalHealthRatio: Float = 0.35f,
) {
    /** Result of evaluating whether autonomous action is safe right now. */
    data class SafetyAssessment(
        val safe: Boolean,
        val blockers: List<String>,
    )

    /**
     * Assess whether autonomous action is safe given the current world state.
     *
     * @param sessionClosed is the Bedrock session closed/disconnected?
     * @param worldSpawned has the world spawned (StartGamePacket received)?
     * @param position current bot position, or null if unknown.
     * @param lastPositionAtMs epoch ms of the last position update (0 = never).
     * @param safetyHold is a safety hold active?
     * @param emergencyStopped is emergency stop active?
     * @param health current health (0-20), or null if unknown.
     * @param manualOverrideActive is manual control active?
     */
    fun assess(
        sessionClosed: Boolean,
        worldSpawned: Boolean,
        position: Vec3?,
        lastPositionAtMs: Long,
        safetyHold: Boolean,
        emergencyStopped: Boolean,
        health: Float?,
        manualOverrideActive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): SafetyAssessment {
        val blockers = mutableListOf<String>()

        if (sessionClosed) blockers.add("session_closed")
        if (!worldSpawned) blockers.add("world_not_spawned")
        if (position == null) blockers.add("position_unknown")

        // Stale position: never updated, or older than the staleness threshold.
        val positionAge = if (lastPositionAtMs > 0) nowMs - lastPositionAtMs else Long.MAX_VALUE
        if (lastPositionAtMs == 0L || positionAge > positionStaleMs) {
            blockers.add("stale_position")
        }

        if (safetyHold) blockers.add("safety_hold")
        if (emergencyStopped) blockers.add("emergency_stopped")

        // Critical health: absolute threshold or ratio of max health.
        health?.let { h ->
            if (!h.isFinite() || h.isNaN() || h.isInfinite()) {
                blockers.add("critical_health")
            } else if (h <= criticalHealth) {
                blockers.add("critical_health")
            } else if (maxHealth > 0f && h / maxHealth <= criticalHealthRatio) {
                blockers.add("critical_health")
            }
        }

        if (manualOverrideActive) blockers.add("manual_override_active")

        return SafetyAssessment(safe = blockers.isEmpty(), blockers = blockers.toList())
    }
}
