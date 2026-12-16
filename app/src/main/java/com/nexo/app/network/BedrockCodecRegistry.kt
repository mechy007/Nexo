package com.nexo.app.network

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.codec.v1001.Bedrock_v1001
import org.cloudburstmc.protocol.bedrock.codec.v2168.Bedrock_v2168
import org.cloudburstmc.protocol.bedrock.codec.v2169.Bedrock_v2169
import org.cloudburstmc.protocol.bedrock.codec.v2193.Bedrock_v2193
import org.cloudburstmc.protocol.bedrock.codec.v2225.Bedrock_v2225
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975

/**
 * Shared registry of Bedrock codecs keyed by protocol version.
 *
 * Replaces the hardcoded `Bedrock_v975.CODEC` / `Bedrock_v2225` checks that were
 * scattered across the transports, packet listener, action executor, and MPSD
 * route selection, so Nexo can match whatever Bedrock protocol version a
 * friend/server/LAN beacon advertises instead of assuming a single version.
 *
 * Supported protocol versions (from bedrock-codec 3.0.0.Beta14-SNAPSHOT):
 *   975   -> 1.26.20
 *   1001  -> 1.26.30
 *   2168  -> 1.26.40
 *   2169  -> 1.26.45
 *   2193  -> 1.26.50
 *   2225  -> 1.26.60
 */
object BedrockCodecRegistry {

    private val CODECS: Map<Int, BedrockCodec> = mapOf(
        975 to Bedrock_v975.CODEC,
        1001 to Bedrock_v1001.CODEC,
        2168 to Bedrock_v2168.CODEC,
        2169 to Bedrock_v2169.CODEC,
        2193 to Bedrock_v2193.CODEC,
        2225 to Bedrock_v2225.CODEC,
    )

    /** All supported protocol versions, sorted ascending. */
    val supportedVersions: List<Int> = CODECS.keys.sorted()

    /** Default protocol version used when none is specified (975 / 1.26.20). */
    const val DEFAULT_PROTOCOL_VERSION = 975

    /** The default codec (protocol 975 / Minecraft 1.26.20). */
    val defaultCodec: BedrockCodec = CODECS[DEFAULT_PROTOCOL_VERSION]!!

    /**
     * Returns the codec for [protocolVersion], or throws
     * [IllegalArgumentException] listing the supported versions when unknown.
     */
    fun codecFor(protocolVersion: Int): BedrockCodec =
        CODECS[protocolVersion] ?: throw IllegalArgumentException(
            "Unsupported Bedrock protocol version $protocolVersion (supported: $supportedVersions)"
        )

    /** True when [protocolVersion] has a registered codec. */
    fun isSupported(protocolVersion: Int): Boolean = CODECS.containsKey(protocolVersion)

    /** The Minecraft version string for [protocolVersion], or null if unsupported. */
    fun minecraftVersionFor(protocolVersion: Int): String? = CODECS[protocolVersion]?.minecraftVersion
}
