package com.nexo.app.auth

import android.content.Context
import android.util.Log
import com.google.gson.JsonObject
import com.nexo.app.model.AppConfig
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxLoginInfo
import com.nexo.app.model.XboxTokens
import net.lenni0451.commons.httpclient.HttpClient
import net.raphimc.minecraftauth.MinecraftAuth
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager
import net.raphimc.minecraftauth.extra.realms.model.RealmsServer
import net.raphimc.minecraftauth.extra.realms.service.impl.BedrockRealmsService
import net.raphimc.minecraftauth.msa.data.MsaConstants
import net.raphimc.minecraftauth.msa.model.MsaApplicationConfig
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode
import net.raphimc.minecraftauth.msa.model.MsaToken
import net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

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

        XboxLoginInfo(
            deviceCode = deviceCode.deviceCode,
            userCode = deviceCode.userCode,
            verificationUri = deviceCode.verificationUri,
            expiresIn = deviceCode.expireTimeMs - System.currentTimeMillis(),
            interval = deviceCode.intervalMs
        )
    }

    override suspend fun completeDeviceCodeLogin(deviceCode: String): XboxTokens = withContext(Dispatchers.IO) {
        val dc = pendingDeviceCode
            ?: run {
                val service = DeviceCodeMsaAuthService(httpClient, defaultAppConfig) { }
                val code = service.requestDeviceCode()
                deviceCodeService = service
                pendingDeviceCode = code
                code
            }

        val msaToken = deviceCodeService!!.getToken(dc)
        val mgr = BedrockAuthManager.create(httpClient, gameVersion).login(msaToken)
        _authManager = mgr
        deviceCodeService = null
        pendingDeviceCode = null

        tokensFromManager(mgr)
    }

    override suspend fun refreshTokens(refreshToken: String): XboxTokens = withContext(Dispatchers.IO) {
        val mgr = BedrockAuthManager.create(httpClient, gameVersion).login(refreshToken)
        _authManager = mgr
        val msaToken = mgr.msaToken.getUpToDate()
        XboxTokens(
            accessToken = msaToken.accessToken,
            refreshToken = msaToken.refreshToken ?: "",
            expiresAtMs = msaToken.expireTimeMs,
        )
    }

    override suspend fun listRealmsWorlds(accessToken: String): List<RealmsWorld> = withContext(Dispatchers.IO) {
        requireAuthManager()
        val xstsToken = _authManager!!.realmsXstsToken
        val realmsService = BedrockRealmsService(httpClient, gameVersion, xstsToken)
        val servers = realmsService.getWorlds()
        servers.map { server: RealmsServer ->
            realmsService.joinWorld(server) // ensure join info is resolved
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
        // Prime the session token so it is ready to use.
        _authManager!!.minecraftSession.getUpToDate()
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
        val profile = mgr.xboxUserProfile.getCached()
        val multiplayerToken = mgr.minecraftMultiplayerToken.getCached()
        val mcSession = mgr.minecraftSession.getCached() ?: mgr.minecraftSession.getUpToDate()

        return XboxTokens(
            accessToken = msaToken.accessToken,
            refreshToken = msaToken.refreshToken ?: "",
            expiresAtMs = msaToken.expireTimeMs,
            xboxLiveToken = xstsToken?.token,
            xboxLiveExpiresAtMs = xstsToken?.expireTimeMs ?: 0L,
            userHash = xstsToken?.userHash,
            gamertag = profile?.settings?.get("Gamertag"),
            xuid = multiplayerToken?.xuid,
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

    fun addListener(listener: AuthListener) = listeners.add(listener)
    fun removeListener(listener: AuthListener) = listeners.remove(listener)

    val getCurrentTokens: XboxTokens?
        get() = currentTokens

    /**
     * Load any stored auth state on startup. If a persisted [BedrockAuthManager]
     * JSON exists, it is restored and the session is marked authenticated.
     * Otherwise falls back to stored [XboxTokens].
     */
    suspend fun initialize() = withContext(dispatcher) {
        val restoredJson = tokenStorage.loadAuthJson()
        if (restoredJson != null) {
            adapter.restoreFromJson(com.google.gson.JsonParser.parseString(restoredJson).asJsonObject)
            currentTokens = extractTokens()
            if (currentTokens != null) {
                notifyAuthenticated(currentTokens!!)
            }
            return@withContext
        }
        // Fall back to legacy XboxTokens storage.
        currentTokens = tokenStorage.loadTokens()
        if (currentTokens != null) {
            notifyAuthenticated(currentTokens!!)
        }
    }

    /**
     * Begin the Microsoft/Xbox Live device-code login flow. Returns the info the UI
     * shows to the user (user code + verification URI) so they can complete it on
     * another device.
     */
    suspend fun beginLogin(): AuthResult = withContext(dispatcher) {
        return@withContext try {
            val loginInfo = adapter.startDeviceCodeLogin(config.xboxClientId)
            AuthResult.InProgress(loginInfo)
        } catch (e: Exception) {
            AuthResult.Failure(e)
        }
    }

    /**
     * Complete a device-code login by device code, persist tokens and auth state,
     * and notify listeners. Call this after the user has approved the code on the
     * Microsoft sign-in page.
     */
    suspend fun completeLogin(deviceCode: String): AuthResult = withContext(dispatcher) {
        return@withContext try {
            val tokens = adapter.completeDeviceCodeLogin(deviceCode)
            currentTokens = tokens
            tokenStorage.saveTokens(tokens)
            val json = adapter.toJson()
            if (json != null) {
                tokenStorage.saveAuthJson(json.toString())
            }
            notifyAuthenticated(tokens)
            AuthResult.Success(tokens)
        } catch (e: Exception) {
            AuthResult.Failure(e)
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
     * Sign out: clear tokens and notify listeners. Falls back to offline account
     * mode when [AppConfig.allowOfflineAccount] is true.
     */
    suspend fun signOut() = withContext(dispatcher) {
        adapter.signOut()
        currentTokens = null
        tokenStorage.clearTokens()
        tokenStorage.clearAuthJson()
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
