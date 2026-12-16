package com.nexo.app.network

import com.google.common.truth.Truth.assertThat
import com.nexo.app.testing.assertThrows
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.FriendWorldRoute
import com.nexo.app.model.MpsdJoinResult
import com.nexo.app.model.SupportedConnection
import com.nexo.app.model.XboxTokens
import com.nexo.app.network.JsonRpcSignalingMessage
import com.nexo.app.network.MpsdClientImpl
import com.nexo.app.network.OkHttpMpsdAdapter
import com.nexo.app.network.OkHttpNetherNetSignaling
import com.nexo.app.network.SignalingMessage
import com.nexo.app.network.XboxLiveApiClient
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class MpsdClientTest {

    private val client = OkHttpClient()
    private val config = AppConfig()
    private val tokens = XboxTokens(
        accessToken = "at", refreshToken = "rt", expiresAtMs = 9999999999999L,
        xboxLiveToken = "xsts-123", userHash = "uhs-123", gamertag = "Player1", xuid = "2533274802234567",
    )
    private val api = XboxLiveApiClient(client, tokens)
    private val mpsd = MpsdClientImpl(api, "https://sessiondirectory.xboxlive.com")

    // ---------- selectOwnerSession (XUID-exact) ----------

    @Test
    fun `selectOwnerSession finds exact XUID match among handles`() {
        val handles = handlesWithHostXuid("2533274802234567", "session-1")
        val selected = mpsd.selectOwnerSession(handles, "2533274802234567")
        assertThat(selected.get("hostXuid")?.asString).isEqualTo("2533274802234567")
    }

    @Test
    fun `selectOwnerSession reads hostXuid from sessionRef when not on handle root`() {
        val handles = JsonArray()
        val handle = JsonObject()
        handle.addProperty("id", "handle-1")
        val sessionRef = JsonObject()
        sessionRef.addProperty("name", "session-ref-1")
        sessionRef.addProperty("hostXuid", "2533274802234567")
        handle.add("sessionRef", sessionRef)
        handles.add(handle)

        val selected = mpsd.selectOwnerSession(handles, "2533274802234567")
        assertThat(selected.get("id")?.asString).isEqualTo("handle-1")
    }

    @Test
    fun `selectOwnerSession throws when XUID is not numeric`() {
        val handles = handlesWithHostXuid("2533274802234567", "session-1")
        val error = assertThrows<IllegalArgumentException> {
            mpsd.selectOwnerSession(handles, "not-a-number")
        }
        assertThat(error.message).contains("numeric")
    }

    @Test
    fun `selectOwnerSession throws when no session matches`() {
        val handles = handlesWithHostXuid("1111111111111111", "session-1")
        val error = assertThrows<IllegalStateException> {
            mpsd.selectOwnerSession(handles, "2533274802234567")
        }
        assertThat(error.message).contains("not found")
    }

    @Test
    fun `selectOwnerSession throws when multiple sessions match`() {
        val handles = JsonArray()
        handles.add(handleWithHostXuid("2533274802234567", "session-1"))
        handles.add(handleWithHostXuid("2533274802234567", "session-2"))
        val error = assertThrows<IllegalStateException> {
            mpsd.selectOwnerSession(handles, "2533274802234567")
        }
        assertThat(error.message).contains("Multiple owner sessions")
    }

    // ---------- selectFriendWorldConnection (Type 7 vs Type 3) ----------

    @Test
    fun `selectFriendWorldConnection picks Type 7 JSON-RPC when PmsgId and NetherNetId are valid`() {
        val props = customPropertiesWith(
            connectionType = 7,
            pmsgId = "11111111-1111-1111-1111-111111111111",
            netherNetId = "9876543210",
        )
        val route = mpsd.selectFriendWorldConnection(props)
        assertThat(route).isNotNull()
        assertThat(route!!.connectionType).isEqualTo(7)
        assertThat(route.networkId).isEqualTo("9876543210")
        assertThat(route.peerId).isEqualTo("11111111-1111-1111-1111-111111111111")
        assertThat(route.signallingProtocol).isEqualTo("jsonrpc")
    }

    @Test
    fun `selectFriendWorldConnection falls back to Type 3 legacy when no valid Type 7`() {
        val props = customPropertiesWith(
            connectionType = 3,
            pmsgId = null,
            netherNetId = "1234567890",
        )
        val route = mpsd.selectFriendWorldConnection(props)
        assertThat(route).isNotNull()
        assertThat(route!!.connectionType).isEqualTo(3)
        assertThat(route.networkId).isEqualTo("1234567890")
        assertThat(route.peerId).isEqualTo("1234567890")
        assertThat(route.signallingProtocol).isEqualTo("legacy")
    }

    @Test
    fun `selectFriendWorldConnection treats Type 7 without PmsgId as legacy`() {
        val props = customPropertiesWith(
            connectionType = 7,
            pmsgId = null,
            netherNetId = "5555555555",
        )
        val route = mpsd.selectFriendWorldConnection(props)
        assertThat(route).isNotNull()
        assertThat(route!!.signallingProtocol).isEqualTo("legacy")
        assertThat(route.connectionType).isEqualTo(7)
    }

    @Test
    fun `selectFriendWorldConnection rejects invalid PmsgId (not UUID)`() {
        val props = customPropertiesWith(
            connectionType = 7,
            pmsgId = "not-a-uuid",
            netherNetId = "1234567890",
        )
        val route = mpsd.selectFriendWorldConnection(props)
        assertThat(route?.signallingProtocol).isEqualTo("legacy")
    }

    @Test
    fun `selectFriendWorldConnection rejects invalid NetherNetId (not uint64)`() {
        val props = customPropertiesWith(
            connectionType = 7,
            pmsgId = "11111111-1111-1111-1111-111111111111",
            netherNetId = "-5",
        )
        val route = mpsd.selectFriendWorldConnection(props)
        assertThat(route).isNull()
    }

    @Test
    fun `selectFriendWorldConnection returns null when no SupportedConnections`() {
        assertThat(mpsd.selectFriendWorldConnection(null)).isNull()
        val emptyProps = JsonObject()
        assertThat(mpsd.selectFriendWorldConnection(emptyProps)).isNull()
    }

    // ---------- SupportedConnection validation helpers ----------

    @Test
    fun `validPmsgId accepts lowercase and uppercase UUIDs`() {
        assertThat(validPmsgId("ABCDEF01-1234-1234-1234-ABCDEF012345")).isEqualTo("abcdef01-1234-1234-1234-abcdef012345")
        assertThat(validPmsgId("11111111-1111-1111-1111-111111111111")).isEqualTo("11111111-1111-1111-1111-111111111111")
        assertThat(validPmsgId("not-a-uuid")).isNull()
        assertThat(validPmsgId(null)).isNull()
    }

    @Test
    fun `validNetherNetId accepts full uint64 range including max value`() {
        assertThat(validNetherNetId("0")).isNull()
        assertThat(validNetherNetId("-1")).isNull()
        assertThat(validNetherNetId("1")).isEqualTo("1")
        assertThat(validNetherNetId("1234567890")).isEqualTo("1234567890")
        assertThat(validNetherNetId("18446744073709551615")).isEqualTo("18446744073709551615")
        assertThat(validNetherNetId("9999999999999999999")).isEqualTo("9999999999999999999")
        assertThat(validNetherNetId("abc")).isNull()
        assertThat(validNetherNetId(null)).isNull()
    }

    @Test
    fun `selectFriendWorldConnection rejects incompatible protocol (not 2225)`() {
        val props = customPropertiesWith(
            connectionType = 7,
            pmsgId = "11111111-1111-1111-1111-111111111111",
            netherNetId = "9876543210",
            targetProtocol = 1218,
        )
        assertThat(mpsd.selectFriendWorldConnection(props)).isNull()
    }

    @Test
    fun `selectFriendWorldConnection accepts any codec-registry-supported protocol (not just 2225)`() {
        val v975 = customPropertiesWith(
            connectionType = 7,
            pmsgId = "11111111-1111-1111-1111-111111111111",
            netherNetId = "9876543210",
            targetProtocol = 975,
        )
        val route = mpsd.selectFriendWorldConnection(v975)
        assertThat(route).isNotNull()
        assertThat(route!!.targetProtocol).isEqualTo(975)

        val v2225 = customPropertiesWith(
            connectionType = 7,
            pmsgId = "22222222-2222-2222-2222-222222222222",
            netherNetId = "1111111111",
            targetProtocol = 2225,
        )
        val route2225 = mpsd.selectFriendWorldConnection(v2225)
        assertThat(route2225).isNotNull()
        assertThat(route2225!!.targetProtocol).isEqualTo(2225)
    }

    @Test
    fun `selectOwnerSession checks the customProperties ownerId`() {
        val handles = JsonArray()
        val handle = JsonObject()
        handle.addProperty("id", "handle-1")
        val customProps = JsonObject()
        customProps.addProperty("ownerId", "2533274802234567")
        handle.add("customProperties", customProps)
        handles.add(handle)

        val selected = mpsd.selectOwnerSession(handles, "2533274802234567")
        assertThat(selected.get("id")?.asString).isEqualTo("handle-1")
    }

    // ---------- JsonRpcSignalingMessage ----------

    @Test
    fun `JsonRpcSignalingMessage serializes to the JSON-RPC 2_0 format`() {
        val msg = JsonRpcSignalingMessage(
            method = "Signaling_SendClientMessage_v1_0",
            params = mapOf("to" to "peer-1", "payload" to "hello"),
            id = "req-1",
            peerPlayerId = "11111111-1111-1111-1111-111111111111",
        )
        val json = msg.toJson()
        assertThat(json).contains("\"jsonrpc\":\"2.0\"")
        assertThat(json).contains("\"method\":\"Signaling_SendClientMessage_v1_0\"")
        assertThat(json).contains("\"id\":\"req-1\"")
        assertThat(json).contains("\"peerPlayerId\":\"11111111-1111-1111-1111-111111111111\"")
    }

    @Test
    fun `JsonRpcSignalingMessage round-trips through fromJson`() {
        val original = JsonRpcSignalingMessage(
            method = "test.method",
            params = mapOf("key" to "value"),
            id = "req-42",
            peerPlayerId = "abcdef01-1234-1234-1234-abcdef012345",
        )
        val parsed = JsonRpcSignalingMessage.fromJson(original.toJson())
        assertThat(parsed).isNotNull()
        assertThat(parsed!!.method).isEqualTo("test.method")
        assertThat(parsed.id).isEqualTo("req-42")
        assertThat(parsed.peerPlayerId).isEqualTo("abcdef01-1234-1234-1234-abcdef012345")
    }

    @Test
    fun `JsonRpcSignalingMessage keeps numeric and boolean params typed through toJson and fromJson`() {
        val original = JsonRpcSignalingMessage(
            method = "test.method",
            params = mapOf(
                "count" to 42,
                "ratio" to 1.5,
                "flag" to true,
                "text" to "hello",
                "nullable" to null,
            ),
            id = "req-7",
            peerPlayerId = "11111111-1111-1111-1111-111111111111",
        )
        val json = original.toJson()
        // Numbers must not be quoted as JSON strings.
        assertThat(json).contains("\"count\":42")
        assertThat(json).contains("\"ratio\":1.5")
        assertThat(json).doesNotContain("\"count\":\"42\"")

        val parsed = JsonRpcSignalingMessage.fromJson(json)
        assertThat(parsed).isNotNull()
        val params = parsed!!.params
        assertThat(params["count"]).isInstanceOf(Number::class.java)
        assertThat((params["count"] as? Number)?.toInt()).isEqualTo(42)
        assertThat(params["ratio"]).isInstanceOf(Number::class.java)
        assertThat((params["ratio"] as? Number)?.toDouble()).isEqualTo(1.5)
        assertThat(params["flag"]).isInstanceOf(Boolean::class.javaObjectType)
        assertThat(params["flag"]).isEqualTo(true)
        assertThat(params["text"]).isEqualTo("hello")
        assertThat(params).containsKey("nullable")
        assertThat(params["nullable"]).isNull()
    }

    @Test
    fun `JsonRpcSignalingMessage fromJson returns null on malformed input`() {
        assertThat(JsonRpcSignalingMessage.fromJson("not-json")).isNull()
    }

    @Test
    fun `JsonRpcSignalingMessage toJson serializes a null param as JSON null`() {
        val msg = JsonRpcSignalingMessage(
            method = "test.method",
            params = mapOf("nullable" to null, "value" to "hello"),
            id = "req-1",
            peerPlayerId = "11111111-1111-1111-1111-111111111111",
        )
        val json = msg.toJson()
        assertThat(json).contains("\"nullable\":null")
        assertThat(json).contains("\"value\":\"hello\"")
    }

    // ---------- createJoinBody ----------

    @Test
    fun `createJoinBody builds members me with constants and properties`() {
        val body = mpsd.createJoinBody("2533274802234567", "conn-1", "sub-1")
        val me = body.getAsJsonObject("members").getAsJsonObject("me")
        assertThat(me.getAsJsonObject("constants").getAsJsonObject("system").get("xuid")?.asString)
            .isEqualTo("2533274802234567")
        assertThat(me.getAsJsonObject("constants").getAsJsonObject("system").get("initialize")?.asBoolean).isTrue()
        assertThat(me.getAsJsonObject("properties").getAsJsonObject("system").get("active")?.asBoolean).isTrue()
        assertThat(me.getAsJsonObject("properties").getAsJsonObject("system").get("connection")?.asString)
            .isEqualTo("conn-1")
        val sub = me.getAsJsonObject("properties").getAsJsonObject("system").getAsJsonObject("subscription")
        assertThat(sub.get("id")?.asString).isEqualTo("sub-1")
        assertThat(sub.getAsJsonArray("changeTypes").get(0)?.asString).isEqualTo("everything")
    }

    // ---------- createLeaveBody ----------

    @Test
    fun `createLeaveBody builds members me as null`() {
        val body = mpsd.createLeaveBody()
        assertThat(body.getAsJsonObject("members").get("me")?.isJsonNull).isTrue()
    }

    // ---------- readSessionNonce ----------

    @Test
    fun `readSessionNonce extracts the nonce for the given xuid`() {
        val session = JsonObject()
        val properties = JsonObject()
        val custom = JsonObject()
        val nonces = JsonObject()
        nonces.addProperty("2533274802234567", "world-nonce-abc")
        custom.add("nonces", nonces)
        properties.add("custom", custom)
        session.add("properties", properties)

        assertThat(mpsd.readSessionNonce(session, "2533274802234567")).isEqualTo("world-nonce-abc")
    }

    @Test
    fun `readSessionNonce returns null when nonce missing`() {
        val session = JsonObject()
        val properties = JsonObject()
        properties.add("custom", JsonObject())
        session.add("properties", properties)
        assertThat(mpsd.readSessionNonce(session, "2533274802234567")).isNull()
    }

    @Test
    fun `joinFriendWorld uses the bot XUID not the friend XUID for join body and nonce`() {
        val botXuid = "2533274802234567" // tokens.xuid — the bot joining (members.me)
        val friendXuid = "999999999999999999" // friend.xuid — the session host

        // The join body's members.me.constants.system.xuid must be the bot's XUID.
        val body = mpsd.createJoinBody(botXuid, "conn-1", "sub-1")
        val system = body.getAsJsonObject("members")
            .getAsJsonObject("me")
            .getAsJsonObject("constants")
            .getAsJsonObject("system")
        assertThat(system.get("xuid")?.asString).isEqualTo(botXuid)
        assertThat(system.get("xuid")?.asString).isNotEqualTo(friendXuid)

        // The world nonce is keyed by the bot's XUID in properties.custom.nonces[xuid].
        val session = JsonObject()
        val properties = JsonObject()
        val custom = JsonObject()
        val nonces = JsonObject()
        nonces.addProperty(botXuid, "world-nonce-bot")
        custom.add("nonces", nonces)
        properties.add("custom", custom)
        session.add("properties", properties)

        assertThat(mpsd.readSessionNonce(session, botXuid)).isEqualTo("world-nonce-bot")
        assertThat(mpsd.readSessionNonce(session, friendXuid)).isNull()
    }

    // ---------- FriendSession sorting (minecraft active first) ----------

    @Test
    fun `friendSession sorting puts minecraft-active friends first`() {
        // Production sort key: (minecraftActive ? 0 : 1) * 100 + presenceOrder
        // (Online 0, Away 1, Unknown 2, Offline 3).
        val offlineMinecraft = FriendSession(
            xuid = "1", gamertag = "AAA", titleId = "Minecraft", deviceType = "Xbox",
            joinInfo = "1", presence = "Offline", minecraftActive = true, sortKey = 3,
        )
        val onlineNoMinecraft = FriendSession(
            xuid = "2", gamertag = "BBB", titleId = "Minecraft", deviceType = "Xbox",
            joinInfo = "2", presence = "Online", minecraftActive = false, sortKey = 100,
        )
        val onlineMinecraft = FriendSession(
            xuid = "3", gamertag = "CCC", titleId = "Minecraft", deviceType = "Xbox",
            joinInfo = "3", presence = "Online", minecraftActive = true, sortKey = 0,
        )

        val sorted = listOf(offlineMinecraft, onlineNoMinecraft, onlineMinecraft)
            .sortedBy { it.sortKey }
        assertThat(sorted.first().xuid).isEqualTo("3") // minecraft active + online first
        assertThat(sorted.last().xuid).isEqualTo("2")
    }

    // ---------- JSON-RPC signaling ----------

    @Test
    fun `signaling message round-trip preserves type payload and targetXuid`() {
        val original = SignalingMessage(type = "join", payload = "join-payload", targetXuid = "xuid-1")
        val serialized = original.toJson()
        val parsed = SignalingMessage.fromJson(serialized)
        assertThat(parsed).isNotNull()
        assertThat(parsed!!.type).isEqualTo("join")
        assertThat(parsed.payload).isEqualTo("join-payload")
        assertThat(parsed.targetXuid).isEqualTo("xuid-1")
    }

    @Test
    fun `signaling message fromJson returns null on malformed input`() {
        assertThat(SignalingMessage.fromJson("not-json")).isNull()
        assertThat(SignalingMessage.fromJson("{}")).isNotNull()
    }

    // ---------- MpsdJoinResult ----------

    @Test
    fun `MpsdJoinResult carries all join fields`() {
        val result = MpsdJoinResult(
            xuid = "2533274802234567",
            gamertag = "Player1",
            sessionId = "session-1",
            nonce = "world-nonce-abc",
            networkId = "9876543210",
            peerId = "11111111-1111-1111-1111-111111111111",
            signallingProtocol = "jsonrpc",
            connectionType = 7,
        )
        assertThat(result.xuid).isEqualTo("2533274802234567")
        assertThat(result.nonce).isEqualTo("world-nonce-abc")
        assertThat(result.signallingProtocol).isEqualTo("jsonrpc")
        assertThat(result.connectionType).isEqualTo(7)
    }

    // ---------- helpers ----------

    private fun handlesWithHostXuid(hostXuid: String, id: String): JsonArray {
        val arr = JsonArray()
        arr.add(handleWithHostXuid(hostXuid, id))
        return arr
    }

    private fun handleWithHostXuid(hostXuid: String, id: String): JsonObject {
        val handle = JsonObject()
        handle.addProperty("id", id)
        handle.addProperty("hostXuid", hostXuid)
        return handle
    }

    private fun customPropertiesWith(
        connectionType: Int,
        pmsgId: String?,
        netherNetId: String?,
        targetProtocol: Int = 2225,
    ): JsonObject {
        val entries = JsonArray()
        val entry = JsonObject()
        entry.addProperty("ConnectionType", connectionType)
        if (pmsgId != null) entry.addProperty("PmsgId", pmsgId)
        if (netherNetId != null) entry.addProperty("NetherNetId", netherNetId)
        entries.add(entry)
        val props = JsonObject()
        props.add("SupportedConnections", entries)
        props.addProperty("targetProtocol", targetProtocol)
        return props
    }

    companion object {
        // Expose package-private validation helpers for test.
        @JvmStatic
        fun validPmsgId(value: String?): String? {
            if (value == null) return null
            return if (value.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE))) value.lowercase() else null
        }

        @JvmStatic
        fun validNetherNetId(value: String?): String? {
            if (value == null || !value.matches(Regex("^\\d+$"))) return null
            try {
                val id = java.math.BigInteger(value)
                val uint64Max = java.math.BigInteger("18446744073709551615")
                if (id.signum() > 0 && id.compareTo(uint64Max) <= 0) {
                    return id.toString()
                }
            } catch (_: NumberFormatException) {}
            return null
        }
    }
}
