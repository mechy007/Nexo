# Nexo ProGuard/R8 keep rules.
#
# Keeps reflection- and service-loader-heavy libraries used by the Bedrock /
# NetherNet networking stack working after shrinking/obfuscation:
#   - Cloudburst bedrock-connection (protocol packets, codecs, Netty pipelines)
#   - netty-transport-raknet / netty-transport-nethernet (native transports)
#   - tel.schich:libdatachannel-java-android (WebRTC native bridge)
#   - net.raphimc:MinecraftAuth (BedrockAuthManager + Realms API)
#
# These rules are intentionally conservative: they keep public entry points and
# service-loader registrations, not every internal class.

# --- Keep our own public API surface -----------------------------------------
-keep class com.nexo.app.** { *; }
-keepclassmembers class com.nexo.app.** { *; }

# --- Cloudburst bedrock-connection -------------------------------------------
# Netty channel handlers / pipelines are registered via ServiceLoader.
-keep interface io.netty.channel.ChannelHandler { *; }
-keepclassmembers interface io.netty.channel.ChannelHandler { *; }
-keep class io.netty.handler.codec.** { *; }
-keepclassmembers class io.netty.handler.codec.** { *; }

# Cloudburst protocol packets are reflected / instantiated by name.
-keep class org.cloudburstmc.protocol.** { *; }
-keepclassmembers class org.cloudburstmc.protocol.** { *; }

# --- Netty (core + raknet + nethernet) ---------------------------------------
-keep class io.netty.** { *; }
-keepclassmembers class io.netty.** { *; }
-keepnames class io.netty.util.internal.shaded.** { *; }
# Netty uses reflection heavily; keep common reflection targets.
-keepclassmembers class io.netty.** {
    java.lang.reflect.Method getMethod(java.lang.String, java.lang.Class[]);
    java.lang.reflect.Field getField(java.lang.String, java.lang.Class[]);
}
# ServiceLoader registrations for transports.
-keep class io.netty.channel.ChannelInboundHandlerAdapter { *; }
-keep class io.netty.channel.ChannelOutboundHandlerAdapter { *; }

# --- libdatachannel-java (WebRTC native bridge) ------------------------------
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-keep class tel.schich.** { *; }
-keepclassmembers class tel.schich.** { *; }
# libdatachannel loads native libs by name — keep the loader class.
-keep class org.webrtc.NativeLibrary { *; }

# --- MinecraftAuth -----------------------------------------------------------
-keep class net.raphimc.minecraftauth.** { *; }
-keepclassmembers class net.raphimc.minecraftauth.** { *; }

# --- Retain enum values and common annotation types used reflectively --------
-keep class * extends java.lang.Enum { *; }
-keepclassmembers class * extends java.lang.Enum {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# --- R8 / Kotlin -------------------------------------------------------------
# Keep Kotlin metadata & reflection used by kotlinx.serialization.
-keep class kotlin.** { *; }
-keepclassmembers class kotlin.internal.** { *; }
# Serialization: keep @Serializable classes and their constructors.
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers @kotlinx.serialization.Serializable class * { *; }

# Do not obfuscate entry points called via JNI from libdatachannel native code.
-keepclasseswithmembers class * {
    native <methods>;
}

# --- Optional classes that may be missing on Android ---------------------------
# Netty optional native transport, SSL provider, naming and management classes
# are only present when the corresponding optional artifacts are bundled.
-dontwarn io.netty.internal.tcnative.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
# dev.kastle.webrtc:webrtc-java is excluded from netty-transport-nethernet
# (app/build.gradle.kts, netty.nethernet exclusion); its classes may be
# unresolved at link time.
-dontwarn dev.kastle.webrtc.**
# SLF4J API used by Netty for logging may not be bundled at runtime on Android.
-dontwarn org.slf4j.**

# --- R8 "missing class" errors for optional / desktop / fork classes -----------
# Netty optional codecs / compression / native / protobuf / marshalling /
# annotations / BlockHound / Jetty ALPN-NPN providers (not bundled on Android):
-dontwarn com.aayushatharva.brotli4j.**
-dontwarn com.github.luben.zstd.**
-dontwarn com.google.protobuf.**
-dontwarn com.jcraft.jzlib.**
-dontwarn com.ning.compress.**
-dontwarn com.oracle.svm.core.annotate.**
-dontwarn lombok.**
-dontwarn lzma.sdk.**
-dontwarn net.jpountz.**
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.eclipse.jdt.annotation.**
-dontwarn org.eclipse.jetty.alpn.**
-dontwarn org.eclipse.jetty.npn.**
-dontwarn org.jboss.marshalling.**
-dontwarn org.osgi.annotation.**
-dontwarn reactor.blockhound.**
# MinecraftAuth desktop UI / HTTP server classes (device-code flow unused on Android):
-dontwarn com.sun.net.httpserver.**
-dontwarn java.awt.**
-dontwarn javafx.**
-dontwarn javax.swing.**
# Cloudburst/Kastle RakNet fork delta classes referenced by BedrockBatchEncoder /
# BedrockDisconnectReasons:
-dontwarn org.cloudburstmc.netty.channel.**

# Allow shrinking to remove unused code but keep the above.
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}
