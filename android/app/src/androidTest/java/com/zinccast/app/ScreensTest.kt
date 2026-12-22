package com.zinccast.app

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.core.Stores
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.debug.DesignGalleryActivity
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.screens.PhotosScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Single screens and stores with the real framework underneath. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext

    /**
     * Landscape phone, header shown, Dock and mini player floating over the list (DL-37): the last
     * row must scroll clear of them, also after photos were added, and all its tiles keep their size.
     */
    @Test fun lastPhotosScrollClearOfTheFloatingControlsInLandscape() {
        val store = (ctx.applicationContext as ZincApplication).queues.store(QueueKind.PHOTOS)
        waitFor("the photo queue") { store.state.value is QueueLoad.Ready }
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            s.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitFor("landscape") { on(s) { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
            lateinit var photos: PhotosScreen
            for (count in listOf(3, 17, 40, 41)) {
                store.update { q -> QueueResult.Ok(q.copy(items = items(count), currentIndex = 0)) }
                if (count == 3) s.onActivity { a -> photos = PhotosScreen(a); a.setContentView(photos) }
                val floating = on(s) { Zui.dp(it, 150) } // what the Dock and the mini player take
                s.onActivity { photos.setBottomInset(floating / 2); photos.setMiniPlayerHeight(floating - floating / 2) }
                val list = on(s) { find(photos)!! }
                waitFor("$count photos") { on(s) { list.isShown && list.adapter!!.itemCount >= count && list.childCount > 0 && !list.isLayoutRequested } }
                Thread.sleep(500)
                on(s) { list.scrollBy(0, 100_000) }
                Thread.sleep(500)
                on(s) {
                    val header = (list.parent.parent as ViewGroup).getChildAt(0)
                    assertTrue("$count: the header is shown", header.isShown && header.height > 0)
                    val last = list.findViewHolderForLayoutPosition(list.adapter!!.itemCount - 1)!!.itemView
                    val clear = list.height - floating
                    assertTrue("$count photos: the last one ends at ${last.bottom}, the controls start at $clear", last.bottom <= clear)
                    val sizes = (0 until list.childCount).map { i -> list.getChildAt(i).height }.toSet()
                    assertEquals("$count photos: no stretched tiles $sizes", 1, sizes.size)
                }
            }
        }
    }

    /** A history that couldn't be cleared is there again, also after the app starts anew (DL-39). */
    @Test fun historyThatCouldNotBeClearedSurvivesARestart() {
        val stores = Stores(ctx)
        instr.runOnMainSync {
            stores.recordVisit("One", "https://one.example/")
            stores.recordVisit("Two", "https://two.example/")
        }
        var before = emptyList<String>()
        instr.runOnMainSync {
            before = stores.history.map { it.url }
            val taken = stores.clearHistory()
            // As with a full disk: the preferences in memory have already let go of it.
            stores.commitClearedHistory()
            stores.recordVisit("Three", "https://three.example/")
            stores.restoreHistory(taken)
        }
        val next = Stores(ctx).apply { warmUp() }
        assertEquals(listOf("https://three.example/") + before, next.history.map { it.url })
        instr.runOnMainSync { stores.clearHistory() }
        stores.commitClearedHistory()
    }

    private fun items(n: Int) = (1..n).map { QueueItem(it.toLong(), QueueKind.PHOTOS, "content://media/external/images/media/${900_000 + it}", "Photo $it", "image/jpeg", 0, it.toLong()) }

    private fun find(v: View): RecyclerView? =
        v as? RecyclerView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    private fun <T> on(s: ActivityScenario<DesignGalleryActivity>, f: (DesignGalleryActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }
}
