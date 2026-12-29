package com.zinccast.app.core

import android.content.SharedPreferences
import androidx.core.content.edit
import com.zinccast.app.ZincApplication
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Shortcut
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.PlayerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One file with the person's own setup: playlists with their favourites, shortcuts, playback
 * positions, recent casts and settings. Android's own backup stays off (the data is private), so this
 * file is the only way to a new phone or past an uninstall; the person decides where it goes.
 *
 * It holds playlist links as they are, and those can carry a password: the screen says so first.
 * Left out: browsing history, cookies, folders and files the app was allowed to open, and TVs.
 *
 * Restoring adds to what is there and never deletes: a playlist that is already here keeps its
 * channels and gains favourites, positions keep the newer one, settings are taken over. The file is
 * untrusted, so every part is bounded and checked as if it had been typed in.
 */
class Backup(private val app: ZincApplication) {

    class Restored(val playlists: Int, val favourites: Int, val shortcuts: Int, val positions: Int,
        /** Titles of playlists that couldn't be added (the limit of 20, or damaged). */
        val left: List<String>)

    /** Not a backup, or one this version can't read. The message is for the person. */
    class NotABackup(message: String) : IOException(message)

    private val positions = PlaybackMemory.shared(app)

    // ---------------------------------------------------------------- save

    suspend fun save(out: OutputStream) = withContext(app.liveWriter) {
        app.liveReady.await()
        positions.load()
        ZipOutputStream(out.buffered()).use { zip ->
            val lists = JSONArray()
            app.live.store.playlists().forEachIndexed { i, r ->
                val o = JSONObject().put("id", r.id).put("title", r.title).put("at", r.addedAt)
                    .put("fav", JSONArray(r.favorites.map(::hex)))
                app.guides.links(r.id).own?.let { o.put("guide", it) }
                if (r.kind == PlaylistKind.URL) o.put("url", r.url)
                else {
                    // An imported file is not on the web: its channels go along.
                    o.put("file", r.fileName ?: "playlist.m3u")
                    val name = "channels-$i.bin"
                    zip.putNextEntry(ZipEntry(name))
                    val copied = app.live.cache.copyTo(r.id, zip)
                    zip.closeEntry()
                    if (copied) o.put("channels", name)
                }
                lists.put(o)
            }
            val root = JSONObject().put("zincCastBackup", VERSION).put("at", System.currentTimeMillis()).put("playlists", lists)
                .put("shortcuts", JSONArray(app.stores.shortcuts.map { JSONObject().put("t", it.title).put("u", it.url) }))
                .put("ownShortcuts", true)
                .put("casts", JSONArray(app.stores.casts.map(Stores::castJson)))
                .put("settings", settings(app.prefs.file, ZincPrefs.BACKED_UP))
                .put("player", settings(PlayerSettings(app).file, PlayerSettings.BACKED_UP))
            zip.putNextEntry(ZipEntry(POSITIONS)); zip.write(positions.snapshot().toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry(MAIN)); zip.write(root.toString().toByteArray()); zip.closeEntry()
        }
    }

    private fun settings(from: SharedPreferences, keys: Map<String, Any>) = JSONObject().apply {
        val all = from.all
        for (k in keys.keys) when (val v = all[k]) {
            is Set<*> -> put(k, JSONArray(v))
            null -> Unit
            else -> put(k, v)
        }
    }

    // ---------------------------------------------------------------- restore

    suspend fun restore(input: InputStream): Restored {
        val dir = File(app.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            val root = withContext(Dispatchers.IO) { unpack(input, dir); header(dir) }
            app.liveReady.await()
            val left = ArrayList<String>()
            var playlists = 0; var favourites = 0
            withContext(app.liveWriter) {
                root.objects("playlists").take(MAX_PLAYLISTS * 2).forEach { o ->
                    val title = o.optString("title").trim().take(60).ifEmpty { "Playlist" }
                    val added = runCatching { playlist(o, title, dir) }.getOrNull()
                    if (added == null) left += title else { if (added.first) playlists++; favourites += added.second }
                }
            }
            val gained = withContext(Dispatchers.IO) { positions.load(); restorePositions(File(dir, POSITIONS)) }
            val shortcuts = root.objects("shortcuts").take(500).mapNotNull { o ->
                val url = o.optString("u")
                if (Input.isValidHttpUrl(url)) Shortcut(o.optString("t").take(200).ifBlank { url }, url) else null
            }.let { if (root.optBoolean("ownShortcuts")) it else it - Stores.EXAMPLES }
            val casts = root.objects("casts").take(100).mapNotNull { o ->
                runCatching { Stores.castOf(o) }.getOrNull()?.takeIf { Input.isValidHttpUrl(it.url) || it.url.startsWith("content://media/") }
            }
            val addedShortcuts = withContext(Dispatchers.Main) {
                takeOver(app.prefs.file, ZincPrefs.BACKED_UP, root.optJSONObject("settings"))
                takeOver(PlayerSettings(app).file, PlayerSettings.BACKED_UP, root.optJSONObject("player"))
                app.stores.addRestored(shortcuts, casts)
            }
            return Restored(playlists, favourites, addedShortcuts, gained, left)
        } finally {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { dir.deleteRecursively() }
        }
    }

    private fun unpack(input: InputStream, dir: File) {
        var budget = MAX_TOTAL
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = try { zip.nextEntry } catch (x: IOException) { throw NotABackup(DAMAGED) } ?: break
                if (e.name != MAIN && e.name != POSITIONS && !CHANNELS.matches(e.name)) continue
                File(dir, e.name).outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = try { zip.read(buffer) } catch (x: IOException) { throw NotABackup(DAMAGED) }
                        if (n < 0) break
                        budget -= n
                        if (budget < 0) throw NotABackup("This file is too large to be a Zinc Cast backup.")
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
    }

    private fun header(dir: File): JSONObject {
        val f = File(dir, MAIN)
        val root = f.takeIf { it.isFile && it.length() <= MAX_MAIN }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val version = root?.optInt("zincCastBackup") ?: 0
        if (root == null || version < 1) throw NotABackup("This isn't a Zinc Cast backup.")
        if (version > VERSION) throw NotABackup("This backup was made by a newer version of Zinc Cast. Update the app first.")
        return root
    }

    /** Whether the playlist is new here, and how many favourites it gained. Null: it couldn't be added. */
    private fun playlist(o: JSONObject, title: String, dir: File): Pair<Boolean, Int>? {
        val store = app.live.store
        val url = o.optString("url").ifEmpty { null }
        val file = if (url == null) o.optString("file").take(200).ifEmpty { return null } else null
        val here = store.playlists().firstOrNull { if (url != null) it.url == url else it.kind == PlaylistKind.FILE && it.fileName == file && it.title == title }
        val id = here?.id ?: add(o, url, file, title, dir) ?: return null
        val record = store.playlist(id) ?: return null
        val known = record.favorites.toHashSet()
        val before = known.size
        val a = o.optJSONArray("fav")
        for (i in 0 until (a?.length() ?: 0)) { if (known.size >= FAV_CAP) break; key(a!!.optString(i))?.let { known += it } }
        if (known.size > before) store.commit(record.copy(favorites = known.sorted()))
        val guide = o.optString("guide")
        if (TvGuides.isLink(guide) && app.guides.links(id).own == null) app.guides.setOwn(id, guide)
        return (here == null) to (known.size - before)
    }

    private fun add(o: JSONObject, url: String?, file: String?, title: String, dir: File): String? {
        val store = app.live.store
        if (store.playlists().size >= MAX_PLAYLISTS) return null
        val at = o.optLong("at", System.currentTimeMillis())
        val id = store.reserveId()
        val source = PlaylistSource(id, title, url ?: "file-import:$id")
        if (file != null) {
            val old = o.optString("id").takeIf { PLAYLIST_ID.matches(it) } ?: return null
            val packed = o.optString("channels").takeIf { CHANNELS.matches(it) } ?: return null
            val lone = File(dir, "lone").apply { deleteRecursively(); mkdirs() }
            if (!File(dir, packed).renameTo(File(lone, "$old.bin"))) return null
            val snapshot = FilePlaylistCache(lone).read(PlaylistSource(old, title, "file-import:$old")) ?: return null
            app.live.cache.write(source, snapshot, CacheMeta(1, title, file, at))
        }
        val made = store.create(if (url != null) PlaylistKind.URL else PlaylistKind.FILE, url, file, title, at, id)
        if (made is CreateResult.Committed) return id
        if (file != null) app.live.cache.delete(source)
        return null
    }

    private fun restorePositions(f: File): Int {
        if (!f.isFile || f.length() > MAX_MAIN) return 0
        val n = positions.merge(f.readText())
        if (n > 0) positions.snapshotWithGeneration().let { (json, generation) -> positions.write(json, generation) }
        return n
    }

    /** Only settings this version knows, and only in the form it expects. */
    private fun takeOver(to: SharedPreferences, keys: Map<String, Any>, from: JSONObject?) {
        if (from == null) return
        to.edit {
            for ((k, like) in keys) {
                val v = from.opt(k) ?: continue
                when {
                    like is Boolean && v is Boolean -> putBoolean(k, v)
                    like is Int && v is Number -> putInt(k, v.toInt())
                    like is String && v is String && v.length <= 2_000 -> putString(k, v)
                    like is Set<*> && v is JSONArray -> putStringSet(k, (0 until minOf(v.length(), 1_000)).map { v.optString(it).take(300) }.toSet())
                }
            }
        }
    }

    private fun JSONObject.objects(key: String): List<JSONObject> =
        optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()

    companion object {
        private const val VERSION = 1
        private const val MAIN = "backup.json"
        private const val POSITIONS = "positions.json"
        private val CHANNELS = Regex("channels-\\d{1,3}\\.bin")
        private const val MAX_MAIN = 64L * 1024 * 1024
        private const val MAX_TOTAL = 512L * 1024 * 1024
        private const val DAMAGED = "This file is damaged or isn't a Zinc Cast backup."

        private fun hex(k: FavKey) = "%016x%016x".format(k.hi, k.lo)
        private fun key(s: String): FavKey? = if (s.length != 32) null else runCatching {
            FavKey(s.substring(0, 16).toULong(16).toLong(), s.substring(16).toULong(16).toLong())
        }.getOrNull()
    }
}
