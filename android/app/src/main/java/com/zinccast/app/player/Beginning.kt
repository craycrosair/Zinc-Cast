package com.zinccast.app.player

import java.util.Locale

/** What to ask before a video that was left in the middle begins: the words, not the look. Pure. */
data class ResumeQuestion(val positionMs: Long, val durationMs: Long) {
    val title get() = "Resume where you left off?"
    val stopped get() = if (durationMs > 0) "You stopped at ${clock(positionMs)} of ${clock(durationMs)}." else "You stopped at ${clock(positionMs)}."
    val resume get() = "Resume from ${clock(positionMs)}"
    val startOver get() = "Start over"

    /** "2:05", "1:02:05". */
    private fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}

/** Where a video begins, on this phone and on a TV alike. Pure. */
sealed interface Beginning {
    data object Start : Beginning
    /** Goes on at [positionMs] without a question, and says so. */
    data class GoOn(val positionMs: Long) : Beginning
    data class Ask(val question: ResumeQuestion) : Beginning

    companion object {
        /** Someone who saw less than this only looked in: it begins at the beginning, without a question. */
        const val SEEN_MS = 30_000L

        /**
         * For a video left at [positionMs]. [byHand]: someone opened this very video. One that comes by
         * itself (the next in a folder or queue) never waits for an answer.
         */
        fun of(positionMs: Long, durationMs: Long, byHand: Boolean): Beginning = when {
            positionMs < SEEN_MS || !ResumePolicy.shouldResume(positionMs, durationMs) -> Start
            byHand -> Ask(ResumeQuestion(positionMs, durationMs))
            else -> GoOn(positionMs)
        }
    }
}
