# What R8 can't see for itself. Everything not named here may be removed, renamed or rewritten, so
# a rule that is too wide only costs space, and one that is missing shows as a crash at start.

# --- JNA, which carries the calls between Kotlin and the Rust library (UniFFI).
# libjnidispatch.so looks these up by name as it loads (JNA 5.19.1; the names are in its strings).
# If one is missing, the app stops at its first start.
-keep class com.sun.jna.Callback { *; }
-keep class com.sun.jna.Callback$UncaughtExceptionHandler { *; }
-keep class com.sun.jna.CallbackReference {
    *** method;
    *** initializeThread(...);
    *** getCallback(...);
    *** getNativeType(...);
    *** dispose();
    *** getFunctionPointer(...);
    *** getNativeString(...);
}
-keep class com.sun.jna.FromNativeConverter { *; }
-keep class com.sun.jna.ToNativeConverter { *; }
-keep class com.sun.jna.IntegerType { *; }
-keep class com.sun.jna.JNIEnv { *; }
-keep class com.sun.jna.LastErrorException { *; }
-keep class com.sun.jna.Native {
    <init>();
    *** callbackExceptionHandler;
    *** dispose();
    *** getBytes(...);
    *** fromNative(...);
    *** fromNativeCallbackParam(...);
    *** nativeType(...);
    *** toNative(...);
    *** detach(...);
}
-keep class com.sun.jna.Native$ffi_callback { *; }
-keep class com.sun.jna.NativeMapped { *; }
-keep class com.sun.jna.Pointer { long peer; <init>(long); }
-keep class com.sun.jna.PointerType { *; }
-keep class com.sun.jna.WString { *; }
-keep class com.sun.jna.Structure {
    <fields>;
    <init>(...);
    *** newInstance(...);
    *** getTypeInfo(...);
    *** size();
    *** read();
    *** write();
    *** autoRead();
    *** autoWrite();
    *** useMemory(...);
}
-keep class com.sun.jna.Structure$ByValue
-keep class com.sun.jna.Structure$ByReference
-keep @interface com.sun.jna.Structure$FieldOrder { *; }
-keep class com.sun.jna.Structure$FFIType$FFITypes { *; }
# Structures and callbacks: JNA reads their fields, constructors and method by reflection.
-keep class * extends com.sun.jna.Structure { *; }
-keep interface * extends com.sun.jna.Callback { *; }
-keepclassmembers class * implements com.sun.jna.Callback { *; }
# It makes them in this class, which reaches classes of its own package only while it stays there.
-keep class com.sun.jna.Klass { *; }
-keepclassmembers class * implements com.sun.jna.NativeMapped { <init>(); }
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,EnclosingMethod
-dontwarn java.awt.**

# --- The functions of the Rust library: JNA binds each to the symbol of the same name.
-keepclassmembers,allowshrinking class com.zinccast.core.*UniffiLib { native <methods>; }

# rustls-platform-verifier Android component: called from native code via JNI.
-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }

# Hand-written JNI entry point.
-keep class com.zinccast.app.core.ZincPlatform { native <methods>; }

# Sound decoders of our own: libzinc_audio.so finds its functions by this class's name.
-keep class com.zinccast.app.player.SoftSound { native <methods>; }
