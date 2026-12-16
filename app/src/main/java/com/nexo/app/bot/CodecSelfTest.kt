package com.nexo.app.bot

import io.netty.buffer.Unpooled
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import org.cloudburstmc.protocol.common.util.VarInts
import com.nexo.app.network.BedrockCodecRegistry
import com.nexo.app.network.LanPacketParser

/**
 * Offline codec self-test. Runs zero network I/O: encodes and decodes
 * [TextPacket] / [PlayerAuthInputPacket] through [Bedrock_v975] and exercises
 * [LanPacketParser.parse] with synthetic LAN beacon payloads.
 *
 * Returns a structured [CodecDiagnosticReport] the UI/service can surface.
 */
object CodecSelfTest {

    /** Result of the offline codec self-test. */
    data class CodecDiagnosticReport(
        /** TextPacket encode→decode round-trip succeeded and matched. */
        val textPacketRoundTrip: Boolean = false,
        /** PlayerAuthInputPacket encode→decode round-trip succeeded and matched. */
        val playerAuthInputRoundTrip: Boolean = false,
        /** LanPacketParser.parse produced a non-null result for a sample beacon. */
        val lanPacketParseOk: Boolean = false,
        /** Human-readable detail lines. */
        val details: List<String> = emptyList(),
        /** Error messages encountered (empty on success). */
        val errors: List<String> = emptyList(),
    ) {
        /** Overall pass/fail. */
        val overallOk: Boolean
            get() = textPacketRoundTrip && playerAuthInputRoundTrip && lanPacketParseOk && errors.isEmpty()
    }

    /** Run the full offline self-test and return the report. */
    fun runSelfTest(): CodecDiagnosticReport {
        val codec: BedrockCodec = BedrockCodecRegistry.defaultCodec
        val details = mutableListOf<String>()
        val errors = mutableListOf<String>()

        // ---- TextPacket round-trip ----
        var textOk = false
        try {
            val original = TextPacket().apply {
                this.type = TextPacket.Type.CHAT
                this.sourceName = "Nexo"
                setMessage("self-test ping")
            }
            val bytes = encodePacket(codec, original)
            details.add("TextPacket encoded to ${bytes.size} bytes")
            val decoded = decodePacket(codec, bytes) as? TextPacket
            if (decoded != null && decoded.sourceName == "Nexo" && decoded.message.toString() == "self-test ping") {
                textOk = true
                details.add("TextPacket round-trip OK")
            } else {
                errors.add("TextPacket round-trip mismatch: $decoded")
            }
        } catch (e: Exception) {
            errors.add("TextPacket round-trip failed: ${e.message}")
        }

        // ---- PlayerAuthInputPacket round-trip ----
        var inputOk = false
        try {
            val original = PlayerAuthInputPacket().apply {
                this.rotation = org.cloudburstmc.math.vector.Vector3f.from(0f, 0f, 0f)
                this.position = org.cloudburstmc.math.vector.Vector3f.from(1f, 64f, -2f)
                this.motion = org.cloudburstmc.math.vector.Vector2f.from(0.5f, 0f)
                this.tick = 7
            }
            val bytes = encodePacket(codec, original)
            details.add("PlayerAuthInputPacket encoded to ${bytes.size} bytes")
            val decoded = decodePacket(codec, bytes) as? PlayerAuthInputPacket
            if (decoded != null && decoded.tick == 7L) {
                inputOk = true
                details.add("PlayerAuthInputPacket round-trip OK")
            } else {
                errors.add("PlayerAuthInputPacket round-trip mismatch: $decoded")
            }
        } catch (e: Exception) {
            errors.add("PlayerAuthInputPacket round-trip failed: ${e.message}")
        }

        // ---- LanPacketParser.parse ----
        var lanOk = false
        try {
            val payload = """{"motd":"Test Server","version":"1.26.20","protocol":975,"players":2,"maxPlayers":10}""".toByteArray()
            val info = LanPacketParser.parse(payload, payload.size, "127.0.0.1", 19132)
            if (info != null && info.motd == "Test Server") {
                lanOk = true
                details.add("LanPacketParser.parse OK (motd=${info.motd})")
            } else {
                errors.add("LanPacketParser.parse returned null/unexpected: $info")
            }
        } catch (e: Exception) {
            errors.add("LanPacketParser.parse failed: ${e.message}")
        }

        return CodecDiagnosticReport(
            textPacketRoundTrip = textOk,
            playerAuthInputRoundTrip = inputOk,
            lanPacketParseOk = lanOk,
            details = details.toList(),
            errors = errors.toList(),
        )
    }

    // ------------------------------------------------------------------
    // Local encode/decode helpers (mirror BotActionExecutor / BotPacketListener)
    // ------------------------------------------------------------------

    private fun encodePacket(codec: BedrockCodec, packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket): ByteArray {
        val helper = codec.createHelper()
        val buf = Unpooled.buffer()
        return try {
            val packetClass: Class<org.cloudburstmc.protocol.bedrock.packet.BedrockPacket> =
                packet.javaClass as Class<org.cloudburstmc.protocol.bedrock.packet.BedrockPacket>
            val id = codec.getPacketDefinition(packetClass)?.id ?: return ByteArray(0)
            VarInts.writeUnsignedInt(buf, id)
            codec.tryEncode(helper, buf, packet)
            val bytes = ByteArray(buf.readableBytes())
            buf.readBytes(bytes)
            bytes
        } finally {
            buf.release()
        }
    }

    private fun decodePacket(codec: BedrockCodec, bytes: ByteArray): org.cloudburstmc.protocol.bedrock.packet.BedrockPacket? {
        if (bytes.isEmpty()) return null
        val buf = Unpooled.buffer(bytes.size)
        return try {
            buf.writeBytes(bytes)
            val id = VarInts.readUnsignedInt(buf).toInt()
            codec.tryDecode(codec.createHelper(), buf, id)
        } finally {
            buf.release()
        }
    }

    /** Alias for [runSelfTest], matching the UI-facing `CodecSelfTest.run()` call site. */
    fun run(): CodecDiagnosticReport = runSelfTest()
}
