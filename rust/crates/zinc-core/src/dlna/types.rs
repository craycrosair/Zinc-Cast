//! DLNA Data types and Playback State machine models

use serde::{Deserialize, Serialize};
use std::time::Duration;

/// High-level playback state for the Zinc Cast player.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum PlaybackState {
    /// No media is loaded or playback has been reset.
    Idle,
    /// Direct URL is being sent to renderer and buffer is initializing.
    Loading,
    /// Media is actively playing on the renderer.
    Playing,
    /// Playback is paused on the renderer.
    Paused,
    /// Playback is stopped on the renderer.
    Stopped,
    /// An error occurred during connection, action execution, or playback.
    Error,
}

/// Comprehensive playback status returned to UI and callers.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PlaybackStatus {
    /// Current high-level state.
    pub state: PlaybackState,
    /// Raw transport state reported by the device (e.g. "PLAYING", "PAUSED_PLAYBACK", "STOPPED").
    pub raw_transport_state: String,
    /// Active media URI currently loaded on the renderer.
    pub media_url: Option<String>,
    /// Active media title.
    pub media_title: Option<String>,
    /// Current playback position in milliseconds.
    pub position_ms: u64,
    /// Total duration in milliseconds (if known/reported).
    pub duration_ms: Option<u64>,
    /// Friendly error message if state == Error.
    pub error_message: Option<String>,
}

impl Default for PlaybackStatus {
    fn default() -> Self {
        Self {
            state: PlaybackState::Idle,
            raw_transport_state: "NO_MEDIA_PRESENT".to_string(),
            media_url: None,
            media_title: None,
            position_ms: 0,
            duration_ms: None,
            error_message: None,
        }
    }
}

/// Result of a GetTransportInfo UPnP SOAP query.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransportInfo {
    /// Transport state (`"PLAYING"`, `"PAUSED_PLAYBACK"`, `"STOPPED"`, `"TRANSITIONING"`, etc.)
    pub current_transport_state: String,
    /// Transport status (`"OK"`, `"ERROR_OCCURRED"`, etc.)
    pub current_transport_status: String,
    /// Playback speed (`"1"`)
    pub current_speed: String,
}

/// Result of a GetPositionInfo UPnP SOAP query.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PositionInfo {
    /// Active track number (usually 1).
    pub track: u32,
    /// Total track duration.
    pub track_duration: Option<Duration>,
    /// Current relative playback position.
    pub rel_time: Duration,
    /// URI of currently playing track.
    pub track_uri: Option<String>,
}

/// Parses standard UPnP time format "HH:MM:SS" or "HH:MM:SS.mmm" into Duration.
pub fn parse_upnp_duration(time_str: &str) -> Option<Duration> {
    let s = time_str.trim();
    if s.is_empty() || s == "NOT_IMPLEMENTED" || s == "0" || s == "00:00:00" {
        return None;
    }

    let parts: Vec<&str> = s.split(':').collect();
    if parts.len() != 3 {
        return None;
    }

    let hours: u64 = parts[0].parse().ok()?;
    let minutes: u64 = parts[1].parse().ok()?;

    // Handle possible subseconds in seconds part (e.g. "12.345")
    let sec_parts: Vec<&str> = parts[2].split('.').collect();
    let seconds: u64 = sec_parts[0].parse().ok()?;
    let millis: u64 = if sec_parts.len() > 1 {
        let frac_str = format!("{:0<3}", sec_parts[1]);
        frac_str[..3].parse().unwrap_or(0)
    } else {
        0
    };

    let total_millis = (hours * 3600 + minutes * 60 + seconds) * 1000 + millis;
    Some(Duration::from_millis(total_millis))
}

/// Formats a Duration into UPnP "HH:MM:SS" format.
pub fn format_upnp_duration(d: Duration) -> String {
    let total_secs = d.as_secs();
    let hours = total_secs / 3600;
    let minutes = (total_secs % 3600) / 60;
    let seconds = total_secs % 60;
    format!("{hours:02}:{minutes:02}:{seconds:02}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_upnp_duration() {
        assert_eq!(
            parse_upnp_duration("01:23:45"),
            Some(Duration::from_secs(1 * 3600 + 23 * 60 + 45))
        );
        assert_eq!(
            parse_upnp_duration("00:00:15.500"),
            Some(Duration::from_millis(15500))
        );
        assert_eq!(parse_upnp_duration("NOT_IMPLEMENTED"), None);
        assert_eq!(parse_upnp_duration(""), None);
    }

    #[test]
    fn test_format_upnp_duration() {
        let d = Duration::from_secs(3665);
        assert_eq!(format_upnp_duration(d), "01:01:05");
    }
}
