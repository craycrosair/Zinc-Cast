package com.zinccast.app.media

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.PhotoLibrary
import com.zinccast.app.core.SlideInterval
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Playback destination for [PhotoSlideshow]. */
enum class SlideTarget { NONE, PHONE, TV }

/** Immutable snapshot of [PhotoSlideshow] state observed by the viewer and Photos UI. */
data class SlideState(
    val target: SlideTarget = SlideTarget.NONE,
    val running: Boolean = false,
    val entryId: Long = 0L,
    val index: Int = -1,
    val count: Int = 0,
    val interval: SlideInterval = SlideInterval.SEC_5,
    val loop: Boolean = false,
    /** Slides play in a shuffled order for each run (the Photos queue keeps its own order). */
    val shuffle: Boolean = false,
    val error: String? = null,
)

/**
 * Process-scoped main-thread controller for photo slideshows on the phone or cast to a TV.
 * Uses the PHOTOS [QueueStore] order, persists [SlideInterval] via prefs, and keeps at most
 * one active timer coroutine.
 */
object PhotoSlideshow {
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(SlideState())
    val state: StateFlow<SlideState> = _state.asStateFlow()

    private var appRef: ZincApplication? = null
    private var storeRef: QueueStore? = null
    private var persistInterval: ((SlideInterval) -> Unit)? = null
    private var persistShuffle: ((Boolean) -> Unit)? = null
    /** Entry ids in this run's shuffled order; null = queue order. */
    private var shuffleOrder: List<Long>? = null
    private var slidesSource: List<QueueItem>? = null
    private var slidesOrder: List<Long>? = null
    private var slidesCache: List<QueueItem> = emptyList()

    private var storeObserverJob: Job? = null
    private var slideshowJob: Job? = null
    private var boundOwner: LifecycleOwner? = null
    private var boundLifecycle: Lifecycle? = null
    private var boundObserver: LifecycleEventObserver? = null
    private var boundCast: (suspend (QueueItem) -> Boolean)? = null
    private var lastCastEntryId: Long = 0L
    private var castInFlight: Boolean = false
    private val sessionUnavailableIds = HashSet<Long>()

    fun init(app: ZincApplication) {
        if (appRef === app && storeRef != null) return
        configure(
            store = app.queues.store(QueueKind.PHOTOS),
            initialInterval = SlideInterval.fromName(app.prefs.photoInterval),
            onIntervalPersist = { interval -> app.prefs.photoInterval = interval.name },
            initialShuffle = app.prefs.photoShuffle,
            onShufflePersist = { on -> app.prefs.photoShuffle = on },
        )
        appRef = app
    }

    internal fun configure(
        store: QueueStore,
        initialInterval: SlideInterval = SlideInterval.SEC_5,
        onIntervalPersist: (SlideInterval) -> Unit = {},
        initialShuffle: Boolean = false,
        onShufflePersist: (Boolean) -> Unit = {},
        dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ) {
        slideshowJob?.cancel()
        slideshowJob = null
        storeObserverJob?.cancel()
        storeObserverJob = null
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + dispatcher)

        clearCasterBinding()
        lastCastEntryId = 0L
        castInFlight = false
        sessionUnavailableIds.clear()

        storeRef = store
        persistInterval = onIntervalPersist
        persistShuffle = onShufflePersist
        shuffleOrder = null

        val initialLoop = store.queue.repeat == RepeatMode.ALL
        val initialCount = store.queue.items.size
        _state.value = SlideState(
            interval = initialInterval,
            loop = initialLoop,
            shuffle = initialShuffle,
            count = initialCount,
        )

        storeObserverJob = scope.launch {
            store.state.collect { load ->
                onStoreLoad(load)
            }
        }
    }

    /**
     * Binds the TV cast handler to [owner]'s lifecycle so [PhotoSlideshow] never retains a
     * destroyed Activity. Automatically clears the binding and stops TV mode on `ON_DESTROY`.
     */
    fun bindCaster(owner: LifecycleOwner, cast: suspend (QueueItem) -> Boolean) {
        val lifecycle = owner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) return
        clearCasterBinding()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && boundOwner === owner) {
                clearCasterBinding()
                if (_state.value.target == SlideTarget.TV) {
                    stop()
                }
            }
        }
        boundOwner = owner
        boundLifecycle = lifecycle
        boundObserver = observer
        boundCast = cast
        lifecycle.addObserver(observer)
    }

    /** Stops TV slideshow mode when casting ends on the TV side. */
    fun onRemoteEnded() {
        if (_state.value.target == SlideTarget.TV) {
            stop()
        }
    }

    private fun clearCasterBinding() {
        val prevLifecycle = boundLifecycle
        val prevObserver = boundObserver
        if (prevLifecycle != null && prevObserver != null) {
            prevLifecycle.removeObserver(prevObserver)
        }
        boundOwner = null
        boundLifecycle = null
        boundObserver = null
        boundCast = null
    }

    fun startPhone(startEntryId: Long) {
        val store = storeRef ?: return
        slideshowJob?.cancel()
        slideshowJob = null
        lastCastEntryId = 0L
        castInFlight = false
        sessionUnavailableIds.clear()

        val load = store.state.value
        if (load is QueueLoad.Failed) {
            stopWithError("Couldn't load your photos")
            return
        }
        if (load is QueueLoad.Ready) {
            beginPhoneFromQueue(load.queue, startEntryId)
            return
        }

        slideshowJob = scope.launch {
            val loaded = store.awaitLoaded()
            if (store.state.value is QueueLoad.Failed) {
                stopWithError("Couldn't load your photos")
                return@launch
            }
            beginPhoneFromQueue(loaded, startEntryId)
        }
    }

    fun startTv(startEntryId: Long) {
        val store = storeRef ?: return
        if (boundCast == null) {
            stop()
            return
        }
        slideshowJob?.cancel()
        slideshowJob = null
        lastCastEntryId = 0L
        castInFlight = false
        sessionUnavailableIds.clear()

        val load = store.state.value
        if (load is QueueLoad.Failed) {
            stopWithError("Couldn't load your photos")
            return
        }
        if (load is QueueLoad.Ready) {
            beginTvFromQueue(load.queue, startEntryId)
            return
        }

        slideshowJob = scope.launch {
            val loaded = store.awaitLoaded()
            if (store.state.value is QueueLoad.Failed) {
                stopWithError("Couldn't load your photos")
                return@launch
            }
            beginTvFromQueue(loaded, startEntryId)
        }
    }

    fun pause() {
        val cur = _state.value
        if (cur.target == SlideTarget.NONE || !cur.running) return
        slideshowJob?.cancel()
        slideshowJob = null
        castInFlight = false
        _state.value = cur.copy(running = false)
    }

    fun resume() {
        val cur = _state.value
        if (cur.target == SlideTarget.NONE || cur.running) return
        val q = storeRef?.queue
        if (q == null || slides(q).isEmpty()) {
            stop()
            return
        }
        val idx = resolveIndex(slides(q), cur.entryId, cur.index)
        val item = slides(q)[idx]
        _state.value = cur.copy(
            running = true,
            entryId = item.entryId,
            index = idx,
            count = slides(q).size,
            loop = q.repeat == RepeatMode.ALL,
            error = null,
        )
        when (cur.target) {
            SlideTarget.PHONE -> launchPhoneLoop()
            SlideTarget.TV -> {
                if (boundCast == null) {
                    stop()
                } else {
                    launchTvLoop(item, castCurrentFirst = lastCastEntryId != item.entryId)
                }
            }
            SlideTarget.NONE -> Unit
        }
    }

    fun next() {
        step(forward = true)
    }

    fun previous() {
        step(forward = false)
    }

    fun stop() {
        slideshowJob?.cancel()
        slideshowJob = null
        lastCastEntryId = 0L
        castInFlight = false
        sessionUnavailableIds.clear()
        val q = storeRef?.queue
        _state.value = _state.value.copy(
            target = SlideTarget.NONE,
            running = false,
            entryId = 0L,
            index = -1,
            count = q?.items?.size ?: 0,
            loop = q?.repeat == RepeatMode.ALL,
            error = null,
        )
    }

    /** Applies from the next start; a running slideshow keeps its order. */
    fun setShuffle(on: Boolean) {
        persistShuffle?.invoke(on)
        val cur = _state.value
        if (cur.shuffle != on) _state.value = cur.copy(shuffle = on)
    }

    fun setInterval(interval: SlideInterval) {
        persistInterval?.invoke(interval)
        val cur = _state.value
        if (cur.interval == interval && cur.error == null) return
        _state.value = cur.copy(interval = interval, error = null)
        if (!cur.running) return
        when (cur.target) {
            SlideTarget.PHONE -> launchPhoneLoop()
            SlideTarget.TV -> {
                if (!castInFlight) {
                    if (boundCast == null) return
                    val q = storeRef?.queue ?: return
                    val idx = resolveIndexOrNull(slides(q), cur.entryId, cur.index) ?: return
                    val item = slides(q)[idx]
                    launchTvLoop(item, castCurrentFirst = lastCastEntryId != item.entryId)
                }
            }
            SlideTarget.NONE -> Unit
        }
    }

    fun setLoop(loop: Boolean) {
        val mode = if (loop) RepeatMode.ALL else RepeatMode.OFF
        storeRef?.update { QueueOps.setRepeat(it, mode) }
        _state.value = _state.value.copy(loop = loop, error = null)
    }

    /** Updates the tracked slide when the user manually pages during a phone slideshow. */
    fun syncToEntry(entryId: Long) {
        val cur = _state.value
        if (cur.target != SlideTarget.PHONE) return
        val q = storeRef?.queue ?: return
        val idx = slides(q).indexOfFirst { it.entryId == entryId }
        if (idx < 0) return
        if (cur.entryId == entryId && cur.index == idx) return
        _state.value = cur.copy(
            entryId = entryId,
            index = idx,
            count = slides(q).size,
            loop = q.repeat == RepeatMode.ALL,
        )
        if (cur.running) {
            launchPhoneLoop()
        }
    }

    /** Skips an unreadable slide during a running phone slideshow; stops if none are available. */
    fun reportUnavailable(entryId: Long) {
        sessionUnavailableIds.add(entryId)
        val cur = _state.value
        if (cur.target != SlideTarget.PHONE || !cur.running || cur.entryId != entryId) return
        val q = storeRef?.queue
        if (q == null || slides(q).isEmpty()) {
            stop()
            return
        }
        val curIdx = resolveIndex(slides(q), cur.entryId, cur.index)
        val nextItem = findNextAvailable(q, curIdx)
        if (nextItem == null) {
            stop()
            return
        }
        val (nextIdx, item) = nextItem
        _state.value = cur.copy(
            entryId = item.entryId,
            index = nextIdx,
            count = slides(q).size,
            loop = q.repeat == RepeatMode.ALL,
        )
        launchPhoneLoop()
    }

    fun reportAvailable(entryId: Long) {
        sessionUnavailableIds.remove(entryId)
    }

    fun clearError() {
        if (_state.value.error != null) {
            _state.value = _state.value.copy(error = null)
        }
    }

    private fun beginPhoneFromQueue(q: MediaQueue, startEntryId: Long) {
        newRunOrder(q, startEntryId)
        if (slides(q).isEmpty()) {
            stop()
            return
        }
        val idx = resolveStartIndex(q, startEntryId)
        val item = slides(q)[idx]
        _state.value = _state.value.copy(
            target = SlideTarget.PHONE,
            running = true,
            entryId = item.entryId,
            index = idx,
            count = slides(q).size,
            loop = q.repeat == RepeatMode.ALL,
            error = null,
        )
        launchPhoneLoop()
    }

    private fun beginTvFromQueue(
        q: MediaQueue,
        startEntryId: Long,
    ) {
        newRunOrder(q, startEntryId)
        if (slides(q).isEmpty() || boundCast == null) {
            stop()
            return
        }
        val idx = resolveStartIndex(q, startEntryId)
        val item = slides(q)[idx]
        _state.value = _state.value.copy(
            target = SlideTarget.TV,
            running = true,
            entryId = item.entryId,
            index = idx,
            count = slides(q).size,
            loop = q.repeat == RepeatMode.ALL,
            error = null,
        )
        launchTvLoop(item, castCurrentFirst = true)
    }

    private fun step(forward: Boolean) {
        val cur = _state.value
        if (cur.target == SlideTarget.NONE) return
        val q = storeRef?.queue
        if (q == null || slides(q).isEmpty()) {
            stop()
            return
        }
        val curIdx = resolveIndex(slides(q), cur.entryId, cur.index)
        val loop = q.repeat == RepeatMode.ALL
        val targetIdx = if (forward) {
            PhotoLibrary.nextIndex(curIdx, slides(q).size, loop)
        } else {
            PhotoLibrary.prevIndex(curIdx, slides(q).size, loop)
        } ?: return

        val item = slides(q)[targetIdx]
        _state.value = cur.copy(
            entryId = item.entryId,
            index = targetIdx,
            count = slides(q).size,
            loop = loop,
            error = null,
        )
        when (cur.target) {
            SlideTarget.PHONE -> if (cur.running) launchPhoneLoop()
            SlideTarget.TV -> {
                if (boundCast == null) {
                    stop()
                } else {
                    launchTvLoop(item, castCurrentFirst = true)
                }
            }
            SlideTarget.NONE -> Unit
        }
    }

    private fun launchPhoneLoop() {
        slideshowJob?.cancel()
        slideshowJob = scope.launch {
            while (isActive) {
                val intervalMs = _state.value.interval.ms
                delay(intervalMs)
                val cur = _state.value
                if (!isActive || cur.target != SlideTarget.PHONE || !cur.running) break
                val q = storeRef?.queue
                if (q == null || slides(q).isEmpty()) {
                    stop()
                    break
                }
                val curIdx = resolveIndex(slides(q), cur.entryId, cur.index)
                val next = findNextAvailable(q, curIdx)
                if (next == null) {
                    stop()
                    break
                }
                val (nextIdx, item) = next
                _state.value = cur.copy(
                    entryId = item.entryId,
                    index = nextIdx,
                    count = slides(q).size,
                    loop = q.repeat == RepeatMode.ALL,
                )
            }
        }
    }

    private fun launchTvLoop(
        initialItem: QueueItem,
        castCurrentFirst: Boolean,
    ) {
        slideshowJob?.cancel()
        slideshowJob = scope.launch {
            if (castCurrentFirst) {
                val ok = runTvCast(initialItem)
                if (!ok) {
                    if (stillRunningOnTv()) stopWithError(TV_CAST_ERROR)
                    return@launch
                }
                lastCastEntryId = initialItem.entryId
            }

            while (isActive && _state.value.target == SlideTarget.TV && _state.value.running) {
                delay(_state.value.interval.ms)
                val cur = _state.value
                if (!isActive || cur.target != SlideTarget.TV || !cur.running) break
                val q = storeRef?.queue
                if (q == null || slides(q).isEmpty()) {
                    stop()
                    break
                }
                val curIdx = resolveIndex(slides(q), cur.entryId, cur.index)
                val nextIdx = PhotoLibrary.nextIndex(curIdx, slides(q).size, q.repeat == RepeatMode.ALL)
                if (nextIdx == null) {
                    stop()
                    break
                }
                val nextItem = slides(q)[nextIdx]
                _state.value = cur.copy(
                    entryId = nextItem.entryId,
                    index = nextIdx,
                    count = slides(q).size,
                    loop = q.repeat == RepeatMode.ALL,
                )
                val ok = runTvCast(nextItem)
                if (!ok) {
                    if (stillRunningOnTv()) stopWithError(TV_CAST_ERROR)
                    return@launch
                }
                lastCastEntryId = nextItem.entryId
            }
        }
    }

    /**
     * False when the cast callback already ended TV mode (e.g. no TV selected → stop()) or this loop
     * was cancelled: that is a silent stop, not a cast failure.
     */
    private fun CoroutineScope.stillRunningOnTv(): Boolean =
        isActive && _state.value.target == SlideTarget.TV && _state.value.running

    private suspend fun runTvCast(item: QueueItem): Boolean {
        val cast = boundCast ?: return false
        castInFlight = true
        return try {
            cast(item)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        } finally {
            castInFlight = false
        }
    }

    private fun onStoreLoad(load: QueueLoad) {
        when (load) {
            is QueueLoad.Loading -> Unit
            is QueueLoad.Failed -> {
                if (_state.value.target != SlideTarget.NONE) {
                    stopWithError("Couldn't load your photos")
                }
            }
            is QueueLoad.Ready -> {
                val q = load.queue
                val loop = q.repeat == RepeatMode.ALL
                val cur = _state.value
                if (cur.target == SlideTarget.NONE) {
                    _state.value = cur.copy(count = slides(q).size, loop = loop)
                    return
                }
                if (slides(q).isEmpty()) {
                    stop()
                    return
                }
                val validIds = slides(q).mapTo(HashSet(slides(q).size)) { it.entryId }
                sessionUnavailableIds.retainAll(validIds)

                val existingIdx = slides(q).indexOfFirst { it.entryId == cur.entryId }
                if (existingIdx >= 0) {
                    _state.value = cur.copy(
                        index = existingIdx,
                        count = slides(q).size,
                        loop = loop,
                    )
                } else {
                    val nearestIdx = cur.index.coerceIn(0, slides(q).lastIndex)
                    val replacement = slides(q)[nearestIdx]
                    _state.value = cur.copy(
                        entryId = replacement.entryId,
                        index = nearestIdx,
                        count = slides(q).size,
                        loop = loop,
                    )
                    when (cur.target) {
                        SlideTarget.PHONE -> if (cur.running) launchPhoneLoop()
                        SlideTarget.TV -> {
                            if (boundCast != null && cur.running) {
                                launchTvLoop(replacement, castCurrentFirst = true)
                            }
                        }
                        SlideTarget.NONE -> Unit
                    }
                }
            }
        }
    }

    private fun stopWithError(message: String) {
        slideshowJob?.cancel()
        slideshowJob = null
        lastCastEntryId = 0L
        castInFlight = false
        sessionUnavailableIds.clear()
        val q = storeRef?.queue
        _state.value = _state.value.copy(
            target = SlideTarget.NONE,
            running = false,
            entryId = 0L,
            index = -1,
            count = q?.items?.size ?: 0,
            loop = q?.repeat == RepeatMode.ALL,
            error = message,
        )
    }

    private fun findNextAvailable(q: MediaQueue, fromIdx: Int): Pair<Int, QueueItem>? {
        val size = slides(q).size
        if (size == 0) return null
        val loop = q.repeat == RepeatMode.ALL
        var cursor = fromIdx
        repeat(size) {
            val nextIdx = PhotoLibrary.nextIndex(cursor, size, loop) ?: return null
            val item = slides(q)[nextIdx]
            if (item.entryId !in sessionUnavailableIds) {
                return nextIdx to item
            }
            if (nextIdx == fromIdx) return null
            cursor = nextIdx
        }
        return null
    }

    /** Fixes this run's order: queue order, or (shuffle on) a random order starting at [startEntryId]. */
    private fun newRunOrder(q: MediaQueue, startEntryId: Long) {
        shuffleOrder = if (_state.value.shuffle) shuffledOrder(q.items.map { it.entryId }, startEntryId) else null
    }

    /** A random permutation of [ids]; [startId] (when present) comes first. */
    internal fun shuffledOrder(ids: List<Long>, startId: Long, random: Random = Random.Default): List<Long> {
        val rest = ids.filter { it != startId }.shuffled(random)
        return if (startId > 0L && startId in ids) listOf(startId) + rest else rest
    }

    /**
     * The slides in play order: the queue, or this run's shuffled order. Entries removed from the queue
     * drop out; entries added during the run follow, in queue order. Cached per queue snapshot.
     */
    private fun slides(q: MediaQueue): List<QueueItem> {
        val order = shuffleOrder ?: return q.items
        if (slidesSource === q.items && slidesOrder === order) return slidesCache
        val byId = q.items.associateBy { it.entryId }
        val inOrder = order.mapNotNull { byId[it] }
        val known = order.toHashSet()
        val result = inOrder + q.items.filter { it.entryId !in known }
        slidesSource = q.items; slidesOrder = order; slidesCache = result
        return result
    }

    private fun resolveStartIndex(q: MediaQueue, startEntryId: Long): Int {
        val found = if (startEntryId > 0L) slides(q).indexOfFirst { it.entryId == startEntryId } else -1
        return if (found >= 0) found else 0
    }

    private fun resolveIndex(items: List<QueueItem>, entryId: Long, fallbackIndex: Int): Int {
        val byId = items.indexOfFirst { it.entryId == entryId }
        return if (byId >= 0) byId else fallbackIndex.coerceIn(0, items.lastIndex)
    }

    private fun resolveIndexOrNull(items: List<QueueItem>, entryId: Long, fallbackIndex: Int): Int? {
        if (items.isEmpty()) return null
        return resolveIndex(items, entryId, fallbackIndex)
    }

    private const val TV_CAST_ERROR = "Couldn't cast photo to TV"
}
