# Required before enabling isMinifyEnabled for release builds.

# JNA (UniFFI runtime): accessed reflectively and from native code.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**

# UniFFI-generated bindings: structures and callbacks are resolved by JNA through reflection.
-keep class com.zinccast.core.** { *; }

# rustls-platform-verifier Android component: called from native code via JNI.
-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }

# Hand-written JNI entry point.
-keep class com.zinccast.app.core.ZincPlatform { *; }

# Sound decoders of our own: libzinc_audio.so finds its functions by this class's name.
-keep class com.zinccast.app.player.SoftSound { native <methods>; }
