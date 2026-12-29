package com.zinccast.app.media

/**
 * When the music bar at the bottom shows: while a song plays or loads. After a pause it stays for a
 * moment, so that a second press plays on and a short interruption doesn't make it come and go. A song
 * from an earlier time never brings it up; that one waits on the Music screen. Pure.
 */
class MusicBarRule(private val now: () -> Long, private val stay: (Long) -> Long = { it }) {
    private var shown = false
    private var until: Long? = null

    /** Whether the bar shows now. Asked with every change, and again at [leavesAt]. */
    fun shows(phase: MusicUiState.Phase): Boolean {
        when (phase) {
            MusicUiState.Phase.PLAYING, MusicUiState.Phase.PREPARING -> { shown = true; until = null }
            MusicUiState.Phase.IDLE, MusicUiState.Phase.RESTORED -> { shown = false; until = null }
            MusicUiState.Phase.PAUSED, MusicUiState.Phase.ENDED, MusicUiState.Phase.ERROR -> if (shown) {
                val end = until ?: (now() + stay(if (phase == MusicUiState.Phase.ENDED) ENDED_MS else PAUSED_MS)).also { until = it }
                if (now() >= end) { shown = false; until = null }
            }
        }
        return shown
    }

    /** When a bar that no longer plays goes away. */
    val leavesAt: Long? get() = until

    companion object {
        const val PAUSED_MS = 8_000L
        const val ENDED_MS = 3_000L
    }
}
