package com.nexo.app.bot

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BotWorldStateTest {

    @Test
    fun `default state is empty and valid`() {
        val state = BotWorldState()
        assertThat(state.botId).isEmpty()
        assertThat(state.entityId).isEqualTo(0L)
        assertThat(state.health).isEqualTo(20f)
        assertThat(state.chatLog).isEmpty()
        assertThat(state.decisionLog).isEmpty()
        assertThat(state.nearbyEntities).isEmpty()
    }

    @Test
    fun `update replaces snapshot atomically`() {
        val store = BotWorldStateStore()
        store.update("bot_1") { it.copy(entityId = 7, health = 10f) }
        val state = store.stateFor("bot_1")
        assertThat(state.entityId).isEqualTo(7L)
        assertThat(state.health).isEqualTo(10f)
    }

    @Test
    fun `flowFor emits latest snapshot`() {
        val store = BotWorldStateStore()
        val flow = store.flowFor("bot_1")
        assertThat(flow.value.entityId).isEqualTo(0L)
        store.update("bot_1") { it.copy(entityId = 9) }
        assertThat(flow.value.entityId).isEqualTo(9L)
    }

    @Test
    fun `recordChat appends and bounds the ring buffer`() {
        val store = BotWorldStateStore()
        repeat(BotWorldStateLimits.MAX_CHAT_ENTRIES + 5) { i ->
            store.recordChat("bot_1", ChatEntry(message = "msg $i"))
        }
        val state = store.stateFor("bot_1")
        assertThat(state.chatLog.size).isEqualTo(BotWorldStateLimits.MAX_CHAT_ENTRIES)
        assertThat(state.chatLog.last().message).isEqualTo("msg ${BotWorldStateLimits.MAX_CHAT_ENTRIES + 4}")
        assertThat(state.chatLog.first().message).isEqualTo("msg 5")
    }

    @Test
    fun `recordDecision appends and bounds the ring buffer`() {
        val store = BotWorldStateStore()
        repeat(BotWorldStateLimits.MAX_DECISION_ENTRIES + 3) { i ->
            store.recordDecision("bot_1", DecisionEntry(action = "action $i"))
        }
        val state = store.stateFor("bot_1")
        assertThat(state.decisionLog.size).isEqualTo(BotWorldStateLimits.MAX_DECISION_ENTRIES)
    }

    @Test
    fun `setNearbyEntities tracks and bounds entities`() {
        val store = BotWorldStateStore()
        val entities = (1..70).map { i -> i.toLong() to EntityInfo(
            entityId = i.toLong(),
            runtimeEntityId = i.toLong(),
            position = Vec3(i.toFloat(), 0f, 0f),
        ) }.toMap()
        store.setNearbyEntities("bot_1", entities)
        val state = store.stateFor("bot_1")
        assertThat(state.nearbyEntities.size).isEqualTo(BotWorldStateLimits.MAX_NEARBY_ENTITIES)
        // First 64 entries retained (take behavior on map iteration order is insertion order).
        assertThat(state.nearbyEntities.keys).contains(64L)
    }

    @Test
    fun `remove clears state and flow`() {
        val store = BotWorldStateStore()
        store.update("bot_1") { it.copy(entityId = 5) }
        assertThat(store.stateFor("bot_1").entityId).isEqualTo(5L)
        store.remove("bot_1")
        assertThat(store.stateFor("bot_1").entityId).isEqualTo(0L)
    }

    @Test
    fun `entityInfo distanceTo`() {
        val a = EntityInfo(position = Vec3(0f, 0f, 0f))
        val b = EntityInfo(position = Vec3(3f, 4f, 0f))
        assertThat(a.position.distanceTo(b.position)).isWithin(1e-4f).of(5f)
    }

    @Test
    fun `Vec3 distanceTo zero for same point`() {
        assertThat(Vec3(1f, 2f, 3f).distanceTo(Vec3(1f, 2f, 3f))).isEqualTo(0f)
    }
}
