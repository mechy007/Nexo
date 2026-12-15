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

/** An Xbox Live friend session that can be joined via NetherNet. */
data class FriendSession(
    val xuid: String,
    val gamertag: String,
    val titleId: String,
    val deviceType: String,     // e.g. "Windows", "Xbox", "PlayStation"
    val joinInfo: String,       // opaque blob passed to NetherNet signaling
    val lastSeenMs: Long = System.currentTimeMillis()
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

/** Result of an Xbox Live device-code login. */
data class XboxLoginInfo(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresIn: Long,
    val interval: Long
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
