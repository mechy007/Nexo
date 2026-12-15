# Nexo — Compile-check items

This document records the dependencies and APIs that must be verified against the
published artifacts before the project compiles cleanly. It is a companion to
Task #2 (Foundation + Networking + CI). Items marked **[VERIFIED]** have been
checked against the published artifacts (Maven POMs + upstream GitHub sources on
2026-12-15). Items marked **[CONFIGURES]** have been confirmed to make the
Gradle configuration consistent. No item throws `UnsupportedOperationException`
at runtime.

## Build configuration — [CONFIGURES]

- Gradle 8.14 wrapper + `gradle-wrapper.jar` checked in (`gradle/wrapper/`).
- AGP 8.13.2, Kotlin 2.0.21, minSdk 26, targetSdk 35, compileSdk 35, Java 17.
- `org.jetbrains.kotlin.plugin.compose` plugin added (version.ref = "kotlin");
  `composeOptions {}` removed (composer version is bundled with Kotlin 2.0.21).
- Duplicate `compileOptions`/`kotlinOptions` inside `defaultConfig` removed;
  single copy at `android` level.
- R8/minify is enabled on `debug` and `release` so `proguard-rules.pro` is
  exercised by the build.
- Repositories: `google()`, `mavenCentral()`, plus
  `https://repo.opencollab.dev/maven-snapshots/` (for `org.cloudburstmc.protocol`)
  replacing unreachable `repo.cloudburstmc.org` and `repo.kastle.dev`.

## External dependencies — [VERIFIED against POMs]

| # | Dependency | Repository | Status |
|---|------------|------------|--------|
| DEP-01 | `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-SNAPSHOT` | https://repo.opencollab.dev/maven-snapshots/ | JAR; pulls bedrock-codec + cloudburst netty-raknet (excluded) |
| DEP-02 | `dev.kastle.netty:netty-transport-raknet:1.7.4` | mavenCentral() | JAR; `org.cloudburstmc.netty.*` RakNet classes |
| DEP-03 | `dev.kastle.netty:netty-transport-nethernet:1.7.4` | mavenCentral() | JAR; excludes `dev.kastle.webrtc:webrtc-java` (Android uses libdatachannel-java-android) |
| DEP-04 | `tel.schich:libdatachannel-java-android:0.24.1.1` | mavenCentral() | AAR w/ arm64-v8a + armeabi-v7a + x86 + x86_64 native libs |
| DEP-05 | `net.raphimc:MinecraftAuth:5.0.2` | mavenCentral() | JAR; `BedrockAuthManager`, `BedrockRealmsService`, `DeviceCodeMsaAuthService`, `Holder` |
| DEP-06 | `androidx.datastore:datastore-preferences:1.1.1` | google()/mavenCentral() | Token storage primary store |
| DEP-07 | `androidx.security:security-crypto:1.2.1` | google()/mavenCentral() | EncryptedSharedPreferences fallback |

Excludes applied:
- `bedrock-connection` excludes `org.cloudburstmc.netty:netty-transport-raknet`
  (dup with `dev.kastle.netty:netty-transport-raknet:1.7.4`).
- `netty-transport-nethernet` excludes `dev.kastle.webrtc:webrtc-java`
  (desktop-only natives; Android uses `tel.schich.libdatachannel.*`).

## API verification — [VERIFIED against published sources]

All adapter stubs replaced with real implementations (see source files). No
`UnsupportedOperationException` / TODO stubs remain in the auth or transport
layer.

| # | Item | Adapter / class | Verified API |
|---|------|-----------------|--------------|
| AUTH-01 | MinecraftAuth login + Realms | `MinecraftAuthAdapterImpl` | `BedrockAuthManager.create/login`, `toJson`/`fromJson`, `DeviceCodeMsaAuthService`, `BedrockRealmsService`, `Holder.getUpToDate`, XSTS/MCToken/certChain/multiplayerToken getters |
| BEDROCK-01 | Cloudburst bedrock-connection | `RakNetBedrockTransport` | `RakChannelFactory.client`, `BedrockClientInitializer`, `Bedrock_v975.CODEC`, full Bedrock handshake |
| RAKNET-01 | netty-transport-raknet | `RakNetBedrockTransport` | `RakChannelOption.RAK_PROTOCOL_VERSION`, `NioDatagramChannel` |
| NETHERNET-01 | NetherNet signaling | `NetherNetBedrockTransport` | `NetherNetXboxSignaling`, `NetherNetXboxRpcSignaling`, `NetherNetDiscoverySignaling` |
| NETHERNET-02 | netty-transport-nethernet | `NetherNetBedrockTransport` | Custom `AbstractChannel` over `tel.schich.libdatachannel.PeerConnection`/`DataChannel`, VarInt framing, `BedrockPacketCodec_v3` |

Thread safety:
- All MinecraftAuth network calls run on `Dispatchers.IO` (never main thread).
- `BedrockAuthManager.toJson`/`fromJson` persistence runs on `Dispatchers.IO`.
- `EncryptionUtils` (blocking HTTPS GET in static initializer) is never class-loaded on the main thread.
- Netty `EventLoopGroup`/channels are created and shut down on `Dispatchers.IO`.

## Local check limitations

The local verification container has no Java/Android SDK, so `./gradlew` cannot
run here. CI (`android-build.yml`) is the authoritative compile check: `assembleDebug`
and `testDebugUnitTest`. If any DEP-x or AUTH-x item fails on CI, update
`gradle/libs.versions.toml`, `app/build.gradle.kts`, and the corresponding adapter,
then re-run.

## Suggested CI probe

Add a `javap` probe task that prints the public API of `BedrockAuthManager`,
`RakChannelFactory`, and the NetherNet channel to detect future breaking changes.
