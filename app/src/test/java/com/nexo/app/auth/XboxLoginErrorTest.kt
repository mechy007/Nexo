package com.nexo.app.auth

import com.nexo.app.model.DeviceCodeInfo
import com.nexo.app.model.XboxLoginError
import com.nexo.app.model.XboxLoginErrorKind
import com.nexo.app.model.XboxTokens
import com.nexo.app.testing.assertThrows
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class XboxLoginErrorTest {

    // ---------- classifyLoginError ----------

    @Test
    fun `classifies XSTS 2148916233 as no_xbox_profile`() {
        val error = classifyLoginError(java.io.IOException("XSTS error: 2148916233"))
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.NoXboxProfile)
        assertThat(error.friendlyMessage).isEqualTo("This Microsoft account has no Xbox profile. Create one at xbox.com, then try again.")
    }

    @Test
    fun `classifies XSTS 2148916235 as region_blocked`() {
        val error = classifyLoginError(java.io.IOException("XSTS error: 2148916235"))
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.RegionBlocked)
    }

    @Test
    fun `classifies XSTS 2148916236 and 2148916237 as adult_verification`() {
        assertThat(classifyLoginError(java.io.IOException("XSTS error: 2148916236")).kind)
            .isEqualTo(XboxLoginErrorKind.AdultVerification)
        assertThat(classifyLoginError(java.io.IOException("XSTS error: 2148916237")).kind)
            .isEqualTo(XboxLoginErrorKind.AdultVerification)
    }

    @Test
    fun `classifies XSTS 2148916238 as child_account`() {
        val error = classifyLoginError(java.io.IOException("XSTS error: 2148916238"))
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.ChildAccount)
    }

    @Test
    fun `classifies expired code as code_expired`() {
        assertThat(classifyLoginError(java.io.IOException("device code expired")).kind)
            .isEqualTo(XboxLoginErrorKind.CodeExpired)
        assertThat(classifyLoginError(java.io.IOException("user_code expired")).kind)
            .isEqualTo(XboxLoginErrorKind.CodeExpired)
        assertThat(classifyLoginError(java.io.IOException("expired_token")).kind)
            .isEqualTo(XboxLoginErrorKind.CodeExpired)
    }

    @Test
    fun `classifies network errors as network`() {
        assertThat(classifyLoginError(java.net.UnknownHostException("ENOTFOUND")).kind)
            .isEqualTo(XboxLoginErrorKind.Network)
        assertThat(classifyLoginError(java.io.IOException("ECONNREFUSED")).kind)
            .isEqualTo(XboxLoginErrorKind.Network)
        assertThat(classifyLoginError(java.io.IOException("ETIMEDOUT")).kind)
            .isEqualTo(XboxLoginErrorKind.Network)
    }

    @Test
    fun `classifies unknown errors as unknown`() {
        val error = classifyLoginError(java.io.IOException("something unexpected"))
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.Unknown)
        assertThat(error.friendlyMessage).isEqualTo("Xbox sign-in failed.")
    }

    @Test
    fun `classifies cancellation as cancelled`() {
        val error = classifyLoginError(CancellationException("sign-in cancelled"))
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.Cancelled)
        assertThat(error.friendlyMessage).isEqualTo("Sign-in was cancelled.")
    }

    @Test
    fun `classifyLoginError does not crash when cause has a null message`() {
        // Previously describe() used cause.message!! which threw NPE on a null
        // message; it must degrade gracefully instead of crashing the caller.
        val error = classifyLoginError(NullPointerException())
        assertThat(error.kind).isEqualTo(XboxLoginErrorKind.Unknown)
        assertThat(error.friendlyMessage).isEqualTo("Xbox sign-in failed.")
        assertThat(error.cause).isNotNull()
    }

    @Test
    fun `preserves cause and friendly message is safe`() {
        val cause = java.io.IOException("XSTS error: 2148916233 with secret token abc123")
        val error = classifyLoginError(cause)
        assertThat(error.cause).isSameInstanceAs(cause)
        // Friendly message must not contain the raw body or tokens.
        assertThat(error.friendlyMessage).doesNotContain("abc123")
        assertThat(error.friendlyMessage).doesNotContain("2148916233")
    }

    // ---------- extractXboxCode ----------

    @Test
    fun `extracts numeric Xbox XErr code from error text`() {
        assertThat(extractXboxCode(java.io.IOException("XErr: 2148916233")))
            .isEqualTo("2148916233")
    }

    @Test
    fun `extractXboxCode returns null when no XErr code present`() {
        assertThat(extractXboxCode(java.io.IOException("network failure"))).isNull()
    }

    // ---------- xbl3AuthHeader ----------

    @Test
    fun `xbl3AuthHeader produces the expected XBL3 header format`() {
        val header = xbl3AuthHeader("uhs-123", "token-456")
        assertThat(header).isEqualTo("XBL3.0 x=uhs-123;token-456")
    }

    @Test
    fun `xbl3AuthHeader uses the Xbox Live XSTS token (not the MSA access token)`() {
        val header = xbl3AuthHeader("uhs-123", "xsts-xboxlive-token-abc")
        assertThat(header).isEqualTo("XBL3.0 x=uhs-123;xsts-xboxlive-token-abc")
        // The header must not contain the MSA access token.
        assertThat(header).doesNotContain("access-token")
    }

    // ---------- validateDeviceCodeUri ----------

    @Test
    fun `validates the standard microsoft link device-code URI`() {
        val info = validateDeviceCodeUri("https://microsoft.com/link", "ABCD-1234")
        assertThat(info.userCode).isEqualTo("ABCD-1234")
        assertThat(info.verificationUri).isEqualTo("https://microsoft.com/link")
    }

    @Test
    fun `validates the www microsoft devicelogin device-code URI`() {
        val info = validateDeviceCodeUri("https://www.microsoft.com/devicelogin", "WXYZ-9999")
        assertThat(info.userCode).isEqualTo("WXYZ-9999")
        assertThat(info.verificationUri).isEqualTo("https://www.microsoft.com/devicelogin")
    }

    @Test
    fun `rejects non-HTTPS verification URI`() {
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("http://microsoft.com/link", "ABCD-1234") }
    }

    @Test
    fun `rejects non-microsoft host`() {
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://example.com/link", "ABCD-1234") }
    }

    @Test
    fun `rejects unexpected path`() {
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://microsoft.com/login", "ABCD-1234") }
    }

    @Test
    fun `rejects blank user code`() {
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://microsoft.com/link", "") }
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://microsoft.com/link", null) }
    }

    @Test
    fun `rejects user code that is too short or too long`() {
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://microsoft.com/link", "ABC") }
        assertThrows<IllegalArgumentException> { validateDeviceCodeUri("https://microsoft.com/link", "A".repeat(17)) }
    }

    // ---------- extractXboxIdentity ----------

    @Test
    fun `extractXboxIdentity returns xuid and gamertag from tokens`() {
        val tokens = XboxTokens(
            accessToken = "at", refreshToken = "rt", expiresAtMs = 9999999999999L,
            userHash = "uhs", gamertag = "Player1", xuid = "2533274802234567",
        )
        val (xuid, gamertag) = extractXboxIdentity(tokens)
        assertThat(xuid).isEqualTo("2533274802234567")
        assertThat(gamertag).isEqualTo("Player1")
    }

    @Test
    fun `extractXboxIdentity returns nulls when absent`() {
        val tokens = XboxTokens(accessToken = "at", refreshToken = "rt", expiresAtMs = 1L)
        val (xuid, gamertag) = extractXboxIdentity(tokens)
        assertThat(xuid).isNull()
        assertThat(gamertag).isNull()
    }

    // ---------- verifyBedrockIdentity ----------

    @Test
    fun `verifyBedrockIdentity returns true when XUID and gamertag match`() {
        assertThat(verifyBedrockIdentity(
            "2533274802234567", "Player1", "2533274802234567", "Player1")).isTrue()
    }

    @Test
    fun `verifyBedrockIdentity returns false when XUID differs`() {
        assertThat(verifyBedrockIdentity(
            "2533274802234567", "Player1", "999999999999999999", "Player1")).isFalse()
    }

    @Test
    fun `verifyBedrockIdentity returns false when gamertag differs`() {
        assertThat(verifyBedrockIdentity(
            "2533274802234567", "Player1", "2533274802234567", "Player2")).isFalse()
    }

    @Test
    fun `verifyBedrockIdentity returns false when XUID is not numeric or too long`() {
        assertThat(verifyBedrockIdentity("abc", "Player1", "abc", "Player1")).isFalse()
        assertThat(verifyBedrockIdentity("1".repeat(21), "Player1", "1".repeat(21), "Player1")).isFalse()
    }

    @Test
    fun `verifyBedrockIdentity returns false when either identity is blank`() {
        assertThat(verifyBedrockIdentity(null, "Player1", null, "Player1")).isFalse()
        assertThat(verifyBedrockIdentity("", "", "", "")).isFalse()
    }
}
