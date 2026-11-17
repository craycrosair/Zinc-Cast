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
        let upnp_class = if mime_type.starts_with("audio/") {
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
    #[must_use]
    pub fn didl_lite(&self, title: Option<&str>) -> String {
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
             <res protocolInfo=\"http-get:*:{}:*\">{}</res></item></DIDL-Lite>",
            escape_xml(&title),
            self.upnp_class,
            self.mime_type,
            escape_xml(&self.raw)
        )
    }
}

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

#[cfg(test)]
mod tests {
    use super::*;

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
            .didl_lite(None)
            .contains("protocolInfo=\"http-get:*:application/vnd.apple.mpegurl:*\""));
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
        let d = v.didl_lite(Some("Tom & Jerry <Special>"));
        assert!(d.contains("<dc:title>Tom &amp; Jerry &lt;Special&gt;</dc:title>"));
        assert!(d.contains("http://server.lan/play?id=1&amp;name=a.flac"));
    }
}
