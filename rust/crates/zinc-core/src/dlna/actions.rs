//! AVTransport / RenderingControl / ConnectionManager action payloads and result mapping.

use crate::cast::{PlaybackState, RemoteStatus};
use crate::error::{CoreError, Result};
use crate::media::escape_xml;
use std::collections::HashMap;
use std::time::Duration;

pub const AV_TRANSPORT_URN: &str = "urn:schemas-upnp-org:service:AVTransport:1";
pub const RENDERING_CONTROL_URN: &str = "urn:schemas-upnp-org:service:RenderingControl:1";
pub const CONNECTION_MANAGER_URN: &str = "urn:schemas-upnp-org:service:ConnectionManager:1";

/// `<u:Action xmlns:u="urn">args</u:Action>`. `args` must already be escaped.
#[must_use]
pub fn action_body(urn: &str, action: &str, args: &str) -> String {
    format!("<u:{action} xmlns:u=\"{urn}\">{args}</u:{action}>")
}

#[must_use]
pub fn set_av_transport_uri_args(uri: &str, didl: &str) -> String {
    // DIDL-Lite is XML placed as *text* in CurrentURIMetaData, so it is escaped once more.
    format!(
        "<InstanceID>0</InstanceID><CurrentURI>{}</CurrentURI><CurrentURIMetaData>{}</CurrentURIMetaData>",
        escape_xml(uri),
        escape_xml(didl)
    )
}

pub const INSTANCE_ARGS: &str = "<InstanceID>0</InstanceID>";
pub const PLAY_ARGS: &str = "<InstanceID>0</InstanceID><Speed>1</Speed>";

#[must_use]
pub fn seek_args(target: Duration) -> String {
    format!(
        "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>{}</Target>",
        format_upnp_duration(target)
    )
}

#[must_use]
pub fn set_volume_args(volume: u8) -> String {
    format!(
        "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>{}</DesiredVolume>",
        volume.min(100)
    )
}

pub const GET_VOLUME_ARGS: &str = "<InstanceID>0</InstanceID><Channel>Master</Channel>";

/// Maps a renderer transport state to [`PlaybackState`].
///
/// Phase 0 evidence (P0-14, quirk Q05) recorded the vendor state `LG_TRANSITIONING`. Any state
/// containing `TRANSITIONING` is treated as loading. Unrecognised states map to `Unknown`
/// instead of silently keeping the previous state, as the Phase 2 code did.
#[must_use]
pub fn map_transport_state(raw: &str) -> PlaybackState {
    let s = raw.trim().to_ascii_uppercase();
    match s.as_str() {
        "PLAYING" => PlaybackState::Playing,
        "PAUSED_PLAYBACK" | "PAUSED_RECORDING" => PlaybackState::Paused,
        "STOPPED" => PlaybackState::Stopped,
        "NO_MEDIA_PRESENT" => PlaybackState::Idle,
        _ if s.contains("TRANSITIONING") => PlaybackState::Loading,
        _ => PlaybackState::Unknown,
    }
}

/// Quirk Q05: `Seek` is only dispatched from `PLAYING` or `PAUSED_PLAYBACK`, never while
/// (LG_)TRANSITIONING.
///
/// # Errors
/// [`CoreError::InvalidState`] for any other state.
pub fn check_seek_allowed(raw_state: &str) -> Result<()> {
    match map_transport_state(raw_state) {
        PlaybackState::Playing | PlaybackState::Paused => Ok(()),
        _ => Err(CoreError::InvalidState {
            detail: format!("seek refused while renderer is in state '{raw_state}' (requires PLAYING or PAUSED_PLAYBACK)"),
        }),
    }
}

/// Builds a [`RemoteStatus`] from `GetTransportInfo` and `GetPositionInfo` results.
#[must_use]
pub fn remote_status(
    transport: &HashMap<String, String>,
    position: &HashMap<String, String>,
) -> RemoteStatus {
    let raw_state = transport
        .get("CurrentTransportState")
        .cloned()
        .unwrap_or_else(|| "UNKNOWN".into());
    RemoteStatus {
        state: map_transport_state(&raw_state),
        raw_state,
        position: position
            .get("RelTime")
            .and_then(|s| parse_upnp_duration(s))
            .unwrap_or(Duration::ZERO),
        duration: position
            .get("TrackDuration")
            .and_then(|s| parse_upnp_duration(s)),
        track_uri: position.get("TrackURI").filter(|s| !s.is_empty()).cloned(),
    }
}

/// Parses `CurrentVolume`.
///
/// # Errors
/// [`CoreError::ProtocolError`] if missing or out of range (no silent 0 as in Phase 2).
pub fn parse_volume(values: &HashMap<String, String>) -> Result<u8> {
    let raw = values
        .get("CurrentVolume")
        .ok_or_else(|| CoreError::protocol("GetVolume response lacks CurrentVolume"))?;
    raw.trim()
        .parse::<u16>()
        .ok()
        .filter(|v| *v <= 100)
        .and_then(|v| u8::try_from(v).ok())
        .ok_or_else(|| CoreError::protocol(format!("invalid CurrentVolume '{raw}'")))
}

/// The volume range a renderer declares (`Volume` state variable, `allowedValueRange`), DL-05.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VolumeRange {
    pub min: u32,
    pub max: u32,
}

impl VolumeRange {
    /// UPnP's usual range, used when a renderer declares none (or nothing sensible).
    pub const DEFAULT: Self = Self { min: 0, max: 100 };
    /// Largest accepted maximum (UPnP volume is a ui2).
    pub const LIMIT: u32 = 65_535;

    /// A declared range, if usable (max > min, max ≤ 65535).
    #[must_use]
    pub fn new(min: u32, max: u32) -> Option<Self> {
        (max > min && max <= Self::LIMIT).then_some(Self { min, max })
    }

    /// App percent (0–100) → device value: `min + round(p·(max−min)/100)`.
    #[must_use]
    pub fn to_device(self, percent: u8) -> u32 {
        let p = u64::from(percent.min(100));
        let span = u64::from(self.max - self.min);
        self.min + u32::try_from((p * span + 50) / 100).unwrap_or(0)
    }

    /// Device value → app percent, clamped into the range first.
    #[must_use]
    pub fn to_percent(self, device: u32) -> u8 {
        let v = u64::from(device.clamp(self.min, self.max) - self.min);
        let span = u64::from(self.max - self.min);
        u8::try_from((v * 100 + span / 2) / span)
            .unwrap_or(100)
            .min(100)
    }
}

/// Reads `Volume`'s `allowedValueRange` from a RenderingControl SCPD document. `None` when the
/// document has no usable range (the caller then uses [`VolumeRange::DEFAULT`]).
#[must_use]
pub fn parse_volume_range(scpd: &str) -> Option<VolumeRange> {
    use quick_xml::events::Event;
    let mut reader = quick_xml::Reader::from_str(scpd);
    let mut path: Vec<String> = Vec::new();
    let (mut name, mut min, mut max) = (None::<String>, None::<u32>, None::<u32>);
    loop {
        match reader.read_event() {
            Ok(Event::Start(e)) => {
                let tag = String::from_utf8_lossy(e.local_name().as_ref()).to_string();
                if tag == "stateVariable" {
                    (name, min, max) = (None, None, None);
                }
                path.push(tag);
                if path.len() > 16 {
                    return None;
                }
            }
            Ok(Event::Text(t)) => {
                let text = t.decode().ok()?.trim().to_string();
                let leaf = path.last().map_or("", String::as_str);
                let parent = path.len().checked_sub(2).map_or("", |i| path[i].as_str());
                match (parent, leaf) {
                    ("stateVariable", "name") => name = Some(text),
                    ("allowedValueRange", "minimum") => min = text.parse().ok(),
                    ("allowedValueRange", "maximum") => max = text.parse().ok(),
                    _ => {}
                }
            }
            Ok(Event::End(e)) => {
                let tag = String::from_utf8_lossy(e.local_name().as_ref()).to_string();
                path.pop();
                if tag == "stateVariable" && name.as_deref() == Some("Volume") {
                    return VolumeRange::new(min?, max?);
                }
            }
            Ok(Event::Eof) | Err(_) => return None,
            _ => {}
        }
    }
}

/// `SetVolume` arguments for a device-scale value.
#[must_use]
pub fn set_device_volume_args(volume: u32) -> String {
    format!(
        "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>{}</DesiredVolume>",
        volume.min(VolumeRange::LIMIT)
    )
}

/// Parses `CurrentVolume` on the device's own scale (0–65535).
///
/// # Errors
/// [`CoreError::ProtocolError`] if missing or not a number in 0–65535.
pub fn parse_device_volume(values: &HashMap<String, String>) -> Result<u32> {
    let raw = values
        .get("CurrentVolume")
        .ok_or_else(|| CoreError::protocol("GetVolume response lacks CurrentVolume"))?;
    raw.trim()
        .parse::<u32>()
        .ok()
        .filter(|v| *v <= VolumeRange::LIMIT)
        .ok_or_else(|| CoreError::protocol(format!("invalid CurrentVolume '{raw}'")))
}

/// `SetMute` arguments.
#[must_use]
pub fn set_mute_args(muted: bool) -> String {
    format!(
        "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>{}</DesiredMute>",
        u8::from(muted)
    )
}

/// `X_SetSubtitle` arguments. LG TVs have this action beside the standard ones (seen in the SCPD of
/// an LG 43NANO79TND, `phase0/fixtures`): it switches the subtitles a video has on or off, and
/// can't choose among them.
pub const SUBTITLES_ON_ARGS: &str =
    "<InstanceID>0</InstanceID><DesiredSubtitle>ON</DesiredSubtitle>";

/// Parses `CurrentMute`.
///
/// # Errors
/// [`CoreError::ProtocolError`] if missing or not a UPnP boolean.
pub fn parse_mute(values: &HashMap<String, String>) -> Result<bool> {
    values
        .get("CurrentMute")
        .and_then(|v| parse_upnp_bool(v))
        .ok_or_else(|| CoreError::protocol("GetMute response lacks a usable CurrentMute"))
}

/// UPnP booleans: `1`/`0`, and `true`/`false`, `yes`/`no`.
#[must_use]
pub fn parse_upnp_bool(s: &str) -> Option<bool> {
    match s.trim().to_ascii_lowercase().as_str() {
        "1" | "true" | "yes" => Some(true),
        "0" | "false" | "no" => Some(false),
        _ => None,
    }
}

/// UPnP errors that mean "this renderer has no such action", as opposed to "not now".
#[must_use]
pub fn is_unsupported_fault(e: &CoreError) -> bool {
    matches!(
        e,
        CoreError::SoapFault {
            upnp_code: Some(401 | 602),
            ..
        }
    )
}

/// Parses `GetProtocolInfo` `Sink` into its entries.
#[must_use]
pub fn parse_sink_protocols(values: &HashMap<String, String>) -> Vec<String> {
    values
        .get("Sink")
        .map(|s| {
            s.split(',')
                .map(str::trim)
                .filter(|p| !p.is_empty())
                .take(512)
                .map(ToString::to_string)
                .collect()
        })
        .unwrap_or_default()
}

/// True if any `http-get:*:<mime>:*` sink entry matches `mime` (case-insensitive).
#[must_use]
pub fn sink_advertises(sinks: &[String], mime: &str) -> bool {
    sinks.iter().any(|entry| {
        let mut parts = entry.splitn(4, ':');
        let (Some(proto), Some(_net), Some(m)) = (parts.next(), parts.next(), parts.next()) else {
            return false;
        };
        proto.eq_ignore_ascii_case("http-get") && (m == "*" || m.eq_ignore_ascii_case(mime))
    })
}

/// The other name of `mime` that the sinks list, when they don't list `mime` itself.
#[must_use]
pub fn sink_name(sinks: &[String], mime: &str) -> Option<&'static str> {
    if sink_advertises(sinks, mime) {
        return None;
    }
    crate::media::other_names(mime)
        .iter()
        .copied()
        .find(|name| sink_advertises(sinks, name))
}

/// Parses `H+:MM:SS[.fff]` (also `H:MM:SS.F0/F1`). `NOT_IMPLEMENTED`, empty and zero map to
/// `None`.
#[must_use]
pub fn parse_upnp_duration(s: &str) -> Option<Duration> {
    let s = s.trim();
    if s.is_empty() || s.eq_ignore_ascii_case("NOT_IMPLEMENTED") {
        return None;
    }
    let mut it = s.split(':');
    let h: u64 = it.next()?.trim_start_matches('+').parse().ok()?;
    let m: u64 = it.next()?.parse().ok()?;
    let sec_part = it.next()?;
    if it.next().is_some() || m >= 60 {
        return None;
    }
    let (sec, frac) = sec_part.split_once('.').unwrap_or((sec_part, ""));
    let sec: u64 = sec.parse().ok()?;
    if sec >= 60 {
        return None;
    }
    let millis: u64 = if frac.is_empty() || frac.contains('/') {
        0
    } else {
        let digits: String = frac.chars().take(3).collect();
        format!("{digits:0<3}").parse().ok()?
    };
    let total = h
        .checked_mul(3_600_000)?
        .checked_add(m * 60_000 + sec * 1000 + millis)?;
    (total > 0).then(|| Duration::from_millis(total))
}

/// Formats as `HH:MM:SS` (UPnP REL_TIME; sub-second precision is dropped).
#[must_use]
pub fn format_upnp_duration(d: Duration) -> String {
    let t = d.as_secs();
    format!("{:02}:{:02}:{:02}", t / 3600, (t % 3600) / 60, t % 60)
}

#[cfg(test)]
mod tests {

    const SCPD: &str = r#"<?xml version="1.0"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0"><serviceStateTable>
  <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
  <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType>
    <allowedValueRange><minimum>0</minimum><maximum>60</maximum><step>1</step></allowedValueRange>
  </stateVariable>
</serviceStateTable></scpd>"#;

    #[test]
    fn volume_range_is_read_from_the_scpd() {
        assert_eq!(
            parse_volume_range(SCPD),
            Some(VolumeRange { min: 0, max: 60 })
        );
        let none = SCPD.replace("<name>Volume</name>", "<name>Loudness</name>");
        assert_eq!(parse_volume_range(&none), None);
        assert_eq!(
            parse_volume_range(&SCPD.replace("<maximum>60</maximum>", "<maximum>0</maximum>")),
            None
        );
        assert_eq!(
            parse_volume_range(&SCPD.replace("<maximum>60</maximum>", "<maximum>70000</maximum>")),
            None
        );
        assert_eq!(parse_volume_range("not xml <"), None);
        assert_eq!(parse_volume_range(""), None);
    }

    #[test]
    fn volume_maps_between_percent_and_device_scale() {
        let r = VolumeRange::new(0, 60).unwrap();
        assert_eq!(r.to_device(0), 0);
        assert_eq!(r.to_device(50), 30);
        assert_eq!(r.to_device(100), 60);
        assert_eq!(r.to_device(255), 60);
        assert_eq!(r.to_percent(30), 50);
        assert_eq!(r.to_percent(60), 100);
        assert_eq!(r.to_percent(999), 100, "out-of-range readings are clamped");
        let d = VolumeRange::DEFAULT;
        for p in 0..=100u8 {
            assert_eq!(d.to_percent(d.to_device(p)), p, "0-100 is the identity");
        }
        let odd = VolumeRange::new(10, 20).unwrap();
        assert_eq!(odd.to_device(0), 10);
        assert_eq!(odd.to_percent(5), 0);
        assert!(VolumeRange::new(5, 5).is_none());
    }

    #[test]
    fn mute_values_and_missing_actions() {
        let mut v = HashMap::new();
        assert!(parse_mute(&v).is_err());
        for (raw, want) in [
            ("1", Some(true)),
            (" 0 ", Some(false)),
            ("TRUE", Some(true)),
            ("no", Some(false)),
            ("2", None),
            ("", None),
        ] {
            assert_eq!(parse_upnp_bool(raw), want, "{raw}");
            v.insert("CurrentMute".to_string(), raw.to_string());
            assert_eq!(parse_mute(&v).ok(), want, "{raw}");
        }
        assert!(set_mute_args(true).contains("<DesiredMute>1</DesiredMute>"));
        let fault = |code| CoreError::SoapFault {
            action: "GetMute".into(),
            upnp_code: code,
            description: String::new(),
        };
        assert!(is_unsupported_fault(&fault(Some(401))) && is_unsupported_fault(&fault(Some(602))));
        assert!(!is_unsupported_fault(&fault(Some(501))) && !is_unsupported_fault(&fault(None)));
    }

    #[test]
    fn device_volume_parsing() {
        let mut v = HashMap::new();
        v.insert("CurrentVolume".to_string(), "250".to_string());
        assert_eq!(parse_device_volume(&v).unwrap(), 250);
        v.insert("CurrentVolume".to_string(), "70000".to_string());
        assert!(parse_device_volume(&v).is_err());
        v.insert("CurrentVolume".to_string(), "-1".to_string());
        assert!(parse_device_volume(&v).is_err());
        assert!(set_device_volume_args(99_999).contains("<DesiredVolume>65535</DesiredVolume>"));
    }

    use super::*;

    fn map(pairs: &[(&str, &str)]) -> HashMap<String, String> {
        pairs
            .iter()
            .map(|(k, v)| ((*k).to_string(), (*v).to_string()))
            .collect()
    }

    #[test]
    fn transport_state_mapping_including_vendor_transitioning() {
        assert_eq!(map_transport_state("PLAYING"), PlaybackState::Playing);
        assert_eq!(
            map_transport_state("PAUSED_PLAYBACK"),
            PlaybackState::Paused
        );
        assert_eq!(map_transport_state("TRANSITIONING"), PlaybackState::Loading);
        assert_eq!(
            map_transport_state("LG_TRANSITIONING"),
            PlaybackState::Loading
        );
        assert_eq!(map_transport_state("NO_MEDIA_PRESENT"), PlaybackState::Idle);
        assert_eq!(map_transport_state("VENDOR_WEIRD"), PlaybackState::Unknown);
    }

    #[test]
    fn seek_guard_follows_q05() {
        assert!(check_seek_allowed("PLAYING").is_ok());
        assert!(check_seek_allowed("PAUSED_PLAYBACK").is_ok());
        for s in [
            "TRANSITIONING",
            "LG_TRANSITIONING",
            "STOPPED",
            "NO_MEDIA_PRESENT",
            "X",
        ] {
            assert!(
                matches!(check_seek_allowed(s), Err(CoreError::InvalidState { .. })),
                "{s}"
            );
        }
    }

    #[test]
    fn durations() {
        assert_eq!(
            parse_upnp_duration("01:23:45"),
            Some(Duration::from_secs(5025))
        );
        assert_eq!(
            parse_upnp_duration("0:00:15.5"),
            Some(Duration::from_millis(15500))
        );
        assert_eq!(parse_upnp_duration("00:00:00"), None);
        assert_eq!(parse_upnp_duration("NOT_IMPLEMENTED"), None);
        assert_eq!(parse_upnp_duration("00:99:00"), None);
        assert_eq!(parse_upnp_duration("1:2"), None);
        assert_eq!(
            format_upnp_duration(Duration::from_millis(3_665_900)),
            "01:01:05"
        );
    }

    #[test]
    fn volume_parsing_is_strict() {
        assert_eq!(parse_volume(&map(&[("CurrentVolume", "42")])).unwrap(), 42);
        assert!(parse_volume(&map(&[("CurrentVolume", "x")])).is_err());
        assert!(parse_volume(&map(&[("CurrentVolume", "250")])).is_err());
        assert!(parse_volume(&HashMap::new()).is_err());
    }

    #[test]
    fn a_tv_gets_the_name_it_lists() {
        let sinks: Vec<String> = ["http-get:*:video/x-mkv:*", "http-get:*:video/mp4:*"]
            .map(String::from)
            .into();
        assert_eq!(sink_name(&sinks, "video/x-matroska"), Some("video/x-mkv"));
        assert_eq!(sink_name(&sinks, "video/quicktime"), Some("video/mp4"));
        assert_eq!(sink_name(&sinks, "video/mp4"), None);
        assert_eq!(sink_name(&sinks, "video/x-msvideo"), None);
        assert_eq!(
            sink_name(&["http-get:*:*:*".into()], "video/x-matroska"),
            None
        );
    }

    #[test]
    fn sink_matching() {
        let sinks = parse_sink_protocols(&map(&[(
            "Sink",
            "http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_BL_CIF15_AAC_520,http-get:*:audio/mpeg:*",
        )]));
        assert!(sink_advertises(&sinks, "video/mp4"));
        assert!(!sink_advertises(&sinks, "application/vnd.apple.mpegurl"));
    }

    #[test]
    fn payload_escaping() {
        let a = set_av_transport_uri_args("http://e.com/m.mp4?a=1&b=2", "<DIDL-Lite/>");
        assert!(a.contains("http://e.com/m.mp4?a=1&amp;b=2"));
        assert!(a.contains("&lt;DIDL-Lite/&gt;"));
        assert!(seek_args(Duration::from_secs(90)).contains("<Target>00:01:30</Target>"));
        assert!(set_volume_args(200).contains("<DesiredVolume>100</DesiredVolume>"));
    }
}
