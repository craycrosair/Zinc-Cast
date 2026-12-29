package com.zinccast.app

import com.zinccast.app.core.TvNames
import org.junit.Assert.assertEquals
import org.junit.Test

class TvNamesTest {
    @Test fun modelNumbersAndBracketsGoWhatPeopleSayStays() {
        mapOf(
            "[LG] webOS TV NANO79TND" to "LG webOS TV",
            "[TV] Samsung 7 Series (55)" to "TV Samsung 7 Series",
            "Living Room TV" to "Living Room TV",
            "Bedroom" to "Bedroom",
            "BRAVIA KD-55XF9005" to "BRAVIA KD-55XF9005",
            "UE55MU6179" to "UE55MU6179",
            "Kodi (192.168.1.5)" to "Kodi",
            "Aswin's TV 2" to "Aswin's TV 2",
            "[LG]" to "LG",
            " " to "",
        ).forEach { (full, short) -> assertEquals(short, TvNames.short(full)) }
    }
}
