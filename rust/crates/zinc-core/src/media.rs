//! Media URL validation, MIME inference and DIDL-Lite metadata.

use crate::error::{redact_url_str, CoreError, Result};
use url::Url;

/// A media URL accepted for direct casting. The original string, including signed query
/// parameters, is preserved exactly because the renderer fetches it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ValidatedMediaUrl {
    raw: String,
    parsed: Url,
    mime_type: &'static str,
    upnp_class: &'static str,
}

impl ValidatedMediaUrl {
    /// Validates a direct media URL (`http`/`https` with a host).
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for empty, malformed, host-less or non-HTTP(S) URLs.
    pub fn parse(input: &str) -> Result<Self> {
        let trimmed = input.trim();
        if trimmed.is_empty() {
            return Err(CoreError::UnsupportedMedia {
                detail: "media URL is empty".into(),
            });
        }
        // The `url` crate parses "http:///x" as host "x"; an empty authority is refused here.
        if let Some((_, rest)) = trimmed.split_once("://") {
            if rest.starts_with('/') {
                return Err(CoreError::UnsupportedMedia {
                    detail: "media URL has no host".into(),
                });
            }
        }
        let parsed = Url::parse(trimmed).map_err(|e| CoreError::UnsupportedMedia {
            detail: format!("malformed media URL {}: {e}", redact_url_str(trimmed)),
        })?;
        if !matches!(parsed.scheme(), "http" | "https") {
            return Err(CoreError::UnsupportedMedia {
                detail: format!(
                    "scheme '{}' is not supported (http/https only)",
                    parsed.scheme()
                ),
            });
        }
        if parsed.host_str().is_none_or(str::is_empty) {
            return Err(CoreError::UnsupportedMedia {
                detail: "media URL has no host".into(),
            });
        }
        let mime_type = detect_mime_type(parsed.path());
        let upnp_class = if mime_type.starts_with("image/") {
            "object.item.imageItem.photo"
        } else if mime_type.starts_with("audio/") {
            "object.item.audioItem.musicTrack"
        } else {
            "object.item.videoItem"
        };
        Ok(Self {
            raw: trimmed.to_string(),
            parsed,
            mime_type,
            upnp_class,
        })
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.raw
    }

    #[must_use]
    pub fn url(&self) -> &Url {
        &self.parsed
    }

    #[must_use]
    pub fn mime_type(&self) -> &'static str {
        self.mime_type
    }

    /// The same link, described to the TV as `mime` (one of [`other_names`]).
    #[must_use]
    pub fn described_as(mut self, mime: &'static str) -> Self {
        self.mime_type = mime;
        self
    }

    #[must_use]
    pub fn is_hls(&self) -> bool {
        self.mime_type == HLS_MIME
    }

    /// Title derived from the last path segment.
    #[must_use]
    pub fn default_title(&self) -> String {
        self.parsed
            .path_segments()
            .and_then(|mut s| s.next_back())
            .filter(|s| !s.is_empty())
            .map_or_else(|| "Zinc Cast".to_string(), ToString::to_string)
    }

    /// DIDL-Lite for `CurrentURIMetaData`. Phase 0 quirk Q01: some renderers reject empty
    /// metadata with UPnP 714, so full metadata is always sent.
    ///
    /// `byte_seekable` puts [`DLNA_BYTE_SEEK_FEATURES`] in the `protocolInfo` fourth field for
    /// audio/video. LG webOS reads seekability from there, not from the HTTP
    /// `contentFeatures.dlna.org` header: with `*` it answers `Seek` with 200 and silently keeps
    /// playing from where it was.
    ///
    /// Images (`image/*`) always use `*` (no byte-seek or streaming flags, and no `DLNA.ORG_PN`
    /// profile) because they are still pictures rather than seekable or live streams.
    #[must_use]
    pub fn didl_lite(&self, title: Option<&str>, byte_seekable: bool) -> String {
        let features = if byte_seekable && !self.mime_type.starts_with("image/") {
            DLNA_BYTE_SEEK_FEATURES
        } else {
            "*"
        };
        self.didl_lite_with(title, features, None, None)
    }

    /// DIDL-Lite with an explicit `protocolInfo` fourth field (e.g. [`DLNA_LIVE_FEATURES`]) and,
    /// if known, the length of the resource, which a TV can't find out from a stream.
    ///
    /// `subtitle` is the address of an SRT file. There is no standard for it: LG reads the
    /// `pv:` attributes and the extra resources, Samsung the `sec:` elements. Others ignore both.
    #[must_use]
    pub fn didl_lite_with(
        &self,
        title: Option<&str>,
        features: &str,
        duration: Option<std::time::Duration>,
        subtitle: Option<&str>,
    ) -> String {
        let duration = duration.map_or_else(String::new, |d| {
            let s = d.as_secs();
            format!(
                " duration=\"{}:{:02}:{:02}.000\"",
                s / 3600,
                s / 60 % 60,
                s % 60
            )
        });
        let title = title
            .map(str::trim)
            .filter(|t| !t.is_empty())
            .map_or_else(|| self.default_title(), ToString::to_string);
        let (names, attributes, more) =
            subtitle.map(escape_xml).map_or_else(Default::default, |s| {
                (
                    " xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\"",
                    format!(" pv:subtitleFileUri=\"{s}\" pv:subtitleFileType=\"srt\""),
                    format!(
                        "<res protocolInfo=\"http-get:*:text/srt:*\">{s}</res>\
                         <res protocolInfo=\"http-get:*:smi/caption:*\">{s}</res>\
                         <sec:CaptionInfoEx sec:type=\"srt\">{s}</sec:CaptionInfoEx>\
                         <sec:CaptionInfo sec:type=\"srt\">{s}</sec:CaptionInfo>"
                    ),
                )
            });
        format!(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" \
             xmlns:dc=\"http://purl.org/dc/elements/1.1/\" \
             xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"{names}>\
             <item id=\"0\" parentID=\"-1\" restricted=\"1\">\
             <dc:title>{}</dc:title><upnp:class>{}</upnp:class>\
             <res protocolInfo=\"http-get:*:{}:{}\"{}{attributes}>{}</res>{more}</item></DIDL-Lite>",
            escape_xml(&title),
            self.upnp_class,
            self.mime_type,
            features,
            duration,
            escape_xml(&self.raw)
        )
    }
}

/// DLNA features for a live stream with no length and no seeking (the HLS relay): `OP=00`,
/// not converted, streaming transfer mode. The LG webOS TV played the relay with exactly these
/// values in `protocolInfo` and `contentFeatures.dlna.org` (2026-11-19).
pub const DLNA_LIVE_FEATURES: &str =
    "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

/// DLNA features for a progressive HTTP resource that honours byte ranges: `OP=01` (byte seek),
/// not converted, streaming transfer mode. Used in the media server's `contentFeatures.dlna.org`
/// header and, for files it serves, in the DIDL-Lite `protocolInfo`.
pub const DLNA_BYTE_SEEK_FEATURES: &str =
    "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

/// HLS MIME type. Phase 0 (P0-10 D10_media/D10_master, quirk Q02) recorded the LG renderer
/// accepting `http-get:*:application/vnd.apple.mpegurl:*` at the SOAP level. The registered
/// type (RFC 8216) is used instead of the untested `application/x-mpegURL`.
pub const HLS_MIME: &str = "application/vnd.apple.mpegurl";

/// Infers a MIME type from the path extension. Unknown extensions fall back to `video/mp4`.
#[must_use]
pub fn detect_mime_type(path: &str) -> &'static str {
    let ext = path.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "m3u8" => HLS_MIME,
        "mkv" => "video/x-matroska",
        "webm" => "video/webm",
        "ts" | "m2ts" | "mts" => "video/mp2t",
        "mov" => "video/quicktime",
        "avi" => "video/x-msvideo",
        "3gp" => "video/3gpp",
        "3g2" => "video/3gpp2",
        "mpg" | "mpeg" | "vob" => "video/mpeg",
        "wmv" => "video/x-ms-wmv",
        "flv" => "video/x-flv",
        "ogv" => "video/ogg",
        "mp3" => "audio/mpeg",
        "aac" => "audio/aac",
        "m4a" => "audio/mp4",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" | "oga" | "opus" => "audio/ogg",
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        _ => "video/mp4",
    }
}

/// Other names in use for a media type, best first. A TV that lists only one of these in its
/// `GetProtocolInfo` refuses the file under the registered name ("illegal MIME type", UPnP 714)
/// although it can play it. QuickTime and 3GP files are MP4 files in all but name, so a TV that
/// knows only `video/mp4` may be told that.
#[must_use]
pub fn other_names(mime: &str) -> &'static [&'static str] {
    match mime {
        "video/x-matroska" => &["video/x-mkv", "video/mkv", "video/matroska"],
        "video/x-msvideo" => &[
            "video/avi",
            "video/msvideo",
            "video/x-avi",
            "video/divx",
            "video/x-divx",
        ],
        "video/mp2t" => &[
            "video/vnd.dlna.mpeg-tts",
            "video/mpeg-tts",
            "video/x-mpegts",
        ],
        "video/mpeg" => &["video/x-mpeg", "video/mp2p", "video/mpeg2"],
        "video/quicktime" => &["video/x-quicktime", "video/mov", "video/mp4"],
        "video/3gpp" | "video/3gpp2" => &["video/3gp", "video/mp4"],
        "video/x-ms-wmv" => &["video/wmv", "video/x-ms-asf"],
        "video/x-flv" => &["video/flv"],
        "audio/mpeg" => &["audio/mp3", "audio/x-mp3", "audio/x-mpeg"],
        "audio/mp4" => &["audio/x-m4a", "audio/m4a"],
        "audio/aac" => &["audio/x-aac", "audio/vnd.dlna.adts", "audio/aacp"],
        "audio/flac" => &["audio/x-flac"],
        "audio/wav" => &["audio/x-wav", "audio/wave", "audio/vnd.wave"],
        "audio/ogg" => &["audio/x-ogg", "application/ogg"],
        _ => &[],
    }
}

/// How many bytes [`file_type`] wants to see.
pub const FILE_HEAD_BYTES: usize = 512;

/// The media type of a phone file, from the platform's word for it, its name and its first bytes.
///
/// File apps often hand out `application/octet-stream`, and downloads often carry the wrong
/// ending (an `.mp4` that is a Matroska or MPEG-TS file). A TV goes by the type it is told and
/// refuses such a file, so where the bytes name another container than the platform does, the
/// bytes win.
#[must_use]
pub fn file_type(platform: Option<&str>, name: &str, head: &[u8]) -> String {
    let told = platform
        .and_then(valid_mime_type)
        .filter(|m| {
            ["video/", "audio/", "image/"]
                .iter()
                .any(|t| m.starts_with(t))
        })
        .unwrap_or_else(|| detect_mime_type(name).to_string());
    if told.starts_with("image/") {
        return told;
    }
    let audio = told.starts_with("audio/");
    let told_is = |names: &[&str]| names.contains(&told.as_str());
    match container_of(head) {
        // MP4 has many honest names; keep the one that was given.
        Some("video/mp4") if told_is(MP4_NAMES) => told,
        Some("video/mp4") if audio => "audio/mp4".into(),
        Some("video/x-matroska") if audio || told == "video/webm" => told,
        Some(found) if found != told && !other_names(found).contains(&told.as_str()) => {
            found.into()
        }
        _ => told,
    }
}

const MP4_NAMES: &[&str] = &[
    "video/mp4",
    "video/x-m4v",
    "video/quicktime",
    "video/3gpp",
    "video/3gpp2",
    "audio/mp4",
    "audio/x-m4a",
    "audio/m4a",
    "audio/3gpp",
];

/// The container that a file's first bytes name, if they do.
fn container_of(head: &[u8]) -> Option<&'static str> {
    match head {
        [_, _, _, _, b'f', b't', b'y', b'p', brand @ ..] => Some(if brand.starts_with(b"qt  ") {
            "video/quicktime"
        } else {
            "video/mp4"
        }),
        [0x1A, 0x45, 0xDF, 0xA3, rest @ ..] => Some(if rest.windows(4).any(|w| w == b"webm") {
            "video/webm"
        } else {
            "video/x-matroska"
        }),
        [b'R', b'I', b'F', b'F', _, _, _, _, b'A', b'V', b'I', b' ', ..] => Some("video/x-msvideo"),
        [b'F', b'L', b'V', 1, ..] => Some("video/x-flv"),
        [0, 0, 1, 0xBA, ..] => Some("video/mpeg"),
        [0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11, ..] => Some("video/x-ms-wmv"),
        // Transport stream packets are 188 bytes long, 192 with a camera's time stamps.
        _ if [(0, 188), (4, 192)].iter().any(|&(first, step)| {
            head.len() > first + 2 * step && (0..3).all(|i| head[first + i * step] == 0x47)
        }) =>
        {
            Some("video/mp2t")
        }
        _ => None,
    }
}

/// Escapes text for XML element content and attribute values.
#[must_use]
pub fn escape_xml(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            _ => out.push(c),
        }
    }
    out
}

/// Returns `mime` lowercased if it is a plain `type/subtype` media type (RFC 7230 token
/// characters, no parameters, at most 127 bytes), else `None`. A platform-supplied type (for
/// example from an Android content provider) is written into a `Content-Type` header and DIDL
/// metadata, so anything else is replaced by [`detect_mime_type`].
#[must_use]
pub fn valid_mime_type(mime: &str) -> Option<String> {
    fn token(s: &str) -> bool {
        !s.is_empty()
            && s.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"!#$%&'*+-.^_`|~".contains(&b))
    }
    let m = mime.trim();
    let (ty, sub) = m.split_once('/')?;
    (m.len() <= 127 && token(ty) && token(sub)).then(|| m.to_ascii_lowercase())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mime_types_are_validated_before_reaching_headers() {
        assert_eq!(valid_mime_type("video/MP4").as_deref(), Some("video/mp4"));
        assert_eq!(
            valid_mime_type(" audio/x-flac ").as_deref(),
            Some("audio/x-flac")
        );
        assert_eq!(
            valid_mime_type("application/vnd.apple.mpegurl").as_deref(),
            Some(HLS_MIME)
        );
        for bad in [
            "",
            "video",
            "/mp4",
            "video/",
            "video/mp4\r\nX-Injected: 1",
            "video/mp4; codecs=avc1",
            "video/mp4/x",
            "vidéo/mp4",
        ] {
            assert_eq!(valid_mime_type(bad), None, "{bad:?}");
        }
        assert_eq!(valid_mime_type(&format!("video/{}", "a".repeat(140))), None);
    }

    #[test]
    fn preserves_signed_query_parameters() {
        let s = "https://cdn.example.com/v/stream.mp4?auth_token=abc&expires=1731800000&sig=HEX";
        let v = ValidatedMediaUrl::parse(s).unwrap();
        assert_eq!(v.as_str(), s);
        assert_eq!(v.mime_type(), "video/mp4");
    }

    #[test]
    fn hls_uses_registered_mime() {
        let v = ValidatedMediaUrl::parse("http://192.168.1.42:8000/M5_hls/media.m3u8").unwrap();
        assert!(v.is_hls());
        assert!(v
            .didl_lite(None, false)
            .contains("protocolInfo=\"http-get:*:application/vnd.apple.mpegurl:*\""));
    }

    #[test]
    fn byte_seekable_resources_advertise_dlna_seek_flags() {
        let v = ValidatedMediaUrl::parse("http://192.168.1.35:36035/media/ab/movie.mkv").unwrap();
        assert!(v
            .didl_lite(None, false)
            .contains("protocolInfo=\"http-get:*:video/x-matroska:*\""));
        assert!(v.didl_lite(None, true).contains(&format!(
            "protocolInfo=\"http-get:*:video/x-matroska:{DLNA_BYTE_SEEK_FEATURES}\""
        )));
    }

    #[test]
    fn rejects_bad_urls_without_leaking_tokens() {
        for bad in [
            "",
            "ftp://x/a.mp4",
            "file:///sdcard/a.mp4",
            "http:///a.mp4",
            "not a url?token=SECRET",
        ] {
            let e = ValidatedMediaUrl::parse(bad).unwrap_err();
            assert!(matches!(e, CoreError::UnsupportedMedia { .. }), "{bad}");
            assert!(!e.to_string().contains("SECRET"));
        }
    }

    #[test]
    fn didl_escapes_title_and_url() {
        let v = ValidatedMediaUrl::parse("http://server.lan/play?id=1&name=a.flac").unwrap();
        let d = v.didl_lite(Some("Tom & Jerry <Special>"), false);
        assert!(d.contains("<dc:title>Tom &amp; Jerry &lt;Special&gt;</dc:title>"));
        assert!(d.contains("http://server.lan/play?id=1&amp;name=a.flac"));
    }

    #[test]
    fn detects_image_mime_types() {
        assert_eq!(detect_mime_type("/photos/sunset.jpg"), "image/jpeg");
        assert_eq!(detect_mime_type("/photos/SUNSET.JPEG"), "image/jpeg");
        assert_eq!(detect_mime_type("/photos/IMG.JPG"), "image/jpeg");
        assert_eq!(detect_mime_type("/photos/diagram.png"), "image/png");
        assert_eq!(detect_mime_type("/photos/diagram.PNG"), "image/png");
        assert_eq!(detect_mime_type("/v/clip.unknown"), "video/mp4");
        assert_eq!(detect_mime_type("/a/song.mp3"), "audio/mpeg");
    }

    #[test]
    fn assigns_upnp_class_by_media_kind() {
        let jpg = ValidatedMediaUrl::parse("http://192.168.1.10/photo.jpg").unwrap();
        let png = ValidatedMediaUrl::parse("http://192.168.1.10/photo.png").unwrap();
        let audio = ValidatedMediaUrl::parse("http://192.168.1.10/song.mp3").unwrap();
        let video = ValidatedMediaUrl::parse("http://192.168.1.10/clip.mp4").unwrap();
        assert_eq!(jpg.upnp_class, "object.item.imageItem.photo");
        assert_eq!(png.upnp_class, "object.item.imageItem.photo");
        assert_eq!(audio.upnp_class, "object.item.audioItem.musicTrack");
        assert_eq!(video.upnp_class, "object.item.videoItem");
    }

    #[test]
    fn a_files_own_bytes_correct_a_wrong_type() {
        let mp4 = b"\0\0\0\x20ftypisom\0\0\x02\0";
        let mov = b"\0\0\0\x14ftypqt  \0\0\x02\0";
        let mkv = b"\x1A\x45\xDF\xA3\xA3\x42\x86\x81\x01\x42\x82\x88matroska";
        let webm = b"\x1A\x45\xDF\xA3\x9F\x42\x86\x81\x01\x42\x82\x84webm";
        let mut ts = vec![0u8; 512];
        for i in 0..3 {
            ts[i * 188] = 0x47;
        }
        let mut camera = vec![0u8; 512];
        for i in 0..3 {
            camera[4 + i * 192] = 0x47;
        }
        let octets = Some("application/octet-stream");
        let cases: [(Option<&str>, &str, &[u8], &str); 15] = [
            (octets, "film", mp4, "video/mp4"),
            (octets, "film.mkv", b"", "video/x-matroska"),
            (Some("video/mp4"), "film.mp4", mkv, "video/x-matroska"),
            (Some("video/mp4"), "film.mp4", &ts, "video/mp2t"),
            (Some("video/mp4"), "film.mp4", &camera, "video/mp2t"),
            (Some("video/mp4"), "film.mp4", mov, "video/mp4"),
            (Some("video/x-matroska"), "film.mkv", webm, "video/webm"),
            (Some("video/webm"), "film.webm", webm, "video/webm"),
            (Some("video/3gpp"), "clip.3gp", mp4, "video/3gpp"),
            (
                Some("video/avi"),
                "a.avi",
                b"RIFF\0\0\0\0AVI LIST",
                "video/avi",
            ),
            (Some("audio/mp4"), "song.m4a", mp4, "audio/mp4"),
            (
                Some("audio/x-matroska"),
                "song.mka",
                mkv,
                "audio/x-matroska",
            ),
            (Some("image/jpeg"), "photo.jpg", mp4, "image/jpeg"),
            (Some("video/mp4"), "film.mp4", b"????", "video/mp4"),
            (None, "film.3gp", b"", "video/3gpp"),
        ];
        for (told, name, head, is) in cases {
            assert_eq!(file_type(told, name, head), is, "{told:?} {name}");
        }
    }

    #[test]
    fn other_names_keep_the_kind() {
        for mime in [
            "video/x-matroska",
            "video/quicktime",
            "audio/mpeg",
            "audio/flac",
        ] {
            let kind = &mime[..6];
            assert!(!other_names(mime).is_empty());
            assert!(other_names(mime).iter().all(|n| n.starts_with(kind)));
        }
        assert!(other_names("video/mp4").is_empty());
        let v = ValidatedMediaUrl::parse("http://192.168.1.5/media/t/film.mkv")
            .unwrap()
            .described_as("video/x-mkv");
        assert!(v.didl_lite(None, true).contains("http-get:*:video/x-mkv:"));
    }

    #[test]
    fn subtitles_are_named_the_way_tvs_look_for_them() {
        let v = ValidatedMediaUrl::parse("http://192.168.1.5:80/media/a/film.mkv").unwrap();
        assert!(!v.didl_lite(None, true).contains("sec:"));
        let s = "http://192.168.1.5:80/media/a/subtitles.srt";
        let d = v.didl_lite_with(None, "*", None, Some(s));
        for part in [
            "xmlns:sec=\"http://www.sec.co.kr/\"".to_string(),
            "xmlns:pv=\"http://www.pv.com/pvns/\"".to_string(),
            format!("pv:subtitleFileUri=\"{s}\" pv:subtitleFileType=\"srt\">http"),
            format!("<res protocolInfo=\"http-get:*:text/srt:*\">{s}</res>"),
            format!("<sec:CaptionInfoEx sec:type=\"srt\">{s}</sec:CaptionInfoEx>"),
        ] {
            assert!(d.contains(&part), "{part} in {d}");
        }
        // The film stays the first resource: some TVs play the first one they find.
        assert!(d.find("video/x-matroska").unwrap() < d.find("text/srt").unwrap());
    }

    #[test]
    fn image_didl_lite_uses_photo_class_and_wildcard_protocol_info() {
        let jpg = ValidatedMediaUrl::parse("http://192.168.1.35:36035/media/ab/photo.jpg").unwrap();
        for byte_seekable in [false, true] {
            let d = jpg.didl_lite(Some("Beach"), byte_seekable);
            assert!(d.contains("<upnp:class>object.item.imageItem.photo</upnp:class>"));
            assert!(d.contains("protocolInfo=\"http-get:*:image/jpeg:*\""));
            assert!(!d.contains("DLNA.ORG_OP=01"));
        }

        let png = ValidatedMediaUrl::parse("http://192.168.1.35:36035/media/ab/chart.png").unwrap();
        let d = png.didl_lite(None, true);
        assert!(d.contains("<upnp:class>object.item.imageItem.photo</upnp:class>"));
        assert!(d.contains("protocolInfo=\"http-get:*:image/png:*\""));
    }
}
