package com.zinccast.app

import com.zinccast.app.core.TrackGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TrackGroupsTest {
    private fun shown(items: List<String>, on: String?, vararg spoken: String) =
        TrackGroups.arrange(items, { it }, { it == on }, spoken.toSet())

    @Test fun aFewStayOnePlainListInTheFilmsOrder() {
        val few = listOf("Japanese", "English", "Hindi", "Tamil")
        assertEquals(few, shown(few, "Hindi", "English").all)
        assertTrue(shown(few, "Hindi", "English").isPlain)
    }

    @Test fun ofManyTheOneInUseAndThePhonesLanguagesComeFirst() {
        val many = listOf("Arabic", "Spanish", "English", "English, hard of hearing", "French", "Malayalam", "German", "Hindi", "Chinese (Simplified)", "English · Signs")
        val s = shown(many, "French", "english", "Malayalam")
        assertEquals(listOf("French", "English", "English, hard of hearing", "Malayalam", "English · Signs"), s.yours)
        assertEquals(listOf("Arabic", "Chinese (Simplified)", "English", "English, hard of hearing", "English · Signs", "French", "German", "Hindi", "Malayalam", "Spanish"), s.all)
        assertEquals(many.size, s.all.size)
    }

    @Test fun aLanguageIsFoundWithoutItsAccents() {
        assertEquals(listOf("Français, forcé"), TrackGroups.find(listOf("Français, forcé", "German"), "force franc") { it })
        assertTrue("English" in TrackGroups.spoken(listOf(Locale.forLanguageTag("en-IN"))))
        assertTrue("Malayalam" in TrackGroups.spoken(listOf(Locale.forLanguageTag("ml-IN"))))
    }
}
