import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    id("com.android.application")
}

/**
 * Product version (versioning policy approved 2026-11-30; DL-36 resolved 2026-12-01): `android/version.properties`
 * is the single source. versionCode = MAJOR·1 000 000 + MINOR·10 000 + PATCH·100 + BUILD. BUILD by stage keeps name
 * order and code order in step: a pre-release's BUILD is fixed by its name (alpha.N = N, beta.N = 29+N, rc.N = 59+N, so
 * two pre-releases never share a code even if one was installed unrecorded); a final takes 90-99. The ledger
 * `android/version-history.txt` (every build that left this machine) keeps codes unique and strictly increasing.
 * The Rust crates carry the same MAJOR.MINOR.PATCH (VersionPolicyTest mirrors these rules).
 */
object ZincVersion {
    private val SEMVER = Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-(alpha|beta|rc)\.([1-9]\d*))?$""")

    data class Parsed(val base: String, val stage: String?, val n: Int, val major: Int, val minor: Int, val patch: Int)
    data class Entry(val code: Int, val name: String)

    fun parse(name: String): Parsed {
        val m = SEMVER.matchEntire(name) ?: error("version name '$name' is not MAJOR.MINOR.PATCH[-alpha|beta|rc.N]")
        val (a, b, c, stage, n) = m.destructured
        return Parsed("$a.$b.$c", stage.ifEmpty { null }, n.toIntOrNull() ?: 0, a.toInt(), b.toInt(), c.toInt())
    }

    /** BUILD range per stage: alpha 1-29, beta 30-59, rc 60-89, final 90-99. */
    fun buildRange(stage: String?): IntRange = when (stage) {
        "alpha" -> 1..29
        "beta" -> 30..59
        "rc" -> 60..89
        else -> 90..99
    }

    private fun rank(p: Parsed): Int = when (p.stage) { "alpha" -> 0; "beta" -> 1; "rc" -> 2; else -> 3 }

    /** The only BUILD a pre-release may have (alpha.N = N, beta.N = 29+N, rc.N = 59+N); null for a final. */
    fun preReleaseBuild(p: Parsed): Int? = p.stage?.let { buildRange(it).first + p.n - 1 }

    fun code(name: String, build: Int): Int {
        val p = parse(name)
        require(build in buildRange(p.stage)) { "VERSION_BUILD $build is outside ${buildRange(p.stage)} for '$name' (DL-36)" }
        preReleaseBuild(p)?.let { want -> require(build == want) { "VERSION_BUILD for '$name' must be $want (DL-36)" } }
        require(p.minor <= 99 && p.patch <= 99) { "MINOR and PATCH must be 0-99 ($name)" }
        require(p.major <= 2_099) { "MAJOR too large for a Play versionCode ($name)" }
        return p.major * 1_000_000 + p.minor * 10_000 + p.patch * 100 + build
    }

    fun readLedger(text: String): List<Entry> = text.removePrefix("\uFEFF").lines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val f = line.split(Regex("\\s+"))
            require(f.size >= 4) { "version-history.txt: malformed line '$line'" }
            Entry(f[0].toIntOrNull() ?: error("version-history.txt: bad versionCode in '$line'"), f[1])
        }

    /** Fails unless the ledger is consistent and [name]/[code] may be built now. */
    fun check(ledger: List<Entry>, name: String, code: Int) {
        require(ledger.isNotEmpty()) { "version-history.txt is empty" }
        ledger.zipWithNext().forEach { (a, b) ->
            require(b.code > a.code) { "version-history.txt: ${b.code} (${b.name}) is not above ${a.code} (${a.name})" }
        }
        // A pre-release name is issued once; a final release may be rebuilt (same name, next BUILD in 90-99).
        val preNames = ledger.map { it.name }.filter { it.contains('-') }
        require(preNames.toSet().size == preNames.size) { "version-history.txt: a pre-release name is listed twice" }
        // Entries issued under the policy (above the legacy 0.3.0 code 2) follow the formula and the stage ranges.
        val policed = ledger.filter { it.code > 2 }
        policed.forEach { e ->
            val ok = runCatching { code(e.name, e.code % 100) == e.code }.getOrDefault(false)
            require(ok) { "version-history.txt: ${e.code} does not match ${e.name} (names are recorded without '-debug')" }
        }
        // Within one MAJOR.MINOR.PATCH, (stage, N) rises with the code.
        (policed + Entry(code, name)).distinct().groupBy { parse(it.name).base }.values.forEach { g ->
            g.sortedBy { it.code }.zipWithNext().forEach { (a, b) ->
                val pa = parse(a.name); val pb = parse(b.name)
                require(rank(pb) > rank(pa) || (rank(pb) == rank(pa) && (pb.stage == null || pb.n > pa.n))) {
                    "${b.name} (${b.code}) must come after ${a.name} (${a.code}) in stage order"
                }
            }
        }
        val last = ledger.last()
        require(code > last.code || (code == last.code && name == last.name)) {
            "versionCode $code ($name) must be above the last issued ${last.code} (${last.name}): bump VERSION_BUILD (DL-36)"
        }
    }
}

val zincVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
val zincVersionName: String = zincVersion.getProperty("VERSION_NAME")?.trim() ?: error("version.properties: VERSION_NAME missing")
val zincVersionCode: Int = ZincVersion.code(
    zincVersionName,
    zincVersion.getProperty("VERSION_BUILD")?.trim()?.toIntOrNull() ?: error("version.properties: VERSION_BUILD missing or not a number"),
).also { ZincVersion.check(ZincVersion.readLedger(rootProject.file("version-history.txt").readText()), zincVersionName, it) }

/** The Google Play version: its name, ID and version stand in `android/store.properties`. */
val store = Properties().apply { rootProject.file("store.properties").inputStream().use { load(it) } }
fun storeProperty(key: String): String =
    store.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() } ?: error("store.properties: $key missing")
val storeVersionName = storeProperty("STORE_VERSION_NAME")
val storeVersionCode = ZincVersion.code(
    storeVersionName,
    (providers.gradleProperty("zincStoreBuild").orNull ?: storeProperty("STORE_VERSION_BUILD")).toInt(),
)
/** What scripts/build-release.sh asks for; empty in a practice build. */
fun publisher(name: String): String = providers.gradleProperty(name).orNull?.trim().orEmpty()
fun javaText(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** Permissions the merged manifest may request (D-12 media access; DL-27). Anything else fails the build. */
val approvedPermissions = listOf(
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.CHANGE_WIFI_MULTICAST_STATE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.WAKE_LOCK",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.READ_EXTERNAL_STORAGE",
)

/**
 * Checks the MERGED manifest (libraries included), not just the source one: a library adding a
 * permission — e.g. READ_MEDIA_IMAGES, which D-12 forbids — fails the build (DL-27).
 */
abstract class VerifyMergedManifestPermissions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val approved: ListProperty<String>

    @get:Input
    abstract val applicationId: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val text = manifest.get().asFile.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val requested = Regex("""<uses-permission(?:-sdk-23)?\b[^>]*?android:name="([^"]+)"""")
            .findAll(text).map { it.groupValues[1] }.toSortedSet()
        // AndroidX core declares and uses its own signature permission for non-exported receivers.
        val allowed = approved.get().toSet() + "${applicationId.get()}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        val extra = requested - allowed
        if (extra.isNotEmpty()) {
            throw GradleException("Merged manifest requests permissions outside the approved list (D-12, DL-27): $extra")
        }
        report.get().asFile.writeText(requested.joinToString("\n", postfix = "\n"))
    }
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

    companion object {
        const val CRATE_NAME = "rustls-platform-verifier-android"
    }

    override fun obtain(): String {
        val lines = parameters.lockFile.get().asFile.readLines()
        val idx = lines.indexOfFirst { it.trim() == "name = \"$CRATE_NAME\"" }
        val version = if (idx < 0) null else lines.drop(idx + 1)
            .firstOrNull { it.trimStart().startsWith("version = ") }
            ?.substringAfter('"', "")
            ?.substringBefore('"', "")
            ?.takeIf { it.isNotEmpty() }
        return version ?: error("$CRATE_NAME not found in Cargo.lock")
    }
}

val rustlsPlatformVerifierVersion = providers.of(RustlsPlatformVerifierVersion::class.java) {
    parameters.lockFile.set(rootProject.layout.projectDirectory.file("../rust/Cargo.lock"))
}

android {
    namespace = "com.zinccast.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.zinccast.app"
        minSdk = 26
        targetSdk = 36
        versionCode = zincVersionCode
        versionName = zincVersionName

        ndk {
            // Fewer with -PzincAbis=…: scripts/build-app.sh leaves out the two that only emulators use.
            val abis = providers.gradleProperty("zincAbis").orNull ?: "arm64-v8a,armeabi-v7a,x86_64,x86"
            abiFilters.addAll(abis.split(','))
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // See core/Edition.kt. The release build type below changes them.
        buildConfigField("boolean", "STORE", "false")
        buildConfigField("String", "APP_NAME", javaText("Zinc Cast"))
        buildConfigField("String", "PUBLISHER", javaText(""))
        buildConfigField("String", "PUBLISHER_EMAIL", javaText(""))
        buildConfigField("String", "PRIVACY_POLICY_URL", javaText(""))
        manifestPlaceholders["appName"] = "Zinc Cast"
    }

    buildFeatures {
        buildConfig = true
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
            // A debug build installs beside a release build and is labelled as such (versioning policy).
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        // The version for Google Play (scripts/build-release.sh): Edition.store says what it does differently.
        release {
            buildConfigField("boolean", "STORE", "true")
            buildConfigField("String", "APP_NAME", javaText(storeProperty("STORE_NAME")))
            buildConfigField("String", "PUBLISHER", javaText(publisher("zincPublisher")))
            buildConfigField("String", "PUBLISHER_EMAIL", javaText(publisher("zincPublisherEmail")))
            buildConfigField("String", "PRIVACY_POLICY_URL", javaText(publisher("zincPrivacyPolicyUrl")))
            manifestPlaceholders["appName"] = storeProperty("STORE_NAME")
            // R8 (code + resource shrinking): ~17 MB of unshrunk dex was most of the APK and of
            // what ART loads at startup. proguard-rules.pro keeps what is reached by reflection
            // or from native code: JNA, the UniFFI bindings, org.rustls.platformverifier and the
            // hand-written JNI entry point (docs/ZINC_CAST_PERFORMANCE_REPORT.md).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // The optimized version for the owner's own phone (scripts/build-app.sh): shrunk and compiled
        // like the release, but with the debug build's name and key, so it installs over a debug
        // build and keeps its data. Not for a store: that is the release build.
        create("personal") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            buildConfigField("boolean", "STORE", "false")
            buildConfigField("String", "APP_NAME", javaText("Zinc Cast"))
            manifestPlaceholders["appName"] = "Zinc Cast"
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-personal"
            signingConfig = signingConfigs.getByName("debug")
            // Only to record the start-up profile (.github/perf): R8 would rename what it lists.
            if (providers.gradleProperty("zincRecordProfile").isPresent) {
                isMinifyEnabled = false
                isShrinkResources = false
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // Host build of the Rust library, loaded by JNA in JVM unit tests.
            it.systemProperty("jna.library.path", "${rootProject.projectDir}/../rust/target/debug")
            // Optional directory of real media samples (MatroskaIndexTest.realSamplesWhenAvailable).
            System.getenv("ZINC_SAMPLES")?.let { dir -> it.systemProperty("zinc.samples", dir) }
        }
    }
}

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.rustls" && requested.name == "rustls-platform-verifier") {
            useVersion(rustlsPlatformVerifierVersion.get())
            because("native component version must be identical to version of ${RustlsPlatformVerifierVersion.CRATE_NAME}")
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
    // Built-in phone player (Live TV over HLS, web videos and phone files), so "Watch on this
    // phone" does not need a second app. Media3 stays at 1.9.4 by owner decision (WP-1);
    // moving to 1.10+ is a separate task.
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.4")
    implementation("androidx.media3:media3-ui:1.9.4")
    // DASH sources found in the Browser play on the phone (DLNA TVs can't take DASH).
    implementation("androidx.media3:media3-exoplayer-dash:1.9.4")
    // Browser video detection inside cross-origin player iframes: document-start script and
    // a message channel per frame (WebViewCompat), instead of main-frame-only JavaScript.
    implementation("androidx.webkit:webkit:1.18.0")
    // Chromecast (D-13, Batch C): official Google Cast Sender SDK with the Default Media Receiver.
    // Not media3-cast (it pulls Compose into the runtime classpath). 22.3.1 asks for
    // mediarouter 1.8.0-beta01; the stable 1.8.1 is declared so no beta library ships and
    // androidx.core is not raised (23.0.0 would need mediarouter 1.9.0 → core 1.17.0).
    implementation("com.google.android.gms:play-services-cast-framework:22.3.1")
    implementation("androidx.mediarouter:mediarouter:1.8.1")

    // UniFFI runtime: JNA (Android AAR includes libjnidispatch for all ABIs).
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Android trust-store bridge for Rust TLS. Intentionally unversioned: the version is set
    // at configuration time from Cargo.lock by the resolution rule above (official setup).
    implementation("org.rustls:rustls-platform-verifier")

    testImplementation("junit:junit:4.13.2")
    // Host JNA (with the Linux dispatch library) for JVM unit tests against the host .so.
    testImplementation("net.java.dev.jna:jna:5.19.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")

    // On-device playback matrix (androidTest/PlaybackMatrixTest): real streams and files through
    // the real decoders. Run explicitly; see docs/ZINC_CAST_PLAYBACK_RELIABILITY.md.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.applicationId.set(storeProperty("STORE_ID"))
        variant.outputs.forEach {
            it.versionName.set(storeVersionName)
            it.versionCode.set(storeVersionCode)
        }
    }
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val verify = tasks.register("verify${cap}MergedManifestPermissions", VerifyMergedManifestPermissions::class.java) {
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            approved.set(approvedPermissions)
            applicationId.set(variant.applicationId)
            report.set(layout.buildDirectory.file("reports/manifest/${variant.name}-permissions.txt"))
        }
        // Runs with the unit tests of the same variant, with `check`, and before any APK/AAB of
        // the variant is assembled or bundled, so a dependency can't ship a forbidden permission
        // (review S-L1).
        tasks.configureEach {
            if (this.name in setOf("test${cap}UnitTest", "check", "assemble${cap}", "bundle${cap}")) dependsOn(verify)
        }
    }
}
