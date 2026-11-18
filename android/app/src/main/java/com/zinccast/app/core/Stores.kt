package com.zinccast.app.core

import android.content.Context
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Channel
import com.zinccast.app.model.Playlist
import com.zinccast.app.model.Shortcut
import com.zinccast.app.model.Visit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The user's own data: shortcuts, recently visited pages, cast history and the IPTV playlist.
 * Nothing here is bundled content except the four first-launch website shortcuts approved for
 * Home/New Tab (decision 1). Loaded once off the main thread during boot ([warmUp]); mutated on
 * the main thread afterwards.
 */
class Stores(context: Context) {
    private val app = context.applicationContext
    private val sp = app.getSharedPreferences("zinc_stores", Context.MODE_PRIVATE)
    private val playlistFile = File(app.filesDir, "playlist.json")
    private val listeners = mutableListOf<() -> Unit>()

    @Volatile var shortcuts: List<Shortcut> = emptyList(); private set
    @Volatile var history: List<Visit> = emptyList(); private set
    @Volatile var casts: List<CastRecord> = emptyList(); private set
    @Volatile var playlist: Playlist? = null; private set

    fun warmUp() {
        shortcuts = if (sp.contains(K_SHORTCUTS)) readShortcuts() else DEFAULT_SHORTCUTS
        history = readArray(K_HISTORY) { Visit(it.getString("t"), it.getString("u"), it.getLong("a")) }
        casts = readArray(K_CASTS) {
            CastRecord(
                url = it.getString("u"), title = it.getString("t"), positionMs = it.optLong("p"),
                durationMs = if (it.has("d")) it.getLong("d") else null, at = it.getLong("a"),
                tvName = it.optString("tv").ifEmpty { null },
            )
        }
        playlist = runCatching { readPlaylist() }.getOrNull()
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Listeners update views, so they always run on the main thread, whoever saved. */
    private fun changed() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) listeners.forEach { it() }
        else main.post { listeners.forEach { it() } }
    }

    // ------------------------------------------------------------------ shortcuts
    fun addShortcut(s: Shortcut) {
        if (shortcuts.any { it.url.equals(s.url, ignoreCase = true) }) return
        shortcuts = shortcuts + s; saveShortcuts()
    }
    fun removeShortcut(s: Shortcut) { shortcuts = shortcuts - s; saveShortcuts() }
    private fun saveShortcuts() {
        val a = JSONArray(); shortcuts.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url)) }
        sp.edit().putString(K_SHORTCUTS, a.toString()).apply(); changed()
    }
    private fun readShortcuts() = readArray(K_SHORTCUTS) { Shortcut(it.getString("t"), it.getString("u")) }

    // ------------------------------------------------------------------ history
    fun recordVisit(title: String, url: String) {
        if (!url.startsWith("http")) return
        val v = Visit(title.ifBlank { url }, url, System.currentTimeMillis())
        history = (listOf(v) + history.filterNot { it.url == url }).take(MAX_HISTORY)
        val a = JSONArray(); history.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("a", it.at)) }
        sp.edit().putString(K_HISTORY, a.toString()).apply(); changed()
    }

    // ------------------------------------------------------------------ cast history
    fun recordCast(r: CastRecord) {
        casts = (listOf(r) + casts.filterNot { it.url == r.url }).take(MAX_CASTS)
        val a = JSONArray()
        casts.forEach {
            val o = JSONObject().put("u", it.url).put("t", it.title).put("p", it.positionMs).put("a", it.at)
            it.durationMs?.let { d -> o.put("d", d) }; it.tvName?.let { tv -> o.put("tv", tv) }
            a.put(o)
        }
        sp.edit().putString(K_CASTS, a.toString()).apply(); changed()
    }

    /** Most recent unfinished cast within 48 h (featured "Resume" slot, decision 6). */
    fun resumeCandidate(now: Long = System.currentTimeMillis()): CastRecord? =
        casts.firstOrNull { it.isUnfinished && now - it.at <= 48L * 3600_000L }

    // ------------------------------------------------------------------ playlist
    fun savePlaylist(p: Playlist?) {
        playlist = p
        if (p == null) { playlistFile.delete(); changed(); return }
        val a = JSONArray()
        p.channels.forEach {
            val o = JSONObject().put("n", it.name).put("u", it.url).put("f", it.favorite)
            it.group?.let { g -> o.put("g", g) }; it.logo?.let { l -> o.put("l", l) }
            a.put(o)
        }
        val tmp = File(playlistFile.path + ".tmp")
        tmp.writeText(JSONObject().put("src", p.sourceUrl).put("at", p.importedAt).put("ch", a).toString())
        tmp.renameTo(playlistFile)
        changed()
    }

    fun toggleFavorite(c: Channel) {
        val p = playlist ?: return
        savePlaylist(p.copy(channels = p.channels.map { if (it.url == c.url && it.name == c.name) it.copy(favorite = !it.favorite) else it }))
    }

    private fun readPlaylist(): Playlist? {
        if (!playlistFile.exists()) return null
        val o = JSONObject(playlistFile.readText()); val a = o.getJSONArray("ch")
        val list = (0 until a.length()).map { i ->
            val c = a.getJSONObject(i)
            Channel(c.getString("n"), c.getString("u"), c.optString("g").ifEmpty { null }, c.optString("l").ifEmpty { null }, c.optBoolean("f"))
        }
        return Playlist(o.getString("src"), list, o.getLong("at"))
    }

    // ------------------------------------------------------------------ privacy
    /** Clears browsing history and cast history. Shortcuts and the playlist are the user's setup and stay. */
    fun clearBrowsingData() {
        history = emptyList(); casts = emptyList()
        sp.edit().remove(K_HISTORY).remove(K_CASTS).apply(); changed()
    }

    private fun <T> readArray(key: String, f: (JSONObject) -> T): List<T> = runCatching {
        val a = JSONArray(sp.getString(key, "[]")); (0 until a.length()).map { f(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    companion object {
        private const val K_SHORTCUTS = "shortcuts"
        private const val K_HISTORY = "history"
        private const val K_CASTS = "casts"
        private const val MAX_HISTORY = 50
        private const val MAX_CASTS = 20

        /** First-launch website shortcuts drawn on the approved H1/H5/N1 frames. Editable. */
        val DEFAULT_SHORTCUTS = listOf(
            Shortcut("YouTube", "https://m.youtube.com"),
            Shortcut("Vimeo", "https://vimeo.com"),
            Shortcut("Internet Archive", "https://archive.org/details/movies"),
            Shortcut("Dailymotion", "https://www.dailymotion.com"),
        )
    }
}
