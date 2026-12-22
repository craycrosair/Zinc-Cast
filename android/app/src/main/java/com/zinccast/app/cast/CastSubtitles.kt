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
 * Only the phone's media server can hand a subtitle file over, and only beside a video it serves
 * itself. A Chromecast reads it from there. DLNA has no common way to do it, and the app never
 * guesses from a TV's name or from the video playing.
 */
object CastSubtitles {
    const val DLNA_UNSUPPORTED = "This TV can't show subtitle files from Zinc Cast."
    const val WEB_VIDEO = "Your subtitle file wasn't sent. That works only for videos stored on this phone."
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
     * [choice] is what the player last showed for this video and [files] its imported files.
     * [phoneFile]: the phone serves the video itself.
     */
    fun decide(choice: SubtitleChoice?, files: List<ImportedSubtitle>, chromecast: Boolean, phoneFile: Boolean): Decision {
        val id = (choice as? SubtitleChoice.Imported)?.id ?: return Decision.Nothing
        val file = files.firstOrNull { it.id == id } ?: return Decision.Nothing // deleted since
        return when {
            !chromecast -> Decision.Tell(DLNA_UNSUPPORTED)
            !phoneFile -> Decision.Tell(WEB_VIDEO)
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
    /** Serves the file, moved by the offset (positive = later), beside the media; returns its URLs. */
    private val attach: (servedUrl: String, file: ByteArray, offsetMs: Long) -> List<String>,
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

    class Result(val tracks: List<ChromecastMedia.SubtitleTrack> = emptyList(), val note: String? = null)

    /** [servedUrl]: where the phone serves the video [url], null when the TV loads it from the web. */
    fun prepare(url: String, chromecast: Boolean, servedUrl: String?): Result {
        val key = PlaybackKeys.of(url)
        val chosen = memory.get(key) ?: return Result()
        if (chosen.subtitle !is SubtitleChoice.Imported) return Result() // no need to list files
        return when (val d = CastSubtitles.decide(chosen.subtitle, files.list(key), chromecast, phoneFile = servedUrl != null)) {
            CastSubtitles.Decision.Nothing -> Result()
            is CastSubtitles.Decision.Tell -> Result(note = d.userMessage)
            is CastSubtitles.Decision.Send -> try {
                val served = attach(servedUrl.orEmpty(), files.read(key, d.file), chosen.subtitleOffsetMs)
                Result(tracks = served.map { CastSubtitles.track(d.file, it) })
            } catch (e: IOException) {
                log(e.javaClass.simpleName)
                Result(note = CastSubtitles.UNREADABLE)
            } catch (e: ZincException) {
                log(errorCode(e))
                Result(note = if (e is ZincException.UnsupportedMedia) CastSubtitles.UNREADABLE else CastSubtitles.NOT_SENT)
            }
        }
    }

    private fun log(what: String) { runCatching { Log.w("ZincCast", "subtitles for cast: $what") } }
}
