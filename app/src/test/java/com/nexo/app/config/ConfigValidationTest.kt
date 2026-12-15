package com.nexo.app.config

import com.google.common.truth.Truth.assertThat
import com.nexo.app.model.AppConfig
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ConfigValidationTest {

    @Test
    fun `default offline config is valid`() {
        val config = AppConfig.Offline
        assertThat(config.isValid()).isEqualTo(com.nexo.app.model.ConfigValidationResult.Valid)
    }

    @Test
    fun `config with valid ports and client id is valid`() {
        val config = AppConfig(
            xboxClientId = "a1b2c3d4e5f6",
            lanBedrockPort = 19132,
            lanDiscoveryPort = 7551,
            maxConcurrentBots = 3,
        )
        assertThat(config.isValid()).isEqualTo(com.nexo.app.model.ConfigValidationResult.Valid)
    }

    @Test
    fun `bedrock port out of range is invalid`() {
        val config = AppConfig(lanBedrockPort = 0)
        assertThat(config.isValid())
            .isInstanceOf(com.nexo.app.model.ConfigValidationResult.Invalid::class.java)
    }

    @Test
    fun `discovery port out of range is invalid`() {
        val config = AppConfig(lanDiscoveryPort = 70000)
        val result = config.isValid()
        val invalid = result as com.nexo.app.model.ConfigValidationResult.Invalid
        assertThat(invalid.errors).contains("lanDiscoveryPort must be in 1..65535")
    }

    @Test
    fun `bedrock and discovery ports must differ`() {
        val config = AppConfig(lanBedrockPort = 19132, lanDiscoveryPort = 19132)
        val result = config.isValid()
        val invalid = result as com.nexo.app.model.ConfigValidationResult.Invalid
        assertThat(invalid.errors.any { it.contains("must differ") }).isTrue()
    }

    @Test
    fun `short client id is invalid`() {
        val config = AppConfig(xboxClientId = "abc", allowOfflineAccount = false)
        val result = config.isValid()
        val invalid = result as com.nexo.app.model.ConfigValidationResult.Invalid
        assertThat(invalid.errors.any { it.contains("client ID") }).isTrue()
    }

    @Test
    fun `maxConcurrentBots out of range is invalid`() {
        val config = AppConfig(maxConcurrentBots = 0)
        val result = config.isValid()
        val invalid = result as com.nexo.app.model.ConfigValidationResult.Invalid
        assertThat(invalid.errors.any { it.contains("maxConcurrentBots") }).isTrue()
    }

    @Test
    fun `requiresXboxLogin when no client id and offline disallowed`() {
        val config = AppConfig(xboxClientId = "", allowOfflineAccount = false)
        assertThat(config.requiresXboxLogin()).isTrue()
    }

    @Test
    fun `does not require xbox login when offline allowed`() {
        val config = AppConfig(xboxClientId = "", allowOfflineAccount = true)
        assertThat(config.requiresXboxLogin()).isFalse()
    }
}
