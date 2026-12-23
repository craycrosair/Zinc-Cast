package com.zinccast.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.core.Detection
import com.zinccast.app.debug.DesignGalleryActivity
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Ad blocking in the real Browser with a real WebView and Brave's engine. The lists are put on the
 * phone before the app looks for them, and the pages are answered here, so no network is used.
 */
@RunWith(AndroidJUnit4::class)
class BrowserAdsTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val app = instr.targetContext.applicationContext as ZincApplication
    private lateinit var scenario: ActivityScenario<DesignGalleryActivity>
    private lateinit var browser: BrowserScreen
    /** Requests that reached the "web", that is, weren't refused. */
    private val served = CopyOnWriteArraySet<String>()
    @Volatile private var video: Detection? = null

    private val pages = mapOf(
        "/watch" to """
            <!doctype html><title>Watch</title><meta name="viewport" content="width=device-width">
            <div id="story" class="story">Story</div>
            <div id="plain-ad" class="ad-box">Advertisement</div>
            <div id="holder" class="ad-box"><video id="v" width="320" height="180" src="https://ads.example/film.mp4"></video></div>
            <script src="https://ads.example/ad.js"></script>
            <script src="/own.js"></script>
            <script>setTimeout(function(){var d=document.createElement('div');d.id='late-ad';d.className='late-ad';d.textContent='Later';document.body.appendChild(d)},300)</script>""",
        "/links" to """
            <!doctype html><title>Links</title><meta name="viewport" content="width=device-width">
            <a href="https://pop.example/win" target="_blank" style="position:fixed;inset:0;display:block">Play</a>""",
        "/win" to "<!doctype html><title>Window</title>Buy",
    )

    private inner class Web(private val app: WebViewClient) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            app.shouldInterceptRequest(view, request)?.let { return it }
            served += request.url.toString()
            val path = request.url.path.orEmpty()
            pages[path]?.let { return WebResourceResponse("text/html", "utf-8", it.byteInputStream()) }
            if (path.endsWith(".js")) return WebResourceResponse("text/javascript", "utf-8", "window.ran=(window.ran||'')+'$path'".byteInputStream())
            return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
        }
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = app.onPageStarted(view, url, favicon)
        override fun onPageFinished(view: WebView, url: String) = app.onPageFinished(view, url)
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = app.doUpdateVisitedHistory(view, url, isReload)
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = app.shouldOverrideUrlLoading(view, request)
    }

    @Before fun setUp() {
        if (!app.adBlock.isReady) {
            val dir = File(app.noBackupFilesDir, "adblock").apply { deleteRecursively(); mkdirs() }
            File(dir, "easylist.txt").writeText("||ads.example^\n||pop.example^\$popup\n##.ad-box\n##.late-ad\n")
            File(dir, "easyprivacy.txt").writeText("||track.example^\n")
            File(dir, "lists.properties").writeText("checkedAt=${System.currentTimeMillis()}\n")
        }
        app.prefs.blockAds = true
        app.prefs.sitesWithAds = emptySet()
        scenario = ActivityScenario.launch(DesignGalleryActivity::class.java)
        scenario.onActivity { a ->
            app.adBlock.ensure()
            browser = BrowserScreen(a)
            browser.onVideoFound = { video = it }
            browser.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) { if (child is WebView) child.webViewClient = Web(child.webViewClient) }
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            })
            a.setContentView(browser)
        }
        waitFor("the lists") { app.adBlock.isReady }
    }

    @After fun tearDown() {
        scenario.onActivity { browser.destroy() }
        scenario.close()
        app.prefs.blockAds = true
        app.prefs.sitesWithAds = emptySet()
    }

    @Test fun adsGoAndTheVideoStays() {
        open("/watch")
        waitFor("the page's own script") { js("window.ran") == "\"/own.js\"" }
        assertFalse("the ad's script was asked for", "https://ads.example/ad.js" in served)
        waitFor("the ad to be hidden") { shown("plain-ad") == "false" }
        waitFor("an ad added later to be hidden") { shown("late-ad") == "false" }
        assertEquals("the story", "true", shown("story"))
        // Its box has an ad's name and its file an ad server's: it is still a video.
        assertEquals("the video's box", "true", shown("holder"))
        assertTrue("the video was refused", "https://ads.example/film.mp4" in served)
        waitFor("the video to be offered") { video != null }
        assertTrue("$video", video.toString().contains("https://ads.example/film.mp4"))
    }

    @Test fun switchedOffNothingIsTouched() {
        app.prefs.blockAds = false
        assertUntouched()
    }

    @Test fun oneSiteCanKeepItsAds() {
        app.prefs.sitesWithAds = setOf("site.example")
        assertUntouched()
    }

    private fun assertUntouched() {
        open("/watch")
        waitFor("both scripts") { js("window.ran") == "\"/ad.js/own.js\"" }
        Thread.sleep(1_000)
        assertEquals("true", shown("plain-ad"))
        assertEquals("true", shown("late-ad"))
    }

    @Test fun aWindowOpenedForAnAdClosesAgain() {
        open("/links")
        waitFor("the page") { title() == "Links" }
        tap()
        waitFor("the word that a window was blocked") { texts().any { it == "Ad window blocked" } }
        waitFor("the page again") { title() == "Links" && main { browser.tabUrls.size } == 1 }
        assertFalse("https://pop.example/win" in served)

        app.prefs.blockAds = false
        tap()
        waitFor("the window") { title() == "Window" }
    }

    @Test fun theSwitchIsInSettings() {
        lateinit var settings: SettingsScreen
        scenario.onActivity { settings = SettingsScreen(it); it.setContentView(settings) }
        val row = main { walk(settings).first { v -> v is ViewGroup && v.hasOnClickListeners() && walk(v).any { (it as? android.widget.TextView)?.text == "Block ads" } } }
        waitFor("the state of the lists") { main { walk(settings).any { (it as? android.widget.TextView)?.text?.startsWith("EasyList and EasyPrivacy · Updated") == true } } }
        main { row.performClick() }
        assertFalse(app.prefs.blockAds)
        assertTrue(main { walk(settings).any { (it as? android.widget.TextView)?.text == "Ad blocking is off." } })
        main { row.performClick() }
        assertTrue(app.prefs.blockAds)
    }

    // ------------------------------------------------------------------ helpers

    private fun open(path: String) = main { browser.open("https://site.example$path") }
    private fun title() = main { browser.currentTitle }
    private fun texts() = main { walk(browser).mapNotNull { (it as? android.widget.TextView)?.takeIf { t -> t.isShown }?.text?.toString() }.toList() }
    private fun shown(id: String) = js("(function(){var e=document.getElementById('$id');return !!e&&getComputedStyle(e).display!=='none'})()")

    private fun js(code: String): String? {
        var out: String? = null
        val done = java.util.concurrent.CountDownLatch(1)
        main {
            val w = walk(browser).firstOrNull { it is WebView && it.visibility == View.VISIBLE } as WebView?
            if (w == null) done.countDown() else w.evaluateJavascript(code) { out = it; done.countDown() }
        }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    private fun walk(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(walk(root.getChildAt(i)))
    }

    private fun tap() {
        Thread.sleep(500) // let the page take input after its first paint
        val r = Rect()
        main { browser.getGlobalVisibleRect(r) }
        val t = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 60)) {
            val e = MotionEvent.obtain(t, at, action, r.exactCenterX(), r.exactCenterY(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            instr.sendPointerSync(e)
            e.recycle()
        }
    }

    private fun <T> main(block: () -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; title=${title()} ran=${js("window.ran")} served=$served video=$video texts=${texts()}")
    }
}
