# Nexo Dependency & API Verification Reference

Verified against live Maven repositories (`curl`), downloaded `.pom` / `.module` / `.aar` / `-sources.jar` artifacts, and upstream GitHub sources on `2026-12-15`.

---

## 1. Verified Maven Repositories & Coordinates

| Dependency | Verified Repository | HTTP Check | Packaging / Notes |
|---|---|---|---|
| `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-SNAPSHOT` | `https://repo.opencollab.dev/maven-snapshots/` | `200` (`maven-metadata.xml` build `3.0.0.Beta14-20261022.191835-11`) | JAR; pulls `bedrock-codec:3.0.0.Beta14-SNAPSHOT`, `org.cloudburstmc.netty:netty-transport-raknet:1.1.0.CR4-SNAPSHOT`, `io.airlift:aircompressor:0.27` |
| `dev.kastle.netty:netty-transport-raknet:1.7.4` | `mavenCentral()` (`https://repo1.maven.org/maven2/`) | `200` | JAR; uses package `org.cloudburstmc.netty.*` (same package as Cloudburst's RakNet) |
| `dev.kastle.netty:netty-transport-nethernet:1.7.4` | `mavenCentral()` (`https://repo1.maven.org/maven2/`) | `200` | JAR; pulls `dev.kastle.webrtc:webrtc-java:1.0.3`, `io.netty:netty-codec-http:4.1.130.Final`, `gson:2.13.2`, `jose4j:0.9.6` |
| `tel.schich:libdatachannel-java-android:0.24.1.1` | `mavenCentral()` (`https://repo1.maven.org/maven2/`) | `200` | AAR (`jni/{arm64-v8a,armeabi-v7a,x86,x86_64}/libdatachannel-java.so`); pulls `tel.schich:libdatachannel-java:0.24.1.1` |
| `net.raphimc:MinecraftAuth:5.0.2` | `mavenCentral()` (`https://repo1.maven.org/maven2/`) (also `https://maven.lenni0451.net/releases/`) | `200` | JAR; pulls `gson:2.14.0`, `net.lenni0451.commons:httpclient:1.9.2`, `net.lenni0451.commons:gson:1.9.2` |

### Critical Issues Found in `projects/Nexo` Gradle Config

1. **Unreachable repos in `settings.gradle.kts`**:
   - `https://repo.cloudburstmc.org/repository/maven-snapshots/` returned `000` (unreachable). Replace with `https://repo.opencollab.dev/maven-snapshots/`.
   - `https://repo.kastle.dev/maven/` returned `000` (unreachable). Both `dev.kastle.netty` artifacts are on `mavenCentral()`.
2. **Duplicate RakNet classes**:
   - `bedrock-connection:3.0.0.Beta14-SNAPSHOT` transitively pulls `org.cloudburstmc.netty:netty-transport-raknet:1.1.0.CR4-SNAPSHOT`.
   - `dev.kastle.netty:netty-transport-raknet:1.7.4` defines the same `org.cloudburstmc.netty.*` classes. Exclude Cloudburst's RakNet when declaring `bedrock-connection`:
     ```kotlin
     implementation("org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-SNAPSHOT") {
         exclude(group = "org.cloudburstmc.netty", module = "netty-transport-raknet")
     }
     ```
3. **Wrong exclude & Android WebRTC native gap on `netty-transport-nethernet`**:
   - `app/build.gradle.kts` currently excludes `group = "org.webrtc", module = "libdatachannel-java"`, which does not exist in `netty-transport-nethernet:1.7.4`'s POM.
   - `netty-transport-nethernet:1.7.4` actually depends on `dev.kastle.webrtc:webrtc-java:1.0.3` (`dev.kastle.webrtc.*`).
   - **Android blocker**: `dev.kastle.webrtc:webrtc-java:1.0.3` on Maven Central only publishes desktop natives (`linux-aarch32`, `linux-aarch64`, `linux-x86_64`, `macos-aarch64`, `macos-x86_64`, `windows-aarch64`, `windows-x86_64`) and loads them via `NativeLoader.loadLibrary("webrtc-java")` from JAR classpath resources (`System.mapLibraryName("webrtc-java-" + osFamily + "-" + osArch)`). Calling `NetherNetClientChannel` / `new PeerConnectionFactory()` on Android will fail at runtime with `RuntimeException("Load library 'webrtc-java' failed")`.
   - `tel.schich:libdatachannel-java-android:0.24.1.1` provides Android `.so` binaries for all 4 ABIs, under a different API (`tel.schich.libdatachannel.*`). On Android, either implement a custom Netty `AbstractChannel` over `tel.schich.libdatachannel.PeerConnection`/`DataChannel` (optionally reusing `NetherNetXboxSignaling` / `NetherNetXboxRpcSignaling` / `NetherNetConstants`), or exclude `dev.kastle.webrtc:webrtc-java` if only signaling classes are used.

### Recommended Kotlin + Compose Pairing for AGP `8.13.2`

`gradle/libs.versions.toml` currently pins `agp = "8.13.2"`, `kotlin = "1.7.20"`, `compose-bom = "2024.10.00"`, and `app/build.gradle.kts` leaves `composeOptions {}` empty with a comment claiming Compose BOM manages the compiler version (**it does not**).

- **Recommended (Kotlin 2.0+)**:
  - `agp = "8.13.2"` + `kotlin = "2.0.21"` + plugin `org.jetbrains.kotlin.plugin.compose` (`version.ref = "kotlin"`).
  - Compose compiler `2.0.21` is bundled with the plugin; remove `composeOptions {}`.
- **Legacy fallback (Kotlin 1.9.x)**:
  - `agp = "8.13.2"` + `kotlin = "1.9.22"` + explicit `composeOptions { kotlinCompilerExtensionVersion = "1.5.10" }`.

---

## 2. `net.raphimc:MinecraftAuth:5.0.2`

### Key Packages & Classes
- `net.raphimc.minecraftauth.MinecraftAuth`
  - `public static HttpClient createHttpClient()`
  - `public static HttpClient createHttpClient(final String userAgent)` *(recommended)*
- `net.raphimc.minecraftauth.bedrock.BedrockAuthManager` (`@Getter`)
  - `public static Builder create(final HttpClient httpClient, final String gameVersion)`
  - `public static BedrockAuthManager fromJson(final HttpClient httpClient, final String gameVersion, final JsonObject json)`
  - `public static JsonObject toJson(final BedrockAuthManager authManager)`
  - Holders (Lombok-generated getters returning `Holder<T>`):
    - `getMsaToken()` -> `Holder<MsaToken>` (`getAccessToken()`, `getRefreshToken()`, `getExpireTimeMs()`)
    - `getXblDeviceToken()` -> `Holder<XblDeviceToken>`
    - `getXblUserToken()` -> `Holder<XblUserToken>`
    - `getXblTitleToken()` -> `Holder<XblTitleToken>`
    - `getBedrockXstsToken()` -> `Holder<XblXstsToken>`
    - `getPlayFabXstsToken()` -> `Holder<XblXstsToken>`
    - `getRealmsXstsToken()` -> `Holder<XblXstsToken>`
    - `getXboxLiveXstsToken()` -> `Holder<XblXstsToken>`
    - `getXboxUserProfile()` -> `Holder<XblUserProfile>`
    - `getPlayFabToken()` -> `Holder<PlayFabToken>` (`getPlayFabId()`, `getSessionTicket()`, `getEntityToken(): PlayFabEntityToken`)
    - `getPlayFabMasterToken()` -> `Holder<PlayFabEntityToken>` (`getToken()`, `getEntityId()`, `getEntityType()`, `getExpireTimeMs()`)
    - `getMinecraftSession()` -> `Holder<MinecraftSession>` (`getAuthorizationHeader()` -> `"MCToken ..."`, `getExpireTimeMs()`)
    - `getMinecraftMultiplayerToken()` -> `Holder<MinecraftMultiplayerToken>` (`getToken()`, `getDisplayName()`, `getXuid()`, `getUuid()`)
    - `getMinecraftCertificateChain()` -> `Holder<MinecraftCertificateChain>` (`getMojangJwt()`, `getIdentityJwt()`, `getIdentityDisplayName()`, `getIdentityXuid()`, `getIdentityUuid()`)
    - `getSessionKeyPair()` -> `KeyPair`
    - `getChangeListeners()` -> `ChangeListeners`
- `net.raphimc.minecraftauth.bedrock.BedrockAuthManager.Builder`
  - `.msaApplicationConfig(MsaApplicationConfig)` *(default: `MsaConstants.BEDROCK_ANDROID_TITLE_ID`, `MsaConstants.SCOPE_TITLE_AUTH`)*
  - `.deviceType(String)` *(default: `"Android"`)*
  - `.deviceId(UUID)`, `.deviceKeyPair(KeyPair)`, `.sessionKeyPair(KeyPair)`
  - `.login(MsaAuthServiceSupplier)`
  - `.<T>login(ParamMsaAuthServiceSupplier<T>, T param)`
  - `.login(String refreshToken)` / `.login(MsaToken)`
- `net.raphimc.minecraftauth.util.holder.Holder<T extends Expirable>`
  - `T getCached()` *(no network)*
  - `boolean hasValue()`, `boolean isExpired()`
  - `T getUpToDate() throws IOException` / `T getUpToDateUnchecked()` / `CompletableFuture<T> getUpToDateAsync()`
  - `boolean refreshIfExpired() throws IOException` / `T refresh() throws IOException`
- Device-code flow:
  - `net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService`
  - `net.raphimc.minecraftauth.msa.model.MsaDeviceCode` (`getUserCode()`, `getVerificationUri()`, `getDirectVerificationUri()`, `getDeviceCode()`, `getIntervalMs()`, `getExpireTimeMs()`)
- Xbox XSTS model:
  - `net.raphimc.minecraftauth.xbl.model.XblXstsToken` (`getToken()`, `getUserHash()`, `getAuthorizationHeader()` -> `"XBL3.0 x=<uhs>;<token>"`)
- Realms:
  - `net.raphimc.minecraftauth.extra.realms.service.impl.BedrockRealmsService(HttpClient httpClient, String gameVersion, Holder<XblXstsToken> xstsToken)`
  - Inherited from `RealmsService`: `isCompatible()`, `getWorlds(): List<RealmsServer>`, `getWorldsAsync()`, `joinWorld(RealmsServer): RealmsJoinInformation`, `joinWorldAsync(RealmsServer)`
  - `BedrockRealmsService` extras: `acceptInvite(String code)`, `leaveInvitedRealm(RealmsServer)`
  - `RealmsJoinInformation`: `getAddress()`, `getNetworkProtocol()` (`PROTOCOL_DEFAULT`, `PROTOCOL_NETHERNET`, `PROTOCOL_NETHERNET_JSONRPC`), `getRawResponse()`

### Minimal Usage Snippet (`MinecraftAuth` 5.0.2)
```kotlin
import com.google.gson.JsonObject
import net.raphimc.minecraftauth.MinecraftAuth
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager
import net.raphimc.minecraftauth.extra.realms.service.impl.BedrockRealmsService
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode
import net.raphimc.minecraftauth.msa.service.impl.DeviceCodeMsaAuthService
import java.util.function.Consumer

val httpClient = MinecraftAuth.createHttpClient("Nexo/1.0")
val gameVersion = "1.26.20"

// 1. Device-code login (blocking; run on Dispatchers.IO)
val authManager = BedrockAuthManager.create(httpClient, gameVersion)
    .login(::DeviceCodeMsaAuthService, Consumer<MsaDeviceCode> { code ->
        // Display code.userCode and code.directVerificationUri
    })

// Persist changes automatically when any token refreshes
authManager.changeListeners.add {
    val saved: JsonObject = BedrockAuthManager.toJson(authManager)
    // write saved.toString() to encrypted storage
}

// 2. Restore & auto-refresh
val restored = BedrockAuthManager.fromJson(httpClient, gameVersion, savedJsonObject)
val certChain = restored.minecraftCertificateChain.upToDate   // mojangJwt + identityJwt
val multiplayerToken = restored.minecraftMultiplayerToken.upToDate // modern TokenPayload JWT
val mcSessionHeader = restored.minecraftSession.upToDate.authorizationHeader // "MCToken ..."
val xblHeader = restored.xboxLiveXstsToken.upToDate.authorizationHeader      // "XBL3.0 x=...;..."
val playFab = restored.playFabToken.upToDate

// 3. Bedrock Realms
val realms = BedrockRealmsService(httpClient, gameVersion, restored.realmsXstsToken)
val worlds = realms.worlds
val joinInfo = realms.joinWorld(worlds.first()) // joinInfo.address, joinInfo.networkProtocol
```

---

## 3. `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-SNAPSHOT`

### Latest Supported Codec
- `org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975.CODEC` (`protocolVersion = 975`, `minecraftVersion = "1.26.20"`).
  *(Note: `EncryptionUtils` performs a blocking HTTPS `GET` to `client.discovery.minecraft-services.net` in its `static {}` initializer; never trigger class load on Android's main thread.)*

### Core Connection & Handler Classes
- `org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockClientInitializer` (extends `BedrockChannelInitializer<BedrockClientSession>`, sets `PacketDirection.SERVER_BOUND`, adds `FrameIdCodec(0xFE)`, `CompressionCodec`, `BedrockBatchDecoder`/`Encoder`, `BedrockPacketCodec_v3`, `BedrockPeer`; **RakNet-specific**: reads `RakChannelOption.RAK_PROTOCOL_VERSION`)
- `org.cloudburstmc.protocol.bedrock.BedrockClientSession` (extends `BedrockSession`):
  - `void setCodec(BedrockCodec codec)`
  - `void setPacketHandler(@NonNull BedrockPacketHandler packetHandler)`
  - `void sendPacket(@NonNull BedrockPacket packet)` / `void sendPacketImmediately(@NonNull BedrockPacket packet)`
  - `void setCompression(PacketCompressionAlgorithm algorithm)`
  - `void enableEncryption(SecretKey key)`
  - `void disconnect(CharSequence reason, boolean hideReason)` / `void close(CharSequence reason)`
  - `boolean isConnected()`, `SocketAddress getSocketAddress()`, `BedrockPeer getPeer()`
- `org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler` (interface with default `PacketSignal.UNHANDLED` methods):
  - `default PacketSignal handlePacket(BedrockPacket packet)`
  - `default void onDisconnect(CharSequence reason)`
  - `default PacketSignal handle(<SpecificPacket> packet)` (returns `org.cloudburstmc.protocol.common.PacketSignal.HANDLED` or `UNHANDLED`)
- Auth payloads (`org.cloudburstmc.protocol.bedrock.data.auth.*`):
  - `CertificateChainPayload(List<String> chain, AuthType type)`
  - `TokenPayload(String token, AuthType type)` (where `AuthType` is `FULL`, `GUEST`, `SELF_SIGNED`, `UNKNOWN`)
- Encryption helper (`org.cloudburstmc.protocol.bedrock.util.EncryptionUtils`):
  - `static ECPublicKey parseKey(String b64)`
  - `static SecretKey getSecretKey(PrivateKey localPrivateKey, PublicKey remotePublicKey, byte[] token)`

### Key Packet Signatures (`org.cloudburstmc.protocol.bedrock.packet.*`, Lombok `@Data`)
- `RequestNetworkSettingsPacket`: `int protocolVersion` (`setProtocolVersion(int)`)
- `LoginPacket`: `int protocolVersion`, `AuthPayload authPayload`, `String clientJwt`
- `NetworkSettingsPacket`: `int compressionThreshold`, `PacketCompressionAlgorithm compressionAlgorithm`, `boolean clientThrottleEnabled`, `int clientThrottleThreshold`, `float clientThrottleScalar`
- `ServerToClientHandshakePacket`: `String jwt`
- `ClientToServerHandshakePacket`: *(no payload fields)*
- `StartGamePacket`: `long uniqueEntityId`, `long runtimeEntityId`, `GameType playerGameType`, `Vector3f playerPosition`, `Vector2f rotation`, `int dimensionId`, `GameType levelGameType`, `AuthoritativeMovementMode authoritativeMovementMode`, `long currentTick`, `String levelName`, `boolean inventoriesServerAuthoritative`, etc.
- `TextPacket`: `TextPacket.Type type` (`RAW`, `CHAT`, `TRANSLATION`, `POPUP`, `JUKEBOX_POPUP`, `TIP`, `SYSTEM`, `WHISPER`, `ANNOUNCEMENT`, `WHISPER_JSON`, `JSON`, `ANNOUNCEMENT_JSON`), `String sourceName`, `CharSequence message` (`getMessage(): String`), `List<String> parameters`, `boolean needsTranslation`, `String xuid`, `String platformChatId`, `CharSequence filteredMessage`
- `MovePlayerPacket`: `long runtimeEntityId`, `Vector3f position`, `Vector3f rotation`, `MovePlayerPacket.Mode mode` (`NORMAL`, `RESPAWN`, `TELEPORT`, `HEAD_ROTATION`), `boolean onGround`, `long ridingRuntimeEntityId`, `MovePlayerPacket.TeleportationCause teleportationCause`, `int entityType`, `long tick`
- `PlayerAuthInputPacket`: `Vector3f rotation`, `Vector3f position`, `Vector2f motion`, `Set<PlayerAuthInputData> inputData`, `InputMode inputMode`, `ClientPlayMode playMode`, `long tick`, `Vector3f delta`, `ItemUseTransaction itemUseTransaction`, `ItemStackRequest itemStackRequest`, `List<PlayerBlockActionData> playerActions`, `InputInteractionModel inputInteractionModel`, `Vector2f interactRotation`, `Vector2f analogMoveVector`, `long predictedVehicle`, `Vector2f vehicleRotation`, `Vector3f cameraOrientation`, `Vector2f rawMoveVector`
- `InteractPacket`: `InteractPacket.Action action` (`NONE`, `INTERACT`, `DAMAGE`, `LEAVE_VEHICLE`, `MOUSEOVER`, `NPC_OPEN`, `OPEN_INVENTORY`), `long runtimeEntityId`, `Vector3f mousePosition`
- `InventoryTransactionPacket`: `int legacyRequestId`, `List<LegacySetItemSlotData> legacySlots`, `List<InventoryActionData> actions`, `InventoryTransactionType transactionType`, `int actionType`, `long runtimeEntityId`, `Vector3i blockPosition`, `int blockFace`, `int hotbarSlot`, `ItemData itemInHand`, `Vector3f playerPosition`, `Vector3f clickPosition`, `Vector3f headPosition`, `BlockDefinition blockDefinition`, `ItemUseTransaction.TriggerType triggerType`, `ItemUseTransaction.PredictedResult clientInteractPrediction`, `int clientCooldownState`, `HandSlot hand`

---

## 4. `dev.kastle.netty:netty-transport-raknet:1.7.4` & `netty-transport-nethernet:1.7.4`

### RakNet Classes (`org.cloudburstmc.netty.channel.raknet.*`)
- `RakChannelFactory`:
  - `static RakChannelFactory<RakClientChannel> client(Class<? extends DatagramChannel> clazz)`
  - `static RakChannelFactory<RakClientChannel> client(Class<? extends DatagramChannel> clazz, Consumer<DatagramChannel> parentConsumer)`
  - `static RakChannelFactory<RakServerChannel> server(Class<? extends DatagramChannel> clazz)`
- `RakClientChannel extends ProxyChannel<DatagramChannel> implements RakChannel`
- `RakChannelOption`:
  - `RAK_PROTOCOL_VERSION` (`Integer`, `RakConstants.RAKNET_PROTOCOL_VERSION == 11` or `Bedrock_v975.CODEC.getRaknetProtocolVersion()`)
  - `RAK_COMPATIBILITY_MODE` (`Boolean`), `RAK_IP_DONT_FRAGMENT` (`Boolean`), `RAK_MTU_SIZES` (`Integer[]`), `RAK_CLIENT_INTERNAL_ADDRESSES` (`Integer`), `RAK_TIME_BETWEEN_SEND_CONNECTION_ATTEMPTS_MS` (`Integer`), `RAK_GUID` (`Long`), `RAK_CONNECT_TIMEOUT` (`Long`), `RAK_SESSION_TIMEOUT` (`Long`)

#### Minimal RakNet Client Snippet
```kotlin
import io.netty.bootstrap.Bootstrap
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioDatagramChannel
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption
import org.cloudburstmc.protocol.bedrock.BedrockClientSession
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockClientInitializer
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket
import org.cloudburstmc.protocol.common.PacketSignal
import java.net.InetSocketAddress
import java.util.concurrent.ThreadLocalRandom

val group = NioEventLoopGroup()
val codec = Bedrock_v975.CODEC

Bootstrap()
    .group(group)
    .channelFactory(RakChannelFactory.client(NioDatagramChannel::class.java))
    .option(RakChannelOption.RAK_PROTOCOL_VERSION, codec.raknetProtocolVersion)
    .option(RakChannelOption.RAK_COMPATIBILITY_MODE, true)
    .option(RakChannelOption.RAK_GUID, ThreadLocalRandom.current().nextLong())
    .handler(object : BedrockClientInitializer() {
        override fun initSession(session: BedrockClientSession) {
            session.codec = codec
            session.packetHandler = object : BedrockPacketHandler {
                override fun handle(packet: NetworkSettingsPacket): PacketSignal {
                    session.setCompression(packet.compressionAlgorithm)
                    // Now send LoginPacket
                    return PacketSignal.HANDLED
                }
            }
            val req = RequestNetworkSettingsPacket().apply {
                protocolVersion = codec.protocolVersion
            }
            session.sendPacketImmediately(req)
        }
    })
    .connect(InetSocketAddress("127.0.0.1", 19132))
    .syncUninterruptibly()
```

### NetherNet Classes (`dev.kastle.netty.channel.nethernet.*`)
- `NetherNetChannelFactory<T extends Channel>`:
  - `static ChannelFactory<NetherNetClientChannel> client(PeerConnectionFactory factory, NetherNetClientSignaling signaling)`
  - `static ChannelFactory<NetherNetServerChannel> server(PeerConnectionFactory factory, NetherNetServerSignaling signaling)`
- `NetherNetClientChannel extends NetherNetChannel`
- `NetherNetAddress extends SocketAddress`:
  - `NetherNetAddress(long networkId)` / `NetherNetAddress(String networkId)`
  - `String getNetworkId()`, `long getNetworkIdAsLong()`
- `NetherChannelOption`:
  - `NETHER_CLIENT_HANDSHAKE_TIMEOUT_MS` (`Integer`)
  - `NETHER_CLIENT_MAX_HANDSHAKE_ATTEMPTS` (`Integer`)
  - `NETHER_PORT_ALLOCATOR_CONFIG` (`PortAllocatorConfig`)
- Signaling (`dev.kastle.netty.channel.nethernet.signaling.*`):
  - `NetherNetSignaling`: `sendSignal(String targetNetworkId, String data)`, `setSignalHandler(long connectionId, SignalHandler)`, `removeSignalHandler(long connectionId)`, `getLocalNetworkId()`, `isActive()`, `close()`
  - `NetherNetClientSignaling extends NetherNetSignaling`: `CompletableFuture<List<IceServerInfo>> connect(SocketAddress remoteAddress)`, `setNotFoundHandler(NotFoundHandler)`
  - Implementations:
    - `NetherNetXboxSignaling(String xboxToken)` / `(long localNetworkId, String xboxToken)` / `(String networkId, String xboxToken)` -> `wss://signal.franchise.minecraft-services.net/ws/v1.0/signaling/<networkId>` (`Authorization: "MCToken ..."` from `MinecraftSession.getAuthorizationHeader()`)
    - `NetherNetXboxRpcSignaling(String xboxToken)` / `(long localNetworkId, String xboxToken)` / `(String networkId, String xboxToken)` -> `wss://signal.franchise.minecraft-services.net/ws/v1.0/messaging/connect` (JSON-RPC 2.0 `Signaling_TurnAuth_v1_0` / `Signaling_SendClientMessage_v1_0` / `Signaling_ReceiveMessage_v1_0`; used when `RealmsJoinInformation.getNetworkProtocol() == "NETHERNET_JSONRPC"`)
    - `NetherNetDiscoverySignaling()` / `(long localNetworkId)` -> UDP port `7551` AES/HMAC discovery for LAN NetherNet

### How NetherNet Signaling Integrates with WebRTC & Netty Pipeline
1. `NetherNetClientChannel.connect(remote)` registers `signaling.setSignalHandler(connectionId, this::handleSignal)` and calls `signaling.connect(remoteAddress)`.
2. `signaling.connect(...)` returns `CompletableFuture<List<IceServerInfo>>` (TURN/STUN credentials).
3. `NetherNetClientChannel` creates `RTCPeerConnection`, opens two SCTP data channels (`"ReliableDataChannel"` ordered, `"UnreliableDataChannel"` unordered `maxRetransmits = 0`), creates SDP offer, sets local description, and calls `signaling.sendSignal(targetNetworkId, "CONNECTREQUEST <connectionId> <sdp>")`.
4. Trickled local ICE candidates call `signaling.sendSignal(targetNetworkId, "CANDIDATEADD <connectionId> <candidateSdp>")`.
5. Incoming `SignalHandler.onSignal` dispatches `"CONNECTRESPONSE <id> <sdp>"` (`setRemoteDescription`), `"CANDIDATEADD <id> <candidate>"` (`addIceCandidate`), and `"CONNECTERROR <id>"`.
6. Once `"ReliableDataChannel"` opens, `NetherNetChannel` frames each Netty `ByteBuf` using 1-byte reverse segment count prefix (`segments - 1 - i`, `0` = final segment, max chunk `MAX_SCTP_MESSAGE_SIZE - 1 = 9999` bytes).
7. **Pipeline difference vs RakNet**: NetherNet does **not** use `FrameIdCodec(0xFE)` or `RakChannelOption.RAK_PROTOCOL_VERSION` (so Cloudburst's `BedrockClientInitializer` throws `NullPointerException` on `RAK_PROTOCOL_VERSION`). Instead, use a custom `ChannelInitializer` with VarInt length framing (`VarInts.writeUnsignedInt` / `VarInts.readUnsignedInt`), `BedrockPacketCodec_v3`, `Zlib.RAW` compression (prefixed for protocol >= 649), and `BedrockPeer` (see `Kas-tle/ProxyPass` `NetherNetBedrockChannelInitializer` + `NetherNetBedrockPeer`).
8. **Android `libdatachannel-java-android` (`tel.schich.libdatachannel.*`) integration**:
   - `PeerConnection.createPeer(PeerConnectionConfiguration.DEFAULT.withIceServers(...), executor)`
   - Register callbacks: `pc.onLocalDescription.register(...)`, `pc.onLocalCandidate.register(...)`, `pc.onStateChange.register(...)`
   - Create channels: `pc.createDataChannel("ReliableDataChannel", DataChannelInitSettings.DEFAULT.withProtocol("ReliableDataChannel"))` and `pc.createDataChannel("UnreliableDataChannel", DataChannelInitSettings.DEFAULT.withReliability(DataChannelReliability.DEFAULT.withUnordered(true).withUnreliable(true).withMaxRetransmits(0)))`
   - Call `pc.setRemoteDescription(sdp, SessionDescriptionType.ANSWER)` and `pc.addRemoteCandidate(candidateSdp)` when `SignalHandler` receives `CONNECTRESPONSE` / `CANDIDATEADD`.
   - Use `DataChannel.sendMessage(ByteBuffer)` (must be a direct `ByteBuffer`) and `dc.onMessage.register { channel, buffer -> ... }` with the same 1-byte segment framing.
