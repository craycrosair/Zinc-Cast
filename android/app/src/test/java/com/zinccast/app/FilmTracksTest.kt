package com.zinccast.app

import com.zinccast.app.cast.FilmTracks
import com.zinccast.app.cast.FilmTracks.Kind
import com.zinccast.app.cast.SteadyPictures
import com.zinccast.app.cast.TvTracks
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.SubtitleChoice
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * On real files made with ffmpeg: a picture, a Japanese sound of 700 Hz, an English one of 1,200 Hz
 * named "Dub", English and Spanish subtitles.
 */
class FilmTracksTest {
    private class Bytes(private val b: ByteArray) : MatroskaIndex.Source {
        override val length get() = b.size.toLong()
        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            if (pos >= b.size) return -1
            val n = minOf(len, b.size - pos.toInt())
            b.copyInto(dst, off, pos.toInt(), pos.toInt() + n)
            return n
        }
    }

    private fun file(name: String) = File("src/androidTest/assets/formats/$name").readBytes()
    private fun read(b: ByteArray) = FilmTracks.read(Bytes(b))
    private val films = listOf("tracks_700_1200.mkv", "tracks_700_1200.mp4")

    @Test fun aFilmsSoundsAndSubtitlesAreNamed() {
        for (name in films) {
            val film = read(file(name))!!
            assertEquals(name, listOf(Kind.PICTURE, Kind.SOUND, Kind.SOUND, Kind.SUBTITLE, Kind.SUBTITLE), film.tracks.map { it.kind })
            assertEquals(name, listOf("jpn", "eng"), film.sounds.map { it.language })
            assertEquals(name, listOf("Japanese", "English · Dub"), film.sounds.map { it.title })
            assertEquals(name, listOf("AAC · Mono", "AAC · Mono"), film.sounds.map { it.detail })
            assertEquals(name, listOf("English", "Spanish"), film.subtitles.map { it.title })
            assertTrue(name, film.subtitles.all { it.isText })
        }
        val dts = read(file("tracks_dts_700_1300.mkv"))!!
        assertEquals(listOf("audio/vnd.dts", "audio/vnd.dts"), dts.sounds.map { it.mime })
        assertEquals(listOf("Japanese", "Japanese · Commentary"), dts.sounds.map { it.title })
    }

    @Test fun onlyTheChosenTracksAreLeftAndNothingElseMoves() {
        for (name in films) {
            val before = file(name)
            val film = read(before)!!
            for (sound in film.sounds) for (keep in film.subtitles + null) {
                val patches = FilmTracks.patches(film, sound, subtitles = true, keep = keep)
                val after = before.copyOf().also { FilmTracks.apply(patches, 0, it, it.size) }
                val left = read(after)!!
                assertEquals(name, listOf(sound.number), left.sounds.map { it.number })
                assertEquals(name, listOfNotNull(keep?.number), left.subtitles.map { it.number })
                assertEquals(name, 1, left.tracks.count { it.kind == Kind.PICTURE })
                assertTrue("$name: a few bytes", before.indices.count { before[it] != after[it] } in 1..16)
            }
            assertTrue(FilmTracks.patches(film, null, subtitles = false, keep = null).isEmpty())
        }
    }

    /** A TV reads a file in pieces of any size, from any place. */
    @Test fun aChangeThatLiesAcrossTwoPiecesIsWhole() {
        val patches = listOf(FilmTracks.Patch(3, byteArrayOf(1, 2, 3, 4)), FilmTracks.Patch(9, byteArrayOf(5)))
        for (piece in 1..12) {
            val got = ByteArrayOutputStream()
            for (at in 0 until 12 step piece) {
                val n = minOf(piece, 12 - at)
                got.write(ByteArray(piece).also { FilmTracks.apply(patches, at.toLong(), it, n) }, 0, n)
            }
            assertArrayEquals("$piece", byteArrayOf(0, 0, 0, 1, 2, 3, 4, 0, 0, 5, 0, 0), got.toByteArray())
        }
    }

    @Test fun aFilmsOwnSubtitlesBecomeAFile() {
        for (name in films) {
            val b = file(name)
            val film = read(b)!!
            val english = String(FilmTracks.subtitleFile(Bytes(b), film, film.subtitles[0])!!)
            assertEquals(name, "1\n0:00:00,500 --> 0:00:01,500\nHello there\n\n2\n0:00:01,600 --> 0:00:02,400\nSecond line\n\n", english)
            val spanish = String(FilmTracks.subtitleFile(Bytes(b), film, film.subtitles[1])!!)
            assertTrue(spanish, "Hola" in spanish && "Segunda" in spanish && "{" !in spanish)
        }
        val ass = file(films[0]).let { b -> read(b)!!.let { String(FilmTracks.subtitleFile(Bytes(b), it, it.subtitles[1])!!) } }
        assertTrue(ass, ass.startsWith("[Events]\n") && "Dialogue: 0,0:00:00.500,0:00:01.500,,,0,0,0,,Hola\n" in ass)
    }

    /** Without its index the whole film is gone through, with the same result; it can be called off. */
    @Test fun subtitlesAreFoundWithoutAnIndexToo() {
        val b = file(films[0])
        val whole = read(b)!!
        val cues = byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B)
        val at = (0..b.size - 4).last { i -> (0..3).all { b[i + it] == cues[it] } }
        val without = b.copyOf().also { it[at + 1] = 0x54 }
        val film = read(without)!!
        assertEquals(
            String(FilmTracks.subtitleFile(Bytes(b), whole, whole.subtitles[0])!!),
            String(FilmTracks.subtitleFile(Bytes(without), film, film.subtitles[0])!!),
        )
        assertNull(FilmTracks.subtitleFile(Bytes(without), film, film.subtitles[0]) { false }.takeIf { b.size > 1 shl 20 })
    }

    @Test fun damagedAndOtherFilesAreNoTrouble() {
        assertNull(read(ByteArray(0)))
        assertNull(read("not a film at all".toByteArray()))
        assertNull(read(file("mp2_900.ts")))
        val random = java.util.Random(7)
        for (name in films) {
            val b = file(name)
            for (n in 0..3_000 step 37) read(b.copyOf(n))?.let { f -> f.subtitles.forEach { FilmTracks.subtitleFile(Bytes(b.copyOf(n)), f, it) } }
            // MP4 keeps its tables at the end here.
            for (round in 0 until 300) {
                val bad = b.copyOf()
                repeat(20) { bad[if (round % 2 == 0) random.nextInt(4_000) else b.size - 1 - random.nextInt(6_000)] = random.nextInt(256).toByte() }
                read(bad)?.let { f -> f.subtitles.forEach { FilmTracks.subtitleFile(Bytes(bad), f, it) } }
            }
        }
    }

    // ------------------------------------------------------------------ upright phone films

    /** The film's table of picture lengths, one number a picture. */
    private fun lengths(b: ByteArray): List<Long> {
        val at = (0..b.size - 4).first { String(b, it, 4, Charsets.ISO_8859_1) == "stts" } + 4
        return lengths(b, at)
    }

    private fun lengths(b: ByteArray, at: Int): List<Long> = (0 until MatroskaIndex.uint(b, at + 4, at + 8)!!.toInt()).flatMap { i ->
        val e = at + 8 + i * 8
        List(MatroskaIndex.uint(b, e, e + 4)!!.toInt()) { MatroskaIndex.uint(b, e + 4, e + 8)!! }
    }

    private fun table(lengths: List<Long>, each: Int = 1): ByteArray = ByteArrayOutputStream().also { o ->
        fun put(v: Long) = (3 downTo 0).forEach { o.write((v shr (it * 8)).toInt()) }
        put(0); put(lengths.size / each.toLong())
        lengths.chunked(each).forEach { put(each.toLong()); put(it[0]) }
    }.toByteArray()

    /** How far the pictures of [b] are from their times in [a], at most. */
    private fun furthest(a: List<Long>, b: List<Long>): Long {
        assertEquals(a.size, b.size)
        return a.runningReduce(Long::plus).zip(b.runningReduce(Long::plus)) { x, y -> Math.abs(x - y) }.max()
    }

    /** With the times of a real phone's camera: 60 pictures a second, each up to 0.3 ms early or late. */
    @Test fun anUprightPhoneFilmGetsEvenTimesAndNothingElseChanges() {
        val before = file("upright_wavering.mp4")
        val film = read(before)!!
        assertEquals(listOf(Kind.PICTURE, Kind.SOUND), film.tracks.map { it.kind })
        assertTrue(lengths(before).toSet().size > 10)
        val after = before.copyOf().also { FilmTracks.apply(film.steady, 0, it, it.size) }
        assertEquals(setOf(1503L), lengths(after).toSet())
        assertTrue("in time with the sound", furthest(lengths(before), lengths(after)) < 90 * 5)
        val changed = before.indices.filter { before[it] != after[it] }
        val stts = film.steady.maxBy { it.bytes.size }
        val colour = film.steady.minBy { it.bytes.size }
        assertEquals(2, film.steady.size)
        assertArrayEquals(byteArrayOf(0, 5), colour.bytes)
        assertEquals("nclx", String(before, colour.at.toInt() - 8, 4))
        assertTrue(changed.all { it in stts.at until stts.at + stts.bytes.size || it in colour.at until colour.at + 2 })
        assertEquals("once is enough", 0, read(after)!!.steady.size)
        // A TV reads it in pieces of any size.
        for (piece in listOf(1, 7, 1000, 65_536)) {
            val pieces = ByteArrayOutputStream()
            for (at in before.indices step piece) {
                val part = before.copyOfRange(at, minOf(at + piece, before.size))
                FilmTracks.apply(film.steady, at.toLong(), part, part.size)
                pieces.write(part)
            }
            assertArrayEquals("$piece", after, pieces.toByteArray())
        }
    }

    @Test fun aWideFilmStaysAsItIs() {
        val b = file("upright_wavering.mp4")
        val mark = (0..b.size - 4).first { String(b, it, 4, Charsets.ISO_8859_1) == "tkhd" } + 4 + 40
        val wide = byteArrayOf(0, 1, 0, 0) + ByteArray(12) + byteArrayOf(0, 1, 0, 0) + ByteArray(12) + byteArrayOf(0x40, 0, 0, 0)
        wide.copyInto(b, mark)
        assertEquals(0, read(b)!!.steady.size)
        for (name in films) assertEquals(name, 0, read(file(name))!!.steady.size)
    }

    @Test fun lipsAndVoiceStayTogether() {
        val scale = 90_000L
        val random = java.util.Random(3)
        val hour = List(216_000) { 1500L + it % 3 + random.nextInt(21) - 10 }
        // A picture is missing now and then.
        val dropped = hour.mapIndexed { i, l -> if (i % 7_000 == 6_999) l * 2 else l }
        // The camera went from 60 to 30 pictures a second in the dark.
        val darker = hour.take(3_000) + hour.take(2_000).map { it * 2 }
        for (real in listOf(hour, dropped, darker)) {
            val t = table(real)
            val even = SteadyPictures.even(t, scale)!!
            assertEquals(t.size, even.size)
            val shown = lengths(even, 0)
            assertTrue(furthest(real, shown) <= scale * 40 / 1000)
            val changes = shown.zipWithNext().count { (a, b) -> a != b }
            assertTrue("$changes changes", changes <= real.sum() / scale / 5)
        }
        assertEquals("the same for runs of pictures", 1, lengths(SteadyPictures.even(table(List(600) { if (it / 4 % 2 == 0) 1499L else 1501L }, 4), scale)!!, 0).toSet().size)
    }

    @Test fun timesThatReallyChangeOrMakeNoSenseAreLeftAlone() {
        assertNull("even already", SteadyPictures.even(table(List(600) { 1500L }, 600), 90_000))
        val random = java.util.Random(5)
        assertNull("a recording of the screen", SteadyPictures.even(table(List(3_000) { 1500L * (1 + random.nextInt(30)) }), 90_000))
        assertNull(SteadyPictures.even(ByteArray(0), 90_000))
        assertNull(SteadyPictures.even(table(listOf(1500, 1501, 1500)), 0))
        assertNull("longer than it is", SteadyPictures.even(table(listOf(1500, 1501, 1500)).copyOf(20), 90_000))
        val b = file("upright_wavering.mp4")
        for (round in 0 until 500) {
            val bad = b.copyOf()
            repeat(10) { bad[bad.size - 1 - random.nextInt(9_000)] = random.nextInt(256).toByte() }
            read(bad)?.steady?.forEach { assertTrue(it.at >= 0 && it.at + it.bytes.size <= bad.size) }
        }
    }

    // ------------------------------------------------------------------ which ones go to the TV

    private val film = read(file(films[0]))!!
    private fun item(audio: String? = null, subtitle: SubtitleChoice? = null, audioId: String? = null, textId: String? = null) =
        ItemMemory(0, 0, audio, subtitle, 0, 10, audioId, textId)

    @Test fun theSoundIsTheOneChosenHereOrOnThePhoneOrLastAnywhere() {
        fun sound(i: ItemMemory?, vararg preferred: String) = TvTracks.sound(film, i, preferred.toList())?.language
        assertNull("nobody chose", sound(null))
        assertNull("not in this film", sound(item("fra"), "de"))
        assertEquals("eng", sound(null, "de", "en"))
        assertEquals("jpn", sound(item("ja"), "en"))
        assertEquals("eng", sound(item("eng", audioId = "${film.sounds[1].number}"), "ja"))
        assertEquals("a track that is gone: its language", "eng", sound(item("eng", audioId = "99"), "ja"))
        assertEquals("the number is another language's now", "jpn", sound(item("jpn", audioId = "${film.sounds[1].number}")))
        assertNull("given back to the TV", sound(item(audioId = ItemMemory.BY_TV), "ja"))
    }

    @Test fun oneOfTwoSoundsInTheSameLanguageCanBeChosen() {
        val dts = read(file("tracks_dts_700_1300.mkv"))!!
        val second = dts.sounds[1]
        assertEquals(second, TvTracks.sound(dts, item("jpn", audioId = "${second.number}"), emptyList()))
        assertEquals(dts.sounds[0], TvTracks.sound(dts, item("jpn"), emptyList()))
    }

    @Test fun theSubtitlesAreTheOnesChosenUnlessTheyAreOffOrAFile() {
        fun subtitle(i: ItemMemory?, preferred: String? = null) = TvTracks.subtitle(film, i, preferred)?.language
        assertNull(subtitle(null))
        assertEquals("spa", subtitle(null, "es"))
        assertNull(subtitle(item(subtitle = SubtitleChoice.Off), "es"))
        assertNull(subtitle(item(subtitle = SubtitleChoice.Imported("a")), "es"))
        assertEquals("eng", subtitle(item(subtitle = SubtitleChoice.Embedded("en", "English")), "es"))
        assertEquals("the player's name for it may differ", "spa", subtitle(item(subtitle = SubtitleChoice.Embedded("es", "Forced"))))
        assertEquals("spa", subtitle(item(subtitle = SubtitleChoice.Embedded(null, null), textId = "${film.subtitles[1].number}")))
        assertNull("gone from the file", subtitle(item(subtitle = SubtitleChoice.Embedded("fr", "French"), textId = "99"), "es"))
        assertNotNull(TvTracks.name(film.sounds[0]))
    }
}
