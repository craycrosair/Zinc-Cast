package com.zinccast.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.PlayerSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Another app opens a video with Zinc Cast. The other app is the test package itself, which has its own
 * user id and hands out its files like a chat app does (com.zinccast.sender): Zinc Cast can read them only
 * with the permission that comes with the open.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class OpenFromOtherAppTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val app = ctx.applicationContext as Application
    private val settings = PlayerSettings(ctx)
    private val sender = "${instr.context.packageName}/com.zinccast.sender.SenderActivity"

    /** Activities of Zinc Cast that exist, and the one in front (null = another app is). */
    private val alive = CopyOnWriteArrayList<Activity>()
    @Volatile private var front: Activity? = null
    private val watcher = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, s: Bundle?) { alive += a }
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityResumed(a: Activity) { front = a }
        override fun onActivityPaused(a: Activity) { if (front === a) front = null }
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, s: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) { alive -= a }
    }

    @Before fun setUp() {
        settings.backgroundAudio = false
        settings.pipOnHome = false
        // The same few videos are opened again and again: none of them was watched before.
        com.zinccast.app.player.PlaybackMemory.shared(ctx).apply { load(); clear() }
        app.registerActivityLifecycleCallbacks(watcher)
    }

    @After fun tearDown() {
        settings.backgroundAudio = false
        settings.pipOnHome = true
        instr.runOnMainSync { alive.forEach { it.finishAndRemoveTask() } }
        waitFor("everything to close") { alive.isEmpty() }
        app.unregisterActivityLifecycleCallbacks(watcher)
        shell("cmd statusbar collapse")
        shell("input keyevent KEYCODE_HOME")
        homeIsThere()
    }

    /**
     * Home arrives a moment after the key. Late, it covers the other app before that has opened its
     * video, and Android lets no covered app open anything.
     */
    private fun homeIsThere() {
        waitFor("the home screen") { shell("dumpsys activity activities").lines().any { "ResumedActivity" in it && "auncher" in it } }
        Thread.sleep(500)
    }

    // ------------------------------------------------------------------ when Zinc Cast is offered

    @Test fun offeredForVideosAndNotForOtherThings() {
        val files = "content://org.telegram.messenger.provider/media/Android/data/org.telegram.messenger/files/Telegram"
        fun offered(uri: String, type: String?): Boolean {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), type)
            return ctx.packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo.packageName == ctx.packageName && it.activityInfo.name == OpenVideoActivity::class.java.name }
        }
        for ((uri, type) in listOf(
            "$files/Telegram Video/4_5931.mp4" to "video/mp4",
            "content://com.whatsapp.provider.media/item/123" to "video/mp4",
            "content://media/external/video/media/12" to "video/*",
            "content://a/b" to "video/x-matroska",
            "content://a/b" to "application/x-matroska",
            "$files/Telegram Documents/Film.2021.1080p.x264.mkv" to "application/octet-stream",
            "$files/Telegram Documents/film.mp4" to "text/plain",
            "https://site.example/live" to "video/*",
            "http://192.168.1.5:8080/film" to "video/mp4",
            "https://site.example/live.m3u8" to "application/x-mpegURL",
            "https://site.example/live.m3u8" to "application/vnd.apple.mpegurl",
        )) assertTrue("offered for $uri $type", offered(uri, type))
        for ((uri, type) in listOf(
            "$files/Telegram Images/a.jpg" to "image/jpeg",
            "$files/Telegram Documents/report.pdf" to "application/pdf",
            "$files/Telegram Documents/data.bin" to "application/octet-stream",
            "$files/Telegram Documents/notes.txt" to "text/plain",
            "$files/Telegram Audio/song.mp3" to "audio/mpeg",
            "$files/film.mp4.zip" to "application/zip",
            "content://a/channels.m3u8" to "application/x-mpegURL",
            "https://site.example/" to null,
            "https://site.example/page" to "text/html",
            "https://site.example/watch?v=film.mp4" to null,
        )) assertFalse("not offered for $uri $type", offered(uri, type))
        // For the record: whether this Android lets a bare link reach a player at all.
        report("offered for a bare link to a video", "${offered("https://site.example/film.mp4", null)} on Android ${Build.VERSION.RELEASE}")
    }

    // ------------------------------------------------------------------ opening

    @Test fun aVideoPlaysAtOnceAndBackReturnsToTheOtherApp() {
        send("video/org.telegram.messenger/Telegram Video/Holiday film.mp4", "video/mp4")
        val a = playing()
        waitFor("the file's name on the screen") { "Holiday film.mp4" in texts(a) }
        assertTrue("Cast is there", on { named(a, "Cast to TV").isShown })
        assertTrue("no main screen was opened for it: $alive", alive.none { it is MainActivity })
        val length = on { player(a).duration }
        assertTrue("its length is known: $length", length in 119_000..121_000)
        on { player(a).seekTo(90_000) }
        waitFor("playing on from there") { on { player(a).run { isPlaying && currentPosition in 90_500..110_000 } } }
        back()
        waitFor("the other app in front") { senderInFront() }
        waitFor("the player to close") { alive.isEmpty() }
    }

    @Test fun aVagueTypeStillPlays() {
        send("vague/files/Film.2021.1080p.mkv", "application/octet-stream")
        playing()
    }

    @Test fun aTitleFromTheOtherAppIsShown() {
        send("video/files/4_5931.mp4", "video/mp4", "--es title Named-by-the-other-app")
        val a = playing()
        assertTrue("Named-by-the-other-app" in texts(a))
    }

    @Test fun theVideoStaysReadableWhenAndroidBuildsTheScreenAgain() {
        send("video/files/a.mp4", "video/mp4")
        val a = playing()
        on { player(a).seekTo(60_000) }
        waitFor("playing on from there") { on { player(a).run { isPlaying && currentPosition >= 60_500 } } }
        instr.runOnMainSync { a.recreate() }
        waitFor("the new screen") { front is PlayerActivity && front !== a }
        val b = playing()
        assertTrue("at the same place", on { player(b).currentPosition } >= 60_000)
        assertTrue("Cast is still there", on { named(b, "Cast to TV").isShown })
    }

    // ------------------------------------------------------------------ what can go wrong

    @Test fun withoutPermissionItSaysSo() = says("video/files/a.mp4", "isn't allowed to read this file", "--ez nogrant true")
    @Test fun aFileThatIsGoneSaysSo() = says("gone/files/a.mp4", "no longer on the phone")
    @Test fun aFileThatIsNoVideoSaysSo() = says("text/files/a.mp4", "isn't a video that the built-in player reads")

    private fun says(path: String, words: String, more: String = "") {
        send(path, "video/mp4", more)
        waitFor("the player") { front is PlayerActivity }
        val a = front as PlayerActivity
        waitFor("“$words”") { texts(a).any { words in it } }
        assertTrue("another app is offered", "Open in another app" in texts(a))
        back()
        waitFor("the other app in front") { senderInFront() }
    }

    /** Nothing to skip in: it must play from the start all the same. */
    @Test fun aStreamThroughAPipePlays() {
        send("pipe/files/a.mp4", "video/mp4")
        playing()
    }

    // ------------------------------------------------------------------ more than one video

    @Test fun aVideoThatStillSoundsInTheBackgroundIsReplaced() {
        settings.backgroundAudio = true
        replaced { front == null && soundsOn(it) }
    }

    @Test fun aVideoInTheSmallWindowIsReplaced() {
        settings.pipOnHome = true
        replaced { on { it.isInPictureInPictureMode && player(it).isPlaying } }
    }

    private fun replaced(stillPlays: (PlayerActivity) -> Boolean) {
        send("video/files/first.mp4", "video/mp4")
        val first = playing()
        shell("input keyevent KEYCODE_HOME")
        waitFor("it to play on") { stillPlays(first) }
        send("video/files/second.mp4", "video/mp4")
        waitFor("the second") { front is PlayerActivity && front !== first }
        val second = playing()
        waitFor("the first to end") { first !in alive }
        // The controls may have hidden again while the first one ended.
        waitFor("its name") { on { playerView(second).showController() }; "second.mp4" in texts(second) }
        back()
        waitFor("the other app in front") { senderInFront() }
    }

    /** File managers open "in a new task": Android would stack the second video on the first. */
    @Test fun openingInANewTaskLeavesNothingBehind() {
        send("video/files/first.mp4", "video/mp4", "--ez newtask true")
        val first = playing()
        shell("input keyevent KEYCODE_HOME")
        waitFor("home") { front == null }
        homeIsThere()
        send("video/files/second.mp4", "video/mp4", "--ez newtask true")
        waitFor("the second") { front is PlayerActivity && front !== first }
        playing()
        waitFor("the first to end") { first !in alive }
        back()
        waitFor("everything to close") { alive.isEmpty() }
    }

    @Test fun theSoundNotificationBringsTheVideoBack() {
        settings.backgroundAudio = true
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        send("video/files/Sounding.mp4", "video/mp4")
        val a = playing()
        waitFor("the file's name") { "Sounding.mp4" in texts(a) }
        shell("input keyevent KEYCODE_HOME")
        waitFor("only its sound") { front == null && soundsOn(a) }
        // A real touch on the real notification: Android lets no app come to the front by itself.
        var at: Rect? = null
        val seen = LinkedHashSet<String>()
        try {
            waitFor("the notification") {
                shell("cmd statusbar expand-notifications")
                Thread.sleep(2_000)
                at = inOtherWindows("Sounding.mp4", seen)
                at != null
            }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}; in all windows: $seen; ${shell("dumpsys notification --noredact").lines().filter { "android.title" in it || "NotificationRecord(" in it }}")
        }
        Thread.sleep(1_500) // the shade stops moving
        at = inOtherWindows("Sounding.mp4", seen) ?: at
        shell("input tap ${at!!.centerX()} ${at!!.centerY()}")
        waitFor("the same video again") { front === a }
        assertTrue("still playing", on { player(a).playWhenReady })
    }

    /**
     * DL-41. A phone that is busy at the moment of Home doesn't let go of the picture in time: Media3
     * then stops the player with a timeout. The sound goes on all the same.
     */
    @Test fun soundGoesOnWhenThePhoneIsSlowToLetGoOfThePicture() {
        settings.backgroundAudio = true
        send("video/files/Sounding.mp4", "video/mp4")
        val a = playing()
        var timeout: PlaybackException? = null
        val free = CountDownLatch(1)
        on {
            val p = (player(a) as ForwardingPlayer).wrappedPlayer as ExoPlayer
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { if (timeout == null) timeout = error; free.countDown() }
            })
            Handler(p.playbackLooper).post { free.await(30, TimeUnit.SECONDS) }
        }
        shell("input keyevent KEYCODE_HOME")
        waitFor("the player to run into it") { timeout != null }
        assertEquals("${timeout?.cause}", PlaybackException.ERROR_CODE_TIMEOUT, timeout!!.errorCode)
        try { waitFor("only its sound") { front == null && soundsOn(a) } } catch (e: AssertionError) {
            throw AssertionError(on { player(a).let { "${e.message}; state=${it.playbackState} wants=${it.playWhenReady} suppressed=${it.playbackSuppressionReason} at=${it.currentPosition} error=${it.playerError?.errorCodeName}" } } +
                "; " + shell("logcat -d -v time -s ZincPlayback MediaFocusControl ZincVideoSession ExoPlayerImpl").lines().takeLast(25))
        }
        val at = on { player(a).currentPosition }
        Thread.sleep(3_000)
        assertTrue("it plays on", soundsOn(a) && on { player(a).currentPosition } > at + 1_500)
    }

    // ------------------------------------------------------------------ to the TV

    /**
     * Cast in the player: the main screen starts in its own task, asks for a TV, casts nothing by itself,
     * and can still read the file after the player and its permission have gone.
     */
    @Test fun castAsksForATvAndKeepsThePermission() {
        val uri = send("video/files/For the TV.mp4", "video/mp4")
        val a = playing()
        waitFor("the file's name") { "For the TV.mp4" in texts(a) }
        val theirTask = a.taskId
        on { named(a, "Cast to TV").performClick() }
        waitFor("the main screen", 60_000) { front is MainActivity }
        assertNotEquals("its own task", theirTask, front!!.taskId)
        waitFor("the player to close") { a !in alive }
        waitFor("the list of TVs", 60_000) { onScreen("Cast to a TV") }
        val read = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().size }
        assertTrue("$read bytes", read > 20_000)
        // Only once: a screen that Android builds again asks nothing.
        val main = front!!
        instr.runOnMainSync { main.recreate() }
        waitFor("the new screen") { front is MainActivity && front !== main }
        Thread.sleep(3_000)
        assertFalse("asked again", onScreen("Cast to a TV"))
    }

    /** DL-20: the same intent from another app, without the secret of this process. */
    @Test fun anotherAppCannotCast() {
        shell("am start -n ${ctx.packageName}/com.zinccast.app.MainActivity -a ${PlayerActivity.ACTION_CAST} " +
            "--es ${PlayerActivity.EXTRA_CAST_URL} https://site.example/a.mp4")
        waitFor("the main screen", 60_000) { front is MainActivity }
        Thread.sleep(12_000) // past the loading animation
        assertFalse(onScreen("Cast to a TV"))
    }

    // ------------------------------------------------------------------ driving

    /** The other app opens its file at [path]; returns the file's address. */
    private fun send(path: String, type: String, more: String = ""): Uri {
        val uri = Uri.parse("content://com.zinccast.sender.files/" + Uri.encode(path, "/"))
        // An action of its own each time: Android only brings the task back for the same intent again.
        started = shell("am start -a open.${SystemClock.elapsedRealtime()} -n $sender --es uri $uri --es type $type --es to ${ctx.packageName} $more")
        return uri
    }

    /** The player in front, once its pictures move. */
    private fun playing(): PlayerActivity {
        waitFor("the player") { front is PlayerActivity }
        val a = front as PlayerActivity
        waitFor("moving pictures") {
            texts(a).firstOrNull { "Try" in it && "app" in it && it.length > 30 }?.let { throw AssertionError("it says: $it") }
            on { playerView(a).player?.let { it.isPlaying && it.videoSize.width > 0 && it.currentPosition >= 300 } == true }
        }
        return a
    }

    private var started = ""

    /** Where [text] is on the screen, whichever app shows it. */
    private fun inOtherWindows(text: String, seen: MutableSet<String>): Rect? {
        val ui = instr.uiAutomation
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        var found: Rect? = null
        fun walk(n: AccessibilityNodeInfo) {
            n.text?.let { seen += it.toString() }
            if (found == null && n.text?.toString() == text && n.isVisibleToUser) found = Rect().also(n::getBoundsInScreen)
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        ui.windows.forEach { w -> w.root?.let(::walk) }
        return found
    }

    private fun back() { shell("input keyevent KEYCODE_BACK") }

    private fun senderInFront() = shell("dumpsys activity activities").lines()
        .any { "ResumedActivity" in it && "SenderActivity" in it }

    /** Fails at once, with the app's log behind it, if the player was given up (DL-41). */
    private fun soundsOn(a: PlayerActivity) = on {
        val p = playerView(a).player ?: throw AssertionError("the player was given up instead of playing on in the background")
        p.isPlaying
    }
    private fun player(a: PlayerActivity): Player = playerView(a).player!!
    private fun playerView(a: Activity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
    private fun named(a: Activity, what: String) = all(a.window.decorView).first { it.contentDescription == what }
    private fun texts(a: Activity): List<String> = on { all(a.window.decorView).filter { it is TextView && it.isShown }.map { (it as TextView).text.toString() } }
    private fun onScreen(text: String) = on {
        WindowInspector.getGlobalWindowViews().any { w -> all(w).any { it is TextView && it.isShown && it.text.toString() == text } }
    }
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun <T> on(f: () -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    /** No quotes: Android splits the command at every space. */
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(100) }
        val system = shell("dumpsys activity activities").lines().filter { "ResumedActivity" in it } +
            shell("dumpsys window").lines().filter { "mCurrentFocus" in it || "mFocusedApp" in it } +
            shell("logcat -d -v time -s SenderActivity:I").lines().takeLast(12)
        throw AssertionError("timed out waiting for $what on Android ${Build.VERSION.RELEASE}; in front: $front, alive: $alive, " +
            "the other app: ${started.trim()}, the system: ${system.map { it.trim() }}, " +
            "on the screen: ${(front ?: alive.lastOrNull())?.let { runCatching { texts(it) }.getOrNull() }}")
    }

    private fun report(key: String, text: String) = instr.sendStatus(1, Bundle().apply { putString(key, text) })
}
