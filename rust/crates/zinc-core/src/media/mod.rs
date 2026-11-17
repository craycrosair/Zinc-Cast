//! Media URL validation, MIME type detection, and DIDL-Lite metadata generation

use crate::error::{DlnaCoreError, Result};
use url::Url;

/// Validated media URL representation preserving exact query and auth parameters.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ValidatedMediaUrl {
    /// Full original URL string with all parameters intact.
    pub raw_url: String,
    /// Parsed URL structure.
    pub parsed: Url,
    /// Inferred or specified MIME content type.
    pub mime_type: String,
    /// UPnP object class (videoItem or audioItem).
    pub upnp_class: &'static str,
}

impl ValidatedMediaUrl {
    /// Parses and validates a direct media URL string.
    ///
    /// Requirements:
    /// - URL scheme must be HTTP or HTTPS.
    /// - Host must be non-empty.
    /// - Query parameters, auth tokens, and fragments must be preserved verbatim.
    pub fn parse(input: &str) -> Result<Self> {
        let trimmed = input.trim();
        if trimmed.is_empty() {
            return Err(DlnaCoreError::InvalidUrl(
                "URL string cannot be empty".to_string(),
            ));
        }

        if trimmed.starts_with("http:///") || trimmed.starts_with("https:///") {
            return Err(DlnaCoreError::MissingHost(trimmed.to_string()));
        }

        let parsed = Url::parse(trimmed)
            .map_err(|e| DlnaCoreError::InvalidUrl(format!("Invalid URL syntax: {e}")))?;

        let scheme = parsed.scheme().to_ascii_lowercase();
        if scheme != "http" && scheme != "https" {
            return Err(DlnaCoreError::UnsupportedScheme(scheme));
        }

        let host = parsed
            .host_str()
            .ok_or_else(|| DlnaCoreError::MissingHost(trimmed.to_string()))?;

        if host.trim().is_empty() {
            return Err(DlnaCoreError::MissingHost(trimmed.to_string()));
        }

        let mime = detect_mime_type(parsed.path());
        let upnp_class = if mime.starts_with("audio/") {
            "object.item.audioItem.musicTrack"
        } else {
            "object.item.videoItem"
        };

        Ok(Self {
            raw_url: trimmed.to_string(),
            parsed,
            mime_type: mime.to_string(),
            upnp_class,
        })
    }

    /// Generates a valid DIDL-Lite XML fragment for this media URL.
    pub fn build_didl_lite(&self, title: Option<&str>) -> String {
        let display_title = match title {
            Some(t) if !t.trim().is_empty() => t.trim(),
            _ => self.default_title(),
        };

        build_didl_lite_xml(
            display_title,
            &self.raw_url,
            &self.mime_type,
            self.upnp_class,
        )
    }

    /// Derives a clean default title from the URL path filename.
    fn default_title(&self) -> &str {
        let path = self.parsed.path();
        path.rsplit('/')
            .next()
            .filter(|s| !s.is_empty())
            .unwrap_or("Zinc Direct Cast")
    }
}

/// Detects standard media MIME types based on file extension.
pub fn detect_mime_type(path: &str) -> &'static str {
    let lower_path = path.to_ascii_lowercase();
    let ext = lower_path.rsplit('.').next().unwrap_or("");

    match ext {
        "mp4" | "m4v" => "video/mp4",
        "mkv" => "video/x-matroska",
        "webm" => "video/webm",
        "m3u8" => "application/x-mpegURL",
        "ts" => "video/mp2t",
        "mov" => "video/quicktime",
        "avi" => "video/x-msvideo",
        "mp3" => "audio/mpeg",
        "aac" => "audio/aac",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" | "oga" => "audio/ogg",
        _ => "video/mp4", // Safe universal DLNA fallback
    }
}

/// Escapes XML special characters for safe inclusion in SOAP and DIDL-Lite bodies.
pub fn escape_xml(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

/// Constructs a well-formed DIDL-Lite XML payload.
pub fn build_didl_lite_xml(
    title: &str,
    media_url: &str,
    mime_type: &str,
    upnp_class: &str,
) -> String {
    let safe_title = escape_xml(title);
    let safe_url = escape_xml(media_url);
    let safe_protocol_info = format!("http-get:*:{mime_type}:*");

    format!(
        "<DIDL-Lite \
            xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" \
            xmlns:dc=\"http://purl.org/dc/elements/1.1/\" \
            xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" \
            xmlns:sec=\"http://www.sec.co.kr/\">\
            <item id=\"0\" parentID=\"-1\" restricted=\"1\">\
                <dc:title>{safe_title}</dc:title>\
                <upnp:class>{upnp_class}</upnp:class>\
                <res protocolInfo=\"{safe_protocol_info}\">{safe_url}</res>\
            </item>\
        </DIDL-Lite>"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_valid_http_media_url() {
        let url_str =
            "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4";
        let valid = ValidatedMediaUrl::parse(url_str).unwrap();

        assert_eq!(valid.raw_url, url_str);
        assert_eq!(valid.mime_type, "video/mp4");
        assert_eq!(valid.upnp_class, "object.item.videoItem");
    }

    #[test]
    fn test_preserves_signed_query_parameters() {
        let url_str = "https://cdn.example.com/video/stream.mp4?auth_token=abc123xyz&expires=1731800000&sig=HEX987654";
        let valid = ValidatedMediaUrl::parse(url_str).unwrap();

        assert_eq!(valid.raw_url, url_str);
        assert!(valid.raw_url.contains("auth_token=abc123xyz"));
        assert!(valid.raw_url.contains("sig=HEX987654"));
        assert_eq!(valid.mime_type, "video/mp4");
    }

    #[test]
    fn test_audio_mime_detection() {
        let url_str = "http://archive.org/media/sample_audio.flac";
        let valid = ValidatedMediaUrl::parse(url_str).unwrap();

        assert_eq!(valid.mime_type, "audio/flac");
        assert_eq!(valid.upnp_class, "object.item.audioItem.musicTrack");
    }

    #[test]
    fn test_invalid_scheme_rejection() {
        let ftp_url = "ftp://example.com/movie.mp4";
        let res = ValidatedMediaUrl::parse(ftp_url);
        assert!(res.is_err());
        assert!(matches!(
            res.unwrap_err(),
            DlnaCoreError::UnsupportedScheme(_)
        ));

        let file_url = "file:///sdcard/movie.mp4";
        assert!(ValidatedMediaUrl::parse(file_url).is_err());
    }

    #[test]
    fn test_missing_host_rejection() {
        let no_host = "http:///path/to/movie.mp4";
        assert!(ValidatedMediaUrl::parse(no_host).is_err());
    }

    #[test]
    fn test_didl_lite_generation_escaping() {
        let valid = ValidatedMediaUrl::parse("http://server.lan/play?id=1&name=test").unwrap();
        let didl = valid.build_didl_lite(Some("Tom & Jerry <Special>"));

        assert!(didl.contains("<dc:title>Tom &amp; Jerry &lt;Special&gt;</dc:title>"));
        assert!(didl.contains("http://server.lan/play?id=1&amp;name=test"));
        assert!(didl.contains("protocolInfo=\"http-get:*:video/mp4:*\""));
    }
}
