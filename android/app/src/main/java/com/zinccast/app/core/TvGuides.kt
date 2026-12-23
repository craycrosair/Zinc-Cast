package com.zinccast.app.core

import android.util.Log
import com.zinccast.core.GuideChannel
import com.zinccast.core.GuideWanted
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
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Properties
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One programme of a channel. Times are milliseconds since 1970. */
data class Programme(val startMs: Long, val endMs: Long, val title: String)

/** The programmes of one playlist's channels for the next day and a half. */
class Guide(val fetchedAt: Long, private val byChannel: Map<String, List<Programme>>) {
    val channels: Int get() = byChannel.size
    /** When most of it has run out. */
    val until: Long = byChannel.values.mapNotNull { it.lastOrNull()?.endMs }.sorted().let { if (it.isEmpty()) 0L else it[it.size / 2] }

    /** What is on at [now] and what follows; either can be missing. */
    fun at(c: LiveChannel, now: Long): Pair<Programme?, Programme?> {
        val list = byChannel[key(c)] ?: return null to null
        val i = list.indexOfFirst { it.endMs > now }
        if (i < 0) return null to null
        return if (list[i].startMs <= now) list[i] to list.getOrNull(i + 1) else null to list[i]
    }

    fun write(out: DataOutputStream) {
        out.writeInt(VERSION); out.writeLong(fetchedAt); out.writeInt(byChannel.size)
        for ((k, list) in byChannel) {
            out.writeUTF(k); out.writeInt(list.size)
            for (p in list) { out.writeLong(p.startMs); out.writeLong(p.endMs); out.writeUTF(p.title) }
        }
    }

    companion object {
        private const val VERSION = 1

        /** The channel's guide id, or its name if the playlist gives none. */
        fun key(c: LiveChannel): String = c.tvgId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { "i:$it" } ?: ("n:" + c.name.take(500))

        fun read(input: DataInputStream): Guide {
            if (input.readInt() != VERSION) throw IOException("another version")
            val at = input.readLong()
            return Guide(at, (0 until input.readInt()).associate {
                input.readUTF() to List(input.readInt()) { Programme(input.readLong(), input.readLong(), input.readUTF()) }
            })
        }

        /** [found] lists channels by their place in [wanted]. An earlier entry for a channel stays. */
        fun add(to: MutableMap<String, List<Programme>>, wanted: List<LiveChannel>, found: List<GuideChannel>) {
            for (g in found) {
                if (g.programmes.isEmpty()) continue
                val list = g.programmes.map { Programme(it.startMs, it.endMs, it.title) }
                for (i in g.channels) wanted.getOrNull(i.toInt())?.let { to.putIfAbsent(key(it), list) }
            }
        }
    }
}

/**
 * The TV guide (XMLTV) of the playlist on screen: "what is on now and next". The link comes from the
 * playlist itself or from the person. Many playlists have none; then nothing is fetched and nothing
 * is shown. Main thread, except where files and the network are used.
 */
class TvGuides(
    private val dir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val fetch: suspend (url: String, wanted: List<GuideWanted>, fromMs: Long, toMs: Long) -> List<GuideChannel>,
    private val isOnline: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { Log.i("ZincLive", it) },
) {
    /** [listed] is null until the playlist has been looked at for guide links. */
    data class Links(val own: String? = null, val listed: List<String>? = null) {
        val used: List<String> get() = own?.let { listOf(it) } ?: listed.orEmpty().take(MAX_LISTED)
    }

    data class State(val playlistId: String? = null, val guide: Guide? = null, val working: Boolean = false, val failed: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var channels: List<LiveChannel> = emptyList()
    private val lastTry = HashMap<String, Long>()
    private val notes: Properties by lazy {
        Properties().apply { runCatching { File(dir, "links.properties").inputStream().use { load(it) } } }
    }

    @Synchronized
    fun links(id: String): Links = Links(notes.getProperty("$id.own"), notes.getProperty("$id.listed")?.split('\n')?.filter { it.isNotEmpty() })

    /** What the playlist itself names, each time it was downloaded. Any thread. */
    fun setListed(id: String, urls: List<String>) = note("$id.listed", urls.joinToString("\n"))

    /** The person's own link, or null to go back to the playlist's. */
    fun setOwn(id: String, url: String?) {
        note("$id.own", url)
        lastTry.remove(id)
        val same = _state.value.playlistId == id
        scope.launch {
            withContext(io) { file(id).delete() }
            if (same) { val c = channels; _state.value = State(); open(id, c) }
        }
    }

    fun remove(id: String) {
        note("$id.own", null); note("$id.listed", null)
        if (_state.value.playlistId == id) close()
        scope.launch(io) { file(id).delete() }
    }

    @Synchronized
    private fun note(key: String, value: String?) {
        if (notes.getProperty(key) == value) return
        if (value == null) notes.remove(key) else notes.setProperty(key, value)
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "links.tmp")
            tmp.outputStream().use { notes.store(it, null) }
            if (!tmp.renameTo(File(dir, "links.properties"))) throw IOException("rename")
        }.onFailure { log("guide link not saved: ${it.javaClass.simpleName}") }
    }

    private fun file(id: String) = File(dir, "$id.guide")

    fun close() {
        job?.cancel(); job = null
        channels = emptyList()
        _state.value = State()
    }

    /** Shows the saved guide of playlist [id] and fetches a new one if it is due. Cheap to repeat. */
    fun open(id: String, channels: List<LiveChannel>) {
        val s = _state.value
        if (s.playlistId == id && job?.isActive == true && channels === this.channels) return
        this.channels = channels
        job?.cancel()
        if (s.playlistId != id) _state.value = State(id)
        val urls = links(id).used
        if (urls.isEmpty() || channels.isEmpty()) { _state.value = State(id); return }
        job = scope.launch {
            try {
                if (_state.value.guide == null) withContext(io) { read(id) }?.let { g -> _state.update { it.copy(guide = g) } }
                if (!due(id, _state.value.guide) || !isOnline()) return@launch
                lastTry[id] = now()
                _state.update { it.copy(working = true, failed = false) }
                val g = withContext(io) { download(urls, channels).also { save(id, it) } }
                _state.update { it.copy(guide = g) }
                log("guide: ${g.channels} of ${channels.size} channels")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("guide failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(failed = true) }
            } finally {
                if (_state.value.playlistId == id) _state.update { it.copy(working = false) }
            }
        }
    }

    private fun due(id: String, g: Guide?): Boolean {
        val t = now()
        if (lastTry[id]?.let { t - it in 0 until RETRY_MS } == true) return false
        return g == null || t - g.fetchedAt !in 0 until REFRESH_MS || (g.until - t < AHEAD_MS && t - g.fetchedAt > RETRY_MS)
    }

    private suspend fun download(urls: List<String>, channels: List<LiveChannel>): Guide {
        val t = now()
        val wanted = channels.map { GuideWanted(it.tvgId, it.name) }
        val found = LinkedHashMap<String, List<Programme>>()
        var failure: Exception? = null
        for (u in urls) {
            try {
                Guide.add(found, channels, fetch(u, wanted, t - BEFORE_MS, t + SPAN_MS))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
        }
        if (found.isEmpty()) failure?.let { throw it }
        return Guide(t, found)
    }

    private fun read(id: String): Guide? = file(id).takeIf { it.isFile }?.let { f ->
        runCatching { DataInputStream(GZIPInputStream(f.inputStream()).buffered()).use(Guide::read) }.getOrNull()
    }

    private fun save(id: String, g: Guide) {
        val tmp = File(dir, "$id.tmp")
        runCatching {
            dir.mkdirs()
            DataOutputStream(GZIPOutputStream(tmp.outputStream()).buffered()).use(g::write)
            if (!tmp.renameTo(file(id))) throw IOException("rename")
        }.onFailure { tmp.delete(); log("guide not saved: ${it.javaClass.simpleName}") }
    }

    companion object {
        private const val HOUR = 60 * 60 * 1000L
        const val REFRESH_MS = 12 * HOUR
        const val RETRY_MS = HOUR / 2
        private const val AHEAD_MS = 2 * HOUR
        private const val BEFORE_MS = 6 * HOUR
        private const val SPAN_MS = 36 * HOUR
        private const val MAX_LISTED = 2

        /** A guide link the core would fetch: public https, as for playlists. */
        fun isLink(text: String): Boolean = text.length <= 2048 &&
            runCatching { URI(text.trim()).let { it.scheme.equals("https", true) && !it.host.isNullOrEmpty() } }.getOrDefault(false)
    }
}

/** The guide in words. */
object GuideText {
    /** "News at Six · 20:00 Film", or "20:00 Film" while nothing is on. [clock] writes a time of day. */
    fun line(onNow: Programme?, next: Programme?, clock: (Long) -> String): String? =
        listOfNotNull(onNow?.title, next?.let { "${clock(it.startMs)} ${it.title}" }).joinToString(" · ").ifEmpty { null }

    /** For the screen reader. */
    fun spoken(onNow: Programme?, next: Programme?, clock: (Long) -> String): String? =
        listOfNotNull(onNow?.let { "now ${it.title}" }, next?.let { "at ${clock(it.startMs)} ${it.title}" }).joinToString(", ").ifEmpty { null }

    /** The state of a playlist's guide, for its options. */
    fun summary(links: TvGuides.Links, s: TvGuides.State, now: Long): String = when {
        links.used.isEmpty() -> "This playlist names none. You can add a link."
        s.working -> "Getting the guide…"
        s.guide != null && s.guide.channels == 0 -> "The guide has none of these channels"
        s.guide != null -> "${PlaylistText.count(s.guide.channels)} · ${PlaylistText.updated(s.guide.fetchedAt, now)}"
        s.failed -> "The guide couldn't be loaded"
        links.own != null -> "Your link"
        else -> "From the playlist"
    }
}
