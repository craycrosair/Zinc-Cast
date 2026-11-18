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
    }
    .to_string()
}

type FfiResult<T> = Result<T, ZincError>;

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

impl From<zc::EngineEvent> for EngineEvent {
    fn from(e: zc::EngineEvent) -> Self {
        use zc::EngineEvent as E;
        match e {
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
                operation: operation.into(),
                error: error.as_ref().map(ErrorInfo::from),
            },
            E::EventsDropped { count } => Self::EventsDropped { count },
            E::EngineShutDown => Self::EngineShutDown,
        }
    }
}

impl From<zc::Operation> for Operation {
    fn from(o: zc::Operation) -> Self {
        use zc::Operation as O;
        match o {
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
        }
    }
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

/// Engine options.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EngineOptions {
    pub worker_threads: u32,
    pub status_poll_interval_ms: u64,
    pub stall_threshold_ms: u64,
    /// Accept loopback renderer addresses. **Testing only.** Production builds must leave
    /// this `false`: it would let LAN replies target services on the phone itself.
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

    /// Revokes the shared file and closes the local media server. Idempotent.
    pub fn stop_sharing(&self) {
        self.inner.stop_sharing();
    }

    /// Whether a file on this device is currently shared.
    pub fn is_sharing(&self) -> bool {
        self.inner.is_sharing()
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
        self.inner.next().await.map(Into::into)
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
}
