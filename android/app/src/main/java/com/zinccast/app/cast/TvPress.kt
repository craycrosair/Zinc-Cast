package com.zinccast.app.cast

/**
 * Play and pause as the user pressed them, against what the TV says. A press shows at once and holds
 * until the TV has followed or has had its time; a pause nobody pressed here came from the TV itself.
 */
class TvPress(private val now: () -> Long) {
    private var asked: Boolean? = null
    private var askedAt = 0L
    /** Skips, a new video or another sound can stop the picture for a moment: that's no press. */
    private var quietUntil = 0L
    private var media: String? = null
    private var plays: Boolean? = null

    /** The TV was paused, and not from this phone. */
    var pausedByTv = false; private set

    /** Play (true) or pause was pressed on this phone. */
    fun asked(play: Boolean) {
        asked = play; askedAt = now()
        // A Play that the TV refuses is taken back: that's no pause of its own either.
        if (play) { pausedByTv = false; busy() }
    }

    /** The TV said no: what it does counts again. */
    fun refused() { asked = null }

    fun busy() { quietUntil = now() + QUIET_MS }

    /** What to show while the TV hasn't followed yet; null once it has. */
    val waitingFor: Boolean? get() = asked?.takeIf { it != plays && now() - askedAt < FOLLOW_MS }

    /** The TV's answer; call it only while the TV plays or is paused. */
    fun report(playing: Boolean, media: String?) {
        if (media != this.media) { this.media = media; plays = playing; asked = null; pausedByTv = false; return }
        if (playing == plays) return
        plays = playing
        pausedByTv = !playing && asked != false && now() >= quietUntil
        asked = null
    }

    companion object {
        const val FOLLOW_MS = 3_000L
        const val QUIET_MS = 6_000L
    }
}
