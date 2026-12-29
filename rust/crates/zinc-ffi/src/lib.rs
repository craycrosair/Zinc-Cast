//! UniFFI bindings for the Zinc Cast core (Kotlin for Android now, Swift for iOS later).
//!
//! Design notes (see `docs/decisions/ADR-0001-rust-first-android-first.md`):
//! * Async methods are plain `async fn` **without** UniFFI's `tokio` runtime option. The core
//!   engine spawns all work onto the single runtime it owns and returns runtime-agnostic
//!   futures. Dropping a future (a cancelled Kotlin coroutine or Swift `Task`) aborts the Rust
//!   task.
//! * Events are pulled: `EventStream.next()` is a suspend/async function returning the next
//!   event or `null`/`nil` when closed. Kotlin wraps it in a `Flow`, Swift in an
//!   `AsyncSequence`. Rust never calls into the JVM from its own threads.
//! * Panics are caught by UniFFI on every call and surface as foreign exceptions. They never
//!   unwind across the C ABI.
//! * Every error is a typed `ZincError` with a stable `code`.

use std::net::Ipv4Addr;
use std::sync::Arc;
use std::time::Duration;
use zinc_core as zc;

uniffi::setup_scaffolding!();

// ============================================================================ errors

/// Stable error categories. Variant names and `code` strings are a compatibility contract.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum ZincError {
    #[error("network unavailable: {detail}")]
    NetworkUnavailable { detail: String },
    #[error("invalid device: {detail}")]
    InvalidDevice { detail: String },
    #[error("endpoint rejected by network policy: {detail}")]
    InvalidEndpoint { detail: String },
    #[error("response exceeded the {limit_bytes}-byte limit")]
    ResponseTooLarge { limit_bytes: u64 },
    #[error("unsupported media: {detail}")]
    UnsupportedMedia { detail: String },
    #[error("renderer unavailable: {detail}")]
    RendererUnavailable { detail: String },
    #[error("renderer not found: {id}")]
    RendererNotFound { id: String },
    #[error("no renderer selected")]
    NoRendererSelected,
    #[error("{action} failed with UPnP error {upnp_code:?}: {description}")]
    SoapFault {
        action: String,
        upnp_code: Option<u32>,
        description: String,
    },
    #[error("protocol error: {detail}")]
    ProtocolError { detail: String },
    #[error("playback failed: {detail}")]
    PlaybackFailed { detail: String },
    #[error("invalid state: {detail}")]
    InvalidState { detail: String },
    #[error("{operation} timed out after {after_ms} ms")]
    Timeout { operation: String, after_ms: u64 },
    #[error("operation cancelled")]
    OperationCancelled,
    #[error("engine has been shut down")]
    ShutDown,
    #[error("internal error: {detail}")]
    Internal { detail: String },
    #[error("invalid playlist: {detail}")]
    InvalidPlaylist { detail: String },
    #[error("source unavailable: {detail}")]
    SourceUnavailable {
        detail: String,
        http_status: Option<u16>,
    },
}

fn ms(d: Duration) -> u64 {
    u64::try_from(d.as_millis()).unwrap_or(u64::MAX)
}

impl From<zc::CoreError> for ZincError {
    fn from(e: zc::CoreError) -> Self {
        use zc::CoreError as C;
        match e {
            C::NetworkUnavailable { detail } => Self::NetworkUnavailable { detail },
            C::InvalidDevice { detail } => Self::InvalidDevice { detail },
            C::InvalidEndpoint { detail } => Self::InvalidEndpoint { detail },
            C::ResponseTooLarge { limit_bytes } => Self::ResponseTooLarge { limit_bytes },
            C::UnsupportedMedia { detail } => Self::UnsupportedMedia { detail },
            C::RendererUnavailable { detail } => Self::RendererUnavailable { detail },
            C::RendererNotFound { id } => Self::RendererNotFound { id },
            C::NoRendererSelected => Self::NoRendererSelected,
            C::SoapFault {
                action,
                upnp_code,
                description,
            } => Self::SoapFault {
                action,
                upnp_code,
                description,
            },
            C::ProtocolError { detail } => Self::ProtocolError { detail },
            C::PlaybackFailed { detail } => Self::PlaybackFailed { detail },
            C::InvalidState { detail } => Self::InvalidState { detail },
            C::Timeout { operation, after } => Self::Timeout {
                operation,
                after_ms: ms(after),
            },
            C::OperationCancelled => Self::OperationCancelled,
            C::ShutDown => Self::ShutDown,
            C::Internal { detail } => Self::Internal { detail },
            C::InvalidPlaylist { detail } => Self::InvalidPlaylist { detail },
            C::SourceUnavailable {
                detail,
                http_status,
            } => Self::SourceUnavailable {
                detail,
                http_status,
            },
        }
    }
}

/// Error data carried inside records and events (where an exception type cannot be used).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ErrorInfo {
    /// Stable machine-readable code, e.g. `invalid_endpoint`.
    pub code: String,
    pub message: String,
}

impl From<&zc::CoreError> for ErrorInfo {
    fn from(e: &zc::CoreError) -> Self {
        Self {
            code: e.code().to_string(),
            message: e.to_string(),
        }
    }
}

/// Stable code for a `ZincError` (same strings as `ErrorInfo.code`).
#[uniffi::export]
#[must_use]
pub fn error_code(error: &ZincError) -> String {
    match error {
        ZincError::NetworkUnavailable { .. } => "network_unavailable",
        ZincError::InvalidDevice { .. } => "invalid_device",
        ZincError::InvalidEndpoint { .. } => "invalid_endpoint",
        ZincError::ResponseTooLarge { .. } => "response_too_large",
        ZincError::UnsupportedMedia { .. } => "unsupported_media",
        ZincError::RendererUnavailable { .. } => "renderer_unavailable",
        ZincError::RendererNotFound { .. } => "renderer_not_found",
        ZincError::NoRendererSelected => "no_renderer_selected",
        ZincError::SoapFault { .. } => "soap_fault",
        ZincError::ProtocolError { .. } => "protocol_error",
        ZincError::PlaybackFailed { .. } => "playback_failed",
        ZincError::InvalidState { .. } => "invalid_state",
        ZincError::Timeout { .. } => "timeout",
        ZincError::OperationCancelled => "operation_cancelled",
        ZincError::ShutDown => "shut_down",
        ZincError::Internal { .. } => "internal",
        ZincError::InvalidPlaylist { .. } => "invalid_playlist",
        ZincError::SourceUnavailable { .. } => "source_unavailable",
    }
    .to_string()
}

type FfiResult<T> = Result<T, ZincError>;

fn subtitles(file: Option<Vec<u8>>, offset_ms: i64) -> FfiResult<Option<zc::subtitles::Subtitles>> {
    file.map(|f| zc::subtitles::Subtitles::parse(&f, offset_ms).map_err(zc::CoreError::from))
        .transpose()
        .map_err(Into::into)
}

// ============================================================================ cast extras

/// How to cast something, beyond its address.
#[derive(Clone, Default, uniffi::Record)]
pub struct CastExtras {
    /// Request headers the source needs.
    pub headers: Option<StreamHeaders>,
    /// A subtitle file (SRT, ASS/SSA or WebVTT, as raw bytes) for the TV to show.
    pub subtitles: Option<Vec<u8>>,
    /// Moves the subtitles; positive = later.
    pub subtitle_offset_ms: i64,
    /// Language code or name of the sound (`StreamSound`), or the site's own choice.
    pub sound: Option<String>,
    /// Highest bandwidth (`StreamQuality`), or what a home network carries well.
    pub max_bandwidth: Option<u64>,
}

/// One language of a web stream's sound.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamSound {
    pub language: Option<String>,
    pub name: String,
    pub is_default: bool,
}

/// One picture quality of a web stream.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamQuality {
    /// Lines of the picture (1080, 720), if the stream says.
    pub height: Option<u32>,
    pub bandwidth: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamChoices {
    pub sounds: Vec<StreamSound>,
    /// Best first.
    pub qualities: Vec<StreamQuality>,
}

impl From<zc::relay::Choices> for StreamChoices {
    fn from(c: zc::relay::Choices) -> Self {
        Self {
            sounds: c
                .sounds
                .into_iter()
                .map(|s| StreamSound {
                    language: s.language,
                    name: s.name,
                    is_default: s.default,
                })
                .collect(),
            qualities: c
                .qualities
                .into_iter()
                .map(|q| StreamQuality {
                    height: q.height,
                    bandwidth: q.bandwidth,
                })
                .collect(),
        }
    }
}

// ============================================================================ converted films

/// What a film consists of whose sound the app converts to AAC.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FilmFormat {
    /// H.265 pictures; otherwise H.264.
    pub hevc: bool,
    /// The decoder's settings (SPS, PPS, VPS), each after a start code.
    pub parameter_sets: Vec<u8>,
    /// Sampling rate and channels of the converted sound.
    pub sample_rate: u32,
    pub channels: u8,
}

/// One picture (NAL units after start codes, in decoding order) or one plain AAC frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FilmSample {
    pub pts_us: i64,
    pub dts_us: i64,
    pub key: bool,
    /// Its bytes in the block of data; they follow those of the sample before it.
    pub size: u32,
}

/// The part of a film that is needed next.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct PieceRequest {
    pub piece: u64,
    /// The TV begins here: the piece has to reach back to the key frame at or before `from_us`.
    pub first: bool,
    /// What the piece holds, in microseconds of the film; `to_us` is not part of it.
    pub from_us: i64,
    pub to_us: i64,
}

impl PieceRequest {
    fn core(self) -> zc::converted::PieceRequest {
        zc::converted::PieceRequest {
            piece: self.piece,
            first: self.first,
        }
    }
}

/// A film on this phone whose sound the app converts while the TV plays it. The app pulls:
/// `next_request`, then `deliver` or `fail`, until `next_request` returns `null`/`nil`.
#[derive(uniffi::Object)]
pub struct ConvertedFilm {
    inner: zc::converted::ConvertedFilm,
}

#[uniffi::export]
impl ConvertedFilm {
    /// # Errors
    /// `UnsupportedMedia` for a sound format or length that can't be sent.
    #[uniffi::constructor]
    pub fn new(format: FilmFormat, duration_ms: u64) -> FfiResult<Arc<Self>> {
        let format = zc::converted::FilmFormat {
            video: if format.hevc {
                zc::mux::VideoFormat::Hevc
            } else {
                zc::mux::VideoFormat::H264
            },
            parameter_sets: format.parameter_sets,
            sample_rate: format.sample_rate,
            channels: format.channels,
        };
        let inner = zc::converted::ConvertedFilm::new(format, Duration::from_millis(duration_ms))?;
        Ok(Arc::new(Self { inner }))
    }

    /// The part the TV needs next; `null`/`nil` once it needs no more, for good.
    pub async fn next_request(&self) -> Option<PieceRequest> {
        let r = self.inner.next_request().await?;
        let length = i64::try_from(zc::converted::PIECE.as_micros()).unwrap_or(i64::MAX);
        let from_us = i64::try_from(r.piece)
            .unwrap_or(i64::MAX)
            .saturating_mul(length);
        Some(PieceRequest {
            piece: r.piece,
            first: r.first,
            from_us,
            to_us: from_us.saturating_add(length),
        })
    }

    /// Answers a request. Samples are listed apart from their bytes, which saves the two sides
    /// a copy for each.
    pub fn deliver(
        &self,
        request: PieceRequest,
        pictures: Vec<FilmSample>,
        picture_data: Vec<u8>,
        frames: Vec<FilmSample>,
        frame_data: Vec<u8>,
    ) {
        let core = |samples: Vec<FilmSample>| -> Vec<_> {
            samples
                .into_iter()
                .map(|s| zc::converted::Sample {
                    pts_us: s.pts_us,
                    dts_us: s.dts_us,
                    key: s.key,
                    size: usize::try_from(s.size).unwrap_or(usize::MAX),
                })
                .collect()
        };
        self.inner.deliver(
            request.core(),
            (&core(pictures), &picture_data),
            (&core(frames), &frame_data),
        );
    }

    /// Answers a request with a failure. `lasting`: the film can't be converted at all.
    pub fn fail(&self, request: PieceRequest, detail: String, lasting: bool) {
        self.inner.fail(request.core(), detail, lasting);
    }

    /// Ends the film. Idempotent. (Named `end`, not `close`: UniFFI objects already have `close()`.)
    pub fn end(&self) {
        self.inner.close();
    }
}

// ============================================================================ records

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CastProtocol {
    Dlna,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Renderer {
    pub id: String,
    pub protocol: CastProtocol,
    pub name: String,
    pub manufacturer: String,
    pub model: String,
    /// Validated IPv4 address the renderer is bound to.
    pub address: String,
}

impl From<zc::RendererInfo> for Renderer {
    fn from(r: zc::RendererInfo) -> Self {
        Self {
            id: r.id,
            protocol: match r.protocol {
                zc::Protocol::Dlna => CastProtocol::Dlna,
            },
            name: r.name,
            manufacturer: r.manufacturer,
            model: r.model,
            address: r.address.to_string(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackState {
    Idle,
    Loading,
    Playing,
    Paused,
    Stopped,
    Unknown,
}

impl From<zc::PlaybackState> for PlaybackState {
    fn from(s: zc::PlaybackState) -> Self {
        use zc::PlaybackState as P;
        match s {
            P::Idle => Self::Idle,
            P::Loading => Self::Loading,
            P::Playing => Self::Playing,
            P::Paused => Self::Paused,
            P::Stopped => Self::Stopped,
            P::Unknown => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlaybackStatus {
    pub renderer_id: Option<String>,
    pub state: PlaybackState,
    pub raw_transport_state: String,
    pub media_url: Option<String>,
    pub media_title: Option<String>,
    pub position_ms: u64,
    pub duration_ms: Option<u64>,
    pub last_error: Option<ErrorInfo>,
}

impl From<zc::PlaybackStatus> for PlaybackStatus {
    fn from(s: zc::PlaybackStatus) -> Self {
        Self {
            renderer_id: s.renderer_id,
            state: s.state.into(),
            raw_transport_state: s.raw_transport_state,
            media_url: s.media_url,
            media_title: s.media_title,
            position_ms: ms(s.position),
            duration_ms: s.duration.map(ms),
            last_error: s.last_error.as_ref().map(ErrorInfo::from),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MediaSupport {
    Advertised,
    NotAdvertised,
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Operation {
    Scan,
    AddRenderer,
    SelectRenderer,
    Cast,
    Play,
    Pause,
    Stop,
    Seek,
    SetVolume,
    GetVolume,
    RefreshStatus,
}

/// Engine events. See `zinc_core::engine::events` for ordering and delivery guarantees.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum EngineEvent {
    RendererDiscovered {
        renderer: Renderer,
    },
    RendererUpdated {
        renderer: Renderer,
    },
    RendererLost {
        renderer: Renderer,
    },
    RendererConflict {
        id: String,
        trusted_address: String,
        rejected_address: String,
    },
    RendererRejected {
        address: String,
        reason: ErrorInfo,
    },
    DiscoveryStateChanged {
        active: bool,
    },
    RendererSelected {
        renderer: Renderer,
    },
    PlaybackStateChanged {
        status: PlaybackStatus,
    },
    PositionUpdated {
        position_ms: u64,
        duration_ms: Option<u64>,
    },
    PlaybackStalled {
        raw_state: String,
        stalled_for_ms: u64,
    },
    CastFailed {
        error: ErrorInfo,
    },
    MediaSupportAdvisory {
        mime: String,
        support: MediaSupport,
    },
    NetworkChanged {
        available: bool,
        interface_address: Option<String>,
    },
    OperationCompleted {
        operation: Operation,
        error: Option<ErrorInfo>,
    },
    EventsDropped {
        count: u64,
    },
    EngineShutDown,
}

impl EngineEvent {
    /// `None` for what this enum can't carry (see [`VolumeStream`]).
    fn from_core(e: zc::EngineEvent) -> Option<Self> {
        use zc::EngineEvent as E;
        Some(match e {
            E::VolumeChanged { .. } => return None,
            E::RendererDiscovered(r) => Self::RendererDiscovered { renderer: r.into() },
            E::RendererUpdated(r) => Self::RendererUpdated { renderer: r.into() },
            E::RendererLost(r) => Self::RendererLost { renderer: r.into() },
            E::RendererConflict {
                id,
                trusted_address,
                rejected_address,
            } => Self::RendererConflict {
                id,
                trusted_address: trusted_address.to_string(),
                rejected_address: rejected_address.to_string(),
            },
            E::RendererRejected { address, reason } => Self::RendererRejected {
                address,
                reason: (&reason).into(),
            },
            E::DiscoveryStateChanged { active } => Self::DiscoveryStateChanged { active },
            E::RendererSelected(r) => Self::RendererSelected { renderer: r.into() },
            E::PlaybackStateChanged(s) => Self::PlaybackStateChanged { status: s.into() },
            E::PositionUpdated { position, duration } => Self::PositionUpdated {
                position_ms: ms(position),
                duration_ms: duration.map(ms),
            },
            E::PlaybackStalled {
                raw_state,
                stalled_for,
            } => Self::PlaybackStalled {
                raw_state,
                stalled_for_ms: ms(stalled_for),
            },
            E::CastFailed { error } => Self::CastFailed {
                error: (&error).into(),
            },
            E::MediaSupportAdvisory { mime, support } => Self::MediaSupportAdvisory {
                mime,
                support: match support {
                    zc::cast::MediaSupport::Advertised => MediaSupport::Advertised,
                    zc::cast::MediaSupport::NotAdvertised => MediaSupport::NotAdvertised,
                    zc::cast::MediaSupport::Unknown => MediaSupport::Unknown,
                },
            },
            E::NetworkChanged {
                available,
                interface,
            } => Self::NetworkChanged {
                available,
                interface_address: interface.map(|i| i.to_string()),
            },
            E::OperationCompleted { operation, error } => Self::OperationCompleted {
                operation: Operation::from_core(operation)?,
                error: error.as_ref().map(ErrorInfo::from),
            },
            E::EventsDropped { count } => Self::EventsDropped { count },
            E::EngineShutDown => Self::EngineShutDown,
        })
    }
}

impl Operation {
    /// `None` for what this enum can't carry.
    fn from_core(o: zc::Operation) -> Option<Self> {
        use zc::Operation as O;
        Some(match o {
            O::SetMute | O::GetMute => return None,
            O::Scan => Self::Scan,
            O::AddRenderer => Self::AddRenderer,
            O::SelectRenderer => Self::SelectRenderer,
            O::Cast => Self::Cast,
            O::Play => Self::Play,
            O::Pause => Self::Pause,
            O::Stop => Self::Stop,
            O::Seek => Self::Seek,
            O::SetVolume => Self::SetVolume,
            O::GetVolume => Self::GetVolume,
            O::RefreshStatus => Self::RefreshStatus,
        })
    }
}

/// One playable channel from an M3U playlist. Untrusted text: display it as plain text only.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlaylistChannel {
    pub name: String,
    /// The stream URL exactly as listed (`http`/`https`; query preserved). Pass it unchanged
    /// to `cast` or to the phone player.
    pub stream_url: String,
    pub group: Option<String>,
    pub logo_url: Option<String>,
    pub tvg_id: Option<String>,
    /// The playlist asks for custom request headers or DRM properties that a TV or an
    /// external player will not send, so playback may fail.
    pub needs_headers: bool,
    /// The valid request headers the entry asked for (DL-06): pass them to the phone player
    /// and to `cast_with_headers`. `None` when there are none (or all were invalid).
    #[uniffi(default = None)]
    pub request_headers: Option<StreamHeaders>,
}

/// Request headers a playlist stream needs (DL-06, ADR-0002). Only these three exist; values
/// are short visible ASCII, `referer` an http(s) URL, `origin` `scheme://host[:port]`.
#[derive(Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct StreamHeaders {
    pub user_agent: Option<String>,
    pub referer: Option<String>,
    pub origin: Option<String>,
}

// Values can carry tokens: Debug names the headers present, never their values.
impl std::fmt::Debug for StreamHeaders {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("StreamHeaders")
            .field("user_agent", &self.user_agent.as_ref().map(|_| "<set>"))
            .field("referer", &self.referer.as_ref().map(|_| "<set>"))
            .field("origin", &self.origin.as_ref().map(|_| "<set>"))
            .finish()
    }
}

impl From<&zc::stream_headers::StreamHeaders> for StreamHeaders {
    fn from(h: &zc::stream_headers::StreamHeaders) -> Self {
        Self {
            user_agent: h.user_agent().map(str::to_string),
            referer: h.referer().map(str::to_string),
            origin: h.origin().map(str::to_string),
        }
    }
}

impl StreamHeaders {
    fn validated(&self) -> FfiResult<zc::stream_headers::StreamHeaders> {
        Ok(zc::stream_headers::StreamHeaders::validated(
            self.user_agent.as_deref(),
            self.referer.as_deref(),
            self.origin.as_deref(),
        )?)
    }
}

/// A parsed playlist.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Playlist {
    pub channels: Vec<PlaylistChannel>,
    /// Entries that were present but unusable (no URL, unsupported scheme such as `rtmp` or
    /// `srt`, malformed URL).
    pub skipped_entries: u32,
    /// TV guide (XMLTV) links the playlist names, for `ZincEngine.fetch_guide`.
    #[uniffi(default = [])]
    pub guide_urls: Vec<String>,
}

impl From<zc::playlist::ParsedPlaylist> for Playlist {
    fn from(p: zc::playlist::ParsedPlaylist) -> Self {
        Self {
            channels: p
                .channels
                .into_iter()
                .map(|c| PlaylistChannel {
                    name: c.name,
                    stream_url: c.stream_url,
                    group: c.group,
                    logo_url: c.logo_url,
                    tvg_id: c.tvg_id,
                    needs_headers: c.needs_headers,
                    request_headers: (!c.headers.is_empty())
                        .then(|| StreamHeaders::from(&c.headers)),
                })
                .collect(),
            skipped_entries: p.skipped,
            guide_urls: p.guide_urls,
        }
    }
}

/// HTTP cache validators stored with a saved playlist (`ETag`, `Last-Modified`). Opaque to the app: store and pass
/// back unchanged. Invalid values are dropped by the core.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlaylistValidators {
    pub etag: Option<String>,
    pub last_modified: Option<String>,
}

impl From<zc::Validators> for PlaylistValidators {
    fn from(v: zc::Validators) -> Self {
        Self {
            etag: v.etag,
            last_modified: v.last_modified,
        }
    }
}

impl From<PlaylistValidators> for zc::Validators {
    fn from(v: PlaylistValidators) -> Self {
        Self {
            etag: v.etag,
            last_modified: v.last_modified,
        }
    }
}

/// Stage of a playlist fetch.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PlaylistStage {
    Connecting,
    Downloading,
    Reading,
    Done,
}

impl From<zc::FetchStage> for PlaylistStage {
    fn from(s: zc::FetchStage) -> Self {
        use zc::FetchStage as S;
        match s {
            S::Connecting => Self::Connecting,
            S::Downloading => Self::Downloading,
            S::Reading => Self::Reading,
            S::Done => Self::Done,
        }
    }
}

/// Progress snapshot of a playlist fetch. `bytes_received` counts decoded bytes; `bytes_total` is known only for
/// uncompressed bodies with a `Content-Length`; `channels` = channels read so far.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlaylistProgress {
    pub stage: PlaylistStage,
    pub bytes_received: u64,
    pub bytes_total: Option<u64>,
    pub channels: u32,
}

impl From<zc::FetchProgress> for PlaylistProgress {
    fn from(p: zc::FetchProgress) -> Self {
        Self {
            stage: p.stage.into(),
            bytes_received: p.bytes_received,
            bytes_total: p.bytes_total,
            channels: p.channels,
        }
    }
}

/// Result of a playlist fetch.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum PlaylistFetchOutcome {
    /// HTTP 304 to the given validators: the saved copy is current. Store the (possibly refreshed) validators.
    NotModified { validators: PlaylistValidators },
    /// A new playlist and the validators to store with it.
    Fetched {
        playlist: Playlist,
        validators: PlaylistValidators,
    },
}

impl From<zc::FetchOutcome> for PlaylistFetchOutcome {
    fn from(o: zc::FetchOutcome) -> Self {
        use zc::FetchOutcome as O;
        match o {
            O::NotModified { validators } => Self::NotModified {
                validators: validators.into(),
            },
            O::Fetched {
                playlist,
                validators,
            } => Self::Fetched {
                playlist: playlist.into(),
                validators: validators.into(),
            },
        }
    }
}

/// A running playlist fetch. Poll [`PlaylistFetch::progress`]; await [`PlaylistFetch::result`] once; call
/// [`PlaylistFetch::cancel`] to stop. Destroying the object also stops it. No partial result is ever returned.
#[derive(uniffi::Object)]
pub struct PlaylistFetch {
    inner: zc::PlaylistFetch,
}

#[uniffi::export]
impl PlaylistFetch {
    /// Current progress (cheap; safe to poll from the UI thread).
    #[must_use]
    pub fn progress(&self) -> PlaylistProgress {
        self.inner.progress().into()
    }

    /// Stops the fetch; a fetch still running then fails with `OperationCancelled`. A fetch that had
    /// already finished keeps its result, so a caller that cancelled must ignore a later result.
    /// Idempotent.
    pub fn cancel(&self) {
        self.inner.cancel();
    }

    /// Waits for the result (call once). Cancelling the awaiting coroutine/task cancels the fetch.
    ///
    /// # Errors
    /// As `ZincEngine::fetch_playlist`, plus `OperationCancelled` after `cancel`.
    pub async fn result(&self) -> FfiResult<PlaylistFetchOutcome> {
        Ok(self.inner.result().await?.into())
    }
}

/// What a page asks for ([`AdFilter::should_block`]). `Unknown` when the platform doesn't say.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WebRequestKind {
    Frame,
    Script,
    Stylesheet,
    Image,
    Font,
    Media,
    Fetch,
    Popup,
    Unknown,
}

impl From<WebRequestKind> for zc::ads::RequestKind {
    fn from(k: WebRequestKind) -> Self {
        use WebRequestKind as W;
        match k {
            W::Frame => Self::Frame,
            W::Script => Self::Script,
            W::Stylesheet => Self::Stylesheet,
            W::Image => Self::Image,
            W::Font => Self::Font,
            W::Media => Self::Media,
            W::Fetch => Self::Fetch,
            W::Popup => Self::Popup,
            W::Unknown => Self::Unknown,
        }
    }
}

/// What to hide on one page: `hide` at once; with `look_up`, also ask [`AdFilter::hide_for`]
/// about the page's classes and ids, passing `exceptions` back.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PageRules {
    pub hide: Vec<String>,
    pub exceptions: Vec<String>,
    pub look_up: bool,
}

/// Ad and tracker blocking for the Browser, on Brave's engine. Building one from lists takes up to
/// a few seconds (never on the UI thread); asking it is fast and allowed from any thread.
#[derive(uniffi::Object)]
pub struct AdFilter {
    inner: zc::ads::AdFilter,
}

#[uniffi::export]
impl AdFilter {
    /// Builds a filter from the texts of its lists (`ZincEngine.fetch_filter_list`).
    ///
    /// # Errors
    /// `UnsupportedMedia` for a text that isn't a filter list.
    #[uniffi::constructor]
    pub fn from_lists(lists: Vec<String>) -> FfiResult<Arc<Self>> {
        Ok(Arc::new(Self {
            inner: zc::ads::AdFilter::from_lists(&lists)?,
        }))
    }

    /// Loads what `save` returned.
    ///
    /// # Errors
    /// `UnsupportedMedia` if it is damaged or from another version: build it from the lists.
    #[uniffi::constructor]
    pub fn from_saved(data: Vec<u8>) -> FfiResult<Arc<Self>> {
        Ok(Arc::new(Self {
            inner: zc::ads::AdFilter::from_saved(&data)?,
        }))
    }

    /// The built filter, for a quick start next time.
    #[must_use]
    pub fn save(&self) -> Vec<u8> {
        self.inner.save()
    }

    /// Whether to refuse `url`, asked for by the page at `page_url`.
    #[must_use]
    pub fn should_block(&self, url: &str, page_url: &str, kind: WebRequestKind) -> bool {
        self.inner.should_block(url, page_url, kind.into())
    }

    /// What to hide on the page at `url`.
    #[must_use]
    pub fn page_rules(&self, url: &str) -> PageRules {
        let r = self.inner.page_rules(url);
        PageRules {
            hide: r.hide,
            exceptions: r.exceptions,
            look_up: r.look_up,
        }
    }

    /// The selectors to hide among elements with these classes and ids.
    #[must_use]
    pub fn hide_for(
        &self,
        classes: Vec<String>,
        ids: Vec<String>,
        exceptions: Vec<String>,
    ) -> Vec<String> {
        self.inner.hide_for(&classes, &ids, exceptions)
    }
}

/// Result of `ZincEngine.fetch_filter_list`. `text` is null when the saved copy is current.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FilterListDownload {
    pub text: Option<String>,
    /// Store with the list and pass back next time.
    pub validators: PlaylistValidators,
}

/// A playlist channel to find in a TV guide.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GuideWanted {
    pub tvg_id: Option<String>,
    pub name: String,
}

/// One programme. Untrusted text: display it as plain text only. Times are ms since 1970, UTC.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GuideProgramme {
    pub start_ms: i64,
    pub end_ms: i64,
    pub title: String,
    pub description: Option<String>,
}

/// Programmes in time order for the wanted channels at the positions `channels`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GuideChannel {
    pub channels: Vec<u32>,
    pub programmes: Vec<GuideProgramme>,
}

/// How a media source is delivered.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SourceKind {
    Progressive,
    Hls,
    Dash,
}

/// Whether a media source can be cast (see `ZincEngine.checkMedia`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CastVerdict {
    /// The TV path can load it.
    Ready,
    /// The provider refuses it outside its own player (HTTP 401/403/451).
    Restricted,
    /// Gone, offline or not answering.
    Unavailable,
    /// Not something a TV can play (web page, image, DASH, encrypted stream, …).
    Unsupported,
    /// On the local network; the TV loads it directly (not checked from the phone).
    LocalNetwork,
}

/// Result of `ZincEngine.checkMedia`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MediaCheck {
    pub verdict: CastVerdict,
    pub kind: SourceKind,
    pub mime: Option<String>,
    pub http_status: Option<u16>,
    pub size_bytes: Option<u64>,
    pub seekable: bool,
    /// Plain-language reason for anything but `Ready` (lower case, no trailing period).
    pub detail: String,
}

impl From<zc::source::MediaCheck> for MediaCheck {
    fn from(c: zc::source::MediaCheck) -> Self {
        use zc::source::{SourceKind as K, Verdict as V};
        Self {
            verdict: match c.verdict {
                V::Ready => CastVerdict::Ready,
                V::Restricted => CastVerdict::Restricted,
                V::Unavailable => CastVerdict::Unavailable,
                V::Unsupported => CastVerdict::Unsupported,
                V::LocalNetwork => CastVerdict::LocalNetwork,
            },
            kind: match c.kind {
                K::Progressive => SourceKind::Progressive,
                K::Hls => SourceKind::Hls,
                K::Dash => SourceKind::Dash,
            },
            mime: c.mime,
            http_status: c.http_status,
            size_bytes: c.size,
            seekable: c.seekable,
            detail: c.detail,
        }
    }
}

/// Parses M3U playlist text with the same parser `fetch_playlist` uses (no network).
///
/// # Errors
/// `InvalidPlaylist`.
#[uniffi::export]
pub fn parse_playlist(text: String) -> FfiResult<Playlist> {
    Ok(zc::playlist::parse_text(&text)?.into())
}

/// Takes ownership of a raw file descriptor handed over by the platform.
#[cfg(unix)]
fn file_from_fd(fd: i32) -> std::fs::File {
    use std::os::fd::FromRawFd;
    // SAFETY: the caller (`share_local_media`) receives a descriptor that the platform has
    // detached and no longer owns (Android `ParcelFileDescriptor.detachFd()`), so the File
    // becomes its sole owner and closes it exactly once.
    unsafe { std::fs::File::from_raw_fd(fd) }
}

#[cfg(not(unix))]
fn file_from_fd(_fd: i32) -> std::fs::File {
    unreachable!("file descriptors are only passed on unix platforms")
}

/// An open file on this device, owned by the engine from the moment it is adopted (DL-23,
/// ADR-0002 §2). Ownership rules: adopt right after `ParcelFileDescriptor.detachFd()` (no
/// suspension in between); a share takes the file exactly once and the server closes it when
/// the share ends; otherwise `discard()` or dropping the last reference closes it. Never twice.
/// (Named `discard`, not `close`: UniFFI objects already have `close()`, which frees the handle.)
#[derive(uniffi::Object)]
pub struct OwnedFile {
    file: std::sync::Mutex<Option<std::fs::File>>,
}

#[uniffi::export]
impl OwnedFile {
    /// Takes ownership of `fd` now (synchronously).
    ///
    /// # Errors
    /// `UnsupportedMedia` for a negative descriptor (nothing is taken).
    #[uniffi::constructor]
    pub fn adopt(fd: i32) -> FfiResult<Arc<Self>> {
        if fd < 0 {
            return Err(ZincError::UnsupportedMedia {
                detail: "invalid file descriptor".into(),
            });
        }
        Ok(Arc::new(Self {
            file: std::sync::Mutex::new(Some(file_from_fd(fd))),
        }))
    }

    /// Closes the descriptor now unless a share took it. Idempotent.
    pub fn discard(&self) {
        drop(self.slot().take());
    }

    /// Whether the descriptor is still held here (not shared, not closed).
    pub fn is_open(&self) -> bool {
        self.slot().is_some()
    }
}

impl OwnedFile {
    fn slot(&self) -> std::sync::MutexGuard<'_, Option<std::fs::File>> {
        self.file
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    /// Takes the file for a share; a second take fails.
    fn take(&self) -> FfiResult<std::fs::File> {
        self.slot()
            .take()
            .ok_or_else(|| ZincError::UnsupportedMedia {
                detail: "file already shared or closed".into(),
            })
    }
}

/// Engine options.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EngineOptions {
    pub worker_threads: u32,
    pub status_poll_interval_ms: u64,
    pub stall_threshold_ms: u64,
    /// Accept loopback renderer addresses and `http://127.x` playlist sources. **Testing
    /// only.** Production builds must leave this `false`: it would let LAN replies target
    /// services on the phone itself.
    pub allow_loopback: bool,
}

/// Production defaults.
#[uniffi::export]
#[must_use]
pub fn default_engine_options() -> EngineOptions {
    let d = zc::EngineConfig::default();
    EngineOptions {
        worker_threads: u32::try_from(d.worker_threads).unwrap_or(2),
        status_poll_interval_ms: ms(d.status_poll_interval),
        stall_threshold_ms: ms(d.stall_threshold),
        allow_loopback: false,
    }
}

/// Core version string.
#[uniffi::export]
#[must_use]
pub fn core_version() -> String {
    zc::VERSION.to_string()
}

// ============================================================================ objects

/// The engine. Create one per process and call `shutdown()` when finished. `shutdown()` may
/// block for up to the configured shutdown timeout (2 s by default), so call it off the main
/// thread.
#[derive(uniffi::Object)]
pub struct ZincEngine {
    inner: zc::Engine,
}

#[uniffi::export]
impl ZincEngine {
    /// Creates an engine with production defaults.
    ///
    /// # Errors
    /// `Internal` if the runtime or TLS cannot be initialised.
    #[uniffi::constructor]
    pub fn new() -> FfiResult<Arc<Self>> {
        Self::with_options(default_engine_options())
    }

    /// Creates an engine with explicit options.
    ///
    /// # Errors
    /// `Internal` if the runtime or TLS cannot be initialised.
    #[uniffi::constructor]
    pub fn with_options(options: EngineOptions) -> FfiResult<Arc<Self>> {
        let mut cfg = zc::EngineConfig {
            worker_threads: usize::try_from(options.worker_threads.clamp(1, 8)).unwrap_or(2),
            status_poll_interval: Duration::from_millis(
                options.status_poll_interval_ms.clamp(50, 60_000),
            ),
            stall_threshold: Duration::from_millis(options.stall_threshold_ms.clamp(100, 600_000)),
            ..zc::EngineConfig::default()
        };
        cfg.dlna.policy.allow_loopback = options.allow_loopback;
        cfg.playlist.policy.allow_loopback = options.allow_loopback;
        Ok(Arc::new(Self {
            inner: zc::Engine::new(cfg)?,
        }))
    }

    /// One discovery round. Returns the known renderers.
    ///
    /// # Errors
    /// `NetworkUnavailable`, `OperationCancelled`, `ShutDown`.
    pub async fn scan(&self, duration_ms: u32) -> FfiResult<Vec<Renderer>> {
        let d = Duration::from_millis(u64::from(duration_ms.clamp(500, 15_000)));
        Ok(self
            .inner
            .scan(d)
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    /// Starts continuous discovery (replaces a running one).
    ///
    /// # Errors
    /// `ShutDown`.
    pub fn start_discovery(&self, scan_duration_ms: u32, interval_ms: u32) -> FfiResult<()> {
        Ok(self.inner.start_discovery(zc::DiscoveryOptions {
            scan_duration: Duration::from_millis(u64::from(scan_duration_ms.clamp(500, 15_000))),
            interval: Duration::from_millis(u64::from(interval_ms.clamp(5_000, 3_600_000))),
        })?)
    }

    pub fn stop_discovery(&self) {
        self.inner.stop_discovery();
    }

    #[must_use]
    pub fn is_discovering(&self) -> bool {
        self.inner.is_discovering()
    }

    /// Manual pairing by device description URL (IP literal, private network).
    ///
    /// # Errors
    /// `InvalidEndpoint`, `InvalidDevice`, network errors.
    pub async fn add_renderer(&self, location: String) -> FfiResult<Renderer> {
        Ok(self.inner.add_renderer(location).await?.into())
    }

    #[must_use]
    pub fn renderers(&self) -> Vec<Renderer> {
        self.inner.renderers().into_iter().map(Into::into).collect()
    }

    /// # Errors
    /// `RendererNotFound`, `ShutDown`.
    pub async fn select_renderer(&self, id: String) -> FfiResult<Renderer> {
        Ok(self.inner.select_renderer(id).await?.into())
    }

    #[must_use]
    pub fn selected_renderer(&self) -> Option<Renderer> {
        self.inner.selected_renderer().map(Into::into)
    }

    /// Casts a direct HTTP(S) media URL to the selected renderer.
    ///
    /// # Errors
    /// `UnsupportedMedia`, `NoRendererSelected`, renderer errors.
    pub async fn cast(&self, url: String, title: Option<String>) -> FfiResult<()> {
        Ok(self.inner.cast(url, title).await?)
    }

    /// Casts a playlist stream with the request headers it needs (DL-06): the phone fetches it
    /// with them (public HLS through the relay, public https through the proxy). Empty headers
    /// behave like `cast`.
    ///
    /// # Errors
    /// `UnsupportedMedia` for invalid headers or a headered source the phone can't carry; the
    /// errors of `cast`.
    pub async fn cast_with_headers(
        &self,
        url: String,
        title: Option<String>,
        headers: StreamHeaders,
    ) -> FfiResult<()> {
        let headers = headers.validated()?;
        Ok(self.inner.cast_with_headers(url, title, headers).await?)
    }

    /// Casts with subtitles, headers and a choice of language and quality. Returns whether the
    /// TV was given the subtitles: not every source can carry them, and a TV may refuse them. One
    /// that accepts them may still not show them, and doesn't say so.
    ///
    /// # Errors
    /// The errors of `cast_with_headers`; `UnsupportedMedia` for an unusable subtitle file.
    pub async fn cast_with(
        &self,
        url: String,
        title: Option<String>,
        extras: CastExtras,
    ) -> FfiResult<bool> {
        let options = zc::engine::CastOptions {
            headers: extras
                .headers
                .map(|h| h.validated())
                .transpose()?
                .unwrap_or_default(),
            subtitles: subtitles(extras.subtitles, extras.subtitle_offset_ms)?,
            choice: zc::relay::Choice {
                sound: extras.sound,
                max_bandwidth: extras.max_bandwidth,
            },
        };
        Ok(self.inner.cast_with(url, title, options).await?)
    }

    /// The languages and picture qualities a web stream offers; both lists are empty for a video
    /// that comes in one version.
    ///
    /// # Errors
    /// Download errors, `UnsupportedMedia`.
    pub async fn stream_choices(
        &self,
        url: String,
        headers: Option<StreamHeaders>,
    ) -> FfiResult<StreamChoices> {
        let headers = headers
            .map(|h| h.validated())
            .transpose()?
            .unwrap_or_default();
        Ok(self.inner.stream_choices(url, headers).await?.into())
    }

    /// Casts `film`, whose sound the app converts. Start answering `ConvertedFilm::next_request`
    /// before calling this: a TV may not answer until it has something to show. The status
    /// reports `origin` as its media. Returns whether the TV was given the subtitles.
    ///
    /// # Errors
    /// `NoRendererSelected`, renderer errors, `UnsupportedMedia` for an unusable subtitle file.
    pub async fn cast_converted(
        &self,
        film: Arc<ConvertedFilm>,
        title: Option<String>,
        origin: String,
        start_ms: u64,
        subtitle_file: Option<Vec<u8>>,
        subtitle_offset_ms: i64,
    ) -> FfiResult<bool> {
        let subtitles = subtitles(subtitle_file, subtitle_offset_ms)?;
        let start = Duration::from_millis(start_ms);
        Ok(self
            .inner
            .cast_converted(&film.inner, title, origin, start, subtitles)
            .await?)
    }

    /// Shares a file on this device with the selected TV and returns the URL to cast. The file
    /// is taken out of `file` (see [`OwnedFile`]); only the selected TV may fetch it; any
    /// previous share is revoked.
    ///
    /// # Errors
    /// `UnsupportedMedia` (file already shared or closed), `NoRendererSelected`,
    /// `NetworkUnavailable`.
    pub async fn share_file(
        &self,
        file: Arc<OwnedFile>,
        mime: Option<String>,
        file_name: String,
    ) -> FfiResult<String> {
        let f = file.take()?;
        Ok(self.inner.share_file(f, mime, file_name).await?)
    }

    /// Shares a file on this device with the receiver at `peer_address` (a Chromecast) and
    /// returns the URL for it to load. The file is taken out of `file` (see [`OwnedFile`]).
    ///
    /// # Errors
    /// `UnsupportedMedia` (file already shared or closed), `InvalidEndpoint` (not a LAN unicast
    /// IPv4 address), `NetworkUnavailable`.
    pub async fn share_file_to(
        &self,
        file: Arc<OwnedFile>,
        mime: Option<String>,
        file_name: String,
        peer_address: String,
    ) -> FfiResult<String> {
        let f = file.take()?;
        let peer: std::net::IpAddr =
            peer_address
                .trim()
                .parse()
                .map_err(|_| ZincError::InvalidEndpoint {
                    detail: "invalid receiver address".into(),
                })?;
        Ok(self.inner.share_file_to(f, mime, file_name, peer).await?)
    }

    /// # Errors
    /// Renderer errors.
    pub async fn play(&self) -> FfiResult<()> {
        Ok(self.inner.play().await?)
    }

    /// # Errors
    /// Renderer errors.
    pub async fn pause(&self) -> FfiResult<()> {
        Ok(self.inner.pause().await?)
    }

    /// # Errors
    /// Renderer errors.
    pub async fn stop(&self) -> FfiResult<()> {
        Ok(self.inner.stop().await?)
    }

    /// Seeks to `position_ms` (whole seconds are sent). Refused while transitioning.
    ///
    /// # Errors
    /// `InvalidState`, renderer errors.
    pub async fn seek(&self, position_ms: u64) -> FfiResult<()> {
        Ok(self.inner.seek(Duration::from_millis(position_ms)).await?)
    }

    /// # Errors
    /// Renderer errors.
    pub async fn set_volume(&self, volume: u8) -> FfiResult<()> {
        Ok(self.inner.set_volume(volume).await?)
    }

    /// # Errors
    /// Renderer errors.
    pub async fn volume(&self) -> FfiResult<u8> {
        Ok(self.inner.volume().await?)
    }

    /// Mutes or unmutes the selected TV.
    ///
    /// # Errors
    /// Renderer errors; `InvalidState` if the TV has no mute control.
    pub async fn set_muted(&self, muted: bool) -> FfiResult<()> {
        Ok(self.inner.set_muted(muted).await?)
    }

    /// # Errors
    /// As `set_muted`.
    pub async fn muted(&self) -> FfiResult<bool> {
        Ok(self.inner.muted().await?)
    }

    /// Changes of the TV's own volume and mute (see [`VolumeStream`]).
    #[must_use]
    pub fn volume_changes(&self) -> Arc<VolumeStream> {
        Arc::new(VolumeStream {
            inner: self.inner.subscribe(),
        })
    }

    /// Converts subtitle files (SRT, ASS/SSA or WebVTT, as raw bytes) to clean WebVTT, moved by
    /// `offset_ms` (positive = later), and serves them behind the share at `media_url`. Returns
    /// one URL per file; calling it again replaces them.
    ///
    /// # Errors
    /// `UnsupportedMedia` for a file without usable subtitles or over a limit, `InvalidState` if
    /// `media_url` isn't shared.
    pub fn attach_subtitles(
        &self,
        media_url: String,
        files: Vec<Vec<u8>>,
        offset_ms: i64,
    ) -> FfiResult<Vec<String>> {
        Ok(self.inner.attach_subtitles(&media_url, &files, offset_ms)?)
    }

    /// Queries the renderer now.
    ///
    /// # Errors
    /// Renderer errors.
    pub async fn refresh_status(&self) -> FfiResult<PlaybackStatus> {
        Ok(self.inner.refresh_status().await?.into())
    }

    /// Latest known status (no network).
    #[must_use]
    pub fn playback_status(&self) -> PlaybackStatus {
        self.inner.playback_status().into()
    }

    /// Subscribes to events.
    #[must_use]
    pub fn subscribe(&self) -> Arc<EventStream> {
        Arc::new(EventStream {
            inner: self.inner.subscribe(),
        })
    }

    #[must_use]
    pub fn subscriber_count(&self) -> u32 {
        u32::try_from(self.inner.subscriber_count()).unwrap_or(u32::MAX)
    }
    /// Shares a file on this device with the selected TV and returns the URL to cast.
    ///
    /// Deprecated (DL-23): the descriptor is only owned once the call's future first runs, so
    /// a call cancelled before that leaks it. Use [`OwnedFile::adopt`] + `share_file`.
    ///
    /// `fd` is an open, readable file descriptor (Android: `ParcelFileDescriptor.detachFd()`).
    /// Ownership moves to the engine, which closes it when the share ends. Only the selected
    /// TV may fetch the file; any previous share is revoked.
    ///
    /// # Errors
    /// `NoRendererSelected`, `NetworkUnavailable`, `UnsupportedMedia`.
    pub async fn share_local_media(
        &self,
        fd: i32,
        mime: Option<String>,
        file_name: String,
    ) -> FfiResult<String> {
        if fd < 0 {
            return Err(ZincError::UnsupportedMedia {
                detail: "invalid file descriptor".into(),
            });
        }
        let file = file_from_fd(fd);
        Ok(self.inner.share_file(file, mime, file_name).await?)
    }

    /// Shares a file on this device with the receiver at `peer_address` (a Chromecast found by
    /// the app's Google Cast session) and returns the URL for that receiver to load.
    ///
    /// Deprecated (DL-23): use [`OwnedFile::adopt`] + `share_file_to`.
    ///
    /// `fd` is an open, readable file descriptor (Android: `ParcelFileDescriptor.detachFd()`).
    /// Ownership moves to the engine first, so the descriptor is closed on every error. Only
    /// `peer_address` may fetch the file; any previous share is revoked. The selected DLNA TV
    /// is not involved.
    ///
    /// # Errors
    /// `InvalidEndpoint` (not a LAN unicast IPv4 address), `NetworkUnavailable`,
    /// `UnsupportedMedia`.
    pub async fn share_local_media_to(
        &self,
        fd: i32,
        mime: Option<String>,
        file_name: String,
        peer_address: String,
    ) -> FfiResult<String> {
        if fd < 0 {
            return Err(ZincError::UnsupportedMedia {
                detail: "invalid file descriptor".into(),
            });
        }
        let file = file_from_fd(fd);
        let peer: std::net::IpAddr =
            peer_address
                .trim()
                .parse()
                .map_err(|_| ZincError::InvalidEndpoint {
                    detail: "invalid receiver address".into(),
                })?;
        Ok(self
            .inner
            .share_file_to(file, mime, file_name, peer)
            .await?)
    }

    /// Revokes the shared file and closes the local media server. Idempotent.
    pub fn stop_sharing(&self) {
        self.inner.stop_sharing();
    }

    /// Whether a file on this device is currently shared.
    pub fn is_sharing(&self) -> bool {
        self.inner.is_sharing()
    }

    /// Downloads and parses a Live TV playlist from a public HTTPS source. Cancelling the
    /// calling coroutine/task aborts the download.
    ///
    /// # Errors
    /// `InvalidEndpoint` (URL refused, TLS failure, redirect), `SourceUnavailable`
    /// (unreachable or HTTP error status), `Timeout`, `ResponseTooLarge`,
    /// `InvalidPlaylist`, `ShutDown`.
    pub async fn fetch_playlist(&self, url: String) -> FfiResult<Playlist> {
        Ok(self.inner.fetch_playlist(url).await?.into())
    }

    /// Starts a playlist download with stages, progress and cancellation. With `validators` (from a previous result)
    /// the request is conditional and may end in `NotModified`. Same network rules as `fetch_playlist`.
    ///
    /// # Errors
    /// `InvalidEndpoint` if the URL is refused; `ShutDown`; `Internal`. Download errors arrive through `result`.
    pub fn start_playlist_fetch(
        &self,
        url: String,
        validators: Option<PlaylistValidators>,
    ) -> FfiResult<Arc<PlaylistFetch>> {
        let inner = self
            .inner
            .start_playlist_fetch(url, validators.map(Into::into))?;
        Ok(Arc::new(PlaylistFetch { inner }))
    }

    /// Downloads an ad filter list (same network rules as `fetch_playlist`), or finds with
    /// `validators` that the saved copy is current.
    ///
    /// # Errors
    /// Those of `fetch_playlist`; `UnsupportedMedia` if it isn't a filter list.
    pub async fn fetch_filter_list(
        &self,
        url: String,
        validators: Option<PlaylistValidators>,
    ) -> FfiResult<FilterListDownload> {
        let (text, validators) = self
            .inner
            .fetch_filter_list(url, validators.map(Into::into))
            .await?;
        Ok(FilterListDownload {
            text,
            validators: validators.into(),
        })
    }

    /// Downloads a TV guide (XMLTV, plain or gzip; same network rules as `fetch_playlist`) and
    /// returns the programmes of the `wanted` channels between `from_ms` and `to_ms`.
    ///
    /// # Errors
    /// Those of `fetch_playlist`; `InvalidPlaylist` if it isn't a guide.
    pub async fn fetch_guide(
        &self,
        url: String,
        wanted: Vec<GuideWanted>,
        from_ms: i64,
        to_ms: i64,
    ) -> FfiResult<Vec<GuideChannel>> {
        let wanted = wanted
            .into_iter()
            .map(|w| zc::guide::WantedChannel {
                tvg_id: w.tvg_id,
                name: w.name,
            })
            .collect();
        let found = self.inner.fetch_guide(url, wanted, from_ms, to_ms).await?;
        Ok(found
            .into_iter()
            .map(|c| GuideChannel {
                channels: c.channels,
                programmes: c
                    .programmes
                    .into_iter()
                    .map(|p| GuideProgramme {
                        start_ms: p.start_ms,
                        end_ms: p.end_ms,
                        title: p.title,
                        description: p.description,
                    })
                    .collect(),
            })
            .collect())
    }

    /// Checks whether a media URL found on a web page can be cast, without casting it. It
    /// fetches exactly what casting would (one byte of a file, or the HLS playlists) under the
    /// public-stream policy, without cookies or forged headers. Cancelling the calling
    /// coroutine/task aborts the check.
    ///
    /// # Errors
    /// `UnsupportedMedia` for a URL that is not http(s); `ShutDown`.
    pub async fn check_media(&self, url: String) -> FfiResult<MediaCheck> {
        Ok(self.inner.check_media(url).await?.into())
    }

    /// Reports network availability and the local IPv4 address to discover from.
    ///
    /// # Errors
    /// `InvalidEndpoint` if `interface_address` is not an IPv4 literal.
    pub fn notify_network_changed(
        &self,
        available: bool,
        interface_address: Option<String>,
    ) -> FfiResult<()> {
        let iface = interface_address
            .map(|s| {
                s.parse::<Ipv4Addr>()
                    .map_err(|_| ZincError::InvalidEndpoint {
                        detail: format!("'{s}' is not an IPv4 address"),
                    })
            })
            .transpose()?;
        self.inner.notify_network_changed(available, iface);
        Ok(())
    }

    /// Shuts down (idempotent). Later calls fail with `ShutDown`.
    pub fn shutdown(&self) {
        self.inner.shutdown();
    }

    #[must_use]
    pub fn is_shut_down(&self) -> bool {
        self.inner.is_shut_down()
    }
}

/// A pull-based event subscription.
#[derive(uniffi::Object)]
pub struct EventStream {
    inner: zc::EventSubscription,
}

#[uniffi::export]
impl EventStream {
    /// Next event, or `None` once closed or after engine shutdown.
    pub async fn next(&self) -> Option<EngineEvent> {
        loop {
            if let Some(e) = EngineEvent::from_core(self.inner.next().await?) {
                return Some(e);
            }
        }
    }

    /// Unsubscribes; a pending `next()` returns `None`. Idempotent. (Named `unsubscribe`
    /// because UniFFI objects already have `close()` for releasing the native handle.)
    pub fn unsubscribe(&self) {
        self.inner.close();
    }

    #[must_use]
    pub fn is_closed(&self) -> bool {
        self.inner.is_closed()
    }
}

/// The selected TV's own volume; `None` where it doesn't say.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct RendererVolume {
    /// 0–100.
    pub volume: Option<u8>,
    pub muted: Option<bool>,
}

/// Changes of the TV's own volume and mute, whoever made them. A stream of its own, so that
/// [`EngineEvent`] keeps the variants the app's generated bindings know.
#[derive(uniffi::Object)]
pub struct VolumeStream {
    inner: zc::EventSubscription,
}

#[uniffi::export]
impl VolumeStream {
    /// Next change, or `None` once unsubscribed or after engine shutdown.
    pub async fn next(&self) -> Option<RendererVolume> {
        loop {
            if let zc::EngineEvent::VolumeChanged { volume, muted } = self.inner.next().await? {
                return Some(RendererVolume { volume, muted });
            }
        }
    }

    /// Unsubscribes; a pending `next()` returns `None`. Idempotent.
    pub fn unsubscribe(&self) {
        self.inner.close();
    }
}

// ============================================================================ Android init

/// The one hand-written JNI entry point. It initialises `rustls-platform-verifier` with the
/// application `Context` so Rust TLS uses the Android system trust store. JNI resolves this
/// symbol, so Kotlin must load the library with `System.loadLibrary("zinc_ffi")` first. Panics
/// are caught by `EnvUnowned::with_env` and rethrown as a Java `RuntimeException`.
#[cfg(target_os = "android")]
mod android {
    use jni::errors::ThrowRuntimeExAndDefault;
    use jni::objects::{JClass, JObject};
    use jni::EnvUnowned;

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_zinccast_app_core_ZincPlatform_nativeInit<'caller>(
        mut unowned_env: EnvUnowned<'caller>,
        _class: JClass<'caller>,
        context: JObject<'caller>,
    ) {
        unowned_env
            .with_env(|env| {
                android_logger::init_once(
                    android_logger::Config::default()
                        .with_max_level(log::LevelFilter::Info)
                        .with_tag("ZincCore"),
                );
                rustls_platform_verifier::android::init_with_env(env, context)
            })
            .resolve::<ThrowRuntimeExAndDefault>();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Regression 16: every core error maps to the same-named typed FFI error with the same
    /// stable code.
    #[test]
    fn error_conversion_is_total_and_codes_match() {
        use zc::CoreError as C;
        let samples = vec![
            C::NetworkUnavailable { detail: "d".into() },
            C::InvalidDevice { detail: "d".into() },
            C::InvalidEndpoint { detail: "d".into() },
            C::ResponseTooLarge { limit_bytes: 7 },
            C::UnsupportedMedia { detail: "d".into() },
            C::RendererUnavailable { detail: "d".into() },
            C::RendererNotFound { id: "x".into() },
            C::NoRendererSelected,
            C::SoapFault {
                action: "Play".into(),
                upnp_code: Some(701),
                description: "d".into(),
            },
            C::ProtocolError { detail: "d".into() },
            C::PlaybackFailed { detail: "d".into() },
            C::InvalidState { detail: "d".into() },
            C::Timeout {
                operation: "op".into(),
                after: Duration::from_millis(1500),
            },
            C::OperationCancelled,
            C::ShutDown,
            C::Internal { detail: "d".into() },
            C::InvalidPlaylist { detail: "d".into() },
            C::SourceUnavailable {
                detail: "d".into(),
                http_status: Some(503),
            },
        ];
        for c in samples {
            let code = c.code();
            let info = ErrorInfo::from(&c);
            let f = ZincError::from(c);
            assert_eq!(error_code(&f), code);
            assert_eq!(info.code, code);
        }
        assert_eq!(
            ZincError::from(C::Timeout {
                operation: "op".into(),
                after: Duration::from_millis(1500)
            }),
            ZincError::Timeout {
                operation: "op".into(),
                after_ms: 1500
            }
        );
    }

    #[test]
    fn parse_playlist_maps_records_and_errors() {
        let p = parse_playlist(
            "#EXTM3U\n#EXTINF:-1 group-title=\"News\" tvg-id=\"n\",N\n#EXTVLCOPT:http-referrer=https://r.example/\nhttps://a.example/n.m3u8?t=1\nrtmp://x/y\n".into(),
        )
        .unwrap();
        assert_eq!(
            p,
            Playlist {
                channels: vec![PlaylistChannel {
                    name: "N".into(),
                    stream_url: "https://a.example/n.m3u8?t=1".into(),
                    group: Some("News".into()),
                    logo_url: None,
                    tvg_id: Some("n".into()),
                    needs_headers: true,
                    request_headers: Some(StreamHeaders {
                        user_agent: None,
                        referer: Some("https://r.example/".into()),
                        origin: None,
                    }),
                }],
                skipped_entries: 1,
                guide_urls: vec![],
            }
        );
        let e = parse_playlist("<html></html>".into()).unwrap_err();
        assert_eq!(error_code(&e), "invalid_playlist");
    }

    #[test]
    fn engine_lifecycle_through_ffi_types() {
        let opts = EngineOptions {
            allow_loopback: true,
            ..default_engine_options()
        };
        let e = ZincEngine::with_options(opts).unwrap();
        let s = e.subscribe();
        assert_eq!(e.subscriber_count(), 1);
        assert!(matches!(
            e.notify_network_changed(true, Some("bogus".into())),
            Err(ZincError::InvalidEndpoint { .. })
        ));
        e.notify_network_changed(true, Some("192.168.1.42".into()))
            .unwrap();
        let rt = tokio::runtime::Builder::new_current_thread()
            .build()
            .unwrap();
        assert_eq!(
            rt.block_on(s.next()),
            Some(EngineEvent::NetworkChanged {
                available: true,
                interface_address: Some("192.168.1.42".into())
            })
        );
        assert_eq!(rt.block_on(e.play()), Err(ZincError::NoRendererSelected));
        e.shutdown();
        assert_eq!(rt.block_on(s.next()), Some(EngineEvent::EngineShutDown));
        assert_eq!(rt.block_on(s.next()), None);
        assert_eq!(rt.block_on(e.play()), Err(ZincError::ShutDown));
    }

    #[test]
    fn playlist_fetch_types_convert() {
        let validators = PlaylistValidators {
            etag: Some("\"etag-1\"".into()),
            last_modified: Some("Wed, 21 Oct 2015 07:28:00 GMT".into()),
        };
        let core_validators: zc::Validators = validators.clone().into();
        assert_eq!(
            core_validators,
            zc::Validators {
                etag: Some("\"etag-1\"".into()),
                last_modified: Some("Wed, 21 Oct 2015 07:28:00 GMT".into()),
            }
        );
        assert_eq!(
            PlaylistValidators::from(core_validators.clone()),
            validators
        );

        let empty_validators = PlaylistValidators {
            etag: None,
            last_modified: None,
        };
        assert_eq!(
            PlaylistValidators::from(zc::Validators::from(empty_validators.clone())),
            empty_validators
        );

        assert_eq!(
            PlaylistStage::from(zc::FetchStage::Connecting),
            PlaylistStage::Connecting
        );
        assert_eq!(
            PlaylistStage::from(zc::FetchStage::Downloading),
            PlaylistStage::Downloading
        );
        assert_eq!(
            PlaylistStage::from(zc::FetchStage::Reading),
            PlaylistStage::Reading
        );
        assert_eq!(
            PlaylistStage::from(zc::FetchStage::Done),
            PlaylistStage::Done
        );

        let progress = PlaylistProgress::from(zc::FetchProgress {
            stage: zc::FetchStage::Downloading,
            bytes_received: 2048,
            bytes_total: None,
            channels: 7,
        });
        assert_eq!(
            progress,
            PlaylistProgress {
                stage: PlaylistStage::Downloading,
                bytes_received: 2048,
                bytes_total: None,
                channels: 7,
            }
        );

        let not_modified = PlaylistFetchOutcome::from(zc::FetchOutcome::NotModified {
            validators: core_validators.clone(),
        });
        assert_eq!(
            not_modified,
            PlaylistFetchOutcome::NotModified {
                validators: validators.clone(),
            }
        );

        let fetched = PlaylistFetchOutcome::from(zc::FetchOutcome::Fetched {
            playlist: zc::playlist::ParsedPlaylist {
                channels: vec![zc::playlist::PlaylistEntry {
                    name: "Channel 1".into(),
                    stream_url: "https://example.com/1.m3u8".into(),
                    group: Some("News".into()),
                    logo_url: Some("https://example.com/1.png".into()),
                    tvg_id: Some("ch1".into()),
                    needs_headers: false,
                    headers: zc::stream_headers::StreamHeaders::default(),
                }],
                skipped: 2,
                guide_urls: vec![],
            },
            validators: core_validators,
        });
        assert_eq!(
            fetched,
            PlaylistFetchOutcome::Fetched {
                playlist: Playlist {
                    channels: vec![PlaylistChannel {
                        name: "Channel 1".into(),
                        stream_url: "https://example.com/1.m3u8".into(),
                        group: Some("News".into()),
                        logo_url: Some("https://example.com/1.png".into()),
                        tvg_id: Some("ch1".into()),
                        needs_headers: false,
                        request_headers: None,
                    }],
                    skipped_entries: 2,
                    guide_urls: vec![],
                },
                validators,
            }
        );
    }

    /// Drives an FFI future to completion on a throw-away current-thread runtime (the engine
    /// runs its own work on its own runtime, as in the other tests here).
    fn futures_lite_block_on<F: std::future::Future>(f: F) -> F::Output {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(f)
    }

    #[cfg(unix)]
    fn open_fd() -> (i32, std::path::PathBuf) {
        use std::os::fd::IntoRawFd;
        let path = std::env::temp_dir().join(format!(
            "zc-ownedfile-{}-{}",
            std::process::id(),
            rand_suffix()
        ));
        std::fs::write(&path, b"x").unwrap();
        (std::fs::File::open(&path).unwrap().into_raw_fd(), path)
    }

    #[cfg(unix)]
    fn rand_suffix() -> u128 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0)
    }

    /// Whether `fd` is still open on the test's own file. Checking only that the number is
    /// open raced with parallel tests reusing a closed number (flaky on 2026-12-01).
    #[cfg(unix)]
    fn fd_is_open(fd: i32, path: &std::path::Path) -> bool {
        let link = std::fs::read_link(format!("/proc/self/fd/{fd}"));
        let want = std::fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
        link.is_ok_and(|l| l == want || l == path)
    }

    /// DL-23: an adopted descriptor is closed when nothing shared it.
    #[cfg(unix)]
    #[test]
    fn owned_file_closes_unshared_descriptors() {
        let (fd, path) = open_fd();
        let f = OwnedFile::adopt(fd).unwrap();
        assert!(f.is_open() && fd_is_open(fd, &path));
        drop(f); // e.g. the share call was cancelled before its future ever ran
        assert!(!fd_is_open(fd, &path));

        let (fd, p2) = open_fd();
        let f = OwnedFile::adopt(fd).unwrap();
        f.discard();
        f.discard(); // idempotent
        assert!(!f.is_open() && !fd_is_open(fd, &p2));
        assert!(matches!(f.take(), Err(ZincError::UnsupportedMedia { .. })));
        assert!(matches!(
            OwnedFile::adopt(-1),
            Err(ZincError::UnsupportedMedia { .. })
        ));
        let _ = std::fs::remove_file(path);
        let _ = std::fs::remove_file(p2);
    }

    /// DL-23: a share takes the descriptor exactly once; the caller's discard() is then a no-op.
    #[cfg(unix)]
    #[test]
    fn owned_file_is_taken_once() {
        let (fd, path) = open_fd();
        let f = OwnedFile::adopt(fd).unwrap();
        let taken = f.take().unwrap();
        assert!(!f.is_open());
        assert!(f.take().is_err());
        f.discard();
        assert!(
            fd_is_open(fd, &path),
            "discard() must not close a descriptor a share owns"
        );
        drop(taken);
        assert!(!fd_is_open(fd, &path));
        let _ = std::fs::remove_file(path);
    }

    /// DL-23: a refused share (no TV selected) still closes the descriptor it took.
    #[cfg(unix)]
    #[test]
    fn refused_share_file_closes_the_descriptor() {
        let e = ZincEngine::new().unwrap();
        let (fd, path) = open_fd();
        let f = OwnedFile::adopt(fd).unwrap();
        let r = futures_lite_block_on(e.share_file(
            f.clone(),
            Some("video/mp4".into()),
            "v.mp4".into(),
        ));
        assert!(r.is_err());
        assert!(!f.is_open());
        assert!(!fd_is_open(fd, &path));
        e.shutdown();
        let _ = std::fs::remove_file(path);
    }

    /// DL-06: invalid headers are refused before anything is fetched; a headered source the
    /// phone can't carry is refused instead of being sent to the TV.
    #[test]
    fn cast_with_headers_refusals() {
        let e = ZincEngine::new().unwrap();
        let bad = StreamHeaders {
            user_agent: Some("a\r\nX-Injected: 1".into()),
            referer: None,
            origin: None,
        };
        let r = futures_lite_block_on(e.cast_with_headers(
            "https://cdn.example/a.m3u8".into(),
            None,
            bad,
        ));
        assert!(
            matches!(r, Err(ZincError::UnsupportedMedia { .. })),
            "{r:?}"
        );
        let ok = StreamHeaders {
            user_agent: Some("Agent/1".into()),
            referer: None,
            origin: None,
        };
        let r = futures_lite_block_on(e.cast_with_headers(
            "http://192.168.1.20/live.m3u8".into(),
            None,
            ok,
        ));
        assert!(
            matches!(r, Err(ZincError::UnsupportedMedia { .. })),
            "{r:?}"
        );
        e.shutdown();
    }

    #[test]
    fn cast_extras_are_checked_before_anything_is_sent() {
        let e = ZincEngine::new().unwrap();
        let cast = |subtitles: &[u8]| {
            futures_lite_block_on(e.cast_with(
                "http://192.168.1.20/film.mp4".into(),
                None,
                CastExtras {
                    subtitles: Some(subtitles.to_vec()),
                    ..CastExtras::default()
                },
            ))
        };
        assert!(matches!(
            cast(b"no subtitles in here"),
            Err(ZincError::UnsupportedMedia { .. })
        ));
        assert!(matches!(
            cast(b"1\n00:00:01,000 --> 00:00:02,000\nHello\n"),
            Err(ZincError::NoRendererSelected)
        ));
        e.shutdown();
    }

    #[test]
    fn a_converted_film_is_pulled() {
        let format = FilmFormat {
            hevc: true,
            parameter_sets: vec![0, 0, 0, 1, 0x40],
            sample_rate: 48_000,
            channels: 2,
        };
        assert!(ConvertedFilm::new(format.clone(), 0).is_err());
        let film = ConvertedFilm::new(format, 60_000).unwrap();
        film.end();
        film.end();
        assert_eq!(futures_lite_block_on(film.next_request()), None);
    }

    #[test]
    fn start_playlist_fetch_refuses_bad_url() {
        let e = ZincEngine::new().unwrap();
        assert!(matches!(
            e.start_playlist_fetch("http://127.0.0.1/x".into(), None),
            Err(ZincError::InvalidEndpoint { .. })
        ));
        e.shutdown();
    }
}
