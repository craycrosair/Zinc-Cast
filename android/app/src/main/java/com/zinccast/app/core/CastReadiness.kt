package com.zinccast.app.core

import com.zinccast.core.CastVerdict
import com.zinccast.core.MediaCheck
import com.zinccast.core.SourceKind

/**
 * What the Browser's video sheet says about a source after the Rust core checked it
 * (`ZincEngine.checkMedia`), and which actions it allows. Pure; unit-tested.
 *
 * Honest by construction: "Ready" only when the TV path actually loaded the source's first
 * byte or playlist; a provider's refusal is shown as such, never as a cast attempt.
 */
sealed class Readiness {
    object Checking : Readiness()
    data class Known(val check: MediaCheck) : Readiness()
    data class Failed(val message: String) : Readiness()
}

object CastReadiness {

    /**
     * [chromecast]: a Chromecast is the target. It fetches the media itself, so what only this
     * phone's relay to a DLNA TV can't carry (DASH, AV1, VP9) is no reason against it.
     */
    fun canCast(r: Readiness, chromecast: Boolean = false): Boolean = r is Readiness.Known && when (r.check.verdict) {
        CastVerdict.READY, CastVerdict.LOCAL_NETWORK -> true
        CastVerdict.UNSUPPORTED -> chromecast && leftToChromecast(r.check)
        else -> false
    }

    private fun leftToChromecast(c: MediaCheck) =
        (c.kind == SourceKind.DASH || c.kind == SourceKind.HLS) &&
            listOf("DRM", "encrypted", "answered with").none { c.detail.contains(it) }

    /** Containers that Google's list of supported media for the Default Media Receiver leaves out. */
    private fun unlikelyOnChromecast(c: MediaCheck): String? = when (c.mime?.substringBefore(';')?.trim()?.lowercase()) {
        "video/x-matroska", "application/x-matroska" -> "MKV"
        "video/x-msvideo", "video/avi" -> "AVI"
        "video/x-flv" -> "FLV"
        "video/x-ms-wmv", "video/x-ms-asf" -> "WMV"
        "video/mp2t" -> if (c.kind == SourceKind.PROGRESSIVE) "TS" else null
        else -> null
    }

    /**
     * Whether "Play on this phone" is offered: anything the TV path could load, plus DASH (the
     * phone player handles it). A restricted or unavailable source would fail on the phone the
     * same way, so it is not offered. `http` links open in another app (see PlayerLinks).
     */
    fun canPlayOnPhone(r: Readiness): Boolean = r is Readiness.Known && when (r.check.verdict) {
        CastVerdict.READY, CastVerdict.LOCAL_NETWORK -> true
        CastVerdict.UNSUPPORTED -> r.check.kind == SourceKind.DASH
        else -> false
    }

    /** `inPage`: the source is the page's own player, which keeps working in the Browser. */
    fun status(r: Readiness, provider: String, inPage: Boolean = false, chromecast: Boolean = false): String {
        val stay = if (inPage) " You can keep watching it here in the Browser." else ""
        return when (r) {
            Readiness.Checking -> "Checking whether your TV can play it…"
            is Readiness.Failed -> r.message
            is Readiness.Known -> {
                val c = r.check
                when (c.verdict) {
                    CastVerdict.READY -> unlikelyOnChromecast(c)?.takeIf { chromecast }
                        ?.let { "A Chromecast may not play $it files. You can try it." } ?: ("Ready to cast" + size(c))
                    CastVerdict.LOCAL_NETWORK -> "Ready to cast (on your network)"
                    CastVerdict.RESTRICTED -> "Can't be cast: $provider only lets its own player load this video.$stay"
                    CastVerdict.UNAVAILABLE ->
                        "Not available right now" + (c.httpStatus?.let { " (HTTP $it)" } ?: "") + ". It may be offline or removed."
                    CastVerdict.UNSUPPORTED ->
                        if (canCast(r, chromecast)) "This phone can't check it, but a Chromecast may play it."
                        else if (c.kind == SourceKind.DASH) "Only a Chromecast can play DASH streams. You can play it on this phone."
                        else "Can't be cast: ${subject(c.detail, provider)}.$stay"
                }
            }
        }
    }

    /** "the link answered with …" → "Dailymotion answered with …"; other details unchanged. */
    private fun subject(detail: String, provider: String) =
        if (detail.startsWith("the link ")) provider + " " + detail.removePrefix("the link ") else detail

    private fun size(c: MediaCheck): String {
        val b = c.sizeBytes?.toLong() ?: return ""
        val text = when {
            b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> "${b shr 20} MB"
            else -> return ""
        }
        return " · $text"
    }

    /** "HLS stream" style label for a detected source. */
    fun kindLabel(kind: String): String = when (kind) {
        "HLS" -> "HLS stream"
        "DASH" -> "DASH stream"
        else -> kind
    }
}
