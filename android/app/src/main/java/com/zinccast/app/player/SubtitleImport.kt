package com.zinccast.app.player

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.zinccast.app.core.Edition
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Locale

/**
 * Pure subtitle validation, charset detection, format detection, sanitisation and naming helpers.
 * Never depends on `android.*` so it runs directly in JVM unit tests.
 */
@OptIn(UnstableApi::class)
object SubtitleImport {
    const val MAX_BYTES: Long = 3L * 1024 * 1024
    const val MAX_CUES = 20_000

    private const val BINARY_SCAN_LIMIT = 64 * 1024
    private const val MAX_LABEL_LENGTH = 64
    /** Longest line accepted in SRT/WebVTT/ASS files; real subtitle lines are far shorter. */
    const val MAX_LINE_CHARS = 8192
    /** Deepest TTML element nesting accepted (Media3's TTML parser recurses per level). */
    const val MAX_TTML_DEPTH = 32
    private const val MAX_TTML_TAG_CHARS = 4096

    enum class Format(val mime: String, val ext: String, val label: String) {
        SRT(MimeTypes.APPLICATION_SUBRIP, "srt", "SRT"),
        VTT(MimeTypes.TEXT_VTT, "vtt", "WebVTT"),
        SSA(MimeTypes.TEXT_SSA, "ass", "ASS/SSA"),
        TTML(MimeTypes.APPLICATION_TTML, "ttml", "TTML"),
    }

    enum class Rejection(val message: String) {
        TOO_LARGE("This subtitle file is larger than 3 MB, so ${Edition.NAME} won't open it."),
        BINARY("This file isn't a text subtitle file."),
        UNRECOGNISED("This isn't a subtitle format ${Edition.NAME} reads (SRT, WebVTT, ASS/SSA or TTML)."),
        TOO_MANY_CUES("This subtitle file has too many lines to load safely."),
        EMPTY("This subtitle file has no subtitles in it."),
        UNREADABLE("${Edition.NAME} couldn't read this file."),
        MALFORMED("This subtitle file is damaged or uses features ${Edition.NAME} doesn't support."),
    }

    sealed class Result {
        data class Ok(val text: String, val format: Format, val charset: String, val cues: Int) : Result()
        data class Rejected(val reason: Rejection) : Result()
    }

    private val SRT_TIMING_REGEX =
        Regex("""\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}[ \t]{0,16}-->[ \t]{0,16}\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}""")
    // Every pattern below is bounded so hostile input cannot cause super-linear backtracking.
    private val SCRIPT_TAG_REGEX =
        Regex("""<\s{0,8}/?\s{0,8}script\b[^<>]{0,256}>""", RegexOption.IGNORE_CASE)
    private val DANGEROUS_SCHEME_REGEX =
        Regex("""(?:javascript:|vbscript:|data:text/html)""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX =
        Regex("""<\s{0,8}(/?)\s{0,8}([A-Za-z]{1,16})([^<>\n]{0,256})>""")
    private val FONT_COLOR_REGEX =
        Regex(
            """(?:^|\s)color\s*=\s*(?:"(#?[0-9A-Za-z]{1,20})"|'(#?[0-9A-Za-z]{1,20})'|(#?[0-9A-Za-z]{1,20})(?=\s|$))""",
            RegexOption.IGNORE_CASE,
        )
    private val SCRIPT_OPEN_TAG_REGEX =
        Regex("""<\s{0,8}script\b[^<>]{0,256}>""", RegexOption.IGNORE_CASE)
    private val SCRIPT_CLOSE_TAG_REGEX =
        Regex("""<\s{0,8}/\s{0,8}script\s{0,8}>""", RegexOption.IGNORE_CASE)
    private val ALLOWED_REST_REGEX = Regex("""[\w .\-]*""")
    private val SSA_DRAWING_REGEX = Regex("""\{[^{}\n]{0,512}\\p[1-9]""")
    private val TTML_P_REGEX = Regex("""<p(?:\s|>)""", RegexOption.IGNORE_CASE)
    private val XML_DECL_ENCODING_REGEX =
        Regex("""^(\s{0,64}<\?xml[^<>]{0,200}?encoding\s{0,8}=\s{0,8})(["'])[^"'<>]{0,40}\2""", RegexOption.IGNORE_CASE)
    private val LANG_TAG_REGEX = Regex("""^[A-Za-z]{2,3}([-_][A-Za-z]{2})?$""")

    private val ALLOWED_TAGS = setOf("i", "b", "u", "font", "c", "v", "ruby", "rt", "lang")
    private val NON_LANG_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa", "sub")

    fun process(bytes: ByteArray): Result {
        if (bytes.size.toLong() > MAX_BYTES) return Result.Rejected(Rejection.TOO_LARGE)
        val (decoded, charset) = decode(bytes) ?: return Result.Rejected(Rejection.BINARY)
        val format = detectFormat(decoded) ?: return Result.Rejected(Rejection.UNRECOGNISED)
        if (format == Format.TTML && hasTtmlDtdOrEntity(decoded)) {
            return Result.Rejected(Rejection.UNRECOGNISED)
        }
        val structureOk = if (format == Format.TTML) ttmlStructureOk(decoded) else linesWithinLimit(decoded)
        if (!structureOk) return Result.Rejected(Rejection.MALFORMED)
        val clean = sanitise(decoded, format)
        val cues = countCues(clean, format)
        if (cues == 0) return Result.Rejected(Rejection.EMPTY)
        if (cues > MAX_CUES) return Result.Rejected(Rejection.TOO_MANY_CUES)
        return Result.Ok(clean, format, charset, cues)
    }

    /** Decodes [bytes] to `(text, charsetName)`, or returns `null` if the payload looks binary. */
    fun decode(bytes: ByteArray): Pair<String, String>? {
        val rawPair: Pair<String, String> = when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> {
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8"
            }
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> {
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16LE"
            }
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> {
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16BE"
            }
            else -> {
                val scanLimit = minOf(bytes.size, BINARY_SCAN_LIMIT)
                for (i in 0 until scanLimit) {
                    if (bytes[i] == 0.toByte()) return null
                }
                val utf8 = decodeStrictUtf8(bytes)
                if (utf8 != null) {
                    utf8 to "UTF-8"
                } else {
                    val charset = pickEightBitCharset(bytes)
                    String(bytes, Charset.forName(charset)) to charset
                }
            }
        }

        val text = rawPair.first.removePrefix("\uFEFF")
        if (exceedsControlThreshold(text)) return null
        return text to rawPair.second
    }

    fun detectFormat(text: String): Format? {
        val trimmed = text.removePrefix("\uFEFF").trimStart()
        if (trimmed.startsWith("WEBVTT")) return Format.VTT
        if (trimmed.contains("[Script Info]", ignoreCase = true) ||
            (trimmed.contains("[Events]", ignoreCase = true) &&
                trimmed.lineSequence().any { it.trimStart().startsWith("Dialogue:") })
        ) {
            return Format.SSA
        }
        if ((trimmed.startsWith("<?xml", ignoreCase = true) ||
                trimmed.startsWith("<tt", ignoreCase = true)) &&
            trimmed.contains("<tt", ignoreCase = true)
        ) {
            return Format.TTML
        }
        if (SRT_TIMING_REGEX.containsMatchIn(trimmed)) return Format.SRT
        return null
    }

    fun sanitise(text: String, format: Format): String {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val withoutControls = buildString(normalized.length) {
            for (ch in normalized) {
                if (ch == '\t' || ch == '\n' || !ch.isISOControl()) append(ch)
            }
        }
        var clean = stripScriptsAndSchemes(withoutControls)
        clean = when (format) {
            Format.SRT, Format.VTT -> {
                val rewritten = rewriteMarkupTags(clean)
                DANGEROUS_SCHEME_REGEX.replace(rewritten, "")
            }
            Format.SSA -> {
                clean.split('\n')
                    .filterNot { it.trimStart().startsWith("Dialogue:") && SSA_DRAWING_REGEX.containsMatchIn(it) }
                    .joinToString("\n")
            }
            // Stored as UTF-8, so the XML declaration must say so.
            Format.TTML -> XML_DECL_ENCODING_REGEX.replaceFirst(clean, "$1\"UTF-8\"")
        }
        return clean
    }

    fun countCues(text: String, format: Format): Int = when (format) {
        Format.SRT, Format.VTT -> text.lineSequence().count { it.contains("-->") }
        Format.SSA -> text.lineSequence().count { it.trimStart().startsWith("Dialogue:") }
        Format.TTML -> TTML_P_REGEX.findAll(text).count()
    }

    fun safeLabel(displayName: String?): String {
        if (displayName == null) return "Subtitle"
        val base = fileNamePart(displayName)
        val noCtrl = buildString(base.length) {
            // Drop control and invisible format characters (bidi overrides, zero-width marks).
            for (ch in base) if (!ch.isISOControl() && Character.getType(ch) != Character.FORMAT.toInt()) append(ch)
        }.trim()
        if (noCtrl.isEmpty()) return "Subtitle"
        return if (noCtrl.length > MAX_LABEL_LENGTH) noCtrl.substring(0, MAX_LABEL_LENGTH) else noCtrl
    }

    fun languageFromName(displayName: String?): String? {
        if (displayName.isNullOrBlank()) return null
        val fileName = fileNamePart(displayName)
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0) return null
        val stem = fileName.substring(0, dot)
        if (!stem.contains('.')) return null
        val seg = stem.substringAfterLast('.')
        if (!LANG_TAG_REGEX.matches(seg)) return null
        if (seg.lowercase(Locale.ROOT) in NON_LANG_EXTENSIONS) return null
        val normalised = seg.replace('_', '-')
        val sep = normalised.indexOf('-')
        return if (sep < 0) {
            normalised.lowercase(Locale.ROOT)
        } else {
            val lang = normalised.substring(0, sep).lowercase(Locale.ROOT)
            val region = normalised.substring(sep + 1).uppercase(Locale.ROOT)
            "$lang-$region"
        }
    }

    private fun hasTtmlDtdOrEntity(text: String): Boolean =
        text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun pickEightBitCharset(bytes: ByteArray): String {
        var hi = 0L
        var ascii = 0L
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            if (b >= 0xC0 || b == 0xA8 || b == 0xB8) {
                hi++
            } else if (b in 'A'.code..'Z'.code || b in 'a'.code..'z'.code) {
                ascii++
            }
        }
        val total = hi + ascii
        return if (total > 0L && hi * 10L >= total * 3L) "windows-1251" else "windows-1252"
    }

    private fun exceedsControlThreshold(text: String): Boolean {
        if (text.isEmpty()) return false
        var ctrl = 0L
        for (ch in text) {
            if (ch.isISOControl() && ch != '\t' && ch != '\n' && ch != '\r' && ch != '\u000C') {
                ctrl++
            }
        }
        return ctrl * 100L > text.length.toLong()
    }

    private fun stripScriptsAndSchemes(input: String): String {
        var s = input
        // Repeat briefly so nested <scr<script></script>ipt> wrappers cannot reconstruct a script tag.
        for (i in 0 until 3) {
            val next = SCRIPT_TAG_REGEX.replace(removeScriptBlocks(s), "")
            if (next == s) break
            s = next
        }
        return DANGEROUS_SCHEME_REGEX.replace(s, "")
    }

    /**
     * Removes `<script …>…</script>` blocks in one linear pass. An opening tag with no closing
     * tag after it drops the rest of the text (nothing after it can be trusted as subtitle text).
     */
    private fun removeScriptBlocks(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        var closingSearchedFrom = -1
        var nextClosing = -1
        while (i < s.length) {
            val lt = s.indexOf('<', i)
            if (lt < 0) { out.append(s, i, s.length); break }
            val open = SCRIPT_OPEN_TAG_REGEX.matchAt(s, lt)
            if (open == null) { out.append(s, i, lt + 1); i = lt + 1; continue }
            out.append(s, i, lt)
            val from = open.range.last + 1
            if (nextClosing < from && closingSearchedFrom < from) {
                // Only search again when the cached closing tag lies behind us: keeps the pass linear.
                nextClosing = indexOfClosingScript(s, from)
                closingSearchedFrom = from
            }
            if (nextClosing < from) break // no closing tag: drop the rest
            val close = SCRIPT_TAG_REGEX.matchAt(s, nextClosing)
            i = (close?.range?.last ?: nextClosing) + 1
        }
        return out.toString()
    }

    private fun indexOfClosingScript(s: String, from: Int): Int {
        var j = s.indexOf('<', from)
        while (j >= 0) {
            if (SCRIPT_CLOSE_TAG_REGEX.matchAt(s, j) != null) return j
            j = s.indexOf('<', j + 1)
        }
        return -1
    }

    /** True when no line is longer than [MAX_LINE_CHARS]. */
    private fun linesWithinLimit(text: String): Boolean {
        var run = 0
        for (ch in text) {
            if (ch == '\n' || ch == '\r') run = 0 else if (++run > MAX_LINE_CHARS) return false
        }
        return true
    }

    /**
     * Linear structural check for TTML before Media3 parses it: element nesting at most
     * [MAX_TTML_DEPTH], no oversized tags, and no embedded images (`smpte:image`,
     * `backgroundImage`), which Media3 would decode as bitmaps.
     */
    private fun ttmlStructureOk(text: String): Boolean {
        if (text.contains("smpte:image", ignoreCase = true) ||
            text.contains("backgroundImage", ignoreCase = true)
        ) {
            return false
        }
        var depth = 0
        var i = 0
        while (true) {
            val lt = text.indexOf('<', i)
            if (lt < 0) return true
            if (text.startsWith("<!--", lt)) {
                val end = text.indexOf("-->", lt + 4)
                if (end < 0) return false
                i = end + 3
                continue
            }
            val gt = text.indexOf('>', lt + 1)
            if (gt < 0 || gt - lt > MAX_TTML_TAG_CHARS) return false
            val next = text.getOrNull(lt + 1)
            when {
                next == '/' -> depth--
                next == '?' || next == '!' -> Unit
                text[gt - 1] == '/' -> Unit
                else -> if (++depth > MAX_TTML_DEPTH) return false
            }
            i = gt + 1
        }
    }

    private fun rewriteMarkupTags(input: String): String = HTML_TAG_REGEX.replace(input) { m ->
        val slash = m.groupValues[1]
        val name = m.groupValues[2].lowercase(Locale.ROOT)
        val rest = m.groupValues[3]
        if (name !in ALLOWED_TAGS) {
            ""
        } else if (slash.isNotEmpty()) {
            "</$name>"
        } else if (name == "font") {
            val colorMatch = FONT_COLOR_REGEX.find(rest)
            val color = colorMatch?.let { cm ->
                cm.groupValues[1].ifEmpty { cm.groupValues[2].ifEmpty { cm.groupValues[3] } }
            }
            if (color != null) "<font color=\"$color\">" else "<font>"
        } else if (ALLOWED_REST_REGEX.matches(rest)) {
            "<$name$rest>"
        } else {
            "<$name>"
        }
    }

    private fun fileNamePart(displayName: String): String {
        val lastSep = maxOf(displayName.lastIndexOf('/'), displayName.lastIndexOf('\\'))
        return if (lastSep >= 0) displayName.substring(lastSep + 1) else displayName
    }
}

/**
 * App-private store for imported subtitle files under `filesDir/subtitles/<itemKey>/`.
 *
 * **Worker thread only** (callers must invoke from `Dispatchers.IO`).
 */
class SubtitleLibrary(private val root: File) : PageSubtitles.Store {

    data class ImportedSubtitle(
        val id: String,
        val label: String,
        val language: String?,
        val format: SubtitleImport.Format,
        val charset: String,
        val cues: Int,
        val addedAt: Long,
    )

    sealed class ImportOutcome {
        data class Added(val sub: ImportedSubtitle) : ImportOutcome()
        data class Rejected(val reason: SubtitleImport.Rejection) : ImportOutcome()
    }

    private val random = SecureRandom()

    @Synchronized
    override fun list(itemKey: String): List<ImportedSubtitle> {
        requireItemKey(itemKey)
        val dir = File(root, itemKey)
        return readIndex(dir)
            .filter { File(dir, "${it.id}.${it.format.ext}").isFile }
            .sortedByDescending { it.addedAt }
    }

    @Synchronized
    fun fileOf(itemKey: String, sub: ImportedSubtitle): File {
        requireItemKey(itemKey)
        requireSubId(sub.id)
        return File(File(root, itemKey), "${sub.id}.${sub.format.ext}")
    }

    /**
     * Reads, validates and stores one subtitle file. Reading and processing run outside the
     * library lock so a slow provider or a large file never blocks [list] for other callers.
     */
    fun import(resolver: ContentResolver, uri: Uri, itemKey: String, now: Long): ImportOutcome {
        requireItemKey(itemKey)

        var displayName: String? = null
        var declaredSize: Long? = null
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        declaredSize = cursor.getLong(sizeIdx)
                    }
                }
            }
        } catch (e: SecurityException) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        } catch (e: RuntimeException) {
            logException(e)
        }

        val sizeHint = declaredSize
        if (sizeHint != null && sizeHint > SubtitleImport.MAX_BYTES) {
            return ImportOutcome.Rejected(SubtitleImport.Rejection.TOO_LARGE)
        }

        val stream = try {
            resolver.openInputStream(uri)
        } catch (e: IOException) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        } catch (e: SecurityException) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        } ?: return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)

        val bytes = try {
            stream.use { readBounded(it, SubtitleImport.MAX_BYTES) }
        } catch (e: OutOfMemoryError) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.TOO_LARGE)
        } catch (e: IOException) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        } catch (e: SecurityException) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        } ?: return ImportOutcome.Rejected(SubtitleImport.Rejection.TOO_LARGE)

        val processed = try {
            SubtitleImport.process(bytes)
        } catch (e: OutOfMemoryError) {
            logException(e)
            return ImportOutcome.Rejected(SubtitleImport.Rejection.TOO_LARGE)
        }
        return when (processed) {
            is SubtitleImport.Result.Rejected -> ImportOutcome.Rejected(processed.reason)
            is SubtitleImport.Result.Ok -> storeProcessed(itemKey, displayName, processed, now)
        }
    }

    /**
     * Files subtitles that are already in memory (from a web page). The same text under the same
     * name is kept once, so choosing it again never fills the list.
     */
    @Synchronized
    override fun add(bytes: ByteArray, name: String, language: String?, itemKey: String, now: Long): ImportOutcome {
        requireItemKey(itemKey)
        val ok = when (val processed = SubtitleImport.process(bytes)) {
            is SubtitleImport.Result.Rejected -> return ImportOutcome.Rejected(processed.reason)
            is SubtitleImport.Result.Ok -> processed
        }
        val same = list(itemKey).firstOrNull {
            it.label == SubtitleImport.safeLabel(name) && it.format == ok.format &&
                runCatching { fileOf(itemKey, it).readText(Charsets.UTF_8) }.getOrNull() == ok.text
        }
        if (same != null) return ImportOutcome.Added(same)
        return storeProcessed(itemKey, name, ok, now, language)
    }

    @Synchronized
    fun remove(itemKey: String, id: String) {
        requireItemKey(itemKey)
        requireSubId(id)
        val dir = File(root, itemKey)
        val existing = readIndex(dir)
        val removed = existing.filter { it.id == id }
        val kept = existing.filterNot { it.id == id }
        if (removed.isNotEmpty()) {
            try {
                writeIndex(dir, kept)
            } catch (e: IOException) {
                logException(e)
            }
            for (sub in removed) {
                File(dir, "${sub.id}.${sub.format.ext}").delete()
            }
            sweepOrphans(dir, kept)
        } else {
            for (fmt in SubtitleImport.Format.entries) {
                File(dir, "$id.${fmt.ext}").delete()
            }
        }
    }

    @Synchronized
    private fun storeProcessed(
        itemKey: String,
        displayName: String?,
        ok: SubtitleImport.Result.Ok,
        now: Long,
        language: String? = null,
    ): ImportOutcome {
        val dir = File(root, itemKey)
        if (!dir.exists() && !dir.mkdirs()) {
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        }
        val existing = readIndex(dir).filter { File(dir, "${it.id}.${it.format.ext}").isFile }
        val existingIds = existing.map { it.id }.toSet()
        var id = generateId()
        while (id in existingIds) {
            id = generateId()
        }

        val entry = ImportedSubtitle(
            id = id,
            label = SubtitleImport.safeLabel(displayName),
            language = language ?: SubtitleImport.languageFromName(displayName),
            format = ok.format,
            charset = ok.charset,
            cues = ok.cues,
            addedAt = now,
        )

        val target = File(dir, "${entry.id}.${entry.format.ext}")
        val tmp = File(dir, "${entry.id}.${entry.format.ext}.tmp")
        try {
            writeAtomic(target, tmp, ok.text.toByteArray(Charsets.UTF_8))
            val combined = (listOf(entry) + existing).sortedByDescending { it.addedAt }
            val kept = combined.take(MAX_PER_ITEM)
            val evicted = combined.drop(MAX_PER_ITEM)
            writeIndex(dir, kept)
            for (old in evicted) {
                File(dir, "${old.id}.${old.format.ext}").delete()
            }
            sweepOrphans(dir, kept)
            return ImportOutcome.Added(entry)
        } catch (e: IOException) {
            logException(e)
            tmp.delete()
            target.delete()
            return ImportOutcome.Rejected(SubtitleImport.Rejection.UNREADABLE)
        }
    }

    /** Deletes files in [dir] that the index does not reference (crash leftovers, stale temps). */
    private fun sweepOrphans(dir: File, kept: List<ImportedSubtitle>) {
        val keep = kept.mapTo(HashSet()) { "${it.id}.${it.format.ext}" }
        keep.add(INDEX_FILE)
        dir.listFiles()?.forEach { f -> if (f.isFile && f.name !in keep) f.delete() }
    }

    private fun readIndex(dir: File): List<ImportedSubtitle> {
        val indexFile = File(dir, INDEX_FILE)
        if (!indexFile.isFile || indexFile.length() > MAX_INDEX_BYTES) return emptyList()
        return try {
            val json = indexFile.readText(Charsets.UTF_8)
            val obj = JSONObject(json)
            if (obj.optInt("v", -1) != INDEX_VERSION) return emptyList()
            val arr = obj.optJSONArray("subs") ?: return emptyList()
            val list = ArrayList<ImportedSubtitle>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                if (!ID_REGEX.matches(id)) continue
                val label = item.optString("label", "").ifEmpty { "Subtitle" }
                val lang = if (item.isNull("lang")) null else item.optString("lang", "").ifEmpty { null }
                val fmtRaw = item.optString("fmt", "")
                val fmt = SubtitleImport.Format.entries.firstOrNull {
                    it.name.equals(fmtRaw, ignoreCase = true) || it.ext.equals(fmtRaw, ignoreCase = true)
                } ?: continue
                val cs = item.optString("cs", "UTF-8").ifEmpty { "UTF-8" }
                val cues = item.optInt("cues", 0)
                val at = item.optLong("at", 0L)
                if (cues <= 0) continue
                list.add(ImportedSubtitle(id, label, lang, fmt, cs, cues, at))
            }
            list
        } catch (e: Exception) {
            logException(e)
            emptyList()
        }
    }

    private fun writeIndex(dir: File, subs: List<ImportedSubtitle>) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Cannot create directory")
        }
        val arr = JSONArray()
        for (sub in subs) {
            val item = JSONObject()
                .put("id", sub.id)
                .put("label", sub.label)
                .put("fmt", sub.format.name)
                .put("cs", sub.charset)
                .put("cues", sub.cues)
                .put("at", sub.addedAt)
            if (sub.language != null) item.put("lang", sub.language)
            arr.put(item)
        }
        val rootObj = JSONObject()
            .put("v", INDEX_VERSION)
            .put("subs", arr)
        val target = File(dir, INDEX_FILE)
        val tmp = File(dir, "$INDEX_FILE.tmp")
        writeAtomic(target, tmp, rootObj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(target: File, tmp: File, bytes: ByteArray) {
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("Atomic rename failed")
            }
        }
    }

    private fun generateId(): String {
        val buf = ByteArray(8)
        random.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    private fun requireItemKey(itemKey: String) {
        require(ITEM_KEY_REGEX.matches(itemKey)) { "Invalid item key" }
    }

    private fun requireSubId(id: String) {
        require(ID_REGEX.matches(id)) { "Invalid subtitle id" }
    }

    private fun logException(e: Throwable) {
        runCatching { Log.w(LOG_TAG, e.javaClass.simpleName) }
    }

    companion object {
        private const val LOG_TAG = "ZincPlayer"
        private const val INDEX_FILE = "index.json"
        private const val INDEX_VERSION = 1
        private const val MAX_PER_ITEM = 20
        private const val MAX_INDEX_BYTES = 1024L * 1024L

        /** The stream's bytes, or null when there are more than [maxBytes]. */
        internal fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private val ITEM_KEY_REGEX = Regex("^[0-9a-f]{32}$")
        private val ID_REGEX = Regex("^[0-9a-f]{16}$")
    }
}
