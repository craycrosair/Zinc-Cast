package com.zinccast.app.core

import android.util.Log
import com.zinccast.core.AdFilter
import com.zinccast.core.FilterListDownload
import com.zinccast.core.PageRules
import com.zinccast.core.PlaylistValidators
import com.zinccast.core.WebRequestKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Properties

/** The person's choices about ads; both can be read from any thread. */
interface AdChoices {
    val blockAds: Boolean
    /** Sites ([AdRules.siteOf]) where ads stay. */
    val sitesWithAds: Set<String>
}

/**
 * Ad and tracker blocking for the Browser, with Brave's engine (in the Rust core) and the public
 * lists EasyList and EasyPrivacy. The lists are downloaded, never bundled: they are kept in [dir],
 * together with the engine's own fast copy, and looked at again every few days.
 *
 * Nothing waits for this: until the lists are here, pages load unblocked.
 */
class AdBlocker(
    private val dir: File,
    private val choices: AdChoices,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Returns once the native library may be used. */
    private val ready: suspend () -> Unit,
    private val download: suspend (url: String, validators: PlaylistValidators?) -> FilterListDownload,
    private val isOnline: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val lists: List<FilterList> = LISTS,
    /** Addresses that nothing is blocked on or for, whatever the lists say. */
    val leavesAlone: (url: String) -> Boolean = { false },
    private val log: (String) -> Unit = { Log.i("ZincAds", it) },
) {
    class FilterList(val file: String, val url: String)

    /** For Settings. [checkedAt] is null until the lists have been downloaded once. */
    data class Status(val checkedAt: Long? = null, val working: Boolean = false, val failed: Boolean = false)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    @Volatile private var filter: AdFilter? = null
    private var job: Job? = null
    private var lastTry: Long? = null

    val isReady: Boolean get() = filter != null

    /**
     * Loads the lists, and downloads them when they are missing or old. Cheap to call often; main
     * thread. [retry]: the person asked, so an earlier failure doesn't make it wait.
     */
    fun ensure(retry: Boolean = false) {
        if (!choices.blockAds || job?.isActive == true) return
        val t = now()
        if (filter != null && isFresh(_status.value.checkedAt, t)) return
        if (!retry && lastTry?.let { t - it in 0 until RETRY_MS } == true) return
        lastTry = t
        job = scope.launch {
            try {
                ready()
                withContext(io) {
                    if (filter == null) load()
                    if (filter == null || !isFresh(_status.value.checkedAt, now())) refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("ad lists: ${e.javaClass.simpleName}")
                _status.update { it.copy(failed = true) }
            } finally {
                _status.update { it.copy(working = false) }
            }
        }
    }

    private fun isFresh(checkedAt: Long?, t: Long) = checkedAt != null && t - checkedAt in 0 until REFRESH_MS

    // ---------------------------------------------------------------- lists on the phone

    private val saved get() = File(dir, "filter.bin")
    private val notes get() = File(dir, "lists.properties")

    private fun readNotes() = Properties().apply {
        runCatching { notes.inputStream().use { load(it) } }
    }

    private fun load() {
        val texts = lists.mapNotNull { l -> File(dir, l.file).takeIf { it.isFile } }
        if (texts.isEmpty()) return
        // The fast copy is refused when it is damaged or an app update changed the engine.
        filter = saved.takeIf { it.isFile }?.let { f -> runCatching { AdFilter.fromSaved(f.readBytes()) }.getOrNull() } ?: build()
        val checkedAt = readNotes().getProperty("checkedAt")?.toLongOrNull()
        if (filter != null) _status.update { it.copy(checkedAt = checkedAt) }
    }

    private fun build(): AdFilter? {
        val texts = lists.mapNotNull { l -> runCatching { File(dir, l.file).readText() }.getOrNull() }
        if (texts.isEmpty()) return null
        val built = AdFilter.fromLists(texts)
        runCatching { write(saved, built.save()) }
        return built
    }

    private suspend fun refresh() {
        if (!isOnline()) {
            lastTry = null // no attempt was made: the next page tries again
            _status.update { it.copy(failed = filter == null) }
            return
        }
        _status.update { it.copy(working = true, failed = false) }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder for the ad lists")
        val known = readNotes()
        var changed = false
        var failure: Exception? = null
        for (l in lists) {
            val file = File(dir, l.file)
            val old = if (!file.isFile) null else PlaylistValidators(known.getProperty("${l.file}.etag"), known.getProperty("${l.file}.modified"))
            try {
                val got = download(l.url, old)
                got.text?.let {
                    // First, so that a crash in between can't leave an old copy that looks current.
                    saved.delete()
                    write(file, it.toByteArray())
                    changed = true
                }
                fun note(key: String, v: String?) { if (v == null) known.remove(key) else known.setProperty(key, v) }
                note("${l.file}.etag", got.validators.etag)
                note("${l.file}.modified", got.validators.lastModified)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e // the other list may still work
            }
        }
        if (changed || filter == null) build()?.let { filter = it }
        if (failure == null) known.setProperty("checkedAt", now().toString())
        write(notes, java.io.ByteArrayOutputStream().also { known.store(it, null) }.toByteArray())
        failure?.let { throw it }
        _status.update { it.copy(checkedAt = now()) }
        log("ad lists ${if (changed) "updated" else "still current"}")
    }

    private fun write(to: File, bytes: ByteArray) {
        val tmp = File(dir, to.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(to)) throw IOException("couldn't save ${to.name}")
    }

    // ---------------------------------------------------------------- questions from the Browser

    /** The filter to use for a page at [pageUrl]; null while blocking is off for it. */
    private fun filterFor(pageUrl: String?): AdFilter? {
        val f = filter ?: return null
        if (!choices.blockAds || pageUrl == null || leavesAlone(pageUrl)) return null
        return f.takeUnless { AdRules.siteOf(pageUrl) in choices.sitesWithAds }
    }

    /** Whether the page at [pageUrl] may not have [url]. Any thread; fast. */
    fun blocks(url: String, pageUrl: String?, kind: WebRequestKind): Boolean =
        filterFor(pageUrl)?.takeUnless { leavesAlone(url) }?.shouldBlock(url, pageUrl!!, kind) == true

    /** What to hide in a frame at [frameUrl] of the page at [pageUrl]. Not on the main thread. */
    fun pageRules(frameUrl: String, pageUrl: String?): PageRules? =
        filterFor(pageUrl)?.takeUnless { leavesAlone(frameUrl) }?.pageRules(frameUrl)

    fun hideFor(classes: List<String>, ids: List<String>, exceptions: List<String>, pageUrl: String?): List<String> =
        filterFor(pageUrl)?.hideFor(classes, ids, exceptions).orEmpty()

    companion object {
        val LISTS = listOf(
            FilterList("easylist.txt", "https://easylist.to/easylist/easylist.txt"),
            FilterList("easyprivacy.txt", "https://easylist.to/easylist/easyprivacy.txt"),
        )
        const val REFRESH_MS = 4 * 24 * 60 * 60 * 1000L
        const val RETRY_MS = 15 * 60 * 1000L
    }
}

/** What is asked of the lists, and what never is. */
object AdRules {
    /** The site a choice counts for: its host without "www.". */
    fun siteOf(url: String): String? = VideoDetection.host(url)

    /**
     * A request that may be the video the person came for. The app must see and keep every one of
     * these, whatever a list says; only the hosts that video detection itself ignores as ads may go.
     */
    fun looksLikeVideo(url: String, headers: Map<String, String>): Boolean {
        if (Input.isMediaUrl(url) || Input.isSegment(url)) return true
        if (header(headers, "Range") != null) return true // how players read files
        val accept = header(headers, "Accept").orEmpty().lowercase()
        return listOf("video/", "audio/", "mpegurl", "dash+xml").any { it in accept } && "image/" !in accept
    }

    /** What kind of thing is asked for. WebView doesn't say, so its Accept header and the name tell. */
    fun kindOf(url: String, headers: Map<String, String>): WebRequestKind {
        if (looksLikeVideo(url, headers)) return WebRequestKind.MEDIA
        val accept = header(headers, "Accept").orEmpty().lowercase()
        return when {
            accept.startsWith("text/html") -> WebRequestKind.FRAME
            accept.startsWith("text/css") -> WebRequestKind.STYLESHEET
            accept.startsWith("image/") -> WebRequestKind.IMAGE
            else -> when (url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
                "js", "mjs" -> WebRequestKind.SCRIPT
                "css" -> WebRequestKind.STYLESHEET
                "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico" -> WebRequestKind.IMAGE
                "woff", "woff2", "ttf", "otf" -> WebRequestKind.FONT
                "json", "xml" -> WebRequestKind.FETCH
                else -> WebRequestKind.UNKNOWN
            }
        }
    }

    /** Whether to refuse a page's request. The page itself is never asked about here. */
    fun refuses(blocker: AdBlocker, url: String, headers: Map<String, String>, pageUrl: String?): Boolean {
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
        val kind = kindOf(url, headers)
        if (kind == WebRequestKind.MEDIA && !VideoDetection.isAdHost(url)) return false
        // A player inside another site's page: its own frame is what counts.
        if (listOf("Referer", "Origin").any { h -> header(headers, h)?.let(blocker.leavesAlone) == true }) return false
        return blocker.blocks(url, pageUrl, kind)
    }

    private fun header(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}
