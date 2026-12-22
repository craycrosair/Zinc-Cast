package com.zinccast.app.cast

import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle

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
