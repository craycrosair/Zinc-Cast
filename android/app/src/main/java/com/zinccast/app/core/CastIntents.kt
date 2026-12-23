package com.zinccast.app.core

import java.security.SecureRandom

/**
 * Guards the "Cast" hand-off from the phone player to MainActivity (DL-20).
 *
 * MainActivity is exported (it is the launcher activity), so any app can send it an explicit
 * intent with the cast action. Without a guard, another app could make Zinc Cast open a
 * `content://` or `file://` URI with Zinc Cast's own grants and serve it to the TV, or cast any
 * link it likes. The player attaches a per-process secret that only code in this process knows;
 * MainActivity casts only when the secret matches. It is never persisted or logged, and a new
 * process gets a new one (a stale intent from before a restart is simply refused).
 */
object CastIntents {
    const val EXTRA_NONCE = "com.zinccast.app.cast.NONCE"

    /** What the Share menu handed to ShareActivity, passed on to MainActivity with the nonce. */
    const val ACTION_SHARED = "com.zinccast.app.action.SHARED"
    const val EXTRA_SHARED_LINK = "zinc.shared_link"
    const val EXTRA_SHARED_FILE = "zinc.shared_file"
    const val EXTRA_SHARED_MIME = "zinc.shared_mime"

    private val nonce: String = newNonce(SecureRandom())

    /** The secret to attach to an in-app cast intent. */
    fun nonce(): String = nonce

    /** Whether [candidate] (the intent's nonce extra) came from this process. */
    fun accepts(candidate: String?): Boolean = matches(nonce, candidate)

    internal fun newNonce(random: SecureRandom): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Constant-time comparison; null or a different length never matches. */
    internal fun matches(expected: String, candidate: String?): Boolean {
        if (candidate == null || candidate.length != expected.length) return false
        var diff = 0
        for (i in expected.indices) diff = diff or (expected[i].code xor candidate[i].code)
        return diff == 0
    }
}
