plugins {
    id("com.android.application")
}

/**
 * The Kotlin component of rustls-platform-verifier must be the exact version that the Rust
 * crate `rustls-platform-verifier-android` pins in Cargo.lock. A mismatched version crashes at
 * runtime. This follows the approach documented by rustls-platform-verifier.
 */
abstract class RustlsPlatformVerifierVersion : ValueSource<String, RustlsPlatformVerifierVersion.Params> {
    interface Params : ValueSourceParameters {
        val lockFile: RegularFileProperty
    }

    override fun obtain(): String {
        val lines = parameters.lockFile.get().asFile.readLines()
        val idx = lines.indexOfFirst { it.trim() == "name = \"rustls-platform-verifier-android\"" }
        require(idx >= 0) { "rustls-platform-verifier-android not found in Cargo.lock" }
        return lines.drop(idx + 1)
            .first { it.trimStart().startsWith("version = ") }
            .substringAfter('"').substringBefore('"')
    }
}

val rustlsPlatformVerifierVersion = providers.of(RustlsPlatformVerifierVersion::class.java) {
    parameters.lockFile.set(rootProject.layout.projectDirectory.file("../rust/Cargo.lock"))
}

android {
    namespace = "com.zinccast.app"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.zinccast.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.3.0"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add("src/main/jniLibs")
            // UniFFI-generated Kotlin bindings (rust/scripts/gen-bindings.sh).
            kotlin.directories.add("src/generated/uniffi")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isDebuggable = true
        }
        release {
            // Before enabling minification, keep rules are required for JNA, UniFFI bindings and
            // org.rustls.platformverifier (see proguard-rules.pro).
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // Host build of the Rust library, loaded by JNA in JVM unit tests.
            it.systemProperty("jna.library.path", "${rootProject.projectDir}/../rust/target/debug")
        }
    }
}

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.rustls" && requested.name == "rustls-platform-verifier") {
            useVersion(rustlsPlatformVerifierVersion.get())
            because("must equal the rustls-platform-verifier-android version in Cargo.lock")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.media:media:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.airbnb.android:lottie:6.6.2")

    // UniFFI runtime: JNA (Android AAR includes libjnidispatch for all ABIs).
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Android trust-store bridge for Rust TLS. The version is resolved from Cargo.lock above.
    implementation("org.rustls:rustls-platform-verifier:latest.release")

    testImplementation("junit:junit:4.13.2")
    // Host JNA (with the Linux dispatch library) for JVM unit tests against the host .so.
    testImplementation("net.java.dev.jna:jna:5.19.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
