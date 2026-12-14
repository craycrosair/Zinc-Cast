package com.zinccast.app

import com.zinccast.app.core.PlaylistFs
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueCodec
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueRepository
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class QueueStoreTest {

    private class FaultFs(private val kindForDecoding: QueueKind = QueueKind.MUSIC) : PlaylistFs {
        val files: MutableMap<String, ByteArray> = Collections.synchronizedMap(LinkedHashMap())
        val opLog: MutableList<String> = Collections.synchronizedList(ArrayList())
        val committedRevisions: MutableList<Long> = Collections.synchronizedList(ArrayList())

        val lengthOverrides: MutableMap<String, Long> = Collections.synchronizedMap(HashMap())
        val throwOnReadNames: MutableSet<String> = Collections.synchronizedSet(HashSet())

        var failRead = false
        var readThrowable: Throwable? = null
        var failWriteTemp = false
        var failRename = false
        var onWriteTemp: (() -> Unit)? = null
        var onCommitRevision: ((Long) -> Unit)? = null

        @Synchronized
        override fun list(): List<String> {
            opLog.add("list")
            return files.keys.toList()
        }

        @Synchronized
        override fun exists(name: String): Boolean {
            opLog.add("exists $name")
            return files.containsKey(name)
        }

        @Synchronized
        override fun length(name: String): Long {
            opLog.add("length $name")
            lengthOverrides[name]?.let { return it }
            return files[name]?.size?.toLong() ?: -1L
        }

        @Synchronized
        override fun lastModified(name: String): Long {
            opLog.add("lastModified $name")
            return if (files.containsKey(name)) 1000L else -1L
        }

        @Synchronized
        override fun read(name: String): ByteArray? {
            opLog.add("read $name")
            if (name in throwOnReadNames) throw AssertionError("read($name) must not be called")
            readThrowable?.let { throw it }
            if (failRead) throw IOException("simulated read failure for $name")
            return files[name]?.copyOf()
        }

        @Synchronized
        override fun openRead(name: String): InputStream? {
            opLog.add("openRead $name")
            if (failRead) return null
            val bytes = files[name]?.copyOf() ?: return null
            return ByteArrayInputStream(bytes)
        }

        override fun writeTemp(name: String, bytes: ByteArray) {
            opLog.add("writeTemp $name")
            onWriteTemp?.invoke()
            synchronized(this) {
                if (failWriteTemp) throw IOException("simulated writeTemp failure for $name")
                files["$name.tmp"] = bytes.copyOf()
            }
        }

        @Synchronized
        override fun rename(from: String, to: String): Boolean {
            opLog.add("rename $from->$to")
            if (failRename) return false
            val bytes = files.remove(from) ?: return false
            files[to] = bytes
            if (to == QueueStore.MAIN_FILE) {
                QueueCodec.decode(bytes, kindForDecoding)?.let { decoded ->
                    committedRevisions.add(decoded.revision)
                    onCommitRevision?.invoke(decoded.revision)
                }
            }
            return true
        }

        @Synchronized
        override fun delete(name: String): Boolean {
            opLog.add("delete $name")
            files.remove(name)
            return true
        }

        @Synchronized
        override fun syncDir(): Boolean {
            opLog.add("syncDir")
            return true
        }
    }

    private fun item(
        kind: QueueKind = QueueKind.MUSIC,
        idx: Int = 1,
        title: String = "Track $idx",
    ) = QueueItem(
        entryId = 0L,
        kind = kind,
        uri = "content://media/${kind.fileKey}/$idx",
        title = title,
        mime = if (kind == QueueKind.PHOTOS) "image/jpeg" else "audio/mpeg",
        durationMs = if (kind == QueueKind.PHOTOS) 0L else 10_000L * idx,
        mediaId = idx.toLong(),
    )

    @Test
    fun freshEmptyStoreLoadsIdempotentlyWithoutCreatingFiles() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.MUSIC, fs, this, io)

        assertEquals(QueueLoad.Loading, store.state.value)
        assertEquals(MediaQueue(QueueKind.MUSIC), store.queue)
        assertFalse(store.saveFailed.value)

        val job1 = store.load()
        val job2 = store.load()
        assertSame(job1, job2)

        val loaded = store.awaitLoaded()
        assertEquals(MediaQueue(QueueKind.MUSIC), loaded)
        assertEquals(QueueLoad.Ready(MediaQueue(QueueKind.MUSIC), recovered = false), store.state.value)
        assertTrue(fs.files.isEmpty())
    }

    @Test
    fun mutateThenReloadIntoNewStoreRestoresIdenticalQueue() = runTest {
        val fs = FaultFs(QueueKind.VIDEOS)
        val io = StandardTestDispatcher(testScheduler)
        val store1 = QueueStore(QueueKind.VIDEOS, fs, this, io)
        store1.awaitLoaded()

        assertNull(store1.update { QueueOps.add(it, item(QueueKind.VIDEOS, 1, "One")) })
        assertNull(store1.update { QueueOps.add(it, item(QueueKind.VIDEOS, 2, "Two")) })
        assertNull(store1.update { QueueOps.playNext(it, item(QueueKind.VIDEOS, 3, "Next")) })
        assertNull(store1.update { QueueOps.move(it, 2, 0) })
        assertNull(store1.update { QueueOps.setPosition(it, 8_500L) })
        assertNull(store1.update { QueueOps.setRepeat(it, RepeatMode.ALL) })
        assertEquals(QueueResult.Reason.NOT_FOUND, store1.update { QueueOps.remove(it, 999L) })

        val expected = store1.queue
        advanceUntilIdle()

        assertFalse(store1.saveFailed.value)
        assertTrue(fs.files.containsKey(QueueStore.MAIN_FILE))
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))

        val store2 = QueueStore(QueueKind.VIDEOS, fs, this, io)
        val restored = store2.awaitLoaded()
        assertEquals(expected, restored)
        assertEquals(QueueLoad.Ready(expected, recovered = false), store2.state.value)
    }

    @Test
    fun writeTempFailureSetsSaveFailedCleansTmpKeepsMemoryAndRecovers() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.awaitLoaded()

        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 1)) })
        advanceUntilIdle()
        val persistedRev1 = store.queue
        assertFalse(store.saveFailed.value)

        // Inject writeTemp failure
        fs.failWriteTemp = true
        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2)) })
        // No disk work synchronously on caller thread
        assertFalse(fs.opLog.lastOrNull()?.startsWith("writeTemp") == true)
        advanceUntilIdle()

        assertTrue(store.saveFailed.value)
        assertEquals(2, store.queue.size)
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))
        assertEquals(persistedRev1, QueueCodec.decode(fs.files[QueueStore.MAIN_FILE]!!, QueueKind.MUSIC))

        // Recover on next successful save
        fs.failWriteTemp = false
        assertNull(store.update { QueueOps.setPosition(it, 1_234L) })
        advanceUntilIdle()

        assertFalse(store.saveFailed.value)
        val reloaded = QueueStore(QueueKind.MUSIC, fs, this, io).awaitLoaded()
        assertEquals(store.queue, reloaded)
    }

    @Test
    fun renameReturnsFalseSetsSaveFailedCleansTmpAndRecoversOnNextSave() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.awaitLoaded()

        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 1)) })
        advanceUntilIdle()
        val persistedRev1 = store.queue

        fs.failRename = true
        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2)) })
        advanceUntilIdle()

        assertTrue(store.saveFailed.value)
        assertEquals(2, store.queue.size)
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))
        assertEquals(persistedRev1, QueueCodec.decode(fs.files[QueueStore.MAIN_FILE]!!, QueueKind.MUSIC))

        fs.failRename = false
        assertNull(store.update { QueueOps.setRepeat(it, RepeatMode.ALL) })
        advanceUntilIdle()

        assertFalse(store.saveFailed.value)
        assertEquals(store.queue, QueueStore(QueueKind.MUSIC, fs, this, io).awaitLoaded())
    }

    @Test
    fun crashAfterWriteTempBeforeRenameRecoversNewerTmpAndCompletesRename() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)

        var q1 = MediaQueue(QueueKind.MUSIC)
        q1 = (QueueOps.add(q1, item(QueueKind.MUSIC, 1, "Old")) as QueueResult.Ok).queue
        val q2 = (QueueOps.add(q1, item(QueueKind.MUSIC, 2, "Newer")) as QueueResult.Ok).queue

        fs.files[QueueStore.MAIN_FILE] = QueueCodec.encode(q1)
        fs.files[QueueStore.TMP_FILE] = QueueCodec.encode(q2)

        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        val loaded = store.awaitLoaded()
        assertEquals(q2, loaded)
        assertEquals(QueueLoad.Ready(q2, recovered = false), store.state.value)
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))
        assertEquals(q2, QueueCodec.decode(fs.files[QueueStore.MAIN_FILE]!!, QueueKind.MUSIC))
    }

    @Test
    fun tornAndStaleTmpAreIgnoredAndDeleted() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)

        val q1 = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1)) as QueueResult.Ok).queue
        val q2 = (QueueOps.add(q1, item(QueueKind.MUSIC, 2)) as QueueResult.Ok).queue

        // Torn tmp alongside valid main
        val mainBytes = QueueCodec.encode(q2)
        fs.files[QueueStore.MAIN_FILE] = mainBytes
        fs.files[QueueStore.TMP_FILE] = mainBytes.copyOf(mainBytes.size / 2)

        val store1 = QueueStore(QueueKind.MUSIC, fs, this, io)
        assertEquals(q2, store1.awaitLoaded())
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))

        // Valid stale tmp (lower revision) alongside newer main
        fs.files[QueueStore.TMP_FILE] = QueueCodec.encode(q1)
        val store2 = QueueStore(QueueKind.MUSIC, fs, this, io)
        assertEquals(q2, store2.awaitLoaded())
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))
        assertEquals(q2, QueueCodec.decode(fs.files[QueueStore.MAIN_FILE]!!, QueueKind.MUSIC))
    }

    @Test
    fun corruptMainIsQuarantinedAndRecoveredNoticeCanBeCleared() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)

        fs.files[QueueStore.MAIN_FILE] = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        fs.files[QueueStore.CORRUPT_FILE] = byteArrayOf(9, 9, 9) // single slot should be replaced

        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        val loaded = store.awaitLoaded()

        assertEquals(MediaQueue(QueueKind.MUSIC), loaded)
        assertEquals(QueueLoad.Ready(MediaQueue(QueueKind.MUSIC), recovered = true), store.state.value)
        assertFalse(fs.files.containsKey(QueueStore.MAIN_FILE))
        assertTrue(fs.files.containsKey(QueueStore.CORRUPT_FILE))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8).map { it.toByte() }, fs.files[QueueStore.CORRUPT_FILE]!!.toList())

        store.clearRecoveredNotice()
        assertEquals(QueueLoad.Ready(MediaQueue(QueueKind.MUSIC), recovered = false), store.state.value)
    }

    @Test
    fun readExceptionYieldsFailedStatePreservesDiskAndAllowsRetry() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val existing = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1, "Original")) as QueueResult.Ok).queue
        val originalBytes = QueueCodec.encode(existing)
        fs.files[QueueStore.MAIN_FILE] = originalBytes.copyOf()
        fs.failRead = true

        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        val loaded = store.awaitLoaded()

        assertEquals(MediaQueue(QueueKind.MUSIC), loaded)
        val state = store.state.value
        assertTrue("Expected Failed, got $state", state is QueueLoad.Failed)
        assertTrue((state as QueueLoad.Failed).message.isNotBlank())
        assertEquals(QueueResult.Reason.LOAD_FAILED, store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2, "Blocked")) })
        assertEquals(MediaQueue(QueueKind.MUSIC), store.queue)
        assertArrayEquals(originalBytes, fs.files[QueueStore.MAIN_FILE])
        assertFalse(fs.files.containsKey(QueueStore.CORRUPT_FILE))
        assertFalse(fs.files.containsKey(QueueStore.TMP_FILE))
        assertFalse(fs.opLog.any { it.startsWith("writeTemp") || it.startsWith("rename") || it.startsWith("delete") })

        // Make reads succeed and retry via load()
        fs.failRead = false
        val retryJob = store.load()
        assertEquals(QueueLoad.Loading, store.state.value)
        retryJob.join()

        assertEquals(QueueLoad.Ready(existing, recovered = false), store.state.value)
        assertEquals(existing, store.queue)
        assertFalse(store.saveFailed.value)

        // Mutations after successful retry persist normally
        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2, "Added")) })
        advanceUntilIdle()
        assertEquals(listOf("Original", "Added"), store.queue.items.map { it.title })
        assertEquals(store.queue, QueueStore(QueueKind.MUSIC, fs, this, io).awaitLoaded())
    }

    @Test
    fun outOfMemoryDuringReadYieldsFailedStateAndDiscardsPendingOps() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val existing = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1, "Original")) as QueueResult.Ok).queue
        val originalBytes = QueueCodec.encode(existing)
        fs.files[QueueStore.MAIN_FILE] = originalBytes.copyOf()
        fs.readThrowable = OutOfMemoryError("simulated oom")

        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.load()
        assertEquals(QueueLoad.Loading, store.state.value)

        assertEquals(QueueResult.Reason.PENDING, store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2, "PendingOp")) })
        advanceUntilIdle()

        assertTrue(store.state.value is QueueLoad.Failed)
        assertEquals(MediaQueue(QueueKind.MUSIC), store.queue)
        assertArrayEquals(originalBytes, fs.files[QueueStore.MAIN_FILE])
        assertFalse(fs.opLog.any { it.startsWith("writeTemp") || it.startsWith("rename") || it.startsWith("delete") })
        assertEquals(QueueResult.Reason.LOAD_FAILED, store.update { QueueOps.add(it, item(QueueKind.MUSIC, 3, "Blocked")) })

        // Retry after clearing error does NOT replay discarded PENDING ops
        fs.readThrowable = null
        store.load().join()
        assertEquals(QueueLoad.Ready(existing, recovered = false), store.state.value)
        assertEquals(existing, store.queue)
    }

    @Test
    fun oversizedMainAndTmpAreNotReadAndAreQuarantinedOrDeleted() = runTest {
        val io = StandardTestDispatcher(testScheduler)

        // Oversized main is quarantined without calling read(MAIN_FILE)
        val fsMain = FaultFs()
        fsMain.files[QueueStore.MAIN_FILE] = byteArrayOf(1, 2, 3)
        fsMain.lengthOverrides[QueueStore.MAIN_FILE] = QueueCodec.MAX_ENCODED_BYTES.toLong() + 1L
        fsMain.throwOnReadNames.add(QueueStore.MAIN_FILE)

        val store1 = QueueStore(QueueKind.MUSIC, fsMain, this, io)
        val loaded1 = store1.awaitLoaded()
        assertEquals(MediaQueue(QueueKind.MUSIC), loaded1)
        assertEquals(QueueLoad.Ready(MediaQueue(QueueKind.MUSIC), recovered = true), store1.state.value)
        assertFalse(fsMain.files.containsKey(QueueStore.MAIN_FILE))
        assertTrue(fsMain.files.containsKey(QueueStore.CORRUPT_FILE))
        assertFalse(fsMain.opLog.contains("read ${QueueStore.MAIN_FILE}"))

        // Oversized tmp alongside valid main is deleted without calling read(TMP_FILE)
        val fsTmp = FaultFs()
        val existing = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1, "Valid")) as QueueResult.Ok).queue
        fsTmp.files[QueueStore.MAIN_FILE] = QueueCodec.encode(existing)
        fsTmp.files[QueueStore.TMP_FILE] = byteArrayOf(4, 5, 6)
        fsTmp.lengthOverrides[QueueStore.TMP_FILE] = QueueCodec.MAX_ENCODED_BYTES.toLong() + 1L
        fsTmp.throwOnReadNames.add(QueueStore.TMP_FILE)

        val store2 = QueueStore(QueueKind.MUSIC, fsTmp, this, io)
        val loaded2 = store2.awaitLoaded()
        assertEquals(existing, loaded2)
        assertEquals(QueueLoad.Ready(existing, recovered = false), store2.state.value)
        assertFalse(fsTmp.files.containsKey(QueueStore.TMP_FILE))
        assertFalse(fsTmp.opLog.contains("read ${QueueStore.TMP_FILE}"))
    }

    @Test
    fun hundredRapidUpdatesPersistFinalStateWithoutOlderRevisionAfterNewer() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.awaitLoaded()

        fs.opLog.clear()
        for (i in 1..100) {
            assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, i)) })
        }
        // No synchronous disk work on caller thread
        assertTrue(fs.opLog.isEmpty())

        advanceUntilIdle()

        assertEquals(100, store.queue.size)
        assertEquals(100L, store.queue.revision)
        assertFalse(store.saveFailed.value)
        assertEquals(listOf(100L), fs.committedRevisions)
        assertEquals(store.queue, QueueStore(QueueKind.MUSIC, fs, this, io).awaitLoaded())
    }

    @Test
    fun concurrentInFlightConflationNeverWritesOlderRevisionAfterNewer() = runBlocking {
        val fs = FaultFs()
        val firstWriteStarted = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val rev50Committed = CountDownLatch(1)
        var first = true
        fs.onWriteTemp = {
            if (first) {
                first = false
                firstWriteStarted.countDown()
                assertTrue(releaseFirstWrite.await(5, TimeUnit.SECONDS))
            }
        }
        fs.onCommitRevision = { rev ->
            if (rev == 50L) {
                rev50Committed.countDown()
            }
        }

        val executor = Executors.newSingleThreadExecutor()
        val io = executor.asCoroutineDispatcher()
        try {
            val store = QueueStore(QueueKind.MUSIC, fs, this, io)
            store.awaitLoaded()

            // First update starts writing rev 1 and blocks inside writeTemp
            assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 1)) })
            assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))

            // Burst 2..50 while rev 1 is in-flight; all should conflate into rev 50
            for (i in 2..50) {
                assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, i)) })
            }

            releaseFirstWrite.countDown()
            assertTrue(rev50Committed.await(5, TimeUnit.SECONDS))

            assertEquals(50L, fs.committedRevisions.lastOrNull())
            assertTrue(fs.committedRevisions.size <= 2)
            for (i in 1 until fs.committedRevisions.size) {
                assertTrue(fs.committedRevisions[i] > fs.committedRevisions[i - 1])
            }
        } finally {
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun neverWritesRevisionLessThanOrEqualToLastSaved() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)
        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.awaitLoaded()

        assertNull(store.update { QueueOps.add(it, item(QueueKind.MUSIC, 1)) })
        advanceUntilIdle()
        assertEquals(listOf(1L), fs.committedRevisions)

        fs.opLog.clear()
        // Custom op keeps revision == 1 (== lastSavedRevision)
        assertNull(store.update { q -> QueueResult.Ok(q.copy(positionMs = 500L)) })
        advanceUntilIdle()

        assertEquals(500L, store.queue.positionMs)
        assertEquals(listOf(1L), fs.committedRevisions)
        assertTrue(fs.opLog.isEmpty())
    }

    @Test
    fun updatesDuringLoadingAreReplayedInOrderAndPersisted() = runTest {
        val fs = FaultFs()
        val io = StandardTestDispatcher(testScheduler)

        val initial = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1, "Initial")) as QueueResult.Ok).queue
        fs.files[QueueStore.MAIN_FILE] = QueueCodec.encode(initial)

        val store = QueueStore(QueueKind.MUSIC, fs, this, io)
        store.load()
        assertEquals(QueueLoad.Loading, store.state.value)

        assertEquals(QueueResult.Reason.PENDING, store.update { QueueOps.add(it, item(QueueKind.MUSIC, 2, "Second")) })
        assertEquals(QueueResult.Reason.PENDING, store.update { QueueOps.remove(it, 999L) }) // rejected during replay; ignored
        assertEquals(QueueResult.Reason.PENDING, store.update { QueueOps.playNext(it, item(QueueKind.MUSIC, 3, "Inserted")) })
        assertEquals(QueueResult.Reason.PENDING, store.update { QueueOps.setRepeat(it, RepeatMode.ALL) })

        val loaded = store.awaitLoaded()
        assertEquals(listOf("Initial", "Inserted", "Second"), loaded.items.map { it.title })
        assertEquals(RepeatMode.ALL, loaded.repeat)
        assertEquals(4L, loaded.revision)

        advanceUntilIdle()
        assertEquals(loaded, QueueStore(QueueKind.MUSIC, fs, this, io).awaitLoaded())
    }

    @Test
    fun updateAwaitWaitsForLoadAppliesOnOwnerDispatcherAndHandlesFailure() = runBlocking {
        val ownerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "owner-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "io-thread") }
        val ownerDispatcher = ownerExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val ownerScope = CoroutineScope(ownerDispatcher + SupervisorJob())
        try {
            // Case 1: awaits load, applies on ownerDispatcher from an IO caller, returns real outcome
            val fs = FaultFs()
            val initial = (QueueOps.add(MediaQueue(QueueKind.MUSIC), item(QueueKind.MUSIC, 1, "Initial")) as QueueResult.Ok).queue
            fs.files[QueueStore.MAIN_FILE] = QueueCodec.encode(initial)

            val store = QueueStore(QueueKind.MUSIC, fs, ownerScope, ioDispatcher)
            store.load()

            val addOutcome = withContext(ioDispatcher) {
                store.updateAwait { q ->
                    assertTrue(Thread.currentThread().name.startsWith("owner-thread"))  // coroutine debug mode appends " @coroutine#N"
                    QueueOps.add(q, item(QueueKind.MUSIC, 2, "Second"))
                }
            }
            assertNull(addOutcome)

            val missingOutcome = withContext(ioDispatcher) {
                store.updateAwait { q ->
                    assertTrue(Thread.currentThread().name.startsWith("owner-thread"))  // coroutine debug mode appends " @coroutine#N"
                    QueueOps.remove(q, 999L)
                }
            }
            assertEquals(QueueResult.Reason.NOT_FOUND, missingOutcome)
            assertEquals(listOf("Initial", "Second"), store.queue.items.map { it.title })

            // Case 2: returns LOAD_FAILED when awaiting a failing load, and when already Failed
            val failFs = FaultFs()
            val originalBytes = QueueCodec.encode(initial)
            failFs.files[QueueStore.MAIN_FILE] = originalBytes.copyOf()
            failFs.failRead = true

            val failingStore = QueueStore(QueueKind.MUSIC, failFs, ownerScope, ioDispatcher)
            val opInvoked = booleanArrayOf(false)
            val deferred = async(ioDispatcher) {
                failingStore.updateAwait { q ->
                    opInvoked[0] = true
                    QueueOps.add(q, item(QueueKind.MUSIC, 3, "Never"))
                }
            }
            assertEquals(QueueResult.Reason.LOAD_FAILED, deferred.await())
            assertFalse(opInvoked[0])

            // Already in Failed state: must return LOAD_FAILED without retrying even if failRead flips back
            failFs.failRead = false
            assertEquals(
                QueueResult.Reason.LOAD_FAILED,
                withContext(ioDispatcher) {
                    failingStore.updateAwait { q ->
                        opInvoked[0] = true
                        QueueOps.add(q, item(QueueKind.MUSIC, 3, "Never"))
                    }
                },
            )
            assertFalse(opInvoked[0])
            assertTrue(failingStore.state.value is QueueLoad.Failed)
            assertArrayEquals(originalBytes, failFs.files[QueueStore.MAIN_FILE])
        } finally {
            ownerScope.cancel()
            ownerExecutor.shutdown()
            ioExecutor.shutdown()
            ownerExecutor.awaitTermination(5, TimeUnit.SECONDS)
            ioExecutor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun repositoryCreatesThreeIndependentStores() = runTest {
        val fsByKind = QueueKind.entries.associateWith { FaultFs(it) }
        val repo = QueueRepository.create(
            baseDirFsFactory = { kind -> fsByKind.getValue(kind) },
            scope = this,
            ioFactory = { StandardTestDispatcher(testScheduler) },
        )

        repo.loadAll()
        for (kind in QueueKind.entries) {
            repo.store(kind).awaitLoaded()
        }

        val rng = Random(77L)
        val musicStore = repo.store(QueueKind.MUSIC)
        repeat(25) { step ->
            val candidate = item(QueueKind.MUSIC, step + 1)
            when (rng.nextInt(4)) {
                0 -> musicStore.update { QueueOps.add(it, candidate) }
                1 -> musicStore.update { QueueOps.setPosition(it, (step + 1) * 100L) }
                2 -> musicStore.update { QueueOps.setRepeat(it, if (step % 2 == 0) RepeatMode.ALL else RepeatMode.OFF) }
                else -> musicStore.update { QueueOps.next(it) }
            }
        }
        advanceUntilIdle()

        assertTrue(!musicStore.queue.isEmpty)
        assertTrue(fsByKind.getValue(QueueKind.MUSIC).files.containsKey(QueueStore.MAIN_FILE))

        for (other in listOf(QueueKind.VIDEOS, QueueKind.PHOTOS)) {
            assertEquals(MediaQueue(other), repo.store(other).queue)
            assertEquals(QueueLoad.Ready(MediaQueue(other), recovered = false), repo.store(other).state.value)
            assertTrue("Expected no files for $other", fsByKind.getValue(other).files.isEmpty())
            assertEquals(
                listOf(
                    "length ${QueueStore.MAIN_FILE}",
                    "read ${QueueStore.MAIN_FILE}",
                    "length ${QueueStore.TMP_FILE}",
                    "read ${QueueStore.TMP_FILE}",
                ),
                fsByKind.getValue(other).opLog,
            )
        }
    }

    @Test
    fun videosFileInMusicStoreDecodesAsInvalidAndRecoversEmpty() = runTest {
        val fs = FaultFs(QueueKind.MUSIC)
        val io = StandardTestDispatcher(testScheduler)

        val videosQueue = (QueueOps.add(
            MediaQueue(QueueKind.VIDEOS),
            item(QueueKind.VIDEOS, 1, "Video Clip"),
        ) as QueueResult.Ok).queue
        fs.files[QueueStore.MAIN_FILE] = QueueCodec.encode(videosQueue)

        val musicStore = QueueStore(QueueKind.MUSIC, fs, this, io)
        val loaded = musicStore.awaitLoaded()

        assertEquals(MediaQueue(QueueKind.MUSIC), loaded)
        assertEquals(QueueLoad.Ready(MediaQueue(QueueKind.MUSIC), recovered = true), musicStore.state.value)
        assertFalse(fs.files.containsKey(QueueStore.MAIN_FILE))
        assertTrue(fs.files.containsKey(QueueStore.CORRUPT_FILE))
    }
}
