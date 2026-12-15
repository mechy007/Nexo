package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Unit tests for the shared Bedrock JWT / ECDH helpers in [BedrockJwtHelpers]. */
@RunWith(JUnit4::class)
class BedrockJwtHelpersTest {

    @Test
    fun `buildSelfSignedJwt produces ES384 JWT with x5u header and salt claim`() {
        val keyPair = EncryptionUtils.createKeyPair()
        val jwt = BedrockJwtHelpers.buildSelfSignedJwt(keyPair)

        val parts = jwt.split(".")
        assertThat(parts.size).isEqualTo(3)

        val headerJson = String(java.util.Base64.getUrlDecoder().decode(addPadding(parts[0])))
        assertThat(headerJson).contains("\"alg\":\"ES384\"")
        assertThat(headerJson).contains("\"typ\":\"JWT\"")
        assertThat(headerJson).contains("\"x5u\"")

        val payloadJson = String(java.util.Base64.getUrlDecoder().decode(addPadding(parts[1])))
        assertThat(payloadJson).contains("\"salt\"")
        assertThat(payloadJson).contains("\"sub\"")
        assertThat(payloadJson).contains("\"iss\":\"Nexo\"")
    }

    @Test
    fun `parseRemotePublicKey returns the EC public key embedded in the x5u header`() {
        val keyPair = EncryptionUtils.createKeyPair()
        val jwt = BedrockJwtHelpers.buildSelfSignedJwt(keyPair)

        val parsedKey = BedrockJwtHelpers.parseRemotePublicKey(jwt)
        assertThat(parsedKey.encoded).isEqualTo(keyPair.public.encoded)
    }

    @Test
    fun `parseSaltFromJwt returns non-empty base64-decoded salt bytes`() {
        val keyPair = EncryptionUtils.createKeyPair()
        val jwt = BedrockJwtHelpers.buildSelfSignedJwt(keyPair)

        val salt = BedrockJwtHelpers.parseSaltFromJwt(jwt)
        assertThat(salt.isNotEmpty()).isTrue()
    }

    @Test
    fun `buildSelfSignedJwt with worldNonce includes worldNonce claim`() {
        val keyPair = EncryptionUtils.createKeyPair()
        val jwt = BedrockJwtHelpers.buildSelfSignedJwt(keyPair, worldNonce = "abc123")

        val payloadJson = String(java.util.Base64.getUrlDecoder().decode(addPadding(jwt.split(".")[1])))
        assertThat(payloadJson).contains("\"worldNonce\":\"abc123\"")
    }

    private fun addPadding(s: String): String {
        return when (s.length % 4) {
            2 -> s + "=="
            3 -> s + "="
            else -> s
        }
    }
}
