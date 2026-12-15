package com.nexo.app.model

/**
 * Immutable configuration for the Nexo Bedrock / NetherNet client.
 *
 * All fields have sensible defaults so the app can run in "offline account"
 * mode without any Xbox Live credentials.
 */
data class AppConfig(
    /** Xbox Live / Minecraft client application ID (obtained from the developer dashboard). */
    val xboxClientId: String = "",
    /** Optional client secret for confidential clients (public clients may leave empty). */
    val xboxClientSecret: String = "",
    /** MPSD (session directory) endpoint used to resolve friend sessions. */
    val mpsdEndpoint: String = "https://sessiondirectory.xboxlive.com",
    /** NetherNet WebRTC signaling endpoint (WSS). */
    val nethernetSignalingUrl: String = "wss://signal.franchise.minecraft-services.net",
    /** UDP port Bedrock listens on for LAN ping/pong. */
    val lanBedrockPort: Int = 19132,
    /** UDP port used for LAN discovery broadcast. */
    val lanDiscoveryPort: Int = 7551,
    /** Multicast group used for LAN discovery (IPv4). */
    val lanMulticastGroup: String = "239.255.255.250",
    /** How long the MulticastLock is held while scanning (ms). */
    val multicastLockMs: Long = 10_000,
    /** Whether an offline (local-only) account is acceptable. */
    val allowOfflineAccount: Boolean = true,
    /** Maximum concurrent BedrockBotClient instances managed by the foreground service. */
    val maxConcurrentBots: Int = 5,
    /** Well-known Bedrock title ID used for presence/activity filtering (Minecraft). */
    val minecraftTitleId: String = "Minecraft",
    /** Maximum number of friend pages to walk when loading friends (100 per page). */
    val maxFriendPages: Int = 10,
    /** Timeout in ms for polling the world join nonce. */
    val worldNonceTimeoutMs: Long = 10_000,
) {
    companion object {
        /** Empty config used in offline mode. */
        val Offline = AppConfig(allowOfflineAccount = true)
    }

    fun isValid(): ConfigValidationResult {
        val errors = mutableListOf<String>()
        if (xboxClientId.isNotBlank() && xboxClientId.length < 8) {
            errors.add("xboxClientId looks too short to be a valid client ID")
        }
        if (lanBedrockPort !in 1..65535) {
            errors.add("lanBedrockPort must be in 1..65535")
        }
        if (lanDiscoveryPort !in 1..65535) {
            errors.add("lanDiscoveryPort must be in 1..65535")
        }
        if (lanBedrockPort == lanDiscoveryPort) {
            errors.add("lanBedrockPort and lanDiscoveryPort must differ")
        }
        if (multicastLockMs <= 0) {
            errors.add("multicastLockMs must be positive")
        }
        if (maxConcurrentBots <= 0 || maxConcurrentBots > 20) {
            errors.add("maxConcurrentBots must be in 1..20")
        }
        if (maxFriendPages <= 0 || maxFriendPages > 50) {
            errors.add("maxFriendPages must be in 1..50")
        }
        if (worldNonceTimeoutMs <= 0 || worldNonceTimeoutMs > 60_000) {
            errors.add("worldNonceTimeoutMs must be in 1..60000")
        }
        return if (errors.isEmpty()) ConfigValidationResult.Valid else ConfigValidationResult.Invalid(errors)
    }

    /** Xbox login is required only when there is no client id and offline accounts are not allowed. */
    fun requiresXboxLogin(): Boolean = xboxClientId.isBlank() && !allowOfflineAccount
}

/** Result of validating [AppConfig]. */
sealed class ConfigValidationResult {
    object Valid : ConfigValidationResult()
    data class Invalid(val errors: List<String>) : ConfigValidationResult()
}

/** A discovered LAN Bedrock server (server list ping response). */
data class LanServerInfo(
    val address: String,
    val port: Int,
    val edition: String,        // e.g. "Bedrock"
    val protocol: Int,
    val version: String,
    val motd: String,
    val playerCount: Int,
    val maxPlayers: Int,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Xbox Live device-code login phase. Mirrors MinePilot-AI's login phase state
 * machine so the UI can render a consistent sign-in experience.
 */
enum class XboxLoginPhase {
    SignedOut,
    SigningIn,
    AwaitingCode,
    SignedIn,
    Failed,
}

/**
 * Safe-to-display Xbox Live sign-in error kind. The friendly message never
 * contains tokens or raw SDK bodies — see [XboxLoginError.friendlyMessage].
 */
enum class XboxLoginErrorKind {
    InteractiveRequired,
    Cancelled,
    CodeExpired,
    NoXboxProfile,
    ChildAccount,
    RegionBlocked,
    AdultVerification,
    Network,
    Unknown,
}

/**
 * Xbox Live sign-in error. The message is fixed/friendly text safe to show in
 * the UI or log; the raw cause is available via [cause] but must never be logged
 * verbatim (it may contain tokens or XSTS bodies).
 */
class XboxLoginError(
    val kind: XboxLoginErrorKind,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    /** Fixed, safe user-facing message for [kind]. */
    val friendlyMessage: String
        get() = when (kind) {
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
}

/** Result of resolving a Microsoft device-code response. */
data class DeviceCodeInfo(
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String? = null,
    val message: String? = null,
)

/** The slice of the Xbox Live auth flow Nexo needs for device-code login. */
interface XboxAuthflowLike {
    /** Obtain an Xbox token (blocks until done; call on [Dispatchers.IO]). */
    fun getXboxToken(): Any
}

/** Factory for an Xbox authflow, given a username, cache dir, and device-code callback. */
typealias XboxAuthflowFactory = (username: String, cacheDir: String, onCode: (RawDeviceCode) -> Unit) -> XboxAuthflowLike

/** Raw device-code response from Microsoft (untyped fields). */
data class RawDeviceCode(
    val userCode: String? = null,
    val verificationUri: String? = null,
    val verificationUriComplete: String? = null,
    val message: String? = null,
)

/** Result of an Xbox Live device-code login shown to the user. */
data class XboxLoginInfo(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresIn: Long,
    val interval: Long,
    val deviceCodeInfo: DeviceCodeInfo? = null,
)

/**
 * Presence + title state for one Xbox Live friend, computed from the profile
 * and presence batch responses.
 */
data class FriendPresence(
    val xuid: String,
    val gamertag: String,
    /** Online / Away / Offline / Unknown. */
    val state: String,
    /** True when the friend has an active Minecraft title. */
    val minecraftActive: Boolean,
    /** Sort key: Minecraft-active friends first, then by presence order, then gamertag. */
    val sortKey: Int = 0,
)

/**
 * One entry in [SupportedConnections], describing a supported signaling route
 * to a friend world. See [selectFriendWorldConnection].
 */
data class SupportedConnection(
    val connectionType: Int,
    val pmsgId: String? = null,       // JSON-RPC peer player messaging ID (UUID)
    val netherNetId: String? = null,  // legacy NetherNet ID (uint64 as string)
)

/** Resolved friend-world connection route. */
data class FriendWorldRoute(
    val connectionType: Int,
    /** NetherNet ID as a string (uint64). */
    val networkId: String?,
    /** Peer player ID (PmsgId) for JSON-RPC, or NetherNet ID for legacy. */
    val peerId: String?,
    val signallingProtocol: String, // "jsonrpc" | "legacy"
    /** Target Bedrock protocol version (2225 for Minecraft 1.26.20). */
    val targetProtocol: Int = 2225,
)

/**
 * An Xbox Live friend session that can be joined via NetherNet, extended with
 * presence and MPSD session information discovered during friend discovery.
 */
data class FriendSession(
    val xuid: String,
    val gamertag: String,
    val titleId: String,
    val deviceType: String,     // e.g. "Windows", "Xbox", "PlayStation"
    val joinInfo: String,       // opaque blob passed to NetherNet signaling
    val lastSeenMs: Long = System.currentTimeMillis(),
    /** Current presence (Online / Away / Offline / Unknown). */
    val presence: String = "Unknown",
    /** True when the friend has an active Minecraft title. */
    val minecraftActive: Boolean = false,
    /** MPSD activity handle / session id for the friend's joinable world. */
    val sessionId: String? = null,
    /** The friend's XUID (host XUID) used for exact session matching. */
    val hostXuid: String? = null,
    /** Serialized SupportedConnections from the session custom properties. */
    val supportedConnections: List<SupportedConnection> = emptyList(),
    /** Resolved connection route (populated after route selection). */
    val route: FriendWorldRoute? = null,
    /** World join nonce, once polled. */
    val worldNonce: String? = null,
    /** Sort key: Minecraft-active friends first, then by presence order, then gamertag. */
    val sortKey: Int = 0,
) {
    /** Copy helper used by route selection / nonce polling. */
    fun withRoute(route: FriendWorldRoute): FriendSession = copy(route = route)
    fun withNonce(nonce: String): FriendSession = copy(worldNonce = nonce)
    fun withSortKey(sortKey: Int): FriendSession = copy(sortKey = sortKey)
}

/** Result of joining a friend world via MPSD + nonce polling. */
data class MpsdJoinResult(
    val xuid: String,
    val gamertag: String,
    val sessionId: String,
    val nonce: String?,
    val networkId: String?,
    val peerId: String?,
    val signallingProtocol: String,
    val connectionType: Int,
)

/** A Minecraft Realms world returned by the Realms API. */
data class RealmsWorld(
    val worldId: Long,
    val name: String,
    val owner: String,
    val state: String,          // e.g. "open", "closed", "unavailable"
    val joinEnabled: Boolean,
    val lastModifiedMs: Long
)

/** Persisted Xbox Live / Minecraft tokens. */
data class XboxTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val xboxLiveToken: String? = null,   // XSTS token (cached)
    val xboxLiveExpiresAtMs: Long = 0,
    val userHash: String? = null,
    val gamertag: String? = null,
    val xuid: String? = null,
    val mctoken: String? = null,         // Minecraft session "MCToken ..." header (NetherNet signaling auth)
    val multiplayerToken: String? = null, // Modern TokenPayload JWT (RakNet LoginPacket auth payload)
) {
    fun isExpired(): Boolean = System.currentTimeMillis() >= expiresAtMs - 60_000 // 1 min skew
}
