package com.zinccast.app

import com.zinccast.app.player.AbLoop
import com.zinccast.app.player.AspectMode
import com.zinccast.app.player.DecoderChoice
import com.zinccast.app.player.PipPolicy
import com.zinccast.app.player.SidecarMatch
import com.zinccast.app.player.SleepTimer
import com.zinccast.app.player.SpeedSteps
import com.zinccast.app.player.SubtitleStyle
import com.zinccast.app.player.VideoFrameMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage B player logic (Batch 3): pure rules behind PiP, speed, aspect/zoom, A-B, sleep, style, sidecars, decoders. */
class PlayerStageBTest {

    // ---- speed 0.25–4.0×

    @Test fun speedClampsToRangeAndSnapsToFiveHundredths() {
        assertEquals(0.25f, SpeedSteps.clamp(0.1f), 0f)
        assertEquals(4.0f, SpeedSteps.clamp(9f), 0f)
        assertEquals(1.05f, SpeedSteps.clamp(1.04f), 0.0001f)
        assertEquals(1.0f, SpeedSteps.clamp(Float.NaN), 0f)
    }

    @Test fun speedStepsStopAtTheLimits() {
        assertEquals(1.05f, SpeedSteps.step(1.0f, up = true), 0.0001f)
        assertEquals(0.95f, SpeedSteps.step(1.0f, up = false), 0.0001f)
        assertEquals(4.0f, SpeedSteps.step(4.0f, up = true), 0f)
        assertEquals(0.25f, SpeedSteps.step(0.25f, up = false), 0f)
        // Many steps never drift off the 0.05 grid.
        var s = 0.25f
        repeat(75) { s = SpeedSteps.step(s, up = true) }
        assertEquals(4.0f, s, 0f)
    }

    @Test fun speedLabels() {
        assertEquals("1×", SpeedSteps.label(1f))
        assertEquals("1.5×", SpeedSteps.label(1.5f))
        assertEquals("1.25×", SpeedSteps.label(1.25f))
        assertEquals("0.25×", SpeedSteps.label(0.25f))
        assertEquals("4×", SpeedSteps.label(4f))
        assertTrue(SpeedSteps.CHIPS.first() == SpeedSteps.MIN && SpeedSteps.CHIPS.last() == SpeedSteps.MAX)
    }

    // ---- aspect and zoom

    @Test fun fitIsIdentityAndZoomMultiplies() {
        val fit = VideoFrameMath.scale(AspectMode.FIT, 1280, 720, 1280, 720)
        assertEquals(1f, fit.x, 0f); assertEquals(1f, fit.y, 0f)
        val zoomed = VideoFrameMath.scale(AspectMode.FIT, 1280, 720, 1280, 720, zoom = 1.5f)
        assertEquals(1.5f, zoomed.x, 0.0001f); assertEquals(1.5f, zoomed.y, 0.0001f)
        val capped = VideoFrameMath.scale(AspectMode.FIT, 1280, 720, 1280, 720, zoom = 5f)
        assertEquals(2f, capped.x, 0.0001f)
    }

    @Test fun fillCoversTheContainerUniformly() {
        // 16:9 video fitted into a portrait 720x1280 screen → frame 720x405.
        val s = VideoFrameMath.scale(AspectMode.FILL, 720, 405, 720, 1280)
        assertEquals(s.x, s.y, 0.0001f)
        assertTrue(405 * s.y >= 1280 - 0.5f && 720 * s.x >= 720 - 0.5f)
    }

    @Test fun stretchFillsBothAxes() {
        val s = VideoFrameMath.scale(AspectMode.STRETCH, 960, 720, 1280, 720)
        assertEquals(1280f / 960f, s.x, 0.0001f)
        assertEquals(1f, s.y, 0.0001f)
    }

    @Test fun forcedRatiosProduceThatShapeInsideTheContainer() {
        // A 4:3 video (frame 960x720) shown as 16:9 on a 1280x720 screen → 1280x720.
        val wide = VideoFrameMath.scale(AspectMode.RATIO_16_9, 960, 720, 1280, 720)
        assertEquals(16f / 9f, (960 * wide.x) / (720 * wide.y), 0.001f)
        assertTrue(960 * wide.x <= 1280.5f && 720 * wide.y <= 720.5f)
        // A 16:9 video shown as 4:3 on the same screen → 960x720.
        val narrow = VideoFrameMath.scale(AspectMode.RATIO_4_3, 1280, 720, 1280, 720)
        assertEquals(4f / 3f, (1280 * narrow.x) / (720 * narrow.y), 0.001f)
    }

    @Test fun unknownSizesOnlyApplyZoom() {
        val s = VideoFrameMath.scale(AspectMode.STRETCH, 0, 0, 1280, 720, zoom = 1.2f)
        assertEquals(1.2f, s.x, 0.0001f); assertEquals(1.2f, s.y, 0.0001f)
    }

    @Test fun aspectLabels() {
        assertEquals("Fit", VideoFrameMath.label(AspectMode.FIT, 1f))
        assertEquals("Fill · 150 %", VideoFrameMath.label(AspectMode.FILL, 1.5f))
        assertEquals(AspectMode.FIT, AspectMode.fromName("bogus"))
        assertEquals(AspectMode.FILL, AspectMode.FIT.next())
        assertEquals(AspectMode.FIT, AspectMode.RATIO_4_3.next())
    }

    // ---- A-B repeat

    @Test fun abLoopMarksThenLoopsThenClears() {
        val ab = AbLoop()
        assertEquals(AbLoop.Mark.A_SET, ab.mark(10_000))
        assertFalse(ab.active)
        assertNull(ab.check(50_000))
        assertEquals(AbLoop.Mark.TOO_SHORT, ab.mark(10_500))
        assertEquals(AbLoop.Mark.LOOPING, ab.mark(20_000))
        assertTrue(ab.active)
        assertNull(ab.check(19_999))
        assertEquals(10_000L, ab.check(20_000))
        assertEquals(10_000L, ab.check(20_250))
        assertEquals(AbLoop.Mark.CLEARED, ab.mark(30_000))
        assertNull(ab.a); assertNull(ab.b)
    }

    @Test fun abTickIsWellInsideThe300msTarget() {
        assertTrue(AbLoop.TICK_MS <= 150)
    }

    // ---- sleep timer

    @Test fun abTickCoversTheSameMediaTimeAtEverySpeed() {
        for (speed in SpeedSteps.CHIPS) {
            val overshootMs = AbLoop.tickMs(speed) * speed
            assertTrue("$speed×: B may be passed by $overshootMs ms", overshootMs <= 300f)
            assertTrue(AbLoop.tickMs(speed) in 25L..100L)
        }
        assertEquals(100L, AbLoop.tickMs(Float.NaN))
    }

    @Test fun abLoopRestartsWhenTheItemEndsInsideIt() {
        val loop = AbLoop()
        assertNull(loop.restartAtEnd())
        loop.mark(5_000L)
        assertNull("only A is set", loop.restartAtEnd())
        loop.mark(9_990L)
        assertEquals(5_000L, loop.restartAtEnd())
        loop.clear()
        assertNull(loop.restartAtEnd())
    }

    @Test fun sleepTimerCountsDownAndExpires() {
        val t = SleepTimer()
        assertEquals("Off", t.status(0))
        t.set(SleepTimer.Choice.Minutes(15), nowMs = 1_000)
        assertEquals(15 * 60_000L, t.remainingMs(1_000))
        assertEquals("15 min left", t.status(1_000))
        assertEquals("1 min left", t.status(1_000 + 14 * 60_000L + 30_000))
        assertFalse(t.expired(1_000 + 15 * 60_000L - 1))
        assertTrue(t.expired(1_000 + 15 * 60_000L))
        t.set(SleepTimer.Choice.EndOfItem, 0)
        assertNull(t.remainingMs(0)); assertFalse(t.expired(Long.MAX_VALUE))
        assertEquals("End of video", t.status(0))
        t.cancel()
        assertEquals(SleepTimer.Choice.Off, t.choice)
    }

    // ---- subtitle style

    @Test fun subtitleStyleRoundTripsAndSurvivesDamage() {
        val s = SubtitleStyle(SubtitleStyle.Size.LARGE, SubtitleStyle.TextColor.YELLOW, SubtitleStyle.Background.SOLID)
        assertEquals(s, SubtitleStyle.decode(s.encode()))
        assertEquals(SubtitleStyle(), SubtitleStyle.decode(null))
        assertEquals(SubtitleStyle(), SubtitleStyle.decode("garbage"))
        assertEquals(SubtitleStyle.Size.SMALL, SubtitleStyle.decode("SMALL,PINK").size)
        assertEquals(SubtitleStyle.TextColor.WHITE, SubtitleStyle.decode("SMALL,PINK").color)
    }

    // ---- sidecar subtitles

    @Test fun sidecarMatchesExactThenTaggedNames() {
        val files = listOf(
            "Movie.2019.mkv", "Movie.2019.en.srt", "Movie.2019.srt", "Movie.2019_fr.ass", "Movie.2019 - English.vtt",
            "Movie.2019.nfo", "Movie.20190.srt", "Other.srt", "movie.2019.SRT", "Movie.2019.en.srt.txt",
        )
        val m = SidecarMatch.match("Movie.2019.mkv", files)
        // Exact-name files come first (stable order for names equal apart from case).
        assertEquals(listOf("Movie.2019.srt", "movie.2019.SRT"), m.take(2))
        assertTrue("Movie.2019.en.srt" in m && "Movie.2019_fr.ass" in m && "Movie.2019 - English.vtt" in m)
        assertFalse("Movie.20190.srt" in m) // a different film, not a tag
        assertFalse("Other.srt" in m || "Movie.2019.nfo" in m || "Movie.2019.en.srt.txt" in m || "Movie.2019.mkv" in m)
    }

    @Test fun sidecarIsBoundedAndIgnoresEmptyNames() {
        val many = (1..100).map { "Clip.$it.srt" }
        assertEquals(SidecarMatch.MAX_RESULTS, SidecarMatch.match("Clip.mp4", many).size)
        assertTrue(SidecarMatch.match("", listOf(".srt", "a.srt")).isEmpty())
        assertEquals("Movie", SidecarMatch.baseName("Movie.mp4"))
        assertEquals("noext", SidecarMatch.baseName("noext"))
    }

    // ---- decoder choice

    @Test fun decoderChoiceOnlyReordersInstalledDecoders() {
        val installed = listOf("c2.hw.avc", "c2.android.avc", "OMX.google.h264")
        val id: (String) -> String = { it }
        assertEquals(installed, DecoderChoice.order(installed, id, null, emptySet()))
        assertEquals(listOf("c2.android.avc", "c2.hw.avc", "OMX.google.h264"), DecoderChoice.order(installed, id, "c2.android.avc", emptySet()))
        // A name the phone doesn't have changes nothing.
        assertEquals(installed, DecoderChoice.order(installed, id, "evil.decoder", emptySet()))
        // Excluded (failed) decoders stay out, even if preferred.
        assertEquals(listOf("c2.hw.avc", "OMX.google.h264"), DecoderChoice.order(installed, id, "c2.android.avc", setOf("c2.android.avc")))
    }

    // ---- picture-in-picture

    @Test fun pipAspectIsClampedToAndroidLimits() {
        assertEquals(16 to 9, PipPolicy.aspect(1920, 1080))
        assertEquals(9 to 16, PipPolicy.aspect(720, 1280))
        assertEquals(239 to 100, PipPolicy.aspect(4000, 1000))
        assertEquals(100 to 239, PipPolicy.aspect(1000, 4000))
        assertNull(PipPolicy.aspect(0, 1080))
        // Anamorphic: 720x576 with 64:45 pixels displays as 1024:576 = 16:9.
        assertEquals(16 to 9, PipPolicy.aspect(720, 576, 64f / 45f))
        val (n, d) = PipPolicy.aspect(1919, 1079)!!
        assertTrue(n <= 10_000 && d <= 10_000)
    }

    @Test fun pipForwardNeverPassesTheEnd() {
        assertEquals(20_000L, PipPolicy.forwardTarget(10_000, 60_000))
        assertEquals(60_000L, PipPolicy.forwardTarget(55_000, 60_000))
        assertEquals(15_000L, PipPolicy.forwardTarget(5_000, -1))
    }

    @Test
    fun bufferingRing_onlyWhileMediaMeantToPlayIsReallyLoading() {
        for (engine in listOf(true, false)) for (opening in listOf(true, false)) for (play in listOf(true, false)) for (failed in listOf(true, false)) {
            assertEquals(
                "engine=$engine opening=$opening play=$play failed=$failed",
                play && !failed && (engine || opening),
                com.zinccast.app.player.BufferingIndicator.visible(engine, opening, play, failed),
            )
        }
    }
}
