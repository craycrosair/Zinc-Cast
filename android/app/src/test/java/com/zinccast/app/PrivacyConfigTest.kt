package com.zinccast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * WP-6 privacy guards (F-14, D-7). Gradle runs unit tests with the module dir as cwd.
 * Behaviour on a device (backup / device-to-device transfer) is verified separately under D-11.
 */
class PrivacyConfigTest {
    private val main = File("src/main")
    private val manifest by lazy {
        File(main, "AndroidManifest.xml").readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
    }
    private val domains = listOf(
        "root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref",
    )

    private fun section(xml: String, tag: String): String {
        val m = Regex("<$tag\\b[^>]*>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(xml)
        assertTrue("missing <$tag>", m != null)
        return m!!.groupValues[1]
    }

    @Test fun manifestDisablesBackupAndDeclaresExtractionRules() {
        val app = Regex("<application\\b[^>]*>", RegexOption.DOT_MATCHES_ALL).find(manifest)?.value
        assertTrue("missing <application> start tag", app != null)
        assertTrue(app!!.contains("android:allowBackup=\"false\""))
        assertTrue(app.contains("android:fullBackupContent=\"false\""))
        assertTrue(app.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }

    @Test fun extractionRulesExcludeEveryDomainFromBackupAndTransfer() {
        val xml = File(main, "res/xml/data_extraction_rules.xml").readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        assertTrue("no <include> allowed", !xml.contains("<include"))
        for (tag in listOf("cloud-backup", "device-transfer")) {
            val body = section(xml, tag)
            for (d in domains) {
                assertTrue("$tag must exclude $d", Regex("<exclude\\s+domain=\"$d\"\\s+path=\"\\.\"\\s*/>").containsMatchIn(body))
            }
        }
    }

    @Test fun mainActivityIsSingleTopSoOutsideStartsReuseIt() {
        // LDPlayer Round 1 F3: a standard MainActivity stacked a new instance for every start whose intent
        // differed from the task root (e.g. another app opening Zinc Cast), losing state after process death.
        val main = Regex("<activity\\b[^>]*android:name=\"\\.MainActivity\"[^>]*>", RegexOption.DOT_MATCHES_ALL).find(manifest)?.value
        assertTrue("MainActivity declaration", main != null)
        assertTrue("MainActivity must be singleTop", main!!.contains("android:launchMode=\"singleTop\""))
        val src = java.io.File("src/main/java/com/zinccast/app/media")
        for (f in listOf("LocalCastService.kt", "MediaNotificationManager.kt", "MusicService.kt")) {
            val t = java.io.File(src, f).readText()
            assertTrue("$f opens MainActivity with CLEAR_TOP", t.contains("FLAG_ACTIVITY_CLEAR_TOP"))
        }
        // An outside start with the player on top: the duplicate finishes itself before any setup.
        val mainSrc = java.io.File("src/main/java/com/zinccast/app/MainActivity.kt").readText()
        val onCreate = mainSrc.substringAfter("override fun onCreate(savedInstanceState: Bundle?) {")
        assertTrue(onCreate.substringBefore("WindowCompat").contains("if (isDuplicateInOwnTask(savedInstanceState))"))
        assertTrue(mainSrc.contains("if (duplicateInstance) return"))
    }

    @Test fun mediaPermissionsStayAsDecided() {
        // D-7 (videos) + D-12 (2026-11-26, owner): Music = READ_MEDIA_AUDIO; Photos = Photo Picker only, so never
        // READ_MEDIA_IMAGES or READ_MEDIA_VISUAL_USER_SELECTED. Any other media permission needs an owner decision.
        val perms = Regex("<uses-permission\\s+android:name=\"android\\.permission\\.([A-Z_]+)\"").findAll(manifest)
            .map { it.groupValues[1] }.filter { it.startsWith("READ_") }.toSet()
        assertEquals(setOf("READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO", "READ_EXTERNAL_STORAGE"), perms)
        assertFalse(manifest.contains("READ_MEDIA_IMAGES"))
        assertFalse(manifest.contains("READ_MEDIA_VISUAL_USER_SELECTED"))
        assertTrue(manifest.contains("android.permission.READ_EXTERNAL_STORAGE\" android:maxSdkVersion=\"32\""))
    }

    @Test fun mediaPermissionIsRequestedOnlyFromLibrary() {
        val activity = File(main, "java/com/zinccast/app/MainActivity.kt").readText()
        // The single launch site of the video permission prompt is inside library.onRequestPermission.
        assertEquals(1, Regex("askVideos\\.launch\\(").findAll(activity).count())
        assertTrue(activity.contains("library.onRequestPermission = {"))
        // The single launch site of the music permission prompt is the Music screen's user action (D-12).
        assertEquals(1, Regex("askMusic\\.launch\\(").findAll(activity).count())
        assertTrue(activity.contains("music.onRequestPermission = {"))
        assertTrue(activity.contains("library.onVideo"))
        val handler = activity.substringAfter("library.onRequestPermission = {").substringBefore("library.onVideo")
        assertTrue(handler.length < activity.length / 4)
        assertTrue(handler.contains("askVideos.launch("))
    }

    @Test fun notificationPermissionIsRequestedOnlyOnFirstCast() {
        val activity = File(main, "java/com/zinccast/app/MainActivity.kt").readText()
        assertEquals(1, Regex("askNotifications\\.launch\\(").findAll(activity).count())
        assertTrue(activity.contains("private fun askForNotificationsOnce() {"))
        val fn = activity.substringAfter("private fun askForNotificationsOnce() {").substringBefore("\n    private fun ")
        assertTrue(fn.contains("askNotifications.launch("))
        // Its only caller is executeCast (a user-initiated cast), never onCreate.
        val callers = Regex("askForNotificationsOnce\\(\\)").findAll(activity).count()
        assertEquals(2, callers) // declaration + one call
        val cast = activity.substringAfter("private fun executeCast(").substringBefore("\n    private fun ")
        assertTrue(cast.contains("askForNotificationsOnce()"))
    }
}
