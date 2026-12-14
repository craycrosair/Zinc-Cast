package com.zinccast.app.core.queue

import com.zinccast.app.core.PlaylistFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

sealed class QueueLoad {
    object Loading : QueueLoad()
    data class Ready(val queue: MediaQueue, val recovered: Boolean = false) : QueueLoad()
    data class Failed(val message: String) : QueueLoad()
}

/**
 * Crash-safe, single-writer persistent store for a single [QueueKind].
 *
 * Mutations are submitted via [update] from the owner (main) thread, or via
 * [updateAwait] which awaits initial load and dispatches onto the owner scope.
 * Saves are conflated on [io] so at most one save is running and one is pending
 * with the latest queue snapshot.
 */
class QueueStore(
    val kind: QueueKind,
    private val fs: PlaylistFs,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val lock = Any()
    private val ownerContext: CoroutineContext =
        scope.coroutineContext[ContinuationInterceptor] ?: Dispatchers.Default

    private val _state = MutableStateFlow<QueueLoad>(QueueLoad.Loading)
    val state: StateFlow<QueueLoad> = _state.asStateFlow()

    private val _saveFailed = MutableStateFlow(false)
    val saveFailed: StateFlow<Boolean> = _saveFailed.asStateFlow()

    private var currentQueue: MediaQueue = MediaQueue(kind)
    val queue: MediaQueue
        get() = synchronized(lock) { currentQueue }

    private var loaded = false
    private var loadFailed = false
    private var recoveredFlag = false
    private var loadJob: Job? = null
    private val pendingOps = ArrayList<(MediaQueue) -> QueueResult>()

    private var pendingSaveQueue: MediaQueue? = null
    private var saveActive = false
    private var lastSavedRevision = -1L

    fun load(): Job {
        synchronized(lock) {
            return loadLocked()
        }
    }

    private fun loadLocked(): Job {
        loadJob?.takeUnless { it.isCancelled }?.let { return it }
        loadFailed = false
        _state.value = QueueLoad.Loading
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val outcome = withContext(io) { performLoadOnIo() }
            finishLoad(outcome)
        }
        loadJob = job
        job.start()
        return job
    }

    suspend fun awaitLoaded(): MediaQueue {
        load().join()
        return queue
    }

    fun update(op: (MediaQueue) -> QueueResult): QueueResult.Reason? {
        synchronized(lock) {
            if (loadFailed) {
                return QueueResult.Reason.LOAD_FAILED
            }
            if (!loaded) {
                pendingOps.add(op)
                return QueueResult.Reason.PENDING
            }
            return applyOpLocked(op)
        }
    }

    suspend fun updateAwait(op: (MediaQueue) -> QueueResult): QueueResult.Reason? {
        while (true) {
            val jobToAwait: Job? = synchronized(lock) {
                when {
                    loadFailed -> return QueueResult.Reason.LOAD_FAILED
                    loaded -> null
                    else -> loadLocked()
                }
            }
            if (jobToAwait != null) {
                jobToAwait.join()
                if (jobToAwait.isCancelled) {
                    throw CancellationException("Queue load cancelled")
                }
                continue
            }
            return withContext(ownerContext) {
                synchronized(lock) {
                    applyOpLocked(op)
                }
            }
        }
    }

    private fun applyOpLocked(op: (MediaQueue) -> QueueResult): QueueResult.Reason? {
        return when (val result = op(currentQueue)) {
            is QueueResult.Ok -> {
                currentQueue = result.queue
                _state.value = QueueLoad.Ready(result.queue, recovered = recoveredFlag)
                scheduleSaveLocked(result.queue)
                null
            }
            is QueueResult.Rejected -> result.reason
        }
    }

    fun clearRecoveredNotice() {
        synchronized(lock) {
            if (!loaded || !recoveredFlag) return
            recoveredFlag = false
            val cur = _state.value
            if (cur is QueueLoad.Ready && cur.recovered) {
                _state.value = QueueLoad.Ready(cur.queue, recovered = false)
            }
        }
    }

    private fun finishLoad(outcome: LoadOutcome) {
        synchronized(lock) {
            when (outcome) {
                is LoadOutcome.Ready -> {
                    loaded = true
                    loadFailed = false
                    lastSavedRevision = outcome.savedRevision
                    recoveredFlag = outcome.recovered

                    var q = outcome.queue
                    var changed = false
                    for (op in pendingOps) {
                        when (val result = op(q)) {
                            is QueueResult.Ok -> {
                                q = result.queue
                                changed = true
                            }
                            is QueueResult.Rejected -> Unit
                        }
                    }
                    pendingOps.clear()

                    currentQueue = q
                    _state.value = QueueLoad.Ready(q, recovered = recoveredFlag)
                    if (changed) {
                        scheduleSaveLocked(q)
                    }
                }
                is LoadOutcome.Failed -> {
                    loaded = false
                    loadFailed = true
                    loadJob = null
                    lastSavedRevision = -1L
                    recoveredFlag = false
                    pendingOps.clear()
                    currentQueue = MediaQueue(kind)
                    _state.value = QueueLoad.Failed(outcome.message)
                }
            }
        }
    }

    private fun scheduleSaveLocked(q: MediaQueue) {
        if (!loaded) return
        val currentPending = pendingSaveQueue
        if (currentPending == null || q.revision >= currentPending.revision) {
            pendingSaveQueue = q
        }
        if (saveActive) return
        saveActive = true
        scope.launch(io) {
            drainSaves()
        }
    }

    private fun drainSaves() {
        try {
            while (true) {
                val nextQueue = synchronized(lock) {
                    val q = pendingSaveQueue
                    pendingSaveQueue = null
                    if (q == null) {
                        saveActive = false
                        return
                    }
                    q
                }
                performSingleSave(nextQueue)
            }
        } catch (e: CancellationException) {
            synchronized(lock) { saveActive = false }
            throw e
        } catch (_: Throwable) {
            synchronized(lock) { saveActive = false }
        }
    }

    private fun performSingleSave(q: MediaQueue) {
        val alreadySaved = synchronized(lock) { q.revision <= lastSavedRevision }
        if (alreadySaved) return

        try {
            val encoded = QueueCodec.encode(q)
            fs.writeTemp(MAIN_FILE, encoded)
            if (!fs.rename(TMP_FILE, MAIN_FILE)) {
                throw IOException("Failed to rename $TMP_FILE to $MAIN_FILE")
            }
            fs.syncDir()
            synchronized(lock) {
                if (q.revision > lastSavedRevision) {
                    lastSavedRevision = q.revision
                }
            }
            _saveFailed.value = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _saveFailed.value = true
            deleteBestEffort(TMP_FILE)
        }
    }

    private fun performLoadOnIo(): LoadOutcome {
        val mainTooLarge: Boolean
        val tmpTooLarge: Boolean
        val mainBytes: ByteArray?
        val tmpBytes: ByteArray?
        try {
            val mainLen = fs.length(MAIN_FILE)
            mainTooLarge = mainLen > QueueCodec.MAX_ENCODED_BYTES
            mainBytes = if (mainTooLarge) null else fs.read(MAIN_FILE)

            val tmpLen = fs.length(TMP_FILE)
            tmpTooLarge = tmpLen > QueueCodec.MAX_ENCODED_BYTES
            tmpBytes = if (tmpTooLarge) null else fs.read(TMP_FILE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return LoadOutcome.Failed(
                queue = MediaQueue(kind),
                message = LOAD_ERROR_MESSAGE,
            )
        }

        val mainPresent = mainTooLarge || mainBytes != null
        val tmpPresent = tmpTooLarge || tmpBytes != null
        val mainQueue = mainBytes?.let { QueueCodec.decode(it, kind) }
        val tmpQueue = tmpBytes?.let { QueueCodec.decode(it, kind) }

        return when {
            mainQueue != null && tmpQueue != null -> {
                if (tmpQueue.revision > mainQueue.revision) {
                    val renamed = finishTmpRenameBestEffort()
                    LoadOutcome.Ready(
                        queue = tmpQueue,
                        recovered = false,
                        savedRevision = if (renamed) tmpQueue.revision else mainQueue.revision,
                    )
                } else {
                    deleteBestEffort(TMP_FILE)
                    LoadOutcome.Ready(
                        queue = mainQueue,
                        recovered = false,
                        savedRevision = mainQueue.revision,
                    )
                }
            }
            mainQueue == null && tmpQueue != null -> {
                val renamed = finishTmpRenameBestEffort()
                LoadOutcome.Ready(
                    queue = tmpQueue,
                    recovered = false,
                    savedRevision = if (renamed) tmpQueue.revision else -1L,
                )
            }
            mainQueue != null -> {
                if (tmpPresent) {
                    deleteBestEffort(TMP_FILE)
                }
                LoadOutcome.Ready(
                    queue = mainQueue,
                    recovered = false,
                    savedRevision = mainQueue.revision,
                )
            }
            else -> {
                if (tmpPresent) {
                    deleteBestEffort(TMP_FILE)
                }
                if (mainPresent) {
                    quarantineMainBestEffort()
                    LoadOutcome.Ready(
                        queue = MediaQueue(kind),
                        recovered = true,
                        savedRevision = -1L,
                    )
                } else {
                    LoadOutcome.Ready(
                        queue = MediaQueue(kind),
                        recovered = false,
                        savedRevision = -1L,
                    )
                }
            }
        }
    }

    private fun finishTmpRenameBestEffort(): Boolean {
        return try {
            val renamed = fs.rename(TMP_FILE, MAIN_FILE)
            if (renamed) {
                fs.syncDir()
            }
            renamed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    private fun quarantineMainBestEffort() {
        try {
            if (!fs.rename(MAIN_FILE, CORRUPT_FILE)) {
                fs.delete(CORRUPT_FILE)
                fs.rename(MAIN_FILE, CORRUPT_FILE)
            }
            fs.syncDir()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Best-effort quarantine; never throw out of load.
        }
    }

    private fun deleteBestEffort(name: String) {
        try {
            fs.delete(name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Best-effort cleanup.
        }
    }

    private sealed class LoadOutcome {
        abstract val queue: MediaQueue
        abstract val recovered: Boolean
        abstract val savedRevision: Long

        data class Ready(
            override val queue: MediaQueue,
            override val recovered: Boolean,
            override val savedRevision: Long,
        ) : LoadOutcome()

        data class Failed(
            override val queue: MediaQueue,
            val message: String,
        ) : LoadOutcome() {
            override val recovered: Boolean = false
            override val savedRevision: Long = -1L
        }
    }

    companion object {
        const val MAIN_FILE = "queue.bin"
        const val TMP_FILE = "queue.bin.tmp"
        const val CORRUPT_FILE = "queue.bin.corrupt"
        private const val LOAD_ERROR_MESSAGE = "Unable to read saved queue."
    }
}

/**
 * Holds the three independent [QueueStore] instances (Music, Videos, Photos).
 */
class QueueRepository(stores: Map<QueueKind, QueueStore>) {
    private val storesByKind: Map<QueueKind, QueueStore> = QueueKind.entries.associateWith { kind ->
        val store = requireNotNull(stores[kind]) { "Missing QueueStore for $kind" }
        require(store.kind == kind) { "QueueStore kind mismatch for $kind: ${store.kind}" }
        store
    }

    fun store(kind: QueueKind): QueueStore = storesByKind.getValue(kind)

    fun loadAll() {
        for (kind in QueueKind.entries) {
            storesByKind.getValue(kind).load()
        }
    }

    companion object {
        fun create(
            baseDirFsFactory: (QueueKind) -> PlaylistFs,
            scope: CoroutineScope,
            ioFactory: () -> CoroutineDispatcher,
        ): QueueRepository {
            val map = QueueKind.entries.associateWith { kind ->
                QueueStore(
                    kind = kind,
                    fs = baseDirFsFactory(kind),
                    scope = scope,
                    io = ioFactory(),
                )
            }
            return QueueRepository(map)
        }
    }
}
