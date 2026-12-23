package com.zinccast.app.player

import com.zinccast.app.core.Edition
import com.zinccast.app.core.Input
import com.zinccast.app.core.PageSubtitle
import com.zinccast.app.player.SubtitleLibrary.ImportOutcome
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches a subtitle file that a web page offers for its video and files it like one the person
 * picked themselves, so the player and a Chromecast find it with the video. It runs only after a tap.
 *
 * It is a plain request: no cookies, no page address and no made-up headers. A site that refuses it
 * is taken at its word. The file goes through the same checks as a picked one ([SubtitleImport]).
 */
class PageSubtitles(
    private val library: Store,
    private val memory: PlaybackMemory,
    private val open: (String) -> InputStream = ::openHttps,
) {
    /** Where the files are kept ([SubtitleLibrary]). */
    interface Store {
        fun add(bytes: ByteArray, name: String, language: String?, itemKey: String, now: Long): ImportOutcome
        fun list(itemKey: String): List<SubtitleLibrary.ImportedSubtitle>
    }

    sealed interface Result {
        data object Ready : Result
        data class Failed(val userMessage: String) : Result
    }

    /** Worker thread only. Files [subtitle] for each of [videos] (their URLs) and chooses it there. */
    fun use(subtitle: PageSubtitle, videos: List<String>, now: Long): Result {
        val bytes = try {
            open(subtitle.url).use { SubtitleLibrary.readBounded(it, SubtitleImport.MAX_BYTES) } ?: return Result.Failed(SubtitleImport.Rejection.TOO_LARGE.message)
        } catch (_: IOException) {
            return Result.Failed(UNREACHABLE)
        }
        if (isPartOfAStream(bytes)) return Result.Failed(ONLY_A_PART)
        if (isPictureIndex(bytes)) return Result.Failed(SubtitleImport.Rejection.EMPTY.message)
        for (url in videos.distinct()) {
            val key = PlaybackKeys.of(url)
            when (val r = library.add(bytes, subtitle.label, subtitle.language, key, now)) {
                is ImportOutcome.Added -> choose(key, SubtitleChoice.Imported(r.sub.id), now)
                is ImportOutcome.Rejected -> return Result.Failed(r.reason.message)
            }
        }
        return Result.Ready
    }

    /** Worker thread only. Switches a file off that was chosen for [videos]; it stays in their lists. */
    fun off(videos: List<String>, now: Long) {
        for (url in videos.distinct()) {
            val key = PlaybackKeys.of(url)
            if (memory.get(key)?.subtitle is SubtitleChoice.Imported) choose(key, SubtitleChoice.Off, now)
        }
    }

    /** Worker thread only. The name of the file chosen for [video] now, or null. */
    fun chosen(video: String): String? {
        val key = PlaybackKeys.of(video)
        val id = (memory.get(key)?.subtitle as? SubtitleChoice.Imported)?.id ?: return null
        return library.list(key).firstOrNull { it.id == id }?.label
    }

    private fun choose(key: String, choice: SubtitleChoice, now: Long) {
        val old = memory.get(key)
        memory.put(key, old?.copy(subtitle = choice, subtitleOffsetMs = 0) ?: ItemMemory(0, 0, null, choice, 0, now))
    }

    companion object {
        const val UNREACHABLE = "The site didn't hand over this subtitle file."
        const val ONLY_A_PART = "This site sends its subtitles in small pieces, so ${Edition.NAME} can't use them."

        /** HLS subtitle segments carry this line; each one holds only a few seconds. */
        internal fun isPartOfAStream(bytes: ByteArray) = head(bytes).contains("X-TIMESTAMP-MAP", ignoreCase = true)

        /** WebVTT is also used to list preview pictures for the time bar. */
        internal fun isPictureIndex(bytes: ByteArray) = head(bytes).contains("#xywh=", ignoreCase = true)

        private fun head(bytes: ByteArray) = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)

        private fun openHttps(url: String): InputStream {
            if (!url.startsWith("https://", ignoreCase = true) || !Input.isValidHttpUrl(url)) throw IOException("not https")
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", ZincPlayers.USER_AGENT)
            val ok = try { c.responseCode == 200 } catch (e: IOException) { c.disconnect(); throw e }
            if (!ok) { c.disconnect(); throw IOException("refused") }
            return c.inputStream
        }
    }
}
