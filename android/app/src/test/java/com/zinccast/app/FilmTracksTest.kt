package com.zinccast.app

import com.zinccast.app.cast.FilmTracks
import com.zinccast.app.cast.FilmTracks.Kind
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

    // ------------------------------------------------------------------ which ones go to the TV

    private val film = read(file(films[0]))!!
    private fun item(audio: String? = null, subtitle: SubtitleChoice? = null, at: Long = 10) = ItemMemory(0, 0, audio, subtitle, 0, at)

    @Test fun theSoundIsTheOneChosenHereOrOnThePhoneOrLastAnywhere() {
        fun sound(p: TvTracks.Picked?, i: ItemMemory?, vararg preferred: String) = TvTracks.sound(film, p, i, preferred.toList())?.language
        assertNull("nobody chose", sound(null, null))
        assertNull("not in this film", sound(null, item("fra"), "de"))
        assertEquals("eng", sound(null, null, "de", "en"))
        assertEquals("jpn", sound(null, item("ja"), "en"))
        assertEquals("eng", sound(TvTracks.Picked(10, sound = film.sounds[1].number), item("eng"), "ja"))
        assertNull("given back to the TV", sound(TvTracks.Picked(10, soundByTv = true), item(null), "ja"))
        assertEquals("watched on the phone since", "jpn", sound(TvTracks.Picked(10, sound = film.sounds[1].number), item("jpn", at = 11)))
    }

    @Test fun oneOfTwoSoundsInTheSameLanguageCanBeChosen() {
        val dts = read(file("tracks_dts_700_1300.mkv"))!!
        val second = dts.sounds[1]
        assertEquals(second, TvTracks.sound(dts, TvTracks.Picked(10, sound = second.number), item("jpn"), emptyList()))
        assertEquals(dts.sounds[0], TvTracks.sound(dts, null, item("jpn"), emptyList()))
    }

    @Test fun theSubtitlesAreTheOnesChosenUnlessTheyAreOffOrAFile() {
        fun subtitle(i: ItemMemory?, preferred: String? = null, p: TvTracks.Picked? = null) = TvTracks.subtitle(film, p, i, preferred)?.language
        assertNull(subtitle(null))
        assertEquals("spa", subtitle(null, "es"))
        assertNull(subtitle(item(subtitle = SubtitleChoice.Off), "es"))
        assertNull(subtitle(item(subtitle = SubtitleChoice.Imported("a")), "es"))
        assertEquals("eng", subtitle(item(subtitle = SubtitleChoice.Embedded("en", "English")), "es"))
        assertEquals("the player's name for it may differ", "spa", subtitle(item(subtitle = SubtitleChoice.Embedded("es", "Forced"))))
        assertEquals("spa", subtitle(item(subtitle = SubtitleChoice.Embedded("en", "English")), p = TvTracks.Picked(10, subtitle = film.subtitles[1].number)))
        assertNotNull(TvTracks.name(film.sounds[0]))
    }
}
