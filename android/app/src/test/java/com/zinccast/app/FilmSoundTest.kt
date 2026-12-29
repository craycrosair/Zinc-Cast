package com.zinccast.app

import com.zinccast.app.cast.DecodeTimes
import com.zinccast.app.cast.FilmSound
import com.zinccast.app.cast.SoundClock
import com.zinccast.app.cast.StreamWish
import com.zinccast.app.player.TrackOptions
import com.zinccast.core.StreamChoices
import com.zinccast.core.StreamQuality
import com.zinccast.core.StreamSound
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FilmSoundTest {
    private fun pcm(vararg s: Int): ByteBuffer = ByteBuffer.allocateDirect(s.size * 2).order(ByteOrder.nativeOrder())
        .apply { s.forEach { putShort(it.toShort()) }; flip() }

    @Test fun onlySoundThatTvsPlayAsSilenceIsNamed() {
        assertEquals("DTS", FilmSound.silentOnTvs("audio/vnd.dts"))
        assertEquals("DTS-HD", FilmSound.silentOnTvs("audio/vnd.dts.hd"))
        assertEquals("Dolby TrueHD", FilmSound.silentOnTvs("audio/true-hd"))
        for (fine in listOf("audio/ac3", "audio/eac3", "audio/mp4a-latm", "audio/mpeg", null)) assertNull(FilmSound.silentOnTvs(fine))
    }

    @Test fun ratesFitWhatTvsPlay() {
        assertEquals(48_000 to 1, FilmSound.rate(48_000))
        assertEquals(48_000 to 2, FilmSound.rate(96_000))
        assertEquals(48_000 to 4, FilmSound.rate(192_000))
        assertEquals(44_100 to 2, FilmSound.rate(88_200))
        assertEquals(32_000 to 1, FilmSound.rate(32_000))
        assertNull(FilmSound.rate(11_025))
        assertNull(FilmSound.rate(0))
    }

    @Test fun stereoKeepsSpeechAndSides() {
        assertArrayEquals(shortArrayOf(100, -200), FilmSound.toStereo(pcm(100, -200), 2, 1))
        assertArrayEquals(shortArrayOf(70, 70), FilmSound.toStereo(pcm(70), 1, 1))
        // 5.1: left, right, centre, bass, back left, back right.
        assertArrayEquals("the centre goes to both", shortArrayOf(560, 560), FilmSound.toStereo(pcm(0, 0, 1000, 0, 0, 0), 6, 1))
        assertArrayEquals(shortArrayOf(800, 400), FilmSound.toStereo(pcm(1000, 0, 0, 9999, 0, 1000), 6, 1))
        assertArrayEquals("too loud is cut, not wrapped", shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE),
            FilmSound.toStereo(pcm(32767, -32768, 0, 0, 32767, -32768), 6, 1))
        assertArrayEquals("twice the rate", shortArrayOf(150, 0, 350, 0), FilmSound.toStereo(pcm(100, 0, 200, 0, 300, 0, 400, 0), 2, 2))
        for (channels in 1..8) assertEquals(2, FilmSound.toStereo(pcm(*IntArray(channels)), channels, 1).size)
    }

    @Test fun picturesAreDecodedInOrderAndNeverAfterTheyAreShown() {
        // I P B B P B B, 40 ms apart, the way x264 writes them.
        val shown = listOf(0L, 120, 40, 80, 240, 160, 200, 360, 280, 320).map { it * 1_000 }
        assertEquals(1, DecodeTimes.depthOf(shown))
        assertEquals(0, DecodeTimes.depthOf(listOf(1, 2, 3)))
        assertEquals("a pyramid of B pictures", 2, DecodeTimes.depthOf(listOf(0, 160, 80, 40, 120)))
        for (depth in 1..4) {
            val times = DecodeTimes(depth)
            repeat(2) {
                val decoded = shown.map(times::next)
                assertEquals(decoded.sorted().distinct(), decoded)
                assertTrue(decoded.zip(shown).all { (d, s) -> d <= s })
                times.reset()
            }
        }
    }

    @Test fun soundStaysInStepWithTheFilm() {
        val c = SoundClock(48_000)
        assertFalse(c.running)
        assertEquals(0, c.place(1_000_000, 480))
        assertEquals("rounding", 0, c.place(1_010_100, 480))
        assertEquals(1_020_000L, c.timeOf(960))
        assertEquals("a tenth of a second is missing", 4_800, c.place(1_120_000, 480))
        assertEquals(0, c.place(1_130_000, 480))
        assertEquals("the file says it all twice: only what is new", -480, c.place(1_040_000, 480))
        c.reset()
        assertEquals(0, c.place(9_000_000, 480))
        assertEquals(9_000_000L, c.timeOf(0))
    }

    private val hindi = StreamSound("hi", "Hindi", false)
    private val english = StreamSound("eng", "English", true)
    private val comments = StreamSound("en", "Director", false)
    private val hd = StreamQuality(1080u, 5_000_000u)
    private val sd = StreamQuality(480u, 900_000u)

    @Test fun aWebVideosChoicesReadWell() {
        val c = StreamChoices(listOf(english, hindi, comments), listOf(hd, sd))
        assertTrue(StreamWish.offered(c))
        assertFalse(StreamWish.offered(StreamChoices(listOf(english), listOf(hd))))
        assertFalse(StreamWish.offered(null))
        assertEquals("Hindi", StreamWish.label(hindi))
        assertEquals("English · Director", StreamWish.label(comments))
        assertEquals("1.5 Mbit/s", StreamWish.label(StreamQuality(null, 1_500_000u)))
        assertEquals("English · Automatic quality", StreamWish.summary(c, StreamWish()))
        assertEquals("Hindi · 480p", StreamWish.summary(c, StreamWish("hin", 900_000u)))
        assertEquals("a language it hasn't", "English · Automatic quality", StreamWish.summary(c, StreamWish("ta")))
        assertEquals("1080p", StreamWish.summary(StreamChoices(emptyList(), listOf(hd, sd)), StreamWish(null, 5_000_000u)))
        assertEquals("English", StreamWish.soundOf(english))
        assertEquals("hi", StreamWish.soundOf(hindi.copy(name = "")))
    }

    @Test fun languageCodesOfAllKindsMeet() {
        assertTrue(TrackOptions.sameLanguage("hin", "hi"))
        assertTrue(TrackOptions.sameLanguage("en-GB", "eng"))
        assertTrue(TrackOptions.sameLanguage("pt_BR", "pt"))
        assertFalse(TrackOptions.sameLanguage("hi", "ta"))
        assertFalse(TrackOptions.sameLanguage(null, null))
        assertFalse(TrackOptions.sameLanguage("und", "und"))
    }
}
