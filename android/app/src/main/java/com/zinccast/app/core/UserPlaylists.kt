package com.zinccast.app.core

import com.zinccast.core.ZincException
import com.zinccast.core.parsePlaylist
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

/**
 * Valid playlist id regex: u-legacy or u- followed by a lower-case UUID v4.
 */
val PLAYLIST_ID = Regex("^u-(legacy|[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})$")

const val LEGACY_ID = "u-legacy"

const val FAV_CAP = 50_000
const val LEGACY_FAV_CAP = 200_000

const val WRITE_LIMIT = 1024 * 1024L // 1 MiB
const val LEGACY_WRITE_LIMIT = 4 * 1024 * 1024L // 4 MiB
const val READ_LIMIT = 4 * 1024 * 1024L // 4 MiB

const val MAX_PLAYLISTS = 20

/** Source kind of a user playlist. */
enum class PlaylistKind { URL, FILE }

/**
 * One user playlist metadata record.
 * Favourites list is strictly ascending and unique.
 */
data class PlaylistRecord(
    val id: String,
    val kind: PlaylistKind,
    val url: String?,
    val fileName: String?,
    val title: String,
    val addedAt: Long,
    val favorites: List<FavKey>,
)

/** Thrown when encoded bytes or favourites count exceed the permitted limit. */
class RecordTooLarge(message: String) : RuntimeException(message)

/** Low-level file system abstraction for fault injection and testing. */
interface PlaylistFs {
    fun list(): List<String>
    fun exists(name: String): Boolean
    fun length(name: String): Long
    fun lastModified(name: String): Long
    fun read(name: String): ByteArray?
    fun openRead(name: String): java.io.InputStream?
    fun writeTemp(name: String, bytes: ByteArray)
    fun rename(from: String, to: String): Boolean
    fun delete(name: String): Boolean
    fun syncDir(): Boolean
}

/**
 * Standard java.io implementation of [PlaylistFs].
 * Calls [dirSync] on [syncDir] and creates parent directories on first write.
 */
class FilePlaylistFs(
    private val dir: File,
    private val dirSync: (File) -> Boolean,
) : PlaylistFs {

    override fun list(): List<String> = dir.list()?.toList() ?: emptyList()

    override fun exists(name: String): Boolean = File(dir, name).exists()

    override fun length(name: String): Long {
        val f = File(dir, name)
        return if (!f.exists()) -1L else f.length()
    }

    override fun lastModified(name: String): Long {
        val f = File(dir, name)
        return if (!f.exists()) -1L else f.lastModified()
    }

    override fun read(name: String): ByteArray? {
        val f = File(dir, name)
        if (!f.exists() || !f.isFile) return null
        return f.readBytes()
    }

    override fun openRead(name: String): java.io.InputStream? {
        val f = File(dir, name)
        if (!f.exists() || !f.isFile) return null
        return try {
            java.io.FileInputStream(f)
        } catch (_: IOException) {
            null
        }
    }

    override fun writeTemp(name: String, bytes: ByteArray) {
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        } catch (t: Throwable) {
            tmp.delete()
            throw IOException("writeTemp failed for $name", t)
        }
    }

    override fun rename(from: String, to: String): Boolean {
        val src = File(dir, from)
        val dst = File(dir, to)
        return src.renameTo(dst)
    }

    override fun delete(name: String): Boolean {
        val f = File(dir, name)
        return if (!f.exists()) true else f.delete() || !f.exists()
    }

    override fun syncDir(): Boolean = dirSync(dir)
}

/**
 * Production directory fsync using Android OS APIs.
 * Not used in JVM tests (android.system.Os is a stub there).
 */
object AndroidDirSync {
    private val loggedWarning = AtomicBoolean(false)

    fun sync(dir: File): Boolean {
        var fd: java.io.FileDescriptor? = null
        return try {
            val flags = if (android.os.Build.VERSION.SDK_INT >= 27) {
                android.system.OsConstants.O_RDONLY or android.system.OsConstants.O_CLOEXEC
            } else {
                android.system.OsConstants.O_RDONLY
            }
            fd = android.system.Os.open(
                dir.path,
                flags,
                0,
            )
            android.system.Os.fsync(fd)
            true
        } catch (e: Throwable) {
            if (loggedWarning.compareAndSet(false, true)) {
                runCatching { android.util.Log.w("AndroidDirSync", "directory sync failed", e) }
            }
            false
        } finally {
            if (fd != null) {
                runCatching { android.system.Os.close(fd) }
            }
        }
    }
}

/**
 * Fsyncs a directory on host JVM (Linux).
 *
 * NOTE: This is for tests and host documentation only; it is not evidence for Android behavior.
 * Production uses [AndroidDirSync].
 */
internal fun hostDirSync(dir: File): Boolean = runCatching {
    FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { channel ->
        channel.force(true)
    }
    true
}.getOrDefault(false)

/**
 * Binary codec for [PlaylistRecord].
 */
internal object RecordCodec {
    const val MAGIC = 0x5A435052 // "ZCPR"
    const val FORMAT = 1

    fun encode(r: PlaylistRecord, seq: Long): ByteArray {
        val cap = if (r.id == LEGACY_ID) LEGACY_FAV_CAP else FAV_CAP
        if (r.favorites.size > cap) {
            throw RecordTooLarge("favorites count ${r.favorites.size} exceeds cap $cap")
        }

        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeInt(MAGIC)
        out.writeInt(FORMAT)
        out.writeLong(seq)
        out.writeUTF(r.id)
        out.writeByte(if (r.kind == PlaylistKind.URL) 0 else 1)
        out.writeBoolean(r.url != null)
        r.url?.let { out.writeUTF(it) }
        out.writeBoolean(r.fileName != null)
        r.fileName?.let { out.writeUTF(it) }
        out.writeUTF(r.title)
        out.writeLong(r.addedAt)
        out.writeInt(r.favorites.size)
        for (fav in r.favorites) {
            out.write(FavoriteHash.toBytes(fav))
        }
        out.flush()
        val payload = baos.toByteArray()
        val crc = CRC32()
        crc.update(payload)
        val crcVal = crc.value

        val totalBytes = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, totalBytes, 0, payload.size)
        val off = payload.size
        totalBytes[off] = (crcVal ushr 24).toByte()
        totalBytes[off + 1] = (crcVal ushr 16).toByte()
        totalBytes[off + 2] = (crcVal ushr 8).toByte()
        totalBytes[off + 3] = (crcVal and 0xFF).toByte()

        val writeLimit = if (r.id == LEGACY_ID) LEGACY_WRITE_LIMIT else WRITE_LIMIT
        if (totalBytes.size > writeLimit) {
            throw RecordTooLarge("encoded record size ${totalBytes.size} exceeds write limit $writeLimit")
        }
        return totalBytes
    }

    data class Decoded(val record: PlaylistRecord, val seq: Long, val rawBytes: ByteArray)

    fun decode(expectedId: String, bytes: ByteArray): Decoded? {
        if (bytes.size < 35 || bytes.size > READ_LIMIT) return null
        val payloadLen = bytes.size - 4
        val crc = CRC32()
        crc.update(bytes, 0, payloadLen)
        val expectedCrc = crc.value
        val storedCrc = ((bytes[payloadLen].toLong() and 0xFF) shl 24) or
            ((bytes[payloadLen + 1].toLong() and 0xFF) shl 16) or
            ((bytes[payloadLen + 2].toLong() and 0xFF) shl 8) or
            (bytes[payloadLen + 3].toLong() and 0xFF)
        if (expectedCrc != storedCrc) return null

        return runCatching {
            val bais = ByteArrayInputStream(bytes, 0, payloadLen)
            val inp = DataInputStream(bais)
            val magic = inp.readInt()
            if (magic != MAGIC) return null
            val format = inp.readInt()
            if (format != FORMAT) return null
            val seq = inp.readLong()
            val id = inp.readUTF()
            if (id != expectedId || !PLAYLIST_ID.matches(id)) return null

            val kindByte = inp.readByte().toInt()
            val kind = when (kindByte) {
                0 -> PlaylistKind.URL
                1 -> PlaylistKind.FILE
                else -> return null
            }
            val hasUrl = inp.readBoolean()
            val url = if (hasUrl) inp.readUTF() else null
            val hasFileName = inp.readBoolean()
            val fileName = if (hasFileName) inp.readUTF() else null

            when (kind) {
                PlaylistKind.URL -> {
                    if (url == null || fileName != null) return null
                    if (!url.startsWith("https://") || url.length > 2048) return null
                }
                PlaylistKind.FILE -> {
                    if (url != null || fileName == null) return null
                    if (fileName.isEmpty() || fileName.length > 200) return null
                }
            }

            val title = inp.readUTF()
            if (title.length !in 1..60) return null

            val addedAt = inp.readLong()
            val favCount = inp.readInt()
            val cap = if (id == LEGACY_ID) LEGACY_FAV_CAP else FAV_CAP
            if (favCount < 0 || favCount > cap) return null

            val favs = ArrayList<FavKey>(favCount)
            val favBuf = ByteArray(16)
            var prevFav: FavKey? = null
            for (i in 0 until favCount) {
                inp.readFully(favBuf)
                val fav = FavoriteHash.fromBytes(favBuf, 0)
                if (prevFav != null && fav <= prevFav) {
                    return null
                }
                favs.add(fav)
                prevFav = fav
            }

            if (bais.available() > 0) return null

            Decoded(
                record = PlaylistRecord(id, kind, url, fileName, title, addedAt, favs),
                seq = seq,
                rawBytes = bytes,
            )
        }.getOrNull()
    }

    fun readSeqQuick(bytes: ByteArray): Long? {
        if (bytes.size < 16) return null
        return runCatching {
            val bais = ByteArrayInputStream(bytes)
            val inp = DataInputStream(bais)
            if (inp.readInt() != MAGIC) return null
            if (inp.readInt() != FORMAT) return null
            inp.readLong()
        }.getOrNull()
    }
}

/** Result of a two-copy commit. */
sealed class CommitResult {
    data class Committed(val degraded: Boolean) : CommitResult()
    data class NotCommitted(val cause: Throwable?) : CommitResult()
}

/** Result of creating a playlist. */
sealed class CreateResult {
    data class Committed(val id: String, val degraded: Boolean) : CreateResult()
    data class NotCommitted(val cause: Throwable?) : CreateResult()
    data class Invalid(val reason: String) : CreateResult()
}

/** Result of renaming a playlist. */
sealed class RenameResult {
    data class Committed(val degraded: Boolean) : RenameResult()
    data class NotCommitted(val cause: Throwable?) : RenameResult()
    data class Invalid(val reason: String) : RenameResult()
}

/** Result of updating favourites. */
sealed class FavoriteResult {
    data class Committed(val degraded: Boolean) : FavoriteResult()
    data class NotCommitted(val cause: Throwable?) : FavoriteResult()
    data class Invalid(val reason: String) : FavoriteResult()
    data object CapReached : FavoriteResult()
}

/** Result of removing a playlist. */
sealed class RemoveResult {
    data class Removed(val dirSynced: Boolean) : RemoveResult()
    data object Failed : RemoveResult()
}

/** Recovery classification for load inspection. */
enum class RecoveryLevel { L0, L1, L2, L3, ORPHAN, TOMBSTONED }

/** Summary report produced by [PlaylistStore.load]. */
data class LoadReport(
    val l0Count: Int = 0,
    val l1Count: Int = 0,
    val l2Count: Int = 0,
    val l3Count: Int = 0,
    val orphansDeleted: Int = 0,
    val conflicts: Int = 0,
    val levels: Map<String, RecoveryLevel> = emptyMap(),
) {
    fun level(id: String): RecoveryLevel? = levels[id]
}

/** User notices persisted across sessions. */
sealed class LiveNotice {
    data class RecoveredL2(val titles: List<String>) : LiveNotice()
    data class Unreadable(val count: Int) : LiveNotice()
    data class LegacyMigrated(
        val unsupportedScheme: Int,
        val tooLong: Int,
        val malformed: Int,
        val unavailableFavourites: Int,
    ) : LiveNotice()
    data object LegacyDeferred : LiveNotice()
    data object LegacyUnreadable : LiveNotice()
}

/**
 * Notice store managing `notices.bin`.
 */
class NoticeStore(private val fs: PlaylistFs) {
    companion object {
        const val FILE_NAME = "notices.bin"
        const val MAGIC = 0x5A434E54 // "ZCNT"
        const val FORMAT = 1
        const val MAX_ENTRIES = 20
    }

    @Synchronized
    fun pending(): List<LiveNotice> = readAll()

    @Synchronized
    fun add(notice: LiveNotice) {
        val list = readAll().toMutableList()
        if (notice is LiveNotice.RecoveredL2) {
            val existingIdx = list.indexOfFirst { it is LiveNotice.RecoveredL2 }
            if (existingIdx >= 0) {
                val existing = list[existingIdx] as LiveNotice.RecoveredL2
                list[existingIdx] = LiveNotice.RecoveredL2(existing.titles + notice.titles)
            } else {
                list.add(notice)
            }
        } else if (notice is LiveNotice.LegacyMigrated) {
            val existingIdx = list.indexOfFirst { it is LiveNotice.LegacyMigrated }
            if (existingIdx >= 0) {
                list[existingIdx] = notice
            } else {
                list.add(notice)
            }
        } else {
            list.add(notice)
        }
        while (list.size > MAX_ENTRIES) {
            list.removeAt(0)
        }
        writeAll(list)
    }

    @Synchronized
    fun dismiss(index: Int) {
        val list = readAll().toMutableList()
        if (index in list.indices) {
            list.removeAt(index)
            writeAll(list)
        }
    }

    @Synchronized
    fun dismiss(notice: LiveNotice) {
        val list = readAll().toMutableList()
        val idx = list.indexOf(notice)
        if (idx >= 0) {
            list.removeAt(idx)
            writeAll(list)
        }
    }

    private fun readAll(): List<LiveNotice> {
        val len = fs.length(FILE_NAME)
        if (len < 4 || len > READ_LIMIT) {
            if (fs.exists(FILE_NAME)) fs.delete(FILE_NAME)
            return emptyList()
        }
        val bytes = fs.read(FILE_NAME) ?: return emptyList()
        val payloadLen = bytes.size - 4
        val crc = CRC32()
        crc.update(bytes, 0, payloadLen)
        val expectedCrc = crc.value
        val storedCrc = ((bytes[payloadLen].toLong() and 0xFF) shl 24) or
            ((bytes[payloadLen + 1].toLong() and 0xFF) shl 16) or
            ((bytes[payloadLen + 2].toLong() and 0xFF) shl 8) or
            (bytes[payloadLen + 3].toLong() and 0xFF)
        if (expectedCrc != storedCrc) {
            fs.delete(FILE_NAME)
            return emptyList()
        }

        return try {
            val bais = ByteArrayInputStream(bytes, 0, payloadLen)
            val inp = DataInputStream(bais)
            if (inp.readInt() != MAGIC || inp.readInt() != FORMAT) {
                fs.delete(FILE_NAME)
                return emptyList()
            }
            val count = inp.readInt()
            if (count < 0 || count > MAX_ENTRIES) {
                fs.delete(FILE_NAME)
                return emptyList()
            }
            val result = ArrayList<LiveNotice>(count)
            repeat(count) {
                val type = inp.readByte().toInt()
                val notice = when (type) {
                    1 -> {
                        val titleCount = inp.readInt()
                        if (titleCount !in 0..1_000) {
                            fs.delete(FILE_NAME)
                            return emptyList()
                        }
                        val titles = ArrayList<String>(titleCount)
                        repeat(titleCount) {
                            titles.add(inp.readUTF())
                        }
                        LiveNotice.RecoveredL2(titles)
                    }
                    2 -> LiveNotice.Unreadable(inp.readInt())
                    3 -> LiveNotice.LegacyMigrated(
                        unsupportedScheme = inp.readInt(),
                        tooLong = inp.readInt(),
                        malformed = inp.readInt(),
                        unavailableFavourites = inp.readInt(),
                    )
                    4 -> LiveNotice.LegacyDeferred
                    5 -> LiveNotice.LegacyUnreadable
                    else -> throw IOException("unknown notice type $type")
                }
                result.add(notice)
            }
            if (bais.available() > 0) {
                fs.delete(FILE_NAME)
                return emptyList()
            }
            result
        } catch (_: IOException) {
            fs.delete(FILE_NAME)
            emptyList()
        }
    }

    private fun writeAll(entries: List<LiveNotice>) {
        val trimmed = if (entries.size > MAX_ENTRIES) entries.takeLast(MAX_ENTRIES) else entries
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeInt(MAGIC)
        out.writeInt(FORMAT)
        out.writeInt(trimmed.size)
        for (notice in trimmed) {
            when (notice) {
                is LiveNotice.RecoveredL2 -> {
                    out.writeByte(1)
                    out.writeInt(notice.titles.size)
                    for (t in notice.titles) {
                        out.writeUTF(t.take(60))
                    }
                }
                is LiveNotice.Unreadable -> {
                    out.writeByte(2)
                    out.writeInt(notice.count)
                }
                is LiveNotice.LegacyMigrated -> {
                    out.writeByte(3)
                    out.writeInt(notice.unsupportedScheme)
                    out.writeInt(notice.tooLong)
                    out.writeInt(notice.malformed)
                    out.writeInt(notice.unavailableFavourites)
                }
                LiveNotice.LegacyDeferred -> out.writeByte(4)
                LiveNotice.LegacyUnreadable -> out.writeByte(5)
            }
        }
        out.flush()
        val payload = baos.toByteArray()
        val crc = CRC32()
        crc.update(payload)
        val crcVal = crc.value

        val total = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, total, 0, payload.size)
        val off = payload.size
        total[off] = (crcVal ushr 24).toByte()
        total[off + 1] = (crcVal ushr 16).toByte()
        total[off + 2] = (crcVal ushr 8).toByte()
        total[off + 3] = (crcVal and 0xFF).toByte()

        try {
            fs.writeTemp(FILE_NAME, total)
            if (fs.rename("$FILE_NAME.tmp", FILE_NAME)) {
                fs.syncDir()
            }
        } catch (_: IOException) {
            fs.delete("$FILE_NAME.tmp")
        }
    }
}

/**
 * Playlist record store providing two-copy commits, atomic recovery and janitor operations.
 */
class PlaylistStore(
    private val fs: PlaylistFs,
    private val newId: () -> String = { "u-" + UUID.randomUUID().toString().lowercase(Locale.ROOT) },
    private val headerReader: (String) -> CacheHeader? = { null },
    private val log: (String) -> Unit = {},
    private val legacyClear: () -> Boolean = { true },
) {
    constructor(
        fs: PlaylistFs,
        newId: () -> String,
        headerReader: (String) -> CacheHeader?,
        legacyClear: () -> Boolean,
    ) : this(fs, newId, headerReader, {}, legacyClear)

    private val records = LinkedHashMap<String, PlaylistRecord>()
    private val degraded = LinkedHashSet<String>()
    private val nextSeq = HashMap<String, Long>()
    private var reservedId: String? = null

    val noticeStore = NoticeStore(fs)

    @Synchronized
    fun reserveId(): String {
        val id = newId()
        reservedId = id
        return id
    }

    @Synchronized
    fun degradedIds(): Set<String> {
        val result = degraded.toMutableSet()
        if (unavailableDegraded) {
            result.add(LEGACY_ID)
        }
        return result
    }

    @Synchronized
    fun playlist(id: String): PlaylistRecord? = records[id]

    @Synchronized
    fun playlists(): List<PlaylistRecord> =
        records.values.sortedWith(compareByDescending<PlaylistRecord> { it.addedAt }.thenBy { it.id })

    private var unavailableLoaded = false
    private val unavailableEntries = mutableListOf<UnavailableFavourite>()
    private var unavailableDegraded = false
    private var unavailableSeq = 0L

    @Synchronized
    fun unavailable(): List<UnavailableFavourite> {
        ensureUnavailableLoaded()
        return unavailableEntries.toList()
    }

    @Synchronized
    fun removeUnavailable(hash: FavKey): CommitResult {
        ensureUnavailableLoaded()
        val idx = unavailableEntries.indexOfFirst { it.hash == hash }
        if (idx < 0) return CommitResult.Committed(degraded = unavailableDegraded)
        val newEntries = unavailableEntries.toMutableList().apply { removeAt(idx) }
        return commitUnavailable(newEntries)
    }

    @Synchronized
    fun restoreUnavailable(entry: UnavailableFavourite): CommitResult {
        ensureUnavailableLoaded()
        val clipped = entry.copy(name = entry.name.take(200))
        val newEntries = (unavailableEntries.filter { it.hash != clipped.hash } + clipped).sortedBy { it.hash }
        return commitUnavailable(newEntries)
    }

    internal fun commitLegacy(record: PlaylistRecord): CommitResult {
        require(record.id == LEGACY_ID) { "commitLegacy only commits $LEGACY_ID" }
        return commit(record)
    }

    internal fun commitLegacyUnavailable(entries: List<UnavailableFavourite>): CommitResult {
        ensureUnavailableLoaded()
        val sorted = entries.map { it.copy(name = it.name.take(200)) }.distinctBy { it.hash }.sortedBy { it.hash }
        return commitUnavailable(sorted)
    }

    private fun commitUnavailable(entries: List<UnavailableFavourite>): CommitResult {
        val s1 = seqOnDisk("u-legacy.unav")
        val s2 = seqOnDisk("u-legacy.unav2")
        val seq = maxOf(unavailableSeq, maxOf(s1, s2)) + 1L
        unavailableSeq = seq

        val bytes = UnavailableCodec.encode(entries, seq)

        return twoCopyCommit(
            file1 = "u-legacy.unav",
            file2 = "u-legacy.unav2",
            bytes = bytes,
            onSuccess = {
                unavailableEntries.clear()
                unavailableEntries.addAll(entries)
            },
            onDegradedChange = { isDegraded ->
                unavailableDegraded = isDegraded
                if (isDegraded) {
                    log("degraded u-legacy.unav")
                }
            },
        )
    }

    private fun ensureUnavailableLoaded() {
        if (unavailableLoaded) return
        unavailableLoaded = true

        val hasA = safeExists("u-legacy.unav")
        val hasB = safeExists("u-legacy.unav2")

        val decodedA = if (hasA) {
            val len = safeLength("u-legacy.unav")
            if (len in 0..UNAVAIL_LIMIT) {
                safeRead("u-legacy.unav")?.let { UnavailableCodec.decode(it) }
            } else null
        } else null

        val decodedB = if (hasB) {
            val len = safeLength("u-legacy.unav2")
            if (len in 0..UNAVAIL_LIMIT) {
                safeRead("u-legacy.unav2")?.let { UnavailableCodec.decode(it) }
            } else null
        } else null

        if (decodedA != null && decodedB != null) {
            when {
                decodedA.seq > decodedB.seq -> {
                    unavailableEntries.clear()
                    unavailableEntries.addAll(decodedA.entries)
                    unavailableSeq = maxOf(decodedA.seq, decodedB.seq)
                    if (!rewriteCopy("u-legacy.unav2", decodedA.rawBytes)) {
                        unavailableDegraded = true
                    }
                }
                decodedB.seq > decodedA.seq -> {
                    unavailableEntries.clear()
                    unavailableEntries.addAll(decodedB.entries)
                    unavailableSeq = maxOf(decodedA.seq, decodedB.seq)
                    if (!rewriteCopy("u-legacy.unav", decodedB.rawBytes)) {
                        unavailableDegraded = true
                    }
                }
                decodedA.rawBytes.contentEquals(decodedB.rawBytes) -> {
                    unavailableEntries.clear()
                    unavailableEntries.addAll(decodedA.entries)
                    unavailableSeq = decodedA.seq
                }
                else -> {
                    unavailableEntries.clear()
                    unavailableEntries.addAll(decodedA.entries)
                    unavailableSeq = decodedA.seq
                    if (!rewriteCopy("u-legacy.unav2", decodedA.rawBytes)) {
                        unavailableDegraded = true
                    }
                }
            }
        } else if (decodedA != null && decodedB == null) {
            unavailableEntries.clear()
            unavailableEntries.addAll(decodedA.entries)
            unavailableSeq = decodedA.seq
            if (!rewriteCopy("u-legacy.unav2", decodedA.rawBytes)) {
                unavailableDegraded = true
            }
        } else if (decodedA == null && decodedB != null) {
            unavailableEntries.clear()
            unavailableEntries.addAll(decodedB.entries)
            unavailableSeq = decodedB.seq
            if (!rewriteCopy("u-legacy.unav", decodedB.rawBytes)) {
                unavailableDegraded = true
            }
        } else {
            unavailableEntries.clear()
            unavailableSeq = 0L
        }
    }

    private fun twoCopyCommit(
        file1: String,
        file2: String,
        bytes: ByteArray,
        onSuccess: () -> Unit,
        onDegradedChange: (Boolean) -> Unit,
    ): CommitResult {
        var stepFailed = false
        var failureCause: Throwable? = null

        // P1: writeTemp("<file1>", bytes)
        try {
            fs.writeTemp(file1, bytes)
        } catch (e: IOException) {
            stepFailed = true
            failureCause = e
        }

        // P2: rename("<file1>.tmp", "<file1>")
        if (!stepFailed) {
            try {
                val ren = fs.rename("$file1.tmp", file1)
                if (!ren) {
                    stepFailed = true
                    failureCause = IOException("rename $file1.tmp to $file1 failed")
                }
            } catch (e: IOException) {
                stepFailed = true
                failureCause = e
            }
        }

        // P3: syncDir()
        if (!stepFailed) {
            try {
                fs.syncDir()
            } catch (_: IOException) {
            }
        }

        // P4: always verify
        val actual = try { fs.read(file1) } catch (_: IOException) { null }
        val committed = actual != null && actual.contentEquals(bytes)

        if (!committed) {
            safeDelete("$file1.tmp")
            return CommitResult.NotCommitted(failureCause ?: IOException("read-back mismatch on $file1"))
        }

        onSuccess()

        // Step S
        var sSuccess = false
        try {
            fs.writeTemp(file2, bytes)
            val ren2 = fs.rename("$file2.tmp", file2)
            if (ren2) {
                fs.syncDir()
                val actual2 = fs.read(file2)
                if (actual2 != null && actual2.contentEquals(bytes)) {
                    sSuccess = true
                }
            }
        } catch (_: IOException) {
            safeDelete("$file2.tmp")
        }

        return if (sSuccess) {
            onDegradedChange(false)
            CommitResult.Committed(degraded = false)
        } else {
            safeDelete("$file2.tmp")
            onDegradedChange(true)
            CommitResult.Committed(degraded = true)
        }
    }

    @Synchronized
    fun commit(r: PlaylistRecord): CommitResult {
        val id = r.id
        val sRec = seqOnDisk("$id.rec")
        val sRec2 = seqOnDisk("$id.rec2")
        val currentNext = nextSeq[id] ?: 0L
        val seq = maxOf(currentNext, maxOf(sRec, sRec2)) + 1L
        nextSeq[id] = seq

        val bytes = RecordCodec.encode(r, seq)

        return twoCopyCommit(
            file1 = "$id.rec",
            file2 = "$id.rec2",
            bytes = bytes,
            onSuccess = { records[id] = r },
            onDegradedChange = { isDegraded ->
                if (isDegraded) {
                    markDegraded(id)
                } else {
                    degraded.remove(id)
                }
            },
        )
    }

    private fun markDegraded(id: String) {
        degraded.add(id)
        log("degraded $id")
    }

    private fun rewriteCopy(name: String, bytes: ByteArray): Boolean {
        return try {
            fs.writeTemp(name, bytes)
            val ren = fs.rename("$name.tmp", name)
            if (!ren) {
                safeDelete("$name.tmp")
                return false
            }
            fs.syncDir()
            val actual = fs.read(name)
            if (actual != null && actual.contentEquals(bytes)) {
                true
            } else {
                safeDelete("$name.tmp")
                false
            }
        } catch (e: IOException) {
            safeDelete("$name.tmp")
            false
        }
    }

    private fun safeList(): List<String> = fs.list()
    private fun safeExists(name: String): Boolean = try { fs.exists(name) } catch (_: IOException) { false }
    private fun safeLength(name: String): Long = try { fs.length(name) } catch (_: IOException) { -1L }
    private fun safeRead(name: String): ByteArray? = try { fs.read(name) } catch (_: IOException) { null }
    private fun safeDelete(name: String): Boolean = try { fs.delete(name) } catch (_: IOException) { false }
    private fun safeRename(from: String, to: String): Boolean = try { fs.rename(from, to) } catch (_: IOException) { false }
    private fun safeSyncDir(): Boolean = try { fs.syncDir() } catch (_: IOException) { false }

    @Synchronized
    fun repairDegraded(): Set<String> {
        val toRepair = degraded.toList()
        for (id in toRepair) {
            val len = safeLength("$id.rec")
            if (len <= 0 || len > READ_LIMIT) continue
            val bytes = safeRead("$id.rec") ?: continue
            if (rewriteCopy("$id.rec2", bytes)) {
                degraded.remove(id)
            }
        }
        if (unavailableDegraded) {
            val len = safeLength("u-legacy.unav")
            if (len in 0..UNAVAIL_LIMIT) {
                val bytes = safeRead("u-legacy.unav")
                if (bytes != null && rewriteCopy("u-legacy.unav2", bytes)) {
                    unavailableDegraded = false
                }
            }
        }
        return degradedIds()
    }

    @Synchronized
    fun create(
        kind: PlaylistKind,
        url: String?,
        fileName: String?,
        title: String,
        addedAt: Long,
        id: String? = null,
    ): CreateResult {
        if (records.size >= MAX_PLAYLISTS) {
            return CreateResult.Invalid("playlist limit reached")
        }

        val trimmedTitle = title.trim()
        if (trimmedTitle.length !in 1..60) {
            return CreateResult.Invalid("title must be between 1 and 60 characters")
        }

        when (kind) {
            PlaylistKind.URL -> {
                if (url == null || fileName != null) {
                    return CreateResult.Invalid("URL playlist must have url and no fileName")
                }
                if (!url.startsWith("https://") || url.length > 2048) {
                    return CreateResult.Invalid("invalid URL")
                }
                if (records.values.any { it.kind == PlaylistKind.URL && it.url == url }) {
                    return CreateResult.Invalid("duplicate URL")
                }
            }
            PlaylistKind.FILE -> {
                if (url != null || fileName == null) {
                    return CreateResult.Invalid("FILE playlist must have fileName and no url")
                }
                if (fileName.isEmpty() || fileName.length > 200) {
                    return CreateResult.Invalid("fileName must be between 1 and 200 characters")
                }
            }
        }

        val actualId = id ?: reservedId?.also { reservedId = null } ?: reserveId().also { reservedId = null }
        if (!PLAYLIST_ID.matches(actualId)) {
            return CreateResult.Invalid("invalid playlist id: $actualId")
        }
        if (fs.exists("$actualId.removed")) {
            return CreateResult.Invalid("id has a tombstone")
        }

        val record = PlaylistRecord(
            id = actualId,
            kind = kind,
            url = url,
            fileName = fileName,
            title = trimmedTitle,
            addedAt = addedAt,
            favorites = emptyList(),
        )

        return when (val commitRes = commit(record)) {
            is CommitResult.Committed -> CreateResult.Committed(actualId, commitRes.degraded)
            is CommitResult.NotCommitted -> CreateResult.NotCommitted(commitRes.cause)
        }
    }

    @Synchronized
    fun rename(id: String, title: String): RenameResult {
        val existing = records[id] ?: return RenameResult.Invalid("playlist $id not found")
        val trimmed = title.trim()
        if (trimmed.length !in 1..60) {
            return RenameResult.Invalid("title must be between 1 and 60 characters")
        }
        val updated = existing.copy(title = trimmed)
        return when (val res = commit(updated)) {
            is CommitResult.Committed -> RenameResult.Committed(res.degraded)
            is CommitResult.NotCommitted -> RenameResult.NotCommitted(res.cause)
        }
    }

    @Synchronized
    fun setFavorite(id: String, key: FavKey, on: Boolean): FavoriteResult {
        val existing = records[id] ?: return FavoriteResult.Invalid("playlist $id not found")
        val isPresent = existing.favorites.contains(key)
        if (on) {
            if (isPresent) {
                return FavoriteResult.Committed(degraded = id in degraded)
            }
            val cap = if (id == LEGACY_ID) LEGACY_FAV_CAP else FAV_CAP
            if (existing.favorites.size >= cap) {
                return FavoriteResult.CapReached
            }
            val newFavs = (existing.favorites + key).sorted()
            val updated = existing.copy(favorites = newFavs)
            return when (val res = commit(updated)) {
                is CommitResult.Committed -> FavoriteResult.Committed(res.degraded)
                is CommitResult.NotCommitted -> FavoriteResult.NotCommitted(res.cause)
            }
        } else {
            if (!isPresent) {
                return FavoriteResult.Committed(degraded = id in degraded)
            }
            val newFavs = existing.favorites.filter { it != key }
            val updated = existing.copy(favorites = newFavs)
            return when (val res = commit(updated)) {
                is CommitResult.Committed -> FavoriteResult.Committed(res.degraded)
                is CommitResult.NotCommitted -> FavoriteResult.NotCommitted(res.cause)
            }
        }
    }

    @Synchronized
    fun favorites(id: String): Set<FavKey> = records[id]?.favorites?.toSet() ?: emptySet()

    @Synchronized
    fun remove(id: String): RemoveResult {
        if (!PLAYLIST_ID.matches(id)) {
            return RemoveResult.Failed
        }
        var dirSynced = false
        try {
            fs.writeTemp("$id.removed", byteArrayOf(1))
            val ren = fs.rename("$id.removed.tmp", "$id.removed")
            if (!ren) {
                fs.delete("$id.removed.tmp")
                return RemoveResult.Failed
            }
            dirSynced = fs.syncDir()
        } catch (_: IOException) {
            fs.delete("$id.removed.tmp")
        }

        if (!fs.exists("$id.removed")) {
            return RemoveResult.Failed
        }

        records.remove(id)
        degraded.remove(id)
        if (id == LEGACY_ID) {
            unavailableEntries.clear()
            unavailableLoaded = true
            unavailableDegraded = false
        }

        runJanitor(id)

        return RemoveResult.Removed(dirSynced = dirSynced)
    }

    private fun runJanitor(id: String) {
        safeDelete("$id.rec")
        safeDelete("$id.rec2")
        safeDelete("$id.bin")
        safeDelete("$id.unav")
        safeDelete("$id.unav2")
        safeDelete("$id.val")

        for (name in safeList()) {
            val stem = name.substringBefore('.')
            if (stem == id && (name.endsWith(".tmp") || name.endsWith(".bad"))) {
                safeDelete(name)
            }
        }

        val recExists = safeExists("$id.rec")
        val rec2Exists = safeExists("$id.rec2")
        val binExists = safeExists("$id.bin")
        val unavExists = safeExists("$id.unav")
        val unav2Exists = safeExists("$id.unav2")
        val otherExists = safeList().any { name ->
            name.substringBefore('.') == id && (name.endsWith(".tmp") || name.endsWith(".bad"))
        }

        val allGone = !recExists && !rec2Exists && !binExists && !unavExists && !unav2Exists && !otherExists
        if (allGone) {
            if (id == LEGACY_ID && !legacyClear()) {
                return
            }
            val synced = safeSyncDir()
            if (synced) {
                safeDelete("$id.removed")
            }
        }
    }

    @Synchronized
    fun load(): LoadReport {
        records.clear()
        degraded.clear()
        nextSeq.clear()
        reservedId = null
        unavailableLoaded = false
        unavailableEntries.clear()
        unavailableDegraded = false
        unavailableSeq = 0L

        // 1. Delete every *.tmp
        for (name in safeList()) {
            if (name.endsWith(".tmp")) {
                safeDelete(name)
            }
        }

        // 2. Janitor: for every <id>.removed (valid id), run R2–R3
        val allFiles = safeList()
        val initialTombstones = mutableSetOf<String>()
        for (name in allFiles) {
            if (name.endsWith(".removed")) {
                val stem = name.substringBefore('.')
                if (PLAYLIST_ID.matches(stem)) {
                    initialTombstones.add(stem)
                }
            }
        }
        for (stem in initialTombstones) {
            runJanitor(stem)
        }

        var l0Count = 0
        var l1Count = 0
        var l2Count = 0
        var l3Count = 0
        var orphansDeleted = 0
        var conflicts = 0
        val levelMap = mutableMapOf<String, RecoveryLevel>()
        val l2RecoveredTitles = mutableListOf<String>()
        var newL3Count = 0

        for (id in initialTombstones) {
            levelMap[id] = RecoveryLevel.TOMBSTONED
        }

        // 3 & 4. Reconcile / Invalid copies
        val candidateIds = mutableSetOf<String>()
        for (name in safeList()) {
            val stem = name.substringBefore('.')
            if (PLAYLIST_ID.matches(stem) && stem !in initialTombstones) {
                if (name == "$stem.rec" || name == "$stem.rec2" ||
                    name == "$stem.rec.bad" || name == "$stem.rec2.bad" ||
                    name == "$stem.bin") {
                    candidateIds.add(stem)
                }
            }
        }

        for (id in candidateIds) {
            val hasRec = safeExists("$id.rec")
            val hasRec2 = safeExists("$id.rec2")
            val hasBad = safeExists("$id.rec.bad") || safeExists("$id.rec2.bad")

            if (!hasRec && !hasRec2 && !hasBad) {
                continue
            }

            var readIoError = false

            val bytesA = if (hasRec) {
                val len = safeLength("$id.rec")
                if (len in 0..READ_LIMIT) {
                    try {
                        fs.read("$id.rec")
                    } catch (e: IOException) {
                        readIoError = true
                        null
                    }
                } else null
            } else null

            val bytesB = if (hasRec2 && !readIoError) {
                val len = safeLength("$id.rec2")
                if (len in 0..READ_LIMIT) {
                    try {
                        fs.read("$id.rec2")
                    } catch (e: IOException) {
                        readIoError = true
                        null
                    }
                } else null
            } else null

            if (readIoError) {
                log("read error $id")
                continue
            }

            val decodedA = if (bytesA != null) RecordCodec.decode(id, bytesA) else null
            val decodedB = if (bytesB != null) RecordCodec.decode(id, bytesB) else null

            if (decodedA != null && decodedB != null) {
                when {
                    decodedA.seq > decodedB.seq -> {
                        records[id] = decodedA.record
                        if (!rewriteCopy("$id.rec2", decodedA.rawBytes)) {
                            markDegraded(id)
                        }
                        nextSeq[id] = maxOf(decodedA.seq, decodedB.seq)
                        l1Count++
                        levelMap[id] = RecoveryLevel.L1
                    }
                    decodedB.seq > decodedA.seq -> {
                        records[id] = decodedB.record
                        if (!rewriteCopy("$id.rec", decodedB.rawBytes)) {
                            markDegraded(id)
                        }
                        nextSeq[id] = maxOf(decodedA.seq, decodedB.seq)
                        l1Count++
                        levelMap[id] = RecoveryLevel.L1
                    }
                    decodedA.rawBytes.contentEquals(decodedB.rawBytes) -> {
                        records[id] = decodedA.record
                        nextSeq[id] = decodedA.seq
                        l0Count++
                        levelMap[id] = RecoveryLevel.L0
                    }
                    else -> {
                        records[id] = decodedA.record
                        if (!rewriteCopy("$id.rec2", decodedA.rawBytes)) {
                            markDegraded(id)
                        }
                        log("record_conflict $id")
                        conflicts++
                        nextSeq[id] = decodedA.seq
                        l1Count++
                        levelMap[id] = RecoveryLevel.L1
                    }
                }
            } else if (decodedA != null && decodedB == null) {
                records[id] = decodedA.record
                if (!rewriteCopy("$id.rec2", decodedA.rawBytes)) {
                    markDegraded(id)
                }
                nextSeq[id] = decodedA.seq
                l1Count++
                levelMap[id] = RecoveryLevel.L1
            } else if (decodedA == null && decodedB != null) {
                records[id] = decodedB.record
                if (!rewriteCopy("$id.rec", decodedB.rawBytes)) {
                    markDegraded(id)
                }
                nextSeq[id] = decodedB.seq
                l1Count++
                levelMap[id] = RecoveryLevel.L1
            } else {
                var renamedToBad = false
                if (safeExists("$id.rec")) {
                    safeDelete("$id.rec.bad")
                    if (safeRename("$id.rec", "$id.rec.bad")) {
                        renamedToBad = true
                    }
                }
                if (safeExists("$id.rec2")) {
                    safeDelete("$id.rec2.bad")
                    if (safeRename("$id.rec2", "$id.rec2.bad")) {
                        renamedToBad = true
                    }
                }

                val header = try { headerReader(id) } catch (_: IOException) { null }
                val canRecoverL2 = header != null && header.id == id && (header.kind == 0 || header.kind == 1)
                var recoveredL2Record: PlaylistRecord? = null

                if (canRecoverL2) {
                    val kind = if (header!!.kind == 0) PlaylistKind.URL else PlaylistKind.FILE
                    val url = if (kind == PlaylistKind.URL) header.sourceKey else null
                    val fileName = if (kind == PlaylistKind.FILE) (header.fileName ?: "Recovered playlist") else null

                    val urlValid = if (kind == PlaylistKind.URL) {
                        url != null && url.startsWith("https://") && url.length <= 2048
                    } else true

                    if (urlValid) {
                        val rawTitle = header.title
                        val title = if (rawTitle.length in 1..60) {
                            rawTitle
                        } else {
                            if (kind == PlaylistKind.URL) {
                                runCatching { URI(url!!).host }.getOrNull()?.takeIf { it.isNotBlank() }?.take(60)
                                    ?: "Recovered playlist"
                            } else {
                                "Recovered playlist"
                            }
                        }
                        val fileNameActual = if (kind == PlaylistKind.FILE) fileName?.take(200) else null
                        recoveredL2Record = PlaylistRecord(
                            id = id,
                            kind = kind,
                            url = url,
                            fileName = fileNameActual,
                            title = title,
                            addedAt = header.addedAt,
                            favorites = emptyList(),
                        )
                    }
                }

                if (recoveredL2Record != null) {
                    val commitRes = commit(recoveredL2Record)
                    if (commitRes is CommitResult.NotCommitted) {
                        records[id] = recoveredL2Record
                        markDegraded(id)
                    }
                    l2Count++
                    levelMap[id] = RecoveryLevel.L2
                    if (renamedToBad) {
                        l2RecoveredTitles.add(recoveredL2Record.title)
                    }
                } else {
                    l3Count++
                    levelMap[id] = RecoveryLevel.L3
                    if (renamedToBad) {
                        newL3Count++
                    }
                }
            }
        }

        // 5. Orphan: <id>.bin with no .rec, .rec2, .rec.bad, .rec2.bad, and no tombstone
        for (name in safeList()) {
            if (name.endsWith(".bin")) {
                val stem = name.substringBefore('.')
                if (stem in BundledCaches.IDS) continue
                if (!PLAYLIST_ID.matches(stem)) continue
                if (stem in initialTombstones) continue
                val hasAny = safeExists("$stem.rec") || safeExists("$stem.rec2") ||
                    safeExists("$stem.rec.bad") || safeExists("$stem.rec2.bad")
                if (!hasAny) {
                    safeDelete(name)
                    orphansDeleted++
                    levelMap[stem] = RecoveryLevel.ORPHAN
                }
            }
        }
        for (name in safeList()) {
            if (name.endsWith(".val")) {
                val stem = name.substringBefore('.')
                if (!PLAYLIST_ID.matches(stem) && stem !in BundledCaches.IDS) continue
                if (!safeExists("$stem.bin")) {
                    safeDelete(name)
                }
            }
        }

        if (l2RecoveredTitles.isNotEmpty()) {
            try { noticeStore.add(LiveNotice.RecoveredL2(l2RecoveredTitles)) } catch (_: IOException) {}
        }
        if (newL3Count > 0) {
            try { noticeStore.add(LiveNotice.Unreadable(newL3Count)) } catch (_: IOException) {}
        }

        return LoadReport(
            l0Count = l0Count,
            l1Count = l1Count,
            l2Count = l2Count,
            l3Count = l3Count,
            orphansDeleted = orphansDeleted,
            conflicts = conflicts,
            levels = levelMap,
        )
    }

    private fun seqOnDisk(name: String): Long {
        val isUnav = name.endsWith(".unav") || name.endsWith(".unav2")
        val limit = if (isUnav) UNAVAIL_LIMIT else READ_LIMIT
        val len = safeLength(name)
        if (len <= 0 || len > limit) return 0L
        val bytes = safeRead(name) ?: return 0L
        return if (isUnav) {
            UnavailableCodec.readSeqQuick(bytes) ?: 0L
        } else {
            RecordCodec.readSeqQuick(bytes) ?: 0L
        }
    }

    companion object {
        fun forApp(
            filesDir: File,
            dirSync: (File) -> Boolean,
            log: (String) -> Unit = {},
        ): LiveStorage {
            val liveDir = File(filesDir, "live_playlists")
            val cache = FilePlaylistCache(liveDir, dirSync)
            val fs = FilePlaylistFs(liveDir, dirSync)
            val legacyFs = FilePlaylistFs(filesDir, dirSync)
            val store = PlaylistStore(
                fs = fs,
                headerReader = cache::readHeader,
                log = log,
                legacyClear = legacyClearFor(fs, legacyFs),
            )
            return LiveStorage(store, fs, legacyFs, cache)
        }
    }
}

data class LiveStorage(
    val store: PlaylistStore,
    val fs: PlaylistFs,
    val legacyFs: PlaylistFs,
    val cache: FilePlaylistCache,
)

/**
 * Returns a predicate that is true only when the legacy playlist file has been removed
 * and migration completed.
 */
fun legacyClearFor(fs: PlaylistFs, legacyFs: PlaylistFs): () -> Boolean = {
    !legacyFs.exists("playlist.json") && fs.exists("legacy.migrated")
}

/** Reason why a legacy channel favourite is unavailable. */
enum class UnavailableReason(val code: Int) {
    UNSUPPORTED_SCHEME(1),
    URL_TOO_LONG(2),
    MALFORMED(3);

    companion object {
        fun fromCode(code: Int): UnavailableReason? = when (code) {
            1 -> UNSUPPORTED_SCHEME
            2 -> URL_TOO_LONG
            3 -> MALFORMED
            else -> null
        }
    }
}

/** One unavailable legacy favourite. */
data class UnavailableFavourite(
    val hash: FavKey,
    val reason: UnavailableReason,
    val name: String,
    val url: String,
)

const val UNAVAIL_LIMIT = 48 * 1024 * 1024L + 64L // 48 MiB + 64
const val UNAVAIL_CAP = 200_000

/**
 * Binary codec for [UnavailableFavourite] two-copy files (.unav / .unav2).
 */
internal object UnavailableCodec {
    const val MAGIC = 0x5A435546 // "ZCUF"
    const val FORMAT = 1

    fun encode(entries: List<UnavailableFavourite>, seq: Long): ByteArray {
        if (entries.size > UNAVAIL_CAP) {
            throw RecordTooLarge("unavailable favorites count ${entries.size} exceeds cap $UNAVAIL_CAP")
        }
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeInt(MAGIC)
        out.writeInt(FORMAT)
        out.writeLong(seq)
        out.writeInt(entries.size)
        var prevHash: FavKey? = null
        for (entry in entries) {
            if (prevHash != null && entry.hash <= prevHash) {
                throw IllegalArgumentException("unavailable entries must be sorted and unique by hash")
            }
            prevHash = entry.hash
            out.write(FavoriteHash.toBytes(entry.hash))
            out.writeByte(entry.reason.code)
            writeLongUtf(out, entry.name.take(200))
            writeLongUtf(out, entry.url)
        }
        out.flush()
        val payload = baos.toByteArray()
        val crc = CRC32()
        crc.update(payload)
        val crcVal = crc.value

        val totalBytes = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, totalBytes, 0, payload.size)
        val off = payload.size
        totalBytes[off] = (crcVal ushr 24).toByte()
        totalBytes[off + 1] = (crcVal ushr 16).toByte()
        totalBytes[off + 2] = (crcVal ushr 8).toByte()
        totalBytes[off + 3] = (crcVal and 0xFF).toByte()

        if (totalBytes.size > UNAVAIL_LIMIT) {
            throw RecordTooLarge("encoded unavailable size ${totalBytes.size} exceeds limit $UNAVAIL_LIMIT")
        }
        return totalBytes
    }

    data class DecodedUnavailable(
        val entries: List<UnavailableFavourite>,
        val seq: Long,
        val rawBytes: ByteArray,
    )

    fun decode(bytes: ByteArray): DecodedUnavailable? {
        if (bytes.size < 24 || bytes.size.toLong() > UNAVAIL_LIMIT) return null
        val payloadLen = bytes.size - 4
        val crc = CRC32()
        crc.update(bytes, 0, payloadLen)
        val expectedCrc = crc.value
        val storedCrc = ((bytes[payloadLen].toLong() and 0xFF) shl 24) or
            ((bytes[payloadLen + 1].toLong() and 0xFF) shl 16) or
            ((bytes[payloadLen + 2].toLong() and 0xFF) shl 8) or
            (bytes[payloadLen + 3].toLong() and 0xFF)
        if (expectedCrc != storedCrc) return null

        return runCatching {
            val bais = ByteArrayInputStream(bytes, 0, payloadLen)
            val inp = DataInputStream(bais)
            val magic = inp.readInt()
            if (magic != MAGIC) return null
            val format = inp.readInt()
            if (format != FORMAT) return null
            val seq = inp.readLong()
            val count = inp.readInt()
            if (count < 0 || count > UNAVAIL_CAP) return null

            val list = ArrayList<UnavailableFavourite>(count)
            val hashBuf = ByteArray(16)
            var prevHash: FavKey? = null
            for (i in 0 until count) {
                inp.readFully(hashBuf)
                val hash = FavoriteHash.fromBytes(hashBuf, 0)
                if (prevHash != null && hash <= prevHash) {
                    return null
                }
                prevHash = hash
                val reasonCode = inp.readByte().toInt()
                val reason = UnavailableReason.fromCode(reasonCode) ?: return null
                val name = readLongUtf(inp)
                val url = readLongUtf(inp)
                list.add(UnavailableFavourite(hash, reason, name.take(200), url))
            }
            if (bais.available() > 0) return null
            DecodedUnavailable(list, seq, bytes)
        }.getOrNull()
    }

    fun readSeqQuick(bytes: ByteArray): Long? {
        if (bytes.size < 16) return null
        return runCatching {
            val bais = ByteArrayInputStream(bytes)
            val inp = DataInputStream(bais)
            if (inp.readInt() != MAGIC) return null
            if (inp.readInt() != FORMAT) return null
            inp.readLong()
        }.getOrNull()
    }
}

internal fun writeLongUtf(out: DataOutputStream, s: String) {
    var byteLen = 0L
    for (i in 0 until s.length) {
        val c = s[i].code
        when {
            c in 0x0001..0x007F -> byteLen += 1
            c == 0 || c in 0x0080..0x07FF -> byteLen += 2
            else -> byteLen += 3
        }
    }
    if (byteLen > Int.MAX_VALUE) {
        throw IOException("String too large for modified UTF-8 int length: $byteLen")
    }
    out.writeInt(byteLen.toInt())
    for (i in 0 until s.length) {
        val c = s[i].code
        when {
            c in 0x0001..0x007F -> {
                out.writeByte(c)
            }
            c == 0 || c in 0x0080..0x07FF -> {
                out.writeByte(0xC0 or ((c ushr 6) and 0x1F))
                out.writeByte(0x80 or (c and 0x3F))
            }
            else -> {
                out.writeByte(0xE0 or ((c ushr 12) and 0x0F))
                out.writeByte(0x80 or ((c ushr 6) and 0x3F))
                out.writeByte(0x80 or (c and 0x3F))
            }
        }
    }
}

internal fun readLongUtf(inp: DataInputStream): String {
    val utflen = inp.readInt()
    if (utflen < 0) throw IOException("negative UTF length: $utflen")
    if (utflen.toLong() > UNAVAIL_LIMIT) throw IOException("UTF length exceeds limit: $utflen")
    if (utflen > inp.available()) throw IOException("UTF length $utflen exceeds available bytes ${inp.available()}")
    val bytearr = ByteArray(utflen)
    inp.readFully(bytearr)
    val chararr = CharArray(utflen)
    var count = 0
    var chararrCount = 0

    while (count < utflen) {
        val c = bytearr[count].toInt() and 0xff
        when (c ushr 4) {
            in 0..7 -> {
                count++
                chararr[chararrCount++] = c.toChar()
            }
            12, 13 -> {
                count += 2
                if (count > utflen) throw IOException("malformed input: partial character at end")
                val char2 = bytearr[count - 1].toInt()
                if ((char2 and 0xC0) != 0x80) throw IOException("malformed input around byte $count")
                chararr[chararrCount++] = (((c and 0x1F) shl 6) or (char2 and 0x3F)).toChar()
            }
            14 -> {
                count += 3
                if (count > utflen) throw IOException("malformed input: partial character at end")
                val char2 = bytearr[count - 2].toInt()
                val char3 = bytearr[count - 1].toInt()
                if ((char2 and 0xC0) != 0x80 || (char3 and 0xC0) != 0x80) {
                    throw IOException("malformed input around byte $count")
                }
                chararr[chararrCount++] = (((c and 0x0F) shl 12) or ((char2 and 0x3F) shl 6) or (char3 and 0x3F)).toChar()
            }
            else -> {
                throw IOException("malformed input around byte $count")
            }
        }
    }
    return String(chararr, 0, chararrCount)
}

/** One channel from the legacy JSON format. */
data class LegacyChannel(
    val name: String,
    val url: String,
    val group: String?,
    val logo: String?,
    val favorite: Boolean,
)

/** Full playlist from the legacy JSON format. */
data class LegacyPlaylist(
    val src: String,
    val at: Long,
    val channels: List<LegacyChannel>,
    val invalidEntries: Int = 0,
)

/** Header metadata from the legacy JSON format. */
data class LegacyHeader(
    val src: String,
    val at: Long,
    val invalidEntries: Int = 0,
)

/** Thrown when the legacy JSON format cannot be parsed. */
class LegacyUnreadable(msg: String) : Exception(msg)

/** Streaming JSON reader for legacy playlist.json. */
object LegacyPlaylistReader {
    private const val MAX_CHARS = 32 * 1024 * 1024L
    private const val MAX_CHANNELS = 1_000_000
    internal var readCallCount = 0

    fun read(r: Reader): LegacyPlaylist {
        readCallCount++
        val channels = ArrayList<LegacyChannel>()
        val header = scan(r) { channels.add(it) }
        return LegacyPlaylist(
            src = header.src,
            at = header.at,
            channels = channels,
            invalidEntries = header.invalidEntries,
        )
    }

    fun scan(r: Reader, onChannel: (LegacyChannel) -> Unit): LegacyHeader {
        val stream = JsonStream(r)
        val firstChar = stream.skipWhitespace()
        if (firstChar != '{'.code) {
            throw LegacyUnreadable("expected root JSON object")
        }

        var src: String? = null
        var at: Long? = null
        var chSeen = false
        var channelCount = 0
        var invalidEntries = 0

        var next = stream.skipWhitespace()
        if (next == '}'.code) {
            throw LegacyUnreadable("missing required keys src and ch")
        }

        while (true) {
            if (next != '"'.code) throw LegacyUnreadable("expected string key in root object")
            val key = stream.readString()
            val colon = stream.skipWhitespace()
            if (colon != ':'.code) throw LegacyUnreadable("expected ':' after key $key")

            when (key) {
                "src" -> {
                    val c = stream.skipWhitespace()
                    if (c != '"'.code) throw LegacyUnreadable("expected string for 'src'")
                    src = stream.readString()
                }
                "at" -> {
                    at = stream.readLongValue()
                }
                "ch" -> {
                    val c = stream.skipWhitespace()
                    if (c != '['.code) throw LegacyUnreadable("expected array for 'ch'")
                    chSeen = true
                    var arrChar = stream.skipWhitespace()
                    if (arrChar != ']'.code) {
                        while (true) {
                            if (arrChar != '{'.code) throw LegacyUnreadable("expected object in 'ch' array")
                            val (channel, isInvalid) = readChannelObject(stream)
                            if (channel != null) {
                                channelCount++
                                onChannel(channel)
                            }
                            if (isInvalid) {
                                invalidEntries++
                            }
                            if (channelCount + invalidEntries > MAX_CHANNELS) {
                                throw LegacyUnreadable("channel count exceeded $MAX_CHANNELS")
                            }
                            val sep = stream.skipWhitespace()
                            if (sep == ']'.code) break
                            if (sep != ','.code) throw LegacyUnreadable("expected ',' or ']' in 'ch' array")
                            arrChar = stream.skipWhitespace()
                        }
                    }
                }
                else -> {
                    val c = stream.skipWhitespace()
                    stream.skipValue(c, 2)
                }
            }

            val sep = stream.skipWhitespace()
            if (sep == '}'.code) break
            if (sep != ','.code) throw LegacyUnreadable("expected ',' or '}' in root object")
            next = stream.skipWhitespace()
        }

        val trailing = stream.skipWhitespace()
        if (trailing != -1) {
            throw LegacyUnreadable("trailing garbage after root object")
        }

        if (src == null) throw LegacyUnreadable("missing required key 'src'")
        if (!chSeen) throw LegacyUnreadable("missing required key 'ch'")

        return LegacyHeader(
            src = src,
            at = at ?: 0L,
            invalidEntries = invalidEntries,
        )
    }

    private fun readChannelObject(stream: JsonStream): Pair<LegacyChannel?, Boolean> {
        var n: String? = null
        var u: String? = null
        var g: String? = null
        var l: String? = null
        var f = false

        var next = stream.skipWhitespace()
        if (next == '}'.code) {
            return Pair(null, true)
        }

        while (true) {
            if (next != '"'.code) throw LegacyUnreadable("expected string key in channel object")
            val key = stream.readString()
            val colon = stream.skipWhitespace()
            if (colon != ':'.code) throw LegacyUnreadable("expected ':' after channel key $key")

            when (key) {
                "n" -> {
                    val c = stream.skipWhitespace()
                    if (c == 'n'.code) {
                        stream.expectNull()
                        n = null
                    } else if (c == '"'.code) {
                        n = stream.readString()
                    } else {
                        throw LegacyUnreadable("expected string for channel 'n'")
                    }
                }
                "u" -> {
                    val c = stream.skipWhitespace()
                    if (c == 'n'.code) {
                        stream.expectNull()
                        u = null
                    } else if (c == '"'.code) {
                        u = stream.readString()
                    } else {
                        throw LegacyUnreadable("expected string for channel 'u'")
                    }
                }
                "g" -> {
                    val c = stream.skipWhitespace()
                    if (c == 'n'.code) {
                        stream.expectNull()
                        g = null
                    } else if (c == '"'.code) {
                        val s = stream.readString()
                        g = s.ifEmpty { null }
                    } else {
                        throw LegacyUnreadable("expected string or null for channel 'g'")
                    }
                }
                "l" -> {
                    val c = stream.skipWhitespace()
                    if (c == 'n'.code) {
                        stream.expectNull()
                        l = null
                    } else if (c == '"'.code) {
                        val s = stream.readString()
                        l = s.ifEmpty { null }
                    } else {
                        throw LegacyUnreadable("expected string or null for channel 'l'")
                    }
                }
                "f" -> {
                    f = stream.readBooleanValue()
                }
                else -> {
                    val c = stream.skipWhitespace()
                    stream.skipValue(c, 4)
                }
            }

            val sep = stream.skipWhitespace()
            if (sep == '}'.code) break
            if (sep != ','.code) throw LegacyUnreadable("expected ',' or '}' in channel object")
            next = stream.skipWhitespace()
        }

        if (u == null) {
            return Pair(null, true)
        }
        if (n == null) {
            throw LegacyUnreadable("channel has 'u' but missing 'n'")
        }
        return Pair(LegacyChannel(name = n, url = u, group = g, logo = l, favorite = f), false)
    }

    private class JsonStream(private val reader: Reader) {
        private val buffer = CharArray(8192)
        private var pos = 0
        private var limit = 0
        private var pushback = -2
        private var totalChars = 0L

        fun read(): Int {
            if (pushback != -2) {
                val c = pushback
                pushback = -2
                return c
            }
            if (pos >= limit) {
                limit = reader.read(buffer)
                pos = 0
                if (limit <= 0) return -1
            }
            totalChars++
            if (totalChars > MAX_CHARS) {
                throw LegacyUnreadable("exceeded character limit of 32 Mi chars")
            }
            return buffer[pos++].code
        }

        fun unread(c: Int) {
            if (c != -1) {
                pushback = c
            }
        }

        fun skipWhitespace(): Int {
            while (true) {
                val c = read()
                if (c == -1) return -1
                if (c != ' '.code && c != '\t'.code && c != '\r'.code && c != '\n'.code) {
                    return c
                }
            }
        }

        fun readString(): String {
            val sb = StringBuilder()
            while (true) {
                val c = read()
                if (c == -1) throw LegacyUnreadable("unterminated string")
                if (c == '"'.code) return sb.toString()
                if (c == '\\'.code) {
                    val esc = read()
                    if (esc == -1) throw LegacyUnreadable("unterminated escape in string")
                    when (esc.toChar()) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000c')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            var code = 0
                            for (i in 0 until 4) {
                                val h = read()
                                if (h == -1) throw LegacyUnreadable("unterminated \\u escape")
                                val v = when (h.toChar()) {
                                    in '0'..'9' -> h.toChar() - '0'
                                    in 'a'..'f' -> h.toChar() - 'a' + 10
                                    in 'A'..'F' -> h.toChar() - 'A' + 10
                                    else -> throw LegacyUnreadable("invalid hex digit in \\u escape")
                                }
                                code = (code shl 4) or v
                            }
                            sb.append(code.toChar())
                        }
                        else -> throw LegacyUnreadable("invalid escape character: \\${esc.toChar()}")
                    }
                } else {
                    if (c < 0x20) {
                        throw LegacyUnreadable("unescaped control character in string")
                    }
                    sb.append(c.toChar())
                }
            }
        }

        fun expectNull() {
            if (read() != 'u'.code || read() != 'l'.code || read() != 'l'.code) {
                throw LegacyUnreadable("expected 'null'")
            }
        }

        fun readBooleanValue(): Boolean {
            val c = skipWhitespace()
            return when (c.toChar()) {
                't' -> {
                    if (read() != 'r'.code || read() != 'u'.code || read() != 'e'.code) {
                        throw LegacyUnreadable("expected 'true'")
                    }
                    true
                }
                'f' -> {
                    if (read() != 'a'.code || read() != 'l'.code || read() != 's'.code || read() != 'e'.code) {
                        throw LegacyUnreadable("expected 'false'")
                    }
                    false
                }
                else -> throw LegacyUnreadable("expected boolean for 'f'")
            }
        }

        fun readLongValue(): Long {
            val c = skipWhitespace()
            val sb = StringBuilder()
            var ch = c
            if (ch == '-'.code) {
                sb.append('-')
                ch = read()
            }
            if (ch !in '0'.code..'9'.code) {
                throw LegacyUnreadable("expected integer digits")
            }
            while (ch in '0'.code..'9'.code) {
                sb.append(ch.toChar())
                ch = read()
            }
            unread(ch)
            return sb.toString().toLongOrNull() ?: throw LegacyUnreadable("number does not fit in Long: $sb")
        }

        fun skipValue(firstChar: Int, depth: Int) {
            if (depth > 8) throw LegacyUnreadable("nesting depth exceeded 8")
            when (firstChar.toChar()) {
                '"' -> readString()
                '{' -> {
                    var c = skipWhitespace()
                    if (c != '}'.code) {
                        while (true) {
                            if (c != '"'.code) throw LegacyUnreadable("expected string key in object")
                            readString()
                            val colon = skipWhitespace()
                            if (colon != ':'.code) throw LegacyUnreadable("expected ':' in object")
                            val valChar = skipWhitespace()
                            skipValue(valChar, depth + 1)
                            val sep = skipWhitespace()
                            if (sep == '}'.code) break
                            if (sep != ','.code) throw LegacyUnreadable("expected ',' or '}' in object")
                            c = skipWhitespace()
                        }
                    }
                }
                '[' -> {
                    var c = skipWhitespace()
                    if (c != ']'.code) {
                        while (true) {
                            skipValue(c, depth + 1)
                            val sep = skipWhitespace()
                            if (sep == ']'.code) break
                            if (sep != ','.code) throw LegacyUnreadable("expected ',' or ']' in array")
                            c = skipWhitespace()
                        }
                    }
                }
                't' -> {
                    if (read() != 'r'.code || read() != 'u'.code || read() != 'e'.code) {
                        throw LegacyUnreadable("invalid token")
                    }
                }
                'f' -> {
                    if (read() != 'a'.code || read() != 'l'.code || read() != 's'.code || read() != 'e'.code) {
                        throw LegacyUnreadable("invalid token")
                    }
                }
                'n' -> {
                    if (read() != 'u'.code || read() != 'l'.code || read() != 'l'.code) {
                        throw LegacyUnreadable("invalid token")
                    }
                }
                '-', in '0'..'9' -> {
                    var ch = read()
                    while (ch in '0'.code..'9'.code || ch == '.'.code || ch == 'e'.code || ch == 'E'.code || ch == '+'.code || ch == '-'.code) {
                        ch = read()
                    }
                    unread(ch)
                }
                else -> throw LegacyUnreadable("unexpected character: ${firstChar.toChar()}")
            }
        }
    }
}

/** Interface for URL normalization and logo cleanup. */
fun interface UrlNormalizer {
    /** For each input index, the Rust-normalized stream URL (and the cleaned logo, if any), or absent if Rust dropped it. */
    fun normalize(entries: List<Pair<String, String?>>): Map<Int, Pair<String, String?>>
}

/**
 * Normalizer implementation calling `parsePlaylist` from UniFFI in chunks.
 */
class RustUrlNormalizer(private val chunk: Int = 50_000) : UrlNormalizer {
    override fun normalize(entries: List<Pair<String, String?>>): Map<Int, Pair<String, String?>> {
        if (entries.isEmpty()) return emptyMap()
        val result = HashMap<Int, Pair<String, String?>>(entries.size)
        val chunkSize = maxOf(1, chunk)

        var offset = 0
        while (offset < entries.size) {
            val end = minOf(entries.size, offset + chunkSize)
            val chunkIndices = offset until end

            val chunkText = buildString {
                append("#EXTM3U\n")
                for (i in chunkIndices) {
                    val (url, logo) = entries[i]
                    val cleanLogo = cleanLogo(logo)
                    append("#EXTINF:-1 tvg-id=\"m").append(i).append("\"")
                    if (cleanLogo != null) {
                        append(" tvg-logo=\"").append(cleanLogo).append("\"")
                    }
                    append(",x\n").append(url).append("\n")
                }
            }

            try {
                val parsed = parsePlaylist(chunkText)
                for (c in parsed.channels) {
                    val tvgId = c.tvgId
                    if (tvgId != null && tvgId.startsWith("m")) {
                        val idx = tvgId.substring(1).toIntOrNull()
                        if (idx != null && idx in chunkIndices) {
                            result[idx] = Pair(c.streamUrl, c.logoUrl)
                        }
                    }
                }
            } catch (_: Exception) {
                // ZincException or failure on chunk -> slow path: classify each entry individually
                for (i in chunkIndices) {
                    val (url, logo) = entries[i]
                    val cleanLogo = cleanLogo(logo)
                    val singleText = buildString {
                        append("#EXTM3U\n")
                        append("#EXTINF:-1 tvg-id=\"m").append(i).append("\"")
                        if (cleanLogo != null) {
                            append(" tvg-logo=\"").append(cleanLogo).append("\"")
                        }
                        append(",x\n").append(url).append("\n")
                    }
                    try {
                        val singleParsed = parsePlaylist(singleText)
                        val c = singleParsed.channels.firstOrNull { it.tvgId == "m$i" }
                        if (c != null) {
                            result[i] = Pair(c.streamUrl, c.logoUrl)
                        }
                    } catch (_: Exception) {
                        // absent -> MALFORMED
                    }
                }
            }
            offset = end
        }
        return result
    }

    private fun cleanLogo(logo: String?): String? {
        if (logo == null) return null
        if (logo.contains('"') || logo.contains('\r') || logo.contains('\n') || logo.contains('\u0000')) {
            return null
        }
        if (logo.toByteArray(Charsets.UTF_8).size > 4096) {
            return null
        }
        return logo
    }
}

/** Outcome of running [LegacyMigrator]. */
sealed class MigrationOutcome {
    data class Migrated(
        val carried: Int = 0,
        val unsupportedScheme: Int = 0,
        val tooLong: Int = 0,
        val malformed: Int = 0,
        val unavailableFavorites: Int = 0,
        val loadReport: LoadReport? = null,
    ) : MigrationOutcome()

    data class NoLegacy(val loadReport: LoadReport? = null) : MigrationOutcome()
    data class AlreadyMigrated(val loadReport: LoadReport? = null) : MigrationOutcome()
    data class Deferred(val loadReport: LoadReport? = null) : MigrationOutcome()
    data class Unreadable(val loadReport: LoadReport? = null) : MigrationOutcome()
    data class KeptLegacyFile(val loadReport: LoadReport? = null) : MigrationOutcome()
    data class Failed(
        val step: String,
        val cause: Throwable? = null,
        val loadReport: LoadReport? = null,
    ) : MigrationOutcome()
}

internal fun classifyLegacyUrl(u: String): UnavailableReason? {
    if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
        return UnavailableReason.UNSUPPORTED_SCHEME
    }
    if (u.toByteArray(Charsets.UTF_8).size > 4096) {
        return UnavailableReason.URL_TOO_LONG
    }
    if (u.contains('\r') || u.contains('\n') || u.contains('\u0000') || u.trimStart().startsWith('#')) {
        return UnavailableReason.MALFORMED
    }
    return null
}

/**
 * Migrator from legacy playlist.json to live_playlists/.
 */
class LegacyMigrator(
    private val fs: PlaylistFs,              // live_playlists/
    private val legacyFs: PlaylistFs,        // filesDir/ (playlist.json lives here)
    private val store: PlaylistStore,
    private val cache: FilePlaylistCache,    // same directory as fs
    private val normalizer: UrlNormalizer,
    private val maxLegacyChannels: Int = 200_000,
    private val log: (String) -> Unit = {},
    private val writeHook: (String) -> Unit = {},
) {
    internal var visitedScanChannels = 0
    internal var secondPassCount = 0

    fun run(): MigrationOutcome {
        // M0. Delete BundledCaches.IDS x {.bin, .tmp} via fs (exact names only). Ignore failures.
        for (id in BundledCaches.IDS) {
            try { fs.delete("$id.bin") } catch (_: IOException) {}
            try { fs.delete("$id.tmp") } catch (_: IOException) {}
        }

        // M1. store.load() (tmp cleanup, janitor, reconciliation, recovery). Keep its LoadReport in the outcome.
        val loadReport = try {
            store.load()
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M1", e)
        }

        // M2. playlist.json absent in legacyFs -> return MigrationOutcome.NoLegacy.
        val legacyExists = try {
            legacyFs.exists("playlist.json")
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M2", e, loadReport)
        }
        if (!legacyExists) {
            return MigrationOutcome.NoLegacy(loadReport)
        }

        // M3. If fs.exists("legacy.migrated") or fs.exists("u-legacy.removed"):
        val isMigratedOrRemoved = try {
            fs.exists("legacy.migrated") || fs.exists("$LEGACY_ID.removed")
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M3", e, loadReport)
        }
        if (isMigratedOrRemoved) {
            val legacyRecord = store.playlist(LEGACY_ID)
            if (legacyRecord != null) {
                var cacheVerified = false
                val markerBytes = try { fs.read("legacy.migrated") } catch (_: IOException) { null }
                if (markerBytes != null && markerBytes.size >= 6) {
                    val markerFingerprint = runCatching {
                        val dis = DataInputStream(ByteArrayInputStream(markerBytes))
                        val count = dis.readInt()
                        val sha = dis.readUTF()
                        if (dis.available() == 0) Fingerprint(count, sha) else null
                    }.getOrNull()
                    if (markerFingerprint != null) {
                        val key = legacyRecord.url ?: "file-import:u-legacy"
                        val source = PlaylistSource(LEGACY_ID, legacyRecord.title, key)
                        val verified = try { cache.readVerified(source, markerFingerprint) } catch (_: Exception) { null }
                        if (verified != null) {
                            cacheVerified = true
                        }
                    }
                }
                if (!cacheVerified) {
                    val repairRes = repairCacheIfNeeded(legacyRecord, loadReport)
                    if (repairRes is MigrationOutcome.Failed) {
                        return repairRes
                    }
                }
            } else if (!fs.exists("$LEGACY_ID.removed")) {
                return MigrationOutcome.Failed("M3", IOException("u-legacy record missing while legacy.migrated exists"), loadReport)
            }
            return when (val m8Res = executeM8(loadReport, counts = null)) {
                is MigrationOutcome.Migrated -> MigrationOutcome.AlreadyMigrated(loadReport)
                else -> m8Res
            }
        }

        // M4. Deferral marker and legacy read:
        val curLen = try {
            legacyFs.length("playlist.json")
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }
        val curMtime = try {
            legacyFs.lastModified("playlist.json")
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }

        val deferredExists = try {
            fs.exists("legacy.deferred")
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }
        if (deferredExists) {
            val defBytes = try { fs.read("legacy.deferred") } catch (_: IOException) { null }
            if (defBytes != null && defBytes.size == 16) {
                val dis = DataInputStream(ByteArrayInputStream(defBytes))
                val defLen = dis.readLong()
                val defMtime = dis.readLong()
                if (defLen == curLen && defMtime == curMtime) {
                    return MigrationOutcome.Deferred(loadReport)
                }
            }
        }

        if (curLen > 32 * 1024 * 1024L) {
            return handleUnreadable(loadReport)
        }

        var candidateCount = 0
        var favCount = 0
        val legacyHeader = try {
            val stream = legacyFs.openRead("playlist.json")
                ?: return MigrationOutcome.Failed("M4", IOException("could not open playlist.json"), loadReport)
            stream.use { s ->
                val reader = InputStreamReader(s, Charsets.UTF_8)
                LegacyPlaylistReader.scan(reader) { ch ->
                    visitedScanChannels++
                    if (ch.favorite) favCount++
                    if (classifyLegacyUrl(ch.url) == null) {
                        candidateCount++
                    }
                }
            }
        } catch (_: LegacyUnreadable) {
            return handleUnreadable(loadReport)
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }

        if (candidateCount > maxLegacyChannels || favCount > 200_000) {
            try {
                val baos = ByteArrayOutputStream()
                val dos = DataOutputStream(baos)
                dos.writeLong(curLen)
                dos.writeLong(curMtime)
                dos.flush()
                val bytes = baos.toByteArray()
                fs.writeTemp("legacy.deferred", bytes)
                if (fs.rename("legacy.deferred.tmp", "legacy.deferred")) {
                    fs.syncDir()
                }
                store.noticeStore.add(LiveNotice.LegacyDeferred)
            } catch (e: IOException) {
                return MigrationOutcome.Failed("M4", e, loadReport)
            }
            return MigrationOutcome.Deferred(loadReport)
        }

        secondPassCount++
        val legacyPlaylist = try {
            val stream = legacyFs.openRead("playlist.json")
                ?: return MigrationOutcome.Failed("M4", IOException("could not open playlist.json"), loadReport)
            stream.use { s ->
                val reader = InputStreamReader(s, Charsets.UTF_8)
                LegacyPlaylistReader.read(reader)
            }
        } catch (_: LegacyUnreadable) {
            return handleUnreadable(loadReport)
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }

        // M5. Classify and normalize (§B); build LiveChannels for playable ones, in legacy order:
        val migrationData = try {
            processChannels(legacyPlaylist)
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M5", e, loadReport)
        }

        val kind = if (legacyPlaylist.src.startsWith("https://") && legacyPlaylist.src.length <= 2048) {
            PlaylistKind.URL
        } else {
            PlaylistKind.FILE
        }
        val kindInt = if (kind == PlaylistKind.URL) 0 else 1
        val key = if (kind == PlaylistKind.URL) legacyPlaylist.src else "file-import:u-legacy"
        val hostTitle = runCatching { URI(legacyPlaylist.src).host }.getOrNull()?.takeIf { it.isNotBlank() }?.take(60)
        val title = hostTitle ?: "My playlist"

        val source = PlaylistSource(LEGACY_ID, title, key)
        val notCarried = (legacyPlaylist.channels.size + legacyPlaylist.invalidEntries) - migrationData.playableChannels.size
        val snapshot = PlaylistSnapshot(
            channels = migrationData.playableChannels,
            skipped = notCarried,
            fetchedAt = legacyPlaylist.at,
        )
        val meta = CacheMeta(
            kind = kindInt,
            title = title,
            fileName = if (kind == PlaylistKind.FILE) "Imported playlist" else null,
            addedAt = legacyPlaylist.at,
        )
        val fingerprint = cache.fingerprint(snapshot)

        try {
            writeHook("cache.write")
            cache.write(source, snapshot, meta)
            writeHook("cache.write.after")
            val verified = cache.readVerified(source, fingerprint)
            if (verified == null) {
                return MigrationOutcome.Failed("M5", IOException("cache readVerified failed"), loadReport)
            }
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M5", e, loadReport)
        }

        // M6. Favourites:
        val distinctPlayableFavs = migrationData.playableFavHashes.distinct().sorted()
        val legacyRecord = PlaylistRecord(
            id = LEGACY_ID,
            kind = kind,
            url = if (kind == PlaylistKind.URL) key else null,
            fileName = if (kind == PlaylistKind.FILE) "Imported playlist" else null,
            title = title,
            addedAt = legacyPlaylist.at,
            favorites = distinctPlayableFavs,
        )

        val commitRecRes = try {
            store.commitLegacy(legacyRecord)
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M6", e, loadReport)
        }
        if (commitRecRes !is CommitResult.Committed) {
            return MigrationOutcome.Failed("M6", (commitRecRes as? CommitResult.NotCommitted)?.cause, loadReport)
        }
        if (commitRecRes.degraded) {
            store.repairDegraded()
            if (store.degradedIds().contains(LEGACY_ID)) {
                return MigrationOutcome.Failed("M6", IOException("u-legacy.rec commit degraded and repair failed"), loadReport)
            }
        }

        val distinctUnav = migrationData.unavailableFavourites.distinctBy { it.hash }.sortedBy { it.hash }
        if (distinctUnav.isNotEmpty()) {
            val commitUnavRes = try {
                store.commitLegacyUnavailable(distinctUnav)
            } catch (e: IOException) {
                return MigrationOutcome.Failed("M6", e, loadReport)
            }
            if (commitUnavRes !is CommitResult.Committed) {
                return MigrationOutcome.Failed("M6", (commitUnavRes as? CommitResult.NotCommitted)?.cause, loadReport)
            }
            if (commitUnavRes.degraded) {
                store.repairDegraded()
                if (store.degradedIds().contains(LEGACY_ID)) {
                    return MigrationOutcome.Failed("M6", IOException("u-legacy.unav commit degraded and repair failed"), loadReport)
                }
            }
        }

        // Verify by reading back from disk:
        val verifiedSnapshot = cache.readVerified(source, fingerprint)
        if (verifiedSnapshot == null) {
            return MigrationOutcome.Failed("M6", IOException("verification cache readVerified failed"), loadReport)
        }

        val recBytes1 = try { fs.read("$LEGACY_ID.rec") } catch (e: IOException) {
            return MigrationOutcome.Failed("M6", e, loadReport)
        } ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.rec missing"), loadReport)

        val recBytes2 = try { fs.read("$LEGACY_ID.rec2") } catch (e: IOException) {
            return MigrationOutcome.Failed("M6", e, loadReport)
        } ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.rec2 missing"), loadReport)

        if (!recBytes1.contentEquals(recBytes2)) {
            return MigrationOutcome.Failed("M6", IOException("u-legacy.rec and u-legacy.rec2 byte mismatch"), loadReport)
        }

        val decodedRec1 = RecordCodec.decode(LEGACY_ID, recBytes1)
            ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.rec decode failed"), loadReport)
        val decodedRec2 = RecordCodec.decode(LEGACY_ID, recBytes2)
            ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.rec2 decode failed"), loadReport)

        val expectedRecBytes = RecordCodec.encode(legacyRecord, decodedRec1.seq)
        if (!recBytes1.contentEquals(expectedRecBytes)) {
            return MigrationOutcome.Failed("M6", IOException("u-legacy.rec byte mismatch with committed bytes"), loadReport)
        }
        if (decodedRec1.record != legacyRecord || decodedRec2.record != legacyRecord) {
            return MigrationOutcome.Failed("M6", IOException("u-legacy decoded record mismatch"), loadReport)
        }
        val readBackRec = decodedRec1.record

        val readBackUnav: List<UnavailableFavourite>
        if (distinctUnav.isNotEmpty()) {
            val unavBytes1 = try { fs.read("$LEGACY_ID.unav") } catch (e: IOException) {
                return MigrationOutcome.Failed("M6", e, loadReport)
            } ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.unav missing"), loadReport)

            val unavBytes2 = try { fs.read("$LEGACY_ID.unav2") } catch (e: IOException) {
                return MigrationOutcome.Failed("M6", e, loadReport)
            } ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.unav2 missing"), loadReport)

            if (!unavBytes1.contentEquals(unavBytes2)) {
                return MigrationOutcome.Failed("M6", IOException("u-legacy.unav and u-legacy.unav2 byte mismatch"), loadReport)
            }

            val decodedUnav1 = UnavailableCodec.decode(unavBytes1)
                ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.unav decode failed"), loadReport)
            val decodedUnav2 = UnavailableCodec.decode(unavBytes2)
                ?: return MigrationOutcome.Failed("M6", IOException("u-legacy.unav2 decode failed"), loadReport)

            val expectedUnavBytes = UnavailableCodec.encode(distinctUnav, decodedUnav1.seq)
            if (!unavBytes1.contentEquals(expectedUnavBytes)) {
                return MigrationOutcome.Failed("M6", IOException("u-legacy.unav byte mismatch with committed bytes"), loadReport)
            }
            if (decodedUnav1.entries != distinctUnav || decodedUnav2.entries != distinctUnav) {
                return MigrationOutcome.Failed("M6", IOException("u-legacy decoded unavailable mismatch"), loadReport)
            }
            readBackUnav = decodedUnav1.entries
        } else {
            val unavBytes1 = try { fs.read("$LEGACY_ID.unav") } catch (_: IOException) { null }
            val unavBytes2 = try { fs.read("$LEGACY_ID.unav2") } catch (_: IOException) { null }
            if (unavBytes1 != null || unavBytes2 != null) {
                return MigrationOutcome.Failed("M6", IOException("u-legacy.unav exists but expected no unavailable favourites"), loadReport)
            }
            readBackUnav = emptyList()
        }

        val expectedPlayableFavs = HashSet<FavKey>()
        for (i in verifiedSnapshot.channels.indices) {
            if (migrationData.playableFavorites[i]) {
                expectedPlayableFavs.add(FavoriteHash.of(verifiedSnapshot.channels[i].streamUrl))
            }
        }
        if (readBackRec.favorites.toSet() != expectedPlayableFavs) {
            return MigrationOutcome.Failed("M6", IOException("verification playable favorites mismatch"), loadReport)
        }
        if (readBackUnav != distinctUnav) {
            return MigrationOutcome.Failed("M6", IOException("verification unavailable favorites mismatch"), loadReport)
        }
        val expectedDistinctTotal = expectedPlayableFavs.size + distinctUnav.size
        if (readBackRec.favorites.size + readBackUnav.size != expectedDistinctTotal) {
            return MigrationOutcome.Failed("M6", IOException("verification total favorites count mismatch"), loadReport)
        }

        // M7. Write legacy.migrated:
        try {
            if (migrationData.unsupportedSchemeCount > 0 ||
                migrationData.tooLongCount > 0 ||
                migrationData.malformedCount > 0 ||
                distinctUnav.isNotEmpty()
            ) {
                store.noticeStore.add(
                    LiveNotice.LegacyMigrated(
                        unsupportedScheme = migrationData.unsupportedSchemeCount,
                        tooLong = migrationData.tooLongCount,
                        malformed = migrationData.malformedCount,
                        unavailableFavourites = distinctUnav.size,
                    )
                )
            }

            val markerBytes = ByteArrayOutputStream().let { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.writeInt(fingerprint.count)
                    dos.writeUTF(fingerprint.sha256Hex)
                }
                baos.toByteArray()
            }
            fs.writeTemp("legacy.migrated", markerBytes)
            val ren = fs.rename("legacy.migrated.tmp", "legacy.migrated")
            if (!ren) {
                return MigrationOutcome.Failed("M7", IOException("rename legacy.migrated failed"), loadReport)
            }
            fs.syncDir()
            val actualMarkerBytes = try { fs.read("legacy.migrated") } catch (e: IOException) {
                return MigrationOutcome.Failed("M7", e, loadReport)
            }
            if (actualMarkerBytes == null || !actualMarkerBytes.contentEquals(markerBytes)) {
                return MigrationOutcome.Failed("M7", IOException("legacy.migrated read-back mismatch"), loadReport)
            }
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M7", e, loadReport)
        }

        // M8.
        val counts = MigrationCounts(
            playable = migrationData.playableChannels.size,
            unsupportedScheme = migrationData.unsupportedSchemeCount,
            tooLong = migrationData.tooLongCount,
            malformed = migrationData.malformedCount,
            unavailableFavorites = distinctUnav.size,
        )
        return executeM8(loadReport, counts)
    }

    private fun repairCacheIfNeeded(legacyRecord: PlaylistRecord, loadReport: LoadReport?): MigrationOutcome? {
        val key = legacyRecord.url ?: "file-import:u-legacy"
        val source = PlaylistSource(LEGACY_ID, legacyRecord.title, key)

        val legacyPlaylist = try {
            val stream = legacyFs.openRead("playlist.json")
                ?: return MigrationOutcome.Failed("M3", IOException("could not open playlist.json for repair"), loadReport)
            stream.use { s ->
                val reader = InputStreamReader(s, Charsets.UTF_8)
                LegacyPlaylistReader.read(reader)
            }
        } catch (e: Exception) {
            return MigrationOutcome.Failed("M3", e, loadReport)
        }

        val migrationData = try {
            processChannels(legacyPlaylist)
        } catch (e: Exception) {
            return MigrationOutcome.Failed("M3", e, loadReport)
        }

        val notCarried = (legacyPlaylist.channels.size + legacyPlaylist.invalidEntries) - migrationData.playableChannels.size
        val snapshot = PlaylistSnapshot(
            channels = migrationData.playableChannels,
            skipped = notCarried,
            fetchedAt = legacyPlaylist.at,
        )
        val fingerprint = cache.fingerprint(snapshot)
        val kindInt = if (legacyRecord.kind == PlaylistKind.URL) 0 else 1
        val meta = CacheMeta(
            kind = kindInt,
            title = legacyRecord.title,
            fileName = legacyRecord.fileName,
            addedAt = legacyRecord.addedAt,
        )
        try {
            cache.write(source, snapshot, meta)
            val reVerified = cache.readVerified(source, fingerprint)
            if (reVerified == null) {
                return MigrationOutcome.Failed("M3", IOException("cache repair readVerified failed"), loadReport)
            }
            val markerBytes = ByteArrayOutputStream().let { baos ->
                DataOutputStream(baos).use { dos ->
                    dos.writeInt(fingerprint.count)
                    dos.writeUTF(fingerprint.sha256Hex)
                }
                baos.toByteArray()
            }
            fs.writeTemp("legacy.migrated", markerBytes)
            val ren = fs.rename("legacy.migrated.tmp", "legacy.migrated")
            if (!ren) {
                return MigrationOutcome.Failed("M3", IOException("rename legacy.migrated failed during repair"), loadReport)
            }
            fs.syncDir()
            val actualMarker = try { fs.read("legacy.migrated") } catch (e: IOException) {
                return MigrationOutcome.Failed("M3", e, loadReport)
            }
            if (actualMarker == null || !actualMarker.contentEquals(markerBytes)) {
                return MigrationOutcome.Failed("M3", IOException("legacy.migrated read-back mismatch after repair"), loadReport)
            }
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M3", e, loadReport)
        }
        return null
    }

    private fun executeM8(loadReport: LoadReport?, counts: MigrationCounts?): MigrationOutcome {
        try {
            if (!fs.syncDir()) {
                log("M8: fs.syncDir() returned false")
                return MigrationOutcome.KeptLegacyFile(loadReport)
            }
            legacyFs.delete("playlist.json")
            legacyFs.delete("playlist.json.tmp")
            fs.delete("legacy.deferred")
            try { legacyFs.syncDir() } catch (_: IOException) {}
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M8", e, loadReport)
        }
        return MigrationOutcome.Migrated(
            carried = counts?.playable ?: 0,
            unsupportedScheme = counts?.unsupportedScheme ?: 0,
            tooLong = counts?.tooLong ?: 0,
            malformed = counts?.malformed ?: 0,
            unavailableFavorites = counts?.unavailableFavorites ?: 0,
            loadReport = loadReport,
        )
    }

    private fun handleUnreadable(loadReport: LoadReport?): MigrationOutcome {
        try {
            var target = "playlist.json.bad"
            var counter = 2
            while (legacyFs.exists(target)) {
                target = "playlist.json.bad$counter"
                counter++
            }
            val renamed = legacyFs.rename("playlist.json", target)
            if (!renamed) {
                return MigrationOutcome.Failed("M4", IOException("could not set aside unreadable playlist.json"), loadReport)
            }
            store.noticeStore.add(LiveNotice.LegacyUnreadable)
        } catch (e: IOException) {
            return MigrationOutcome.Failed("M4", e, loadReport)
        }
        return MigrationOutcome.Unreadable(loadReport)
    }

    private class MigrationCounts(
        val playable: Int,
        val unsupportedScheme: Int,
        val tooLongCount: Int = 0,
        val tooLong: Int = tooLongCount,
        val malformed: Int,
        val unavailableFavorites: Int,
    )

    private class ProcessedChannels(
        val playableChannels: List<LiveChannel>,
        val playableFavorites: List<Boolean>,
        val playableFavHashes: List<FavKey>,
        val unavailableFavourites: List<UnavailableFavourite>,
        val unsupportedSchemeCount: Int,
        val tooLongCount: Int,
        val malformedCount: Int,
    )

    private fun processChannels(legacyPlaylist: LegacyPlaylist): ProcessedChannels {
        var unsupportedSchemeCount = 0
        var tooLongCount = 0
        var malformedCount = legacyPlaylist.invalidEntries

        val n = legacyPlaylist.channels.size
        val candidateSubIndices = IntArray(n) { -1 }
        val candidateEntries = ArrayList<Pair<String, String?>>()
        val initialClassifications = arrayOfNulls<UnavailableReason>(n)

        var nextSubIndex = 0
        for (i in 0 until n) {
            val ch = legacyPlaylist.channels[i]
            val reason = classifyLegacyUrl(ch.url)
            initialClassifications[i] = reason
            if (reason != null) {
                when (reason) {
                    UnavailableReason.UNSUPPORTED_SCHEME -> unsupportedSchemeCount++
                    UnavailableReason.URL_TOO_LONG -> tooLongCount++
                    UnavailableReason.MALFORMED -> malformedCount++
                }
            } else {
                candidateSubIndices[i] = nextSubIndex++
                candidateEntries.add(Pair(ch.url, ch.logo))
            }
        }

        val normMap = normalizer.normalize(candidateEntries)

        val playableChannels = ArrayList<LiveChannel>(candidateEntries.size)
        val playableFavorites = ArrayList<Boolean>(candidateEntries.size)
        val playableFavHashes = ArrayList<FavKey>()
        val unavailableList = ArrayList<UnavailableFavourite>()

        for (i in 0 until n) {
            val ch = legacyPlaylist.channels[i]
            val initialReason = initialClassifications[i]
            if (initialReason != null) {
                if (ch.favorite) {
                    unavailableList.add(
                        UnavailableFavourite(
                            hash = FavoriteHash.of(ch.url),
                            reason = initialReason,
                            name = ch.name.take(200),
                            url = ch.url,
                        )
                    )
                }
            } else {
                val candidateSubIndex = candidateSubIndices[i]
                val normResult = normMap[candidateSubIndex]
                if (normResult != null) {
                    val streamUrl = normResult.first
                    val logoUrl = normResult.second
                    val name = cleanName(ch.name, streamUrl)
                    val group = cleanGroup(ch.group)
                    val liveCh = LiveChannel(
                        name = name,
                        streamUrl = streamUrl,
                        group = group,
                        logoUrl = logoUrl,
                        needsHeaders = false,
                        tvgId = null,
                    )
                    playableChannels.add(liveCh)
                    playableFavorites.add(ch.favorite)
                    if (ch.favorite) {
                        playableFavHashes.add(FavoriteHash.of(streamUrl))
                    }
                } else {
                    malformedCount++
                    if (ch.favorite) {
                        unavailableList.add(
                            UnavailableFavourite(
                                hash = FavoriteHash.of(ch.url),
                                reason = UnavailableReason.MALFORMED,
                                name = ch.name.take(200),
                                url = ch.url,
                            )
                        )
                    }
                }
            }
        }

        return ProcessedChannels(
            playableChannels = playableChannels,
            playableFavorites = playableFavorites,
            playableFavHashes = playableFavHashes,
            unavailableFavourites = unavailableList,
            unsupportedSchemeCount = unsupportedSchemeCount,
            tooLongCount = tooLongCount,
            malformedCount = malformedCount,
        )
    }

    private fun cleanName(rawName: String, streamUrl: String): String {
        val cleaned = rawName.filter { !it.isISOControl() }.take(200)
        if (cleaned.isNotEmpty()) return cleaned
        val host = runCatching { URI(streamUrl).host }.getOrNull()?.takeIf { it.isNotBlank() }?.take(200)
        return host ?: "Channel"
    }

    private fun cleanGroup(rawGroup: String?): String? {
        if (rawGroup == null) return null
        val cleaned = rawGroup.filter { !it.isISOControl() }.take(200)
        return cleaned.ifEmpty { null }
    }
}
