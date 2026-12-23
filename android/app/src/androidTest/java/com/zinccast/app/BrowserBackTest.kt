package com.zinccast.app

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.ui.navigation.Destination
import com.zinccast.app.ui.navigation.QuarterDonutNavView
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.HomeScreen
import com.zinccast.app.ui.screens.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Back in the Browser, on the real [MainActivity] with real WebViews, real taps and real system Back
 * (the Back action and an edge swipe through SystemUI's gesture navigation).
 *
 * Pages are answered inside the test (https origins, no network, no server): every WebView the
 * Browser adds gets a client that serves [html] and passes everything else to the app's own client.
 * The edge-swipe tests need gesture navigation, which the CI job switches on.
 */
@RunWith(AndroidJUnit4::class)
class BrowserBackTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instr.uiAutomation
    private val app = instr.targetContext.applicationContext as ZincApplication
    private lateinit var scenario: ActivityScenario<MainActivity>
    @Volatile private var activity: MainActivity? = null
    /** Accepts connections and never answers: a page on it stays on its way, like one from a dead server. */
    private val silent = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val silentUrl = "https://127.0.0.1:${silent.localPort}/"

    private enum class Back { SYSTEM, SWIPE, TOOLBAR }

    // ------------------------------------------------------------------ pages

    private fun link(href: String, label: String, extra: String = "") =
        "<a href='$href' $extra style='position:fixed;inset:0;display:block;font-size:32px'>$label</a>"

    private fun page(title: String, body: String) =
        "<!doctype html><html><head><meta name='viewport' content='width=device-width'><title>$title</title></head><body>$body</body></html>"

    /** `/1` links to `/2`, `/2` to `/3`…; the named pages cover pop-ups, redirects and scrolling. */
    private fun html(path: String): String? = when {
        path.trim('/').toIntOrNull() != null -> path.trim('/').toInt().let { page("Page $it", link("/${it + 1}", "Page $it")) }
        path == "/opener" -> page("Opener", "<div style='height:6000px'></div>" + link("https://two.example/1", "Opener", "target='_blank'"))
        path == "/to-redirect" -> page("To redirect", link("/redirect", "Go"))
        path == "/redirect" -> page("Redirect", "<script>location.href='/9'</script>")
        path == "/to-replace" -> page("To replace", link("/replace", "Go"))
        path == "/replace" -> page("Replace", "<script>location.replace('/9')</script>")
        path == "/green" -> "<!doctype html><html><head><title>Green</title></head><body style='background:#00c000'></body></html>"
        path == "/to-slow" -> page("To slow", link(silentUrl, "Go"))
        else -> null
    }

    /** The last page that failed to load, for a failing test's message. */
    @Volatile private var lastError: String? = null
    /** What WebView reported and what the test did, newest last, for a failing test's message. */
    private val trace = java.util.ArrayDeque<String>()
    private fun note(what: String, w: WebView?) {
        val list = w?.copyBackForwardList()
        trace.add("${SystemClock.uptimeMillis() % 100_000} $what url=${w?.url?.takeLast(12)} at=${list?.currentIndex}/${list?.size} back=${w?.canGoBack()}")
        while (trace.size > 40) trace.removeFirst()
    }

    private inner class Pages(private val app: WebViewClient) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            app.shouldInterceptRequest(view, request)
            if (request.url.host?.endsWith(".example") != true) return null
            val body = html(request.url.path.orEmpty())
                ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
            return WebResourceResponse("text/html", "utf-8", body.byteInputStream())
        }
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { note("started ${url.takeLast(12)}", view); app.onPageStarted(view, url, favicon) }
        override fun onPageFinished(view: WebView, url: String) { note("finished ${url.takeLast(12)}", view); app.onPageFinished(view, url) }
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) { note("visited ${url.takeLast(12)}", view); app.doUpdateVisitedHistory(view, url, isReload) }
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) lastError = "${request.url} ${error.errorCode} ${error.description}"
            note("error ${request.url.toString().takeLast(12)}", view)
            app.onReceivedError(view, request, error)
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = app.shouldOverrideUrlLoading(view, request)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = app.onRenderProcessGone(view, detail)
    }

    /** Serves the test pages in every WebView the Browser creates, before its first load. */
    private val watcher = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPostCreated(a: Activity, state: Bundle?) {
            if (a !is MainActivity) return
            activity = a
            val b = find<BrowserScreen>(a.window.decorView)
            if (b != null) { serve(b); return }
            // Built later: catch it as it is added, before its restored pages ask for anything.
            fun watch(v: View) {
                if (v !is ViewGroup) return
                v.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                    override fun onChildViewAdded(parent: View, child: View) { if (child is BrowserScreen) serve(child) }
                    override fun onChildViewRemoved(parent: View, child: View) = Unit
                })
                for (i in 0 until v.childCount) watch(v.getChildAt(i))
            }
            watch(a.window.decorView)
        }
        override fun onActivityCreated(a: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityResumed(a: Activity) = Unit
        override fun onActivityPaused(a: Activity) = Unit
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, out: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    }

    private fun serve(b: BrowserScreen) {
        val wrap = { v: View -> if (v is WebView && v.webViewClient !is Pages) v.webViewClient = Pages(v.webViewClient) }
        for (i in 0 until b.childCount) wrap(b.getChildAt(i))
        b.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) = wrap(child)
            override fun onChildViewRemoved(parent: View, child: View) = Unit
        })
    }

    // ------------------------------------------------------------------ driving the app

    private inline fun <reified T : View> find(root: View): T? {
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v is T) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    private fun <T> main(block: (MainActivity) -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching { block(activity!!) } }
        return r!!.getOrThrow()
    }

    private fun <T> browser(block: (BrowserScreen) -> T): T = main { block(find<BrowserScreen>(it.window.decorView)!!) }

    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; ${state()}")
    }

    private fun screen(): String = main { a ->
        val root = a.window.decorView
        when {
            find<BrowserScreen>(root)?.isShown == true && find<HomeScreen>(root)?.isShown != true -> "Browser"
            find<HomeScreen>(root)?.isShown == true && find<BrowserScreen>(root)?.isShown != true -> "Home"
            find<SettingsScreen>(root)?.isShown == true -> "Settings"
            else -> "?"
        }
    }

    private fun state(): String = runCatching {
        "screen=${screen()} keyboard=${keyboardUp()} loading=${browser { it.isLoading }} title=${browser { it.currentTitle }} url=${browser { it.currentUrl }} tabs=${browser { it.tabUrls }} last error=$lastError trace=${main { trace.toList() }}"
    }.getOrElse { "state unavailable: $it" }

    private fun waitPage(title: String) =
        waitFor("page '$title' in Browser") { screen() == "Browser" && browser { it.currentTitle == title && !it.isLoading } }

    /**
     * The first page of a restored tab. WebView sometimes loads it from the network without asking
     * the test for it, and ".example" isn't there. The app then shows its error for the right address;
     * loading it again asks the test. What the tab remembers is checked either way.
     */
    private fun waitRestored(url: String, title: String) {
        waitFor("the restored tab at $url") { screen() == "Browser" && browser { it.currentUrl == url && !it.isLoading } }
        if (browser { it.currentTitle } == title) return
        Thread.sleep(500)
        if (browser { it.currentTitle } != title) browser { it.reload() }
        waitPage(title)
    }

    /** The Browser's start page: Browser is on screen and no page is. */
    private fun waitStartPage() = waitFor("the Browser start page") { screen() == "Browser" && browser { !it.hasPage } }
    private fun waitHome() = waitFor("Home") { screen() == "Home" }

    private fun openFromHome(url: String) {
        main { a -> find<HomeScreen>(a.window.decorView)!!.onOpenUrl!!.invoke(url) }
    }

    private fun open(url: String) = browser { it.open(url); note("open ${url.takeLast(12)}", find<WebView>(it)) }

    /** A real tap in the middle of the page (a user gesture for the page). */
    private fun tapPage() {
        Thread.sleep(300) // let the page take input after its first paint
        val r = Rect()
        browser { it.getGlobalVisibleRect(r) }
        val t = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 60)) {
            val e = MotionEvent.obtain(t, at, action, r.exactCenterX(), r.exactCenterY(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            instr.sendPointerSync(e)
            e.recycle()
        }
    }

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).bufferedReader().use { it.readText() }

    private fun back(how: Back) {
        instr.waitForIdleSync()
        when (how) {
            Back.SYSTEM -> assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            Back.SWIPE -> {
                val m = main { it.resources.displayMetrics }
                shell("input swipe 1 ${m.heightPixels / 2} ${m.widthPixels / 2} ${m.heightPixels / 2} 250")
            }
            Back.TOOLBAR -> browser(::pressToolbarBack)
        }
        Thread.sleep(500) // a second, unwanted step would show by now
    }

    private fun keyboardUp() = main { it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }

    /** The keyboard slides in and out over a few hundred ms (much longer on a slow emulator). */
    private fun settleKeyboard() { Thread.sleep(2_000); instr.waitForIdleSync() }

    private fun pressToolbarBack(b: BrowserScreen): Boolean {
        val out = ArrayList<View>()
        b.findViewsWithText(out, "Back", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        note("toolbar Back, loading=${b.isLoading}", find<WebView>(b))
        return out.single { it.contentDescription == "Back" }.also { assertTrue("toolbar Back is usable", it.isShown && it.isEnabled) }.performClick()
    }

    private fun browseThreePages() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        tapPage(); waitPage("Page 2")
        tapPage(); waitPage("Page 3")
    }

    @Before fun start() {
        app.prefs.coachmarkDone = true
        app.registerActivityLifecycleCallbacks(watcher)
        shell("input keyevent KEYCODE_WAKEUP")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("Home after start", 60_000) { screen() == "Home" && main { it.hasWindowFocus() && app.isEngineReady } }
        // The Browser is built while the app idles; its first page must already find the test's client.
        waitFor("the Browser to be built") { main { find<BrowserScreen>(it.window.decorView) != null } }
        browser(::serve)
        Thread.sleep(1_000)
    }

    @After fun stop() {
        runCatching { silent.close() }
        runCatching { scenario.close() }
        app.unregisterActivityLifecycleCallbacks(watcher)
    }

    // ------------------------------------------------------------------ history

    private fun stepsBackThenLeaves(how: Back) {
        browseThreePages()
        back(how); waitPage("Page 2")
        back(how); waitPage("Page 1")
        back(how); waitStartPage()
    }

    @Test fun systemBackWalksHistoryThenStartPageThenHome() {
        stepsBackThenLeaves(Back.SYSTEM)
        back(Back.SYSTEM); waitHome()
    }

    @Test fun edgeSwipeWalksHistoryThenStartPageThenHome() {
        stepsBackThenLeaves(Back.SWIPE)
        back(Back.SWIPE); waitHome()
    }

    @Test fun toolbarBackWalksHistoryThenStartPage() = stepsBackThenLeaves(Back.TOOLBAR)

    @Test fun emptyStartPageGoesHomeAtOnce() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        browser { it.showNewTab() }; waitStartPage()
        back(Back.SYSTEM); waitHome()
    }

    // ------------------------------------------------------------------ loading, redirects, failures

    @Test fun backWhileThePageLoadsStaysInBrowser() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        open("https://one.example/to-slow"); waitPage("To slow")
        tapPage(); waitFor("the slow load to start") { browser { it.isLoading } }
        back(Back.SYSTEM); waitPage("Page 1")
        silent.close(); Thread.sleep(1_000)
        waitPage("Page 1") // the abandoned load never takes over
        back(Back.SYSTEM); waitStartPage()
    }

    @Test fun backWhileThePageAfterTheOldestLoadsStaysOnTheOldest() {
        openFromHome("https://one.example/to-slow"); waitPage("To slow")
        tapPage(); waitFor("the slow load to start") { browser { it.isLoading } }
        back(Back.SWIPE); waitPage("To slow")
        silent.close(); Thread.sleep(1_000)
        waitPage("To slow")
        assertEquals("https://one.example/to-slow", browser { it.currentUrl })
        back(Back.SWIPE); waitStartPage()
    }

    @Test fun backWhileTheFirstPageLoadsShowsTheStartPage() {
        openFromHome(silentUrl)
        waitFor("the slow load to start") { browser { it.isLoading } }
        back(Back.SYSTEM); waitStartPage()
        silent.close(); Thread.sleep(1_000)
        waitStartPage()
    }

    @Test fun backAfterAScriptRedirectIsNotTrapped() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        open("https://one.example/to-redirect"); waitPage("To redirect")
        tapPage(); waitPage("Page 9")
        back(Back.SYSTEM); waitPage("To redirect")
        back(Back.SYSTEM); waitPage("Page 1")
    }

    @Test fun backAfterAReplacingRedirect() {
        openFromHome("https://one.example/to-replace"); waitPage("To replace")
        tapPage(); waitPage("Page 9")
        back(Back.SYSTEM); waitPage("To replace")
    }

    @Test fun backAfterAFailedPage() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        open("https://nothing-here.invalid/")
        waitFor("the error") { browser { b -> !b.isLoading && b.currentUrl?.contains("invalid") == true } }
        back(Back.SYSTEM); waitPage("Page 1")
        // The moment the failure is reported, before WebView has its error page in the history.
        repeat(BACK_ROUNDS) {
            open("https://nothing-here.invalid/")
            waitFor("the next page to be asked for") { browser { b -> b.currentUrl?.contains("invalid") == true } }
            waitFor("Back at once") { main { a -> find<BrowserScreen>(a.window.decorView)!!.let { b -> !b.isLoading && pressToolbarBack(b) } } }
            // The title alone is the old page's until the error page has come and gone.
            // The address too, for as long as the error page isn't in the history yet (seen once: the
            // next Back then fell together with the one still on its way). So both have to stay.
            fun there() = browser { b -> b.currentUrl == "https://one.example/1" && b.currentTitle == "Page 1" && !b.isLoading }
            waitFor("Page 1 to stay") { there() && (1..10).all { Thread.sleep(100); there() } }
        }
        back(Back.SYSTEM); waitStartPage()
    }

    /** Back from a page that just failed waits for its error page; a page asked for meanwhile must win. */
    @Test fun aPageAskedForRightAfterBackFromAnErrorStays() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        repeat(3) {
            open("https://nothing-here.invalid/")
            waitFor("the next page to be asked for") { browser { b -> b.currentUrl?.contains("invalid") == true } }
            waitFor("Back at once, then another page") {
                main { a -> find<BrowserScreen>(a.window.decorView)!!.let { b -> !b.isLoading && pressToolbarBack(b) && b.open("https://one.example/2").let { true } } }
            }
            waitPage("Page 2")
            Thread.sleep(1_000)
            waitPage("Page 2")
            open("https://one.example/1"); waitPage("Page 1")
        }
    }

    /**
     * The page before reports its end after the next one was asked for (seen once on a slow emulator).
     * Back must still only drop the next page, not leave the one on screen.
     */
    @Test fun aLateReportOfThePageBeforeDoesNotLoseIt() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        // Also without a late report: Back as fast as it can be, and nothing keeps looking like it loads.
        for (late in listOf(true, false)) for (next in listOf("https://nothing-here.invalid/", silentUrl, "https://one.example/2")) {
            browser { b ->
                val w = find<WebView>(b)!!
                b.open(next)
                if (late) {
                    w.webChromeClient!!.onProgressChanged(w, 100)
                    w.webViewClient.onPageFinished(w, "https://one.example/1")
                }
                assertTrue("Back is taken", b.handleBack())
                assertTrue("a page is still shown", b.hasPage)
            }
            waitPage("Page 1")
            Thread.sleep(500) // for what WebView still says about the stopped page
            waitPage("Page 1")
            assertEquals("https://one.example/1", browser { it.currentUrl })
        }
        tapPage(); waitPage("Page 2") // a link still loads after all that
        back(Back.SYSTEM); waitPage("Page 1")
        back(Back.SYSTEM); waitStartPage()
        back(Back.SYSTEM); waitHome()
    }

    // ------------------------------------------------------------------ tabs

    @Test fun linkOpenedInANewTabReturnsToItsOpener() {
        openFromHome("https://one.example/1"); waitPage("Page 1")
        open("https://one.example/opener"); waitPage("Opener")
        browser { b -> find<WebView>(b)!!.scrollTo(0, 900) }
        tapPage(); waitPage("Page 1") // two.example, in its own tab
        assertEquals(2, browser { it.tabUrls.size })
        tapPage(); waitPage("Page 2")
        back(Back.SYSTEM); waitPage("Page 1")
        back(Back.SYSTEM); waitPage("Opener")
        assertEquals(listOf("https://one.example/opener"), browser { it.tabUrls.toList() })
        assertTrue("the opener keeps its scroll position", browser { b -> find<WebView>(b)!!.scrollY } > 500)
        back(Back.SYSTEM); waitPage("Page 1")
        assertEquals("https://one.example/1", browser { it.currentUrl })
    }

    @Test fun eachTabKeepsItsOwnHistory() {
        browseThreePages()
        browser { it.showNewTab() }; waitStartPage()
        open("https://two.example/6"); waitPage("Page 6")
        tapPage(); waitPage("Page 7")
        selectTab("Page 3"); waitPage("Page 3")
        back(Back.SYSTEM); waitPage("Page 2")
        selectTab("Page 7"); waitPage("Page 7")
        back(Back.SYSTEM); waitPage("Page 6")
        selectTab("Page 2"); waitPage("Page 2")
        back(Back.SYSTEM); waitPage("Page 1")
    }

    private fun selectTab(title: String) {
        browser { b ->
            val out = ArrayList<View>()
            b.findViewsWithText(out, "Show tabs", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            out.single().performClick()
        }
        waitFor("tab '$title' in the tabs sheet") {
            var n: AccessibilityNodeInfo? = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(title)?.firstOrNull()
            while (n != null && !n.isClickable) n = n.parent
            n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        waitFor("the sheet to close") { main { it.hasWindowFocus() } }
    }

    @Test fun restoredTabsKeepTheirHistory() {
        browseThreePages()
        browser { it.showNewTab() }; waitStartPage()
        open("https://two.example/6"); waitPage("Page 6")
        tapPage(); waitPage("Page 7")
        val old = activity
        scenario.recreate()
        waitFor("the recreated activity") { activity !== old && main { it.hasWindowFocus() } }
        waitRestored("https://two.example/7", "Page 7")
        assertEquals(2, browser { it.tabUrls.size })
        back(Back.SYSTEM); waitPage("Page 6")
        selectTab("one.example") // by its address: its title may not have come yet
        waitRestored("https://one.example/3", "Page 3")
        back(Back.SWIPE); waitPage("Page 2")
    }

    @Test fun historySurvivesARendererCrash() {
        browseThreePages()
        browser { b -> find<WebView>(b)!!.loadUrl("chrome://crash") }
        waitFor("the crash page") { browser { !it.hasPage } }
        back(Back.SYSTEM); waitPage("Page 2")
        back(Back.SYSTEM); waitPage("Page 1")
    }

    // ------------------------------------------------------------------ keyboard, predictive back, other screens

    @Test fun editingTheAddressIsDismissedBeforeHistory() {
        browseThreePages()
        browser { it.search.beginEditing() }
        waitFor("the address field") { browser { it.search.edit.hasFocus() } }
        // With an on-screen keyboard up the system hides it first; at most one more Back ends editing.
        settleKeyboard()
        repeat(2) { if (browser { it.search.edit.hasFocus() }) { back(Back.SYSTEM); settleKeyboard() } }
        assertFalse(browser { it.search.edit.hasFocus() })
        waitPage("Page 3")
        waitFor("the keyboard to be gone") { !keyboardUp() }
        back(Back.SYSTEM); waitPage("Page 2")
    }

    // ------------------------------------------------------------------ the navigation ring (DL-01)

    /** Recording a WebView for the ring's blur blanks the page, so it must never happen. */
    @Test fun theNavigationRingLeavesThePageAlone() {
        openFromHome("https://one.example/green"); waitPage("Green")
        fun ring(a: MainActivity) = find<QuarterDonutNavView>(a.window.decorView)!!
        waitFor("the page to be painted") { runCatching { assertGreen("before") }.isSuccess }
        main { ring(it).openNav() }; Thread.sleep(1_500)
        assertFalse(main { ring(it).blurAllowed() })
        assertGreen("behind the open ring")
        main { ring(it).close() }; Thread.sleep(1_000)
        assertGreen("after closing it")
        // Leaving: the page still shows for a moment while Home is already the current screen.
        main { a ->
            a.onBackPressedDispatcher.onBackPressed(); a.onBackPressedDispatcher.onBackPressed()
            val b = find<BrowserScreen>(a.window.decorView)!!
            assertEquals("no blur while a WebView shows", !b.isWebViewShown, ring(a).blurAllowed())
        }
        waitHome()
        openFromHome("https://one.example/green"); waitPage("Green")
        main { a ->
            ring(a).onNavigate!!.invoke(Destination.HOME)
            assertTrue("the Browser is still fading out", find<BrowserScreen>(a.window.decorView)!!.isWebViewShown)
            assertFalse(ring(a).blurAllowed())
        }
        waitHome()
        waitFor("blur again on Home") { main { ring(it).blurAllowed() } }
    }

    private fun assertGreen(whenever: String) {
        val shot = ui.takeScreenshot()
        val c = shot.copy(Bitmap.Config.ARGB_8888, false).getPixel(shot.width / 2, shot.height / 3)
        val (r, g, b) = listOf(c shr 16 and 255, c shr 8 and 255, c and 255)
        assertTrue("page $whenever: rgb $r $g $b", g > 40 && g > 2 * r && g > 2 * b) // the ring dims the page
    }

    @Test fun aCancelledSwipeChangesNothing() {
        browseThreePages()
        val m = main { it.resources.displayMetrics }
        val y = m.heightPixels / 2
        shell("input motionevent DOWN 1 $y")
        for (x in listOf(40, 120, 220, 300, 220, 120, 40, 4)) shell("input motionevent MOVE $x $y")
        shell("input motionevent UP 1 $y")
        Thread.sleep(800)
        waitPage("Page 3")
        back(Back.SWIPE); waitPage("Page 2")
    }

    @Test fun theAppTakesBackOnlyWhileItHasSomewhereToGo() {
        val handles = { main { it.onBackPressedDispatcher.hasEnabledCallbacks() } }
        assertFalse("Home leaves Back to the system", handles())
        openFromHome("https://one.example/1"); waitPage("Page 1")
        assertTrue(handles())
        back(Back.SYSTEM); waitStartPage(); assertTrue(handles())
        back(Back.SYSTEM); waitHome()
        waitFor("Home to leave Back to the system") { !handles() }
    }

    @Test fun otherScreensStillGoHome() {
        main { a -> find<HomeScreen>(a.window.decorView)!!.onOpenSettings!!.invoke() }
        waitFor("Settings") { screen() == "Settings" }
        back(Back.SWIPE); waitHome()
    }

    private companion object {
        /** The fault this looks for depends on timing; with 40 rounds it showed on every emulator tried. */
        const val BACK_ROUNDS = 10
    }
}
