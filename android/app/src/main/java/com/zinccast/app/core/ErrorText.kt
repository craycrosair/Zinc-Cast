package com.zinccast.app.core

/**
 * Plain-language errors (content fundamentals: what happened, the likely cause, one next step).
 * The technical detail follows in parentheses only where support needs it. Pure; unit-tested.
 */
object ErrorText {
    fun describe(code: String, action: Action, tv: String?, detail: String? = null): String {
        val t = tv ?: "The TV"
        return when (code) {
            "network_unavailable" -> "This phone isn't on Wi-Fi. Connect to the same Wi-Fi as your TV."
            "timeout", "renderer_unavailable" -> "$t didn't answer. Is it switched on and on this Wi-Fi?"
            "renderer_not_found" -> "$t is no longer on the network. Search for TVs again."
            "no_renderer_selected" -> "Choose a TV first."
            "invalid_device", "protocol_error", "invalid_endpoint", "response_too_large" ->
                if (action == Action.ADD) "That address isn't a DLNA TV on this network. Check the link and try again."
                else "$t answered in a way Zinc Cast can't use (${code.replace('_', ' ')})."
            "unsupported_media" -> "$t can't play this kind of video${detail?.let { " ($it)" } ?: ""}. Try Play on this phone."
            "playback_failed", "soap_fault" -> when (action) {
                Action.CAST -> "$t couldn't play this video. It may not support the format${detail?.let { " ($it)" } ?: ""}."
                else -> "$t didn't accept that command${detail?.let { " ($it)" } ?: ""}."
            }
            "invalid_state" -> "$t isn't ready for that yet. Try again in a moment."
            "operation_cancelled" -> "Cancelled."
            "shut_down" -> "Zinc Cast is restarting. Try again."
            else -> "Something went wrong${detail?.let { " ($it)" } ?: ""}. Try again."
        }
    }

    enum class Action { CAST, CONTROL, CONNECT, ADD, SCAN }
}
