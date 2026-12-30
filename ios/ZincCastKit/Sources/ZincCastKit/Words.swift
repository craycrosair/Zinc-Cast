import Foundation

/// TV names as people say them; lists that have to tell two TVs apart show the full one.
public enum TVNames {
    private static let maker = Pattern("^\\[([^\\]]{1,20})\\]\\s*", ignoreCase: false)
    private static let brackets = Pattern("\\s*[(\\[][^)\\]]*[)\\]]\\s*$", ignoreCase: false)
    /// "NANO79TND", "43PUS7304/12": capitals and digits mixed.
    private static let model = Pattern("^(?=.*\\d)(?=.*[A-Z])[A-Z0-9][A-Z0-9/\\-_.]{4,}$", ignoreCase: false)

    /// "[LG] webOS TV NANO79TND" is "LG webOS TV"; a name somebody gave stays as it is.
    public static func short(_ name: String) -> String {
        let full = name.trimmingCharacters(in: .whitespaces)
        let made = maker.first(in: full).map { $0.groups[1] + " " + full[$0.range.upperBound...] } ?? full
        let plain = brackets.replacing(in: made, with: "").trimmingCharacters(in: .whitespaces)
        let words = plain.split(separator: " ").map(String.init)
        let kept = words.enumerated().filter { $0.offset == 0 || !model.matches($0.element) }.map(\.element)
        let out = (kept.count >= 2 ? kept : words).joined(separator: " ")
        return out.isEmpty ? full : out
    }
}

/// What happened, the likely cause and one next step.
public enum ErrorWords {
    public enum Action: Sendable { case cast, control, connect, add, scan }

    public static func describe(_ code: String, _ action: Action, tv: String?, detail: String? = nil) -> String {
        let t = tv ?? "The TV"
        if code == "timeout", detail?.contains("download from") == true { return "The channel didn't respond in time. It may be offline. Try again or pick another channel." }
        switch code {
        case "network_unavailable": return "This iPhone isn't on Wi-Fi. Connect to the same Wi-Fi as your TV."
        case "source_unavailable":
            return detail.map { d in ["HTTP 401", "HTTP 403", "HTTP 451"].contains { d.contains($0) } } == true
                ? "This site only lets its own player load this video, so it can't be cast. You can keep watching it in the Browser."
                : "This video or channel isn't available right now. It may be offline or blocked in your region."
        case "timeout", "renderer_unavailable": return "\(t) didn't answer. Is it switched on and on this Wi-Fi?"
        case "renderer_not_found": return "\(t) is no longer on the network. Search for TVs again."
        case "no_renderer_selected": return "Choose a TV first."
        case "invalid_device", "protocol_error", "invalid_endpoint", "response_too_large":
            return action == .add ? "That address isn't a DLNA TV on this network. Check the address and try again."
                : "\(t) answered in a way Zinc Cast can't use (\(code.replacingOccurrences(of: "_", with: " ")))."
        case "unsupported_media": return "\(t) can't play this kind of video\(detail.map { " (\($0))" } ?? ""). Try Play on this iPhone."
        case "playback_failed", "soap_fault":
            let upnp = upnpCode(detail), ref = upnp.map { " (UPnP \($0))" } ?? ""
            if action == .cast {
                if detail?.contains("before any video arrived") == true { return "\(t) stopped loading the video before it started. Try again, or play it on this iPhone." }
                if upnp == 716 { return "\(t) couldn't open this link. Many TVs can't play https links or links that need a sign-in. Try Play on this iPhone." }
                return "\(t) couldn't play this video. It may not support the format\(ref)."
            }
            return "\(t) didn't accept that command\(ref)."
        case "invalid_state": return "\(t) isn't ready for that yet. Try again in a moment."
        case "operation_cancelled": return "Cancelled."
        case "shut_down": return "Zinc Cast is restarting. Try again."
        default: return "Something went wrong (\(code)). Try again."
        }
    }

    private static let upnp = Pattern("(?:upnpCode[=:] ?|UPnP error (?:Some\\()?)(\\d{3,4})")
    public static func upnpCode(_ detail: String?) -> Int? { detail.flatMap { upnp.first(in: $0) }.flatMap { Int($0.groups[1]) } }
}
