package com.nexo.app.bot

import java.util.concurrent.locks.ReentrantLock
import kotlin.math.roundToInt

/**
 * A 3D position in the Bedrock world, independent of the bedrock-codec
 * [org.cloudburstmc.protocol.bedrock.data.Vector3f] so [BotWorldState] stays
 * pure Kotlin and unit-testable without the networking dependency on the test
 * classpath.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    fun distanceTo(other: Vec3): Float = kotlin.math.sqrt(
        (x - other.x).toDouble() * (x - other.x) +
            (y - other.y).toDouble() * (y - other.y) +
            (z - other.z).toDouble() * (z - other.z)
    ).toFloat()
}

/**
 * Snapshot of one tracked entity (the bot itself or a nearby player/entity).
 */
data class EntityInfo(
    val entityId: Long = 0,
    val runtimeEntityId: Long = 0,
    val type: String = "",
    val position: Vec3 = Vec3(0f, 0f, 0f),
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val health: Float = 20f,
    val hunger: Float = 20f,
    val dimension: String = "",
    val gameMode: String = "survival",
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    fun isWithin(meters: Float, of: Vec3): Boolean = position.distanceTo(of) <= meters
}

/**
 * One line of the bounded in-game chat log.
 */
data class ChatEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String = "",      // player name / "system"
    val message: String = "",
    val type: String = "chat"     // "chat", "system", "whisper", "announcement", ...
)

/**
 * One entry in the AI decision log (what the brain observed and decided).
 */
data class DecisionEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String = "",      // "llm" or "rule"
    val observation: String = "", // compact summary fed to the brain
    val action: String = ""       // e.g. "say: hello", "walk_to: 10,64,-12"
)

/**
 * Immutable per-bot world-state snapshot. Produced by [BotWorldStateStore] and
 * consumed by the AI brain and UI. All fields default so a fresh bot has a valid
 * empty state before the first [StartGamePacket] arrives.
 */
data class BotWorldState(
    val botId: String = "",
    val sessionId: String = "",
    val entityId: Long = 0,
    val runtimeEntityId: Long = 0,
    val position: Vec3 = Vec3(0f, 0f, 0f),
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val health: Float = 20f,
    val hunger: Float = 20f,
    val dimension: String = "",
    val gameMode: String = "survival",
    val nearbyEntities: Map<Long, EntityInfo> = emptyMap(),
    val chatLog: List<ChatEntry> = emptyList(),
    val decisionLog: List<DecisionEntry> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Bounded capacity for the chat and decision logs, so long-running bots do not
 * grow unbounded in memory.
 */
object BotWorldStateLimits {
    const val MAX_CHAT_ENTRIES = 200
    const val MAX_DECISION_ENTRIES = 100
    const val MAX_NEARBY_ENTITIES = 64
}

/**
 * Holds a [StateFlow]-backed [BotWorldState] per active bot session.
 *
 * All updates run through [update] / [recordChat] / [recordDecision] so callers
 * (UI, brain, packet listener) never mutate state directly. All map access is
 * guarded by a synchronous [ReentrantLock] so packet, brain, and UI threads
 * cannot corrupt state. Using a plain lock (rather than kotlinx Mutex) keeps
 * all callers non-suspend and avoids re-entrancy deadlocks between
 * stateFor/update/recordChat/recordDecision.
 * Pure Kotlin — no Android or networking types — so it can be unit-tested on
 * the JVM.
 */
class BotWorldStateStore {

    private val states = mutableMapOf<String, BotWorldState>()
    private val flows = mutableMapOf<String, androidx.coroutines.flow.StateFlow<BotWorldState>>()
    private val lock = ReentrantLock()

    /** Runs [block] while holding the store lock. Reentrant (safe for nested calls). */
    private inline fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }

    /** Non-locking helper: returns or creates the snapshot for [botId]. */
    private fun stateForUnlocked(botId: String): BotWorldState = states.getOrPut(botId) {
        BotWorldState(botId = botId)
    }

    /** Returns the latest snapshot for a bot, or the empty default if unknown. */
    fun stateFor(botId: String): BotWorldState = withLock { stateForUnlocked(botId) }

    /** Returns a hot [StateFlow] emitting the current and future snapshots for a bot. */
    fun flowFor(botId: String): androidx.coroutines.flow.StateFlow<BotWorldState> = withLock {
        flows.getOrPut(botId) {
            androidx.coroutines.flow.MutableStateFlow(stateForUnlocked(botId))
                .let { flow ->
                    // Re-emit whenever the underlying snapshot is replaced.
                    flow.value = stateForUnlocked(botId)
                    flow
                }
        }
    }

    /** Atomically replaces the snapshot for [botId] with [builder(current)]. */
    fun update(botId: String, builder: (BotWorldState) -> BotWorldState) = withLock {
        val previous = stateForUnlocked(botId)
        val next = builder(previous)
        states[botId] = next
        flows.getOrPut(botId) {
            androidx.coroutines.flow.MutableStateFlow(next)
        }.value = next
    }

    /** Appends a chat entry to the bounded chat log. */
    fun recordChat(botId: String, entry: ChatEntry) = withLock {
        update(botId) { state ->
            val log = (state.chatLog + entry).takeLast(BotWorldStateLimits.MAX_CHAT_ENTRIES)
            state.copy(chatLog = log, updatedAtMs = entry.timestampMs)
        }
    }

    /** Appends an AI decision entry to the bounded decision log. */
    fun recordDecision(botId: String, entry: DecisionEntry) = withLock {
        update(botId) { state ->
            val log = (state.decisionLog + entry).takeLast(BotWorldStateLimits.MAX_DECISION_ENTRIES)
            state.copy(decisionLog = log, updatedAtMs = entry.timestampMs)
        }
    }

    /** Replaces the nearby-entities map (called by the packet listener on entity updates). */
    fun setNearbyEntities(botId: String, entities: Map<Long, EntityInfo>) = withLock {
        update(botId) { state ->
            state.copy(nearbyEntities = entities.take(BotWorldStateLimits.MAX_NEARBY_ENTITIES),
                updatedAtMs = System.currentTimeMillis())
        }
    }

    /** Removes a bot's state and flow (called on disconnect). */
    fun remove(botId: String) = withLock {
        states.remove(botId)
        flows.remove(botId)
    }
}
