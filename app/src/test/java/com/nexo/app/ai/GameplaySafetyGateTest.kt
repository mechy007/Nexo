package com.nexo.app.ai

import com.google.common.truth.Truth.assertThat
import com.nexo.app.bot.Vec3
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GameplaySafetyGateTest {

    // ------------------------------------------------------------------
    // GameplayPlanner allowlist
    // ------------------------------------------------------------------

    @Test
    fun `allowlist accepts every documented action`() {
        val allowed = listOf(
            "follow", "come", "protect", "mine", "gather", "craft", "build", "explore",
            "return", "say", "walk_to", "look_at", "jump", "interact", "attack", "use_item", "idle",
        )
        for (a in allowed) {
            val plan = GameplayPlanner.plan(GameplayPlanner.VERSION, a, "target")
            assertThat(plan.status).isEqualTo(GameplayPlanner.Status.READY_FOR_ENGINE)
            assertThat(plan.action).isEqualTo(a)
        }
    }

    @Test
    fun `rejects wrong version`() {
        val plan = GameplayPlanner.plan("wrong.version", "say", "t")
        assertThat(plan.status).isEqualTo(GameplayPlanner.Status.REJECTED)
        assertThat(plan.message).contains("Unsupported plan version")
    }

    @Test
    fun `rejects blank or overlong action`() {
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "", "t").status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "   ", "t").status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
        val long = "a".repeat(33)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, long, "t").status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
    }

    @Test
    fun `rejects action not on allowlist`() {
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "fly", "t").status)
            .isEqualTo(GameplayPlanner.Status.UNSUPPORTED)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "dupe", "t").status)
            .isEqualTo(GameplayPlanner.Status.UNSUPPORTED)
    }

    @Test
    fun `rejects overlong or bad-charset target`() {
        val longTarget = "a".repeat(65)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "say", longTarget).status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "say", "bad;char").status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
        assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, "say", "bad<char").status)
            .isEqualTo(GameplayPlanner.Status.REJECTED)
    }

    @Test
    fun `sanitizes and normalizes valid target`() {
        val plan = GameplayPlanner.plan(GameplayPlanner.VERSION, "walk_to", "  10,64,-12  ")
        assertThat(plan.target).isEqualTo("10,64,-12")
        assertThat(plan.status).isEqualTo(GameplayPlanner.Status.READY_FOR_ENGINE)
    }

    @Test
    fun `requiresConfirmation for consequential actions`() {
        val consequential = listOf("mine", "build", "craft", "protect", "attack", "interact", "use_item")
        for (a in consequential) {
            assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, a, "t").requiresConfirmation).isTrue()
        }
        val nonConsequential = listOf("say", "walk_to", "follow", "look_at", "jump", "idle", "come", "gather", "explore", "return")
        for (a in nonConsequential) {
            assertThat(GameplayPlanner.plan(GameplayPlanner.VERSION, a, "t").requiresConfirmation).isFalse()
        }
    }

    // ------------------------------------------------------------------
    // GameplayActionGate: all 4 decisions
    // ------------------------------------------------------------------

    private fun ctx(
        connected: Boolean = true,
        authenticated: Boolean = true,
        worldReady: Boolean = true,
        userConfirmed: Boolean = false,
        emergencyStopped: Boolean = false,
        manualOverrideActive: Boolean = false,
    ): GameplayActionGate.GateContext =
        GameplayActionGate.GateContext(
            connected = connected,
            authenticated = authenticated,
            worldReady = worldReady,
            userConfirmed = userConfirmed,
            emergencyStopped = emergencyStopped,
            manualOverrideActive = manualOverrideActive,
        )

    private val readyPlan = GameplayPlanner.plan(GameplayPlanner.VERSION, "say", "hello")

    @Test
    fun `gate DENIED when emergency stopped`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(emergencyStopped = true)))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate DENIED when plan null`() {
        assertThat(GameplayActionGate.evaluate(null, ctx()))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate DENIED when plan not ready`() {
        val bad = GameplayPlanner.plan(GameplayPlanner.VERSION, "fly", "t")
        assertThat(GameplayActionGate.evaluate(bad, ctx()))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate DENIED when context null`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, null))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate AWAITING_CONFIRMATION for consequential without confirmation`() {
        val mine = GameplayPlanner.plan(GameplayPlanner.VERSION, "mine", "stone")
        assertThat(mine.requiresConfirmation).isTrue()
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = false)))
            .isEqualTo(GameplayActionGate.Decision.AWAITING_CONFIRMATION)
    }

    @Test
    fun `gate ELIGIBLE for consequential with confirmation`() {
        val mine = GameplayPlanner.plan(GameplayPlanner.VERSION, "mine", "stone")
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = true)))
            .isEqualTo(GameplayActionGate.Decision.ELIGIBLE)
    }

    @Test
    fun `gate ELIGIBLE for non-confirmational without confirmation`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(userConfirmed = false)))
            .isEqualTo(GameplayActionGate.Decision.ELIGIBLE)
    }

    @Test
    fun `gate ENGINE_NOT_READY when not connected`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(connected = false)))
            .isEqualTo(GameplayActionGate.Decision.ENGINE_NOT_READY)
    }

    @Test
    fun `gate ENGINE_NOT_READY when not authenticated`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(authenticated = false)))
            .isEqualTo(GameplayActionGate.Decision.ENGINE_NOT_READY)
    }

    @Test
    fun `gate ENGINE_NOT_READY when world not ready`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(worldReady = false)))
            .isEqualTo(GameplayActionGate.Decision.ENGINE_NOT_READY)
    }

    @Test
    fun `gate ENGINE_NOT_READY during manual override`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(manualOverrideActive = true)))
            .isEqualTo(GameplayActionGate.Decision.ENGINE_NOT_READY)
    }

    @Test
    fun `gate ELIGIBLE when all conditions met`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx()))
            .isEqualTo(GameplayActionGate.Decision.ELIGIBLE)
    }

    // ------------------------------------------------------------------
    // SafetyMonitor blockers
    // ------------------------------------------------------------------

    private fun assess(
        sessionClosed: Boolean = false,
        worldSpawned: Boolean = true,
        position: Vec3? = Vec3(0f, 0f, 0f),
        lastPositionAtMs: Long = System.currentTimeMillis(),
        safetyHold: Boolean = false,
        emergencyStopped: Boolean = false,
        health: Float? = 20f,
        manualOverrideActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        maxHealth: Float = 20f,
    ): SafetyMonitor.SafetyAssessment =
        SafetyMonitor(criticalHealth = 6f, maxHealth = maxHealth).assess(
            sessionClosed = sessionClosed,
            worldSpawned = worldSpawned,
            position = position,
            lastPositionAtMs = lastPositionAtMs,
            safetyHold = safetyHold,
            emergencyStopped = emergencyStopped,
            health = health,
            manualOverrideActive = manualOverrideActive,
            nowMs = nowMs,
        )

    @Test
    fun `safetyMonitor safe when all clear`() {
        val result = assess()
        assertThat(result.safe).isTrue()
        assertThat(result.blockers).isEmpty()
    }

    @Test
    fun `safetyMonitor reports stale_position when position never updated`() {
        val result = assess(lastPositionAtMs = 0L, nowMs = 100000)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("stale_position")
    }

    @Test
    fun `safetyMonitor reports stale_position when older than 7000 ms`() {
        val now = System.currentTimeMillis()
        val result = assess(lastPositionAtMs = now - 8000, nowMs = now)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("stale_position")
    }

    @Test
    fun `safetyMonitor is fresh within 7000 ms`() {
        val now = System.currentTimeMillis()
        val result = assess(lastPositionAtMs = now - 1000, nowMs = now)
        assertThat(result.blockers).doesNotContain("stale_position")
    }

    @Test
    fun `safetyMonitor reports critical_health at absolute threshold`() {
        val result = assess(health = 6f)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("critical_health")
    }

    @Test
    fun `safetyMonitor reports critical_health below threshold`() {
        val result = assess(health = 3f)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("critical_health")
    }

    @Test
    fun `safetyMonitor reports critical_health at 35% ratio`() {
        // 7 / 20 = 0.35 -> critical
        val result = assess(health = 7f, maxHealth = 20f)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("critical_health")
    }

    @Test
    fun `safetyMonitor is safe at health above threshold and ratio`() {
        // 8 / 20 = 0.40 > 0.35, and 8 > 6
        val result = assess(health = 8f)
        assertThat(result.blockers).doesNotContain("critical_health")
    }

    @Test
    fun `safetyMonitor reports world_not_spawned`() {
        val result = assess(worldSpawned = false)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("world_not_spawned")
    }

    @Test
    fun `safetyMonitor reports position_unknown`() {
        val result = assess(position = null)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("position_unknown")
    }

    @Test
    fun `safetyMonitor reports manual_override_active`() {
        val result = assess(manualOverrideActive = true)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("manual_override_active")
    }

    @Test
    fun `safetyMonitor reports emergency_stopped`() {
        val result = assess(emergencyStopped = true)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("emergency_stopped")
    }

    @Test
    fun `safetyMonitor reports session_closed`() {
        val result = assess(sessionClosed = true)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("session_closed")
    }

    @Test
    fun `safetyMonitor reports safety_hold`() {
        val result = assess(safetyHold = true)
        assertThat(result.safe).isFalse()
        assertThat(result.blockers).contains("safety_hold")
    }

    // ------------------------------------------------------------------
    // Gate: emergency stop + confirmation flow
    // ------------------------------------------------------------------

    @Test
    fun `gate DENIED when emergency stopped even if confirmed`() {
        val mine = GameplayPlanner.plan(GameplayPlanner.VERSION, "mine", "stone")
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = true, emergencyStopped = true)))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate DENIED when emergency stopped and manual override`() {
        assertThat(GameplayActionGate.evaluate(readyPlan, ctx(emergencyStopped = true, manualOverrideActive = true)))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }

    @Test
    fun `gate ELIGIBLE after confirmation for consequential action`() {
        val mine = GameplayPlanner.plan(GameplayPlanner.VERSION, "mine", "stone")
        assertThat(mine.requiresConfirmation).isTrue()
        // Not confirmed -> AWAITING_CONFIRMATION
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = false)))
            .isEqualTo(GameplayActionGate.Decision.AWAITING_CONFIRMATION)
        // Confirmed -> ELIGIBLE
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = true)))
            .isEqualTo(GameplayActionGate.Decision.ELIGIBLE)
    }

    @Test
    fun `gate DENIED for consequential action when not confirmed and emergency stopped`() {
        val mine = GameplayPlanner.plan(GameplayPlanner.VERSION, "mine", "stone")
        assertThat(GameplayActionGate.evaluate(mine, ctx(userConfirmed = false, emergencyStopped = true)))
            .isEqualTo(GameplayActionGate.Decision.DENIED)
    }
}
