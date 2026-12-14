package com.zinccast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

/**
 * Versioning policy (approved 2026-11-30; DL-36 resolved 2026-12-01): one product version in
 * `android/version.properties`, carried by the Rust crates too; codes recorded in `android/version-history.txt`.
 * The build enforces the same rules (app/build.gradle.kts `ZincVersion`); this test checks the real files and
 * that each rule rejects what it should. [Rules] mirrors the build script.
 */
class VersionPolicyTest {

    private val androidDir = File("..")
    private val props = Properties().apply { File(androidDir, "version.properties").inputStream().use { load(it) } }
    private val name = props.getProperty("VERSION_NAME").trim()
    private val build = props.getProperty("VERSION_BUILD").trim().toInt()
    private val ledgerText = File(androidDir, "version-history.txt").readText()

    private fun crateVersion(crate: String): String {
        val toml = File(androidDir, "../rust/crates/$crate/Cargo.toml").readLines()
        val pkg = toml.indexOfFirst { it.trim() == "[package]" }
        return toml.drop(pkg + 1).takeWhile { !it.trim().startsWith("[") }
            .first { it.trim().startsWith("version") }
            .substringAfter('"').substringBefore('"')
    }

    /** Mirror of the build script's ZincVersion rules; returns the first violation, or null. */
    object Rules {
        private val SEMVER = Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-(alpha|beta|rc)\.([1-9]\d*))?$""")

        data class Entry(val code: Int, val name: String)
        private data class P(val base: String, val stage: String?, val n: Int, val major: Int, val minor: Int, val patch: Int)

        private fun parse(name: String): P? = SEMVER.matchEntire(name)?.destructured?.let { (a, b, c, s, n) ->
            P("$a.$b.$c", s.ifEmpty { null }, n.toIntOrNull() ?: 0, a.toInt(), b.toInt(), c.toInt())
        }

        fun range(stage: String?): IntRange = when (stage) {
            "alpha" -> 1..29; "beta" -> 30..59; "rc" -> 60..89; else -> 90..99
        }

        private fun rank(p: P) = when (p.stage) { "alpha" -> 0; "beta" -> 1; "rc" -> 2; else -> 3 }

        fun code(name: String, build: Int): Int? {
            val p = parse(name) ?: return null
            if (build !in range(p.stage) || p.minor > 99 || p.patch > 99 || p.major > 2_099) return null
            // A pre-release's BUILD is fixed by its name: alpha.N = N, beta.N = 29+N, rc.N = 59+N.
            if (p.stage != null && build != range(p.stage).first + p.n - 1) return null
            return p.major * 1_000_000 + p.minor * 10_000 + p.patch * 100 + build
        }

        fun ledger(text: String): List<Entry> = text.removePrefix("\uFEFF").lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { l -> l.split(Regex("\\s+")).let { f -> require(f.size >= 4) { l }; Entry(f[0].toInt(), f[1]) } }

        fun violation(ledger: List<Entry>, name: String, build: Int): String? {
            val code = code(name, build) ?: return "invalid name/build $name/$build"
            if (ledger.isEmpty()) return "empty ledger"
            ledger.zipWithNext().firstOrNull { (a, b) -> b.code <= a.code }?.let { return "not increasing at ${it.second.code}" }
            val pre = ledger.map { it.name }.filter { it.contains('-') }
            if (pre.toSet().size != pre.size) return "pre-release name listed twice"
            val policed = ledger.filter { it.code > 2 }
            policed.firstOrNull { code(it.name, it.code % 100) != it.code }?.let { return "ledger ${it.code} does not match ${it.name}" }
            (policed + Entry(code, name)).distinct().groupBy { parse(it.name)!!.base }.values.forEach { g ->
                g.sortedBy { it.code }.zipWithNext().forEach { (a, b) ->
                    val pa = parse(a.name)!!; val pb = parse(b.name)!!
                    if (!(rank(pb) > rank(pa) || (rank(pb) == rank(pa) && (pb.stage == null || pb.n > pa.n)))) {
                        return "stage order ${a.name} -> ${b.name}"
                    }
                }
            }
            val last = ledger.last()
            if (!(code > last.code || (code == last.code && name == last.name))) return "not above last issued ${last.code}"
            return null
        }
    }

    @Test fun realVersionAndLedgerFollowThePolicy() {
        assertNull(Rules.violation(Rules.ledger(ledgerText), name, build))
        assertEquals(2, Rules.ledger(ledgerText).first().code) // legacy 0.3.0 stays the first record
    }

    @Test fun rustCratesCarryTheAppVersion() {
        val base = name.substringBefore('-')
        assertEquals(base, crateVersion("zinc-core"))
        assertEquals(base, crateVersion("zinc-ffi"))
    }

    @Test fun stagesMapToBuildRangesSoFinalIsAboveItsPreReleases() {
        assertEquals(40_001, Rules.code("0.4.0-alpha.1", 1))
        assertEquals(40_030, Rules.code("0.4.0-beta.1", 30))
        assertEquals(40_068, Rules.code("0.4.0-rc.9", 68))
        assertEquals(40_089, Rules.code("0.4.0-rc.30", 89))
        assertNull("alpha.2 must have BUILD 2 (no code shared with alpha.1)", Rules.code("0.4.0-alpha.2", 1))
        assertNull("rc.9 must have BUILD 68", Rules.code("0.4.0-rc.9", 89))
        assertEquals(40_090, Rules.code("0.4.0", 90))
        assertNull("final below 90", Rules.code("0.4.0", 0))
        assertNull("rc in the beta range", Rules.code("0.4.0-rc.1", 30))
        assertNull("alpha 0", Rules.code("0.4.0-alpha.1", 0))
        assertNull("not SemVer", Rules.code("0.4", 90))
        assertNull("bad suffix", Rules.code("0.4.0-dev.1", 1))
        assertNull("MINOR > 99", Rules.code("0.100.0", 90))
        // Every pre-release code of a version is below every final code of it.
        assertTrue(Rules.range("rc").last < Rules.range(null).first)
    }

    @Test fun duplicateDecreasingOrReusedCodesAreRejected() {
        val legacy = Rules.Entry(2, "0.3.0")
        val a1 = Rules.Entry(40_001, "0.4.0-alpha.1")
        val base = listOf(legacy, a1)
        fun v(ledger: List<Rules.Entry>, name: String, build: Int) = Rules.violation(ledger, name, build)

        assertNull("next alpha", v(base, "0.4.0-alpha.2", 2))
        assertNull("re-verifying the recorded build", v(base, "0.4.0-alpha.1", 1))
        assertEquals("duplicate code", "not increasing at 40001", v(base + a1, "0.4.0-alpha.2", 2))
        assertEquals("decreasing ledger", "not increasing at 40001", v(listOf(legacy, Rules.Entry(40_002, "0.4.0-alpha.2"), a1), "0.4.0-alpha.3", 3))
        assertEquals("pre-release name issued twice", "pre-release name listed twice", v(base + Rules.Entry(40_002, "0.4.0-alpha.1"), "0.4.0-alpha.3", 3))
        assertEquals("ledger line with the wrong code", "ledger 40031 does not match 0.4.0-alpha.1", v(listOf(legacy, Rules.Entry(40_031, "0.4.0-alpha.1")), "0.4.0-alpha.2", 2))
        assertEquals("same pre-release name, new code", "invalid name/build 0.4.0-alpha.1/2", v(base, "0.4.0-alpha.1", 2))
        assertEquals("next name with the old BUILD (unrecorded install)", "invalid name/build 0.4.0-alpha.2/1", v(listOf(legacy), "0.4.0-alpha.2", 1))
        assertEquals("lower version after a higher one", "not above last issued 40101", v(listOf(legacy, Rules.Entry(40_101, "0.4.1-alpha.1")), "0.4.0-beta.1", 30))
        assertNull("final rebuild (same name, next BUILD)", v(base + Rules.Entry(40_090, "0.4.0"), "0.4.0", 91))
        assertEquals("rc after the final", "not above last issued 40090", v(base + Rules.Entry(40_090, "0.4.0"), "0.4.0-rc.1", 60))
        assertEquals("invalid build for the stage", "invalid name/build 0.4.0-rc.1/95", v(base, "0.4.0-rc.1", 95))
    }

    @Test fun buildScriptEnforcesTheSameRules() {
        // The build script can't share code with unit tests without buildSrc + the kotlin-dsl plugin (a new plugin
        // dependency: AGENTS.md rule 5), so every rule the mirror implements is tied to its text in the script.
        val script = File("build.gradle.kts").readText()
        listOf(
            "versionCode = zincVersionCode",
            "p.major * 1_000_000 + p.minor * 10_000 + p.patch * 100 + build",
            "\"alpha\" -> 1..29", "\"beta\" -> 30..59", "\"rc\" -> 60..89", "else -> 90..99",
            "fun preReleaseBuild(p: Parsed): Int? = p.stage?.let { buildRange(it).first + p.n - 1 }",
            "require(b.code > a.code)",
            "val preNames = ledger.map { it.name }.filter { it.contains('-') }",
            "val policed = ledger.filter { it.code > 2 }",
            "require(rank(pb) > rank(pa) || (rank(pb) == rank(pa) && (pb.stage == null || pb.n > pa.n)))",
            "require(code > last.code || (code == last.code && name == last.name))",
            "text.removePrefix(\"\\uFEFF\")",
            "ZincVersion.check(ZincVersion.readLedger(rootProject.file(\"version-history.txt\")",
            """applicationIdSuffix = ".debug"""",
        ).forEach { assertTrue("build.gradle.kts must contain: $it", script.contains(it)) }
    }
}
