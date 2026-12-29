//! Core error model.
//!
//! Every error carries a stable [`ErrorKind`] (and a stable string [`CoreError::code`]) so that
//! platform code can branch on the category without parsing messages. Messages are diagnostic
//! only. They must never contain secrets: URLs placed in error text go through
//! [`redact_url`], which drops query strings, fragments and credentials (signed media URLs
//! carry auth tokens in the query).

use std::time::Duration;
use thiserror::Error;
use url::Url;

/// Result alias for core operations.
pub type Result<T> = std::result::Result<T, CoreError>;

/// Stable error category. Adding variants is allowed; renaming or re-meaning one is a breaking
/// change for the platform bindings.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ErrorKind {
    NetworkUnavailable,
    InvalidDevice,
    InvalidEndpoint,
    ResponseTooLarge,
    UnsupportedMedia,
    RendererUnavailable,
    RendererNotFound,
    NoRendererSelected,
    SoapFault,
    ProtocolError,
    PlaybackFailed,
    InvalidState,
    Timeout,
    OperationCancelled,
    ShutDown,
    Internal,
    InvalidPlaylist,
    SourceUnavailable,
}

/// Errors produced by the Zinc Cast core.
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum CoreError {
    /// Local networking could not be used (socket bind/send failed, no route, interface down).
    #[error("network unavailable: {detail}")]
    NetworkUnavailable { detail: String },

    /// A device announced itself with invalid or inconsistent identity or description data.
    #[error("invalid device: {detail}")]
    InvalidDevice { detail: String },

    /// A URL or peer address was rejected by the network endpoint policy.
    #[error("endpoint rejected by network policy: {detail}")]
    InvalidEndpoint { detail: String },

    /// A peer sent more data than the configured limit for that response type.
    #[error("response exceeded the {limit_bytes}-byte limit")]
    ResponseTooLarge { limit_bytes: u64 },

    /// The media URL cannot be cast (bad scheme, malformed, missing host).
    #[error("unsupported media: {detail}")]
    UnsupportedMedia { detail: String },

    /// The renderer could not be reached or answered with a transport-level failure.
    #[error("renderer unavailable: {detail}")]
    RendererUnavailable { detail: String },

    /// No renderer with this identifier is currently known.
    #[error("renderer not found: {id}")]
    RendererNotFound { id: String },

    /// A playback command was issued before a renderer was selected.
    #[error("no renderer selected")]
    NoRendererSelected,

    /// The renderer answered with a SOAP `Fault` (UPnP error).
    #[error("{action} failed with UPnP error {}: {description}", upnp_code.map_or_else(|| "(none)".to_string(), |c| c.to_string()))]
    SoapFault {
        action: String,
        upnp_code: Option<u32>,
        description: String,
    },

    /// The peer answered with something that is not a valid protocol message.
    #[error("protocol error: {detail}")]
    ProtocolError { detail: String },

    /// Playback could not be started or continued on the renderer.
    #[error("playback failed: {detail}")]
    PlaybackFailed { detail: String },

    /// The operation is not allowed in the current session or transport state.
    #[error("invalid state: {detail}")]
    InvalidState { detail: String },

    /// The operation did not complete within its deadline.
    #[error("{operation} timed out after {after:?}")]
    Timeout { operation: String, after: Duration },

    /// The operation was cancelled by the caller or by engine shutdown.
    #[error("operation cancelled")]
    OperationCancelled,

    /// The engine was shut down; create a new engine to continue.
    #[error("engine has been shut down")]
    ShutDown,

    /// A bug or an unexpected internal condition.
    #[error("internal error: {detail}")]
    Internal { detail: String },

    /// A downloaded document is not a usable M3U playlist (web page, binary data, no
    /// `#EXTM3U`/`#EXTINF` structure).
    #[error("invalid playlist: {detail}")]
    InvalidPlaylist { detail: String },

    /// A public source (playlist server) could not be reached or answered with a non-success
    /// HTTP status. `http_status` is set when the server answered.
    #[error("source unavailable: {detail}")]
    SourceUnavailable {
        detail: String,
        http_status: Option<u16>,
    },
}

impl From<crate::subtitles::SubtitleError> for CoreError {
    fn from(e: crate::subtitles::SubtitleError) -> Self {
        Self::UnsupportedMedia {
            detail: e.to_string(),
        }
    }
}

impl CoreError {
    /// Stable category of this error.
    #[must_use]
    pub fn kind(&self) -> ErrorKind {
        match self {
            Self::NetworkUnavailable { .. } => ErrorKind::NetworkUnavailable,
            Self::InvalidDevice { .. } => ErrorKind::InvalidDevice,
            Self::InvalidEndpoint { .. } => ErrorKind::InvalidEndpoint,
            Self::ResponseTooLarge { .. } => ErrorKind::ResponseTooLarge,
            Self::UnsupportedMedia { .. } => ErrorKind::UnsupportedMedia,
            Self::RendererUnavailable { .. } => ErrorKind::RendererUnavailable,
            Self::RendererNotFound { .. } => ErrorKind::RendererNotFound,
            Self::NoRendererSelected => ErrorKind::NoRendererSelected,
            Self::SoapFault { .. } => ErrorKind::SoapFault,
            Self::ProtocolError { .. } => ErrorKind::ProtocolError,
            Self::PlaybackFailed { .. } => ErrorKind::PlaybackFailed,
            Self::InvalidState { .. } => ErrorKind::InvalidState,
            Self::Timeout { .. } => ErrorKind::Timeout,
            Self::OperationCancelled => ErrorKind::OperationCancelled,
            Self::ShutDown => ErrorKind::ShutDown,
            Self::Internal { .. } => ErrorKind::Internal,
            Self::InvalidPlaylist { .. } => ErrorKind::InvalidPlaylist,
            Self::SourceUnavailable { .. } => ErrorKind::SourceUnavailable,
        }
    }

    /// Stable machine-readable code (snake case). Never changes for an existing category.
    #[must_use]
    pub fn code(&self) -> &'static str {
        match self.kind() {
            ErrorKind::NetworkUnavailable => "network_unavailable",
            ErrorKind::InvalidDevice => "invalid_device",
            ErrorKind::InvalidEndpoint => "invalid_endpoint",
            ErrorKind::ResponseTooLarge => "response_too_large",
            ErrorKind::UnsupportedMedia => "unsupported_media",
            ErrorKind::RendererUnavailable => "renderer_unavailable",
            ErrorKind::RendererNotFound => "renderer_not_found",
            ErrorKind::NoRendererSelected => "no_renderer_selected",
            ErrorKind::SoapFault => "soap_fault",
            ErrorKind::ProtocolError => "protocol_error",
            ErrorKind::PlaybackFailed => "playback_failed",
            ErrorKind::InvalidState => "invalid_state",
            ErrorKind::Timeout => "timeout",
            ErrorKind::OperationCancelled => "operation_cancelled",
            ErrorKind::ShutDown => "shut_down",
            ErrorKind::Internal => "internal",
            ErrorKind::InvalidPlaylist => "invalid_playlist",
            ErrorKind::SourceUnavailable => "source_unavailable",
        }
    }

    pub(crate) fn internal(detail: impl Into<String>) -> Self {
        Self::Internal {
            detail: detail.into(),
        }
    }

    pub(crate) fn protocol(detail: impl Into<String>) -> Self {
        Self::ProtocolError {
            detail: detail.into(),
        }
    }

    pub(crate) fn endpoint(detail: impl Into<String>) -> Self {
        Self::InvalidEndpoint {
            detail: detail.into(),
        }
    }

    pub(crate) fn device(detail: impl Into<String>) -> Self {
        Self::InvalidDevice {
            detail: detail.into(),
        }
    }
}

/// Renders a URL for diagnostics without credentials, query or fragment.
#[must_use]
pub fn redact_url(url: &Url) -> String {
    let host = url.host_str().unwrap_or("");
    match url.port() {
        Some(port) => format!("{}://{}:{}{}", url.scheme(), host, port, url.path()),
        None => format!("{}://{}{}", url.scheme(), host, url.path()),
    }
}

/// Renders an unparsed URL string for diagnostics, redacting it if it parses and truncating it
/// otherwise.
#[must_use]
pub fn redact_url_str(raw: &str) -> String {
    match Url::parse(raw) {
        Ok(u) => redact_url(&u),
        Err(_) => {
            let cut: String = raw.chars().take(64).collect();
            let cut = cut.split(['?', '#']).next().unwrap_or("").to_string();
            format!("<unparsable url: {cut}>")
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_are_stable() {
        // These strings are a public contract with the platform bindings and logs.
        let cases = [
            (
                CoreError::NetworkUnavailable {
                    detail: String::new(),
                },
                "network_unavailable",
            ),
            (CoreError::device("x"), "invalid_device"),
            (CoreError::endpoint("x"), "invalid_endpoint"),
            (
                CoreError::ResponseTooLarge { limit_bytes: 1 },
                "response_too_large",
            ),
            (
                CoreError::UnsupportedMedia {
                    detail: String::new(),
                },
                "unsupported_media",
            ),
            (
                CoreError::RendererUnavailable {
                    detail: String::new(),
                },
                "renderer_unavailable",
            ),
            (
                CoreError::RendererNotFound { id: String::new() },
                "renderer_not_found",
            ),
            (CoreError::NoRendererSelected, "no_renderer_selected"),
            (
                CoreError::SoapFault {
                    action: "Play".into(),
                    upnp_code: Some(701),
                    description: "x".into(),
                },
                "soap_fault",
            ),
            (CoreError::protocol("x"), "protocol_error"),
            (
                CoreError::PlaybackFailed {
                    detail: String::new(),
                },
                "playback_failed",
            ),
            (
                CoreError::InvalidState {
                    detail: String::new(),
                },
                "invalid_state",
            ),
            (
                CoreError::Timeout {
                    operation: "x".into(),
                    after: Duration::from_secs(1),
                },
                "timeout",
            ),
            (CoreError::OperationCancelled, "operation_cancelled"),
            (CoreError::ShutDown, "shut_down"),
            (CoreError::internal("x"), "internal"),
            (
                CoreError::InvalidPlaylist {
                    detail: String::new(),
                },
                "invalid_playlist",
            ),
            (
                CoreError::SourceUnavailable {
                    detail: String::new(),
                    http_status: Some(404),
                },
                "source_unavailable",
            ),
        ];
        for (err, code) in cases {
            assert_eq!(err.code(), code, "{err:?}");
        }
    }

    #[test]
    fn redaction_strips_secrets() {
        let u =
            Url::parse("https://user:pw@cdn.example.com:8443/v/a.mp4?token=SECRET#t=1").unwrap();
        let r = redact_url(&u);
        assert_eq!(r, "https://cdn.example.com:8443/v/a.mp4");
        assert!(!r.contains("SECRET") && !r.contains("pw"));
        assert!(!redact_url_str("not a url?token=SECRET").contains("SECRET"));
    }

    #[test]
    fn soap_fault_message_includes_code() {
        let e = CoreError::SoapFault {
            action: "Seek".into(),
            upnp_code: Some(710),
            description: "Seek mode not supported".into(),
        };
        assert_eq!(
            e.to_string(),
            "Seek failed with UPnP error 710: Seek mode not supported"
        );
    }
}
