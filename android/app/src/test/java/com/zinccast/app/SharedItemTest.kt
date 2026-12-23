package com.zinccast.app

import com.zinccast.app.core.SharedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SharedItemTest {
    @Test fun theLinkIsFoundInWhatAppsShare() {
        for ((text, link) in listOf(
            "https://site.example/watch?v=1" to "https://site.example/watch?v=1",
            "A film\nhttps://site.example/film.mp4" to "https://site.example/film.mp4",
            "Look (https://site.example/a), it's good" to "https://site.example/a",
            "https://site.example/Film_(2020)." to "https://site.example/Film_(2020)",
            "http:// https://site.example/b" to "https://site.example/b",
            "just words" to null, "ftp://site.example/a" to null, "" to null, null to null,
        )) assertEquals(text, link, SharedItem.link(text))
    }

    @Test fun onlyOtherAppsFilesAreOpened() {
        val own = "com.zinccast.app"
        assertTrue(SharedItem.acceptsFile("content", "media", own))
        assertTrue(SharedItem.acceptsFile("content", "0@media", own))
        assertFalse(SharedItem.acceptsFile("file", "", own))
        assertFalse(SharedItem.acceptsFile("content", null, own))
        assertFalse(SharedItem.acceptsFile("content", own, own))
        assertFalse(SharedItem.acceptsFile("content", "$own.files", own))
        assertFalse(SharedItem.acceptsFile("content", "0@$own.files", own))
    }

    /** Any app can share something: that must only ever open something to choose from (DL-20). */
    @Test fun aShareNeverCastsByItself() {
        val source = File("src/main/java/com/zinccast/app/MainActivity.kt").readText()
        val body = source.substringAfter("private fun openShared(").substringBefore("\n    }\n")
        assertTrue(body.contains("CastIntents.accepts("))
        for (call in Regex("(castMedia|executeCast|playOnPhone)\\(").findAll(body)) {
            val line = body.substring(0, call.range.first).substringAfterLast('\n')
            assertTrue("only behind a button: $line", Regex("on(Cast|Phone) = \\{").containsMatchIn(line))
        }
    }
}
