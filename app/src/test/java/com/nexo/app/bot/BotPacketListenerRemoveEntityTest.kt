package com.nexo.app.bot

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BotPacketListenerRemoveEntityTest {

    private fun entity(uniqueId: Long, runtimeId: Long) = EntityInfo(
        entityId = uniqueId,
        runtimeEntityId = runtimeId,
    )

    @Test
    fun `removeEntityFromMap removes by stored unique entity id even when keyed by runtime id`() {
        val entities = mapOf(
            101L to entity(uniqueId = 1L, runtimeId = 101L),
            202L to entity(uniqueId = 2L, runtimeId = 202L),
        )
        val remaining = BotPacketListener.removeEntityFromMap(entities, 1L)
        assertThat(remaining.keys).containsExactly(202L)
        assertThat(remaining[202L]?.entityId).isEqualTo(2L)
    }

    @Test
    fun `removeEntityFromMap removes by map key when it matches the unique id`() {
        val entities = mapOf(
            1L to entity(uniqueId = 10L, runtimeId = 1L),
            202L to entity(uniqueId = 2L, runtimeId = 202L),
        )
        val remaining = BotPacketListener.removeEntityFromMap(entities, 1L)
        assertThat(remaining.keys).containsExactly(202L)
    }

    @Test
    fun `removeEntityFromMap leaves map unchanged when nothing matches`() {
        val entities = mapOf(
            101L to entity(uniqueId = 1L, runtimeId = 101L),
        )
        val remaining = BotPacketListener.removeEntityFromMap(entities, 999L)
        assertThat(remaining).isEqualTo(entities)
    }
}
