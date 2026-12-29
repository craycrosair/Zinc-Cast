package com.zinccast.app.cast

import android.util.Log
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle
import com.zinccast.core.ZincException
import com.zinccast.core.errorCode
import java.io.IOException

/**
 * What happens to the subtitle file a person chose for a video when that video goes to a TV. Pure.
 *
 * The phone's media server hands a subtitle file over: beside a video it serves itself, or alone
 * when the Chromecast loads the video from the web. A DLNA TV gets the file with the video, named in
 * the ways that LG and Samsung TVs look for. No TV says whether it shows them, and neither does the app.
 */
object CastSubtitles {
    /** Said once for each TV. */
    const val MAY_BE_IGNORED = "Subtitles sent. If they don't show, turn them on with the TV's own remote. Some TVs can't show them."
    const val FORMAT_UNSUPPORTED = "This kind of subtitle file (TTML) can't be sent to a TV."
    const val UNREADABLE = "This subtitle file can't be read."
    const val NOT_SENT = "The subtitle file couldn't be sent, so the video plays without it."

    /** The receiver needs a language for a subtitle track; this is the code for "not known". */
    const val UNKNOWN_LANGUAGE = "und"

    sealed interface Decision {
        /** No subtitle file is chosen: nothing to do and nothing to say. */
        data object Nothing : Decision
        data class Send(val file: ImportedSubtitle) : Decision
        /** The video is cast without it and the person is told why, in one of this object's fixed texts. */
        data class Tell(val userMessage: String) : Decision
    }

    /**
     * [choice] is what the player last showed for this video and [files] its files.
     */
    fun decide(choice: SubtitleChoice?, files: List<ImportedSubtitle>): Decision {
        val id = (choice as? SubtitleChoice.Imported)?.id ?: return Decision.Nothing
        val file = files.firstOrNull { it.id == id } ?: return Decision.Nothing // deleted since
        return when {
            file.format == SubtitleImport.Format.TTML -> Decision.Tell(FORMAT_UNSUPPORTED)
            else -> Decision.Send(file)
        }
    }

    /** The served [url] of [file] as the receiver's track. */
    fun track(file: ImportedSubtitle, url: String) =
        ChromecastMedia.SubtitleTrack(url, ChromecastMedia.cleanTitle(file.label), file.language ?: UNKNOWN_LANGUAGE)
}

/**
 * Finds the subtitle file the player last showed for a video and has the phone serve it. A problem
 * with it never stops the video: it becomes [Result.note]. Worker thread only.
 */
class CastSubtitleSource(
    private val memory: PlaybackMemory,
    private val files: Files,
    /**
     * Serves the file, moved by the offset (positive = later), and returns its URLs: beside the
     * media at that URL, or alone (null) when the phone serves no media.
     */
    private val attach: suspend (servedUrl: String?, file: ByteArray, offsetMs: Long) -> List<String>,
    /** The film's own subtitles, if some of those are chosen; they go the same way as a file. */
    private val inside: suspend (url: String) -> PhoneFilms.Inside? = { null },
) {
    /** The imported files of a video, by the player's key for it. */
    interface Files {
        fun list(key: String): List<ImportedSubtitle>
        /** Throws [IOException] when the file is gone. */
        fun read(key: String, file: ImportedSubtitle): ByteArray

        class Of(private val library: SubtitleLibrary) : Files {
            override fun list(key: String) = library.list(key)
            override fun read(key: String, file: ImportedSubtitle) = library.fileOf(key, file).readBytes()
        }
    }

    class Result(
        /** For a Chromecast: where the phone serves them. */
        val tracks: List<ChromecastMedia.SubtitleTrack> = emptyList(),
        val note: String? = null,
        /** For a DLNA TV: the file goes along with the video. */
        val file: ForTv? = null,
    )

    class ForTv(val data: ByteArray, val offsetMs: Long)

    /** [servedUrl]: where the phone serves the video [url], null when the TV loads it from the web. */
    suspend fun prepare(url: String, chromecast: Boolean, servedUrl: String?): Result {
        val key = PlaybackKeys.of(url)
        val chosen = memory.get(key)
        val offsetMs = chosen?.subtitleOffsetMs ?: 0
        if (chosen?.subtitle !is SubtitleChoice.Imported) { // no need to list files
            val own = inside(url) ?: return Result()
            val data = own.data ?: return Result(note = own.note)
            return send(chromecast, servedUrl, offsetMs, { data }) {
                ChromecastMedia.SubtitleTrack(it, ChromecastMedia.cleanTitle(own.label), own.language ?: CastSubtitles.UNKNOWN_LANGUAGE)
            }
        }
        return when (val d = CastSubtitles.decide(chosen.subtitle, files.list(key))) {
            CastSubtitles.Decision.Nothing -> Result()
            is CastSubtitles.Decision.Tell -> Result(note = d.userMessage)
            is CastSubtitles.Decision.Send -> send(chromecast, servedUrl, offsetMs, { files.read(key, d.file) }) { CastSubtitles.track(d.file, it) }
        }
    }

    private suspend fun send(
        chromecast: Boolean, servedUrl: String?, offsetMs: Long,
        read: () -> ByteArray, track: (String) -> ChromecastMedia.SubtitleTrack,
    ): Result = try {
        if (chromecast) Result(tracks = attach(servedUrl, read(), offsetMs).map(track))
        else Result(file = ForTv(read(), offsetMs))
    } catch (e: IOException) {
        log(e.javaClass.simpleName)
        Result(note = CastSubtitles.UNREADABLE)
    } catch (e: ZincException) {
        log(errorCode(e))
        Result(note = if (e is ZincException.UnsupportedMedia) CastSubtitles.UNREADABLE else CastSubtitles.NOT_SENT)
    }

    private fun log(what: String) { runCatching { Log.w("ZincCast", "subtitles for cast: $what") } }
}
