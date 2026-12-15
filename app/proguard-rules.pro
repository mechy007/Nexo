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
-keep class io.netty.channel.ChannelHandler { *; }
-keepclassmembers io.netty.channel.ChannelHandler { *; }
-keep class io.netty.handler.codec.** { *; }
-keepclassmembers io.netty.handler.codec.** { *; }

# Cloudburst protocol packets are reflected / instantiated by name.
-keep class org.cloudburstmc.protocol.** { *; }
-keepclassmembers org.cloudburstmc.protocol.** { *; }

# --- Netty (core + raknet + nethernet) ---------------------------------------
-keep class io.netty.** { *; }
-keepclassmembers io.netty.** { *; }
-keepnames class io.netty.util.internal.shaded.** { *; }
# Netty uses reflection heavily; keep common reflection targets.
-keepclassmembers class io.netty.** {
    java.lang.reflect.Method java.lang.reflect.Method getMethod(java.lang.String, java.lang.Class[]);
    java.lang.reflect.Field java.lang.reflect.Field getField(java.lang.String, java.lang.Class[]);
}
# ServiceLoader registrations for transports.
-keep class io.netty.channel.ChannelInboundHandlerAdapter { *; }
-keep class io.netty.channel.ChannelOutboundHandlerAdapter { *; }

# --- libdatachannel-java (WebRTC native bridge) ------------------------------
-keep class org.webrtc.** { *; }
-keepclassmembers org.webrtc.** { *; }
-keep class tel.schich.** { *; }
-keepclassmembers tel.schich.** { *; }
# libdatachannel loads native libs by name — keep the loader class.
-keep class org.webrtc.NativeLibrary { *; }

# --- MinecraftAuth -----------------------------------------------------------
-keep class net.raphimc.minecraftauth.** { *; }
-keepclassmembers net.raphimc.minecraftauth.** { *; }

# --- Retain enum values and common annotation types used reflectively --------
-keep class * extends java.lang.Enum { *; }
-keepclassmembers class * extends java.lang.Enum {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# --- R8 / Kotlin -------------------------------------------------------------
# Keep Kotlin metadata & reflection used by kotlinx.serialization.
-keep class kotlin.** { *; }
-keepclassmembers kotlin.internal.** { *; }
# Serialization: keep @Serializable classes and their constructors.
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers @kotlinx.serialization.Serializable class * { *; }

# Do not obfuscate entry points called via JNI from libdatachannel native code.
-keepclasseswithmembers class * {
    native <methods>;
}

# Allow shrinking to remove unused code but keep the above.
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}
