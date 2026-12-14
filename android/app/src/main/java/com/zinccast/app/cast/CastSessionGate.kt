package com.zinccast.app.cast

/**
 * Decides which Cast session callbacks still matter. Pure (generic over the session type) so it is
 * unit-tested without the Cast SDK.
 *
 * The SDK ends a session asynchronously: after the app asks to end it (the user picked a DLNA TV,
 * cancelled while connecting, or picked another Chromecast) its `ending/ended/startFailed`
 * callbacks still arrive later. Those must not be reported to the user as failures, must not end
 * the newly chosen target, and must not reactivate the old one. The app therefore marks the
 * session as **dropped** the moment it decides to end it; any later callback for a dropped session
 * is ignored, while callbacks for the next session are delivered normally.
 */
class CastSessionGate<S : Any> {
    private var current: S? = null
    private val dropped = ArrayList<S>(2)

    /** A session is starting or resuming: it becomes the one the app follows. */
    fun follow(session: S) {
        if (isDropped(session)) return
        current = session
    }

    /** True when callbacks for [session] should reach the app. */
    fun shouldDeliver(session: S): Boolean = !isDropped(session)

    /** The app decided to end the followed session (and any session still starting). */
    fun dropCurrent(alsoDrop: S? = null) {
        current?.let { remember(it) }
        alsoDrop?.let { remember(it) }
        current = null
    }

    /** The session finished (ended / failed): forget it entirely. */
    fun finished(session: S) {
        if (current === session) current = null
        dropped.removeAll { it === session }
    }

    fun followed(): S? = current

    private fun isDropped(session: S) = dropped.any { it === session }

    private fun remember(session: S) {
        if (dropped.none { it === session }) dropped.add(session)
        while (dropped.size > MAX_DROPPED) dropped.removeAt(0)
    }

    private companion object {
        const val MAX_DROPPED = 4
    }
}
