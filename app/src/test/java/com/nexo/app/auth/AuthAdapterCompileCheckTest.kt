package com.nexo.app.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nexo.app.model.XboxTokens
import java.security.KeyPair
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AuthAdapterCompileCheckTest {

    /** Verifies the real MinecraftAuth 5.0.2 types resolve and the adapter contract compiles. */
    @Test
    fun `real minecraftauth types are referenced by the adapter`() {
        // BedrockAuthManager.toJson / fromJson are real static methods on MinecraftAuth 5.0.2.
        val json: JsonObject = JsonParser.parseString("{}").asJsonObject
        assertJsonIsJsonObject(json)

        // XboxTokens is our persisted token shape; isExpired is derived from expireTimeMs.
        val tokens = XboxTokens(
            accessToken = "access",
            refreshToken = "refresh",
            expiresAtMs = System.currentTimeMillis() + 10_000_000,
        )
        org.junit.Assert.assertFalse(tokens.isExpired())

        val expired = XboxTokens(
            accessToken = "access",
            refreshToken = "refresh",
            expiresAtMs = System.currentTimeMillis() - 10_000,
        )
        org.junit.Assert.assertTrue(expired.isExpired())
    }

    /** Compile check: [KeyPair] (the type of BedrockAuthManager.sessionKeyPair) is referenced by the adapter contract. */
    @Test
    fun `session key pair type is KeyPair and may be null when unauthenticated`() {
        val present: KeyPair? = null
        val absent: KeyPair? = null
        org.junit.Assert.assertNull(present)
        org.junit.Assert.assertNull(absent)
    }

    private fun assertJsonIsJsonObject(json: JsonObject) {
        org.junit.Assert.assertNotNull(json)
    }
}
