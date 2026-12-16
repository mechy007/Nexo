package com.nexo.app.auth

import android.content.Context
import android.util.Log
import com.google.gson.JsonObject
import com.nexo.app.model.AppConfig
import com.nexo.app.model.DeviceCodeInfo
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxLoginError
import com.nexo.app.model.XboxLoginErrorKind
import com.nexo.app.model.XboxLoginInfo
import com.nexo.app.model.XboxLoginPhase
import com.nexo.app.model.XboxTokens
import net.lenni0451.commons.httpclient.HttpClient
import net.raphimc.minecraftauth.MinecraftAuth
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager
import net.raphimc.minecraftauth.extra.realms.model.RealmsJoinInformation
import net.raphimc.minecraftauth.extra.realms.model.RealmsServer
import net.raphimc.minecraftauth.extra.realms.service.impl.BedrockRealmsService
import net.raphimc.minecraftauth.msa.data.MsaConstants
import net.raphimc.minecraftauth.msa.model.MsaApplicationConfig
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode
import net.raphimc.minecraftauth.msa.model.MsaToken
import net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.security.KeyPair
import java.util.regex.Pattern

private val XSTS_NO_XBOX_PROFILE = Pattern.compile("2148916233")
private val TAG = "Nexo.AuthManager"
private val XSTS_REGION_BLOCKED = Pattern.compile("2148916235")
private val XSTS_ADULT_VERIFICATION = Pattern.compile("214891623[67]")
private val XSTS_CHILD_ACCOUNT = Pattern.compile("2148916238")
private val CODE_EXPIRED = Pattern.compile("(device[_ ]?code|user[_ ]?code|code).*expired|expired.*code|expired_token", Pattern.CASE_INSENSITIVE)
private val NETWORK_ERROR = Pattern.compile("ENOTFOUND|ECONNREFUSED|ECONNRESET|ETIMEDOUT|EAI_AGAIN|fetch failed|network", Pattern.CASE_INSENSITIVE)
private val XBOX_CODE = Pattern.compile("\\b214\\d{7}\\b")

/**
 * Classify any Xbox Live / XSTS failure into a safe [XboxLoginErrorKind]. The
 * returned message is fixed text safe to show in the UI or log; the raw cause
 * (which may contain tokens or XSTS bodies) is preserved as the cause and must
 * never be logged verbatim.
 */
fun classifyLoginError(cause: Throwable?): XboxLoginError {
    if (cause is CancellationException) {
        return XboxLoginError(XboxLoginErrorKind.Cancelled, "Sign-in was cancelled.", cause)
    }
    val text = describe(cause)
    val kind = when {
        XSTS_NO_XBOX_PROFILE.matcher(text).find() -> XboxLoginErrorKind.NoXboxProfile
        XSTS_REGION_BLOCKED.matcher(text).find() -> XboxLoginErrorKind.RegionBlocked
        XSTS_ADULT_VERIFICATION.matcher(text).find() -> XboxLoginErrorKind.AdultVerification
        XSTS_CHILD_ACCOUNT.matcher(text).find() -> XboxLoginErrorKind.ChildAccount
        CODE_EXPIRED.matcher(text).find() -> XboxLoginErrorKind.CodeExpired
        NETWORK_ERROR.matcher(text).find() -> XboxLoginErrorKind.Network
        else -> XboxLoginErrorKind.Unknown
    }
    return XboxLoginError(kind, kind.friendlyMessage(), cause)
}

/** Friendly message for an error kind, safe to display. */
private fun XboxLoginErrorKind.friendlyMessage(): String = when (this) {
    XboxLoginErrorKind.InteractiveRequired -> "Sign-in is required."
    XboxLoginErrorKind.Cancelled -> "Sign-in was cancelled."
    XboxLoginErrorKind.CodeExpired -> "The sign-in code expired. Start sign-in again."
    XboxLoginErrorKind.NoXboxProfile -> "This Microsoft account has no Xbox profile. Create one at xbox.com, then try again."
    XboxLoginErrorKind.ChildAccount -> "This is a child account. An adult must add it to a Microsoft family group before it can play online."
    XboxLoginErrorKind.RegionBlocked -> "Xbox Live is not available in this account's region."
    XboxLoginErrorKind.AdultVerification -> "This account needs adult verification before it can use Xbox Live."
    XboxLoginErrorKind.Network -> "Network problem while contacting Microsoft. Check the connection and retry."
    XboxLoginErrorKind.Unknown -> "Xbox sign-in failed."
}

/** Extract a safe description of a throwable without logging its raw body. */
private fun describe(cause: Throwable?): String {
    if (cause == null) return "unknown error"
    return cause.message ?: cause::class.simpleName ?: "unknown error"
}

/** Extract a numeric Xbox XErr code from an error, if present. */
fun extractXboxCode(cause: Throwable?): String? {
    if (cause == null) return null
    val text = describe(cause)
    val m = XBOX_CODE.matcher(text)
    return if (m.find()) m.group(0) else null
}

/**
 * Validate a Microsoft device-code URI and user code. Mirrors MinePilot-AI's
 * `deviceCodeStatus`: HTTPS only, microsoft.com/www.microsoft.com host, /link
 * or /devicelogin path, and an alphanumeric userCode of 4-16 chars.
 *
 * Returns a [DeviceCodeInfo] safe to display, or throws [IllegalArgumentException]
 * if the URI/userCode is unexpected.
 */
fun validateDeviceCodeUri(verificationUri: String, userCode: String?): DeviceCodeInfo {
    if (verificationUri.isBlank()) throw IllegalArgumentException("Missing verification URI")
    try {
        val url = java.net.URI(verificationUri)
        if (url.scheme != "https") throw IllegalArgumentException("Non-HTTPS verification URI")
        if (url.userInfo != null) throw IllegalArgumentException("Verification URI has user info")
        val host = url.host ?: ""
        if (host != "microsoft.com" && host != "www.microsoft.com") {
            throw IllegalArgumentException("Unexpected verification host: $host")
        }
        val path = (url.path ?: "").lowercase()
        if (path != "/link" && path != "/devicelogin") {
            throw IllegalArgumentException("Unexpected verification path: $path")
        }
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw IllegalArgumentException("Malformed verification URI: $verificationUri")
    }
    if (userCode.isNullOrBlank() || !Pattern.compile("^[A-Z0-9-]{4,16}$", Pattern.CASE_INSENSITIVE).matcher(userCode).matches()) {
        throw IllegalArgumentException("Unexpected user code")
    }
    val safeUserCode = userCode
    return DeviceCodeInfo(
        userCode = safeUserCode,
        verificationUri = verificationUri,
        message = null,
    )
}

/**
 * Build the Xbox Live XBL3.0 authorization header from a UHS (user hash) and
 * token: `XBL3.0 x={uhs};{token}`. Used to authenticate Xbox Live calls
 * (PeopleHub, Profile, Presence, MPSD).
 */
fun xbl3AuthHeader(uhs: String, token: String): String = "XBL3.0 x=$uhs;$token"

/**
 * Extract the Xbox Live XUID and gamertag from persisted [XboxTokens]. Returns
 * null for either field when unavailable. Safe to log (no tokens).
 */
fun extractXboxIdentity(tokens: XboxTokens): Pair<String?, String?> = Pair(tokens.xuid, tokens.gamertag)

/**
 * Verify that a Bedrock identity (from the certificate chain / multiplayer
 * token) matches the Xbox Live profile identity (XUID + gamertag). Returns true
 * only when both XUID and gamertag agree.
 */
fun verifyBedrockIdentity(xboxXuid: String?, xboxGamertag: String?,
                          bedrockXuid: String?, bedrockGamertag: String?): Boolean {
    if (xboxXuid == null || xboxXuid.isBlank() || !Pattern.compile("^\\d{1,20}$").matcher(xboxXuid).matches()) {
        return false
    }
    if (bedrockXuid == null || bedrockXuid != xboxXuid) return false
    if (xboxGamertag == null || xboxGamertag.isBlank()) return false
    if (bedrockGamertag == null || bedrockGamertag != xboxGamertag) return false
    return true
}

/**
 * Result of an authentication attempt.
 */
sealed class AuthResult {
    data class Success(val tokens: XboxTokens) : AuthResult()
    data class InProgress(val loginInfo: XboxLoginInfo) : AuthResult()
    data class Failure(val exception: Throwable, val retryable: Boolean = true) : AuthResult()
    object OfflineAccount : AuthResult()
    data class RealmsList(val worlds: List<RealmsWorld>) : AuthResult()
}

/**
 * Listener for auth state changes.
 */
interface AuthListener {
    fun onAuthenticated(tokens: XboxTokens)
    fun onSignedOut()
    fun onAuthError(exception: Throwable)
}

/**
 * Adapter over net.raphimc:MinecraftAuth (BedrockAuthManager + Realms API).
 *
 * Wires the real [net.raphimc.minecraftauth.bedrock.BedrockAuthManager] with
 * device-code login, token refresh, Realms world listing, and JSON persistence
 * via [BedrockAuthManager.toJson] / [BedrockAuthManager.fromJson].
 */
interface MinecraftAuthAdapter {
    /** Begin a Microsoft/Xbox Live device-code login flow. */
    suspend fun startDeviceCodeLogin(clientId: String): XboxLoginInfo

    /** Complete a device-code login after the user approved the code. */
    suspend fun completeDeviceCodeLogin(deviceCode: String): XboxTokens

    /** Refresh access tokens using a refresh token. */
    suspend fun refreshTokens(refreshToken: String): XboxTokens

    /** List Minecraft Realms worlds accessible to the authenticated user. */
    suspend fun listRealmsWorlds(accessToken: String): List<RealmsWorld>

    /** Sign out / invalidate the current session. */
    suspend fun signOut()

    /** Persist the current auth manager to JSON, or null if not authenticated. */
    suspend fun toJson(): JsonObject?

    /** Restore a previously persisted auth manager from JSON. */
    suspend fun restoreFromJson(json: JsonObject)

    /** The underlying [BedrockAuthManager], or null if not authenticated. */
    val authManager: BedrockAuthManager?

    /**
     * The Bedrock session key pair bound to the authenticated session. Used to sign the LoginPacket
     * clientJwt (ES384) and to derive the ECDH encryption key. Null when not authenticated.
     * Refreshes automatically whenever the underlying [BedrockAuthManager] is replaced
     * (re-login / token refresh / restore).
     */
    val sessionKeyPair: KeyPair?

    /**
     * Resolve the [RealmsJoinInformation] (address + networkProtocol) for a single Realms world,
     * joining only that world (no N+1 join calls across the full list).
     */
    suspend fun joinRealmsWorld(worldId: Long): RealmsJoinInformation?
}

/**
 * Real adapter wrapping MinecraftAuth 5.0.2.
 *
 * All network-bound operations run on [Dispatchers.IO]; never block the Android
 * main thread.
 */
class MinecraftAuthAdapterImpl : MinecraftAuthAdapter {

    private val httpClient: HttpClient = MinecraftAuth.createHttpClient("Nexo/1.0")
    private val gameVersion = "1.26.20"
    private val defaultAppConfig = MsaApplicationConfig(
        MsaConstants.BEDROCK_ANDROID_TITLE_ID,
        MsaConstants.SCOPE_TITLE_AUTH
    )

    private var _authManager: BedrockAuthManager? = null
    private var deviceCodeService: DeviceCodeMsaAuthService? = null
    private var pendingDeviceCode: MsaDeviceCode? = null

    override val authManager: BedrockAuthManager?
        get() = _authManager

    override val sessionKeyPair: KeyPair?
        get() = _authManager?.sessionKeyPair

    override suspend fun joinRealmsWorld(worldId: Long): RealmsJoinInformation? = withContext(Dispatchers.IO) {
        requireAuthManager()
        val mgr = authManager ?: return@withContext null
        val xstsToken = mgr.realmsXstsToken
        val realmsService = BedrockRealmsService(httpClient, gameVersion, xstsToken)
        // Join only the selected world (one joinWorld call), then return its address + networkProtocol.
        val server = realmsService.getWorlds().firstOrNull { it.id == worldId }
            ?: return@withContext null
        realmsService.joinWorld(server)
    }

    override suspend fun startDeviceCodeLogin(clientId: String): XboxLoginInfo = withContext(Dispatchers.IO) {
        val config = if (clientId.isNotBlank()) {
            MsaApplicationConfig(clientId, MsaConstants.SCOPE_TITLE_AUTH)
        } else {
            defaultAppConfig
        }
        val service = DeviceCodeMsaAuthService(httpClient, config) { code ->
            pendingDeviceCode = code
        }
        val deviceCode = service.requestDeviceCode()
        pendingDeviceCode = deviceCode
        deviceCodeService = service

        // Validate the device-code URI and user code before returning them to the UI.
        validateDeviceCodeUri(deviceCode.verificationUri, deviceCode.userCode)

        XboxLoginInfo(
            deviceCode = deviceCode.deviceCode,
            userCode = deviceCode.userCode,
            verificationUri = deviceCode.verificationUri,
            expiresIn = deviceCode.expireTimeMs - System.currentTimeMillis(),
            interval = deviceCode.intervalMs,
            deviceCodeInfo = DeviceCodeInfo(
                userCode = deviceCode.userCode,
                verificationUri = deviceCode.verificationUri,
            ),
        )
    }

    override suspend fun completeDeviceCodeLogin(deviceCode: String): XboxTokens = withContext(Dispatchers.IO) {
        val dc = pendingDeviceCode
            ?: throw IllegalStateException("No pending device-code flow. Call startDeviceCodeLogin first.")

        // Validate the caller-supplied device code against the pending flow.
        if (dc.deviceCode != deviceCode && dc.userCode != deviceCode) {
            throw IllegalStateException("Device code does not match the pending sign-in flow.")
        }

        val msaToken = deviceCodeService?.getToken(dc)
            ?: throw IllegalStateException("No device-code service. Call startDeviceCodeLogin first.")
        val mgr = BedrockAuthManager.create(httpClient, gameVersion).login(msaToken)
        _authManager = mgr
        deviceCodeService = null
        pendingDeviceCode = null

        tokensFromManager(mgr)
    }

    override suspend fun refreshTokens(refreshToken: String): XboxTokens = withContext(Dispatchers.IO) {
        val mgr = BedrockAuthManager.create(httpClient, gameVersion).login(refreshToken)
        _authManager = mgr
        // Preserve all Xbox / Bedrock tokens (xboxLiveToken, userHash, gamertag, xuid,
        // mctoken, multiplayerToken) instead of dropping them.
        tokensFromManager(mgr)
    }

    override suspend fun listRealmsWorlds(accessToken: String): List<RealmsWorld> = withContext(Dispatchers.IO) {
        requireAuthManager()
        val mgr = authManager ?: throw IllegalStateException("No authenticated session.")
        val xstsToken = mgr.realmsXstsToken
        val realmsService = BedrockRealmsService(httpClient, gameVersion, xstsToken)
        val servers = realmsService.getWorlds()
        // NOTE: only call joinWorld() for the world the user actually joins (see joinRealmsWorld);
        // listing must not trigger a join request for every world (that was an N+1).
        servers.map { server: RealmsServer ->
            RealmsWorld(
                worldId = server.id,
                name = server.name ?: "Realm",
                owner = server.ownerName.orEmpty(),
                state = server.state,
                joinEnabled = server.isCompatible && !server.isExpired,
                lastModifiedMs = System.currentTimeMillis()
            )
        }
    }

    override suspend fun signOut() = withContext(Dispatchers.IO) {
        _authManager = null
        deviceCodeService = null
        pendingDeviceCode = null
    }

    override suspend fun toJson(): JsonObject? = withContext(Dispatchers.IO) {
        _authManager?.let { BedrockAuthManager.toJson(it) }
    }

    override suspend fun restoreFromJson(json: JsonObject): Unit = withContext(Dispatchers.IO) {
        _authManager = BedrockAuthManager.fromJson(httpClient, gameVersion, json)
        // Prime the session token so it is ready to use. Guard against a
        // restored payload that lacks a session so startup does not crash.
        _authManager?.minecraftSession?.getUpToDate()
        Unit
    }

    private fun requireAuthManager() {
        if (authManager == null) {
            throw IllegalStateException("No authenticated session. Call completeDeviceCodeLogin first.")
        }
    }

    private fun tokensFromManager(mgr: BedrockAuthManager): XboxTokens {
        val msaToken = mgr.msaToken.getCached() ?: mgr.msaToken.getUpToDate()
        val xstsToken = mgr.xboxLiveXstsToken.getCached() ?: mgr.xboxLiveXstsToken.getUpToDate()
        val profile = mgr.xboxUserProfile.getCached() ?: mgr.xboxUserProfile.getUpToDate()
        val multiplayerToken = mgr.minecraftMultiplayerToken.getCached() ?: mgr.minecraftMultiplayerToken.getUpToDate()
        val mcSession = mgr.minecraftSession.getCached() ?: mgr.minecraftSession.getUpToDate()
        val certChain = mgr.minecraftCertificateChain.getCached()

        val xuid = multiplayerToken?.xuid ?: profile?.id
        val gamertag = profile?.settings?.get("Gamertag")

        // Verify Bedrock identity matches the Xbox Live profile identity.
        // minecraftCertificateChain may not be populated when only minecraftMultiplayerToken
        // was fetched; in that case compare multiplayerToken.xuid with profile.id instead
        // so real logins don't crash with "Bedrock and Xbox Live identities differ".
        if (certChain != null) {
            if (!verifyBedrockIdentity(
                    xuid, gamertag,
                    certChain.identityXuid, certChain.identityDisplayName)) {
                throw IllegalStateException("Bedrock and Xbox Live identities differ")
            }
        } else {
            val profileId = profile?.id
            if (multiplayerToken?.xuid != null && profileId != null && multiplayerToken.xuid != profileId) {
                throw IllegalStateException("Bedrock and Xbox Live identities differ")
            }
        }

        return XboxTokens(
            accessToken = msaToken.accessToken,
            refreshToken = msaToken.refreshToken ?: "",
            expiresAtMs = msaToken.expireTimeMs,
            xboxLiveToken = xstsToken?.token,
            xboxLiveExpiresAtMs = xstsToken?.expireTimeMs ?: 0L,
            userHash = xstsToken?.userHash,
            gamertag = gamertag,
            xuid = xuid,
            mctoken = mcSession.authorizationHeader,
            multiplayerToken = multiplayerToken?.token,
        )
    }
}

/**
 * High-level auth manager: device-code login, token storage, offline account,
 * Realms world listing.
 *
 * Construct with [MinecraftAuthAdapter] injected; defaults to
 * [MinecraftAuthAdapterImpl] which wraps MinecraftAuth 5.0.2.
 */
class AuthManager(
    private val context: Context,
    val config: AppConfig,
    private val tokenStorage: TokenStorage,
    private val adapter: MinecraftAuthAdapter = MinecraftAuthAdapterImpl(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val listeners = mutableListOf<AuthListener>()
    private var currentTokens: XboxTokens? = null

    private val _loginPhase = MutableStateFlow<XboxLoginPhase>(XboxLoginPhase.SignedOut)
    /** Current device-code login phase, observed by the UI. */
    val loginPhase: kotlinx.coroutines.flow.StateFlow<XboxLoginPhase> = _loginPhase.asStateFlow()
    private val _loginError = MutableStateFlow<XboxLoginError?>(null)
    /** Last classified login error (safe message only — never tokens). */
    val loginError: kotlinx.coroutines.flow.StateFlow<XboxLoginError?> = _loginError.asStateFlow()

    fun addListener(listener: AuthListener) = listeners.add(listener)
    fun removeListener(listener: AuthListener) = listeners.remove(listener)

    val getCurrentTokens: XboxTokens?
        get() = currentTokens

    /** The Bedrock session key pair bound to the current authenticated session (refreshes on re-login/refresh). */
    val sessionKeyPair: KeyPair?
        get() = adapter.sessionKeyPair

    /**
     * Load any stored auth state on startup. If a persisted [BedrockAuthManager]
     * JSON exists, it is restored and the session is marked authenticated.
     * Otherwise falls back to stored [XboxTokens].
     */
    suspend fun initialize() = withContext(dispatcher) {
        try {
            val restoredJson = tokenStorage.loadAuthJson()
            if (restoredJson != null) {
                adapter.restoreFromJson(com.google.gson.JsonParser.parseString(restoredJson).asJsonObject)
                currentTokens = extractTokens()
                val tokens = currentTokens
                if (tokens != null) {
                    notifyAuthenticated(tokens)
                    _loginPhase.value = XboxLoginPhase.SignedIn
                }
                return@withContext
            }
            // Fall back to legacy XboxTokens storage.
            currentTokens = tokenStorage.loadTokens()
            val tokens = currentTokens
            if (tokens != null) {
                notifyAuthenticated(tokens)
                _loginPhase.value = XboxLoginPhase.SignedIn
            }
        } catch (e: Exception) {
            // Corrupted prefs / keystore failure must not crash startup.
            Log.w(TAG, "Failed to restore auth state on startup; starting signed out", e)
            currentTokens = null
            _loginPhase.value = XboxLoginPhase.SignedOut
        }
    }

    /**
     * Begin the Microsoft/Xbox Live device-code login flow. Returns the info the UI
     * shows to the user (user code + verification URI) so they can complete it on
     * another device.
     */
    suspend fun beginLogin(): AuthResult = withContext(dispatcher) {
        return@withContext try {
            _loginPhase.value = XboxLoginPhase.SigningIn
            _loginError.value = null
            val loginInfo = adapter.startDeviceCodeLogin(config.xboxClientId)
            _loginPhase.value = XboxLoginPhase.AwaitingCode
            AuthResult.InProgress(loginInfo)
        } catch (e: Exception) {
            val classified = classifyLoginError(e)
            _loginPhase.value = XboxLoginPhase.Failed
            _loginError.value = classified
            AuthResult.Failure(classified, retryable = classified.kind == XboxLoginErrorKind.Network)
        }
    }

    /**
     * Complete a device-code login by device code, persist tokens and auth state,
     * and notify listeners. Call this after the user has approved the code on the
     * Microsoft sign-in page.
     */
    suspend fun completeLogin(deviceCode: String): AuthResult = withContext(dispatcher) {
        return@withContext try {
            _loginPhase.value = XboxLoginPhase.SigningIn
            _loginError.value = null
            val tokens = adapter.completeDeviceCodeLogin(deviceCode)
            currentTokens = tokens
            tokenStorage.saveTokens(tokens)
            val json = adapter.toJson()
            if (json != null) {
                tokenStorage.saveAuthJson(json.toString())
            }
            _loginPhase.value = XboxLoginPhase.SignedIn
            notifyAuthenticated(tokens)
            AuthResult.Success(tokens)
        } catch (e: Exception) {
            val classified = classifyLoginError(e)
            _loginPhase.value = XboxLoginPhase.Failed
            _loginError.value = classified
            AuthResult.Failure(classified, retryable = classified.kind == XboxLoginErrorKind.Network)
        }
    }

    /**
     * Refresh the access token if it is expired. Returns the (possibly refreshed)
     * tokens or null if refresh fails / no tokens stored.
     */
    suspend fun ensureValidTokens(): XboxTokens? = withContext(dispatcher) {
        val tokens = currentTokens ?: tokenStorage.loadTokens()
        if (tokens == null) return@withContext null
        if (!tokens.isExpired()) return@withContext tokens
        val refreshed = adapter.refreshTokens(tokens.refreshToken)
        currentTokens = refreshed
        tokenStorage.saveTokens(refreshed)
        val json = adapter.toJson()
        if (json != null) {
            tokenStorage.saveAuthJson(json.toString())
        }
        notifyAuthenticated(refreshed)
        refreshed
    }

    /**
     * List Minecraft Realms worlds for the currently authenticated user.
     * Returns [AuthResult.RealmsList] with the worlds, or [AuthResult.Failure].
     */
    suspend fun listRealms(): AuthResult = withContext(dispatcher) {
        val tokens = ensureValidTokens() ?: return@withContext AuthResult.Failure(
            IllegalStateException("No authenticated session"), retryable = false
        )
        return@withContext try {
            val worlds = adapter.listRealmsWorlds(tokens.accessToken)
            AuthResult.RealmsList(worlds)
        } catch (e: Exception) {
            AuthResult.Failure(e)
        }
    }

    /**
     * Resolve the [RealmsJoinInformation] (address + networkProtocol) for a single Realms world,
     * joining only that world. Used by [connectRealms][com.nexo.app.network.BedrockBotClient.connectRealms]
     * to dispatch to the correct transport.
     */
    suspend fun joinRealmsWorld(worldId: Long): RealmsJoinInformation? = withContext(dispatcher) {
        adapter.joinRealmsWorld(worldId)
    }

    /**
     * Sign out: clear tokens and notify listeners. Falls back to offline account
     * mode when [AppConfig.allowOfflineAccount] is true.
     */
    suspend fun signOut() = withContext(dispatcher) {
        adapter.signOut()
        currentTokens = null
        tokenStorage.clearTokens()
        tokenStorage.clearAuthJson()
        _loginPhase.value = XboxLoginPhase.SignedOut
        _loginError.value = null
        notifySignedOut()
    }

    /**
     * Switch to offline account mode (no Xbox Live). Valid only when
     * [AppConfig.allowOfflineAccount].
     */
    suspend fun switchToOfflineAccount(): AuthResult = withContext(dispatcher) {
        if (!config.allowOfflineAccount) {
            return@withContext AuthResult.Failure(
                IllegalStateException("Offline accounts are disabled"), retryable = false
            )
        }
        currentTokens = null
        tokenStorage.clearTokens()
        tokenStorage.clearAuthJson()
        _loginPhase.value = XboxLoginPhase.SignedOut
        _loginError.value = null
        notifySignedOut()
        AuthResult.OfflineAccount
    }

    private fun extractTokens(): XboxTokens? {
        val mgr = adapter.authManager ?: return null
        val msaToken = mgr.msaToken.getCached()
        if (msaToken == null) return null
        val xstsToken = mgr.xboxLiveXstsToken.getCached()
        val profile = mgr.xboxUserProfile.getCached()
        val multiplayerToken = mgr.minecraftMultiplayerToken.getCached()
        val mcSession = mgr.minecraftSession.getCached()
        return XboxTokens(
            accessToken = msaToken.accessToken,
            refreshToken = msaToken.refreshToken ?: "",
            expiresAtMs = msaToken.expireTimeMs,
            xboxLiveToken = xstsToken?.token,
            xboxLiveExpiresAtMs = xstsToken?.expireTimeMs ?: 0L,
            userHash = xstsToken?.userHash,
            gamertag = profile?.settings?.get("Gamertag"),
            xuid = multiplayerToken?.xuid,
            mctoken = mcSession?.authorizationHeader,
            multiplayerToken = multiplayerToken?.token,
        )
    }

    private fun notifyAuthenticated(tokens: XboxTokens) {
        for (l in listeners.toList()) { l.onAuthenticated(tokens) }
    }

    private fun notifySignedOut() {
        for (l in listeners.toList()) { l.onSignedOut() }
    }

    fun flowTokens(): Flow<XboxTokens?> = flow {
        emit(currentTokens)
    }
}
