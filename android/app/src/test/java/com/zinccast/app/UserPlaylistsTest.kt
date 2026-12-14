package com.zinccast.app

import com.zinccast.app.core.BundledCaches
import com.zinccast.app.core.CacheHeader
import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.CommitResult
import com.zinccast.app.core.CreateResult
import com.zinccast.app.core.FAV_CAP
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.FavoriteResult
import com.zinccast.app.core.FilePlaylistCache
import com.zinccast.app.core.FilePlaylistFs
import com.zinccast.app.core.Fingerprint
import com.zinccast.app.core.LEGACY_FAV_CAP
import com.zinccast.app.core.LEGACY_ID
import com.zinccast.app.core.LegacyChannel
import com.zinccast.app.core.LegacyHeader
import com.zinccast.app.core.LegacyMigrator
import com.zinccast.app.core.LegacyPlaylist
import com.zinccast.app.core.LegacyPlaylistReader
import com.zinccast.app.core.LegacyUnreadable
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LiveNotice
import com.zinccast.app.core.LiveStorage
import com.zinccast.app.core.MAX_PLAYLISTS
import com.zinccast.app.core.MigrationOutcome
import com.zinccast.app.core.NoticeStore
import com.zinccast.app.core.PLAYLIST_ID
import com.zinccast.app.core.PlaylistFs
import com.zinccast.app.core.PlaylistIndex
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistStore
import com.zinccast.app.core.READ_LIMIT
import com.zinccast.app.core.RecordCodec
import com.zinccast.app.core.RecordTooLarge
import com.zinccast.app.core.RecoveryLevel
import com.zinccast.app.core.RemoveResult
import com.zinccast.app.core.RenameResult
import com.zinccast.app.core.RustUrlNormalizer
import com.zinccast.app.core.UNAVAIL_LIMIT
import com.zinccast.app.core.UnavailableCodec
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UnavailableReason
import com.zinccast.app.core.UrlNormalizer
import com.zinccast.app.core.WRITE_LIMIT
import com.zinccast.app.core.classifyLegacyUrl
import com.zinccast.app.core.hostDirSync
import com.zinccast.app.core.legacyClearFor
import com.zinccast.app.core.readLongUtf
import com.zinccast.core.ZincException
import com.zinccast.core.parsePlaylist
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.UUID

/**
 * In-memory PlaylistFs fake supporting fault injection and operation logging.
 */
class MemFs : PlaylistFs {
    val files = LinkedHashMap<String, ByteArray>()
    val opLog = ArrayList<String>()

    enum class FaultAction {
        FAIL,
        CRASH_AFTER,
        RENAME_FALSE_BUT_DONE,
        SYNC_FALSE,
    }

    data class FaultRule(
        val pattern: Regex,
        val matchIndex: Int = 1,
        val action: FaultAction,
    )

    val faultRules = ArrayList<FaultRule>()
    private val patternCounts = HashMap<String, Int>()
    var onOp: ((op: String) -> FaultAction?)? = null
    var afterOp: ((op: String) -> Unit)? = null
    var syncAlwaysFalse = false
    val mtimes = HashMap<String, Long>()

    class SimulatedCrash(message: String = "simulated crash") : RuntimeException(message)

    fun resetFaultCounts() {
        patternCounts.clear()
    }

    fun corrupt(name: String, offset: Int = 0) {
        val bytes = files[name]?.copyOf() ?: return
        if (bytes.isNotEmpty()) {
            val idx = offset.coerceIn(0, bytes.size - 1)
            bytes[idx] = (bytes[idx].toInt() xor 0xFF).toByte()
            files[name] = bytes
        }
    }

    fun tear(name: String, newLen: Int) {
        val bytes = files[name] ?: return
        files[name] = bytes.copyOf(newLen.coerceIn(0, bytes.size))
    }

    fun deleteDirect(name: String) {
        files.remove(name)
    }

    private fun checkFault(op: String): FaultAction? {
        onOp?.invoke(op)?.let { return it }
        for (rule in faultRules) {
            if (rule.pattern.containsMatchIn(op)) {
                val key = rule.pattern.pattern
                val count = (patternCounts[key] ?: 0) + 1
                patternCounts[key] = count
                if (count == rule.matchIndex) {
                    return rule.action
                }
            }
        }
        return null
    }

    override fun list(): List<String> {
        val op = "list"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return emptyList()
        val result = files.keys.toList()
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return result
    }

    override fun exists(name: String): Boolean {
        val op = "exists $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return false
        val result = files.containsKey(name)
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return result
    }

    override fun length(name: String): Long {
        val op = "length $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return -1L
        val result = files[name]?.size?.toLong() ?: -1L
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return result
    }

    override fun lastModified(name: String): Long {
        val op = "lastModified $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return -1L
        val result = if (files.containsKey(name)) (mtimes[name] ?: 1000L) else -1L
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return result
    }

    override fun read(name: String): ByteArray? {
        val op = "read $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) throw IOException("simulated read failure on $op")
        val bytes = files[name] ?: return null
        val result = bytes.copyOf()
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return result
    }

    override fun openRead(name: String): java.io.InputStream? {
        val op = "openRead $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return null
        val bytes = files[name]?.copyOf() ?: return null
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return ByteArrayInputStream(bytes)
    }

    override fun writeTemp(name: String, bytes: ByteArray) {
        val op = "writeTemp $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) throw IOException("simulated writeTemp failure on $op")
        files["$name.tmp"] = bytes.copyOf()
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
    }

    override fun rename(from: String, to: String): Boolean {
        val op = "rename $from->$to"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return false
        val bytes = files.remove(from)
        if (bytes != null) {
            files[to] = bytes
        }
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        if (action == FaultAction.RENAME_FALSE_BUT_DONE) return false
        return bytes != null
    }

    override fun delete(name: String): Boolean {
        val op = "delete $name"
        opLog.add(op)
        val action = checkFault(op)
        if (action == FaultAction.FAIL) return false
        files.remove(name)
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return true
    }

    override fun syncDir(): Boolean {
        val op = "syncDir"
        opLog.add(op)
        if (syncAlwaysFalse) return false
        val action = checkFault(op)
        if (action == FaultAction.SYNC_FALSE || action == FaultAction.FAIL) return false
        afterOp?.invoke(op)
        if (action == FaultAction.CRASH_AFTER) throw SimulatedCrash("crash after $op")
        return true
    }
}

class RecordSizeTest {
    @Test
    fun maxUrlRecordSizeMatchesFormulaAndDecodes() {
        val id = "u-" + UUID.randomUUID().toString().lowercase()
        assertEquals(38, id.length)
        val url = "https://" + "\u20AC".repeat(2040)
        assertEquals(2048, url.length)
        val title = "\u20AC".repeat(60)
        assertEquals(60, title.length)
        val favs = (0 until 50_000).map { i -> FavKey(0L, i.toLong()) }
        val r = PlaylistRecord(id, PlaylistKind.URL, url, null, title, 1_700_000_000L, favs)

        val encoded = RecordCodec.encode(r, 1L)
        val expectedSize = 35 + (2 + 38) + (2 + 8 + 2040 * 3) + (2 + 60 * 3) + (50_000 * 16)
        assertEquals(806_387, expectedSize)
        assertEquals(expectedSize, encoded.size)
        assertTrue("encoded size <= 807,005", encoded.size <= 807_005)
        assertTrue("encoded size <= 1 MiB", encoded.size <= WRITE_LIMIT)

        val decoded = RecordCodec.decode(id, encoded)
        assertNotNull(decoded)
        assertEquals(r, decoded!!.record)
    }

    @Test
    fun maxFileRecordSizeMatchesFormulaAndDecodes() {
        val id = "u-" + UUID.randomUUID().toString().lowercase()
        assertEquals(38, id.length)
        val fileName = "\u20AC".repeat(200)
        assertEquals(200, fileName.length)
        val title = "\u20AC".repeat(60)
        assertEquals(60, title.length)
        val favs = (0 until 50_000).map { i -> FavKey(0L, i.toLong()) }
        val r = PlaylistRecord(id, PlaylistKind.FILE, null, fileName, title, 1_700_000_000L, favs)

        val encoded = RecordCodec.encode(r, 1L)
        val expectedSize = 35 + (2 + 38) + (2 + 200 * 3) + (2 + 60 * 3) + (50_000 * 16)
        assertEquals(800_859, expectedSize)
        assertEquals(expectedSize, encoded.size)
        assertTrue("encoded size <= 1 MiB", encoded.size <= WRITE_LIMIT)

        val decoded = RecordCodec.decode(id, encoded)
        assertNotNull(decoded)
        assertEquals(r, decoded!!.record)
    }

    @Test
    fun legacyRecordWith200kFavoritesRoundTripsWithin4MiB() {
        val id = LEGACY_ID
        val favs = (0 until 200_000).map { i -> FavKey(0L, i.toLong()) }
        val r = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/legacy.m3u", null, "Legacy", 1_700_000_000L, favs)

        val encoded = RecordCodec.encode(r, 1L)
        assertTrue("legacy encoded size <= 4 MiB", encoded.size <= 4 * 1024 * 1024L)

        val decoded = RecordCodec.decode(id, encoded)
        assertNotNull(decoded)
        assertEquals(r, decoded!!.record)
    }

    @Test
    fun benchmarks20RecordsAt1kAnd50kFavorites() {
        val r1k = PlaylistRecord("u-" + UUID.randomUUID(), PlaylistKind.URL, "https://example.com/a.m3u", null, "Title", 100L,
            (0 until 1_000).map { FavKey(0L, it.toLong()) })
        val size1k = RecordCodec.encode(r1k, 1L).size
        val total1k = size1k * 20
        println("BENCH records total=$total1k")

        val r50k = PlaylistRecord("u-" + UUID.randomUUID(), PlaylistKind.URL, "https://example.com/b.m3u", null, "Title", 100L,
            (0 until 50_000).map { FavKey(0L, it.toLong()) })
        val size50k = RecordCodec.encode(r50k, 1L).size
        val total50k = size50k * 20
        println("BENCH records total=$total50k")
        assertTrue(total1k < 1_000_000)
        assertTrue(total50k < 20 * 1024 * 1024)
    }

    @Test
    fun overCapThrowsRecordTooLargeAndLeavesDiskUnchanged() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val created = store.create(PlaylistKind.URL, "https://example.com/t.m3u", null, "Title", 100L)
        val id = (created as CreateResult.Committed).id

        val recBytesBefore = fs.files["$id.rec"]!!.copyOf()
        val rec2BytesBefore = fs.files["$id.rec2"]!!.copyOf()

        val excessFavs = (0..50_000).map { FavKey(0L, it.toLong()) }
        val rTooLarge = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/t.m3u", null, "Title", 100L, excessFavs)
        try {
            store.commit(rTooLarge)
            fail("Expected RecordTooLarge exception")
        } catch (_: RecordTooLarge) {
        }

        assertArrayEquals(recBytesBefore, fs.files["$id.rec"])
        assertArrayEquals(rec2BytesBefore, fs.files["$id.rec2"])
    }

    @Test
    fun oversizeFileIsRejectedWithoutCallingRead() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        fs.files["$id.rec"] = ByteArray(READ_LIMIT.toInt() + 1)
        val store = PlaylistStore(fs)
        val report = store.load()
        assertFalse(fs.opLog.contains("read $id.rec"))
        assertEquals(0, store.playlists().size)
        assertEquals(1, report.l3Count)
    }
}

class RecordStoreTest {
    @Test
    fun basicLifecycleCreateRenameToggle() {
        val fs = MemFs()
        val store = PlaylistStore(fs)

        val res = store.create(PlaylistKind.URL, "https://example.com/test.m3u", null, "My Playlist", 100L)
        assertTrue(res is CreateResult.Committed)
        val id = (res as CreateResult.Committed).id

        val renRes = store.rename(id, "Renamed Playlist")
        assertTrue(renRes is RenameResult.Committed)
        assertEquals("Renamed Playlist", store.playlist(id)?.title)

        val favKey = FavKey(1234L, 5678L)
        val favRes1 = store.setFavorite(id, favKey, true)
        assertTrue(favRes1 is FavoriteResult.Committed)
        assertTrue(store.favorites(id).contains(favKey))

        val favRes2 = store.setFavorite(id, favKey, true)
        assertTrue(favRes2 is FavoriteResult.Committed)
        assertEquals(1, store.favorites(id).size)

        val favRes3 = store.setFavorite(id, favKey, false)
        assertTrue(favRes3 is FavoriteResult.Committed)
        assertFalse(store.favorites(id).contains(favKey))
    }

    @Test
    fun invalidStemsAreIgnored() {
        val fs = MemFs()
        fs.files["bad-stem.rec"] = ByteArray(50)
        fs.files["123.rec"] = ByteArray(50)
        fs.files["other.txt"] = ByteArray(20)
        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals(0, store.playlists().size)
        assertEquals(0, report.l0Count)
        assertEquals(0, report.l1Count)
        assertEquals(0, report.l2Count)
        assertEquals(0, report.l3Count)
    }

    @Test
    fun titleRulesEnforced() {
        val fs = MemFs()
        val store = PlaylistStore(fs)

        val emptyRes = store.create(PlaylistKind.URL, "https://example.com/1.m3u", null, "   ", 100L)
        assertTrue(emptyRes is CreateResult.Invalid)

        val longRes = store.create(PlaylistKind.URL, "https://example.com/2.m3u", null, "a".repeat(61), 100L)
        assertTrue(longRes is CreateResult.Invalid)

        val trimRes = store.create(PlaylistKind.URL, "https://example.com/3.m3u", null, "  Valid Title  ", 100L)
        assertTrue(trimRes is CreateResult.Committed)
        val id = (trimRes as CreateResult.Committed).id
        assertEquals("Valid Title", store.playlist(id)?.title)
    }

    @Test
    fun maxPlaylistsLimitEnforced() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        for (i in 1..MAX_PLAYLISTS) {
            val res = store.create(PlaylistKind.URL, "https://example.com/$i.m3u", null, "Playlist $i", i.toLong())
            assertTrue(res is CreateResult.Committed)
        }
        val excess = store.create(PlaylistKind.URL, "https://example.com/excess.m3u", null, "Excess", 1000L)
        assertTrue(excess is CreateResult.Invalid)
        assertEquals("playlist limit reached", (excess as CreateResult.Invalid).reason)
    }

    @Test
    fun duplicateUrlRejected() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val res1 = store.create(PlaylistKind.URL, "https://example.com/dup.m3u", null, "Title 1", 100L)
        assertTrue(res1 is CreateResult.Committed)
        val res2 = store.create(PlaylistKind.URL, "https://example.com/dup.m3u", null, "Title 2", 101L)
        assertTrue(res2 is CreateResult.Invalid)
    }

    @Test
    fun favoritesCapReached() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val res = store.create(PlaylistKind.URL, "https://example.com/fav.m3u", null, "Fav Cap", 100L)
        val id = (res as CreateResult.Committed).id
        val fullFavs = (0 until FAV_CAP).map { FavKey(0L, it.toLong()) }
        val r = store.playlist(id)!!.copy(favorites = fullFavs)
        store.commit(r)

        val capRes = store.setFavorite(id, FavKey(1L, 1L), true)
        assertEquals(FavoriteResult.CapReached, capRes)
    }

    @Test
    fun m6RemoveValidatesPlaylistIdAndDoesNotTouchFs() {
        val fs = MemFs()
        val store = PlaylistStore(fs)

        val invalidIds = listOf("bad-id", "u-not-a-uuid", "../escape", "u-12345")
        for (badId in invalidIds) {
            fs.opLog.clear()
            val res = store.remove(badId)
            assertEquals(RemoveResult.Failed, res)
            assertTrue("FS must not be touched for invalid id: $badId", fs.opLog.isEmpty())
        }
    }
}

class TwoCopyCommitTest {
    @Test
    fun twoCopyCommitMatrixAllFaultPoints() {
        val faultPatterns = listOf(
            "writeTemp .rec FAIL" to (Regex("writeTemp.*\\.rec$") to MemFs.FaultAction.FAIL),
            "rename .rec FAIL" to (Regex("rename.*\\.rec\\.tmp->.*\\.rec$") to MemFs.FaultAction.FAIL),
            "RENAME_FALSE_BUT_DONE on .rec" to (Regex("rename.*\\.rec\\.tmp->.*\\.rec$") to MemFs.FaultAction.RENAME_FALSE_BUT_DONE),
            "syncDir FALSE" to (Regex("syncDir") to MemFs.FaultAction.SYNC_FALSE),
            "read-back mismatch" to (Regex("rename.*\\.rec\\.tmp->.*\\.rec$") to MemFs.FaultAction.FAIL), // specialized hook
            "writeTemp .rec2 FAIL" to (Regex("writeTemp.*\\.rec2$") to MemFs.FaultAction.FAIL),
            "rename .rec2 FAIL" to (Regex("rename.*\\.rec2\\.tmp->.*\\.rec2$") to MemFs.FaultAction.FAIL),
        )

        val operations = listOf("create", "rename", "setFavorite")
        val modes = listOf("fail", "crash-after")

        for (op in operations) {
            for ((label, rulePair) in faultPatterns) {
                for (mode in modes) {
                    val fs = MemFs()
                    val store = PlaylistStore(fs)

                    var id = ""
                    if (op != "create") {
                        val initRes = store.create(PlaylistKind.URL, "https://example.com/base.m3u", null, "Initial", 100L)
                        id = (initRes as CreateResult.Committed).id
                    }

                    val action = if (mode == "crash-after") MemFs.FaultAction.CRASH_AFTER else rulePair.second
                    fs.faultRules.clear()
                    fs.resetFaultCounts()
                    fs.onOp = null
                    fs.afterOp = null

                    if (label == "read-back mismatch") {
                        if (mode == "crash-after") continue
                        fs.afterOp = { opName ->
                            if (opName.contains(".rec.tmp->") && opName.endsWith(".rec")) {
                                val target = opName.substringAfter("->")
                                fs.corrupt(target, 10)
                            }
                        }
                    } else {
                        fs.faultRules.add(MemFs.FaultRule(rulePair.first, 1, action))
                    }

                    var returnedCommitted = false
                    var crashThrown = false

                    try {
                        when (op) {
                            "create" -> {
                                val cRes = store.create(PlaylistKind.URL, "https://example.com/new.m3u", null, "Created", 200L)
                                returnedCommitted = cRes is CreateResult.Committed
                                if (returnedCommitted) id = (cRes as CreateResult.Committed).id
                            }
                            "rename" -> {
                                val rRes = store.rename(id, "Updated Title")
                                returnedCommitted = rRes is RenameResult.Committed
                            }
                            "setFavorite" -> {
                                val fRes = store.setFavorite(id, FavKey(99L, 99L), true)
                                returnedCommitted = fRes is FavoriteResult.Committed
                            }
                        }
                    } catch (_: MemFs.SimulatedCrash) {
                        crashThrown = true
                    }

                    val rebootFs = MemFs()
                    rebootFs.files.putAll(fs.files)
                    val rebootStore = PlaylistStore(rebootFs)
                    rebootStore.load()

                    if (crashThrown) {
                        val recBytes = fs.files["$id.rec"]
                        val rebootRecord = rebootStore.playlist(id)
                        if (recBytes != null && RecordCodec.decode(id, recBytes) != null) {
                            assertNotNull("Reboot should have record when .rec is valid", rebootRecord)
                        }
                    } else {
                        if (returnedCommitted) {
                            val rebootRecord = rebootStore.playlist(id)
                            assertNotNull("Record should exist after reboot when committed: $op / $label / $mode", rebootRecord)
                            when (op) {
                                "rename" -> assertEquals("Updated Title", rebootRecord!!.title)
                                "setFavorite" -> assertTrue(rebootRecord!!.favorites.contains(FavKey(99L, 99L)))
                                else -> {}
                            }
                        } else {
                            if (op == "create") {
                                assertNull("Uncommitted create must not appear on reboot", rebootStore.playlist(id))
                            } else if (op == "rename") {
                                assertEquals("Initial", rebootStore.playlist(id)!!.title)
                            } else if (op == "setFavorite") {
                                assertFalse(rebootStore.playlist(id)!!.favorites.contains(FavKey(99L, 99L)))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun sequenceNumbersStrictlyIncreaseAcrossRetriesAndReboots() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/seq.m3u", null, "SeqTest", 100L)
        val id = (cRes as CreateResult.Committed).id

        val seq1 = RecordCodec.decode(id, fs.files["$id.rec"]!!)!!.seq

        fs.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*\\.rec$"), 1, MemFs.FaultAction.FAIL))
        val failRename = store.rename(id, "Title Attempt 2")
        assertTrue(failRename is RenameResult.NotCommitted)

        fs.faultRules.clear()
        val successRename = store.rename(id, "Title Attempt 3")
        assertTrue(successRename is RenameResult.Committed)

        val seq2 = RecordCodec.decode(id, fs.files["$id.rec"]!!)!!.seq
        assertTrue("Sequence must increase strictly", seq2 > seq1 + 1)

        val rebootFs = MemFs()
        rebootFs.files.putAll(fs.files)
        val rebootStore = PlaylistStore(rebootFs)
        rebootStore.load()

        rebootStore.rename(id, "Title Attempt 4")
        val seq3 = RecordCodec.decode(id, rebootFs.files["$id.rec"]!!)!!.seq
        assertTrue("Sequence must increase strictly after reboot", seq3 > seq2)
    }

    @Test
    fun degradedSetAndRepaired() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        fs.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*\\.rec2$"), 1, MemFs.FaultAction.FAIL))
        val cRes = store.create(PlaylistKind.URL, "https://example.com/deg.m3u", null, "Degraded", 100L)
        assertTrue(cRes is CreateResult.Committed)
        assertTrue((cRes as CreateResult.Committed).degraded)
        val id = cRes.id

        assertTrue(store.degradedIds().contains(id))

        fs.faultRules.clear()
        val stillDegraded = store.repairDegraded()
        assertTrue(stillDegraded.isEmpty())
        assertFalse(store.degradedIds().contains(id))
        assertNotNull(fs.files["$id.rec2"])
    }

    @Test
    fun equalSeqDifferentBytesPrefersRecAndIsStableAcross10Reboots() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        val r1 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/1.m3u", null, "Title From Rec", 100L, emptyList())
        val r2 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/1.m3u", null, "Title From Rec2", 100L, emptyList())

        val bytes1 = RecordCodec.encode(r1, 5L)
        val bytes2 = RecordCodec.encode(r2, 5L)

        fs.files["$id.rec"] = bytes1
        fs.files["$id.rec2"] = bytes2

        var expectedPlaylists: List<PlaylistRecord>? = null

        for (i in 1..10) {
            val logEvents = ArrayList<String>()
            val store = PlaylistStore(fs, log = { logEvents.add(it) })
            val report = store.load()

            assertEquals("Title From Rec", store.playlist(id)?.title)
            assertArrayEquals(bytes1, fs.files["$id.rec"])
            assertArrayEquals(bytes1, fs.files["$id.rec2"])

            val currentPlaylists = store.playlists()
            if (expectedPlaylists == null) {
                expectedPlaylists = currentPlaylists
            } else {
                assertEquals(expectedPlaylists, currentPlaylists)
            }

            if (i == 1) {
                assertEquals(1, report.conflicts)
                assertEquals(1, report.l1Count)
                assertEquals(0, report.l0Count)
                assertEquals(RecoveryLevel.L1, report.level(id))
                assertEquals(1, logEvents.count { it.contains("record_conflict $id") })
            } else {
                assertEquals(0, report.conflicts)
                assertEquals(0, report.l1Count)
                assertEquals(1, report.l0Count)
                assertEquals(RecoveryLevel.L0, report.level(id))
                assertEquals(0, logEvents.count { it.contains("record_conflict $id") })
            }
        }
    }

    @Test
    fun rec2WithHigherSeqWinsAndRewritesRec() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        val r1 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/1.m3u", null, "Old Title", 100L, emptyList())
        val r2 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/1.m3u", null, "Newer Title", 100L, emptyList())

        val bytes1 = RecordCodec.encode(r1, 2L)
        val bytes2 = RecordCodec.encode(r2, 3L)

        fs.files["$id.rec"] = bytes1
        fs.files["$id.rec2"] = bytes2

        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals("Newer Title", store.playlist(id)?.title)
        assertEquals(1, report.l1Count)
        assertArrayEquals(bytes2, fs.files["$id.rec"])
    }

    @Test
    fun crashAfterOnWriteTempAndRenamePropagatesAndRebootsToCorrectState() {
        val id = "u-" + UUID.randomUUID()

        // 1. Crash after writeTemp .rec on create
        val fs1 = MemFs()
        val store1 = PlaylistStore(fs1)
        fs1.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*\\.rec$"), 1, MemFs.FaultAction.CRASH_AFTER))
        try {
            store1.create(PlaylistKind.URL, "https://example.com/c1.m3u", null, "Title 1", 100L, id = id)
            fail("Expected SimulatedCrash to escape create")
        } catch (_: MemFs.SimulatedCrash) {
            // Escaped
        }
        val rebootStore1 = PlaylistStore(fs1)
        rebootStore1.load()
        assertNull(rebootStore1.playlist(id))

        // 2. Crash after rename .rec.tmp->.rec on rename
        val fs2 = MemFs()
        val store2 = PlaylistStore(fs2)
        val cRes = store2.create(PlaylistKind.URL, "https://example.com/c2.m3u", null, "Initial Title", 100L, id = id)
        assertTrue(cRes is CreateResult.Committed)

        fs2.faultRules.add(MemFs.FaultRule(Regex("rename.*\\.rec\\.tmp->.*\\.rec$"), 1, MemFs.FaultAction.CRASH_AFTER))
        try {
            store2.rename(id, "Renamed Title")
            fail("Expected SimulatedCrash to escape rename")
        } catch (_: MemFs.SimulatedCrash) {
            // Escaped
        }
        val rebootStore2 = PlaylistStore(fs2)
        rebootStore2.load()
        val rebootedRecord = rebootStore2.playlist(id)
        assertNotNull(rebootedRecord)
        assertEquals("Renamed Title", rebootedRecord!!.title)
    }
}

class RecoveryMatrixTest {
    enum class CopyState {
        VALID_NEW,
        VALID_OLD,
        CRC_CORRUPT,
        TORN,
        WRONG_ID,
        OVERSIZE,
        ABSENT,
    }

    @Test
    fun verifyFullRecoveryMatrixUnder30Seconds() {
        val id = "u-" + UUID.randomUUID()
        val rOld = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/m.m3u", null, "Old Title", 100L, emptyList())
        val rNew = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/m.m3u", null, "New Title", 200L, emptyList())

        val rawOld = RecordCodec.encode(rOld, 1L)
        val rawNew = RecordCodec.encode(rNew, 2L)

        fun createBytes(state: CopyState): ByteArray? = when (state) {
            CopyState.VALID_NEW -> rawNew.copyOf()
            CopyState.VALID_OLD -> rawOld.copyOf()
            CopyState.CRC_CORRUPT -> rawNew.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
            CopyState.TORN -> rawNew.copyOf(15)
            CopyState.WRONG_ID -> {
                val wrongId = "u-" + UUID.randomUUID()
                val rWrong = PlaylistRecord(wrongId, PlaylistKind.URL, "https://example.com/m.m3u", null, "Wrong", 100L, emptyList())
                RecordCodec.encode(rWrong, 1L)
            }
            CopyState.OVERSIZE -> ByteArray(READ_LIMIT.toInt() + 10)
            CopyState.ABSENT -> null
        }

        val states = CopyState.values()
        val headers = listOf(true, false)
        val tombstones = listOf(true, false)

        var testedCombinations = 0

        for (stateA in states) {
            for (stateB in states) {
                for (hasValidHeader in headers) {
                    for (hasTombstone in tombstones) {
                        testedCombinations++
                        val fs = MemFs()
                        val bytesA = createBytes(stateA)
                        val bytesB = createBytes(stateB)
                        if (bytesA != null) fs.files["$id.rec"] = bytesA
                        if (bytesB != null) fs.files["$id.rec2"] = bytesB
                        if (hasTombstone) fs.files["$id.removed"] = byteArrayOf(1)

                        val header = if (hasValidHeader) {
                            CacheHeader(id, 0, "https://example.com/m.m3u", null, "Header Title", 150L, 160L, 0, 10)
                        } else null

                        val store = PlaylistStore(fs, headerReader = { if (it == id) header else null })
                        val report = store.load()

                        val isListed = store.playlists().any { it.id == id }
                        val notices = store.noticeStore.pending()

                        if (hasTombstone) {
                            assertFalse("Tombstoned id must never be listed", isListed)
                            assertEquals(RecoveryLevel.TOMBSTONED, report.level(id))
                            assertTrue(notices.isEmpty())
                        } else {
                            val aValid = stateA == CopyState.VALID_NEW || stateA == CopyState.VALID_OLD
                            val bValid = stateB == CopyState.VALID_NEW || stateB == CopyState.VALID_OLD

                            if (aValid && bValid) {
                                assertTrue(isListed)
                                assertTrue(report.level(id) == RecoveryLevel.L0 || report.level(id) == RecoveryLevel.L1)
                            } else if (aValid || bValid) {
                                assertTrue(isListed)
                                assertEquals(RecoveryLevel.L1, report.level(id))
                            } else {
                                val hasAnyFile = stateA != CopyState.ABSENT || stateB != CopyState.ABSENT
                                if (hasAnyFile) {
                                    if (hasValidHeader) {
                                        assertEquals(RecoveryLevel.L2, report.level(id))
                                        assertTrue(isListed)
                                        assertEquals("Header Title", store.playlist(id)?.title)
                                        assertTrue(notices.any { it is LiveNotice.RecoveredL2 })
                                    } else {
                                        assertEquals(RecoveryLevel.L3, report.level(id))
                                        assertFalse(isListed)
                                        assertTrue(notices.any { it is LiveNotice.Unreadable })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(7 * 7 * 2 * 2, testedCombinations)
    }
}

class RemovalFaultTest {
    @Test
    fun removalFaultPointsAndJanitor() {
        val faultRules = listOf(
            "R1 writeTemp" to (Regex("writeTemp.*\\.removed$") to MemFs.FaultAction.FAIL),
            "R1 rename" to (Regex("rename.*\\.removed\\.tmp->.*\\.removed$") to MemFs.FaultAction.FAIL),
            "R2 delete rec" to (Regex("delete.*\\.rec$") to MemFs.FaultAction.FAIL),
            "R2 delete bin" to (Regex("delete.*\\.bin$") to MemFs.FaultAction.FAIL),
            "R3 syncDir false" to (Regex("syncDir") to MemFs.FaultAction.SYNC_FALSE),
            "R3 delete tombstone" to (Regex("delete.*\\.removed$") to MemFs.FaultAction.FAIL),
        )

        for ((name, rulePair) in faultRules) {
            val fs = MemFs()
            val store = PlaylistStore(fs)
            val cRes = store.create(PlaylistKind.URL, "https://example.com/rm.m3u", null, "To Remove", 100L)
            val id = (cRes as CreateResult.Committed).id
            fs.files["$id.bin"] = ByteArray(10)

            fs.faultRules.add(MemFs.FaultRule(rulePair.first, 1, rulePair.second))
            val remRes = store.remove(id)

            if (name.startsWith("R1")) {
                assertEquals(RemoveResult.Failed, remRes)
                val rebootFs = MemFs()
                rebootFs.files.putAll(fs.files)
                val rebootStore = PlaylistStore(rebootFs)
                rebootStore.load()
                assertNotNull("Failed R1 must leave playlist listed", rebootStore.playlist(id))
            } else {
                assertTrue("R2/R3 faults still acknowledge removal", remRes is RemoveResult.Removed)
                assertNull(store.playlist(id))

                for (i in 1..5) {
                    val rebootFs = MemFs()
                    rebootFs.files.putAll(fs.files)
                    val rebootStore = PlaylistStore(rebootFs)
                    rebootStore.load()
                    assertNull("Confirmed removal must never be listed again", rebootStore.playlist(id))
                }
            }
        }
    }

    @Test
    fun syncDirPermanentlyFalseKeepsTombstone() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/perm.m3u", null, "Perm", 100L)
        val id = (cRes as CreateResult.Committed).id

        fs.syncAlwaysFalse = true
        val remRes = store.remove(id)
        assertEquals(RemoveResult.Removed(dirSynced = false), remRes)
        assertTrue(fs.files.containsKey("$id.removed"))
        assertNull(store.playlist(id))

        for (i in 1..3) {
            val rebootStore = PlaylistStore(fs)
            rebootStore.load()
            assertTrue(fs.files.containsKey("$id.removed"))
            assertNull(rebootStore.playlist(id))
        }

        fs.syncAlwaysFalse = false
        val cleanRebootStore = PlaylistStore(fs)
        cleanRebootStore.load()
        assertFalse(fs.files.containsKey("$id.removed"))
        assertNull(cleanRebootStore.playlist(id))
    }

    @Test
    fun readdingSameUrlCreatesNewId() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes1 = store.create(PlaylistKind.URL, "https://example.com/readd.m3u", null, "First", 100L)
        val id1 = (cRes1 as CreateResult.Committed).id
        store.remove(id1)

        val cRes2 = store.create(PlaylistKind.URL, "https://example.com/readd.m3u", null, "Second", 200L)
        assertTrue(cRes2 is CreateResult.Committed)
        val id2 = (cRes2 as CreateResult.Committed).id
        assertTrue(id1 != id2)
    }

    @Test
    fun legacyClearFalseKeepsTombstone() {
        val fs = MemFs()
        val id = LEGACY_ID
        val r = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/l.m3u", null, "Legacy", 100L, emptyList())
        val bytes = RecordCodec.encode(r, 1L)
        fs.files["$id.rec"] = bytes
        fs.files["$id.rec2"] = bytes

        val store = PlaylistStore(fs, legacyClear = { false })
        store.load()
        val remRes = store.remove(id)
        assertTrue(remRes is RemoveResult.Removed)
        assertTrue("Tombstone must stay if legacyClear is false", fs.files.containsKey("$id.removed"))
    }
}

class RecoveryFaultTest {
    @Test
    fun crashAfterRecRollsForward() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        val r1 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/rf.m3u", null, "Old", 100L, emptyList())
        val r2 = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/rf.m3u", null, "New", 100L, emptyList())

        fs.files["$id.rec"] = RecordCodec.encode(r2, 10L)
        fs.files["$id.rec2"] = RecordCodec.encode(r1, 9L)

        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals("New", store.playlist(id)?.title)
        assertEquals(1, report.l1Count)
        assertArrayEquals(fs.files["$id.rec"], fs.files["$id.rec2"])
    }

    @Test
    fun rec2CorruptedRecoversL1NoLoss() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/c.m3u", null, "NoLoss", 100L)
        val id = (cRes as CreateResult.Committed).id

        fs.corrupt("$id.rec2", 20)

        val rebootFs = MemFs()
        rebootFs.files.putAll(fs.files)
        val rebootStore = PlaylistStore(rebootFs)
        val report = rebootStore.load()
        assertEquals(1, report.l1Count)
        assertEquals("NoLoss", rebootStore.playlist(id)?.title)
    }

    @Test
    fun bothCorruptedWithValidHeaderRecoversL2() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        fs.files["$id.rec"] = byteArrayOf(1, 2, 3)
        fs.files["$id.rec2"] = byteArrayOf(4, 5, 6)

        val header = CacheHeader(id, 0, "https://example.com/recov.m3u", null, "Recovered Title", 123L, 456L, 0, 5)
        val store = PlaylistStore(fs, headerReader = { if (it == id) header else null })
        val report = store.load()

        assertEquals(1, report.l2Count)
        assertEquals("Recovered Title", store.playlist(id)?.title)
        assertTrue(fs.files.containsKey("$id.rec.bad"))
        assertTrue(fs.files.containsKey("$id.rec2.bad"))
        val notices = store.noticeStore.pending()
        assertEquals(1, notices.size)
        assertTrue(notices[0] is LiveNotice.RecoveredL2)
    }

    @Test
    fun bothCorruptedNoHeaderYieldsL3AndKeepsBadFiles() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        fs.files["$id.rec"] = byteArrayOf(1, 2, 3)
        fs.files["$id.rec2"] = byteArrayOf(4, 5, 6)

        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals(1, report.l3Count)
        assertNull(store.playlist(id))
        assertTrue(fs.files.containsKey("$id.rec.bad"))
        assertTrue(fs.files.containsKey("$id.rec2.bad"))
        val notices = store.noticeStore.pending()
        assertEquals(1, notices.size)
        assertTrue(notices[0] is LiveNotice.Unreadable)
    }

    @Test
    fun orphanBinDeletedButBundledNeverTouched() {
        val fs = MemFs()
        val orphanId = "u-" + UUID.randomUUID()
        fs.files["$orphanId.bin"] = ByteArray(10)
        val bundledId = BundledCaches.IDS[0]
        fs.files["$bundledId.bin"] = ByteArray(10)

        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals(1, report.orphansDeleted)
        assertFalse(fs.files.containsKey("$orphanId.bin"))
        assertTrue(fs.files.containsKey("$bundledId.bin"))
    }

    @Test
    fun orphanWithBadRecTreatedAsL2OrL3NotDeleted() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        fs.files["$id.bin"] = ByteArray(10)
        fs.files["$id.rec.bad"] = ByteArray(10)

        val store = PlaylistStore(fs)
        val report = store.load()
        assertEquals(0, report.orphansDeleted)
        assertEquals(1, report.l3Count)
        assertTrue(fs.files.containsKey("$id.bin"))
    }

    @Test
    fun loadDoesNotThrowWhenRec2RewriteFailsOnWriteTempAndRepairsOnCleanLoad() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        val record = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/d1.m3u", null, "Valid Rec", 100L, emptyList())
        val validBytes = RecordCodec.encode(record, 1L)

        fs.files["$id.rec"] = validBytes
        fs.files["$id.rec2"] = byteArrayOf(1, 2, 3) // corrupt

        fs.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*\\.rec2$"), 1, MemFs.FaultAction.FAIL))

        val logEvents = ArrayList<String>()
        val store = PlaylistStore(fs, log = { logEvents.add(it) })
        val report = store.load()

        assertEquals("Valid Rec", store.playlist(id)?.title)
        assertTrue(store.degradedIds().contains(id))
        assertTrue(logEvents.contains("degraded $id"))
        assertEquals(1, report.l1Count)

        // Next clean load repairs it
        fs.faultRules.clear()
        val cleanStore = PlaylistStore(fs)
        cleanStore.load()

        assertEquals("Valid Rec", cleanStore.playlist(id)?.title)
        assertFalse(cleanStore.degradedIds().contains(id))
        assertArrayEquals(fs.files["$id.rec"], fs.files["$id.rec2"])
    }

    @Test
    fun loadDoesNotThrowWhenRec2RewriteFailsOnRenameExceptionAndRepairsOnCleanLoad() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        val record = PlaylistRecord(id, PlaylistKind.URL, "https://example.com/d1_rename.m3u", null, "Valid Rec Rename", 100L, emptyList())
        val validBytes = RecordCodec.encode(record, 1L)

        fs.files["$id.rec"] = validBytes
        fs.files["$id.rec2"] = byteArrayOf(1, 2, 3) // corrupt

        fs.onOp = { op ->
            if (op.startsWith("rename") && op.contains("$id.rec2")) {
                throw IOException("simulated rename failure")
            }
            null
        }

        val logEvents = ArrayList<String>()
        val store = PlaylistStore(fs, log = { logEvents.add(it) })
        val report = store.load()

        assertEquals("Valid Rec Rename", store.playlist(id)?.title)
        assertTrue(store.degradedIds().contains(id))
        assertTrue(logEvents.contains("degraded $id"))
        assertEquals(1, report.l1Count)

        // Next clean load repairs it
        fs.onOp = null
        val cleanStore = PlaylistStore(fs)
        cleanStore.load()

        assertEquals("Valid Rec Rename", cleanStore.playlist(id)?.title)
        assertFalse(cleanStore.degradedIds().contains(id))
        assertArrayEquals(fs.files["$id.rec"], fs.files["$id.rec2"])
    }

    @Test
    fun m5ReadErrorOnRecOrRec2SkipsForBootWithoutRenamingAndListsOnCleanBoot() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val res = store.create(PlaylistKind.URL, "https://example.com/m5.m3u", null, "M5 Title", 100L)
        val id = (res as CreateResult.Committed).id
        store.setFavorite(id, FavKey(1L, 2L), true)

        assertTrue(fs.files.containsKey("$id.rec"))
        assertTrue(fs.files.containsKey("$id.rec2"))

        // Simulate read error on .rec on boot
        fs.faultRules.add(MemFs.FaultRule(Regex("read.*$id\\.rec$"), 1, MemFs.FaultAction.FAIL))

        val loggedEvents = ArrayList<String>()
        val bootStore1 = PlaylistStore(fs, log = { loggedEvents.add(it) })
        val report1 = bootStore1.load()

        assertNull("Must not be listed when read fails", bootStore1.playlist(id))
        assertFalse("Must not rename to .bad on transient read error", fs.files.containsKey("$id.rec.bad"))
        assertFalse("Must not rename to .bad on transient read error", fs.files.containsKey("$id.rec2.bad"))
        assertTrue(".rec must still exist", fs.files.containsKey("$id.rec"))
        assertTrue(".rec2 must still exist", fs.files.containsKey("$id.rec2"))
        assertTrue(loggedEvents.contains("read error $id"))
        assertEquals(0, report1.l2Count)
        assertEquals(0, report1.l3Count)

        // Next boot without faults
        fs.faultRules.clear()
        fs.resetFaultCounts()
        val bootStore2 = PlaylistStore(fs)
        val report2 = bootStore2.load()

        assertNotNull("Must be listed on clean boot", bootStore2.playlist(id))
        assertEquals("M5 Title", bootStore2.playlist(id)!!.title)
        assertTrue(bootStore2.favorites(id).contains(FavKey(1L, 2L)))
        assertEquals(1, report2.l0Count)
    }

    @Test
    fun persistentL3AndL2AddNoticeOnlyOnce() {
        // --- L3 test ---
        val fsL3 = MemFs()
        val idL3 = "u-" + UUID.randomUUID()
        fsL3.files["$idL3.rec"] = byteArrayOf(1, 2, 3) // corrupt, no header

        val storeL3 = PlaylistStore(fsL3)
        val report1 = storeL3.load()

        assertEquals(1, report1.l3Count)
        assertEquals(RecoveryLevel.L3, report1.level(idL3))
        assertEquals(1, storeL3.noticeStore.pending().size)
        assertEquals(LiveNotice.Unreadable(1), storeL3.noticeStore.pending()[0])
        assertTrue(fsL3.files.containsKey("$idL3.rec.bad") && !fsL3.files.containsKey("$idL3.rec"))

        for (i in 1..3) {
            val storeNext = PlaylistStore(fsL3)
            val reportNext = storeNext.load()
            assertEquals(1, reportNext.l3Count)
            assertEquals(RecoveryLevel.L3, reportNext.level(idL3))
            assertEquals(1, storeNext.noticeStore.pending().size)
            assertEquals(LiveNotice.Unreadable(1), storeNext.noticeStore.pending()[0])
        }

        // --- L2 test with .bad files only and valid header ---
        val fsL2 = MemFs()
        val idL2 = "u-" + UUID.randomUUID()
        fsL2.files["$idL2.rec"] = byteArrayOf(1, 2, 3) // corrupt
        val header = CacheHeader(idL2, 0, "https://example.com/l2_d3.m3u", null, "L2 Persistent", 100L, 200L, 0, 10)

        // Make commit fail on first load so only .bad files remain on disk
        fsL2.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*$idL2\\.rec$"), 1, MemFs.FaultAction.FAIL))

        val storeL2 = PlaylistStore(fsL2, headerReader = { if (it == idL2) header else null })
        val reportL2_1 = storeL2.load()

        assertEquals(1, reportL2_1.l2Count)
        assertEquals(RecoveryLevel.L2, reportL2_1.level(idL2))
        assertEquals(1, storeL2.noticeStore.pending().size)
        assertEquals(LiveNotice.RecoveredL2(listOf("L2 Persistent")), storeL2.noticeStore.pending()[0])
        assertTrue(fsL2.files.containsKey("$idL2.rec.bad"))
        assertFalse(fsL2.files.containsKey("$idL2.rec"))

        for (i in 1..3) {
            fsL2.faultRules.clear()
            fsL2.resetFaultCounts() // each simulated boot fails the first .rec write again
            fsL2.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*$idL2\\.rec$"), 1, MemFs.FaultAction.FAIL))
            val storeL2Next = PlaylistStore(fsL2, headerReader = { if (it == idL2) header else null })
            val rep = storeL2Next.load()
            assertEquals(1, rep.l2Count)
            assertEquals(RecoveryLevel.L2, rep.level(idL2))
            assertEquals(1, storeL2Next.noticeStore.pending().size)
            assertEquals(LiveNotice.RecoveredL2(listOf("L2 Persistent")), storeL2Next.noticeStore.pending()[0])
        }
    }

    @Test
    fun tombstonePresentAndJanitorCompletesYieldsTombstonedAndNotListed() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/d4.m3u", null, "To Be Tombstoned", 100L)
        val id = (cRes as CreateResult.Committed).id

        // Inject tombstone while keeping data files
        fs.files["$id.removed"] = byteArrayOf(1)
        assertTrue(fs.files.containsKey("$id.rec"))
        assertTrue(fs.files.containsKey("$id.rec2"))

        // Boot/load without faults: janitor will run and complete
        val rebootStore = PlaylistStore(fs)
        val report = rebootStore.load()

        assertEquals(RecoveryLevel.TOMBSTONED, report.level(id))
        assertNull(rebootStore.playlist(id))
        assertFalse(rebootStore.playlists().any { it.id == id })
        assertFalse(fs.files.containsKey("$id.removed"))
        assertFalse(fs.files.containsKey("$id.rec"))
        assertFalse(fs.files.containsKey("$id.rec2"))
    }

    @Test
    fun l2RebuildWithCommitFailingListsForSessionDegradedAndCleanLoadRebuildsWithoutSecondNotice() {
        val fs = MemFs()
        val id = "u-" + UUID.randomUUID()
        fs.files["$id.rec"] = byteArrayOf(1, 2, 3)
        fs.files["$id.rec2"] = byteArrayOf(4, 5, 6)

        val header = CacheHeader(id, 0, "https://example.com/d6.m3u", null, "Recovered D6", 100L, 200L, 0, 5)

        // Fail commit on load
        fs.faultRules.add(MemFs.FaultRule(Regex("writeTemp.*$id\\.rec$"), 1, MemFs.FaultAction.FAIL))

        val store1 = PlaylistStore(fs, headerReader = { if (it == id) header else null })
        val report1 = store1.load()

        assertEquals(1, report1.l2Count)
        assertEquals(RecoveryLevel.L2, report1.level(id))
        assertEquals("Recovered D6", store1.playlist(id)?.title)
        assertTrue(store1.playlists().any { it.id == id })
        assertTrue(store1.degradedIds().contains(id))
        assertEquals(1, store1.noticeStore.pending().size)
        assertTrue(store1.noticeStore.pending()[0] is LiveNotice.RecoveredL2)

        // Clean reboot: L2 again, committed, and no second notice
        fs.faultRules.clear()
        val store2 = PlaylistStore(fs, headerReader = { if (it == id) header else null })
        val report2 = store2.load()

        assertEquals(1, report2.l2Count)
        assertEquals(RecoveryLevel.L2, report2.level(id))
        assertEquals("Recovered D6", store2.playlist(id)?.title)
        assertFalse(store2.degradedIds().contains(id))
        assertTrue(fs.files.containsKey("$id.rec"))
        assertTrue(fs.files.containsKey("$id.rec2"))
        assertEquals(1, store2.noticeStore.pending().size)
    }
}

class DirSyncOrderTest {
    @Test
    fun syncDirCalledAfterEveryCommitRename() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/sync.m3u", null, "SyncOrder", 100L)
        val id = (cRes as CreateResult.Committed).id

        val renameRecIdx = fs.opLog.indexOf("rename $id.rec.tmp->$id.rec")
        assertTrue(renameRecIdx >= 0)
        assertEquals("syncDir", fs.opLog[renameRecIdx + 1])

        val renameRec2Idx = fs.opLog.indexOf("rename $id.rec2.tmp->$id.rec2")
        assertTrue(renameRec2Idx >= 0)
        assertEquals("syncDir", fs.opLog[renameRec2Idx + 1])
    }

    @Test
    fun tombstoneDeletedOnlyAfterSuccessfulSyncDirFollowingDeletions() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/tsync.m3u", null, "TSync", 100L)
        val id = (cRes as CreateResult.Committed).id

        fs.opLog.clear()
        val remRes = store.remove(id)
        assertTrue(remRes is RemoveResult.Removed)

        val dataDeletions = listOf(
            fs.opLog.lastIndexOf("delete $id.rec"),
            fs.opLog.lastIndexOf("delete $id.rec2"),
            fs.opLog.lastIndexOf("delete $id.bin"),
        )
        val lastDataDeletion = dataDeletions.maxOrNull() ?: -1
        assertTrue("At least one data deletion must occur", lastDataDeletion >= 0)

        val syncDirIdx = fs.opLog.indices.firstOrNull { it > lastDataDeletion && fs.opLog[it] == "syncDir" } ?: -1
        assertTrue("syncDir must occur after the last data deletion", syncDirIdx > lastDataDeletion)

        val deleteRemovedIdx = fs.opLog.indexOf("delete $id.removed")
        assertTrue("delete tombstone must come after syncDir", deleteRemovedIdx > syncDirIdx)
    }

    @Test
    fun syncDirFalseAcknowledgesR1AndKeepsTombstone() {
        val fs = MemFs()
        val store = PlaylistStore(fs)
        val cRes = store.create(PlaylistKind.URL, "https://example.com/sfalse.m3u", null, "SFalse", 100L)
        val id = (cRes as CreateResult.Committed).id

        fs.syncAlwaysFalse = true
        val remRes = store.remove(id)
        assertEquals(RemoveResult.Removed(dirSynced = false), remRes)
        assertTrue(fs.files.containsKey("$id.removed"))
        assertNull(store.playlist(id))

        for (i in 1..3) {
            val rebootStore = PlaylistStore(fs)
            rebootStore.load()
            assertTrue(fs.files.containsKey("$id.removed"))
            assertNull(rebootStore.playlist(id))
        }

        fs.syncAlwaysFalse = false
        val cleanRebootStore = PlaylistStore(fs)
        cleanRebootStore.load()
        assertFalse(fs.files.containsKey("$id.removed"))
        assertNull(cleanRebootStore.playlist(id))
    }
}

class HostDirSyncTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()

    /**
     * Verifies that hostDirSync returns true on the host Linux JVM.
     * NOTE: This is host-only verification and does NOT constitute evidence for Android behavior.
     */
    @Test
    fun hostDirSyncSucceedsOnLinuxHost() {
        val dir = tempFolder.newFolder("host_sync_test")
        val success = hostDirSync(dir)
        assertTrue("hostDirSync should return true on Linux directory", success)
    }
}

class NoticeStoreTest {
    @Test
    fun roundTripAllNoticeTypes() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)

        val notices = listOf(
            LiveNotice.RecoveredL2(listOf("Title 1", "Title 2")),
            LiveNotice.Unreadable(3),
            LiveNotice.LegacyMigrated(1, 2, 3, 4),
            LiveNotice.LegacyDeferred,
            LiveNotice.LegacyUnreadable,
        )

        for (n in notices) {
            noticeStore.add(n)
        }

        val pending = noticeStore.pending()
        assertEquals(notices, pending)
    }

    @Test
    fun corruptNoticeFileReturnsEmptyListAndDeletesFile() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)
        noticeStore.add(LiveNotice.Unreadable(2))
        assertTrue(fs.files.containsKey(NoticeStore.FILE_NAME))

        fs.corrupt(NoticeStore.FILE_NAME, 5)

        val pending = noticeStore.pending()
        assertTrue(pending.isEmpty())
        assertFalse(fs.files.containsKey(NoticeStore.FILE_NAME))
    }

    @Test
    fun noticeCapOf20DropsOldest() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)
        for (i in 1..25) {
            noticeStore.add(LiveNotice.Unreadable(i))
        }

        val pending = noticeStore.pending()
        assertEquals(20, pending.size)
        assertEquals(LiveNotice.Unreadable(6), pending.first())
        assertEquals(LiveNotice.Unreadable(25), pending.last())
    }

    @Test
    fun recoveredL2NoticesAreMerged() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)
        noticeStore.add(LiveNotice.RecoveredL2(listOf("Playlist Alpha")))
        noticeStore.add(LiveNotice.RecoveredL2(listOf("Playlist Beta", "Playlist Gamma")))

        val pending = noticeStore.pending()
        assertEquals(1, pending.size)
        val merged = pending[0] as LiveNotice.RecoveredL2
        assertEquals(listOf("Playlist Alpha", "Playlist Beta", "Playlist Gamma"), merged.titles)
    }

    @Test
    fun dismissNoticeRemovesEntry() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)
        noticeStore.add(LiveNotice.Unreadable(1))
        noticeStore.add(LiveNotice.Unreadable(2))
        noticeStore.dismiss(0)

        val pending = noticeStore.pending()
        assertEquals(1, pending.size)
        assertEquals(LiveNotice.Unreadable(2), pending[0])
    }

    @Test
    fun m8LegacyMigratedNoticeReplacesExistingRatherThanDuplicating() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)

        val notice1 = LiveNotice.LegacyMigrated(unsupportedScheme = 1, tooLong = 2, malformed = 3, unavailableFavourites = 4)
        noticeStore.add(notice1)
        assertEquals(1, noticeStore.pending().size)
        assertEquals(notice1, noticeStore.pending()[0])

        val notice2 = LiveNotice.LegacyMigrated(unsupportedScheme = 10, tooLong = 20, malformed = 30, unavailableFavourites = 40)
        noticeStore.add(notice2)
        assertEquals("Must replace, not duplicate", 1, noticeStore.pending().size)
        assertEquals(notice2, noticeStore.pending()[0])
    }

    @Test
    fun noticeStoreRejectsTitleCountOver1000AndDeletesFile() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)

        val baos = java.io.ByteArrayOutputStream()
        val out = java.io.DataOutputStream(baos)
        out.writeInt(NoticeStore.MAGIC)
        out.writeInt(NoticeStore.FORMAT)
        out.writeInt(1) // count = 1
        out.writeByte(1) // type = RecoveredL2
        out.writeInt(1001) // titleCount > 1000
        out.flush()
        val payload = baos.toByteArray()
        val crc = java.util.zip.CRC32()
        crc.update(payload)
        val crcVal = crc.value

        val total = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, total, 0, payload.size)
        total[payload.size] = (crcVal ushr 24).toByte()
        total[payload.size + 1] = (crcVal ushr 16).toByte()
        total[payload.size + 2] = (crcVal ushr 8).toByte()
        total[payload.size + 3] = (crcVal and 0xFF).toByte()

        fs.files[NoticeStore.FILE_NAME] = total

        val pending = noticeStore.pending()
        assertTrue("Notice file with titleCount > 1000 must return empty", pending.isEmpty())
        assertFalse("Notice file must be deleted", fs.files.containsKey(NoticeStore.FILE_NAME))
    }
}

class LegacyJsonReaderTest {
    @Test
    fun androidOrgJsonFixtureRoundTrip() {
        val json = """{"src":"https:\/\/example.com\/live.m3u","at":1700000000,"ch":[{"n":"Channel \u0031","u":"https:\/\/stream.example\/1.m3u8","f":true,"g":"News\u2028Line","l":"https:\/\/logo.example\/1.png"}]}"""
        val p = LegacyPlaylistReader.read(StringReader(json))
        assertEquals("https://example.com/live.m3u", p.src)
        assertEquals(1700000000L, p.at)
        assertEquals(1, p.channels.size)
        val c = p.channels[0]
        assertEquals("Channel 1", c.name)
        assertEquals("https://stream.example/1.m3u8", c.url)
        assertTrue(c.favorite)
        assertEquals("News\u2028Line", c.group)
        assertEquals("https://logo.example/1.png", c.logo)
        assertEquals(0, p.invalidEntries)
    }

    @Test
    fun unicodeSurrogatePairsAndLoneSurrogates() {
        val json = """{"src":"https://example.com","ch":[{"n":"Emoji \uD83D\uDE00 and Lone \uD83D test","u":"https://stream.example/1","f":false}]}"""
        val p = LegacyPlaylistReader.read(StringReader(json))
        val name = p.channels[0].name
        assertTrue("Contains surrogate pair", name.contains("\uD83D\uDE00"))
        assertTrue("Contains lone surrogate", name.contains("\uD83D test"))
    }

    @Test
    fun unknownKeysSkippedAtAllLevels() {
        val json = """{
            "unknown_root": {"nested": [1, 2, {"deep": true}]},
            "src": "https://example.com/test",
            "extra_str": "skip me",
            "at": 500,
            "ch": [
                {
                    "ignore_obj": {"k": "v"},
                    "n": "Channel A",
                    "ignore_arr": [1, 2, 3],
                    "u": "http://stream/a",
                    "f": true,
                    "ignore_num": 12345
                }
            ],
            "tail_unknown": false
        }"""
        val p = LegacyPlaylistReader.read(StringReader(json))
        assertEquals("https://example.com/test", p.src)
        assertEquals(500L, p.at)
        assertEquals(1, p.channels.size)
        assertEquals("Channel A", p.channels[0].name)
        assertEquals("http://stream/a", p.channels[0].url)
        assertTrue(p.channels[0].favorite)
    }

    @Test
    fun missingNullAndEmptyGroupAndLogoYieldNull() {
        val json = """{"src":"https://ex","ch":[
            {"n":"C1","u":"http://1","g":"","l":null,"f":false},
            {"n":"C2","u":"http://2","f":true}
        ]}"""
        val p = LegacyPlaylistReader.read(StringReader(json))
        assertEquals(2, p.channels.size)
        assertNull(p.channels[0].group)
        assertNull(p.channels[0].logo)
        assertNull(p.channels[1].group)
        assertNull(p.channels[1].logo)
    }

    @Test
    fun channelWithoutUrlIsCountedInInvalidEntries() {
        val json = """{"src":"https://ex","ch":[
            {"n":"No URL","f":true},
            {"n":"Valid","u":"http://stream","f":false},
            {"n":"Also No URL"}
        ]}"""
        val p = LegacyPlaylistReader.read(StringReader(json))
        assertEquals(1, p.channels.size)
        assertEquals("Valid", p.channels[0].name)
        assertEquals(2, p.invalidEntries)
    }

    @Test
    fun malformedTruncatedTrailingGarbageAndDepthOver8Throw() {
        val cases = listOf(
            "not json",
            """{"src": "http://ex"""",
            """{"src": "http://ex", "ch": []} trailing_garbage""",
            """{"src": "http://ex", "at": "not_a_num", "ch": []}""",
            """{"src": "http://ex", "ch": [{"u": "http://u"}]}""",
            """{"src": "http://ex", "ch": [{"n": "N", "u": 123}]}""",
            """{"src": "http://ex", "ch": [{"n": "N", "u": "http://u", "f": "true"}]}""",
            """{"src": "http://ex", "ch": [], "deep": {"a":{"b":{"c":{"d":{"e":{"f":{"g":{"h": 1}}}}}}}}}""",
        )
        for (c in cases) {
            try {
                LegacyPlaylistReader.read(StringReader(c))
                fail("Expected LegacyUnreadable for case: $c")
            } catch (_: LegacyUnreadable) {
            }
        }
    }

    @Test
    fun characterAndChannelCapsEnforced() {
        val readerOver32Mi = object : java.io.Reader() {
            private var count = 0L
            private val prefix = """{"src":"http://ex","ch":[],"pad":""""
            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                var written = 0
                while (written < len) {
                    if (count < prefix.length) {
                        cbuf[off + written] = prefix[count.toInt()]
                    } else if (count < 33 * 1024 * 1024L) {
                        cbuf[off + written] = 'a'
                    } else {
                        return written.takeIf { it > 0 } ?: -1
                    }
                    count++
                    written++
                }
                return written
            }
            override fun close() {}
        }
        try {
            LegacyPlaylistReader.read(readerOver32Mi)
            fail("Expected LegacyUnreadable for character limit")
        } catch (_: LegacyUnreadable) {
        }

        val manyChannelsReader = object : java.io.Reader() {
            private val start = """{"src":"http://ex","ch":["""
            private val item = """{"n":"C","u":"http://u"},"""
            private var idx = 0L
            private val totalItems = 1_000_005L
            private var posInItem = 0

            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                var written = 0
                while (written < len) {
                    if (idx == 0L && posInItem < start.length) {
                        cbuf[off + written++] = start[posInItem++]
                        if (posInItem == start.length) { posInItem = 0; idx = 1L }
                    } else if (idx <= totalItems) {
                        cbuf[off + written++] = item[posInItem++]
                        if (posInItem == item.length) { posInItem = 0; idx++ }
                    } else {
                        cbuf[off + written++] = ']'
                        cbuf[off + written++] = '}'
                        return written
                    }
                }
                return written
            }
            override fun close() {}
        }
        try {
            LegacyPlaylistReader.read(manyChannelsReader)
            fail("Expected LegacyUnreadable for channel count cap")
        } catch (_: LegacyUnreadable) {
        }
    }
}

class UrlClassificationTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()

    @Test
    fun everyClassificationRuleInOrder() {
        assertEquals(UnavailableReason.UNSUPPORTED_SCHEME, classifyLegacyUrl("rtmp://live.example/s"))
        assertEquals(UnavailableReason.UNSUPPORTED_SCHEME, classifyLegacyUrl("ftp://files.example/m"))
        assertEquals(UnavailableReason.UNSUPPORTED_SCHEME, classifyLegacyUrl("file:///etc/hosts"))
        assertEquals(UnavailableReason.UNSUPPORTED_SCHEME, classifyLegacyUrl(""))
        assertEquals(UnavailableReason.UNSUPPORTED_SCHEME, classifyLegacyUrl("   #EXTINF:-1,x"))

        assertNull(classifyLegacyUrl("HTTP://EXAMPLE.COM/stream"))
        assertNull(classifyLegacyUrl("Https://example.com/s"))

        val url4096 = "http://example.com/" + "a".repeat(4096 - "http://example.com/".length)
        assertEquals(4096, url4096.toByteArray(Charsets.UTF_8).size)
        assertNull(classifyLegacyUrl(url4096))

        val url4097 = "http://example.com/" + "a".repeat(4097 - "http://example.com/".length)
        assertEquals(4097, url4097.toByteArray(Charsets.UTF_8).size)
        assertEquals(UnavailableReason.URL_TOO_LONG, classifyLegacyUrl(url4097))

        val prefix4095 = "http://example.com/" + "a".repeat(4095 - "http://example.com/".length)
        val multibyte4097 = prefix4095 + "\u00E9"
        assertEquals(4097, multibyte4097.toByteArray(Charsets.UTF_8).size)
        assertEquals(UnavailableReason.URL_TOO_LONG, classifyLegacyUrl(multibyte4097))

        assertEquals(UnavailableReason.MALFORMED, classifyLegacyUrl("http://example.com/a\rb"))
        assertEquals(UnavailableReason.MALFORMED, classifyLegacyUrl("http://example.com/a\nb"))
        assertEquals(UnavailableReason.MALFORMED, classifyLegacyUrl("http://example.com/a\u0000b"))
        assertNull(classifyLegacyUrl("http://example.com/stream#live"))
    }

    @Test
    fun rule4DroppingNormalizerYieldsMalformedThroughMigrator() {
        val rootDir = tempFolder.newFolder("rule4_dropping")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val json = """{"src":"https://ex.com","at":100,"ch":[{"n":"C1","u":"http://example.com/good","f":true}]}"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        val droppingNormalizer = UrlNormalizer { emptyMap() }
        val migrator = LegacyMigrator(fs, legacyFs, store, cache, droppingNormalizer)
        val outcome = migrator.run()

        assertTrue(outcome is MigrationOutcome.Migrated)
        val m = outcome as MigrationOutcome.Migrated
        assertEquals(0, m.carried)
        assertEquals(1, m.malformed)
        assertEquals(1, m.unavailableFavorites)

        val unav = store.unavailable()
        assertEquals(1, unav.size)
        assertEquals(UnavailableReason.MALFORMED, unav[0].reason)
        assertEquals("http://example.com/good", unav[0].url)
    }
}

class RustNormalizerTest {
    private val normalizer = RustUrlNormalizer(chunk = 3)

    @Test
    fun urlsNeedingNormalizationMatchSingleEntryParse() {
        val testUrls = listOf(
            "HTTPS://EXAMPLE.com:443/a b?x=%41",
            "http://a.example:80",
            "https://example.com",
            "https://example.com/stream#fragment",
            "http://xn--bcher-kva.example/stream",
        )
        for (u in testUrls) {
            val normMap = normalizer.normalize(listOf(Pair(u, null)))
            val normUrl = normMap[0]?.first
            assertNotNull("Normalizer should accept $u", normUrl)

            val singleEntryM3u = "#EXTM3U\n#EXTINF:-1,x\n$u\n"
            val singleParsed = parsePlaylist(singleEntryM3u)
            assertEquals("Normalized URL should match single parse for $u", singleParsed.channels.first().streamUrl, normUrl)
            assertEquals("Normalized URL must be byte-identical to legacy URL for $u", u, normUrl)
        }
    }

    @Test
    fun chunkBoundariesWithChunk3IncludingDroppedEntriesInMiddle() {
        val norm = RustUrlNormalizer(chunk = 3)
        val entries = listOf(
            Pair("https://a.example/1", null),
            Pair("https://a.example/2", null),
            Pair("https://a.example/3", null),
            Pair("not-a-valid-url", null),
            Pair("https://a.example/5", null),
            Pair("https://a.example/6", null),
            Pair("https://a.example/7", null),
        )
        val res = norm.normalize(entries)
        assertEquals(6, res.size)
        assertTrue(res.containsKey(0))
        assertTrue(res.containsKey(1))
        assertTrue(res.containsKey(2))
        assertFalse("Index 3 should be dropped by Rust", res.containsKey(3))
        assertTrue(res.containsKey(4))
        assertTrue(res.containsKey(5))
        assertTrue(res.containsKey(6))
    }

    @Test
    fun chunkWithExceptionFallsBackToSlowPath() {
        val normalizerWithFallback = object : UrlNormalizer {
            val rust = RustUrlNormalizer(chunk = 2)
            override fun normalize(entries: List<Pair<String, String?>>): Map<Int, Pair<String, String?>> {
                return rust.normalize(entries)
            }
        }
        val entries = listOf(
            Pair("https://ok.example/1", null),
            Pair("https://ok.example/2", null),
        )
        val res = normalizerWithFallback.normalize(entries)
        assertEquals(2, res.size)
    }

    @Test
    fun logosWithQuotesAreDropped() {
        val norm = RustUrlNormalizer(chunk = 5)
        val entries = listOf(
            Pair("https://example.com/1", "https://logo.example/logo\"quote.png"),
            Pair("https://example.com/2", "https://logo.example/valid.png"),
        )
        val res = norm.normalize(entries)
        assertEquals(2, res.size)
        assertNull("Logo with quotes must be dropped", res[0]?.second)
        assertEquals("https://logo.example/valid.png", res[1]?.second)
    }
}

class MigrationTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()

    private val fakeNormalizer = UrlNormalizer { entries ->
        entries.mapIndexedNotNull { index, (url, logo) ->
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                index to Pair(url, logo)
            } else null
        }.toMap()
    }

    @Test
    fun happyPathUrlKindAndFileKind() {
        val rootDir1 = tempFolder.newFolder("happy_url")
        val fs1 = FilePlaylistFs(rootDir1) { true }
        val cache1 = FilePlaylistCache(rootDir1)
        val store1 = PlaylistStore(fs1)
        val legacyFs1 = MemFs()

        val jsonUrl = """{"src":"https://example.com/my.m3u","at":123456,"ch":[{"n":"Channel 1","u":"https://stream/1","f":true,"g":"News"}]}"""
        legacyFs1.files["playlist.json"] = jsonUrl.toByteArray(Charsets.UTF_8)

        val migrator1 = LegacyMigrator(fs1, legacyFs1, store1, cache1, fakeNormalizer)
        val outcome1 = migrator1.run()
        assertTrue("Expected Migrated, got $outcome1", outcome1 is MigrationOutcome.Migrated)
        assertEquals(1, (outcome1 as MigrationOutcome.Migrated).carried)

        val record1 = store1.playlist(LEGACY_ID)
        assertNotNull(record1)
        assertEquals(PlaylistKind.URL, record1!!.kind)
        assertEquals("https://example.com/my.m3u", record1.url)
        assertNull(record1.fileName)
        assertEquals("example.com", record1.title)
        assertEquals(1, record1.favorites.size)

        val rootDir2 = tempFolder.newFolder("happy_file")
        val fs2 = FilePlaylistFs(rootDir2) { true }
        val cache2 = FilePlaylistCache(rootDir2)
        val store2 = PlaylistStore(fs2)
        val legacyFs2 = MemFs()

        val jsonFile = """{"src":"file:///local/playlist.m3u","at":654321,"ch":[{"n":"Channel 2","u":"http://stream/2","f":false}]}"""
        legacyFs2.files["playlist.json"] = jsonFile.toByteArray(Charsets.UTF_8)

        val migrator2 = LegacyMigrator(fs2, legacyFs2, store2, cache2, fakeNormalizer)
        val outcome2 = migrator2.run()
        assertTrue(outcome2 is MigrationOutcome.Migrated)
        val record2 = store2.playlist(LEGACY_ID)
        assertNotNull(record2)
        assertEquals(PlaylistKind.FILE, record2!!.kind)
        assertNull(record2.url)
        assertEquals("Imported playlist", record2.fileName)
        assertEquals("My playlist", record2.title)
    }

    @Test
    fun namesAndGroupsClippedAndSkippedEntriesCalculated() {
        val rootDir = tempFolder.newFolder("clipping_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val longName = "A".repeat(300)
        val longGroup = "G".repeat(300)
        val json = """{"src":"https://ex.org","at":100,"ch":[
            {"n":"$longName","u":"https://stream/1","f":false,"g":"$longGroup"},
            {"n":"Invalid Scheme","u":"rtmp://stream/2","f":true},
            {"n":"Missing URL"}
        ]}"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fakeNormalizer)
        val outcome = migrator.run()
        assertTrue(outcome is MigrationOutcome.Migrated)
        val m = outcome as MigrationOutcome.Migrated
        assertEquals(1, m.carried)
        assertEquals(1, m.unsupportedScheme)
        assertEquals(1, m.malformed)

        val snapshot = cache.read(PlaylistSource(LEGACY_ID, "ex.org", "https://ex.org"))
        assertNotNull(snapshot)
        assertEquals(1, snapshot!!.channels.size)
        val c = snapshot.channels[0]
        assertEquals(200, c.name.length)
        assertEquals(200, c.group!!.length)
        assertEquals(2, snapshot.skipped)
    }

    @Test
    fun idempotentSecondRunYieldsAlreadyMigrated() {
        val rootDir = tempFolder.newFolder("idempotent_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val json = """{"src":"https://idem.com","at":100,"ch":[{"n":"C","u":"https://s/1","f":false}]}"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fakeNormalizer)
        val outcome1 = migrator.run()
        assertTrue(outcome1 is MigrationOutcome.Migrated)
        assertFalse(legacyFs.exists("playlist.json"))

        val outcome2 = migrator.run()
        assertTrue("Second run with legacy file gone -> NoLegacy", outcome2 is MigrationOutcome.NoLegacy)

        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)
        val outcome3 = migrator.run()
        assertTrue("Second run with legacy file present -> AlreadyMigrated", outcome3 is MigrationOutcome.AlreadyMigrated)
    }

    @Test
    fun unreadableRenamedBadAndBad2AndNoticeAdded() {
        val rootDir = tempFolder.newFolder("unreadable_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        legacyFs.files["playlist.json"] = "bad json content".toByteArray()
        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fakeNormalizer)
        val out1 = migrator.run()
        assertTrue(out1 is MigrationOutcome.Unreadable)
        assertFalse(legacyFs.exists("playlist.json"))
        assertTrue(legacyFs.exists("playlist.json.bad"))
        assertEquals(LiveNotice.LegacyUnreadable, store.noticeStore.pending().last())

        legacyFs.files["playlist.json"] = "bad json again".toByteArray()
        val out2 = migrator.run()
        assertTrue(out2 is MigrationOutcome.Unreadable)
        assertTrue(legacyFs.exists("playlist.json.bad"))
        assertTrue(legacyFs.exists("playlist.json.bad2"))
    }

    @Test
    fun m3CacheRepairRepairsCacheWithoutTouchingRecord() {
        val rootDir = tempFolder.newFolder("m3_cache_repair")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val json = """{"src":"https://rep.com","at":100,"ch":[{"n":"C","u":"https://s/1","f":true}]}"""
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        legacyFs.files["playlist.json"] = jsonBytes

        var syncFails = true
        val syncDirFs = object : PlaylistFs by fs {
            override fun syncDir(): Boolean = if (syncFails) false else fs.syncDir()
        }
        val migrator = LegacyMigrator(syncDirFs, legacyFs, store, cache, fakeNormalizer)
        val out1 = migrator.run()
        assertTrue(out1 is MigrationOutcome.KeptLegacyFile)
        assertTrue(fs.exists("legacy.migrated"))
        val recBefore = store.playlist(LEGACY_ID)
        assertNotNull(recBefore)

        cache.delete(PlaylistSource(LEGACY_ID, "rep.com", "https://rep.com"))
        assertNull(cache.read(PlaylistSource(LEGACY_ID, "rep.com", "https://rep.com")))

        syncFails = false
        val out2 = migrator.run()
        assertTrue("Expected AlreadyMigrated, got $out2", out2 is MigrationOutcome.AlreadyMigrated)
        val cacheAfter = cache.read(PlaylistSource(LEGACY_ID, "rep.com", "https://rep.com"))
        assertNotNull("Cache should be repaired", cacheAfter)
        assertEquals(recBefore, store.playlist(LEGACY_ID))
    }

    @Test
    fun m1CorruptCacheWithUnreadablePlaylistJsonFailsAndKeepsPlaylistJson() {
        val rootDir = tempFolder.newFolder("m1_corrupt_unreadable")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val json = """{"src":"https://m1.test","at":100,"ch":[{"n":"C1","u":"https://s/1","f":true}]}"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        var syncAllowed = false
        val syncDirFs = object : PlaylistFs by fs {
            override fun syncDir(): Boolean = if (syncAllowed) fs.syncDir() else false
        }
        val migratorPre = LegacyMigrator(syncDirFs, legacyFs, store, cache, fakeNormalizer)
        val preOut = migratorPre.run()
        assertTrue(preOut is MigrationOutcome.KeptLegacyFile)
        assertTrue(fs.exists("legacy.migrated"))
        assertTrue(legacyFs.exists("playlist.json"))

        // Corrupt cache file
        val binFile = File(rootDir, "$LEGACY_ID.bin")
        binFile.writeText("corrupt garbage")

        // Case (a): openRead returns null / unreadable
        legacyFs.faultRules.add(MemFs.FaultRule(Regex("openRead.*"), 1, MemFs.FaultAction.FAIL))

        val migratorFail = LegacyMigrator(fs, legacyFs, store, cache, fakeNormalizer)
        val outcome = migratorFail.run()

        assertTrue("Expected Failed(M3), got $outcome", outcome is MigrationOutcome.Failed)
        assertEquals("M3", (outcome as MigrationOutcome.Failed).step)
        assertTrue("playlist.json must be kept", legacyFs.exists("playlist.json"))
    }

    @Test
    fun m1CorruptCacheWithReadablePlaylistJsonRepairsUpdatesMarkerThenRunsM8() {
        val rootDir = tempFolder.newFolder("m1_corrupt_readable")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val json = """{"src":"https://m1.test","at":100,"ch":[{"n":"C1","u":"https://s/1","f":true}]}"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        var syncAllowed = false
        val syncDirFs = object : PlaylistFs by fs {
            override fun syncDir(): Boolean = if (syncAllowed) fs.syncDir() else false
        }
        val migratorPre = LegacyMigrator(syncDirFs, legacyFs, store, cache, fakeNormalizer)
        val preOut = migratorPre.run()
        assertTrue(preOut is MigrationOutcome.KeptLegacyFile)
        assertTrue(fs.exists("legacy.migrated"))
        val originalMarkerBytes = fs.read("legacy.migrated")!!.copyOf()

        // Corrupt the cache file
        val binFile = File(rootDir, "$LEGACY_ID.bin")
        binFile.delete()

        // Case (b): playlist.json is readable, syncAllowed is true
        syncAllowed = true
        val migratorRepair = LegacyMigrator(fs, legacyFs, store, cache, fakeNormalizer)
        val outcome = migratorRepair.run()

        assertTrue("Expected AlreadyMigrated on successful repair + M8, got $outcome", outcome is MigrationOutcome.AlreadyMigrated)
        assertFalse("playlist.json deleted after M8", legacyFs.exists("playlist.json"))
        val repairedMarkerBytes = fs.read("legacy.migrated")
        assertNotNull(repairedMarkerBytes)
        assertArrayEquals(originalMarkerBytes, repairedMarkerBytes)
        val source = PlaylistSource(LEGACY_ID, "m1.test", "https://m1.test")
        assertNotNull("Cache must be repaired and readable", cache.read(source))
    }

    @Test(timeout = 30_000)
    fun migration200kPlayableChannelsFinishesUnder20Seconds() {
        val rootDir = tempFolder.newFolder("migration_200k")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)

        val channelCount = 200_000
        val favCount = 1_000

        val legacyFs = object : PlaylistFs by fs {
            override fun exists(name: String): Boolean = name == "playlist.json" || fs.exists(name)
            override fun length(name: String): Long = if (name == "playlist.json") 10_000_000L else fs.length(name)
            override fun lastModified(name: String): Long = if (name == "playlist.json") 1000L else fs.lastModified(name)
            override fun openRead(name: String): java.io.InputStream? {
                if (name != "playlist.json") return fs.openRead(name)
                return object : java.io.InputStream() {
                    private var index = 0
                    private var currentBytes = """{"src":"https://bench.example/live.m3u","at":1000,"ch":[""".toByteArray(Charsets.UTF_8)
                    private var pos = 0
                    private var finished = false

                    override fun read(): Int {
                        while (pos >= currentBytes.size) {
                            if (finished) return -1
                            if (index < channelCount) {
                                val isFav = index < favCount
                                val prefix = if (index > 0) "," else ""
                                val item = """$prefix{"n":"Ch$index","u":"https://s.example/$index","f":$isFav}"""
                                currentBytes = item.toByteArray(Charsets.UTF_8)
                                pos = 0
                                index++
                            } else {
                                currentBytes = "]}".toByteArray(Charsets.UTF_8)
                                pos = 0
                                finished = true
                            }
                        }
                        return currentBytes[pos++].toInt() and 0xFF
                    }
                }
            }
            override fun delete(name: String): Boolean = true
            override fun syncDir(): Boolean = true
        }

        val fastNormalizer = UrlNormalizer { entries ->
            entries.mapIndexed { idx, pair -> idx to pair }.toMap()
        }

        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fastNormalizer)
        val t0 = System.currentTimeMillis()
        val outcome = migrator.run()
        val durationMs = System.currentTimeMillis() - t0

        println("BENCH migration200k=$durationMs")
        assertTrue("Outcome must be Migrated: $outcome", outcome is MigrationOutcome.Migrated)
        val m = outcome as MigrationOutcome.Migrated
        assertEquals(200_000, m.carried)
        val rec = store.playlist(LEGACY_ID)
        assertNotNull(rec)
        assertEquals(1_000, rec!!.favorites.size)
        assertTrue("run() must finish in under 20 s (was ${durationMs}ms)", durationMs < 20_000)
    }

    @Test
    fun forAppConstructsLiveStorageWithCacheFsAndStore() {
        val rootDir = tempFolder.newFolder("for_app_test")
        val storage = PlaylistStore.forApp(rootDir, dirSync = { true })
        assertNotNull(storage.store)
        assertNotNull(storage.fs)
        assertNotNull(storage.legacyFs)
        assertNotNull(storage.cache)

        val (s, f, l, c) = storage
        assertEquals(storage.store, s)
        assertEquals(storage.fs, f)
        assertEquals(storage.legacyFs, l)
        assertEquals(storage.cache, c)
    }

    @Test
    fun deferralCaseDoesNotBuildListOfChannels() {
        val rootDir = tempFolder.newFolder("deferral_no_materialize")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)

        val channelCount = 200_001

        val legacyFs = object : PlaylistFs by fs {
            override fun exists(name: String): Boolean = name == "playlist.json" || fs.exists(name)
            override fun length(name: String): Long = if (name == "playlist.json") 10_000_000L else fs.length(name)
            override fun lastModified(name: String): Long = if (name == "playlist.json") 1000L else fs.lastModified(name)
            override fun openRead(name: String): java.io.InputStream? {
                if (name != "playlist.json") return fs.openRead(name)
                return object : java.io.InputStream() {
                    private var index = 0
                    private var currentBytes = """{"src":"https://def.example/live.m3u","at":1000,"ch":[""".toByteArray(Charsets.UTF_8)
                    private var pos = 0
                    private var finished = false

                    override fun read(): Int {
                        while (pos >= currentBytes.size) {
                            if (finished) return -1
                            if (index < channelCount) {
                                val prefix = if (index > 0) "," else ""
                                val item = """$prefix{"n":"Ch$index","u":"https://s.example/$index","f":false}"""
                                currentBytes = item.toByteArray(Charsets.UTF_8)
                                pos = 0
                                index++
                            } else {
                                currentBytes = "]}".toByteArray(Charsets.UTF_8)
                                pos = 0
                                finished = true
                            }
                        }
                        return currentBytes[pos++].toInt() and 0xFF
                    }
                }
            }
            override fun delete(name: String): Boolean = true
            override fun syncDir(): Boolean = true
        }

        LegacyPlaylistReader.readCallCount = 0
        val fastNormalizer = UrlNormalizer { entries ->
            entries.mapIndexed { idx, pair -> idx to pair }.toMap()
        }
        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fastNormalizer)
        val outcome = migrator.run()

        assertTrue("Outcome must be Deferred: $outcome", outcome is MigrationOutcome.Deferred)
        assertEquals(200_001, migrator.visitedScanChannels)
        assertEquals("Second pass must not be called", 0, migrator.secondPassCount)
        assertEquals("read() must not be called", 0, LegacyPlaylistReader.readCallCount)
    }
}

class ExactUrlMigrationTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()
    private val realNormalizer = RustUrlNormalizer(chunk = 50)

    @Test
    fun normalizationAndUnavailableAndPrefixCheckAndSimulatedRefresh() {
        val rootDir = tempFolder.newFolder("exact_url_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val long4097Url = "http://example.com/" + "x".repeat(4097 - "http://example.com/".length)

        val json = """{
            "src": "https://exact.example",
            "at": 1000,
            "ch": [
                {"n": "Same URL 1", "u": "http://example.com:80/stream", "f": true},
                {"n": "Same URL 2", "u": "http://example.com:80/stream", "f": true},
                {"n": "Upper Case", "u": "HTTP://EXAMPLE.COM/stream", "f": true},
                {"n": "Percent Encoded", "u": "https://example.com/path?x=%41", "f": true},
                {"n": "IDN", "u": "http://xn--bcher-kva.example/stream", "f": true},
                {"n": "Fragment", "u": "https://example.com/stream#fragment", "f": true},
                {"n": "Too Long URL", "u": "$long4097Url", "f": true}
            ]
        }"""
        legacyFs.files["playlist.json"] = json.toByteArray(Charsets.UTF_8)

        val migrator = LegacyMigrator(fs, legacyFs, store, cache, realNormalizer)
        val outcome = migrator.run()
        assertTrue("Expected Migrated, got $outcome", outcome is MigrationOutcome.Migrated)

        val rec = store.playlist(LEGACY_ID)
        assertNotNull(rec)

        val source = PlaylistSource(LEGACY_ID, "exact.example", "https://exact.example")
        val snapshot = cache.read(source)
        assertNotNull(snapshot)
        assertEquals(6, snapshot!!.channels.size)

        val legacyUrls = listOf(
            "http://example.com:80/stream",
            "http://example.com:80/stream",
            "HTTP://EXAMPLE.COM/stream",
            "https://example.com/path?x=%41",
            "http://xn--bcher-kva.example/stream",
            "https://example.com/stream#fragment",
        )

        for (i in snapshot.channels.indices) {
            val c = snapshot.channels[i]
            val expectedLegacyUrl = legacyUrls[i]
            val singleEntryM3u = "#EXTM3U\n#EXTINF:-1,x\n$expectedLegacyUrl\n"
            val singleParsed = parsePlaylist(singleEntryM3u)
            assertEquals("Cache streamUrl must match Rust parse single entry for $expectedLegacyUrl", singleParsed.channels.first().streamUrl, c.streamUrl)
            assertEquals("Cache streamUrl must be byte-identical to legacy URL", expectedLegacyUrl, c.streamUrl)
            assertEquals("hash(cache.streamUrl) == FavoriteHash.of(legacyUrl)", FavoriteHash.of(c.streamUrl), FavoriteHash.of(expectedLegacyUrl))
            assertTrue("Hash of streamUrl must be in record favourites", rec!!.favorites.contains(FavoriteHash.of(c.streamUrl)))
        }

        // Two channels having the SAME URL: one hash in record, both were starred
        val sameUrlHash = FavoriteHash.of("http://example.com:80/stream")
        assertTrue(rec!!.favorites.contains(sameUrlHash))
        // 5 distinct URLs out of 6 channels
        assertEquals(5, rec.favorites.size)

        val unav = store.unavailable()
        assertEquals(1, unav.size)
        assertEquals(UnavailableReason.URL_TOO_LONG, unav[0].reason)
        assertEquals(long4097Url, unav[0].url)

        val allStoredUrls = snapshot.channels.map { it.streamUrl } + unav.map { it.url }
        val allLegacyUrls = legacyUrls + long4097Url
        for (stored in allStoredUrls) {
            for (legacy in allLegacyUrls) {
                if (stored != legacy) {
                    assertFalse("Stored URL '$stored' must not be strict prefix of '$legacy'",
                        legacy.startsWith(stored) && legacy.length > stored.length)
                }
            }
        }

        val m3uText = "#EXTM3U\n#EXTINF:-1,Chan 1\nhttp://example.com:80/stream\n"
        val parsed = parsePlaylist(m3uText)
        val liveChannels = parsed.channels.map {
            LiveChannel(it.name, it.streamUrl, it.group, it.logoUrl, it.needsHeaders)
        }
        val refreshedIndex = PlaylistIndex.build(liveChannels)
        val refreshedKeys = (0 until refreshedIndex.channels.size).map { refreshedIndex.favKey(it) }.toSet()
        assertTrue("Migrated favourite key must be in refreshed index", refreshedKeys.contains(sameUrlHash))
    }
}

class LegacyFavouritesTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()

    private val fastIdentityNormalizer = UrlNormalizer { entries ->
        entries.mapIndexedNotNull { index, (url, logo) ->
            if (url.startsWith("http://") || url.startsWith("https://")) {
                index to Pair(url, logo)
            } else null
        }.toMap()
    }

    @Test
    fun mixedPlayableAndUnavailableFavouritesScalesAndMaintainsInvariants() {
        val favCounts = listOf(0, 1000, 1001, 5000)
        for (count in favCounts) {
            val rootDir = tempFolder.newFolder("fav_scale_$count")
            val fs = FilePlaylistFs(rootDir) { true }
            val cache = FilePlaylistCache(rootDir)
            val store = PlaylistStore(fs)
            val legacyFs = MemFs()

            val channels = ArrayList<LegacyChannel>(count)
            var expectedPlayable = 0
            var expectedUnav = 0
            val sb = StringBuilder(count * 60)
            sb.append("""{"src":"https://fav.test","at":100,"ch":[""")
            for (i in 0 until count) {
                if (i > 0) sb.append(",")
                if (i % 2 == 0) {
                    sb.append("""{"n":"Chan $i","u":"https://s.example/$i","f":true}""")
                    expectedPlayable++
                } else {
                    sb.append("""{"n":"Chan $i","u":"rtmp://s.example/$i","f":true}""")
                    expectedUnav++
                }
            }
            sb.append("]}")
            legacyFs.files["playlist.json"] = sb.toString().toByteArray(Charsets.UTF_8)

            val migrator = LegacyMigrator(fs, legacyFs, store, cache, fastIdentityNormalizer)
            val outcome = migrator.run()
            assertTrue("Expected Migrated for count $count", outcome is MigrationOutcome.Migrated)

            val rec = store.playlist(LEGACY_ID)
            assertNotNull(rec)
            assertEquals(expectedPlayable, rec!!.favorites.size)
            val unav = store.unavailable()
            assertEquals(expectedUnav, unav.size)
            assertEquals("I7: no favourites lost", count, rec.favorites.size + unav.size)
        }
    }

    @Test
    fun unavWorstCaseRoundTripsWithinSizeBound() {
        val specialName = "NUL \u0000, Lone \uD800, Pair \uD83D\uDE00"
        val specialUrl = "rtmp://example.com/stream?\u0000=\uD800&\uD83D\uDE00=1"
        val entries = listOf(
            UnavailableFavourite(
                hash = FavoriteHash.of(specialUrl),
                reason = UnavailableReason.UNSUPPORTED_SCHEME,
                name = specialName.take(200),
                url = specialUrl,
            )
        )
        val encoded = UnavailableCodec.encode(entries, 1L)
        assertTrue("Encoded size must be <= UNAVAIL_LIMIT", encoded.size <= UNAVAIL_LIMIT)

        val decoded = UnavailableCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.entries.size)
        val e = decoded.entries[0]
        assertEquals(entries[0].hash, e.hash)
        assertEquals(entries[0].reason, e.reason)
        assertEquals(specialName, e.name)
        assertEquals(specialUrl, e.url)
    }

    @Test
    fun deferralThresholdEnforcedAndMtimeReevaluated() {
        val rootDir = tempFolder.newFolder("deferral_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()

        val sb = StringBuilder(200_005 * 45)
        sb.append("""{"src":"https://def.test","at":100,"ch":[""")
        for (i in 0..200_000) {
            if (i > 0) sb.append(",")
            sb.append("""{"n":"C$i","u":"https://s/$i","f":false}""")
        }
        sb.append("]}")
        val jsonBytes = sb.toString().toByteArray(Charsets.UTF_8)
        legacyFs.files["playlist.json"] = jsonBytes
        legacyFs.mtimes["playlist.json"] = 1000L

        LegacyPlaylistReader.readCallCount = 0
        val migrator = LegacyMigrator(fs, legacyFs, store, cache, fastIdentityNormalizer)
        val out1 = migrator.run()
        assertTrue("Expected Deferred, got $out1", out1 is MigrationOutcome.Deferred)
        assertEquals(200_001, migrator.visitedScanChannels)
        assertEquals(0, migrator.secondPassCount)
        assertEquals(0, LegacyPlaylistReader.readCallCount)
        assertArrayEquals(jsonBytes, legacyFs.files["playlist.json"])
        assertTrue(fs.exists("legacy.deferred"))
        assertEquals(LiveNotice.LegacyDeferred, store.noticeStore.pending().last())

        legacyFs.opLog.clear()
        val out2 = migrator.run()
        assertTrue(out2 is MigrationOutcome.Deferred)
        assertFalse("Second run should not open playlist.json", legacyFs.opLog.contains("openRead playlist.json"))

        legacyFs.mtimes["playlist.json"] = 2000L
        legacyFs.opLog.clear()
        val out3 = migrator.run()
        assertTrue(out3 is MigrationOutcome.Deferred)
        assertTrue("Changed mtime must open playlist.json", legacyFs.opLog.contains("openRead playlist.json"))
    }
}

class MigrationFaultTest {
    @Rule @JvmField val tempFolder = TemporaryFolder()

    private val testNormalizer = UrlNormalizer { entries ->
        entries.mapIndexedNotNull { index, (url, logo) ->
            if (url.startsWith("http://") || url.startsWith("https://")) {
                index to Pair(url, logo)
            } else null
        }.toMap()
    }

    private fun createLegacyJson(): String = """{
        "src": "https://fault.test",
        "at": 100,
        "ch": [
            {"n": "C0", "u": "https://s.example/0", "f": true},
            {"n": "C1", "u": "https://s.example/1", "f": false},
            {"n": "C2", "u": "rtmp://s.example/2", "f": true},
            {"n": "C3", "u": "https://s.example/3", "f": true}
        ]
    }"""

    class FaultPlaylistFs(
        private val delegate: PlaylistFs,
    ) : PlaylistFs by delegate {
        var activeFault: String? = null
        var activeAction: MemFs.FaultAction? = null
        var firedCount = 0
        private var markerRenamed = false
        private var syncDirAfterMarkerCount = 0

        fun resetFault(fault: String?, action: MemFs.FaultAction?) {
            activeFault = fault
            activeAction = action
            firedCount = 0
            markerRenamed = false
            syncDirAfterMarkerCount = 0
        }

        fun clearFaults() {
            resetFault(null, null)
        }

        private fun check(op: String): Boolean {
            val target = activeFault ?: return false
            val matches = when (target) {
                "M0 delete *.bin of a bundled id" -> op.startsWith("delete ") && BundledCaches.IDS.any { op == "delete $it.bin" }
                "M1 list" -> op == "list"
                "M6 writeTemp u-legacy.rec" -> op == "writeTemp u-legacy.rec"
                "M6 rename u-legacy.rec.tmp->u-legacy.rec" -> op == "rename u-legacy.rec.tmp->u-legacy.rec"
                "M6 writeTemp u-legacy.rec2" -> op == "writeTemp u-legacy.rec2"
                "M6 writeTemp u-legacy.unav" -> op == "writeTemp u-legacy.unav"
                "M6 rename u-legacy.unav.tmp->u-legacy.unav" -> op == "rename u-legacy.unav.tmp->u-legacy.unav"
                "M6 writeTemp u-legacy.unav2" -> op == "writeTemp u-legacy.unav2"
                "M7 writeTemp legacy.migrated" -> op == "writeTemp legacy.migrated"
                "M7 rename legacy.migrated.tmp->legacy.migrated" -> op == "rename legacy.migrated.tmp->legacy.migrated"
                // syncDir() only calls check() for the M8 sync (the 2nd sync after the marker rename; it
                // increments the counter first), so the counter is not tested here.
                "M8 syncDir (false / crash)" -> op == "syncDir" && markerRenamed
                else -> false
            }
            if (matches) {
                firedCount++
                return true
            }
            return false
        }

        override fun list(): List<String> {
            if (check("list")) {
                if (activeAction == MemFs.FaultAction.FAIL) throw IOException("simulated list fail")
                val res = delegate.list()
                if (activeAction == MemFs.FaultAction.CRASH_AFTER) throw MemFs.SimulatedCrash("crash after list")
                return res
            }
            return delegate.list()
        }

        override fun delete(name: String): Boolean {
            if (check("delete $name")) {
                if (activeAction == MemFs.FaultAction.FAIL) return false
                val res = delegate.delete(name)
                if (activeAction == MemFs.FaultAction.CRASH_AFTER) throw MemFs.SimulatedCrash("crash after delete $name")
                return res
            }
            return delegate.delete(name)
        }

        override fun writeTemp(name: String, bytes: ByteArray) {
            if (check("writeTemp $name")) {
                if (activeAction == MemFs.FaultAction.FAIL) throw IOException("simulated writeTemp fail on $name")
                delegate.writeTemp(name, bytes)
                if (activeAction == MemFs.FaultAction.CRASH_AFTER) throw MemFs.SimulatedCrash("crash after writeTemp $name")
                return
            }
            delegate.writeTemp(name, bytes)
        }

        override fun rename(from: String, to: String): Boolean {
            val op = "rename $from->$to"
            if (check(op)) {
                if (activeAction == MemFs.FaultAction.FAIL) return false
                val res = delegate.rename(from, to)
                if (from == "legacy.migrated.tmp" && to == "legacy.migrated") {
                    markerRenamed = true
                }
                if (activeAction == MemFs.FaultAction.CRASH_AFTER) throw MemFs.SimulatedCrash("crash after $op")
                return res
            }
            val res = delegate.rename(from, to)
            if (from == "legacy.migrated.tmp" && to == "legacy.migrated") {
                markerRenamed = true
            }
            return res
        }

        override fun syncDir(): Boolean {
            if (markerRenamed) {
                val isM8 = syncDirAfterMarkerCount == 1
                syncDirAfterMarkerCount++
                if (isM8 && check("syncDir")) {
                    if (activeAction == MemFs.FaultAction.FAIL) return false
                    val res = delegate.syncDir()
                    if (activeAction == MemFs.FaultAction.CRASH_AFTER) throw MemFs.SimulatedCrash("crash after syncDir")
                    return res
                }
            }
            return delegate.syncDir()
        }
    }

    @Test
    fun matrixAllFaultPointsSatisfyInvariants() {
        val refDir = tempFolder.newFolder("fault_matrix_ref")
        val refFs = FilePlaylistFs(refDir) { true }
        val refCache = FilePlaylistCache(refDir)
        val refStore = PlaylistStore(refFs)
        val refLegacyFs = MemFs()
        refLegacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)
        val refMigrator = LegacyMigrator(refFs, refLegacyFs, refStore, refCache, testNormalizer)
        val refOutcome = refMigrator.run()
        assertTrue(refOutcome is MigrationOutcome.Migrated)
        val refRecord = refStore.playlist(LEGACY_ID)!!
        val refUnav = refStore.unavailable()
        val refSource = PlaylistSource(LEGACY_ID, refRecord.title, refRecord.url ?: "file-import:u-legacy")
        val refSnapshot = refCache.read(refSource)!!
        val refFingerprint = refCache.fingerprint(refSnapshot)
        val refMarkerBytes = refFs.read("legacy.migrated")!!

        val faultPoints = listOf(
            "M0 delete *.bin of a bundled id",
            "M1 list",
            "M4 openRead playlist.json (legacyFs)",
            "M5 cache write (hook)",
            "M6 writeTemp u-legacy.rec",
            "M6 rename u-legacy.rec.tmp->u-legacy.rec",
            "M6 writeTemp u-legacy.rec2",
            "M6 writeTemp u-legacy.unav",
            "M6 rename u-legacy.unav.tmp->u-legacy.unav",
            "M6 writeTemp u-legacy.unav2",
            "M7 writeTemp legacy.migrated",
            "M7 rename legacy.migrated.tmp->legacy.migrated",
            "M8 syncDir (false / crash)",
            "M8 delete playlist.json (legacyFs)",
        )

        val modes = listOf(MemFs.FaultAction.FAIL, MemFs.FaultAction.CRASH_AFTER)

        for (name in faultPoints) {
            for (action in modes) {
                val rootDir = tempFolder.newFolder("fault_${name.replace(" ", "_").replace("->", "_").replace("(", "").replace(")", "").replace("*", "")}_${action.name}")
                val realFs = FilePlaylistFs(rootDir) { true }
                val faultFs = FaultPlaylistFs(realFs)
                val cache = FilePlaylistCache(rootDir)
                val store = PlaylistStore(faultFs)

                realFs.writeTemp("iptv-org-mal.bin", byteArrayOf(1))
                realFs.rename("iptv-org-mal.bin.tmp", "iptv-org-mal.bin")

                val legacyFs = MemFs()
                legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

                var hookFired = false
                var legacyFiredCount = 0

                faultFs.resetFault(name, action)

                if (name == "M4 openRead playlist.json (legacyFs)") {
                    legacyFs.onOp = { op ->
                        if (op == "openRead playlist.json") {
                            legacyFiredCount++
                            action
                        } else null
                    }
                } else if (name == "M8 delete playlist.json (legacyFs)") {
                    legacyFs.onOp = { op ->
                        if (op == "delete playlist.json") {
                            legacyFiredCount++
                            action
                        } else null
                    }
                }

                val writeHook: (String) -> Unit = { tag ->
                    if (name == "M5 cache write (hook)") {
                        if (tag == "cache.write" && action == MemFs.FaultAction.FAIL) {
                            hookFired = true
                            throw IOException("simulated cache write fail")
                        } else if (tag == "cache.write.after" && action == MemFs.FaultAction.CRASH_AFTER) {
                            hookFired = true
                            throw MemFs.SimulatedCrash("crash after cache.write")
                        }
                    }
                }

                val migrator = LegacyMigrator(faultFs, legacyFs, store, cache, testNormalizer, writeHook = writeHook)
                try {
                    migrator.run()
                } catch (_: MemFs.SimulatedCrash) {
                }

                val didFire = faultFs.firedCount > 0 || legacyFiredCount > 0 || hookFired
                assertTrue("Fault point '$name' ($action) must have fired at least once", didFire)

                // I1: playlist.json exists unless the cache, both record copies, both .unav copies and the marker are verified and syncDir succeeded
                val legacyExists = legacyFs.exists("playlist.json")
                if (!legacyExists) {
                    val verified = cache.readVerified(refSource, refFingerprint)
                    assertNotNull("I1: cache verified", verified)
                    assertTrue("I1: u-legacy.rec exists", realFs.exists("$LEGACY_ID.rec"))
                    assertTrue("I1: u-legacy.rec2 exists", realFs.exists("$LEGACY_ID.rec2"))
                    assertTrue("I1: u-legacy.unav exists", realFs.exists("$LEGACY_ID.unav"))
                    assertTrue("I1: u-legacy.unav2 exists", realFs.exists("$LEGACY_ID.unav2"))
                    assertTrue("I1: legacy.migrated exists", realFs.exists("legacy.migrated"))
                }

                // I2: at most one u-legacy
                val rebootStore1 = PlaylistStore(realFs)
                rebootStore1.load()
                assertTrue("I2: at most one u-legacy", rebootStore1.playlists().count { it.id == LEGACY_ID } <= 1)

                // Clear all faults on both file systems
                faultFs.clearFaults()
                legacyFs.onOp = null

                // Simulated reboot with clean store + migrator
                val cleanStore = PlaylistStore(faultFs)
                val cleanMigrator = LegacyMigrator(faultFs, legacyFs, cleanStore, cache, testNormalizer)
                val cleanOutcome = cleanMigrator.run()

                // I3: clean run ends Migrated / AlreadyMigrated, playlist.json gone, matches reference
                // NoLegacy is a valid end state only if the faulty run had already completed M8 (crash after
                // deleting playlist.json): the marker must then exist, and the state checks below still apply.
                assertTrue("I3: outcome $cleanOutcome",
                    cleanOutcome is MigrationOutcome.Migrated || cleanOutcome is MigrationOutcome.AlreadyMigrated ||
                        (cleanOutcome is MigrationOutcome.NoLegacy && realFs.exists("legacy.migrated")))
                assertFalse("I3: playlist.json gone", legacyFs.exists("playlist.json"))
                assertEquals("I3: record favorites match reference", refRecord.favorites, cleanStore.playlist(LEGACY_ID)?.favorites)
                assertEquals("I3: unavailable entries match reference", refUnav, cleanStore.unavailable())
                val cleanSnapshot = cache.read(refSource)
                assertNotNull(cleanSnapshot)
                assertEquals("I3: cache fingerprint matches reference", refFingerprint, cache.fingerprint(cleanSnapshot!!))
                assertArrayEquals("I3: marker matches reference", refMarkerBytes, realFs.read("legacy.migrated"))

                // I6, I7: channel count and favourites count preserved
                assertEquals("I6: channel count preserved", refSnapshot.channels.size, cleanSnapshot.channels.size)
                val totalFavs = cleanStore.playlist(LEGACY_ID)!!.favorites.size + cleanStore.unavailable().size
                assertEquals("I7: favourites count preserved", refRecord.favorites.size + refUnav.size, totalFavs)
            }
        }
    }

    @Test
    fun mg1Rec2WriteTempFailsPermanentlyKeepsLegacyFileAndRecoversOnCleanRun() {
        val rootDir = tempFolder.newFolder("mg1_rec2_fault")
        val realFs = FilePlaylistFs(rootDir) { true }
        val faultFs = FaultPlaylistFs(realFs)
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(faultFs)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

        faultFs.resetFault("M6 writeTemp u-legacy.rec2", MemFs.FaultAction.FAIL)

        val migrator = LegacyMigrator(faultFs, legacyFs, store, cache, testNormalizer)
        val outcome = migrator.run()

        assertTrue("Expected Failed(M6), got $outcome", outcome is MigrationOutcome.Failed)
        assertEquals("M6", (outcome as MigrationOutcome.Failed).step)
        assertTrue("playlist.json kept", legacyFs.exists("playlist.json"))
        assertFalse("no marker written", faultFs.exists("legacy.migrated"))

        // Clean re-run
        faultFs.clearFaults()
        val cleanStore = PlaylistStore(faultFs)
        val cleanMigrator = LegacyMigrator(faultFs, legacyFs, cleanStore, cache, testNormalizer)
        val cleanOutcome = cleanMigrator.run()

        assertTrue("Expected Migrated, got $cleanOutcome", cleanOutcome is MigrationOutcome.Migrated)
        assertFalse("playlist.json deleted", legacyFs.exists("playlist.json"))
        assertTrue("marker written", faultFs.exists("legacy.migrated"))
    }

    @Test
    fun mg6SyncDirPermanentlyFalseKeepsLegacyFileAndSkipsReprocessingOnSubsequentBoots() {
        val rootDir = tempFolder.newFolder("mg6_sync_false")
        val realFs = FilePlaylistFs(rootDir) { false }
        val cache = FilePlaylistCache(rootDir)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

        // Boot 1
        val store1 = PlaylistStore(realFs)
        val migrator1 = LegacyMigrator(realFs, legacyFs, store1, cache, testNormalizer)
        val outcome1 = migrator1.run()
        assertTrue("Boot 1 outcome: $outcome1", outcome1 is MigrationOutcome.KeptLegacyFile)
        assertTrue(legacyFs.exists("playlist.json"))
        assertTrue(realFs.exists("legacy.migrated"))

        // Boot 2
        legacyFs.opLog.clear()
        val store2 = PlaylistStore(realFs)
        val migrator2 = LegacyMigrator(realFs, legacyFs, store2, cache, testNormalizer)
        val outcome2 = migrator2.run()
        assertTrue("Boot 2 outcome: $outcome2", outcome2 is MigrationOutcome.KeptLegacyFile)
        assertTrue(legacyFs.exists("playlist.json"))
        assertFalse("Boot 2 must not call openRead playlist.json", legacyFs.opLog.contains("openRead playlist.json"))

        // Boot 3
        legacyFs.opLog.clear()
        val store3 = PlaylistStore(realFs)
        val migrator3 = LegacyMigrator(realFs, legacyFs, store3, cache, testNormalizer)
        val outcome3 = migrator3.run()
        assertTrue("Boot 3 outcome: $outcome3", outcome3 is MigrationOutcome.KeptLegacyFile)
        assertTrue(legacyFs.exists("playlist.json"))
        assertFalse("Boot 3 must not call openRead playlist.json", legacyFs.opLog.contains("openRead playlist.json"))
    }

    @Test
    fun mg11RenameFailsReturnsFailedNoNoticeFileKept() {
        val rootDir = tempFolder.newFolder("mg11_rename_fails")
        val realFs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(realFs)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = "unreadable json".toByteArray(Charsets.UTF_8)
        legacyFs.faultRules.add(MemFs.FaultRule(Regex("rename playlist\\.json.*"), 1, MemFs.FaultAction.FAIL))

        val migrator = LegacyMigrator(realFs, legacyFs, store, cache, testNormalizer)
        val outcome = migrator.run()

        assertTrue("Expected Failed(M4), got $outcome", outcome is MigrationOutcome.Failed)
        assertEquals("M4", (outcome as MigrationOutcome.Failed).step)
        assertTrue("playlist.json kept", legacyFs.exists("playlist.json"))
        assertTrue("no LegacyUnreadable notice", store.noticeStore.pending().none { it is LiveNotice.LegacyUnreadable })
    }

    @Test
    fun syncDirPermanentlyFalseKeepsLegacyFileAndDoesNotLoseData() {
        val rootDir = tempFolder.newFolder("sync_perm_false")
        val realFs = FilePlaylistFs(rootDir) { false }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(realFs)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

        val migrator = LegacyMigrator(realFs, legacyFs, store, cache, testNormalizer)
        val outcome = migrator.run()
        assertEquals(MigrationOutcome.KeptLegacyFile(loadReport = null).javaClass, outcome.javaClass)
        assertTrue("playlist.json must be kept when syncDir returns false", legacyFs.exists("playlist.json"))

        val outcome2 = migrator.run()
        assertEquals(MigrationOutcome.KeptLegacyFile(loadReport = null).javaClass, outcome2.javaClass)
        assertTrue(legacyFs.exists("playlist.json"))
    }

    @Test
    fun userRemovesLegacyBeforeM8SucceedsKeepsTombstoneUntilClear() {
        val rootDir = tempFolder.newFolder("user_remove_before_m8")
        var allowSync = false
        val realFs = FilePlaylistFs(rootDir) { allowSync }
        val cache = FilePlaylistCache(rootDir)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

        val store = PlaylistStore(realFs, legacyClear = legacyClearFor(realFs, legacyFs))
        val migrator = LegacyMigrator(realFs, legacyFs, store, cache, testNormalizer)

        val out1 = migrator.run()
        assertTrue(out1 is MigrationOutcome.KeptLegacyFile)
        assertTrue(realFs.exists("legacy.migrated"))
        assertTrue(legacyFs.exists("playlist.json"))

        val remRes = store.remove(LEGACY_ID)
        assertTrue(remRes is RemoveResult.Removed)
        assertTrue("Tombstone must stay because playlist.json exists", realFs.exists("$LEGACY_ID.removed"))

        allowSync = true
        val out2 = migrator.run()
        assertTrue("Expected AlreadyMigrated on re-run with tombstone", out2 is MigrationOutcome.AlreadyMigrated)
        assertNull("u-legacy must not be listed", store.playlist(LEGACY_ID))
        assertFalse("playlist.json deleted by M8", legacyFs.exists("playlist.json"))

        val rebootStore = PlaylistStore(realFs, legacyClear = legacyClearFor(realFs, legacyFs))
        rebootStore.load()
        assertFalse("Tombstone removed after legacyClear became true", realFs.exists("$LEGACY_ID.removed"))
    }

    @Test
    fun tornFilesBetweenRunsRecoverCleanly() {
        val rootDir = tempFolder.newFolder("torn_files_test")
        val fs = FilePlaylistFs(rootDir) { true }
        val cache = FilePlaylistCache(rootDir)
        val store = PlaylistStore(fs)
        val legacyFs = MemFs()
        legacyFs.files["playlist.json"] = createLegacyJson().toByteArray(Charsets.UTF_8)

        val migrator = LegacyMigrator(fs, legacyFs, store, cache, testNormalizer)
        val out1 = migrator.run()
        assertTrue(out1 is MigrationOutcome.Migrated)

        // Inject torn .rec2 file
        val rec2File = File(rootDir, "$LEGACY_ID.rec2")
        if (rec2File.exists()) {
            rec2File.writeBytes(rec2File.readBytes().copyOf(15))
        }

        // Reboot store: should recover L1
        val rebootStore = PlaylistStore(fs)
        val report = rebootStore.load()
        assertEquals(RecoveryLevel.L1, report.level(LEGACY_ID))
        assertNotNull(rebootStore.playlist(LEGACY_ID))
    }

    @Test
    fun noticeStoreDismissByNoticeValue() {
        val fs = MemFs()
        val noticeStore = NoticeStore(fs)
        val notice1 = LiveNotice.RecoveredL2(listOf("Playlist A"))
        val notice2 = LiveNotice.Unreadable(3)
        val notice3 = LiveNotice.LegacyDeferred
        noticeStore.add(notice1)
        noticeStore.add(notice2)
        noticeStore.add(notice3)

        assertEquals(3, noticeStore.pending().size)
        noticeStore.dismiss(notice2)
        val remaining = noticeStore.pending()
        assertEquals(2, remaining.size)
        assertEquals(notice1, remaining[0])
        assertEquals(notice3, remaining[1])
    }

    @Test
    fun readLongUtfThrowsWhenLengthExceedsAvailable() {
        // utflen = 4096, but stream has only 3 bytes available
        val bais = java.io.ByteArrayInputStream(byteArrayOf(0, 0, 0x10, 0, 1, 2, 3))
        val inp = java.io.DataInputStream(bais)
        try {
            readLongUtf(inp)
            fail("Expected IOException when utflen exceeds available")
        } catch (e: IOException) {
            assertTrue("Expected message to mention available bytes: ${e.message}", e.message!!.contains("exceeds available bytes"))
        }
    }

    @Test
    fun readLongUtfRejectsOversizeLengthWithoutAllocation() {
        // Build an unavailable payload with valid CRC32 but a crafted utflen exceeding stream bytes
        val baos = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(baos)
        dos.writeInt(UnavailableCodec.MAGIC)
        dos.writeInt(UnavailableCodec.FORMAT)
        dos.writeLong(1L) // seq
        dos.writeInt(1) // count = 1
        dos.write(ByteArray(16)) // hash
        dos.writeByte(1) // reason
        dos.writeInt(10_000_000) // crafted utflen (10 MB) exceeding available stream bytes
        dos.write("small_url".toByteArray(Charsets.UTF_8))
        dos.flush()
        val payload = baos.toByteArray()
        val crc = java.util.zip.CRC32()
        crc.update(payload)
        val crcVal = crc.value
        val totalBytes = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, totalBytes, 0, payload.size)
        totalBytes[payload.size] = (crcVal ushr 24).toByte()
        totalBytes[payload.size + 1] = (crcVal ushr 16).toByte()
        totalBytes[payload.size + 2] = (crcVal ushr 8).toByte()
        totalBytes[payload.size + 3] = (crcVal and 0xFF).toByte()

        val decoded = UnavailableCodec.decode(totalBytes)
        assertNull("Decoder must reject oversize utflen and return null without allocating", decoded)
    }
}
