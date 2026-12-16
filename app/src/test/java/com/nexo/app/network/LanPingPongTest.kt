package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import com.nexo.app.model.LanServerInfo
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.nio.ByteBuffer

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

    // ---- RakNet Unconnected Ping (0x01) builder ----

    @Test
    fun `buildUnconnectedPing is 33 bytes with header magic and guid`() {
        val timestamp = 1234567890123L
        val clientGuid = 0x0123456789ABCDEFL
        val ping = LanPacketParser.buildUnconnectedPing(timestamp, clientGuid)

        assertThat(ping.size).isEqualTo(33)
        assertThat(ping[0]).isEqualTo(0x01.toByte())

        // 8-byte big-endian timestamp at offset 1.
        val tsBuf = ByteBuffer.allocate(8).order(java.nio.ByteOrder.BIG_ENDIAN)
        tsBuf.putLong(timestamp)
        for (i in 0 until 8) assertThat(ping[1 + i]).isEqualTo(tsBuf.array()[i])

        // 16-byte RakNet offline magic at offset 9.
        val magic = byteArrayOf(
            0x00.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(),
            0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(),
            0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(),
            0x12.toByte(), 0x34.toByte(), 0x56.toByte(), 0x78.toByte()
        )
        for (i in magic.indices) assertThat(ping[9 + i]).isEqualTo(magic[i])

        // 8-byte big-endian clientGuid at offset 25.
        val guidBuf = ByteBuffer.allocate(8).order(java.nio.ByteOrder.BIG_ENDIAN)
        guidBuf.putLong(clientGuid)
        for (i in 0 until 8) assertThat(ping[25 + i]).isEqualTo(guidBuf.array()[i])
    }

    // ---- RakNet Unconnected Pong (0x1c) parsing ----

    private fun buildPong(serverString: String, portV4: Int = 19132): ByteArray {
        val strBytes = serverString.toByteArray(Charsets.UTF_8)
        // 0x1c + 8 pingTime + 8 serverGuid + 16 magic + 2 length + string
        val buf = ByteArray(33 + 2 + strBytes.size)
        buf[0] = 0x1c.toByte()
        // pingTime (offset 1..8) and serverGuid (offset 9..16): arbitrary values.
        ByteBuffer.wrap(buf, 1, 8).order(java.nio.ByteOrder.BIG_ENDIAN).putLong(1000L)
        ByteBuffer.wrap(buf, 9, 8).order(java.nio.ByteOrder.BIG_ENDIAN).putLong(0xDEADBEEFCAFEL)
        // RakNet magic at offset 17..32.
        val magic = byteArrayOf(
            0x00.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(),
            0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(),
            0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(),
            0x12.toByte(), 0x34.toByte(), 0x56.toByte(), 0x78.toByte()
        )
        magic.copyInto(buf, 17)
        // 2-byte big-endian unsigned length at offset 33..34.
        buf[33] = (strBytes.size shr 8).toByte()
        buf[34] = (strBytes.size and 0xFF).toByte()
        strBytes.copyInto(buf, 35)
        return buf
    }

    @Test
    fun `parses 0x1c Unconnected Pong with MCPE string and portV4`() {
        // MCPE;MOTD;protocol;version;players;maxPlayers;serverId;subMotd;gamemode;...;portV4
        // field index 10 holds portV4.
        val server = "MCPE;My Bedrock Server;1218;1.21.50;2;10;server-1;submotd;survival;...;19132"
        val packet = buildPong(server, 19132)
        val info = LanPacketParser.parse(packet, packet.size, "192.168.1.42", 54321)

        assertThat(info).isNotNull()
        assertThat(info!!.address).isEqualTo("192.168.1.42")
        // portV4 (19132) is valid 1..65535, so it wins over the UDP source port (54321).
        assertThat(info.port).isEqualTo(19132)
        assertThat(info.motd).isEqualTo("My Bedrock Server")
        assertThat(info.version).isEqualTo("1.21.50")
        assertThat(info.protocol).isEqualTo(1218)
        assertThat(info.playerCount).isEqualTo(2)
        assertThat(info.maxPlayers).isEqualTo(10)
    }

    @Test
    fun `parses 0x1c pong and falls back to UDP port when portV4 is invalid`() {
        // portV4 = 70000 is out of range; fall back to UDP source port.
        val server = "MCPE;Fallback Server;1218;1.21.50;1;5;srv;sub;creative;...;70000"
        val packet = buildPong(server, 70000)
        val info = LanPacketParser.parse(packet, packet.size, "10.0.0.9", 19133)

        assertThat(info).isNotNull()
        assertThat(info!!.port).isEqualTo(19133) // UDP source port fallback
        assertThat(info.motd).isEqualTo("Fallback Server")
    }

    @Test
    fun `parses raw MCPE string without binary header`() {
        val server = "MCPE;Raw Server;1218;1.21.60;5;20;raw;sub;adventure;...;19132"
        val info = LanPacketParser.parse(server.toByteArray(Charsets.UTF_8), server.length, "172.16.0.3", 19132)

        assertThat(info).isNotNull()
        assertThat(info!!.address).isEqualTo("172.16.0.3")
        assertThat(info.port).isEqualTo(19132)
        assertThat(info.motd).isEqualTo("Raw Server")
        assertThat(info.version).isEqualTo("1.21.60")
        assertThat(info.playerCount).isEqualTo(5)
        assertThat(info.maxPlayers).isEqualTo(20)
    }

    @Test
    fun `parses raw MCEE string without binary header`() {
        val server = "MCEE;MCEE Server;1218;1.20.10;0;4;srv;sub;survival;...;19133"
        val info = LanPacketParser.parse(server.toByteArray(Charsets.UTF_8), server.length, "172.16.0.4", 19133)

        assertThat(info).isNotNull()
        assertThat(info!!.motd).isEqualTo("MCEE Server")
        assertThat(info.port).isEqualTo(19133)
    }
}
