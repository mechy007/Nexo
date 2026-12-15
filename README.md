# Nexo

Core Android scaffold for a Bedrock / NetherNet Minecraft client. Task #2
(Foundation + Networking + CI).

## Project layout

```
Nexo/
├── gradle/libs.versions.toml     # dependency versions (version catalog)
├── build.gradle.kts              # root build script
├── settings.gradle.kts           # plugin & dependency repositories
├── gradlew / gradle/wrapper/     # Gradle 8.14 wrapper (checked in)
├── app/
│   ├── build.gradle.kts          # app module (Compose, R8, deps)
│   ├── proguard-rules.pro        # keep rules for Netty / Cloudburst / libdatachannel
│   ├── src/main/AndroidManifest.xml
│   ├── src/main/res/...          # strings, mipmap icons, drawables
│   └── src/main/java/com/nexo/app/
│       ├── model/AppConfig.kt            # config + validation + data models
│       ├── auth/AuthManager.kt           # Xbox device-code login, token storage, offline account, Realms
│       ├── auth/TokenStorage.kt          # DataStore + EncryptedSharedPreferences token store
│       ├── network/LanDiscovery.kt       # UDP multicast LAN discovery (19132/7551)
│       ├── network/LanPacketParser.kt    # Bedrock LAN ping/pong parser (unit-tested)
│       ├── network/MpsdClient.kt         # Xbox Live MPSD friends + NetherNet signaling
│       ├── network/BedrockBotClient.kt   # RakNet / NetherNet / Realms bot sessions
│       ├── service/BotForegroundService.kt # remoteMessaging foreground service, multi-bot
│       └── ui/NexoActivity.kt            # Compose UI wiring auth, LAN, friends, bots
│   └── src/test/java/com/nexo/app/
│       ├── config/ConfigValidationTest.kt
│       ├── network/LanPingPongTest.kt
│       └── network/MpsdSignalingTest.kt
├── .github/workflows/android-build.yml   # debug APK + unit tests + artifact upload
└── docs/COMPILE_CHECKS.md                # dependencies/APIs to verify against published artifacts
```

## Tech stack (per Res's verification)

- Pure Kotlin + Jetpack Compose (Gradle Kotlin DSL), minSdk 26, targetSdk 35, Java 17
- `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta14-SNAPSHOT` (Cloudburst snapshot repo)
- `dev.kastle.netty:netty-transport-raknet:1.7.4`
- `dev.kastle.netty:netty-transport-nethernet:1.7.4` (desktop libdatachannel-java excluded)
- `tel.schich:libdatachannel-java-android:0.24.1.1` (AAR w/ Android native libs)
- `net.raphimc:MinecraftAuth:5.0.2` (BedrockAuthManager + Realms API)
- Coroutines, OkHttp (Xbox MPSD / WebSocket signaling / LLM HTTP)
- Permissions: INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE,
  CHANGE_WIFI_MULTICAST_STATE, FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_REMOTE_MESSAGING, POST_NOTIFICATIONS, WAKE_LOCK

## Scope (Task #2)

1. Gradle project structure, `libs.versions.toml`, ProGuard/R8 keep rules, and
   `.github/workflows/android-build.yml` (debug APK, unit tests, APK artifact on
   push + `workflow_dispatch`).
2. `AuthManager` using MinecraftAuth (`BedrockAuthManager`): device-code login,
   persistent token storage (DataStore / EncryptedSharedPreferences), offline
   account option, Realms world listing.
3. Xbox Live friend-world discovery & signaling glue: MPSD friends/joinable
   sessions + NetherNet WebRTC signaling bridge.
4. LAN server discovery (UDP multicast on 19132/7551 with `MulticastLock`) and
   `BedrockBotClient` (RakNet dedicated-server/LAN, NetherNet friend worlds,
   Realms) run inside a `remoteMessaging` `ForegroundService` supporting multiple
   concurrent bots.
5. Unit tests for config validation, LAN ping/pong parsing, and MPSD/NetherNet
   signaling message serialization.

## Building

Requires the Android SDK (api-level 35, build-tools 35.0.0) and JDK 17.

```sh
chmod +x gradlew
./gradlew assembleDebug        # build debug APK
./gradlew testDebugUnitTest    # run unit tests
./gradlew help                 # confirm configuration
```

## CI

`.github/workflows/android-build.yml` runs on push to `main` and
`workflow_dispatch`: builds the debug APK, runs unit tests, and uploads the APK
and test reports as artifacts.

## Compile checks

See `docs/COMPILE_CHECKS.md`. Several Bedrock/NetherNet/MinecraftAuth APIs were
not inspected against the published artifacts; the code uses clean adapter
interfaces with documented gaps to be wired once the real classes are verified.
Do not push to GitHub until those items are resolved (per Task #2 instructions).
