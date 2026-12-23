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
        self.didl_lite_with(title, features, None)
    }

    /// DIDL-Lite with an explicit `protocolInfo` fourth field (e.g. [`DLNA_LIVE_FEATURES`]) and,
    /// if known, the length of the resource, which a TV can't find out from a stream.
    #[must_use]
    pub fn didl_lite_with(
        &self,
        title: Option<&str>,
        features: &str,
        duration: Option<std::time::Duration>,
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
        format!(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" \
             xmlns:dc=\"http://purl.org/dc/elements/1.1/\" \
             xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">\
             <item id=\"0\" parentID=\"-1\" restricted=\"1\">\
             <dc:title>{}</dc:title><upnp:class>{}</upnp:class>\
             <res protocolInfo=\"http-get:*:{}:{}\"{}>{}</res></item></DIDL-Lite>",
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
        "ts" => "video/mp2t",
        "mov" => "video/quicktime",
        "avi" => "video/x-msvideo",
        "mp3" => "audio/mpeg",
        "aac" => "audio/aac",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" | "oga" => "audio/ogg",
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        _ => "video/mp4",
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
