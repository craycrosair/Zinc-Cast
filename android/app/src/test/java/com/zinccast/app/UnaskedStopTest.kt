package com.zinccast.app

import com.zinccast.app.media.UnaskedStop
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnaskedStopTest {
    @Test fun androidsControlsCannotStopWhatPlays() = assertTrue(UnaskedStop.ignores("com.android.systemui", playing = true))

    @Test fun puttingAwayPausedMediaStillStops() = assertFalse(UnaskedStop.ignores("com.android.systemui", playing = false))

    @Test fun headsetsCarsAndUnknownSendersAlwaysCount() {
        for (from in listOf("com.android.bluetooth", "com.google.android.projection.gearhead", null)) {
            assertFalse(UnaskedStop.ignores(from, playing = true))
            assertFalse(UnaskedStop.ignores(from, playing = false))
        }
    }
}
