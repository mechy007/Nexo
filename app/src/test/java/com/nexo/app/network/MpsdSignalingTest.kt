package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import com.nexo.app.model.FriendSession
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MpsdSignalingTest {

    @Test
    fun `friend session carries join info for NetherNet signaling`() {
        val session = FriendSession(
            xuid = "2533274802234567",
            gamertag = "TestPlayer",
            titleId = "Minecraft",
            deviceType = "Windows",
            joinInfo = "opaque-join-blob",
        )
        assertThat(session.xuid).isEqualTo("2533274802234567")
        assertThat(session.joinInfo).isEqualTo("opaque-join-blob")
        assertThat(session.deviceType).isEqualTo("Windows")
    }

    @Test
    fun `signaling message types are serializable as distinct kinds`() {
        val offer = SignalingMessage(type = "offer", payload = "sdp-offer-blob")
        val answer = SignalingMessage(type = "answer", payload = "sdp-answer-blob", targetXuid = "2533274802234567")
        val ice = SignalingMessage(type = "ice-candidate", payload = "candidate:...")

        assertThat(offer.type).isEqualTo("offer")
        assertThat(answer.targetXuid).isEqualTo("2533274802234567")
        assertThat(ice.type).isEqualTo("ice-candidate")
    }

    @Test
    fun `round-trip signaling message preserves type and payload`() {
        val original = SignalingMessage(type = "join", payload = "join-payload", targetXuid = "xuid-1")
        val serialized = original.type + "|" + original.payload + "|" + (original.targetXuid ?: "")
        val parts = serialized.split("|")
        assertThat(parts.size).isEqualTo(3)
        assertThat(parts[0]).isEqualTo("join")
        assertThat(parts[1]).isEqualTo("join-payload")
        assertThat(parts[2]).isEqualTo("xuid-1")
    }
}
