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

    fun canCast(r: Readiness): Boolean =
        r is Readiness.Known && (r.check.verdict == CastVerdict.READY || r.check.verdict == CastVerdict.LOCAL_NETWORK)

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
    fun status(r: Readiness, provider: String, inPage: Boolean = false): String {
        val stay = if (inPage) " You can keep watching it here in the Browser." else ""
        return when (r) {
            Readiness.Checking -> "Checking whether your TV can play it…"
            is Readiness.Failed -> r.message
            is Readiness.Known -> {
                val c = r.check
                when (c.verdict) {
                    CastVerdict.READY -> "Ready to cast" + size(c)
                    CastVerdict.LOCAL_NETWORK -> "Ready to cast (on your network)"
                    CastVerdict.RESTRICTED -> "Can't be cast: $provider only lets its own player load this video.$stay"
                    CastVerdict.UNAVAILABLE ->
                        "Not available right now" + (c.httpStatus?.let { " (HTTP $it)" } ?: "") + ". It may be offline or removed."
                    CastVerdict.UNSUPPORTED ->
                        if (c.kind == SourceKind.DASH) "Your TV can't play DASH streams. You can play it on this phone."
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
