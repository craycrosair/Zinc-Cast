package com.zinccast.app

import com.zinccast.app.core.OpenedVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Open with" of other apps. What Android does with the manifest is in OpenFromOtherAppTest, on an emulator. */
class OpenedVideoTest {
    private val own = "com.zinccast.app"
    private val manifest = File("src/main/AndroidManifest.xml").readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    @Test fun onlyOtherAppsFilesAndWebLinksAreOpened() {
        fun refusal(url: String?, authority: String? = null) = OpenedVideo.refusal(url, authority, own)
        assertNull(refusal("content://org.example.files/a.mp4", "org.example.files"))
        assertNull(refusal("https://site.example/a.mp4"))
        assertNull(refusal("http://127.0.0.1:8080/stream?id=1")) // file managers stream their network files like this
        for ((url, authority) in listOf(
            null to null, "" to null, "/data/data/$own/files/x" to null, "file:///data/data/$own/files/x" to "",
            "content://$own.files/x" to "$own.files", "content://0@$own.files/x" to "0@$own.files",
            "javascript:alert(1)" to null, "rtsp://site.example/a" to "site.example", "http://" to "",
        )) assertNotNull("$url", refusal(url, authority))
        assertTrue(refusal("https://www.youtube.com/watch?v=1")!!.contains("YouTube"))
    }

    @Test fun titles() {
        assertEquals("A film", OpenedVideo.title("content://a/b", " A\n film\u0000 "))
        assertNull(OpenedVideo.title("content://a/b", " \n "))
        assertNull(OpenedVideo.title("content://a/b.mp4", null))
        assertEquals("Big film", OpenedVideo.title("https://site.example/Big_film.mp4?token=secret", null))
        assertEquals(200, OpenedVideo.title("content://a/b", "x".repeat(5_000))!!.length)
    }

    @Test fun onlyTypesWorthKnowingReachThePlayer() {
        assertEquals("video/mp4", OpenedVideo.type("content://a/b", "video/mp4"))
        assertNull(OpenedVideo.type("content://a/b", "video/*"))
        assertNull("an HLS stream that its app calls mp4", OpenedVideo.type("https://site.example/live", "video/mp4"))
        assertEquals("application/x-mpegURL", OpenedVideo.type("https://site.example/live", "application/x-mpegURL"))
        assertEquals("application/dash+xml", OpenedVideo.type("https://site.example/live", "application/dash+xml"))
        assertNull(OpenedVideo.type("https://site.example/live", null))
    }

    /** DL-20: other apps reach the player only through OpenVideoActivity, and nothing there casts. */
    @Test fun openingNeverCastsAndThePlayerStaysClosed() {
        fun activity(name: String) = Regex("<activity\\b[^>]*android:name=\"\\Q$name\\E\"[^>]*>").find(manifest)!!.value
        assertTrue(activity(".player.PlayerActivity").contains("android:exported=\"false\""))
        // Without an affinity a video opened "in a new task" can't land on Zinc Cast's own main screen.
        assertTrue(activity(".OpenVideoActivity").contains("android:taskAffinity=\"\""))
        val source = File("src/main/java/com/zinccast/app/OpenVideoActivity.kt").readText()
        assertFalse(Regex("ACTION_CAST|CastIntents|MainActivity::").containsMatchIn(source))
        val start = File("src/main/java/com/zinccast/app/player/PlayerActivity.kt").readText()
            .substringAfter("fun startFromOtherApp(").substringBefore("\n        }\n")
        assertFalse(start.contains("ACTION_CAST"))
    }
}
