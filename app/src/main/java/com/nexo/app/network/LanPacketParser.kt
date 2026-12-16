package com.nexo.app.network

import com.nexo.app.model.LanServerInfo
import kotlin.math.min

/**
 * Parses Bedrock LAN server-list ping/pong packets into [LanServerInfo].
 *
 * Extracted from [LanDiscovery] so it can be unit-tested without Android APIs.
 * The exact Bedrock LAN beacon format is service-defined and unverified, so the
 * parsers below implement the commonly observed RakNet/LAN beacon shapes and
 * degrade gracefully. Validate against a real Bedrock server (compile-check item
 * LAN-01).
 */
object LanPacketParser {

    /** RakNet offline magic used in unconnected ping/pong packets. */
    private val RAKNET_MAGIC: ByteArray = byteArrayOf(
        0x00.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(),
        0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(), 0xfe.toByte(),
        0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(), 0xfd.toByte(),
        0x12.toByte(), 0x34.toByte(), 0x56.toByte(), 0x78.toByte()
    )

    /** Packet id for RakNet Unconnected Ping. */
    private const val PACKET_UNCONNECTED_PING: Byte = 0x01.toByte()
    /** Packet id for RakNet Unconnected Pong. */
    private const val PACKET_UNCONNECTED_PONG: Byte = 0x1c.toByte()

    /** Builds a RakNet Unconnected Ping (0x01) packet.
     *
     * Layout (33 bytes): 1 byte 0x01 + 8-byte big-endian timestamp + 16-byte
     * RakNet offline magic + 8-byte big-endian clientGuid.
     */
    fun buildUnconnectedPing(timestamp: Long, clientGuid: Long): ByteArray {
        val buffer = ByteArray(33)
        buffer[0] = PACKET_UNCONNECTED_PING
        writeLongBigEndian(buffer, 1, timestamp)
        RAKNET_MAGIC.copyInto(buffer, 9)
        writeLongBigEndian(buffer, 25, clientGuid)
        return buffer
    }

    /** Parse a raw UDP datagram payload into a [LanServerInfo], or null if unrecognized. */
    fun parse(payload: ByteArray, length: Int, address: String, port: Int): LanServerInfo? {
        // Guard against callers passing a length larger than the buffer so we never
        // read out of bounds on malformed/truncated datagrams.
        val safeLen = length.coerceIn(0, payload.size)
        if (safeLen < 1) return null

        // Binary RakNet Unconnected Pong (0x1c).
        if (payload[0] == PACKET_UNCONNECTED_PONG) {
            return parseUnconnectedPong(payload, safeLen, address, port)
        }

        // Raw MCPE / MCEE server string without the binary header (e.g. some
        // Bedrock implementations send just the text payload).
        val body = String(payload, 0, safeLen, Charsets.UTF_8).trim()
        if (body.startsWith("MCPE;") || body.startsWith("MCEE;")) {
            return parseMcpeServerString(body, address, port)
        }

        return parseJsonLan(body, address, port) ?: parseKvLan(body, address, port)
    }

    /** Parses a RakNet Unconnected Pong (0x1c) packet. */
    private fun parseUnconnectedPong(
        payload: ByteArray,
        safeLen: Int,
        address: String,
        udpPort: Int,
    ): LanServerInfo? {
        // 0x1c + 8 bytes pingTime + 8 bytes serverGuid + 16 bytes RakNet magic =
        // 33 bytes header before the length + server string.
        val headerLen = 1 + 8 + 8 + 16
        if (safeLen < headerLen + 2) return null

        // Verify the RakNet magic at offset 17.
        for (i in RAKNET_MAGIC.indices) {
            if (payload[headerLen - 16 + i] != RAKNET_MAGIC[i]) return null
        }

        // 2-byte big-endian unsigned length of the UTF-8 server string.
        val strLen = ((payload[headerLen].toInt() and 0xFF) shl 8) or (payload[headerLen + 1].toInt() and 0xFF)
        val strStart = headerLen + 2
        if (strStart + strLen > safeLen) return null

        val serverString = String(payload, strStart, strLen.toInt(), Charsets.UTF_8).trim()
        if (serverString.isEmpty()) return null

        // Standard Bedrock: MCPE;MOTD;protocol;version;players;maxPlayers;serverId;subMotd;gamemode;...;portV4
        return parseBedrockServerString(serverString, address, udpPort)
    }

    /** Parses a raw MCPE/MCEE server string. */
    private fun parseMcpeServerString(body: String, address: String, udpPort: Int): LanServerInfo? =
        parseBedrockServerString(body, address, udpPort)

    /** Parses a standard Bedrock server-list string: MCPE;MOTD;protocol;version;players;maxPlayers;... */
    private fun parseBedrockServerString(
        body: String,
        address: String,
        udpPort: Int,
    ): LanServerInfo? {
        val fields = body.split(";")
        if (fields.size < 2) return null
        val motd = fields[1].trim()
        if (motd.isEmpty()) return null

        val protocol = fields.getOrNull(2)?.toIntOrNull() ?: -1
        val version = fields.getOrNull(3) ?: "unknown"
        val players = fields.getOrNull(4)?.toIntOrNull() ?: 0
        val maxPlayers = fields.getOrNull(5)?.toIntOrNull() ?: 0

        // Field index 10 holds portV4 when present; fall back to the UDP source port otherwise.
        var port = udpPort
        fields.getOrNull(10)?.let { raw ->
            raw.trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let { port = it }
        }

        return LanServerInfo(
            address = address,
            port = port,
            edition = "Bedrock",
            protocol = protocol,
            version = version,
            motd = motd,
            playerCount = min(players, maxPlayers),
            maxPlayers = maxPlayers
        )
    }

    private fun parseJsonLan(body: String, address: String, port: Int): LanServerInfo? {
        val get = { key: String ->
            val idx = body.indexOf("\"$key\"", ignoreCase = true)
            if (idx < 0) null else {
                val colon = body.indexOf(':', idx)
                if (colon < 0) null else {
                    // Skip whitespace after the colon.
                    var pos = colon + 1
                    while (pos < body.length && body[pos].isWhitespace()) pos++
                    if (pos >= body.length) null else {
                        if (body[pos] == '"') {
                            // Quoted string value.
                            val start = pos + 1
                            val end = body.indexOf('"', start)
                            if (end < 0) null else body.substring(start, end)
                        } else {
                            // Unquoted value (number, true, false, null): read to , or }.
                            val start = pos
                            var end = start
                            while (end < body.length && body[end] != ',' && body[end] != '}' && !body[end].isWhitespace()) end++
                            if (end == start) null else body.substring(start, end)
                        }
                    }
                }
            }
        }
        val motd = get("motd") ?: return null
        val version = get("version") ?: "unknown"
        val protocol = (get("protocol") ?: "-1").toIntOrNull() ?: -1
        val players = (get("players") ?: "0").toIntOrNull() ?: 0
        val max = (get("maxPlayers") ?: "0").toIntOrNull() ?: 0
        return LanServerInfo(
            address = address,
            port = port,
            edition = "Bedrock",
            protocol = protocol,
            version = version,
            motd = motd,
            playerCount = min(players, max),
            maxPlayers = max
        )
    }

    private fun parseKvLan(body: String, address: String, port: Int): LanServerInfo? {
        val pairs = mutableMapOf<String, String>()
        for (pair in body.split(";")) {
            val eq = pair.indexOf('=')
            if (eq > 0) pairs[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
        }
        val motd = pairs["motd"] ?: return null
        return LanServerInfo(
            address = address,
            port = port,
            edition = pairs["edition"] ?: "Bedrock",
            protocol = (pairs["protocol"] ?: "-1").toIntOrNull() ?: -1,
            version = pairs["version"] ?: "unknown",
            motd = motd,
            playerCount = (pairs["players"] ?: "0").toIntOrNull() ?: 0,
            maxPlayers = (pairs["maxPlayers"] ?: "0").toIntOrNull() ?: 0
        )
    }

    /** Writes a long as 8 big-endian bytes into [buffer] at [offset]. */
    private fun writeLongBigEndian(buffer: ByteArray, offset: Int, value: Long) {
        var remaining = value
        for (i in 7 downTo 0) {
            buffer[offset + i] = (remaining and 0xFF).toByte()
            remaining = remaining.shr(8)
        }
    }
}
