package com.zinccast.app

import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.ResumePolicy
import com.zinccast.app.player.SubtitleChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlaybackMemoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun item(
        positionMs: Long = 120_000L,
        durationMs: Long = 3_600_000L,
        audioLanguage: String? = "en",
        subtitle: SubtitleChoice? = SubtitleChoice.Off,
        subtitleOffsetMs: Long = 0L,
        updatedAt: Long = 1_000L,
    ) = ItemMemory(positionMs, durationMs, audioLanguage, subtitle, subtitleOffsetMs, updatedAt)

    @Test
    fun playbackKeysAreStable32HexCharsAndHideUrl() {
        val url = "https://cdn.example.com/private/movie.mp4?token=supersecret"
        val key = PlaybackKeys.of(url)
        assertTrue(Regex("^[0-9a-f]{32}$").matches(key))
        assertEquals(key, PlaybackKeys.of(url))
        assertNotEquals(key, PlaybackKeys.of("https://cdn.example.com/private/other.mp4"))
        assertFalse(key.contains("https"))
        assertFalse(key.contains("example"))
        assertFalse(key.contains("movie"))
        assertFalse(key.contains("supersecret"))
    }

    @Test
    fun resumePolicyAppliesStartEndAndUnknownDurationRules() {
        // <= 5 s never resumes
        assertFalse(ResumePolicy.shouldResume(4_000L, 6_000_000L))
        assertFalse(ResumePolicy.shouldResume(5_000L, 6_000_000L))

        // 60 s of 100 min resumes
        assertTrue(ResumePolicy.shouldResume(60_000L, 6_000_000L))
        assertFalse(ResumePolicy.isFinished(60_000L, 6_000_000L))

        // Long video (100 min): 5% = 5 min (300 s) > 30 s
        assertTrue(ResumePolicy.shouldResume(5_699_999L, 6_000_000L))
        assertFalse(ResumePolicy.shouldResume(5_700_000L, 6_000_000L))
        assertTrue(ResumePolicy.isFinished(5_700_000L, 6_000_000L))

        // Short video (200 s): 5% = 10 s < 30 s -> end window is 30 s
        assertTrue(ResumePolicy.shouldResume(169_999L, 200_000L))
        assertFalse(ResumePolicy.shouldResume(170_000L, 200_000L))
        assertTrue(ResumePolicy.isFinished(170_000L, 200_000L))

        // Unknown duration (-1) at 10 min resumes
        assertTrue(ResumePolicy.shouldResume(600_000L, -1L))
        assertFalse(ResumePolicy.isFinished(600_000L, -1L))
    }

    @Test
    fun putGetForgetAndLruEvictsLeastRecentlyAccessed() {
        val mem = PlaybackMemory(File(tempFolder.root, "lru.json"), maxEntries = 3)
        val m1 = item(positionMs = 10_000L)
        val m2 = item(positionMs = 20_000L)
        val m3 = item(positionMs = 30_000L)
        val m4 = item(positionMs = 40_000L)

        mem.put("k1", m1)
        mem.put("k2", m2)
        mem.put("k3", m3)
        // Access k1 so k2 becomes least recently accessed.
        assertEquals(m1, mem.get("k1"))

        mem.put("k4", m4)
        assertNull(mem.get("k2"))
        assertEquals(m1, mem.get("k1"))
        assertEquals(m3, mem.get("k3"))
        assertEquals(m4, mem.get("k4"))

        mem.forget("k3")
        assertNull(mem.get("k3"))
    }

    @Test
    fun subtitleChoiceEncodeDecodeRoundTripsAndRejectsGarbage() {
        assertEquals(SubtitleChoice.Off, SubtitleChoice.decode(SubtitleChoice.Off.encode()))

        val embNullLang = SubtitleChoice.Embedded(null, "English")
        assertEquals(embNullLang, SubtitleChoice.decode(embNullLang.encode()))

        val embWithColon = SubtitleChoice.Embedded(null, "Commentary: Director")
        assertEquals(embWithColon, SubtitleChoice.decode(embWithColon.encode()))

        val embBoth = SubtitleChoice.Embedded("en", "SDH")
        assertEquals(embBoth, SubtitleChoice.decode(embBoth.encode()))

        val imp = SubtitleChoice.Imported("0123456789abcdef")
        assertEquals(imp, SubtitleChoice.decode(imp.encode()))

        assertNull(SubtitleChoice.decode(null))
        assertNull(SubtitleChoice.decode(""))
        assertNull(SubtitleChoice.decode("garbage"))
        assertNull(SubtitleChoice.decode("imp:"))
        assertNull(SubtitleChoice.decode("unknown:en"))
    }

    @Test
    fun persistenceRoundTripsItemsOrderAndLanguagePreferences() {
        val file = File(tempFolder.root, "store.json")
        val mem1 = PlaybackMemory(file, maxEntries = 3)

        val m1 = item(positionMs = 11_000L, audioLanguage = "en", subtitle = SubtitleChoice.Off, subtitleOffsetMs = 0L, updatedAt = 1L)
        val m2 = item(positionMs = 22_000L, audioLanguage = "fr", subtitle = SubtitleChoice.Embedded("fr", "Forced"), subtitleOffsetMs = -500L, updatedAt = 2L)
        val m3 = item(positionMs = 33_000L, audioLanguage = "ja", subtitle = SubtitleChoice.Imported("abcdef0123456789"), subtitleOffsetMs = 1_500L, updatedAt = 3L)

        mem1.put("k1", m1)
        mem1.put("k2", m2)
        mem1.put("k3", m3)
        // Touch k1 so LRU order is k2 (oldest), k3, k1 (newest).
        assertEquals(m1, mem1.get("k1"))

        mem1.notePreferredAudioLanguage("en")
        mem1.notePreferredAudioLanguage("fr")
        mem1.notePreferredAudioLanguage("ja") // keeps 2, most recent first -> [ja, fr]
        mem1.notePreferredAudioLanguage("und")
        mem1.notePreferredAudioLanguage("   ")
        mem1.preferredTextLanguage = "pt_BR"

        val (json, gen) = mem1.snapshotWithGeneration()
        mem1.write(json, gen)

        val mem2 = PlaybackMemory(file, maxEntries = 3)
        mem2.load()
        assertTrue(mem2.isLoaded)
        // Persisted order (least recently used first) survives the reload; read it before get()
        // calls, which refresh access order.
        val reloadedSnap = mem2.snapshot()
        assertEquals(listOf("ja", "fr"), mem2.preferredAudioLanguages())
        assertEquals("pt-BR", mem2.preferredTextLanguage)
        assertEquals(m1, mem2.get("k1"))
        assertEquals(m2, mem2.get("k2"))
        assertEquals(m3, mem2.get("k3"))

        val k2Pos = reloadedSnap.indexOf("\"k2\"")
        val k3Pos = reloadedSnap.indexOf("\"k3\"")
        val k1Pos = reloadedSnap.indexOf("\"k1\"")
        assertTrue(k2Pos in 0 until k3Pos)
        assertTrue(k3Pos in 0 until k1Pos)
    }

    @Test
    fun olderGenerationNeverOverwritesNewerGeneration() {
        val file = File(tempFolder.root, "gen.json")
        val mem = PlaybackMemory(file)

        mem.put("k1", item(positionMs = 10_000L))
        val (json1, gen1) = mem.snapshotWithGeneration()

        mem.put("k1", item(positionMs = 99_000L))
        val (json2, gen2) = mem.snapshotWithGeneration()
        assertTrue(gen2 > gen1)

        mem.write(json2, gen2)
        mem.write(json1, gen1)

        assertEquals(json2, file.readText(Charsets.UTF_8))

        val reloaded = PlaybackMemory(file)
        reloaded.load()
        assertEquals(99_000L, reloaded.get("k1")?.positionMs)
    }

    @Test
    fun corruptFileLoadsEmptyAndPersistedFileNeverContainsRawUrl() {
        val file = File(tempFolder.root, "corrupt.json")
        file.writeText("{not valid json!!!", Charsets.UTF_8)

        val corrupt = PlaybackMemory(file)
        corrupt.load()
        assertTrue(corrupt.isLoaded)
        assertTrue(corrupt.preferredAudioLanguages().isEmpty())
        assertNull(corrupt.preferredTextLanguage)
        assertNull(corrupt.get("anything"))

        val cleanFile = File(tempFolder.root, "privacy.json")
        val mem = PlaybackMemory(cleanFile)
        val url = "https://stream.secret.example/movies/test.mp4?auth=token999"
        val key = PlaybackKeys.of(url)
        mem.put(key, item(positionMs = 45_000L))
        val (json, gen) = mem.snapshotWithGeneration()
        mem.write(json, gen)

        val onDisk = cleanFile.readText(Charsets.UTF_8)
        assertTrue(onDisk.contains(key))
        assertFalse(onDisk.contains("https"))
        assertFalse(onDisk.contains("stream.secret.example"))
        assertFalse(onDisk.contains("token999"))
        assertFalse(onDisk.contains("test.mp4"))
    }

    @Test
    fun aBackupsPositionsAreAddedAndTheNewerOneStays() {
        val old = PlaybackMemory(File(tempFolder.root, "old.json"), maxEntries = 3).apply {
            put("a", item(positionMs = 1, updatedAt = 10)); put("b", item(positionMs = 2, updatedAt = 20, subtitle = SubtitleChoice.Imported("x")))
            put("c", item(positionMs = 3, updatedAt = 30))
        }
        val here = PlaybackMemory(File(tempFolder.root, "here.json"), maxEntries = 3).apply { put("a", item(positionMs = 9, updatedAt = 11)); put("d", item(positionMs = 4, updatedAt = 25)) }
        assertEquals(2, here.merge(old.snapshot()))
        // Room for three: the eldest, "a", went.
        assertNull(here.get("a"))
        assertEquals(2L, here.get("b")!!.positionMs)
        assertNull("an imported subtitle file doesn't travel", here.get("b")!!.subtitle)
        assertEquals(4L, here.get("d")!!.positionMs)
        assertEquals(0, here.merge("not json"))
    }

    /** What an earlier version of the app wrote down: nothing is lost, and nothing is said to be finished. */
    @Test fun whatWasRememberedBeforeFinishedWasWrittenDownStays() {
        val file = File(tempFolder.newFolder(), "m.json")
        file.writeText("""{"v":1,"audio":["ta"],"text":"en","items":{"a":{"p":0,"d":6000000,"a":"ta","s":"off","o":250,"t":7,"ai":"2"},"b":{"p":90000,"d":600000,"a":null,"s":null,"o":0,"t":8}}}""")
        val memory = PlaybackMemory(file).apply { load() }
        assertEquals(ItemMemory(0, 6_000_000, "ta", SubtitleChoice.Off, 250, 7, audioId = "2", finished = false), memory.get("a"))
        assertEquals(ItemMemory(90_000, 600_000, null, null, 0, 8, finished = false), memory.get("b"))
        memory.place("b", 599_000, 600_000, 9)
        val backup = PlaybackMemory(File(tempFolder.newFolder(), "n.json")).apply { load(); merge(memory.snapshot()) }
        assertTrue("a backup keeps it too", backup.get("b")!!.finished)
        assertFalse(backup.get("a")!!.finished)
    }
}
