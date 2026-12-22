package com.zinccast.app.core

import android.content.Context
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Shortcut
import com.zinccast.app.model.Visit
import org.json.JSONArray
import org.json.JSONObject

/**
 * The user's own data: shortcuts, recently visited pages and cast history. Live playlists live in
 * `LiveStorage` (UserPlaylists.kt).
 * Nothing here is bundled content except the four first-launch website shortcuts approved for
 * Home/New Tab (decision 1). Loaded once off the main thread during boot ([warmUp]); mutated on
 * the main thread afterwards.
 */
class Stores(context: Context) {
    private val app = context.applicationContext
    private val sp = app.getSharedPreferences("zinc_stores", Context.MODE_PRIVATE)
    private val listeners = mutableListOf<() -> Unit>()

    @Volatile var shortcuts: List<Shortcut> = emptyList(); private set
    @Volatile var history: List<Visit> = emptyList(); private set
    @Volatile var casts: List<CastRecord> = emptyList(); private set

    fun warmUp() {
        shortcuts = if (sp.contains(K_SHORTCUTS)) readShortcuts() else DEFAULT_SHORTCUTS
        history = readArray(K_HISTORY) { Visit(it.getString("t"), it.getString("u"), it.getLong("a")) }
        casts = readArray(K_CASTS) {
            CastRecord(
                url = it.getString("u"), title = it.getString("t"), positionMs = it.optLong("p"),
                durationMs = if (it.has("d")) it.getLong("d") else null, at = it.getLong("a"),
                tvName = it.optString("tv").ifEmpty { null }, needsHeaders = it.optBoolean("h"),
            )
        }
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
        saveHistory()
    }
    private fun saveHistory() {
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
            if (it.needsHeaders) o.put("h", true)
            a.put(o)
        }
        sp.edit().putString(K_CASTS, a.toString()).apply(); changed()
    }

    /** Most recent unfinished cast within 48 h (featured "Resume" slot, decision 6). */
    fun resumeCandidate(now: Long = System.currentTimeMillis()): CastRecord? =
        casts.firstOrNull { it.isUnfinished && now - it.at <= 48L * 3600_000L }

    // ------------------------------------------------------------------ privacy
    /**
     * Clears visited-sites history in memory, notifies listeners, and returns the previous history
     * snapshot so callers can restore it with [restoreHistory] if [commitClearedHistory] fails.
     * Unlike [clearBrowsingData], this leaves cast history, shortcuts, playlists, cookies and
     * WebView data untouched. Main thread only; performs no disk write (pair with
     * [commitClearedHistory] on a worker thread).
     */
    fun clearHistory(): List<Visit> {
        val previous = history
        history = emptyList()
        changed()
        return previous
    }

    /**
     * Restores a previously captured visited-sites history snapshot on the main thread after
     * [commitClearedHistory] fails, keeping any newer visits ahead of [previous] and capping at
     * [MAX_HISTORY], then notifies listeners. Saves it again: a failed commit has already taken it
     * out of the preferences in memory, so the next save of anything else would drop it from the disk.
     */
    fun restoreHistory(previous: List<Visit>) {
        history = HistoryClear.merge(history, previous, MAX_HISTORY)
        saveHistory()
    }

    /**
     * Persists the cleared visited-sites history to SharedPreferences using `commit()` for
     * durability, leaving cast history ([K_CASTS]) and shortcuts untouched. Unlike
     * [commitClearedBrowsingData], only [K_HISTORY] is removed. Call on a worker thread.
     */
    fun commitClearedHistory(): Boolean = sp.edit().remove(K_HISTORY).commit()

    /**
     * Clears both visited-sites history and cast history in memory and notifies listeners (for
     * Settings › Clear browsing data; pair with WebView clearing and [commitClearedBrowsingData]).
     * Shortcuts and playlists are the user's setup and stay. Unlike [clearHistory], this also
     * wipes cast history. Main thread only; performs no disk write.
     */
    fun clearBrowsingData() {
        history = emptyList(); casts = emptyList()
        changed()
    }

    /**
     * Persists the cleared browsing history and cast history to SharedPreferences using `commit()`
     * for durability (unlike [commitClearedHistory], which removes only [K_HISTORY]). Call on a
     * worker thread.
     */
    fun commitClearedBrowsingData(): Boolean =
        sp.edit().remove(K_HISTORY).remove(K_CASTS).commit()

    /** Whether a browsing-data clear started and has not yet completed durably. */
    val isClearPending: Boolean
        get() = sp.getBoolean(K_CLEAR_PENDING, false)

    /**
     * Persists or removes the clear-pending marker using `commit()` for durability (removes the key
     * when [pending] is false). Call on a worker thread.
     */
    fun setClearPending(pending: Boolean): Boolean =
        sp.edit().apply {
            if (pending) putBoolean(K_CLEAR_PENDING, true) else remove(K_CLEAR_PENDING)
        }.commit()

    private fun <T> readArray(key: String, f: (JSONObject) -> T): List<T> = runCatching {
        val a = JSONArray(sp.getString(key, "[]")); (0 until a.length()).map { f(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    companion object {
        private const val K_SHORTCUTS = "shortcuts"
        private const val K_HISTORY = "history"
        private const val K_CASTS = "casts"
        private const val K_CLEAR_PENDING = "clearPending"
        private const val MAX_HISTORY = 50
        private const val MAX_CASTS = 20

        /** First-launch website shortcuts drawn on the approved H1/H5/N1 frames. Editable. */
        val DEFAULT_SHORTCUTS = listOf(
            Shortcut("Vimeo", "https://vimeo.com"),
            Shortcut("Internet Archive", "https://archive.org/details/movies"),
            Shortcut("Dailymotion", "https://www.dailymotion.com"),
        )
    }
}
