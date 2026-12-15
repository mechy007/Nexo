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

    /** Parse a raw UDP datagram payload into a [LanServerInfo], or null if unrecognized. */
    fun parse(payload: ByteArray, length: Int, address: String, port: Int): LanServerInfo? {
        // Guard against callers passing a length larger than the buffer so we never
        // read out of bounds on malformed/truncated datagrams.
        val safeLen = length.coerceIn(0, payload.size)
        if (safeLen < 16) return null
        val body = String(payload, 0, safeLen, charset("UTF-8")).trim()

        return parseJsonLan(body, address, port) ?: parseKvLan(body, address, port)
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
}
