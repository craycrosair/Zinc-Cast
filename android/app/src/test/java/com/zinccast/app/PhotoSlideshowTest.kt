package com.zinccast.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.zinccast.app.core.PlaylistFs
import com.zinccast.app.core.SlideInterval
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.media.PhotoSlideshow
import com.zinccast.app.media.SlideTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoSlideshowTest {

    private class MemoryFs : PlaylistFs {
        private val files = LinkedHashMap<String, ByteArray>()

        @Synchronized override fun list(): List<String> = files.keys.toList()
        @Synchronized override fun exists(name: String): Boolean = files.containsKey(name)
        @Synchronized override fun length(name: String): Long = files[name]?.size?.toLong() ?: -1L
        @Synchronized override fun lastModified(name: String): Long = if (files.containsKey(name)) 1_000L else -1L
        @Synchronized override fun read(name: String): ByteArray? = files[name]?.copyOf()
        @Synchronized override fun openRead(name: String): InputStream? = files[name]?.copyOf()?.let { ByteArrayInputStream(it) }
        @Synchronized override fun writeTemp(name: String, bytes: ByteArray) {
            files["$name.tmp"] = bytes.copyOf()
        }
        @Synchronized override fun rename(from: String, to: String): Boolean {
            val bytes = files.remove(from) ?: return false
            files[to] = bytes
            return true
        }
        @Synchronized override fun delete(name: String): Boolean {
            files.remove(name)
            return true
        }
        @Synchronized override fun syncDir(): Boolean = true
    }

    private class TestLifecycleOwner : LifecycleOwner {
        private val observers = LinkedHashSet<LifecycleObserver>()
        private var current = Lifecycle.State.RESUMED

        override val lifecycle: Lifecycle = object : Lifecycle() {
            override val currentState: State
                get() = current

            override fun addObserver(observer: LifecycleObserver) {
                observers.add(observer)
            }

            override fun removeObserver(observer: LifecycleObserver) {
                observers.remove(observer)
            }
        }

        fun destroy() {
            if (current == Lifecycle.State.DESTROYED) return
            current = Lifecycle.State.DESTROYED
            for (observer in observers.toList()) {
                (observer as? LifecycleEventObserver)?.onStateChanged(this, Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    // PhotoSlideshow is a process singleton whose initial scope reads Dispatchers.Main.immediate
    // during class initialisation; the JVM has no Android main looper, so install a test Main
    // before the object is first touched (configure() then swaps in each test's dispatcher).
    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        PhotoSlideshow.stop()
        Dispatchers.resetMain()
    }

    private fun photoItem(idx: Int) = QueueItem(
        entryId = 0L,
        kind = QueueKind.PHOTOS,
        uri = "content://media/picker/0/$idx",
        title = "Photo $idx",
        mime = "image/jpeg",
        durationMs = 0L,
        mediaId = 0L,
    )

    private suspend fun TestScope.configuredStore(
        count: Int,
        initialInterval: SlideInterval = SlideInterval.SEC_5,
        repeat: RepeatMode = RepeatMode.OFF,
        onIntervalPersist: (SlideInterval) -> Unit = {},
        initialShuffle: Boolean = false,
        onShufflePersist: (Boolean) -> Unit = {},
    ): QueueStore {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.PHOTOS, MemoryFs(), backgroundScope, dispatcher)
        store.awaitLoaded()
        if (count > 0) {
            val items = (1..count).map { photoItem(it) }
            assertNull(store.update { QueueOps.addAll(it, items) })
        }
        if (repeat != RepeatMode.OFF) {
            assertNull(store.update { QueueOps.setRepeat(it, repeat) })
        }
        PhotoSlideshow.configure(
            store = store,
            initialInterval = initialInterval,
            onIntervalPersist = onIntervalPersist,
            initialShuffle = initialShuffle,
            onShufflePersist = onShufflePersist,
            dispatcher = dispatcher,
        )
        runCurrent()
        return store
    }

    @Test
    fun shuffledOrder_isAPermutationStartingAtTheChosenPhoto() {
        val ids = (1L..20L).toList()
        repeat(10) { seed ->
            val order = PhotoSlideshow.shuffledOrder(ids, 7L, kotlin.random.Random(seed))
            assertEquals(7L, order.first())
            assertEquals(ids.toSet(), order.toSet())
            assertEquals(ids.size, order.size)
        }
        // Unknown or no start id: still a full permutation.
        assertEquals(ids.toSet(), PhotoSlideshow.shuffledOrder(ids, 0L).toSet())
        assertEquals(ids.size, PhotoSlideshow.shuffledOrder(ids, 999L).size)
    }

    @Test
    fun shuffle_tvRunCastsEveryPhotoOnceFromTheChosenOneAndKeepsQueueOrder() = runTest {
        val store = configuredStore(count = 6, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val queueOrder = items.map { it.entryId }
        PhotoSlideshow.setShuffle(true)
        assertTrue(PhotoSlideshow.state.value.shuffle)

        val owner = TestLifecycleOwner()
        val casted = ArrayList<Long>()
        PhotoSlideshow.bindCaster(owner) { item -> casted.add(item.entryId); true }
        PhotoSlideshow.startTv(items[2].entryId)
        runCurrent()
        repeat(8) { advanceTimeBy(5_000L); runCurrent() }

        assertEquals(items[2].entryId, casted.first())
        assertEquals(queueOrder.size, casted.size)
        assertEquals(queueOrder.toSet(), casted.toSet())
        assertEquals(queueOrder, store.queue.items.map { it.entryId })
        owner.destroy()
    }

    @Test
    fun shuffle_nextAndPreviousWalkTheRunOrder() = runTest {
        val store = configuredStore(count = 8, initialInterval = SlideInterval.SEC_20)
        val items = store.queue.items
        PhotoSlideshow.setShuffle(true)
        val owner = TestLifecycleOwner()
        PhotoSlideshow.bindCaster(owner) { true }
        PhotoSlideshow.startTv(items[3].entryId)
        runCurrent()

        val seen = arrayListOf(PhotoSlideshow.state.value.entryId)
        repeat(items.size - 1) { PhotoSlideshow.next(); runCurrent(); seen.add(PhotoSlideshow.state.value.entryId) }
        assertEquals(items[3].entryId, seen.first())
        assertEquals(items.map { it.entryId }.toSet(), seen.toSet())
        assertEquals(items.size - 1, PhotoSlideshow.state.value.index)

        PhotoSlideshow.previous(); runCurrent()
        assertEquals(seen[seen.size - 2], PhotoSlideshow.state.value.entryId)
        PhotoSlideshow.next(); runCurrent()
        assertEquals(seen.last(), PhotoSlideshow.state.value.entryId)
        owner.destroy()
    }

    @Test
    fun shuffle_photoRemovedDuringRunIsSkippedAndOrderHolds() = runTest {
        val store = configuredStore(count = 6, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        PhotoSlideshow.setShuffle(true)
        val owner = TestLifecycleOwner()
        val casted = ArrayList<Long>()
        PhotoSlideshow.bindCaster(owner) { item -> casted.add(item.entryId); true }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        advanceTimeBy(5_000L); runCurrent()
        assertEquals(2, casted.size)

        val removed = items.map { it.entryId }.first { it !in casted }
        assertNull(store.update { QueueOps.remove(it, removed) })
        runCurrent()
        repeat(8) { advanceTimeBy(5_000L); runCurrent() }

        assertEquals(5, casted.size)
        assertTrue(removed !in casted)
        assertEquals(casted.size, casted.toSet().size)
        assertEquals(items.map { it.entryId }.filter { it != removed }, store.queue.items.map { it.entryId })
        owner.destroy()
    }

    @Test
    fun shuffle_choiceIsPersistedAndRestored() = runTest {
        val saved = ArrayList<Boolean>()
        configuredStore(count = 2, initialShuffle = true, onShufflePersist = { saved.add(it) })
        assertTrue(PhotoSlideshow.state.value.shuffle)
        PhotoSlideshow.setShuffle(false)
        assertEquals(listOf(false), saved)
        assertEquals(false, PhotoSlideshow.state.value.shuffle)
    }

    @Test
    fun singleTimer_startTwiceKeepsOnlyOneTicker() = runTest {
        val store = configuredStore(count = 4, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items

        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(items[0].entryId, PhotoSlideshow.state.value.entryId)

        // Advance partway through the first interval, then restart.
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(0, PhotoSlideshow.state.value.index)

        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()

        // Passing 5,000 ms from the first start must not tick (only 2,500 ms since second start).
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(0, PhotoSlideshow.state.value.index)
        assertEquals(items[0].entryId, PhotoSlideshow.state.value.entryId)

        // Completing 5,000 ms from the second start advances once to index 1.
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(items[1].entryId, PhotoSlideshow.state.value.entryId)

        // Also verify starting TV mode twice does not leave duplicate TV tickers.
        val owner = TestLifecycleOwner()
        val casted = ArrayList<Long>()
        PhotoSlideshow.bindCaster(owner) { item ->
            casted.add(item.entryId)
            true
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(listOf(items[0].entryId), casted)

        advanceTimeBy(3_000L)
        runCurrent()
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(listOf(items[0].entryId, items[0].entryId), casted)

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(2, casted.size)

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(listOf(items[0].entryId, items[0].entryId, items[1].entryId), casted)
    }

    @Test
    fun intervalChange_persistsAndAppliesNextTick() = runTest {
        val persisted = ArrayList<SlideInterval>()
        val store = configuredStore(
            count = 3,
            initialInterval = SlideInterval.SEC_5,
            onIntervalPersist = { persisted.add(it) },
        )
        val items = store.queue.items

        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()

        PhotoSlideshow.setInterval(SlideInterval.SEC_3)
        runCurrent()
        assertEquals(listOf(SlideInterval.SEC_3), persisted)
        assertEquals(SlideInterval.SEC_3, PhotoSlideshow.state.value.interval)

        advanceTimeBy(2_999L)
        runCurrent()
        assertEquals(0, PhotoSlideshow.state.value.index)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)

        PhotoSlideshow.setInterval(SlideInterval.SEC_10)
        runCurrent()
        assertEquals(listOf(SlideInterval.SEC_3, SlideInterval.SEC_10), persisted)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, PhotoSlideshow.state.value.index)
    }

    @Test
    fun loopOffAndOn_stopsOrWrapsAtEnd() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5, repeat = RepeatMode.OFF)
        val items = store.queue.items

        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, PhotoSlideshow.state.value.index)

        // End reached with loop off -> stops.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(SlideTarget.NONE, PhotoSlideshow.state.value.target)
        assertFalse(PhotoSlideshow.state.value.running)
        assertEquals(-1, PhotoSlideshow.state.value.index)
        assertEquals(0L, PhotoSlideshow.state.value.entryId)

        // Enable loop -> wraps from last item back to index 0.
        PhotoSlideshow.setLoop(true)
        runCurrent()
        assertTrue(PhotoSlideshow.state.value.loop)

        PhotoSlideshow.startPhone(items[2].entryId)
        runCurrent()
        assertEquals(2, PhotoSlideshow.state.value.index)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(0, PhotoSlideshow.state.value.index)
        assertEquals(items[0].entryId, PhotoSlideshow.state.value.entryId)

        // A looping slideshow ticks forever in virtual time; stop it inside runTest so the
        // final advanceUntilIdle drain terminates (tearDown runs only after runTest returns).
        PhotoSlideshow.stop()
        runCurrent()
    }

    @Test
    fun entryRemovedWhileRunning_movesToNearestRemaining() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items

        // Remove middle item while running on it -> moves to next item now at index 1.
        PhotoSlideshow.startPhone(items[1].entryId)
        runCurrent()
        assertEquals(items[1].entryId, PhotoSlideshow.state.value.entryId)
        assertEquals(1, PhotoSlideshow.state.value.index)

        assertNull(store.update { QueueOps.remove(it, items[1].entryId) })
        runCurrent()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(items[2].entryId, PhotoSlideshow.state.value.entryId)
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(2, PhotoSlideshow.state.value.count)

        // Remove last item while running on it -> clamps to new last item (index 0).
        assertNull(store.update { QueueOps.remove(it, items[2].entryId) })
        runCurrent()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(items[0].entryId, PhotoSlideshow.state.value.entryId)
        assertEquals(0, PhotoSlideshow.state.value.index)
        assertEquals(1, PhotoSlideshow.state.value.count)
    }

    @Test
    fun queueEmptiedWhileRunning_stopsSlideshow() = runTest {
        val store = configuredStore(count = 2, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items

        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)

        assertNull(store.update { QueueOps.clear(it) })
        runCurrent()

        val st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertEquals(0L, st.entryId)
        assertEquals(-1, st.index)
        assertEquals(0, st.count)
        assertNull(st.error)
    }

    @Test
    fun tvModeCastFailure_stopsWithError() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val owner = TestLifecycleOwner()

        // Immediate failure on first photo.
        PhotoSlideshow.bindCaster(owner) { false }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()

        var st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertEquals(-1, st.index)
        assertEquals("Couldn't cast photo to TV", st.error)

        // Success on first photo, exception on second photo.
        PhotoSlideshow.bindCaster(owner) { item ->
            if (item.entryId == items[1].entryId) throw IllegalStateException("TV error")
            true
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.TV, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertNull(PhotoSlideshow.state.value.error)

        advanceTimeBy(5_000L)
        runCurrent()
        st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertEquals("Couldn't cast photo to TV", st.error)
    }

    @Test
    fun onRemoteEnded_stopsTvModeWithoutAffectingPhoneMode() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val owner = TestLifecycleOwner()
        val casted = ArrayList<Long>()

        PhotoSlideshow.bindCaster(owner) { item ->
            casted.add(item.entryId)
            true
        }

        // Phone mode is unaffected by onRemoteEnded().
        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()
        PhotoSlideshow.onRemoteEnded()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)

        // TV mode stops immediately on onRemoteEnded().
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.TV, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(listOf(items[0].entryId), casted)

        PhotoSlideshow.onRemoteEnded()
        assertEquals(SlideTarget.NONE, PhotoSlideshow.state.value.target)
        assertFalse(PhotoSlideshow.state.value.running)
        assertEquals(-1, PhotoSlideshow.state.value.index)
        assertNull(PhotoSlideshow.state.value.error)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, casted.size)

        // Lifecycle ON_DESTROY also stops TV mode and clears binding.
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.TV, PhotoSlideshow.state.value.target)
        owner.destroy()
        assertEquals(SlideTarget.NONE, PhotoSlideshow.state.value.target)
        assertFalse(PhotoSlideshow.state.value.running)
    }

    @Test
    fun pauseAndResume_keepsIndexInPhoneAndTvModes() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items

        // Phone mode pause / resume
        PhotoSlideshow.startPhone(items[0].entryId)
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(items[1].entryId, PhotoSlideshow.state.value.entryId)

        PhotoSlideshow.pause()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertFalse(PhotoSlideshow.state.value.running)
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(items[1].entryId, PhotoSlideshow.state.value.entryId)

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertFalse(PhotoSlideshow.state.value.running)

        PhotoSlideshow.resume()
        assertEquals(SlideTarget.PHONE, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(items[1].entryId, PhotoSlideshow.state.value.entryId)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, PhotoSlideshow.state.value.index)
        assertEquals(items[2].entryId, PhotoSlideshow.state.value.entryId)

        // TV mode pause / resume keeps index and does not re-cast current slide
        val owner = TestLifecycleOwner()
        val casted = ArrayList<Long>()
        PhotoSlideshow.bindCaster(owner) { item ->
            casted.add(item.entryId)
            true
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(listOf(items[0].entryId, items[1].entryId), casted)
        assertEquals(1, PhotoSlideshow.state.value.index)

        PhotoSlideshow.pause()
        assertFalse(PhotoSlideshow.state.value.running)
        assertEquals(1, PhotoSlideshow.state.value.index)

        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(2, casted.size)

        PhotoSlideshow.resume()
        runCurrent()
        assertTrue(PhotoSlideshow.state.value.running)
        assertEquals(1, PhotoSlideshow.state.value.index)
        assertEquals(2, casted.size)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, PhotoSlideshow.state.value.index)
        assertEquals(listOf(items[0].entryId, items[1].entryId, items[2].entryId), casted)
    }

    @Test
    fun tvTickWhenTvGone_stopsSilentlyWithoutError() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val owner = TestLifecycleOwner()
        // Mirrors MainActivity.castPhoto when no TV is selected any more: it stops the slideshow
        // itself and reports false. That is a silent stop, not "Couldn't cast photo to TV".
        PhotoSlideshow.bindCaster(owner) { item ->
            if (item.entryId == items[1].entryId) {
                PhotoSlideshow.stop()
                false
            } else {
                true
            }
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertEquals(SlideTarget.TV, PhotoSlideshow.state.value.target)
        assertTrue(PhotoSlideshow.state.value.running)

        advanceTimeBy(5_000L)
        runCurrent()
        val st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertNull(st.error)
    }

    @Test
    fun firstTvCastWhenTvGone_stopsSilentlyWithoutError() = runTest {
        val store = configuredStore(count = 3, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val owner = TestLifecycleOwner()
        // Same as above, on the initial cast (castCurrentFirst) rather than a later tick.
        PhotoSlideshow.bindCaster(owner) {
            PhotoSlideshow.stop()
            false
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        val st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertNull(st.error)
    }

    // Guard for existing behaviour: the slideshow cancels its own cast callback on stop. The
    // MainActivity half (cancelling the executeCast job) has no JVM seam and is not covered here.
    @Test
    fun stopDuringTvCast_cancelsTheCastInFlight() = runTest {
        val store = configuredStore(count = 2, initialInterval = SlideInterval.SEC_5)
        val items = store.queue.items
        val owner = TestLifecycleOwner()
        val neverCompletes = CompletableDeferred<Boolean>()
        var castCancelled = false
        PhotoSlideshow.bindCaster(owner) {
            try {
                neverCompletes.await()
            } catch (ce: CancellationException) {
                castCancelled = true
                throw ce
            }
        }
        PhotoSlideshow.startTv(items[0].entryId)
        runCurrent()
        assertFalse(castCancelled)

        PhotoSlideshow.stop()
        runCurrent()
        assertTrue(castCancelled)
        val st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertNull(st.error)
    }

    // Guard for existing behaviour (startTv's no-caster early return).
    @Test
    fun startTvWithoutCaster_stopsSilently() = runTest {
        // configure() clears any caster bound by an earlier test.
        val store = configuredStore(count = 2, initialInterval = SlideInterval.SEC_5)
        PhotoSlideshow.startTv(store.queue.items[0].entryId)
        runCurrent()
        val st = PhotoSlideshow.state.value
        assertEquals(SlideTarget.NONE, st.target)
        assertFalse(st.running)
        assertNull(st.error)
    }
}
