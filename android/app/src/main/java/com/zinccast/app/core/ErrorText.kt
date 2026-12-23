package com.zinccast.app.core

/**
 * Plain-language errors (content fundamentals: what happened, the likely cause, one next step).
 * The technical detail follows in parentheses only where support needs it. Pure; unit-tested.
 */
object ErrorText {
    fun describe(code: String, action: Action, tv: String?, detail: String? = null): String {
        val t = tv ?: "The TV"
        // Live channels are fetched by the phone first (the relay), so a download timeout is the
        // channel's failure, not the TV's.
        if (code == "timeout" && detail?.contains("download from") == true)
            return "The channel didn't respond in time. It may be offline. Try again or pick another channel."
        return when (code) {
            "network_unavailable" -> "This phone isn't on Wi-Fi. Connect to the same Wi-Fi as your TV."
            "source_unavailable" ->
                if (detail != null && Regex("HTTP (401|403|451)\\b").containsMatchIn(detail))
                    "This site only lets its own player load this video, so it can't be cast. You can keep watching it in the Browser."
                else "This video or channel isn't available right now. It may be offline or blocked in your region."
            "timeout", "renderer_unavailable" -> "$t didn't answer. Is it switched on and on this Wi-Fi?"
            "renderer_not_found" -> "$t is no longer on the network. Search for TVs again."
            "no_renderer_selected" -> "Choose a TV first."
            "invalid_device", "protocol_error", "invalid_endpoint", "response_too_large" ->
                if (action == Action.ADD) "That address isn't a DLNA TV on this network. Check the link and try again."
                else "$t answered in a way ${Edition.NAME} can't use (${code.replace('_', ' ')})."
            "unsupported_media" -> "$t can't play this kind of video${detail?.let { " ($it)" } ?: ""}. Try Play on this phone."
            "playback_failed", "soap_fault" -> {
                val upnp = upnpCode(detail)
                val ref = upnp?.let { " (UPnP $it)" } ?: ""
                when {
                    action == Action.CAST && detail?.contains("before any video arrived") == true ->
                        "$t stopped loading the video before it started. Try again, or play it on this phone."
                    action == Action.CAST && upnp == 716 ->
                        "$t couldn't open this link. Many TVs can't play https links or links that need a sign-in. Try Play on this phone."
                    action == Action.CAST -> "$t couldn't play this video. It may not support the format$ref."
                    else -> "$t didn't accept that command$ref."
                }
            }
            "invalid_state" -> "$t isn't ready for that yet. Try again in a moment."
            "operation_cancelled" -> "Cancelled."
            "shut_down" -> "${Edition.NAME} is restarting. Try again."
            else -> "Something went wrong ($code). Try again."
        }
    }

    /** "upnpCode=716" (exception text) or "UPnP error Some(716)" / "UPnP error 716" (event text). */
    fun upnpCode(detail: String?): Int? =
        detail?.let { Regex("(?:upnpCode=|UPnP error (?:Some\\()?)(\\d{3,4})").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    enum class Action { CAST, CONTROL, CONNECT, ADD, SCAN }
}
