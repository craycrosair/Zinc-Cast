package com.zinccast.app.player

import com.zinccast.app.core.MediaTitles
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Looks for subtitles on OpenSubtitles.com with the person's own key for it. Nothing goes there
 * before they press Search, and then only the words they see in the field and the languages. The key
 * is sent to the service's own address and nowhere else, and is never logged.
 *
 * Worker thread only.
 */
class OpenSubtitles(
    /** Zinc Cast's version; the service wants to know which app asks. */
    version: String,
    private val send: (Request) -> Reply = ::overHttps,
) {
    private val agent = "ZincCast v$version"


    class Request(val url: String, val headers: Map<String, String>, val body: String? = null)
    class Reply(val status: Int, val body: ByteArray, val location: String? = null)

    data class Found(
        val fileId: Long,
        val language: String?,
        /** The release that these subtitles were made for. */
        val name: String,
        val downloads: Int,
        val trusted: Boolean = false,
        val hearingImpaired: Boolean = false,
        val translatedByMachine: Boolean = false,
    )

    class File(val data: ByteArray, val name: String?, /** Downloads left today, if the service said so. */ val remaining: Int?)

    /** What went wrong, in words for the person. */
    class Refused(message: String, val badKey: Boolean = false) : IOException(message)

    /** Subtitles for [words] in [languages] (all if empty), the ones fetched most often first. */
    @Throws(Refused::class)
    fun search(key: String, words: String, languages: List<String>): List<Found> {
        val query = words.trim().lowercase(Locale.ROOT).take(MAX_WORDS)
        if (query.isEmpty()) throw Refused("Type the name of the film or episode.")
        // The service wants its parameters in alphabetical order and in lower case, or it answers with a detour.
        val wanted = languages.mapNotNull(::code).distinct().sorted()
        val params = listOfNotNull(
            wanted.takeIf { it.isNotEmpty() }?.let { "languages=" + it.joinToString(",") },
            "query=" + URLEncoder.encode(query, "UTF-8"),
        )
        val json = ask(key, "$API/subtitles?" + params.joinToString("&"), null)
        return try {
            val data = json.getJSONArray("data")
            (0 until minOf(data.length(), MAX_RESULTS)).mapNotNull { found(data.optJSONObject(it)) }
                .sortedByDescending { it.downloads }
        } catch (_: JSONException) {
            throw Refused(UNREADABLE)
        }
    }

    /** Fetches one file. This is what the service counts. */
    @Throws(Refused::class)
    fun download(key: String, fileId: Long): File {
        val json = ask(key, "$API/download", JSONObject().put("file_id", fileId).put("sub_format", "srt").toString())
        val link = json.optString("link")
        if (!isTheirs(link)) throw Refused(UNREADABLE)
        // The link works by itself: the key stays out of it.
        val reply = follow(Request(link, mapOf("User-Agent" to agent)))
        if (reply.status != 200) throw Refused("OpenSubtitles didn't hand over this file. Try another one.")
        return File(reply.body, json.optString("file_name").ifBlank { null }, json.optInt("remaining", -1).takeIf { it >= 0 })
    }

    private fun ask(key: String, url: String, body: String?): JSONObject {
        val headers = mapOf("Api-Key" to key, "User-Agent" to agent, "Accept" to "application/json") +
            (if (body != null) mapOf("Content-Type" to "application/json") else emptyMap())
        val reply = follow(Request(url, headers, body))
        when (reply.status) {
            200 -> Unit
            401, 403 -> throw Refused("OpenSubtitles doesn't accept this key. Check it in Settings.", badKey = true)
            406 -> throw Refused("You've used today's downloads on OpenSubtitles. More are free again tomorrow.")
            429 -> throw Refused("OpenSubtitles asks for a short break. Try again in a moment.")
            in 500..599 -> throw Refused("OpenSubtitles is down right now. Try again later.")
            else -> throw Refused("OpenSubtitles refused this (${reply.status}).")
        }
        return try { JSONObject(String(reply.body, Charsets.UTF_8)) } catch (_: JSONException) { throw Refused(UNREADABLE) }
    }

    /** Detours are followed only within the service itself; a key never goes from the API to another host. */
    private fun follow(first: Request): Reply {
        var request = first
        repeat(4) {
            val reply = try { send(request) } catch (e: Refused) { throw e } catch (_: IOException) {
                throw Refused("OpenSubtitles can't be reached. Check your internet connection.")
            }
            if (reply.status !in 300..399) return reply
            val next = try { URL(URL(request.url), reply.location.orEmpty()).toString() } catch (_: IOException) { "" }
            val allowed = if ("Api-Key" in request.headers) next.startsWith("$HOST/", ignoreCase = true) else isTheirs(next)
            if (!allowed) throw Refused(UNREADABLE)
            request = Request(next, request.headers, request.body)
        }
        throw Refused(UNREADABLE)
    }

    companion object {
        private const val HOST = "https://api.opensubtitles.com"
        private const val API = "$HOST/api/v1"
        private const val MAX_WORDS = 120
        private const val MAX_RESULTS = 60
        private const val UNREADABLE = "OpenSubtitles answered with something Zinc Cast can't read."

        internal fun isTheirs(url: String): Boolean {
            val u = try { URL(url) } catch (_: IOException) { return false }
            val host = u.host.lowercase(Locale.ROOT)
            return u.protocol == "https" && u.userInfo == null && (host == "opensubtitles.com" || host.endsWith(".opensubtitles.com"))
        }

        /** The service's code for [language]: two letters, but for Portuguese and Chinese with their country. */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        internal fun code(language: String): String? {
            val parts = language.trim().replace('_', '-').lowercase(Locale.ROOT).split('-')
            val main = androidx.media3.common.util.Util.normalizeLanguageCode(parts[0])?.takeIf { it.length == 2 } ?: return null
            return when (main) {
                "pt" -> if ("br" in parts) "pt-br" else "pt-pt"
                "zh" -> if (parts.any { it == "tw" || it == "hk" || it == "hant" }) "zh-tw" else "zh-cn"
                else -> main
            }
        }

        private val EPISODE = Regex("""(?i)^s\d{1,2}e\d{1,3}.*|^\d{1,2}x\d{2,3}$""")
        private val YEAR = Regex("""^(19|20)\d{2}$""")
        /** From here on, a file's name tells about the copy and not about the film. */
        private val COPY = Regex(
            """(?i)^(\d{3,4}[pi]|[248]k|uhd|hdr\d*|web|web-?dl|web-?rip|blu-?ray|b[dr]-?rip|dvd|dvd-?(rip|scr)|hd-?(rip|tv|ts|cam)|cam-?rip|remux|proper|repack|unrated|extended|multi|dual|esubs?|[xh]-?26[45]|hevc|avc|av1|aac.*|ac3|dts.*|ddp?\d.*|truehd|atmos|10bit|8bit|amzn|nf|dsnp)$""",
        )

        /** "Some.Film.2021.1080p.WEB-DL.x264-GROUP.mkv" -> "Some Film 2021"; an episode ends with its number. */
        fun wordsFor(title: String): String {
            val plain = MediaTitles.display(title.trim())
                .replace(Regex("""^\s*\[[^\]]{0,60}]"""), " ") // a group's name in front
            val words = plain.split(Regex("""[\s._]+""")).map { w -> w.trim { it in "()[]{},;" } }
                .filter { w -> w.any { it != '-' } }
            fun end(sign: Regex) = words.indices.firstOrNull { it > 0 && sign.matches(words[it]) }
            val upTo = end(EPISODE)?.plus(1) ?: minOf(end(YEAR)?.plus(1) ?: words.size, end(COPY) ?: words.size)
            return words.take(upTo).joinToString(" ").take(MAX_WORDS).trim()
        }

        private fun found(item: JSONObject?): Found? {
            val a = item?.optJSONObject("attributes") ?: return null
            val file = a.optJSONArray("files")?.optJSONObject(0) ?: return null
            val id = file.optLong("file_id").takeIf { it > 0 } ?: return null
            fun text(o: JSONObject, name: String) = if (o.isNull(name)) null else o.optString(name).trim().ifEmpty { null }
            return Found(
                fileId = id, language = text(a, "language"),
                name = SubtitleImport.safeLabel((text(a, "release") ?: text(file, "file_name"))?.replace('/', ' ')),
                downloads = a.optInt("download_count"), trusted = a.optBoolean("from_trusted"),
                hearingImpaired = a.optBoolean("hearing_impaired"),
                translatedByMachine = a.optBoolean("ai_translated") || a.optBoolean("machine_translated"),
            )
        }

        private fun overHttps(r: Request): Reply {
            val c = URL(r.url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.instanceFollowRedirects = false
                for ((name, value) in r.headers) c.setRequestProperty(name, value)
                if (r.body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.outputStream.use { it.write(r.body.toByteArray(Charsets.UTF_8)) }
                }
                val status = c.responseCode
                val stream: InputStream? = if (status in 200..299) c.inputStream else null
                val data = stream?.use { SubtitleLibrary.readBounded(it, SubtitleImport.MAX_BYTES) ?: throw Refused(SubtitleImport.Rejection.TOO_LARGE.message) }
                return Reply(status, data ?: ByteArray(0), c.getHeaderField("Location"))
            } finally {
                c.disconnect()
            }
        }
    }
}
