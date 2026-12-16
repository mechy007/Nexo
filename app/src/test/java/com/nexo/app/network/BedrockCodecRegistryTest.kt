package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.codec.v1001.Bedrock_v1001
import org.cloudburstmc.protocol.bedrock.codec.v2168.Bedrock_v2168
import org.cloudburstmc.protocol.bedrock.codec.v2169.Bedrock_v2169
import org.cloudburstmc.protocol.bedrock.codec.v2193.Bedrock_v2193
import org.cloudburstmc.protocol.bedrock.codec.v2225.Bedrock_v2225
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975
import com.nexo.app.testing.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Unit tests for [BedrockCodecRegistry]. */
@RunWith(JUnit4::class)
class BedrockCodecRegistryTest {

    @Test
    fun `codecFor returns the matching codec for every supported protocol version`() {
        val expected = mapOf(
            975 to Bedrock_v975.CODEC,
            1001 to Bedrock_v1001.CODEC,
            2168 to Bedrock_v2168.CODEC,
            2169 to Bedrock_v2169.CODEC,
            2193 to Bedrock_v2193.CODEC,
            2225 to Bedrock_v2225.CODEC,
        )
        for ((version, expectedCodec) in expected) {
            val codec: BedrockCodec = BedrockCodecRegistry.codecFor(version)
            assertThat(codec).isSameInstanceAs(expectedCodec)
            assertThat(codec.protocolVersion).isEqualTo(version)
        }
    }

    @Test
    fun `isSupported returns true for supported versions and false otherwise`() {
        assertThat(BedrockCodecRegistry.isSupported(975)).isTrue()
        assertThat(BedrockCodecRegistry.isSupported(2225)).isTrue()
        assertThat(BedrockCodecRegistry.isSupported(1218)).isFalse()
        assertThat(BedrockCodecRegistry.isSupported(0)).isFalse()
    }

    @Test
    fun `supportedVersions lists all supported versions`() {
        assertThat(BedrockCodecRegistry.supportedVersions)
            .containsExactly(975, 1001, 2168, 2169, 2193, 2225)
            .inOrder()
    }

    @Test
    fun `defaultCodec is the v975 codec`() {
        assertThat(BedrockCodecRegistry.defaultCodec).isSameInstanceAs(Bedrock_v975.CODEC)
        assertThat(BedrockCodecRegistry.defaultCodec.protocolVersion).isEqualTo(975)
    }

    @Test
    fun `codecFor throws for an unsupported protocol version`() {
        val thrown = assertThrows<IllegalArgumentException> {
            BedrockCodecRegistry.codecFor(1218)
        }
        assertThat(thrown.message).contains("1218")
        assertThat(thrown.message).contains("supported")
    }
}
