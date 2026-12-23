package com.zinccast.app.core

import com.zinccast.core.ZincException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

/** The last successfully downloaded copy of a playlist. */
data class PlaylistSnapshot(
    val channels: List<LiveChannel>,
    /** Entries the parser could not use (no URL, unsupported scheme, malformed). */
    val skipped: Int,
    /** Wall-clock time of the successful download (epoch ms). */
    val fetchedAt: Long,
)

/** Stage of a running playlist download (mirrors the core's PlaylistStage). */
enum class FetchStage { CONNECTING, DOWNLOADING, READING, DONE }

/** Progress of a running download. `bytesTotal` is null when unknown (e.g. compressed transfer). */
data class FetchProgress(val stage: FetchStage, val bytesReceived: Long, val bytesTotal: Long?, val channels: Int)

/** HTTP cache validators of a saved playlist (opaque; passed back to the core unchanged). */
data class CacheValidators(val etag: String?, val lastModified: String?) {
    val isEmpty: Boolean get() = etag == null && lastModified == null
}

/** Validators saved next to a cached playlist, tied to that exact cached copy by [fingerprint]. */
data class StoredValidators(val validators: CacheValidators, val checkedAt: Long, val fingerprint: Fingerprint)

/** Result of a download. */
sealed class FetchResult {
    /** HTTP 304: the saved copy is current. */
    data class NotModified(val validators: CacheValidators) : FetchResult()
    data class Fetched(val channels: List<LiveChannel>, val skipped: Int, val validators: CacheValidators) : FetchResult()
}

/** A running download (implemented over the core's PlaylistFetch handle; faked in tests). */
interface RunningFetch {
    fun progress(): FetchProgress
    suspend fun result(): FetchResult
    fun cancel()
    fun close()
}

/** Starts downloads; `validators` makes the request conditional. */
fun interface PlaylistFetcher {
    fun start(url: String, validators: CacheValidators?): RunningFetch
}

/** Why the last download failed. */
enum class PlaylistProblem { OFFLINE, UNREACHABLE, HTTP_ERROR, TIMEOUT, INVALID, TOO_LARGE, REFUSED, UNKNOWN }

data class PlaylistFailure(val problem: PlaylistProblem, val httpStatus: Int? = null)

/**
 * UI state of one playlist. Derived views:
 * - loading, nothing to show: `snapshot == null && loading`
 * - loaded / empty: `snapshot != null` (empty when it has no channels)
 * - refreshing: `snapshot != null && loading`
 * - error: `failure != null` (with or without a cached snapshot still shown)
 * - cached: `fromCache` (the snapshot was read from disk, not downloaded in this session)
 */
data class PlaylistState(
    val snapshot: PlaylistSnapshot? = null,
    val loading: Boolean = false,
    val failure: PlaylistFailure? = null,
    val fromCache: Boolean = false,
    /** The cache has been read (so "no snapshot" really means none is saved). */
    val cacheChecked: Boolean = false,
    val progress: FetchProgress? = null,
    /** Last check answered "not modified". */
    val upToDate: Boolean = false,
    val checkedAt: Long? = null,
)

data class CacheMeta(val kind: Int /*0 URL,1 FILE*/, val title: String, val fileName: String?, val addedAt: Long)
data class CacheHeader(val id: String, val kind: Int, val sourceKey: String, val fileName: String?, val title: String,
                       val addedAt: Long, val fetchedAt: Long, val skipped: Int, val count: Int)
data class Fingerprint(val count: Int, val sha256Hex: String)

/** What "My playlists" says about a saved playlist without opening it. */
data class SavedPlaylistInfo(
    val count: Int,
    /** When the copy was last known to be current: its download, or a later "not modified" answer. */
    val updatedAt: Long,
    /**
     * Saved before request headers were kept, and it has channels that need them. A link gets them
     * with its next download; a file has to be imported again (DL-34).
     */
    val lacksHeaders: Boolean,
)

object BundledCaches {
    val IDS = listOf("iptv-org-mal","iptv-org-movies","iptv-org-eng","iptv-org-in","fast-plex","fast-pluto","fast-samsung")
}

/** Persistent playlist copies, one per source id. Implementations must be thread-safe per id. */
interface PlaylistCache {
    fun read(source: PlaylistSource): PlaylistSnapshot?
    fun write(source: PlaylistSource, snapshot: PlaylistSnapshot)
    fun delete(source: PlaylistSource) {}
    /** Validators saved for [source], or null (missing, unreadable, other URL, other version). Never throws. */
    fun readValidators(source: PlaylistSource): StoredValidators? = null
    /** Saves (or, with null, removes) the validators of [source]. */
    fun writeValidators(source: PlaylistSource, stored: StoredValidators?) {}
    /** Fingerprint of a snapshot as this cache would store it, or null if unsupported. */
    fun fingerprintOf(snapshot: PlaylistSnapshot): Fingerprint? = null
}

/** Downloads and parses a playlist (the Rust engine in the app; fakes in tests). */
fun interface PlaylistDownloader {
    suspend fun download(url: String): Pair<List<LiveChannel>, Int>
}

/**
 * Compact binary cache in the app's private storage (`filesDir/live_playlists/<id>.bin`).
 * Written atomically (temp file + rename). A file for another URL, an unknown version or any
 * read error counts as "no cache" and the file is removed. Plain java.io so it runs in JVM tests.
 */
class FilePlaylistCache(
    private val dir: File,
    private val syncDir: (File) -> Boolean = { false },
) : PlaylistCache {

    private class ForeignFormatException(message: String) : IOException(message)

    override fun read(source: PlaylistSource): PlaylistSnapshot? {
        if (!isValidId(source.id)) return null
        val f = file(source)
        if (!f.exists()) return null
        return try {
            val payload = readSinglePass(f, computeDigest = false)
            if (payload.header.id != source.id || payload.header.sourceKey != source.url) {
                throw ForeignFormatException("cache belongs to another source")
            }
            if (!payload.eof) return null
            payload.snapshot
        } catch (_: ForeignFormatException) {
            f.delete()
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun write(source: PlaylistSource, snapshot: PlaylistSnapshot) {
        write(source, snapshot, null)
    }

    fun write(source: PlaylistSource, snapshot: PlaylistSnapshot, meta: CacheMeta?) {
        if (!isValidId(source.id)) throw IllegalArgumentException("invalid id: ${source.id}")
        val actualMeta = meta ?: CacheMeta(0, source.title, null, snapshot.fetchedAt)
        dir.mkdirs()
        val target = file(source)
        val tmp = File(dir, "${source.id}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                val out = DataOutputStream(BufferedOutputStream(fos))
                out.writeInt(MAGIC); out.writeInt(VERSION)
                out.writeUTF(source.id)
                out.writeByte(actualMeta.kind)
                out.writeUTF(source.url)
                out.writeBoolean(actualMeta.fileName != null)
                actualMeta.fileName?.let(out::writeUTF)
                out.writeUTF(actualMeta.title)
                out.writeLong(actualMeta.addedAt)
                out.writeLong(snapshot.fetchedAt)
                out.writeInt(snapshot.skipped)
                out.writeInt(snapshot.channels.size)
                snapshot.channels.forEach { c ->
                    writeChannel(out, c)
                }
                out.flush()
                fos.fd.sync()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("could not replace ${target.name}")
        }
        syncDir(dir)
    }

    override fun delete(source: PlaylistSource) {
        if (!isValidId(source.id)) throw IllegalArgumentException("invalid id: ${source.id}")
        file(source).delete()
        File(dir, "${source.id}.tmp").delete()
        valFile(source).delete()
        File(dir, "${source.id}.val.tmp").delete()
    }

    override fun fingerprintOf(snapshot: PlaylistSnapshot): Fingerprint = fingerprint(snapshot)

    override fun readValidators(source: PlaylistSource): StoredValidators? {
        if (!isValidId(source.id)) return null
        val f = valFile(source)
        if (!f.exists()) return null
        return try {
            BufferedInputStream(f.inputStream()).use { bis ->
                val input = DataInputStream(bis)
                if (input.readInt() != MAGIC_VAL) return null
                if (input.readInt() != VAL_VERSION) return null
                if (input.readUTF() != urlHash(source.url)) return null
                val hasEtag = input.readBoolean()
                val rawEtag = if (hasEtag) input.readUTF() else null
                val hasLastModified = input.readBoolean()
                val rawLastModified = if (hasLastModified) input.readUTF() else null
                val checkedAt = input.readLong()
                val fpCount = input.readInt()
                val fpSha = input.readUTF()
                if (bis.read() != -1) return null
                val validators = CacheValidators(
                    etag = validValidator(rawEtag),
                    lastModified = validValidator(rawLastModified),
                )
                StoredValidators(validators, checkedAt, Fingerprint(fpCount, fpSha))
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun writeValidators(source: PlaylistSource, stored: StoredValidators?) {
        if (!isValidId(source.id)) throw IllegalArgumentException("invalid id: ${source.id}")
        val target = valFile(source)
        val tmp = File(dir, "${source.id}.val.tmp")
        if (stored == null) {
            target.delete()
            tmp.delete()
            return
        }
        dir.mkdirs()
        try {
            FileOutputStream(tmp).use { fos ->
                val out = DataOutputStream(BufferedOutputStream(fos))
                out.writeInt(MAGIC_VAL)
                out.writeInt(VAL_VERSION)
                out.writeUTF(urlHash(source.url))
                out.writeBoolean(stored.validators.etag != null)
                stored.validators.etag?.let(out::writeUTF)
                out.writeBoolean(stored.validators.lastModified != null)
                stored.validators.lastModified?.let(out::writeUTF)
                out.writeLong(stored.checkedAt)
                out.writeInt(stored.fingerprint.count)
                out.writeUTF(stored.fingerprint.sha256Hex)
                out.flush()
                fos.fd.sync()
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        } catch (e: Throwable) {
            tmp.delete()
            throw IOException("could not write ${target.name}", e)
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("could not replace ${target.name}")
        }
        syncDir(dir)
    }

    /** Like [read], but leaves a file that belongs to another source or format alone. */
    fun peek(source: PlaylistSource): PlaylistSnapshot? =
        source.takeIf { readHeader(it.id)?.sourceKey == it.url }?.let(::read)

    /** Reads the whole copy only when it is in the old format ([SavedPlaylistInfo.lacksHeaders]). */
    fun info(source: PlaylistSource): SavedPlaylistInfo? {
        val (header, version) = readVersionedHeader(source.id) ?: return null
        // The validators' time counts only for this very copy; a newer copy brings its own.
        val checkedAt = readValidators(source)?.takeIf { it.fingerprint.count == header.count }?.checkedAt ?: 0L
        val lacksHeaders = version < HEADERS_VERSION &&
            peek(source)?.channels?.any { it.needsHeaders && it.requestHeaders == null } == true
        return SavedPlaylistInfo(header.count, maxOf(header.fetchedAt, checkedAt), lacksHeaders)
    }

    fun readHeader(id: String): CacheHeader? = readVersionedHeader(id)?.first

    private fun readVersionedHeader(id: String): Pair<CacheHeader, Int>? {
        if (!isValidId(id)) return null
        val f = File(dir, "$id.bin")
        if (!f.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream())).use { input ->
                if (input.readInt() != MAGIC) return null
                val version = input.readInt()
                if (version !in READABLE_VERSIONS) return null
                val headerId = input.readUTF()
                val kind = input.readByte().toInt()
                val sourceKey = input.readUTF()
                val hasFileName = input.readBoolean()
                val fileName = if (hasFileName) input.readUTF() else null
                val title = input.readUTF()
                val addedAt = input.readLong()
                val fetchedAt = input.readLong()
                val skipped = input.readInt()
                val count = input.readInt()
                CacheHeader(headerId, kind, sourceKey, fileName, title, addedAt, fetchedAt, skipped, count) to version
            }
        } catch (_: Exception) {
            null
        }
    }

    fun fingerprint(snapshot: PlaylistSnapshot): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        val out = object : java.io.OutputStream() {
            override fun write(b: Int) {
                digest.update(b.toByte())
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                digest.update(b, off, len)
            }
        }
        DataOutputStream(out).use { dos ->
            snapshot.channels.forEach { c ->
                writeChannel(dos, c)
            }
        }
        return Fingerprint(snapshot.channels.size, toHex(digest.digest()))
    }

    fun readVerified(source: PlaylistSource, expect: Fingerprint): PlaylistSnapshot? {
        if (!isValidId(source.id)) return null
        val f = file(source)
        if (!f.exists()) return null
        val payload = try {
            readSinglePass(f, computeDigest = true)
        } catch (_: Exception) {
            return null
        }
        val header = payload.header
        if (header.id != source.id || header.sourceKey != source.url || header.count != expect.count) {
            return null
        }
        if (!payload.eof || payload.sha256Hex != expect.sha256Hex) {
            return null
        }
        return payload.snapshot
    }

    private class CachePayload(
        val header: CacheHeader,
        val snapshot: PlaylistSnapshot,
        val sha256Hex: String?,
        val eof: Boolean,
    )

    private fun readSinglePass(file: File, computeDigest: Boolean): CachePayload {
        return BufferedInputStream(file.inputStream()).use { bis ->
            val input = DataInputStream(bis)
            val magic = input.readInt()
            if (magic != MAGIC) throw ForeignFormatException("unknown cache format: magic=$magic")
            val version = input.readInt()
            if (version !in READABLE_VERSIONS) throw ForeignFormatException("unknown cache format: version=$version")
            val id = input.readUTF()
            val kind = input.readByte().toInt()
            val sourceKey = input.readUTF()
            val hasFileName = input.readBoolean()
            val fileName = if (hasFileName) input.readUTF() else null
            val title = input.readUTF()
            val addedAt = input.readLong()
            val fetchedAt = input.readLong()
            val skipped = input.readInt()
            val count = input.readInt()
            if (count < 0 || count > 200_000) throw IOException("bad channel count")

            val header = CacheHeader(id, kind, sourceKey, fileName, title, addedAt, fetchedAt, skipped, count)
            val channels = ArrayList<LiveChannel>(count)
            val sha256Hex: String?
            val eof: Boolean

            if (computeDigest) {
                val md = MessageDigest.getInstance("SHA-256")
                val dis = DigestInputStream(bis, md)
                val channelIn = DataInputStream(dis)
                repeat(count) {
                    channels += readChannel(channelIn)
                }
                dis.on(false)
                eof = dis.read() == -1
                sha256Hex = toHex(md.digest())
            } else {
                repeat(count) {
                    channels += readChannel(input)
                }
                eof = input.read() == -1
                sha256Hex = null
            }
            CachePayload(header, PlaylistSnapshot(channels, skipped, fetchedAt), sha256Hex, eof)
        }
    }

    private fun toHex(hash: ByteArray): String {
        val hexDigits = "0123456789abcdef"
        val chars = CharArray(64)
        for (i in 0 until 32) {
            val v = hash[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }

    private fun file(source: PlaylistSource) = File(dir, "${source.id}.bin")

    /** The saved channels as they are on the disk, for a backup. False if there are none. */
    fun copyTo(id: String, out: java.io.OutputStream): Boolean {
        val f = File(dir, "$id.bin")
        if (!isValidId(id) || !f.isFile) return false
        f.inputStream().use { it.copyTo(out) }
        return true
    }

    private fun valFile(source: PlaylistSource) = File(dir, "${source.id}.val")

    private fun urlHash(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return toHex(digest)
    }

    private fun validValidator(s: String?): String? {
        if (s == null || s.length !in 1..256 || s.isBlank()) return null
        return if (s.all { it in ' '..'~' }) s else null
    }

    private fun writeChannel(out: DataOutputStream, c: LiveChannel) {
        out.writeUTF(c.name)
        out.writeUTF(c.streamUrl)
        out.writeBoolean(c.group != null); c.group?.let(out::writeUTF)
        out.writeBoolean(c.logoUrl != null); c.logoUrl?.let(out::writeUTF)
        // Flags byte: bit 0 = needsHeaders, bit 1 = headers follow tvgId (format 3). Without
        // headers the byte is 0/1, exactly format 2's boolean, so the channel bytes (and the
        // fingerprints stored beside them) are unchanged for header-less channels.
        val h = c.requestHeaders
        out.writeByte((if (c.needsHeaders) FLAG_NEEDS_HEADERS else 0) or (if (h != null) FLAG_HAS_HEADERS else 0))
        out.writeBoolean(c.tvgId != null); c.tvgId?.let(out::writeUTF)
        if (h != null) {
            out.writeBoolean(h.userAgent != null); h.userAgent?.let(out::writeUTF)
            out.writeBoolean(h.referer != null); h.referer?.let(out::writeUTF)
            out.writeBoolean(h.origin != null); h.origin?.let(out::writeUTF)
        }
    }

    private fun readChannel(input: DataInputStream): LiveChannel {
        val name = input.readUTF()
        val streamUrl = input.readUTF()
        val group = if (input.readBoolean()) input.readUTF() else null
        val logoUrl = if (input.readBoolean()) input.readUTF() else null
        val flags = input.readUnsignedByte()
        val tvgId = if (input.readBoolean()) input.readUTF() else null
        // Format 2 wrote a boolean (0/1): bit 1 is never set there.
        val headers = if ((flags and FLAG_HAS_HEADERS) != 0) {
            val ua = if (input.readBoolean()) input.readUTF() else null
            val referer = if (input.readBoolean()) input.readUTF() else null
            val origin = if (input.readBoolean()) input.readUTF() else null
            // Re-checked: the file is outside the parser's validation.
            StreamRequestHeaders.of(ua, referer, origin)
        } else null
        return LiveChannel(name, streamUrl, group, logoUrl, (flags and FLAG_NEEDS_HEADERS) != 0, tvgId, headers)
    }

    private fun isValidId(id: String): Boolean =
        id.length in 1..64 && id != "." && id != ".." && SAFE_ID.matches(id)

    private companion object {
        const val MAGIC = 0x5A43504C // "ZCPL"
        /** Written format. 3 = optional request headers per channel (ADR-0002). */
        const val VERSION = 3
        /** Formats read: 2 is read as "no headers"; older builds don't read 3 (no downgrade). */
        val READABLE_VERSIONS = setOf(2, 3)
        /** The first format that keeps a channel's request headers. */
        private const val HEADERS_VERSION = 3
        const val FLAG_NEEDS_HEADERS = 0x01
        const val FLAG_HAS_HEADERS = 0x02
        const val MAGIC_VAL = 0x5A43564C // "ZCVL"
        /**
         * Validator sidecar format. 2 (2026-12-01): bumped so caches written before request
         * headers were stored (format 2) are refetched in full once instead of answered with 304
         * and kept without their headers (ADR-0002, review finding A-M1).
         */
        const val VAL_VERSION = 2
        val SAFE_ID = Regex("^[A-Za-z0-9._-]{1,64}$")
    }
}

/**
 * Loads one playlist: saved copy first, then the network when there is no copy or it is older
 * than [staleAfterMs] (or on [refresh]). Exposes [state] as a [StateFlow].
 *
 * When a [PlaylistFetcher] is supplied, downloads run conditionally using stored HTTP validators
 * (protected by a stale-cache guard that only sends validators matching `cache.fingerprintOf`),
 * poll [RunningFetch.progress] every [pollMs], and treat HTTP 304 (`NotModified`) as a fresh
 * check that updates `checkedAt` and `upToDate` without rewriting the cached playlist.
 *
 * Cancellation: [cancel] (called when the channel page closes) cancels the download coroutine
 * and running fetch, keeps any saved snapshot, and writes nothing to the cache or sidecar.
 * A cancel that arrives while the cache write is running cannot interrupt it; the copy and its
 * validators are then saved together, but [state] is not updated.
 * Nothing here blocks the caller's thread: cache I/O runs on [io].
 */
class PlaylistLoader(
    val source: PlaylistSource,
    private val cache: PlaylistCache,
    private val downloader: PlaylistDownloader,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val isOnline: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val staleAfterMs: Long = STALE_AFTER_MS,
    private val remote: Boolean = true,
    private val fetcher: PlaylistFetcher? = null,
    private val pollMs: Long = 250L,
) {
    private val _state = MutableStateFlow(PlaylistState())
    val state: StateFlow<PlaylistState> = _state.asStateFlow()
    private var job: Job? = null

    /** Shows the saved copy (if any), then downloads when needed. Idempotent while working. */
    fun open() {
        if (job?.isActive == true) return
        job = scope.launch {
            ensureCacheChecked()
            if (remote) {
                val s = _state.value
                val snap = s.snapshot
                if (snap == null) {
                    download()
                } else {
                    val t = now()
                    val lastFresh = max(snap.fetchedAt, s.checkedAt ?: 0L)
                    if (t - lastFresh >= staleAfterMs || t < snap.fetchedAt || t < lastFresh) download()
                }
            }
        }
    }

    /** User asked for fresh data. Ignored while a download is already running. */
    fun refresh() {
        if (job?.isActive == true) return
        job = scope.launch {
            if (!remote) {
                val cached = withContext(io) { runCatching { cache.read(source) }.getOrNull() }
                _state.update { it.copy(snapshot = cached, fromCache = cached != null, cacheChecked = true, failure = null) }
            } else {
                ensureCacheChecked()
                download()
            }
        }
    }

    /** Re-reads the cache, replaces the snapshot, and works in both modes (used after Import again). */
    fun reload() {
        job?.cancel()
        job = scope.launch {
            val cached = withContext(io) { runCatching { cache.read(source) }.getOrNull() }
            _state.update { it.copy(snapshot = cached, fromCache = cached != null, cacheChecked = true, failure = null, loading = false) }
        }
    }

    /** Stops a running download (the page was closed). The saved copy stays. */
    fun cancel() {
        job?.cancel()
        job = null
        _state.update { it.copy(loading = false, progress = null) }
    }

    private suspend fun ensureCacheChecked() {
        if (_state.value.cacheChecked) return
        val (cached, verifiedCheckedAt) = withContext(io) {
            val c = runCatching { cache.read(source) }.getOrNull()
            val v = runCatching { cache.readValidators(source) }.getOrNull()
            val checkedAt = if (c != null && v != null) {
                val fp = runCatching { cache.fingerprintOf(c) }.getOrNull()
                if (fp != null && fp == v.fingerprint) v.checkedAt else null
            } else {
                null
            }
            c to checkedAt
        }
        _state.update {
            it.copy(
                snapshot = it.snapshot ?: cached,
                fromCache = it.snapshot == null && cached != null,
                cacheChecked = true,
                checkedAt = it.checkedAt ?: verifiedCheckedAt,
            )
        }
    }

    private suspend fun download() {
        if (fetcher != null) {
            downloadWithFetcher(fetcher)
            return
        }
        if (!isOnline()) {
            _state.update { it.copy(loading = false, failure = PlaylistFailure(PlaylistProblem.OFFLINE)) }
            return
        }
        _state.update { it.copy(loading = true) }
        try {
            val (channels, skipped) = downloader.download(source.url)
            val snap = PlaylistSnapshot(channels, skipped, now())
            // A failed save is not a failed download: the list is still shown, just not kept.
            withContext(io) { runCatching { cache.write(source, snap) } }
            _state.update { PlaylistState(snapshot = snap, loading = false, failure = null, fromCache = false, cacheChecked = true) }
        } catch (e: CancellationException) {
            // Only cancel branches are guarded; Dispatchers.Main.immediate can fail before job is assigned.
            val mine = currentCoroutineContext()[Job]
            if (job === mine) _state.update { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, failure = classify(e, isOnline())) }
        }
    }

    private suspend fun downloadWithFetcher(fetcher: PlaylistFetcher) {
        if (!isOnline()) {
            _state.update { it.copy(loading = false, upToDate = false, failure = PlaylistFailure(PlaylistProblem.OFFLINE)) }
            return
        }
        _state.update {
            it.copy(
                loading = true,
                upToDate = false,
                progress = FetchProgress(FetchStage.CONNECTING, 0, null, 0),
            )
        }

        val currentSnap = _state.value.snapshot
        val (send, sentFingerprint) = if (currentSnap != null) {
            withContext(io) {
                val stored = runCatching { cache.readValidators(source) }.getOrNull()
                if (stored != null && !stored.validators.isEmpty) {
                    val fp = runCatching { cache.fingerprintOf(currentSnap) }.getOrNull()
                    if (fp != null && fp == stored.fingerprint) {
                        stored.validators to fp
                    } else {
                        null to null
                    }
                } else {
                    null to null
                }
            }
        } else {
            null to null
        }

        var running: RunningFetch? = null
        var poller: Job? = null
        try {
            val fetch = fetcher.start(source.url, send)
            running = fetch
            val r = coroutineScope {
                poller = launch {
                    while (isActive) {
                        delay(pollMs)
                        val p = fetch.progress()
                        _state.update { it.copy(progress = p) }
                    }
                }
                try {
                    fetch.result()
                } finally {
                    poller?.cancel()
                }
            }
            currentCoroutineContext().ensureActive()

            when (r) {
                is FetchResult.NotModified -> {
                    if (send == null || sentFingerprint == null) {
                        _state.update {
                            it.copy(loading = false, progress = null, failure = PlaylistFailure(PlaylistProblem.UNKNOWN))
                        }
                    } else {
                        val checkedAt = now()
                        val validators = if (r.validators.isEmpty) send else r.validators
                        withContext(io) {
                            runCatching {
                                cache.writeValidators(source, StoredValidators(validators, checkedAt, sentFingerprint))
                            }
                        }
                        _state.update {
                            it.copy(
                                loading = false,
                                failure = null,
                                progress = null,
                                upToDate = true,
                                checkedAt = checkedAt,
                            )
                        }
                    }
                }
                is FetchResult.Fetched -> {
                    val snap = PlaylistSnapshot(r.channels, r.skipped, now())
                    withContext(io) {
                        val wrote = runCatching { cache.write(source, snap) }.isSuccess
                        if (wrote) {
                            runCatching {
                                if (r.validators.isEmpty) {
                                    cache.writeValidators(source, null)
                                } else {
                                    val fp = cache.fingerprintOf(snap)
                                    if (fp == null) {
                                        cache.writeValidators(source, null)
                                    } else {
                                        cache.writeValidators(source, StoredValidators(r.validators, snap.fetchedAt, fp))
                                    }
                                }
                            }
                        }
                    }
                    _state.update {
                        PlaylistState(
                            snapshot = snap,
                            loading = false,
                            failure = null,
                            fromCache = false,
                            cacheChecked = true,
                            progress = null,
                            upToDate = false,
                            checkedAt = snap.fetchedAt,
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            running?.cancel()
            // Only cancel branches are guarded; Dispatchers.Main.immediate can fail before job is assigned.
            val mine = currentCoroutineContext()[Job]
            if (job === mine) _state.update { it.copy(loading = false, progress = null) }
            throw e
        } catch (e: ZincException.OperationCancelled) {
            running?.cancel()
            val mine = currentCoroutineContext()[Job]
            if (job === mine) _state.update { it.copy(loading = false, progress = null) }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, progress = null, failure = classify(e, isOnline())) }
        } finally {
            poller?.cancel()
            running?.close()
        }
    }

    companion object {
        /** Saved copies younger than this are shown without downloading again. */
        const val STALE_AFTER_MS = 6 * 60 * 60 * 1000L

        fun classify(e: Throwable, online: Boolean): PlaylistFailure = when (e) {
            is ZincException.SourceUnavailable -> when {
                e.httpStatus != null -> PlaylistFailure(PlaylistProblem.HTTP_ERROR, e.httpStatus!!.toInt())
                !online -> PlaylistFailure(PlaylistProblem.OFFLINE)
                else -> PlaylistFailure(PlaylistProblem.UNREACHABLE)
            }
            is ZincException.Timeout -> PlaylistFailure(if (online) PlaylistProblem.TIMEOUT else PlaylistProblem.OFFLINE)
            is ZincException.NetworkUnavailable -> PlaylistFailure(PlaylistProblem.OFFLINE)
            is ZincException.InvalidPlaylist -> PlaylistFailure(PlaylistProblem.INVALID)
            is ZincException.ResponseTooLarge -> PlaylistFailure(PlaylistProblem.TOO_LARGE)
            is ZincException.InvalidEndpoint -> PlaylistFailure(PlaylistProblem.REFUSED)
            else -> PlaylistFailure(PlaylistProblem.UNKNOWN)
        }
    }
}

/** Plain-language status and error text for the channel page. Pure; unit-tested. */
object PlaylistText {
    fun failure(f: PlaylistFailure, hasCopy: Boolean): Pair<String, String> {
        val keep = if (hasCopy) " Showing the list saved earlier." else ""
        return when (f.problem) {
            PlaylistProblem.OFFLINE -> "You're offline" to "Connect to the internet to load this playlist.$keep"
            PlaylistProblem.UNREACHABLE -> "Couldn't reach the playlist" to "The playlist server didn't answer. Try again later.$keep"
            PlaylistProblem.HTTP_ERROR -> "Playlist unavailable" to
                "The playlist server answered with an error (HTTP ${f.httpStatus}). It may have moved or be down.$keep"
            PlaylistProblem.TIMEOUT -> "The playlist took too long" to "The download timed out. Check your connection and try again.$keep"
            PlaylistProblem.INVALID -> "This isn't a valid playlist" to "The link didn't return an M3U playlist.$keep"
            PlaylistProblem.TOO_LARGE -> "Playlist too large" to
                "The playlist is larger than ${Edition.NAME} accepts (links up to 16 MiB after decompression, imported files up to 8 MiB).$keep"
            PlaylistProblem.REFUSED -> "Couldn't open the playlist securely" to
                "The connection was refused by ${Edition.NAME}'s network safety rules (for example a certificate problem, an unsafe redirect, or more than 5 redirects).$keep"
            PlaylistProblem.UNKNOWN -> "Couldn't load the playlist" to "Something went wrong. Try again.$keep"
        }
    }

    /** "Updated just now / 5 min ago / 3 h ago / 2 days ago". */
    fun updated(fetchedAt: Long, now: Long): String {
        val d = (now - fetchedAt).coerceAtLeast(0)
        val min = d / 60_000; val h = d / 3_600_000; val days = d / 86_400_000
        return "Updated " + when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            h < 24 -> "$h h ago"
            days == 1L -> "yesterday"
            else -> "$days days ago"
        }
    }

    fun count(n: Int) = if (n == 1) "1 channel" else "%,d channels".format(n)

    fun importFailure(problem: PlaylistProblem, httpStatus: Int?, isFile: Boolean): Pair<String, String> =
        when (problem) {
            PlaylistProblem.OFFLINE -> "You're offline" to "Connect to the internet to add this playlist."
            PlaylistProblem.UNREACHABLE -> "Couldn't reach the playlist" to "The playlist server didn't answer. Try again later."
            PlaylistProblem.HTTP_ERROR -> "Playlist unavailable" to
                if (httpStatus != null) {
                    "The playlist server answered with an error (HTTP $httpStatus). It may have moved or be down."
                } else {
                    "The playlist server answered with an error. It may have moved or be down."
                }
            PlaylistProblem.TIMEOUT -> "The playlist took too long" to "The download timed out. Check your connection and try again."
            PlaylistProblem.INVALID -> "This isn't a valid playlist" to
                if (isFile) "The file isn't an M3U playlist." else "The link didn't return an M3U playlist."
            PlaylistProblem.TOO_LARGE -> "Playlist too large" to
                if (isFile) "${Edition.NAME} accepts playlist files up to 8 MiB." else "${Edition.NAME} accepts playlist links up to 16 MiB (after decompression)."
            PlaylistProblem.REFUSED -> "Couldn't open the playlist securely" to
                "${Edition.NAME} only downloads playlists from public https addresses and follows up to 5 redirects, each checked the same way. If your link is on your home network, save the playlist file to this phone and import it."
            PlaylistProblem.UNKNOWN -> "Couldn't add the playlist" to "Something went wrong. Try again."
        }

    fun noPlayableChannels(skipped: Int): Pair<String, String> {
        val entries = if (skipped == 1) "1 entry" else "%,d entries".format(Locale.US, skipped)
        return "No playable channels found" to "The playlist lists $entries, but none has an http or https stream."
    }

    fun fileUnreadable(): Pair<String, String> =
        "Couldn't read that file" to "Try choosing it again."

    /** Shown after a check that found no change. */
    const val UP_TO_DATE = "Up to date"

    /** Stage line for a running download (never contains a URL). */
    fun stage(p: FetchProgress): String = when (p.stage) {
        FetchStage.CONNECTING -> "Connecting…"
        FetchStage.DOWNLOADING -> if (p.bytesTotal != null && p.bytesTotal > 0) {
            "Downloading ${mb(p.bytesReceived)} of ${mb(p.bytesTotal)} MB"
        } else {
            "Downloading ${mb(p.bytesReceived)} MB"
        }
        FetchStage.READING -> "Reading ${"%,d".format(Locale.US, p.channels)} channels"
        FetchStage.DONE -> "Finishing…"
    }

    private fun mb(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / 1_000_000.0)

    fun status(channelCount: Int, skipped: Int, legacy: Boolean): String? {
        if (legacy) return null
        if (channelCount == 50_000 && skipped > 0) {
            val entries = if (skipped == 1) "1 entry wasn't added" else "%,d entries weren't added".format(Locale.US, skipped)
            return "$entries: unplayable, or beyond the 50,000-channel limit"
        }
        if (skipped > 0) {
            val entries = if (skipped == 1) "1 entry skipped" else "%,d entries skipped".format(Locale.US, skipped)
            return "$entries (no playable stream)"
        }
        return null
    }
}
