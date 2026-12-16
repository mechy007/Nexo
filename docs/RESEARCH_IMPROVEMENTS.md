# Nexo Research & Improvement Report

**Target project:** `/data/user/0/ai.antigem/files/home/projects/Nexo`  
**Core alignment:** Android Minecraft Bedrock companion & multi-bot app (Jetpack Compose, Cloudburst `bedrock-connection:3.0.0.Beta14-SNAPSHOT`, `dev.kastle.netty` RakNet/NetherNet `1.7.4`, `tel.schich:libdatachannel-java-android:0.24.1.1`, `net.raphimc:MinecraftAuth:5.0.2`, Xbox Live MPSD + NetherNet friend worlds, LAN discovery, Realms, AI bot brain + `LocalWebSocketBridge`, manual control, fail-closed safety gates).  
**Evidence basis:** Direct inspection of Nexo source/tests (at `HEAD eec8d07` + working-tree edits on disk), plus direct inspection of published Maven `-sources.jar` artifacts (`dev.kastle.netty:netty-transport-nethernet:1.7.4`, `tel.schich:libdatachannel-java:0.24.1.1`, `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-20261022.191835-11`, `org.cloudburstmc.protocol:bedrock-codec:3.0.0.Beta14-20261022.191835-11`, `net.raphimc:MinecraftAuth:5.0.2`), `Kas-tle/ProxyPass` reference sources, and web verification of Xbox Live RTA/MPSD.

---

## Executive Summary & Priority Matrix

Nexo already has a solid multi-bot architecture (`NexoRuntime` → `BotForegroundService` → `BedrockBotClient` → `BotPacketListener` / `BotActionExecutor` / `BotBrainRunner` + `GameplayActionGate` + `SafetyMonitor`). However, inspecting the live code against the published libraries reveals **critical protocol mismatches** that prevent real-world Friend/NetherNet/Realms/online-RakNet joins from succeeding, plus **LAN 7551, bot gameplay, UX, and WebSocket bridge gaps**.

| Priority | Area | Key Finding / Fix | Certainty |
|---|---|---|---|
| **P0** | Friends / MPSD | `/handles/query` missing `?include=relatedInfo,customProperties` and reads `"value"`/`"handles"` instead of `"results"` | **Verified** (`ProxyPass` `SessionHandleQueryRequest` / `SessionHandleQueryResult`) |
| **P0** | Friends / RTA | `RtaClient` sends HTTP `POST /connections/` instead of WS JSON array `[1, 1, "https://sessiondirectory.xboxlive.com/connections/"]` and closes RTA prematurely | **Verified** (`ProxyPass` `XboxSessionManager.java` + Microsoft RTA docs) |
| **P0** | Protocol Version | `MpsdClientImpl` enforces `targetProtocol == 2225` (`1.26.60`), while transports/listeners hardcode `Bedrock_v975` (`975`, `1.26.20`) | **Verified** (`bedrock-codec` ships `v975`, `v1001`, `v2168`, `v2169`, `v2193`, `v2225`) |
| **P0** | NetherNet Signaling | `NetherNetXboxRpcSignaling` is constructed with host's `peerId` as *local* ID and `sendSignal` sends to `networkId` instead of `peerId` (`PmsgId`) | **Verified** (`NetherNetXboxRpcSignaling.java` L33, L171–188) |
| **P0** | WebRTC / `libdatachannel` | Drops TURN `username`/`password` from `IceServerInfo`; sends Bedrock packets before `DataChannel.onOpen`; lacks 9,999-byte SCTP chunking | **Verified** (`PeerConnectionConfiguration.java` L66, `NetherNetClientChannel.java` L336, `NetherNetChannel.java` L166) |
| **P0** | Bedrock Handshake & Crypto | Generates fresh random `KeyPair` instead of `BedrockAuthManager.sessionKeyPair`; skips `PlayStatus`/`ResourcePacks` before `StartGamePacket`; NetherNet uses wrong AES-CFB8 without trailer & wrong VarInt/compression order | **Verified** (`MinecraftMultiplayerSessionStartRequest.java`, `BedrockPeer.java`, `NetherNetBedrockPeer.java`, `DownstreamInitialPacketHandler.java`) |
| **P0** | Realms Join | `connectRealms` never calls `BedrockRealmsService.joinWorld()` to resolve `RealmsJoinInformation` (`address` + `networkProtocol`) | **Verified** (`RealmsJoinInformation.java`, `BedrockRealmsService.java`) |
| **P1** | LAN Discovery | RakNet `0x01`/`0x1c` works on `19132`/`19133`, but UDP `7551` NetherNet LAN (`NetherNetDiscovery` AES-ECB + HMAC-SHA256) is unused; `LanServerInfo` lacks transport type & dedup | **Verified** (`NetherNetDiscovery.java`, `NetherNetConstants.java`, `NetherNetScanner.java`) |
| **P1** | Bot Gameplay | `BotPacketListener` omits health/hunger/mobs/inventory/keepalive (`NetworkStackLatencyPacket`); `BotActionExecutor` omits required `PlayerAuthInputPacket` fields; `followPlayer` matches `entityId` instead of player name | **Verified** (Nexo `BotPacketListener.kt`, `BotActionExecutor.kt`, `PlayerAuthInputPacket.java`) |
| **P1** | WS Bridge | `BotBrainRunner.create()` never wires `broadcast`, so `LocalWebSocketBridge.broadcast()` is dead; manual JSON string interpolation can break on quotes | **Verified** (`NexoRuntime.kt` L89, `BotBrainRunner.kt` L342) |
| **P2** | Companion UX | Consolidate 6 bottom tabs to 4–5; fix light manifest theme + enable edge-to-edge dark system bars; add continuous touch look-pad & held-joystick 20 Hz tick loop | **Verified** (`AndroidManifest.xml`, `NexoApp.kt`, `ManualControlScreen.kt`, `NexoScreens.kt`) |

---

## 1. Minecraft Bedrock Friends / MPSD / NetherNet Join Reliability

### 1.1 MPSD `/handles/query` & `SupportedConnections` Parsing
**Current Nexo (`app/src/main/java/com/nexo/app/network/MpsdClient.kt`):**
- `getActivityHandles()` (L288–298) posts to `https://sessiondirectory.xboxlive.com/handles/query` **without** query parameters and reads `obj.getAsJsonArray("value") ?: obj.getAsJsonArray("handles")`.
- `selectFriendWorldConnection()` (L337–379) requires `targetProtocol == 2225` (with comment `"2225 for Minecraft 1.26.20"`).

**Verified Upstream Behavior (`Kas-tle/ProxyPass` `SessionHandleQueryRequest.java` L19 & `SessionHandleQueryResult.java` L10–112):**
1. The MPSD query URL must include `?include=relatedInfo,customProperties`:
   ```
   POST https://sessiondirectory.xboxlive.com/handles/query?include=relatedInfo,customProperties
   x-xbl-contract-version: 107
   ```
   Without `include=relatedInfo,customProperties`, MPSD omits `customProperties` (which holds `SupportedConnections`, `ownerId`, `protocol`, `Joinability`, `LanGame`).
2. The JSON array in the MPSD response is named **`results`** (`SessionHandleQueryResult.results`), not `"value"` or `"handles"` (keep `"results"` primary and `"value"`/`"handles"` only as fallback for existing mock tests).
3. Inside `customProperties.SupportedConnections[]`:
   - **ConnectionType `7`** with valid UUID `PmsgId` + uint64 `NetherNetId` → JSON-RPC signaling (`NetherNetXboxRpcSignaling`).
   - **ConnectionType `3`** (or `7` without `PmsgId`) with uint64 `NetherNetId` → Legacy signaling (`NetherNetXboxSignaling`).
   - Note: `customProperties.Joinability` and `relatedInfo.closed` / `relatedInfo.joinRestriction` / `membersCount < maxMembersCount` should also be checked so unjoinable/full lobbies are labeled clearly in UI.

**Protocol Version Mismatch (Critical):**
- In `org.cloudburstmc.protocol:bedrock-codec:3.0.0.Beta14-SNAPSHOT`:
  - `Bedrock_v975.CODEC`: `protocolVersion = 975`, `minecraftVersion = "1.26.20"`
  - `Bedrock_v1001.CODEC`: `protocolVersion = 1001`, `minecraftVersion = "1.26.30"`
  - `Bedrock_v2168.CODEC`: `protocolVersion = 2168`, `minecraftVersion = "1.26.40"`
  - `Bedrock_v2169.CODEC`: `protocolVersion = 2169`
  - `Bedrock_v2193.CODEC`: `protocolVersion = 2193`, `minecraftVersion = "1.26.50"`
  - `Bedrock_v2225.CODEC`: `protocolVersion = 2225`, `minecraftVersion = "1.26.60"`
- **Fix:** Replace the hardcoded `targetProtocol != 2225` check and hardcoded `Bedrock_v975.CODEC` across transports/listeners with a shared **`BedrockCodecRegistry`** mapping `protocolVersion -> BedrockCodec` (supporting `975`, `1001`, `2168`, `2169`, `2193`, `2225`). Pass `selectedCodec` (and `minecraftVersion` for `BedrockAuthManager`) into `ConnectInfo` and `BotSession` so Nexo matches whatever version the friend/server/LAN beacon advertises, and surface a clear `"Unsupported Bedrock protocol <N> (supported: 975..2225)"` status in the UI instead of silently hiding the friend.

---

### 1.2 Xbox Live RTA WebSocket Subscription (`wss://rta.xboxlive.com/connect`)
**Current Nexo (`MpsdClient.kt` L620–652, L700–758):**
- `FriendWorldDiscoveryImpl.joinFriendWorld()` calls `mpsd.joinSession()` *first* with `connectionId = System.currentTimeMillis().toString()`, then opens `RtaClient`, calls `rta.subscribe("/connections/", "{\"subscriptionId\":...}")` via **HTTP POST** to `sessiondirectory.xboxlive.com/connections/`, polls nonce via HTTP, and **immediately calls `rta.close()`** in `finally`.

**Verified Upstream Behavior (`ProxyPass` `XboxSessionManager.java` L56–182 & Xbox Live RTA protocol):**
1. **RTA uses WebSocket array frames, not HTTP POST:**
   - Connect `wss://rta.xboxlive.com/connect` with header `Authorization: XBL3.0 x=<uhs>;<xboxLiveXstsToken>` (from `BedrockAuthManager.xboxLiveXstsToken`).
   - On WebSocket open, send:
     ```json
     [1, 1, "https://sessiondirectory.xboxlive.com/connections/"]
     ```
   - RTA replies with a JSON array `[1, 1, 0, <subId>, {"ConnectionId": "<guid>"}]`. That **`ConnectionId` GUID** MUST be placed in `members.me.properties.system.connection` in the `PUT /handles/{handleId}/session` body!
   - Optional but high-value: also subscribe to `[1, 2, "https://social.xboxlive.com/users/xuid(<botXuid>)/friends"]` or session-change shoulder taps so presence/nonce updates push immediately instead of blind 1-second polling.
2. **Lifecycle:** MPSD removes `members.me` (and drops friend-world authorization) when the RTA WebSocket with that `ConnectionId` disconnects. `RtaClient` must stay open inside the active bot session (`BedrockBotClient` / `NetherNetBedrockTransport`) and only send `leaveSession()` + `rta.close()` on bot disconnect.
- **Certainty:** High (verified directly in `XboxSessionManager.java` L144–166 and Xbox Live MPSD/RTA specification).

---

### 1.3 NetherNet Signaling (`dev.kastle.netty:netty-transport-nethernet:1.7.4`)
**What `netty-transport-nethernet:1.7.4` already provides:**
- `NetherNetXboxSignaling` (`wss://signal.franchise.minecraft-services.net/ws/v1.0/signaling/<localNetworkId>`) — handles Type `0` keepalive ping every 5s, Type `1` signal send/receive, Type `2` TURN credentials parsing (`IceServerInfo`), Type `0` `NOT_FOUND`, and `SIGNAL_ACCEPT`/`ACK`.
- `NetherNetXboxRpcSignaling` (`wss://signal.franchise.minecraft-services.net/ws/v1.0/messaging/connect`) — handles JSON-RPC 2.0 `Signaling_TurnAuth_v1_0`, `Signaling_SendClientMessage_v1_0` (`Signaling_WebRtc_v1_0` + `Signaling_DeliveryNotification_V1_0`), `Signaling_ReceiveMessage_v1_0`, and `System_Ping_v1_0` every 50s.
- `NetherNetDiscoverySignaling` + `NetherNetDiscovery` + `NetherNetConstants` — full UDP `7551` AES/HMAC LAN discovery and signaling.
- `NetherNetChannel` / `NetherNetClientChannel` — reference SCTP 9,999-byte chunking/reassembly (`segments - 1 - i`) and handshake timeout/retry state machine (unavailable directly on Android only because it imports `dev.kastle.webrtc.*`).

**Bugs in Nexo's Current Signaling Usage (`NetherNetBedrockTransport.kt` & `MpsdClient.kt`):**
1. **Wrong `networkId` argument to `NetherNetXboxRpcSignaling` (`NetherNetBedrockTransport.kt` L185):**
   - `NetherNetXboxRpcSignaling(String networkId, String xboxToken)` takes the **client's own `localNetworkId`** as arg 1 (`AbstractNetherNetXboxSignaling.java` L60–61), NOT the host's `peerId`! Passing `connectInfo.peerId` sets `localNetworkId` to the remote host's UUID.
   - Fix: Use `NetherNetXboxRpcSignaling(mctoken)` (which generates a random unsigned `long` `localNetworkId`), and pass **`targetPeer = connectInfo.peerId`** (`PmsgId`) as the first arg to `signaling.sendSignal(targetPeer, ...)` when `signallingProtocol == "jsonrpc"`, vs `connectInfo.networkId` when `signallingProtocol == "legacy"`.
2. **Dead/Conflicting `OkHttpNetherNetSignaling` (`MpsdClient.kt` L916–965):**
   - Connects to `${config.nethernetSignalingUrl}?access_token=$accessToken` (wrong auth format; Mojang signaling requires `Authorization: MCToken ...` header and `/ws/v1.0/signaling/<id>` or `/ws/v1.0/messaging/connect`), and is unused by `NetherNetBedrockTransport`. Remove or replace with a thin facade over Kastle's `NetherNetClientSignaling`.
3. **Auth Header & Expiry (`AuthManager.kt` L335–375, L493–506):**
   - `NetherNetXboxSignaling` / `NetherNetXboxRpcSignaling` require `MinecraftSession.getAuthorizationHeader()` (`"MCToken ..."`), obtained after PlayFab login (`BedrockAuthManager.playFabToken` → `minecraftSession`).
   - `AuthManager.ensureValidTokens()` only checks `tokens.isExpired()` (`msaToken.expireTimeMs`), even though `xboxLiveXstsToken`, `minecraftSession` (`MCToken`), and `minecraftMultiplayerToken` have **shorter lifetimes** than the MSA refresh token! Keep the `BedrockAuthManager` instance active (persisting via `changeListeners`) and call `mgr.minecraftSession.upToDate`, `mgr.xboxLiveXstsToken.upToDate`, `mgr.minecraftMultiplayerToken.upToDate`, and `mgr.realmsXstsToken.upToDate` before every join.

---

### 1.4 `libdatachannel-java-android` (`tel.schich.libdatachannel`) Readiness & TURN Fixes
**Bugs in `NetherNetBedrockTransport.kt`:**
1. **TURN credentials silently dropped (L116):**
   - `val iceUris = iceServers.flatMap { it.urls().map { URI(it) } }` discards `IceServerInfo.username()` and `IceServerInfo.password()`.
   - Per `PeerConnectionConfiguration.java` L66, `libdatachannel` parses TURN auth from URI userinfo:
     `turn:<urlEncodedUser>:<urlEncodedPass>@host:port?transport=udp` (same for `turns:`). Without this, connections fail across mobile carrier NAT / symmetric NAT.
2. **Handshake starts before `DataChannel.onOpen` (L144–170):**
   - `performBedrockHandshake()` runs immediately after `pc.createDataChannel(...)` without awaiting `reliableChannel.onOpen`! `reliableChannel.isOpen` is still `false`, so `RequestNetworkSettingsPacket` fails or is dropped.
   - **Fix:** Suspend on a `CompletableDeferred<Unit>` completed by `reliableChannel.onOpen.register { ... }` (mirroring `NetherNetClientChannel.java` L336–353), with a configurable handshake timeout (e.g. `10_000 ms`) and retry loop cycling `connectionId` on `PeerState.FAILED` or timeout, plus `signaling.setNotFoundHandler { ... }` for fast failure when a friend goes offline.
3. **Missing 9,999-byte SCTP fragmentation (L501–505):**
   - `NetherNetChannel.java` (L166–187) splits outbound frames larger than `MAX_SCTP_MESSAGE_SIZE - 1 = 9999` bytes into chunks prefixed with `(segments - 1 - i).toByte()`, where `0` marks the final segment.
   - `NetherNetBedrockTransport.sendBedrockPacket()` sends `0x00` regardless of payload size, which fails `rtcSendMessage` whenever a packet (`LoginPacket` with skin/JWTs) exceeds SCTP `maxMessageSize`.
   - Also in `onDataChannelMessage` (L249): `segmentBuffers.getOrPut(0L)` is fine for single `ReliableDataChannel`, but clear it on `onClosed`/reset and guard against out-of-order/corrupt sequence jumps just like `NetherNetChannel.java` L73–82.

---

### 1.5 Bedrock Handshake, KeyPair Binding, Pipeline Framing & Realms
Inspecting `MinecraftAuth`, `Cloudburst Protocol`, and `Kas-tle/ProxyPass` uncovered **five** compounding protocol bugs in `RakNetBedrockTransport.kt` and `NetherNetBedrockTransport.kt`:

1. **Wrong `KeyPair` for Authenticated Login & ECDH (`RakNetBedrockTransport.kt` L83, `NetherNetBedrockTransport.kt` L92):**
   - `MinecraftMultiplayerSessionStartRequest.java` L44 and `BedrockAuthManager.java` L281/285 bind `minecraftMultiplayerToken` and `minecraftCertificateChain` to `BedrockAuthManager.sessionKeyPair`.
   - Both transports currently call `EncryptionUtils.createKeyPair()` (generating a *brand-new unrelated keypair*), so ECDH `EncryptionUtils.getSecretKey(keyPair.private, remoteKey, salt)` derives the **wrong AES key** on authenticated servers!
   - **Fix:** Expose `sessionKeyPair` from `BedrockAuthManager` into `ConnectInfo` (or via `AuthManager`) and use it for both signing `LoginPacket.clientJwt` and ECDH key derivation.
2. **Invalid `LoginPacket.clientJwt` (`RakNetBedrockTransport.kt` L157/161, `NetherNetBedrockTransport.kt` L444/448):**
   - Currently passes `mctoken` or `multiplayerToken` as `clientJwt`. Bedrock servers expect `clientJwt` to be a **client-signed ES384 JWT** (`x5u` = `sessionKeyPair.public` Base64, signed by `sessionKeyPair.private`) containing Bedrock `ClientData` claims (`ClientRandomId`, `CurrentInputMode`, `DefaultInputMode`, `DeviceId`, `DeviceModel`, `DeviceOS` = `1` for Android, `GameVersion`, `GuiScale`, `LanguageCode`, `PlatformOfflineId`, `PlatformOnlineId`, `SelfSignedId`, `ServerAddress`, `SkinId`, `SkinData`, `SkinImageHeight`, `SkinImageWidth`, `SkinGeometryData`, `CapeData`, `PlayFabId`, `ThirdPartyName`, `UIProfile`, etc. — plus `worldNonce` / PlayFab claims when applicable).
   - Also pass `tokens` into `BedrockBotClient.connectRakNet()` so online-mode RakNet servers receive `TokenPayload(..., AuthType.FULL)` or `CertificateChainPayload(..., AuthType.FULL)` instead of always falling back to `AuthType.SELF_SIGNED`.
3. **Incomplete Handshake State Machine (`performBedrockHandshake()` in both transports):**
   - Both transports assume `StartGamePacket` arrives immediately after `ClientToServerHandshakePacket`.
   - Real Bedrock servers (BDS, Realms, Friend Worlds) send:
     `NetworkSettingsPacket` → (`ServerToClientHandshakePacket` → `ClientToServerHandshakePacket`) → `PlayStatusPacket(LOGIN_SUCCESS)` → `ResourcePacksInfoPacket` → reply `ResourcePackClientResponsePacket(HAVE_ALL_PACKS)` → `ResourcePackStackPacket` → reply `ResourcePackClientResponsePacket(COMPLETED)` → `StartGamePacket` → client sends `RequestChunkRadiusPacket` + `ClientCacheStatusPacket(false)` + `SetLocalPlayerAsInitializedPacket(runtimeEntityId)`.
   - **Fix:** Replace linear `inboundPacketChannel.receive()` assumptions with a `PacketHandler` / loop that handles `PlayStatusPacket`, `ResourcePacksInfoPacket`, `ResourcePackStackPacket`, and `DisconnectPacket` cleanly until `StartGamePacket` arrives.
4. **NetherNet Pipeline Framing, Compression & Encryption (`NetherNetBedrockTransport.kt` L227–505):**
   - Compare Nexo's manual byte code to `ProxyPass` `NetherNetBedrockChannelInitializer.java` + `NetherNetBedrockPeer.java`:
     - **True Netty Pipeline Order (Outbound):** `BedrockPeer` → `BedrockPacketCodec_v3` → `NetherNetPacketEncoder` (`[VarInt len][packet]`) → `NetherNetCompressionEncoder` (`[0x00/0x01/0xFF]` + `Zlib.RAW`) → `NetherNetEncryptionEncoder` (`AES/CTR/NoPadding` `cipher.update` + 8-byte SHA-256 trailer) → `NetherNetDataChannel` (1-byte segment prefix + 9,999B chunking).
     - **Nexo's current mismatches:**
       1. Encrypts/decrypts *outside* the 1-byte segment prefix instead of *inside* segment reassembly.
       2. Uses `AES/CFB8/NoPadding` (`EncryptionUtils.createCipher(false, ...)`) instead of `AES/CTR/NoPadding` (`gcm = true` for protocol `>= 428`, per `BedrockPeer.java` L317), calls `doFinal()` per frame (resetting CTR state), and omits the 8-byte SHA-256 trailer.
       3. Note from `ProxyPass` `DownstreamInitialPacketHandler.java` L58–62: **modern NetherNet hosts often skip Bedrock-layer encryption** (`!(channel instanceof NetherNetChannel)`) because WebRTC DTLS already encrypts the link! Only enable Bedrock encryption on NetherNet if the host actually sends `ServerToClientHandshakePacket` *and* negotiate/test whether the host encrypts subsequent frames (or reuse `NetherNetBedrockPeer` directly over `NetherNetDataChannel`).
       4. Puts VarInt length *outside* compression instead of *inside* compression (`BedrockBatchDecoder` reads multiple `[VarInt len][packet]` entries inside one decompressed batch).
       5. Uses fixed `ByteArray(65536)` buffers for `Inflater`/`Deflater`, truncating large `BiomeDefinitionListPacket` / `CreativeContentPacket` / `LevelChunkPacket` batches.
   - **Recommended fix:** Wire `NetherNetDataChannel`'s Netty pipeline directly with `NetherNetPacketDecoder`/`Encoder`, `CompressionCodec` (or `NetherNetCompression*`), `BedrockBatchDecoder`/`Encoder`, `BedrockPacketCodec_v3`, and `BedrockClientSession` (`BedrockPeer`), eliminating manual packet re-encoding/decoding entirely.
5. **Realms Join Resolution (`AuthManager.kt` L298–308, `BedrockBotClient.kt` L189–204):**
   - `MinecraftAuthAdapterImpl.listRealmsWorlds()` currently calls `realmsService.joinWorld(server)` for *every* listed Realm (causing slow N+1 requests and spurious join calls), then discards the `RealmsJoinInformation`!
   - Meanwhile, `BedrockBotClient.connectRealms()` calls `NetherNetBedrockTransport` with `host = ""`, `port = 0`, `networkId = null`.
   - **Fix:** `listRealmsWorlds()` should only call `realmsService.getWorlds()`. Only when the user taps **Join Realm**, call `realmsService.joinWorld(server)` on `Dispatchers.IO` and inspect `RealmsJoinInformation`:
     - `PROTOCOL_DEFAULT` (`"DEFAULT"`) → parse `address` as `host:port` and connect via `RakNetBedrockTransport`.
     - `PROTOCOL_NETHERNET` (`"NETHERNET"`) → connect via `NetherNetXboxSignaling` using `address` as `networkId`.
     - `PROTOCOL_NETHERNET_JSONRPC` (`"NETHERNET_JSONRPC"`) → connect via `NetherNetXboxRpcSignaling` using `address` (`PmsgId` / `networkId`).

---

## 2. Minecraft Bedrock LAN Discovery (RakNet `19132` + NetherNet `7551`)

### 2.1 How Modern Bedrock (1.21+ / 1.26+) Advertises LAN Worlds
1. **Classic RakNet LAN / Dedicated Servers (UDP `19132` / `19133`):**
   - Client broadcasts `Unconnected Ping (0x01)`: `[0x01][8B timestamp][16B RAKNET_MAGIC][8B clientGuid]`.
   - Server replies to the **client's source UDP port** with `Unconnected Pong (0x1c)`: `[0x1c][8B time][8B serverGuid][16B magic][2B BE len][UTF-8 string]`.
   - Payload format (see Cloudburst `BedrockPong.java` L28–91):
     `MCPE;<motd>;<protocol>;<version>;<players>;<maxPlayers>;<serverId>;<subMotd>;<gameType>;<nintendoLimited>;<ipv4Port>;<ipv6Port>;...`
2. **NetherNet LAN Worlds (UDP `7551`):**
   - Used by modern Minecraft Bedrock (Windows/Android/iOS/Console) when hosting a local world over NetherNet LAN.
   - Already implemented in `dev.kastle.netty:netty-transport-nethernet:1.7.4` (`NetherNetDiscovery.java`, `NetherNetDiscoverySignaling.java`, `NetherNetConstants.java`, `NetherNetScanner.java`):
     - Key: `SHA-256(0xDEADBEEFL as 8-byte little-endian)`.
     - Wire envelope: `[32B HMAC-SHA256 signature of plaintext]` + `AES/ECB/PKCS5Padding( [2B LE length][2B LE packetId][8B LE senderId][8B zero padding][body] )`.
     - Client sends `ID_DISCOVERY_REQUEST (0x00)` to `255.255.255.255:7551` (and subnet broadcasts).
     - Host replies with `ID_DISCOVERY_RESPONSE (0x01)` containing `[4B LE hexLen][UTF-8 hex string]` decoding to:
       `[1B version][VarInt+UTF8 serverName][VarInt+UTF8 levelName][1B gameType<<1][4B LE playerCount][4B LE maxPlayers][1B isEditor][1B isHardcore]` (+ optional `transportLayer`, `connectionType`).
     - Subsequent WebRTC signaling (`CONNECTREQUEST`, `CANDIDATEADD`, `CONNECTRESPONSE`) for joining that LAN world ALSO runs encrypted over UDP `7551` via `ID_DISCOVERY_MESSAGE (0x02)` (`NetherNetDiscoverySignaling`).

### 2.2 Gaps in Current `LanDiscovery.kt` & `LanPacketParser.kt`
`LanDiscovery.kt` was recently improved to use a single `DatagramSocket`, acquire `WifiManager.MulticastLock`, and broadcast `LanPacketParser.buildUnconnectedPing()` to `255.255.255.255` + active IPv4 interface broadcast addresses on `19132`/`19133`. Remaining gaps:
1. **No NetherNet LAN (`7551`) scanning or parsing:** `LanDiscovery` never sends `ID_DISCOVERY_REQUEST` to port `7551` and `LanPacketParser` cannot decrypt AES/HMAC `ID_DISCOVERY_RESPONSE` packets.
   - **Action:** Reuse `dev.kastle.netty.channel.nethernet.NetherNetConstants.encryptDiscoveryPacket` / `decryptDiscoveryPacket` (or `NetherNetDiscovery` directly!) in a dual-stack `LanDiscovery` scanner that sends *both* RakNet `0x01` (to `19132`/`19133`) and NetherNet `0x00` (to `7551`), or runs `NetherNetDiscovery` alongside the RakNet UDP socket.
2. **Connecting to discovered NetherNet LAN worlds:** Add `transport: BotType` (`RakNet` vs `NetherNet`), `netherNetId: String?`, `levelName: String?`, and `subMotd: String?` to `LanServerInfo`. When the user taps a NetherNet LAN server in UI, connect via `NetherNetBedrockTransport` using `NetherNetDiscoverySignaling` (`NetherNetConstants.DISCOVERY_PORT`) instead of `RakNetBedrockTransport`!
3. **Deduplication & Dispatcher Hygiene:**
   - `LanDiscovery` defaults to `Dispatchers.Default` for blocking `socket.receive()` — change default to `Dispatchers.IO`.
   - `NexoController.startLanScan()` appends `lanServersState.value + info`, creating duplicate list items every 2 seconds. Deduplicate by `(transport, address, port, netherNetId)` and update `playerCount`/`timestampMs` in place.
   - `LanPacketParser` can use Cloudburst's `BedrockPong.fromRakNet()` for standard `0x1c` strings so `subMotd`, `gameType`, `ipv4Port`, `ipv6Port`, and `serverId` are parsed identically to Cloudburst.

---

## 3. Bedrock Bot Capabilities & Gameplay Enhancements

Inspecting `BotWorldState.kt`, `BotPacketListener.kt`, `BotActionExecutor.kt`, and `BotBrainRunner.kt` shows a clean foundation with several high-value protocol/gameplay upgrades:

### 3.1 Fix Existing Gameplay & Brain Bugs
1. **Server-Authoritative Movement (`PlayerAuthInputPacket`, `BotActionExecutor.kt` L282–300):**
   - Modern Bedrock (`Bedrock_v818`+, including `v975`–`v2225`) defaults to `AuthoritativeMovementMode.SERVER_WITH_REWIND`.
   - `BotActionExecutor.sendInput()` currently leaves `inputMode`, `playMode`, `inputInteractionModel`, `delta`, `analogMoveVector`, `rawMoveVector`, `interactRotation`, and `cameraOrientation` `null`/unset, and never initializes `currentTick` from `StartGamePacket.currentTick`.
   - **Fix:** Initialize `currentTick = packet.currentTick`, populate `inputMode = InputMode.TOUCH`, `playMode = ClientPlayMode.SCREEN`, `inputInteractionModel = InputInteractionModel.TOUCH`, `delta = step - prevPos`, `analogMoveVector` / `rawMoveVector` from normalized strafe/forward, `interactRotation = Vector2f.from(pitch, yaw)`, `cameraOrientation`, and update `BotWorldStateStore` with the bot's predicted position/yaw/pitch each tick (reconciling on `CorrectPlayerMovePredictionPacket` / `MovePlayerPacket`). Also send `PlayerAuthInputPacket` at a steady 20 Hz *even when stationary* if the server expects client ticks, or avoid `SafetyMonitor` false positives (see #4 below).
2. **`followPlayer(name)` bug (`BotActionExecutor.kt` L246):**
   - Checks `it.type == "player" && it.entityId.toString() == followName` — it compares against numeric `entityId` instead of the player's **username**!
   - **Fix:** Parse `AddPlayerPacket.username` (and `PlayerListPacket`) into `EntityInfo.name`, and match `it.name.equals(followName, ignoreCase = true) || it.entityId.toString() == followName`.
3. **Hardcoded `TextPacket.sourceName = "Nexo"` (`BotActionExecutor.kt` L72):**
   - Pass the authenticated player's `gamertag` (or bot display name) rather than `"Nexo"`.
4. **`SafetyMonitor` `stale_position` lockout (`GameplaySafetyGate.kt` L176–180):**
   - `lastPositionAtMs` only updates when `MovePlayerPacket` or `StartGamePacket` arrives. On `SERVER_WITH_REWIND` servers, the server does not send `MovePlayerPacket` when the bot stands still — after 7 seconds (`positionStaleMs = 7000`), `SafetyMonitor` blocks ALL autonomous actions with `stale_position`!
   - **Fix:** Track `lastServerAckAtMs` / `lastPacketAtMs` (from `NetworkStackLatencyPacket` / `PlayerAuthInputPacket` loop / `MovePlayerPacket` / chunk ticks) instead of requiring `MovePlayerPacket` every 7s when idle.
5. **Loop config bug (`BotBrainRunner.kt` L318):**
   - Line 318 checks `config.provider == AiBrainProvider.RULE_BASED` using the stale initial `config` instead of `fresh`, and never recreates `LlmBrainClient` when `fresh` changes provider/model/baseUrl/API key!

### 3.2 High-Value Packet & Capability Additions (Aligned with `Bedrock_v975`–`v2225`)
All packet classes below are verified present in `bedrock-codec:3.0.0.Beta14-SNAPSHOT`:

| Capability | Bedrock Packets | Value to Nexo |
|---|---|---|
| **Keepalive & Anti-cheat Ping** | `NetworkStackLatencyPacket` (echo `timestamp` when `fromServer == true`) | Prevents idle/timeout kicks on BDS, Realms, and anti-cheat servers |
| **Real Vitals & Auto-Respawn** | `UpdateAttributesPacket` (`minecraft:health`, `minecraft:player.hunger`), `SetHealthPacket`, `RespawnPacket` | Makes `LiveSystemHealthCard` vitals bars and `SafetyMonitor.criticalHealth` actually work (currently stuck at `20/20`) |
| **Full Entity & Mob Radar** | `AddEntityPacket`, `MoveEntityAbsolutePacket`, `MoveEntityDeltaPacket`, `PlayerListPacket`, `SetEntityMotionPacket` | Populates hostile/passive mobs and player names on `TacticalEntityRadar` and in LLM `observation` |
| **Inventory & Hotbar** | `InventoryContentPacket`, `InventorySlotPacket`, `MobEquipmentPacket` | Shows held item/hotbar in UI & LLM observation; enables `equip_slot` and `eat` / `use_item` |
| **Chat & Slash Commands** | `CommandRequestPacket` (`commandOriginData`), `CommandOutputPacket` | Lets companion execute `/tp`, `/locate`, `/gamemode`, `/say` cleanly via gated action |
| **Block / Chunk Awareness** | `LevelChunkPacket`, `SubChunkPacket`, `UpdateBlockPacket` + lightweight local heightmap/voxel cache | Replaces blind straight-line `boundedStep` with 2.5D A* obstacle/lava/cliff avoidance and `SafetyMonitor` hazard checks |
| **Block Breaking / Placing** | `PlayerAuthInputData.PERFORM_BLOCK_ACTIONS` (`PlayerBlockActionData` `START_BREAK`/`STOP_BREAK`/`CRACK_BREAK`) + `PERFORM_ITEM_INTERACTION` (`ItemUseTransaction`) | Unlocks gated `"mine"` / `"build"` / `"interact"` skills already listed in `GameplayPlanner.ALLOWED`! |
| **Session Resilience** | `TransferPacket`, `DisconnectPacket`, exponential backoff reconnect | Surfacing real kick messages in UI and auto-reconnecting (respecting `emergencyStopped`) |

Also fix `NexoController` session ID allocation (`"bot_${botClient.getSessions().size}"` at L338/350/372), which collides when bot 0 stops while bot 1 is still running (`UUID` or monotonic `AtomicInteger` fixes this).

---

## 4. Android Companion UX & Material 3 Polish

Reviewing `AndroidManifest.xml`, `NexoTheme.kt`, `NexoApp.kt`, `NexoScreens.kt`, `ManualControlScreen.kt`, and `TacticalWidgets.kt`:

1. **System Theme & Edge-to-Edge (`AndroidManifest.xml` L27/34, `NexoActivity`):**
   - `AndroidManifest.xml` sets `@android:style/Theme.Material.Light.NoActionBar`, causing a bright white flash and light status/nav bars around Nexo's `#0D121B` dark tactical UI.
   - **Fix:** Define a dark `values/themes.xml` (`Theme.Nexo` with `#0D121B` windowBackground), call `enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(...), navigationBarStyle = SystemBarStyle.dark(...))` in `NexoActivity.onCreate`, and use `Scaffold` `contentWindowInsets` + `imePadding()` so keyboards and gesture bars never overlap controls.
2. **Streamline Navigation from 6 Tabs to 4–5 Destinations (`NexoApp.kt` L138–184):**
   - Material 3 `NavigationBar` recommends **3–5 destinations**; 6 tabs (`Home`, `Manual`, `Friends`, `Skills`, `Activity`, `Settings`) crowd labels on standard phones.
   - **Recommended IA (4 or 5 tabs):**
     1. **Bots** (active bots, telemetry, radar, pending confirmations, quick E-Stop)
     2. **Deploy** (segmented switch: *Friends* | *LAN* | *Realms* | *Direct IP* — removes scrolling past 5 stacked cards!)
     3. **Control** (Manual joystick + touch look pad + Quick Skills + AI Brain toggle)
     4. **Activity** (Brain decision log, In-game chat input + log, Diagnostics)
     - Move **Settings** (Xbox Account, Local WS Bridge, Notifications) to a `TopAppBar` gear `IconButton` sheet/route (or keep as 5th tab and merge `Manual` + `Skills` into `Control`).
   - Deduplicate the Xbox Device-Code card currently copy-pasted between `FriendsAndDeployScreen` (L282–377) and `SettingsScreen` (L930–991) into a single `XboxAuthCard` composable.
3. **Manual Control Ergonomics (`ManualControlScreen.kt`):**
   - **Bug in `ManualJoystick` (L392–409):** `detectDragGestures.onDrag` only fires when the finger *moves*. Holding the thumb steady at full forward sends **zero** packets after the initial move! Run a `LaunchedEffect(tracking, strafe, forward, ...)` 20 Hz loop (`delay(50)`) while `tracking == true` so holding the stick walks smoothly.
   - **Touch Look Pad:** Replace (or supplement) the 4 discrete `LOOK LEFT/RIGHT/UP/DOWN` buttons with a right-hand drag pad (`detectDragGestures`) that maps `dragAmount` to smooth `yawDelta`/`pitchDelta`.
   - **Interactive Radar (`TacticalEntityRadar`):** Make player/entity blips tappable or list nearest players below the radar with one-tap `Look` / `Follow` actions, and add haptic feedback (`HapticFeedbackType.LongPress`) on `E-Stop` and confirmation prompts.
4. **Foreground Service Notification & Lifecycle (`BotForegroundService.kt`):**
   - Replace `android.R.drawable.ic_dialog_info` with Nexo's vector icon, dynamically update notification text as bots connect/disconnect (`"2 bots active • WorldName"`), add a `STOP_ALL` notification action button, and read `maxConcurrentBots` from shared config rather than `AppConfig()` literal.

---

## 5. External Ecosystem, WebSocket Bridge & Tooling Compatibility

### 5.1 Upgrading `LocalWebSocketBridge` for External AI Agents (Mineflayer / MCP Parity)
**Current gaps (`NexoRuntime.kt` L67–78, `LocalWebSocketBridge.kt`, `BotBrainRunner.kt` L342):**
1. **Events are never broadcast:** `BotBrainRunner.create(...)` omits the `broadcast` parameter, so `NexoRuntime.wsBridge.broadcast(...)` is never invoked! Wire `NexoRuntime.wsBridge::broadcast` into `BotBrainRunner` (and into `BotPacketListener` / `BotActionExecutor`).
2. **Broken manual JSON formatting:** `BotPacketListener` (L120, 169, 190, 201), `BotActionExecutor` (L78–227), and `BotBrainRunner` (L322) build JSON via raw string interpolation (`"message":"$message"`), producing invalid JSON if any chat/player name contains `"`, `\`, or newlines. Serialize all bridge events with `Gson` or `kotlinx.serialization`.
3. **Missing protocol ergonomics for external agents:**
   - Add versioned envelope `{"v":1,"kind":"event|request|response","id":"...","botId":"...","type":"...","data":{...}}`.
   - Send an initial `hello` + `bots_snapshot` on `channelActive` (and support `{"action":"list_bots"}` / `{"action":"get_state","botId":"..."}` queries).
   - Return structured `ack` / `error` responses with `GameplayActionGate.Decision` (`ELIGIBLE`, `AWAITING_CONFIRMATION`, `DENIED`, `ENGINE_NOT_READY`) and `SafetyMonitor.blockers` instead of silent drops.
   - Add optional shared-secret bearer auth (`?token=...` or `Authorization` header) on loopback `127.0.0.1` so untrusted local apps/browsers cannot command bots when the bridge is active, and remove `LoggingHandler(LogLevel.INFO)` from `LocalWebSocketBridge` (L61) to avoid noisy/sensitive logcat spam.

### 5.2 Recommended Kotlin / Android Libraries & Build Hygiene
- **`kotlinx-serialization-json`:** Already declared in `gradle/libs.versions.toml` (`serialization = "1.9.0"`), unused in `app/build.gradle.kts`. Either wire it for zero-reflection schema parsing (eliminating ProGuard issues on bridge/AI models) or standardize cleanly on `Gson` and remove unused version catalog entries (`coroutines = "1.7.3"`, `material3 = "1.3.1"`, `serialization = "1.9.0"`).
- **Reuse `OkHttpClient` (`LlmBrainClient.kt` L52–53):** `LlmBrainClient.create()` allocates a new `OkHttpClient()` (and thread pool!) per bot brain; inject `NexoController.okHttpClient` / a shared singleton `OkHttpClient` instead.
- **Structured LLM outputs & local Termux/Ollama support:** Support `response_format: { type: "json_object" }` (OpenAI/compatible) and `responseMimeType: "application/json"` (Gemini), plus an `Ollama / Local OpenAI` preset (`http://127.0.0.1:11434/v1`) for running local models on-device in Termux alongside Nexo!
- **`androidx.navigation:navigation-compose` + `lifecycle-viewmodel-compose`:** Cleanly back multi-screen navigation and survive configuration changes with `SavedStateHandle` instead of `mutableStateOf` tab index in `NexoApp`.
- **ProGuard/R8 cleanup (`app/proguard-rules.pro` & `app/build.gradle.kts`):**
  - Remove stale `org.webrtc.**` / `org.webrtc.NativeLibrary` rules (L42–47) — Nexo uses `tel.schich.libdatachannel.*` (`tel.schich.**` is already kept).
  - Keep `isMinifyEnabled = true` for `release` (and CI verification), consider `isMinifyEnabled = false` on local `debug` builds for fast Compose previews/debugging while keeping a CI R8 verification job.
