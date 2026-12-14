package com.zinccast.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.zinccast.app.player.SubtitleOffset
import com.zinccast.app.player.TrackOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

@OptIn(UnstableApi::class)
class TrackOptionsTest {

    private lateinit var previousLocale: Locale

    @Before
    fun setUpLocale() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun audioOptionsCarryLanguageCodecChannelsSupportAndIndices() {
        val aacStereo = Format.Builder()
            .setLanguage("en")
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setAverageBitrate(192_000)
            .build()
        val ac3Surround = Format.Builder()
            .setLanguage("es")
            .setLabel("Director")
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setChannelCount(6)
            .build()
        val eac3Surround = Format.Builder()
            .setLanguage("fr")
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
            .setChannelCount(6)
            .build()
        val dts71 = Format.Builder()
            .setLanguage("de")
            .setSampleMimeType(MimeTypes.AUDIO_DTS)
            .setChannelCount(8)
            .build()

        // One format per group, as containers expose differently-languaged tracks (Media3 logs an
        // error, which needs real android.util.Log, when languages are mixed within one group).
        fun group(f: Format, support: Int, selected: Boolean) =
            Tracks.Group(TrackGroup(f), false, intArrayOf(support), booleanArrayOf(selected))
        val options = TrackOptions.audio(
            Tracks(
                listOf(
                    group(aacStereo, C.FORMAT_HANDLED, true),
                    group(ac3Surround, C.FORMAT_UNSUPPORTED_SUBTYPE, false),
                    group(eac3Surround, C.FORMAT_HANDLED, false),
                    group(dts71, C.FORMAT_UNSUPPORTED_SUBTYPE, false),
                ),
            ),
        )
        assertEquals(4, options.size)

        assertEquals(0, options[0].groupIndex)
        assertEquals(0, options[0].trackIndex)
        assertEquals("English", options[0].title)
        assertTrue(options[0].detail.contains("AAC"))
        assertTrue(options[0].detail.contains("Stereo"))
        assertTrue(options[0].supported)
        assertTrue(options[0].selected)

        assertEquals(1, options[1].groupIndex)
        assertEquals(0, options[1].trackIndex)
        assertEquals("Spanish · Director", options[1].title)
        assertTrue(options[1].detail.contains("AC-3"))
        assertTrue(options[1].detail.contains("5.1"))
        assertTrue(options[1].detail.contains("Not supported on this phone"))
        assertFalse(options[1].supported)
        assertFalse(options[1].selected)

        assertEquals(2, options[2].groupIndex)
        assertEquals(0, options[2].trackIndex)
        assertTrue(options[2].detail.contains("E-AC-3"))
        assertTrue(options[2].detail.contains("5.1"))
        assertTrue(options[2].supported)

        assertEquals(3, options[3].groupIndex)
        assertEquals(0, options[3].trackIndex)
        assertTrue(options[3].detail.contains("DTS"))
        assertTrue(options[3].detail.contains("7.1"))
        assertTrue(options[3].detail.contains("Not supported on this phone"))
        assertFalse(options[3].supported)
    }

    @Test
    fun textOptionsRecogniseImportedIdsEmbeddedFormatsAndForcedFlag() {
        val importedSrt = Format.Builder()
            .setId("1:zinc-sub:0123456789abcdef")
            .setLanguage("en")
            .setLabel("movie.en.srt")
            .setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
            .build()
        val embeddedAssForced = Format.Builder()
            .setLanguage("ja")
            .setSampleMimeType("application/x-media3-cues")
            .setCodecs(MimeTypes.TEXT_SSA)
            .setSelectionFlags(C.SELECTION_FLAG_FORCED)
            .build()
        val embeddedPgs = Format.Builder()
            .setLanguage("en")
            .setSampleMimeType(MimeTypes.APPLICATION_PGS)
            .build()

        fun group(f: Format, selected: Boolean) =
            Tracks.Group(TrackGroup(f), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))
        val options = TrackOptions.text(
            Tracks(listOf(group(importedSrt, true), group(embeddedAssForced, false), group(embeddedPgs, false))),
        )
        assertEquals(3, options.size)

        assertEquals("0123456789abcdef", options[0].importedId)
        assertEquals("movie.en.srt", options[0].title)
        assertEquals("SRT", options[0].detail)
        assertTrue(options[0].selected)

        assertNull(options[1].importedId)
        assertEquals("Japanese", options[1].title)
        assertTrue(options[1].detail.contains("ASS/SSA"))
        assertTrue(options[1].detail.contains("Forced"))

        assertNull(options[2].importedId)
        assertEquals("PGS", options[2].detail)
    }

    @Test
    fun labelHelpersHandleUnknownValues() {
        assertEquals("Unknown language", TrackOptions.languageLabel(null))
        assertEquals("Unknown language", TrackOptions.languageLabel("und"))
        assertNull(TrackOptions.channelLabel(0))
        assertNull(TrackOptions.codecLabel("audio/unknown"))
    }

    @Test
    fun mediaInfoRowsReportHdrResolutionContainerDecoderAndNoUrls() {
        val video = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(1920)
            .setHeight(1080)
            .setFrameRate(24f)
            .setAverageBitrate(8_000_000)
            .setColorInfo(ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build())
            .build()
        val audio = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build()

        val rows = TrackOptions.mediaInfoRows(
            video = video,
            audio = audio,
            containerMime = MimeTypes.VIDEO_MATROSKA,
            videoDecoder = "c2.qti.hevc.decoder",
            audioDecoder = "c2.android.aac.decoder",
            hardware = true,
        )

        val map = rows.toMap()
        assertEquals("Matroska", map["Container"])
        assertEquals("1920 × 1080", map["Resolution"])
        assertEquals("HDR10 (PQ)", map["HDR"])
        assertEquals("c2.qti.hevc.decoder (hardware)", map["Video decoder"])
        assertTrue(rows.none { (k, v) -> k.contains("http", ignoreCase = true) || v.contains("http", ignoreCase = true) })
    }

    @Test
    fun subtitleOffsetClampsResetsAndConvertsToMicroseconds() {
        val offset = SubtitleOffset()
        assertEquals(0L, offset.ms)
        assertEquals(0L, offset.offsetUs)

        offset.ms = 1_500L
        assertEquals(1_500L, offset.ms)
        assertEquals(1_500_000L, offset.offsetUs)

        offset.ms = 45_000L
        assertEquals(30_000L, offset.ms)
        assertEquals(30_000_000L, offset.offsetUs)

        offset.ms = -45_000L
        assertEquals(-30_000L, offset.ms)
        assertEquals(-30_000_000L, offset.offsetUs)

        offset.reset()
        assertEquals(0L, offset.ms)
        assertEquals(0L, offset.offsetUs)
    }
}
