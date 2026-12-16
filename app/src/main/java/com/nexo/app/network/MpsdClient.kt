package com.nexo.app.network

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nexo.app.auth.classifyLoginError
import com.nexo.app.auth.xbl3AuthHeader
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.FriendWorldRoute
import com.nexo.app.model.MpsdJoinResult
import com.nexo.app.model.SupportedConnection
import com.nexo.app.model.XboxLoginError
import com.nexo.app.model.XboxLoginErrorKind
import com.nexo.app.model.XboxTokens
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

private val JSON = "application/json; charset=utf-8".toMediaType()
private val GSON = Gson()
private val CONTRACT_HEADER = "x-xbl-contract-version"
private val CONTRACT_VALUE_FRIENDS = "5"
private val CONTRACT_VALUE_PROFILE = "2"
private val CONTRACT_VALUE_PRESENCE = "3"
private val CONTRACT_VALUE_MPSD = "107"
private val USER_AGENT = "Nexo/1.0"

/** Thrown when an Xbox Live call fails; carries a classified [XboxLoginError]. */
class XboxLiveApiException(val error: com.nexo.app.model.XboxLoginError, val httpStatus: Int? = null) :
    RuntimeException(error.friendlyMessage, error.cause)

/**
 * Low-level Xbox Live / MPSD HTTP client. Adds the `XBL3.0 x={uhs};{token}`
 * authorization header to every request and classifies failures into safe
 * error kinds without leaking tokens into messages.
 */
class XboxLiveApiClient(
    private val client: OkHttpClient,
    private val tokens: XboxTokens,
) {
    private val uhs: String = tokens.userHash?.takeIf { it.isNotBlank() }
        ?: throw XboxLiveApiException(XboxLoginError(XboxLoginErrorKind.Unknown, "Missing Xbox Live userHash", null))
    private val xboxLiveToken: String = tokens.xboxLiveToken?.takeIf { it.isNotBlank() }
        ?: throw XboxLiveApiException(XboxLoginError(XboxLoginErrorKind.Unknown, "Missing Xbox Live XSTS token", null))

    private fun authHeaders(contractVersion: String?): Map<String, String> = buildMap {
        put("Authorization", xbl3AuthHeader(uhs, xboxLiveToken))
        put("Accept", "application/json")
        put("User-Agent", USER_AGENT)
        contractVersion?.let { put(CONTRACT_HEADER, it) }
    }

    private fun request(method: String, url: String, contractVersion: String? = null,
                        body: String? = null): Response {
        val builder = Request.Builder()
            .url(url)
            .method(method, body?.toRequestBody(JSON))
        authHeaders(contractVersion).forEach { (k, v) -> builder.addHeader(k, v) }
        return client.newCall(builder.build()).execute()
    }

    /** GET, return parsed JsonObject, or throw XboxLiveApiException. */
    suspend fun getJson(url: String, contractVersion: String? = null): com.google.gson.JsonObject = withContext(Dispatchers.IO) {
        val response = request("GET", url, contractVersion)
        try {
            if (!response.isSuccessful) {
                throw XboxLiveApiException(classifyLoginError(
                    java.io.IOException("HTTP ${response.code} ${response.message}")), response.code)
            }
            val body = response.body?.string() ?: "{}"
            com.google.gson.JsonParser.parseString(body).asJsonObject
        } finally {
            response.close()
        }
    }

    /** POST with JSON body, return parsed JsonObject. */
    suspend fun postJson(url: String, contractVersion: String? = null,
                         body: com.google.gson.JsonObject): com.google.gson.JsonObject = withContext(Dispatchers.IO) {
        val response = request("POST", url, contractVersion, GSON.toJson(body))
        try {
            if (!response.isSuccessful) {
                throw XboxLiveApiException(classifyLoginError(
                    java.io.IOException("HTTP ${response.code} ${response.message}")), response.code)
            }
            val body = response.body?.string() ?: "{}"
            com.google.gson.JsonParser.parseString(body).asJsonObject
        } finally {
            response.close()
        }
    }

    /** PUT with JSON body, return parsed JsonObject. */
    suspend fun putJson(url: String, contractVersion: String? = null,
                        body: com.google.gson.JsonObject): com.google.gson.JsonObject = withContext(Dispatchers.IO) {
        val response = request("PUT", url, contractVersion, GSON.toJson(body))
        try {
            if (!response.isSuccessful) {
                throw XboxLiveApiException(classifyLoginError(
                    java.io.IOException("HTTP ${response.code} ${response.message}")), response.code)
            }
            val body = response.body?.string() ?: "{}"
            com.google.gson.JsonParser.parseString(body).asJsonObject
        } finally {
            response.close()
        }
    }

    /** The raw XBL3.0 header value (for debugging only — never log this). */
    internal fun authHeaderValue(): String = xbl3AuthHeader(uhs, xboxLiveToken)
}

/** PeopleHub / social graph client: lists the authenticated user's Xbox Live friends. */
class PeopleHubClient(private val api: XboxLiveApiClient) {
    companion object {
        private const val BASE = "https://social.xboxlive.com"
    }

    /** List friend XUIDs, paginating startIndex by maxItems until no more pages. */
    suspend fun listFriendXuids(maxPages: Int = 10): List<String> {
        val xuids = mutableListOf<String>()
        var startIndex = 0
        var pages = 0
        while (pages < maxPages) {
            pages++
            val url = "$BASE/users/me/people?startIndex=$startIndex&maxItems=100"
            val page = api.getJson(url, CONTRACT_VALUE_FRIENDS)
            val people = page.getAsJsonArray("people") ?: return xuids
            for (element in people) {
                val person = element.asJsonObject
                val isFriend = person.get("isFriend")?.asBoolean ?: false
                val isFollowing = person.get("isFollowingCaller")?.asBoolean ?: false
                val xuid = person.get("xuid")?.asString ?: ""
                if ((isFriend || isFollowing) && xuid.isNotBlank()) {
                    xuids.add(xuid)
                }
            }
            val count = people.size()
            startIndex += count
            val totalCount = page.get("totalCount")?.asInt ?: 0
            if (count == 0 || startIndex >= totalCount) break
        }
        return xuids
    }
}

/** Profile client: batch-resolves gamertags for a list of XUIDs. */
class ProfileClient(private val api: XboxLiveApiClient) {
    companion object {
        private const val BASE = "https://profile.xboxlive.com"
    }

    /** Resolve gamertags for the given XUIDs (batch of up to 100). Returns xuid -> gamertag. */
    suspend fun batchGamertags(xuids: List<String>): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (chunk in xuids.chunked(100)) {
            val body = com.google.gson.JsonObject()
            body.add("userIds", GSON.toJsonTree(chunk))
            val settings = com.google.gson.JsonArray()
            settings.add("Gamertag")
            body.add("settings", settings)
            val obj = api.postJson("$BASE/users/batch/profile/settings", CONTRACT_VALUE_PROFILE, body)
            val users = obj.getAsJsonArray("profileUsers") ?: emptyList()
            for (element in users) {
                val profile = element.asJsonObject
                val id = profile.get("id")?.asString ?: ""
                val settingsArray = profile.getAsJsonArray("settings") ?: emptyList()
                var gamertag: String? = null
                for (setting in settingsArray) {
                    val s = setting.asJsonObject
                    if (s.get("id")?.asString == "Gamertag") {
                        gamertag = s.get("value")?.asString
                    }
                }
                if (id.isNotBlank()) result[id] = gamertag ?: ""
            }
        }
        return result
    }
}

/** Presence client: batch-resolves presence + active titles for a list of XUIDs. */
class PresenceClient(private val api: XboxLiveApiClient) {
    companion object {
        private const val BASE = "https://userpresence.xboxlive.com"
    }

    /** Batch presence for the given XUIDs. Returns xuid -> presence record JsonObject. */
    suspend fun batchPresence(xuids: List<String>): Map<String, com.google.gson.JsonObject> {
        val result = mutableMapOf<String, com.google.gson.JsonObject>()
        for (chunk in xuids.chunked(100)) {
            val body = com.google.gson.JsonObject()
            body.add("users", GSON.toJsonTree(chunk))
            body.addProperty("level", "all")
            val obj = api.postJson("$BASE/users/batch", CONTRACT_VALUE_PRESENCE, body)
            val records = obj.getAsJsonArray("records") ?: emptyList()
            for (element in records) {
                val record = element.asJsonObject
                val xuid = record.get("xuid")?.asString ?: ""
                if (xuid.isNotBlank()) result[xuid] = record
            }
        }
        return result
    }
}

/**
 * Xbox Live MPSD (session directory) client adapter contract.
 *
 * Queries presence/friends and sessiondirectory.xboxlive.com to enumerate
 * joinable friend sessions.
 */
interface MpsdAdapter {
    /** List the authenticated user's Xbox Live friends (with presence). */
    suspend fun listFriends(tokens: XboxTokens): List<FriendSession>

    /**
     * Query joinable friend sessions (title / presence / joinability) from MPSD.
     * Returns sessions that can be joined via NetherNet signaling.
     */
    suspend fun listJoinableSessions(tokens: XboxTokens): List<FriendSession>

    /**
     * Join a selected friend world: MPSD session PUT + nonce polling. Returns
     * the join result with nonce, networkId, peerId, and signalling protocol,
     * or null if the friend has no joinable session.
     */
    suspend fun joinFriendWorld(tokens: XboxTokens, friend: FriendSession,
                                connectionId: String, subscriptionId: String): MpsdJoinResult?

    /** Best-effort leave of a friend world session. */
    suspend fun leaveFriendWorld(tokens: XboxTokens, handleId: String)
}

/** OkHttp-based MPSD implementation backed by the real PeopleHub/Profile/Presence/MPSD clients. */
class OkHttpMpsdAdapter(
    private val client: OkHttpClient,
    private val config: AppConfig,
) : MpsdAdapter {
    private val discovery by lazy { FriendWorldDiscoveryImpl(client, config) }

    override suspend fun listFriends(tokens: XboxTokens): List<FriendSession> =
        discovery.discoverFriends(tokens)

    override suspend fun listJoinableSessions(tokens: XboxTokens): List<FriendSession> =
        discovery.discoverJoinableSessions(tokens)

    override suspend fun joinFriendWorld(tokens: XboxTokens, friend: FriendSession,
                                         connectionId: String, subscriptionId: String): MpsdJoinResult? =
        discovery.joinFriendWorld(tokens, friend, connectionId, subscriptionId)

    override suspend fun leaveFriendWorld(tokens: XboxTokens, handleId: String) =
        discovery.leaveFriendWorld(tokens, handleId)
}

/**
 * MPSD (session directory) client: activity-handle query, XUID-exact session
 * selection, route selection, join/leave, and world nonce polling.
 */
class MpsdClientImpl(private val api: XboxLiveApiClient,
                     private val endpoint: String,
) {
    companion object {
        /** MPSD activity-handle query endpoint path. */
        const val HANDLES_QUERY = "/handles/query"
    }

    /**
     * Query activity handles for the given XUID.
     *
     * MinePilot's verified contract sends the owner XUID in the request body:
     *   POST /handles/query  { "owners": { "people": { "monikerXuid": "<xuid>" } } }
     * with contract-version 107.
     */
    suspend fun getActivityHandles(xuid: String): JsonArray {
        val url = "$endpoint$HANDLES_QUERY"
        val body = JsonObject()
        val owners = JsonObject()
        val people = JsonObject()
        people.addProperty("monikerXuid", xuid)
        owners.add("people", people)
        body.add("owners", owners)
        val obj = api.postJson(url, CONTRACT_VALUE_MPSD, body)
        return obj.getAsJsonArray("value") ?: obj.getAsJsonArray("handles") ?: JsonArray()
    }

    /**
     * Select the friend world whose owner XUID exactly matches ownerXuid.
     * Checks hostXuid on the handle root, sessionRef, and customProperties.ownerId
     * (the MinePilot handle shape uses customProperties.ownerId).
     * Throws if the owner XUID is not numeric, if zero or multiple sessions match.
     */
    fun selectOwnerSession(handles: JsonArray, ownerXuid: String): JsonObject {
        if (!ownerXuid.matches(Regex("^\\d{1,20}$"))) {
            throw IllegalArgumentException("Owner XUID must be numeric")
        }
        val matches = mutableListOf<JsonObject>()
        for (element in handles) {
            val handle = element.asJsonObject
            val customProps = handle.getAsJsonObject("customProperties")
            val ownerId = customProps?.get("ownerId")?.asString
            val hostXuid = handle.get("hostXuid")?.asString
                ?: handle.getAsJsonObject("sessionRef")?.get("hostXuid")?.asString
                ?: ownerId
                ?: ""
            if (hostXuid == ownerXuid) matches.add(handle)
        }
        return when (matches.size) {
            0 -> throw IllegalStateException("Owner session not found")
            1 -> matches[0]
            else -> throw IllegalStateException("Multiple owner sessions; explicit selection required")
        }
    }

    /**
     * Parse SupportedConnections from a handle's customProperties and pick the
     * best route: Type 7 with valid UUID PmsgId + valid uint64 NetherNetId ->
     * JSON-RPC; otherwise Type 3 (or Type 7 without PmsgId) with NetherNetId ->
     * legacy.
     *
     * Also checks protocol compatibility: the handle's target protocol must be
     * compatible with the expected protocol (2225 for Minecraft 1.26.20).
     */
    fun selectFriendWorldConnection(customProperties: JsonObject?): FriendWorldRoute? {
        val entries = mutableListOf<JsonObject>()
        val supported = customProperties?.getAsJsonArray("SupportedConnections") ?: return null
        for (element in supported) {
            entries.add(element.asJsonObject)
        }
        // Protocol compatibility check: target protocol must be one the codec registry supports
        // (975, 1001, 2168, 2169, 2193, or 2225) instead of being hardcoded to 2225.
        val targetProtocol = customProperties.get("targetProtocol")?.asInt
            ?: customProperties.get("protocol")?.asInt
            ?: BedrockCodecRegistry.DEFAULT_PROTOCOL_VERSION
        if (!BedrockCodecRegistry.isSupported(targetProtocol)) {
            return null
        }
        // Type 7: JSON-RPC requires valid PmsgId (UUID) + valid NetherNetId (uint64).
        val jsonRpc = entries.firstOrNull { entry ->
            entry.get("ConnectionType")?.asInt == 7 &&
                validPmsgId(entry.get("PmsgId")?.asString) != null &&
                validNetherNetId(entry.get("NetherNetId")?.asString) != null
        }
        if (jsonRpc != null) {
            return FriendWorldRoute(
                connectionType = 7,
                networkId = validNetherNetId(jsonRpc.get("NetherNetId")!!.asString),
                peerId = validPmsgId(jsonRpc.get("PmsgId")!!.asString),
                signallingProtocol = "jsonrpc",
                targetProtocol = targetProtocol,
            )
        }
        // Fallback: Type 3 (or Type 7 without PmsgId) with NetherNetId -> legacy.
        val legacy = entries.firstOrNull { entry ->
            val ct = entry.get("ConnectionType")?.asInt ?: -1
            (ct == 3 || ct == 7) && validNetherNetId(entry.get("NetherNetId")?.asString) != null
        }
        if (legacy == null) return null
        val netherNetId = validNetherNetId(legacy.get("NetherNetId")!!.asString)!!
        return FriendWorldRoute(
            connectionType = legacy.get("ConnectionType")?.asInt ?: 3,
            networkId = netherNetId,
            peerId = netherNetId,
            signallingProtocol = "legacy",
            targetProtocol = targetProtocol,
        )
    }

    private fun validPmsgId(value: String?): String? {
        if (value == null) return null
        return if (value.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE))) value.lowercase() else null
    }

    private fun validNetherNetId(value: String?): String? {
        if (value == null || !value.matches(Regex("^\\d+$"))) return null
        try {
            val id = java.math.BigInteger(value)
            // uint64 range: 1 .. 18446744073709551615
            val uint64Max = java.math.BigInteger("18446744073709551615")
            if (id.signum() > 0 && id.compareTo(uint64Max) <= 0) {
                return id.toString()
            }
        } catch (_: NumberFormatException) {}
        return null
    }

    /**
     * Build the MPSD join body for the given XUID, connection ID, and subscription ID.
     */
    fun createJoinBody(xuid: String, connectionId: String, subscriptionId: String): JsonObject {
        val body = JsonObject()
        val members = JsonObject()
        val me = JsonObject()
        val constants = JsonObject()
        val system = JsonObject()
        system.addProperty("xuid", xuid)
        system.addProperty("initialize", true)
        constants.add("system", system)
        me.add("constants", constants)
        val properties = JsonObject()
        val sysProps = JsonObject()
        sysProps.addProperty("active", true)
        sysProps.addProperty("connection", connectionId)
        val subscription = JsonObject()
        subscription.addProperty("id", subscriptionId)
        val changeTypes = JsonArray()
        changeTypes.add("everything")
        subscription.add("changeTypes", changeTypes)
        sysProps.add("subscription", subscription)
        properties.add("system", sysProps)
        me.add("properties", properties)
        members.add("me", me)
        body.add("members", members)
        return body
    }

    /**
     * Build the MPSD leave body: { members: { me: null } }.
     */
    fun createLeaveBody(): JsonObject {
        val body = JsonObject()
        val members = JsonObject()
        members.add("me", com.google.gson.JsonNull.INSTANCE)
        body.add("members", members)
        return body
    }

    /**
     * Get a friend world session: GET to /handles/{handleId}/session.
     * Returns the session document JsonObject.
     */
    suspend fun getSession(handleId: String): com.google.gson.JsonObject {
        val url = "$endpoint/handles/${java.net.URLEncoder.encode(handleId, "UTF-8")}/session"
        return api.getJson(url, CONTRACT_VALUE_MPSD)
    }

    /**
     * Join a friend world: PUT to /handles/{handleId}/session with contract-version 107.
     * Returns the session document JsonObject.
     */
    suspend fun joinSession(handleId: String, xuid: String, connectionId: String,
                            subscriptionId: String): com.google.gson.JsonObject {
        val url = "$endpoint/handles/${java.net.URLEncoder.encode(handleId, "UTF-8")}/session"
        val body = createJoinBody(xuid, connectionId, subscriptionId)
        return api.putJson(url, CONTRACT_VALUE_MPSD, body)
    }

    /**
     * Leave a friend world: PUT members.me = null to /handles/{handleId}/session.
     * Best-effort; never throws.
     */
    suspend fun leaveSession(handleId: String) {
        try {
            val url = "$endpoint/handles/${java.net.URLEncoder.encode(handleId, "UTF-8")}/session"
            api.putJson(url, CONTRACT_VALUE_MPSD, createLeaveBody())
        } catch (_: Exception) {
            // Best-effort leave; the RTA socket may already be closed.
        }
    }

    /**
     * Read the world join nonce for the given XUID from the session document's
     * properties.custom.nonces[xuid].
     */
    fun readSessionNonce(session: JsonObject, xuid: String): String? {
        val properties = session.getAsJsonObject("properties") ?: return null
        val custom = properties.getAsJsonObject("custom") ?: return null
        val nonces = custom.getAsJsonObject("nonces") ?: return null
        val nonce = nonces.get(xuid)
        return if (nonce != null && nonce.isJsonPrimitive && nonce.asString.isNotBlank()) nonce.asString else null
    }
}

/**
 * Friend-world discovery: combines PeopleHub + Profile + Presence + MPSD to list
 * friends, resolve presence (Minecraft-active first), select joinable sessions,
 * choose a connection route, join via MPSD, and poll the world nonce.
 */
class FriendWorldDiscoveryImpl(
    private val client: OkHttpClient,
    private val config: AppConfig,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private fun apiFor(tokens: XboxTokens): XboxLiveApiClient = XboxLiveApiClient(client, tokens)

    /**
     * List friends with presence. Minecraft-active friends sort first, then by
     * presence (Online, Away, Unknown, Offline), then gamertag.
     */
    suspend fun discoverFriends(tokens: XboxTokens): List<FriendSession> = withContext(dispatcher) {
        val api = apiFor(tokens)
        val hub = PeopleHubClient(api)
        val prof = ProfileClient(api)
        val pres = PresenceClient(api)

        val xuids = hub.listFriendXuids(config.maxFriendPages)
        if (xuids.isEmpty()) return@withContext emptyList()
        val names = prof.batchGamertags(xuids)
        val states = pres.batchPresence(xuids)

        val friends = mutableListOf<FriendSession>()
        for (xuid in xuids) {
            val record = states[xuid]
            val rawState = record?.get("state")?.asString?.lowercase() ?: ""
            val state = when {
                rawState == "online" -> "Online"
                rawState == "away" -> "Away"
                rawState == "offline" -> "Offline"
                else -> "Unknown"
            }
            val minecraftActive = (state == "Online" || state == "Away") &&
                record?.getAsJsonArray("devices")?.let { devices ->
                    devices.any { device ->
                        device.asJsonObject.getAsJsonArray("titles")?.let { titles ->
                            titles.any { title ->
                                val t = title.asJsonObject
                                (t.get("state")?.asString?.lowercase() == "active") &&
                                    t.get("name")?.asString == config.minecraftTitleId
                            }
                        } ?: false
                    }
                } ?: false
            val gamertag = names[xuid] ?: ""
            val order = mapOf("Online" to 0, "Away" to 1, "Unknown" to 2, "Offline" to 3)
            val sortKey = (if (minecraftActive) 0 else 1) * 100 + (order[state] ?: 3)
            friends.add(FriendSession(
                xuid = xuid,
                gamertag = gamertag.take(32),
                titleId = config.minecraftTitleId,
                deviceType = "XboxLive",
                joinInfo = xuid,
                presence = state,
                minecraftActive = minecraftActive,
                sortKey = sortKey,
            ))
        }
        friends.sortBy { it.sortKey }
        return@withContext friends
    }

    /**
     * Discover joinable friend sessions: load friends, query activity handles for
     * each, select the owner session by XUID, resolve the connection route.
     *
     * When the bot's own XUID is available, MPSD returns that user's full friends
     * handle list in one query (`owners.people.monikerXuid`), so we query it once
     * and cache it, then match each friend via `selectOwnerSession(handles, friend.xuid)`.
     * When the bot XUID is unavailable we fall back to per-friend handle queries.
     */
    suspend fun discoverJoinableSessions(tokens: XboxTokens): List<FriendSession> = withContext(dispatcher) {
        val api = apiFor(tokens)
        val mpsd = MpsdClientImpl(api, config.mpsdEndpoint)
        val friends = discoverFriends(tokens)
        val result = mutableListOf<FriendSession>()
        // Cache the handles list per queried owner XUID so we don't re-query MPSD
        // for every friend when the bot's XUID returns the full friends handle list.
        val handlesCache = mutableMapOf<String, JsonArray>()
        suspend fun handlesFor(ownerXuid: String): JsonArray {
            val cached = handlesCache[ownerXuid]
            if (cached != null) return cached
            val handles = mpsd.getActivityHandles(ownerXuid)
            handlesCache[ownerXuid] = handles
            return handles
        }
        val botXuid = tokens.xuid?.takeIf { it.isNotBlank() }
        for (friend in friends) {
            if (!friend.minecraftActive) continue
            try {
                // Query handles for the bot's own XUID (friend's handle list), but match
                // each friend's session by the friend's XUID.
                val ownerXuid = botXuid ?: friend.xuid
                val handles = handlesFor(ownerXuid)
                val selected = mpsd.selectOwnerSession(handles, friend.xuid)
                val sessionId = selected.get("id")?.asString
                val customProps = selected.getAsJsonObject("customProperties")
                val route = mpsd.selectFriendWorldConnection(customProps)
                if (route != null && sessionId != null) {
                    result.add(friend.withRoute(route).copy(sessionId = sessionId))
                }
            } catch (_: Exception) {
                // Skip friends whose sessions can't be resolved.
            }
        }
        return@withContext result
    }

    /**
     * Join a selected friend world: MPSD session PUT + RTA subscription + nonce polling.
     * Returns the join result with nonce, networkId, peerId, and signalling protocol.
     * Returns null if the friend has no joinable session.
     */
    suspend fun joinFriendWorld(tokens: XboxTokens, friend: FriendSession,
                                connectionId: String, subscriptionId: String): MpsdJoinResult? = withContext(dispatcher) {
        val api = apiFor(tokens)  // throws if tokens.xboxLiveToken / tokens.userHash is missing
        val mpsd = MpsdClientImpl(api, config.mpsdEndpoint)
        val sessionId = friend.sessionId ?: return@withContext null

        // members.me is the bot joining the session, and properties.custom.nonces[xuid]
        // is keyed by the bot's XUID — never the friend's (host) XUID.
        val botXuid = tokens.xuid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing bot XUID in tokens; cannot join friend world")
        val session = mpsd.joinSession(sessionId, botXuid, connectionId, subscriptionId)

        val route = friend.route
        val uhs = tokens.userHash ?: ""
        val xboxLiveToken = tokens.xboxLiveToken ?: ""

        // Connect RTA and subscribe to session-directory connections for resync-driven nonce polling.
        // `client` is the same OkHttpClient backing `api` (XboxLiveApiClient.client is private).
        val rta = RtaClient(client, uhs, xboxLiveToken, object : RtaListener {
            override fun onConnected() { /* RTA connected; subscription already sent below */ }
            override fun onMessage(message: String) { /* resync events trigger nonce re-check via poll loop */ }
            override fun onDisconnected(reason: String?) { /* best-effort; server expires membership */ }
            override fun onError(throwable: Throwable) { /* non-fatal; continue HTTP polling */ }
        })
        rta.connect()
        try {
            rta.subscribe("/connections/", "{\"subscriptionId\":\"$subscriptionId\"}")
        } catch (_: Exception) {
            // Subscription failure is non-fatal; continue with HTTP polling.
        }

        try {
            // Poll the world join nonce for up to worldNonceTimeoutMs, keyed by the bot's XUID.
            val nonce = pollWorldNonce(mpsd, session, sessionId, botXuid, config.worldNonceTimeoutMs)

            // Retain session handle for clean leave on transport disconnect.
            return@withContext MpsdJoinResult(
                xuid = botXuid,
                gamertag = friend.gamertag,
                sessionId = sessionId,
                nonce = nonce,
                networkId = route?.networkId,
                peerId = route?.peerId,
                signallingProtocol = route?.signallingProtocol ?: "legacy",
                connectionType = route?.connectionType ?: 3,
            )
        } finally {
            rta.close()
        }
    }

    /**
     * Poll the world join nonce from the session document for up to [timeoutMs].
     * Reads the initial nonce from [session], then re-fetches the session from MPSD
     * at intervals until the nonce appears or the timeout elapses.
     */
    private suspend fun pollWorldNonce(mpsd: MpsdClientImpl, session: com.google.gson.JsonObject,
                                       sessionId: String, xuid: String, timeoutMs: Long): String? {
        // Check the initial session document first.
        val initial = mpsd.readSessionNonce(session, xuid)
        if (initial != null) return initial
        val deadline = System.currentTimeMillis() + timeoutMs
        val pollIntervalMs = 1000L
        while (System.currentTimeMillis() < deadline) {
            // Re-fetch the session to check for a nonce published via RTA resync.
            try {
                val fresh = mpsd.getSession(sessionId)
                val nonce = mpsd.readSessionNonce(fresh, xuid)
                if (nonce != null) return nonce
            } catch (_: Exception) {
                // Session may not be re-fetchable yet; continue polling.
            }
            if (System.currentTimeMillis() < deadline) {
                withContext(Dispatchers.IO) { Thread.sleep(min(pollIntervalMs, deadline - System.currentTimeMillis())) }
            }
        }
        return null
    }

    private fun min(a: Long, b: Long): Long = if (a < b) a else b

    /** Best-effort leave of a friend world session. */
    suspend fun leaveFriendWorld(tokens: XboxTokens, handleId: String) = withContext(dispatcher) {
        val api = apiFor(tokens)
        val mpsd = MpsdClientImpl(api, config.mpsdEndpoint)
        mpsd.leaveSession(handleId)
    }
}

/**
 * RTA (Real-Time Activity) WebSocket client for Xbox Live session directory.
 *
 * Connects to wss://rta.xboxlive.com/connect with the XBL3.0 authorization header
 * and subscribes to session directory connections to receive resync events for
 * nonce polling.
 */
class RtaClient(
    private val client: OkHttpClient,
    private val uhs: String,
    private val xboxLiveToken: String,
    private val listener: RtaListener,
) {
    private var webSocket: WebSocket? = null

    fun connect() {
        val url = "wss://rta.xboxlive.com/connect"
        val signaling = this
        webSocket = client.newWebSocket(
            Request.Builder()
                .url(url)
                .addHeader("Authorization", xbl3AuthHeader(uhs, xboxLiveToken))
                .build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    signaling.webSocket = webSocket
                    listener.onConnected()
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    listener.onMessage(text)
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    listener.onMessage(bytes.base64())
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onDisconnected(reason)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    listener.onError(t)
                }
            })
    }

    /**
     * Subscribe to an RTA path (e.g. /connections/) via POST to the session
     * directory endpoint with the XBL3.0 auth header.
     */
    suspend fun subscribe(path: String, body: String? = null) = withContext(Dispatchers.IO) {
        val url = "$endpoint$path"
        val request = Request.Builder()
            .url(url)
            .post((body ?: "").toRequestBody(JSON))
            .addHeader("Authorization", xbl3AuthHeader(uhs, xboxLiveToken))
            .addHeader("Accept", "application/json")
            .build()
        val response = client.newCall(request).execute()
        response.use { }
    }

    fun close() {
        webSocket?.close(1000, "client closed")
        webSocket = null
    }

    private val endpoint: String = "https://sessiondirectory.xboxlive.com"
}

interface RtaListener {
    fun onConnected()
    fun onMessage(message: String)
    fun onDisconnected(reason: String?)
    fun onError(throwable: Throwable)
}

/**
 * NetherNet WebRTC signaling bridge.
 *
 * Bridges the NetherNet signaling WebSocket into Nexo's signaling layer,
 * supporting both legacy text framing and JSON-RPC 2.0 messages (ConnectionType 7).
 */
interface NetherNetSignalingAdapter {
    /** Open the signaling WebSocket and listen for messages. */
    fun connect(accessToken: String, listener: SignalingListener)

    /** Send a legacy signaling message to the peer. */
    suspend fun send(message: SignalingMessage)

    /** Send a JSON-RPC 2.0 signaling message addressed to the peer's PmsgId. */
    suspend fun sendJsonRpc(message: JsonRpcSignalingMessage)

    /** Close the signaling connection. */
    suspend fun close()
}

data class SignalingMessage(
    val type: String, // "offer", "answer", "ice-candidate", "join", "leave", ...
    val payload: String, // JSON or opaque payload
    val targetXuid: String? = null,
) {
    /** Minimal JSON serialization for the signaling wire format. */
    fun toJson(): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"type\":\"").append(type.escapeJson()).append("\"")
        sb.append(",\"payload\":\"").append(payload.escapeJson()).append("\"")
        targetXuid?.let {
            val escaped = it.escapeJson()
            sb.append(",\"targetXuid\":\"").append(escaped).append("\"")
        }
        sb.append("}")
        return sb.toString()
    }

    companion object {
        /** Minimal JSON deserialization for the signaling wire format. */
        fun fromJson(json: String): SignalingMessage? {
            val trimmed = json.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            try {
                var type = ""
                var payload = ""
                var targetXuid: String? = null
                val tokens = trimmed.substring(1, trimmed.length - 1).split(",")
                for (token in tokens) {
                    val kv = token.split(":", limit = 2)
                    if (kv.size != 2) continue
                    val key = kv[0].trim().removeSurrounding("\"")
                    val value = kv[1].trim().removeSurrounding("\"")
                    when (key) {
                        "type" -> type = value
                        "payload" -> payload = value
                        "targetXuid" -> targetXuid = value
                    }
                }
                return SignalingMessage(type, payload, targetXuid)
            } catch (_: Exception) {
                return null
            }
        }

        private fun String.removeSurrounding(quote: String): String =
            if (startsWith(quote) && endsWith(quote)) substring(1, length - 1) else this
    }
}

/**
 * JSON-RPC 2.0 signaling message for ConnectionType 7 routes, addressed to the
 * host's peer player ID (PmsgId). Used for NetherNet JSON-RPC signaling.
 */
data class JsonRpcSignalingMessage(
    val jsonrpc: String = "2.0",
    val method: String,
    val params: Map<String, Any?>,
    val id: String,
    /** PmsgId — the routing destination (peer player ID). */
    val peerPlayerId: String,
) {
    fun toJson(): String {
        val obj = com.google.gson.JsonObject()
        obj.addProperty("jsonrpc", jsonrpc)
        obj.addProperty("method", method)
        obj.addProperty("id", id)
        obj.addProperty("peerPlayerId", peerPlayerId)
        val paramsObj = com.google.gson.JsonObject()
        params.forEach { (k, v) ->
            when (v) {
                null -> paramsObj.add(k, com.google.gson.JsonNull.INSTANCE)
                is String -> paramsObj.addProperty(k, v)
                is Number -> paramsObj.addProperty(k, v)
                is Boolean -> paramsObj.addProperty(k, v)
                else -> paramsObj.add(k, com.google.gson.Gson().toJsonTree(v))
            }
        }
        obj.add("params", paramsObj)
        // serializeNulls keeps explicit JSON nulls (e.g. "nullable":null) in params.
        return com.google.gson.GsonBuilder().serializeNulls().create().toJson(obj)
    }

    companion object {
        fun fromJson(json: String): JsonRpcSignalingMessage? {
            try {
                val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
                return JsonRpcSignalingMessage(
                    jsonrpc = obj.get("jsonrpc")?.asString ?: "2.0",
                    method = obj.get("method")?.asString ?: "",
                    id = obj.get("id")?.asString ?: "",
                    peerPlayerId = obj.get("peerPlayerId")?.asString ?: "",
                    params = obj.getAsJsonObject("params")?.let { p ->
                        p.entrySet().associate { entry ->
                            entry.key to when {
                                entry.value.isJsonNull -> null
                                entry.value.isJsonPrimitive -> {
                                    val prim = entry.value.asJsonPrimitive
                                    when {
                                        prim.isBoolean -> prim.asBoolean
                                        prim.isNumber -> prim.asNumber
                                        else -> prim.asString
                                    }
                                }
                                else -> entry.value
                            }
                        }
                    } ?: emptyMap(),
                )
            } catch (_: Exception) {
                return null
            }
        }
    }
}

/** Minimal JSON escaping for strings. */
private fun String.escapeJson(): String =
    replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

interface SignalingListener {
    fun onMessage(message: SignalingMessage)
    fun onConnected()
    fun onDisconnected(reason: String?)
    fun onError(throwable: Throwable)
}

/** Default OkHttp WebSocket-based signaling implementation. */
class OkHttpNetherNetSignaling(
    private val client: OkHttpClient,
    private val config: AppConfig,
) : NetherNetSignalingAdapter {

    private var webSocket: WebSocket? = null

    override fun connect(accessToken: String, listener: SignalingListener) {
        val url = "${config.nethernetSignalingUrl}?access_token=$accessToken"
        val signaling = this
        webSocket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    signaling.webSocket = webSocket
                    listener.onConnected()
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    SignalingMessage.fromJson(text)?.let { listener.onMessage(it) }
                        ?: run { listener.onMessage(SignalingMessage(type = "raw", payload = text)) }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    listener.onMessage(SignalingMessage(type = "binary", payload = bytes.base64()))
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onDisconnected(reason)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    listener.onError(t)
                }
            })
    }

    override suspend fun send(message: SignalingMessage) {
        val text = message.toJson()
        webSocket?.send(text)
            ?: throw IllegalStateException("NetherNet signaling WebSocket not connected")
    }

    override suspend fun sendJsonRpc(message: JsonRpcSignalingMessage) {
        val text = message.toJson()
        webSocket?.send(text)
            ?: throw IllegalStateException("NetherNet signaling WebSocket not connected")
    }

    override suspend fun close() {
        webSocket?.close(1000, "client closed")
        webSocket = null
    }
}

/**
 * Top-level Xbox Live friend-world discovery + signaling glue.
 *
 * Combines [MpsdAdapter] (friends + joinable sessions) with
 * [NetherNetSignalingAdapter] (WebRTC signaling over WSS) so the UI can list and
 * join friend worlds.
 */
class FriendWorldDiscovery(
    private val context: Context,
    private val config: AppConfig,
    private val mpsd: MpsdAdapter,
    private val signaling: NetherNetSignalingAdapter,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun discoverFriends(tokens: XboxTokens): List<FriendSession> =
        withContext(dispatcher) { mpsd.listFriends(tokens) }

    suspend fun discoverJoinableSessions(tokens: XboxTokens): List<FriendSession> =
        withContext(dispatcher) { mpsd.listJoinableSessions(tokens) }

    suspend fun joinFriendWorld(tokens: XboxTokens, friend: FriendSession,
                                connectionId: String, subscriptionId: String): MpsdJoinResult? =
        withContext(dispatcher) { mpsd.joinFriendWorld(tokens, friend, connectionId, subscriptionId) }

    suspend fun leaveFriendWorld(tokens: XboxTokens, handleId: String) =
        withContext(dispatcher) { mpsd.leaveFriendWorld(tokens, handleId) }

    suspend fun openSignaling(accessToken: String, listener: SignalingListener) =
        withContext(dispatcher) { signaling.connect(accessToken, listener) }

    suspend fun sendSignaling(message: SignalingMessage) =
        withContext(dispatcher) { signaling.send(message) }

    suspend fun closeSignaling() =
        withContext(dispatcher) { signaling.close() }
}
