package com.zinccast.app.player

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What a video is remembered by. A file on this phone: its address. One from another app, whose
 * address can change from one opening to the next: its name and size ([know]). A website's: its link
 * without the parts that only let you in for a while ([lasting]).
 */
object PlaybackKeys {
    private val files = ConcurrentHashMap<String, String>()

    /** The file at [url] is called [name] and has [size] bytes: from now on it goes by those. */
    fun know(url: String, name: String, size: Long) {
        if (files.size >= 500) files.clear() // learned again when it is opened again
        files[url] = "file:$size:$name"
    }

    fun knows(url: String): Boolean = files.containsKey(url)

    /** The first 32 lower-case hex digits of the SHA-256 of what [url] is remembered by. */
    fun of(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((files[url] ?: lasting(url)).toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(32)
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            sb.append(HEX_CHARS[b ushr 4])
            sb.append(HEX_CHARS[b and 0x0F])
        }
        return sb.toString()
    }

    /** [url] without a pass that expires (a token, a signature, a time) and without a "#t=12". */
    fun lasting(url: String): String {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return url
        val whole = url.substringBefore('#')
        val query = whole.substringAfter('?', "").ifEmpty { return whole }
        val parts = query.split('&')
        val names = parts.map { it.substringBefore('=').lowercase(Locale.ROOT) }
        // Short names mean something else on other sites; beside their partner they are a signed link's.
        val azure = "sig" in names && "se" in names
        val nginx = "st" in names && "e" in names
        val kept = parts.filterIndexed { i, _ ->
            val n = names[i]
            !(n in PASSES || n.startsWith("x-amz-") || n.startsWith("x-goog-") || azure && n in AZURE || nginx && (n == "st" || n == "e"))
        }
        val address = whole.substringBefore('?')
        return if (kept.isEmpty()) address else address + "?" + kept.joinToString("&")
    }

    private val PASSES = setOf(
        "token", "access_token", "auth", "auth_key", "auth_token", "authorization", "jwt", "sig", "sign", "signature",
        "expires", "expire", "expiry", "exp", "expiration", "hdnts", "hdnea", "hdntl", "__token__", "policy",
        "key-pair-id", "googleaccessid", "awsaccesskeyid", "validfrom", "validto", "nonce", "session", "sessionid", "session_id",
    )
    private val AZURE = setOf("st", "se", "sp", "sv", "sr", "spr", "skoid", "sktid", "skt", "ske", "sks", "skv")
    private const val HEX_CHARS = "0123456789abcdef"
}

sealed class SubtitleChoice {
    object Off : SubtitleChoice()
    data class Embedded(val language: String?, val label: String?) : SubtitleChoice()
    data class Imported(val id: String) : SubtitleChoice()

    fun encode(): String = when (this) {
        Off -> "off"
        is Embedded -> {
            val langPart = language?.replace(":", "") ?: ""
            // decode() splits at the first ':' only, so the label may keep its own colons.
            val labelPart = label ?: ""
            "emb:$langPart:$labelPart"
        }
        is Imported -> "imp:$id"
    }

    companion object {
        fun decode(s: String?): SubtitleChoice? {
            if (s.isNullOrBlank()) return null
            val trimmed = s.trim()
            if (trimmed == "off") return Off
            if (trimmed.startsWith("imp:")) {
                val id = trimmed.removePrefix("imp:")
                return if (id.isEmpty()) null else Imported(id)
            }
            if (trimmed.startsWith("emb:")) {
                val rest = trimmed.removePrefix("emb:")
                val colon = rest.indexOf(':')
                return if (colon < 0) {
                    Embedded(rest.ifEmpty { null }, null)
                } else {
                    val lang = rest.substring(0, colon).ifEmpty { null }
                    val label = rest.substring(colon + 1).ifEmpty { null }
                    Embedded(lang, label)
                }
            }
            return null
        }
    }
}

data class ItemMemory(
    val positionMs: Long,
    val durationMs: Long,
    val audioLanguage: String?,
    val subtitle: SubtitleChoice?,
    val subtitleOffsetMs: Long,
    val updatedAt: Long,
    /** The file's own name for the sound ([TrackOption.id]): a film can have two in one language. */
    val audioId: String? = null,
    /** The same for a subtitle track inside the file. */
    val textId: String? = null,
    /**
     * Watched to the end, on the phone or a TV, and not started since. [positionMs] is 0 then, as it is
     * for a video that was only just opened. False for what was remembered before this was written down.
     */
    val finished: Boolean = false,
) {
    companion object {
        /** [audioId] of a video whose sound the TV was asked to pick by itself. */
        const val BY_TV = "tv"
    }
}

object ResumePolicy {
    const val MIN_MS = 5_000L

    fun endWindowMs(durationMs: Long): Long = maxOf(30_000L, durationMs / 20)

    fun shouldResume(positionMs: Long, durationMs: Long): Boolean =
        positionMs > MIN_MS && (durationMs <= 0 || positionMs < durationMs - endWindowMs(durationMs))

    fun isFinished(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && positionMs >= durationMs - endWindowMs(durationMs)
}

/**
 * Bounded LRU per-item playback memory and track language preferences backed by an atomic JSON file.
 *
 * Disk I/O ([load], [write]) must run on a worker thread; [get], [put], [forget], preference
 * accessors and [snapshot]/[snapshotWithGeneration] are main-thread safe and do not block on disk writes.
 */
class PlaybackMemory(
    private val file: File,
    private val maxEntries: Int = 1_000,
) {
    private val lock = Any()
    private val items = LinkedHashMap<String, ItemMemory>(16, 0.75f, true)
    private val audioLanguages = ArrayList<String>(2)
    private var textLanguage: String? = null
    private var loaded = false
    private var generation = 0L
    private var lastWrittenGeneration = -1L

    val isLoaded: Boolean
        get() = synchronized(lock) { loaded }

    var preferredTextLanguage: String?
        get() = synchronized(lock) { textLanguage }
        set(value) {
            val norm = normaliseLanguage(value)
            synchronized(lock) {
                if (textLanguage != norm) {
                    textLanguage = norm
                    generation++
                }
            }
        }

    /** Worker thread only: loads persisted state once; subsequent calls are no-ops. */
    fun load() {
        synchronized(lock) {
            if (loaded) return
        }
        val parsed = readFromDisk()
        synchronized(lock) {
            if (loaded) return
            if (parsed != null) {
                if (audioLanguages.isEmpty()) {
                    for (lang in parsed.audio) {
                        if (audioLanguages.size >= MAX_AUDIO_PREFS) break
                        if (lang !in audioLanguages) audioLanguages.add(lang)
                    }
                }
                if (textLanguage == null) {
                    textLanguage = parsed.text
                }
                if (items.isEmpty()) {
                    for ((k, v) in parsed.items) {
                        items[k] = v
                    }
                } else {
                    val existing = LinkedHashMap(items)
                    items.clear()
                    for ((k, v) in parsed.items) {
                        items[k] = v
                    }
                    for ((k, v) in existing) {
                        items[k] = v
                    }
                }
                evictEldestLocked()
            }
            loaded = true
        }
    }

    fun get(key: String): ItemMemory? = synchronized(lock) { items[key] }

    fun put(key: String, m: ItemMemory) {
        synchronized(lock) {
            items[key] = m
            evictEldestLocked()
            generation++
        }
    }

    fun forget(key: String) {
        synchronized(lock) {
            if (items.remove(key) != null) {
                generation++
            }
        }
    }

    /**
     * Where a video was left, on this phone or on a TV. What was chosen for it stays. One that was
     * watched to the end begins at the start next time.
     */
    fun place(key: String, positionMs: Long, durationMs: Long, now: Long) {
        synchronized(lock) {
            val finished = ResumePolicy.isFinished(positionMs, durationMs)
            val at = if (finished) 0 else positionMs
            put(key, items[key]?.copy(positionMs = at, durationMs = durationMs, updatedAt = now, finished = finished)
                ?: ItemMemory(at, durationMs, null, null, 0, now, finished = finished))
        }
    }

    /** Forgets every video. The languages chosen last are a setting and stay. */
    fun clear() {
        synchronized(lock) {
            items.clear()
            generation++
        }
    }

    fun preferredAudioLanguages(): List<String> = synchronized(lock) { audioLanguages.toList() }

    fun notePreferredAudioLanguage(lang: String) {
        val norm = normaliseLanguage(lang) ?: return
        synchronized(lock) {
            audioLanguages.remove(norm)
            audioLanguages.add(0, norm)
            while (audioLanguages.size > MAX_AUDIO_PREFS) {
                audioLanguages.removeAt(audioLanguages.lastIndex)
            }
            generation++
        }
    }

    /** Puts back the languages from before a choice that came to nothing. */
    fun restoreLanguages(audio: List<String>, text: String?) {
        synchronized(lock) {
            audioLanguages.clear()
            audioLanguages.addAll(audio.take(MAX_AUDIO_PREFS))
            textLanguage = text
            generation++
        }
    }

    /**
     * Adds what another [snapshot] holds. For a video known here the newer entry stays. Imported
     * subtitle files don't travel with a snapshot, so a choice of one is dropped. Returns how many
     * entries were taken.
     */
    fun merge(json: String): Int {
        val other = parseStore(json) ?: return 0
        return synchronized(lock) {
            var taken = 0
            for ((k, m) in other.items) {
                if (k.length > 100 || (items[k]?.updatedAt ?: Long.MIN_VALUE) >= m.updatedAt) continue
                items[k] = if (m.subtitle is SubtitleChoice.Imported) m.copy(subtitle = null) else m
                taken++
            }
            // The eldest go first when there are too many, so put them back in order of age.
            val byAge = items.entries.map { it.key to it.value }.sortedBy { it.second.updatedAt }
            items.clear()
            byAge.forEach { (k, m) -> items[k] = m }
            evictEldestLocked()
            for (l in other.audio) if (audioLanguages.size < MAX_AUDIO_PREFS && l !in audioLanguages) audioLanguages.add(l)
            if (textLanguage == null) textLanguage = other.text
            generation++
            taken
        }
    }

    /** Worker thread only: everything as it is now, onto the disk. */
    fun save() {
        val (json, generation) = snapshotWithGeneration()
        write(json, generation)
    }

    fun snapshot(): String = snapshotWithGeneration().first

    fun snapshotWithGeneration(): Pair<String, Long> = synchronized(lock) {
        val gen = ++generation
        encodeJsonLocked() to gen
    }

    /**
     * Worker thread only: writes [json] atomically if [generation] is newer than the last
     * completed write.
     */
    @Synchronized
    fun write(json: String, generation: Long) {
        if (generation <= lastWrittenGeneration) return
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) return
        val tmp = if (parent != null) File(parent, "${file.name}.tmp") else File("${file.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(json.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    throw IOException("Atomic rename failed")
                }
            }
            lastWrittenGeneration = generation
        } catch (e: IOException) {
            tmp.delete()
            runCatching { Log.w(TAG, e.javaClass.simpleName) }
        }
    }

    private fun evictEldestLocked() {
        val limit = maxEntries.coerceAtLeast(0)
        val it = items.entries.iterator()
        while (items.size > limit && it.hasNext()) {
            it.next()
            it.remove()
        }
    }

    private fun encodeJsonLocked(): String {
        val sb = StringBuilder(256 + items.size * 96)
        sb.append("{\"v\":").append(FORMAT_VERSION)
        sb.append(",\"audio\":[")
        for (i in audioLanguages.indices) {
            if (i > 0) sb.append(',')
            appendJsonString(sb, audioLanguages[i])
        }
        sb.append("],\"text\":")
        val tLang = textLanguage
        if (tLang == null) sb.append("null") else appendJsonString(sb, tLang)
        sb.append(",\"items\":{")
        var first = true
        for ((key, mem) in items) {
            if (!first) sb.append(',')
            first = false
            appendJsonString(sb, key)
            sb.append(":{\"p\":").append(mem.positionMs)
            sb.append(",\"d\":").append(mem.durationMs)
            sb.append(",\"a\":")
            if (mem.audioLanguage == null) sb.append("null") else appendJsonString(sb, mem.audioLanguage)
            sb.append(",\"s\":")
            val subEncoded = mem.subtitle?.encode()
            if (subEncoded == null) sb.append("null") else appendJsonString(sb, subEncoded)
            sb.append(",\"o\":").append(mem.subtitleOffsetMs)
            sb.append(",\"t\":").append(mem.updatedAt)
            mem.audioId?.let { sb.append(",\"ai\":"); appendJsonString(sb, it) }
            mem.textId?.let { sb.append(",\"si\":"); appendJsonString(sb, it) }
            if (mem.finished) sb.append(",\"f\":true")
            sb.append('}')
        }
        sb.append("}}")
        return sb.toString()
    }

    private data class ParsedStore(
        val audio: List<String>,
        val text: String?,
        val items: LinkedHashMap<String, ItemMemory>,
    )

    private fun readFromDisk(): ParsedStore? {
        if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
        val raw = try {
            file.readText(Charsets.UTF_8)
        } catch (_: IOException) {
            return null
        }
        return parseStore(raw)
    }

    private fun parseStore(raw: String): ParsedStore? {
        val root = JsonReader.parseObject(raw) ?: return null
        val version = (root["v"] as? Number)?.toInt() ?: return null
        if (version != FORMAT_VERSION) return null

        val audio = ArrayList<String>(MAX_AUDIO_PREFS)
        val audioArr = root["audio"] as? List<*>
        if (audioArr != null) {
            for (elem in audioArr) {
                val norm = normaliseLanguage(elem as? String) ?: continue
                if (norm !in audio && audio.size < MAX_AUDIO_PREFS) {
                    audio.add(norm)
                }
            }
        }

        val text = normaliseLanguage(root["text"] as? String)

        val parsedItems = LinkedHashMap<String, ItemMemory>()
        val itemsObj = root["items"] as? Map<*, *>
        if (itemsObj != null) {
            for ((kAny, vAny) in itemsObj) {
                val key = kAny as? String ?: continue
                if (key.isEmpty()) continue
                val obj = vAny as? Map<*, *> ?: continue
                val p = (obj["p"] as? Number)?.toLong() ?: continue
                val d = (obj["d"] as? Number)?.toLong() ?: continue
                val a = (obj["a"] as? String)?.takeIf { it.isNotBlank() }
                val s = SubtitleChoice.decode(obj["s"] as? String)
                val o = (obj["o"] as? Number)?.toLong() ?: 0L
                val t = (obj["t"] as? Number)?.toLong() ?: 0L
                parsedItems[key] = ItemMemory(
                    positionMs = p,
                    durationMs = d,
                    audioLanguage = a,
                    subtitle = s,
                    subtitleOffsetMs = o,
                    updatedAt = t,
                    audioId = (obj["ai"] as? String)?.takeIf { it.isNotBlank() },
                    textId = (obj["si"] as? String)?.takeIf { it.isNotBlank() },
                    finished = obj["f"] == true,
                )
            }
        }
        return ParsedStore(audio, text, parsedItems)
    }

    private fun normaliseLanguage(lang: String?): String? {
        val trimmed = lang?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.equals("und", ignoreCase = true)) return null
        val parts = trimmed.replace('_', '-').split('-')
        if (parts.isEmpty() || parts[0].isEmpty()) return null
        return buildString(trimmed.length) {
            append(parts[0].lowercase(Locale.ROOT))
            for (i in 1 until parts.size) {
                val p = parts[i]
                if (p.isEmpty()) continue
                append('-')
                when {
                    p.length == 2 -> append(p.uppercase(Locale.ROOT))
                    p.length == 4 -> append(
                        p.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) }
                    )
                    else -> append(p.lowercase(Locale.ROOT))
                }
            }
        }
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u00")
                    val c = ch.code
                    sb.append(HEX_CHARS[c ushr 4])
                    sb.append(HEX_CHARS[c and 0x0F])
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    /**
     * Minimal RFC 8259 JSON parser in pure Kotlin so JVM unit tests run without `org.json` stubs.
     * Preserves object key insertion order via [LinkedHashMap].
     */
    private class JsonReader private constructor(private val s: String) {
        private var pos = 0

        fun readRootObject(): Map<String, Any?>? {
            skipWs()
            if (pos >= s.length || s[pos] != '{') return null
            val obj = readObject(0)
            skipWs()
            if (pos != s.length) return null
            return obj
        }

        private fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("Max JSON depth exceeded")
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected EOF")
            return when (s[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Unexpected char")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (peek() != '"') throw IllegalArgumentException("Expected key")
                val key = readString()
                skipWs()
                expect(':')
                val value = readValue(depth)
                map[key] = value
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}'")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(readValue(depth))
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Bad unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16) ?: throw IllegalArgumentException("Bad hex")
                                sb.append(code.toChar())
                            }
                            else -> throw IllegalArgumentException("Unknown escape: $esc")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("Unescaped control char")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun readNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length) throw IllegalArgumentException("Invalid number")
            if (s[pos] == '0') {
                pos++
            } else if (s[pos] in '1'..'9') {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Invalid number")
            }
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= s.length || s[pos] !in '0'..'9') throw IllegalArgumentException("Invalid fraction")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || s[pos] !in '0'..'9') throw IllegalArgumentException("Invalid exponent")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) {
                token.toDouble()
            } else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!s.startsWith(literal, pos)) throw IllegalArgumentException("Bad literal")
            pos += literal.length
            return value
        }

        private fun skipWs() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun peek(): Char {
            if (pos >= s.length) throw IllegalArgumentException("Unexpected EOF")
            return s[pos]
        }

        private fun expect(expected: Char) {
            if (pos >= s.length || s[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected'")
            }
            pos++
        }

        companion object {
            private const val MAX_DEPTH = 16

            fun parseObject(raw: String): Map<String, Any?>? = try {
                JsonReader(raw).readRootObject()
            } catch (_: RuntimeException) {
                // Any malformed content (bad numbers, index errors, unexpected shapes) loads as empty.
                null
            } catch (_: StackOverflowError) {
                null
            }
        }
    }

    companion object {
        private const val TAG = "ZincPlayer"
        private const val FILE_NAME = "playback_memory.json"
        private const val FORMAT_VERSION = 1
        private const val MAX_AUDIO_PREFS = 2
        private const val MAX_FILE_BYTES = 4L * 1024L * 1024L
        private const val HEX_CHARS = "0123456789abcdef"

        @Volatile
        private var instance: PlaybackMemory? = null

        fun shared(context: Context): PlaybackMemory {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: PlaybackMemory(
                    File(context.applicationContext.filesDir, FILE_NAME)
                ).also { instance = it }
            }
        }
    }
}
