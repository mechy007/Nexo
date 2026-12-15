package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import com.nexo.app.model.LanServerInfo
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LanPingPongTest {

    @Test
    fun `parses JSON Bedrock LAN response`() {
        val payload = """{"motd":"My Bedrock Server","version":"1.21.50","protocol":1218,"players":2,"maxPlayers":10}""".toByteArray()
        val info = LanPacketParser.parse(payload, payload.size, "192.168.1.42", 19132)

        assertThat(info).isNotNull()
        assertThat(info!!.address).isEqualTo("192.168.1.42")
        assertThat(info.port).isEqualTo(19132)
        assertThat(info.edition).isEqualTo("Bedrock")
        assertThat(info.motd).isEqualTo("My Bedrock Server")
        assertThat(info.version).isEqualTo("1.21.50")
        assertThat(info.protocol).isEqualTo(1218)
        assertThat(info.playerCount).isEqualTo(2)
        assertThat(info.maxPlayers).isEqualTo(10)
    }

    @Test
    fun `parses key-value Bedrock LAN response`() {
        val payload = "motd=Survival Realm;edition=Bedrock;protocol=1218;version=1.21.60;players=5;maxPlayers=20".toByteArray()
        val info = LanPacketParser.parse(payload, payload.size, "10.0.0.5", 19132)

        assertThat(info).isNotNull()
        assertThat(info!!.motd).isEqualTo("Survival Realm")
        assertThat(info.protocol).isEqualTo(1218)
        assertThat(info.playerCount).isEqualTo(5)
        assertThat(info.maxPlayers).isEqualTo(20)
    }

    @Test
    fun `returns null for too-short packet`() {
        val info = LanPacketParser.parse("hi".toByteArray(), 2, "1.2.3.4", 19132)
        assertThat(info).isNull()
    }

    @Test
    fun `returns null for unrecognized payload`() {
        val payload = "not-a-bedrock-packet".toByteArray()
        val info = LanPacketParser.parse(payload, payload.size, "1.2.3.4", 19132)
        assertThat(info).isNull()
    }

    @Test
    fun `clamps playerCount to maxPlayers`() {
        val payload = """{"motd":"x","players":99,"maxPlayers":5}""".toByteArray()
        val info = LanPacketParser.parse(payload, payload.size, "1.2.3.4", 19132)
        assertThat(info!!.playerCount).isEqualTo(5)
    }
}
