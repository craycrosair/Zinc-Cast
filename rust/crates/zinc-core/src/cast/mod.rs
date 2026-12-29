//! Protocol-independent casting abstraction.
//!
//! Deliberately small. A protocol is a [`CastBackend`] that finds renderers and opens
//! [`RendererSession`]s, and a session performs transport commands. Everything
//! protocol-specific (SSDP, SOAP, DIDL-Lite) stays inside the backend. DLNA is the only
//! implementation today. A future Chromecast or AirPlay backend may be implemented in Rust or
//! wrap a platform SDK. Nothing here assumes either.

pub mod registry;

use crate::error::Result;
use crate::media::ValidatedMediaUrl;
use std::future::Future;
use std::net::Ipv4Addr;
use std::pin::Pin;
use std::sync::Arc;
use std::time::Duration;
use tokio_util::sync::CancellationToken;

/// Boxed `Send` future, used so the backend traits stay object-safe.
pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// Casting protocol of a renderer.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Protocol {
    Dlna,
}

/// Protocol-neutral description of a renderer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RendererInfo {
    /// Stable identifier, unique within the protocol (DLNA: the UDN).
    pub id: String,
    pub protocol: Protocol,
    pub name: String,
    pub manufacturer: String,
    pub model: String,
    /// The validated network address the renderer is bound to.
    pub address: Ipv4Addr,
}

/// Transport state as understood by the app (protocol-neutral).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlaybackState {
    /// Nothing loaded.
    Idle,
    /// Media is loading, buffering or transitioning.
    Loading,
    Playing,
    Paused,
    Stopped,
    /// The renderer reported a state we do not recognise, or could not be queried.
    Unknown,
}

/// A status snapshot reported by the renderer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemoteStatus {
    pub state: PlaybackState,
    /// The renderer's own state string (e.g. `PLAYING`, `LG_TRANSITIONING`).
    pub raw_state: String,
    pub position: Duration,
    pub duration: Option<Duration>,
    pub track_uri: Option<String>,
}

/// Something a renderer reported by itself, without being asked. Advisory: it makes the remote
/// quicker, and the poll that follows decides.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RemoteEvent {
    /// The transport state changed to (or was first reported as) this vendor state name.
    Transport {
        raw_state: String,
        state: PlaybackState,
    },
    /// Volume (on the device's own scale) or mute changed.
    Volume {
        device_volume: Option<u32>,
        muted: Option<bool>,
    },
    /// Events of one kind (`volume`, else transport) are now arriving, or no longer are.
    Coverage { volume: bool, active: bool },
}

/// Media to load on a renderer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaRequest {
    pub url: ValidatedMediaUrl,
    pub title: Option<String>,
    /// The URL is known to honour HTTP byte ranges (it is served by this device's media
    /// server), so the renderer may be told it can seek by bytes.
    pub byte_seekable: bool,
    /// The URL is this device's live relay ([`crate::relay`]): an endless MPEG-TS stream with
    /// no length and no seeking.
    pub live: bool,
    /// The relay carries a finished video ([`Self::live`] is set too): its length is known, and
    /// it can be loaded again from another place.
    pub vod: Option<VodSpan>,
    /// What the user asked to cast, when `url` is a relay for it. Reported as the status
    /// `media_url`, so the app sees the channel's own link rather than the relay address.
    pub origin: Option<String>,
    /// Address of an SRT file for the TV to show with it.
    pub subtitle: Option<String>,
}

/// The part of a finished video that a relayed stream carries.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VodSpan {
    /// Length of the whole video.
    pub duration: Duration,
    /// Where in it the stream begins.
    pub start: Duration,
}

impl VodSpan {
    /// How long the stream itself is.
    #[must_use]
    pub fn remaining(&self) -> Duration {
        self.duration.saturating_sub(self.start)
    }
}

/// Whether the renderer advertises support for a media type. This is advisory only: Phase 0
/// (quirk Q02) observed a renderer accepting HLS that it did not advertise, so a cast is never
/// blocked on this.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MediaSupport {
    Advertised,
    NotAdvertised,
    Unknown,
}

/// Options for one discovery round.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ScanRequest {
    /// How long to listen for answers.
    pub duration: Duration,
    /// Local IPv4 interface to send from (e.g. the Wi-Fi address). `None` lets the OS choose.
    pub interface: Option<Ipv4Addr>,
}

/// A change to a backend's set of known renderers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RendererChange {
    Added(RendererInfo),
    Updated(RendererInfo),
    /// Expired or explicitly removed.
    Removed(RendererInfo),
    /// A second source claimed an existing identity. The trusted entry was kept.
    Conflict {
        id: String,
        trusted_address: Ipv4Addr,
        rejected_address: Ipv4Addr,
    },
    /// A responder was ignored because it failed validation.
    Rejected {
        address: String,
        reason: crate::CoreError,
    },
}

/// A protocol implementation.
pub trait CastBackend: Send + Sync + 'static {
    fn protocol(&self) -> Protocol;

    /// Runs one discovery round. It must return promptly with
    /// [`crate::CoreError::OperationCancelled`] when `cancel` fires.
    fn scan<'a>(
        &'a self,
        request: &'a ScanRequest,
        cancel: &'a CancellationToken,
    ) -> BoxFuture<'a, Result<Vec<RendererChange>>>;

    /// Adds a renderer from an explicit, protocol-specific address (DLNA: description URL).
    /// This is the manual-pairing path for networks without multicast. Returns the registered
    /// renderer as announced and the registry change (if any). A `Conflict` change means the
    /// announcement was **not** registered; the engine reports it and fails the call.
    fn add_by_address<'a>(
        &'a self,
        address: &'a str,
    ) -> BoxFuture<'a, Result<(RendererInfo, Option<RendererChange>)>>;

    /// Removes expired renderers.
    fn expire(&self) -> Vec<RendererChange>;

    /// Currently known, unexpired renderers.
    fn renderers(&self) -> Vec<RendererInfo>;

    /// Opens a control session on a known renderer. The session keeps the trusted endpoints
    /// it was opened with, even if the registry later changes.
    ///
    /// # Errors
    /// [`crate::CoreError::RendererNotFound`] if the id is unknown.
    fn open_session(&self, id: &str) -> Result<Arc<dyn RendererSession>>;
}

/// Control of one renderer. Implementations must be cancel-safe: dropping a returned future
/// aborts the in-flight request.
pub trait RendererSession: Send + Sync + 'static {
    fn info(&self) -> &RendererInfo;
    fn load<'a>(&'a self, media: &'a MediaRequest) -> BoxFuture<'a, Result<()>>;
    fn play(&self) -> BoxFuture<'_, Result<()>>;
    fn pause(&self) -> BoxFuture<'_, Result<()>>;
    fn stop(&self) -> BoxFuture<'_, Result<()>>;
    fn seek(&self, position: Duration) -> BoxFuture<'_, Result<()>>;
    fn status(&self) -> BoxFuture<'_, Result<RemoteStatus>>;
    fn set_volume(&self, volume: u8) -> BoxFuture<'_, Result<()>>;
    fn volume(&self) -> BoxFuture<'_, Result<u8>>;
    /// Mutes or unmutes the renderer. Not every renderer can.
    fn set_mute(&self, _muted: bool) -> BoxFuture<'_, Result<()>> {
        Box::pin(async { Err(unsupported("mute")) })
    }
    fn mute(&self) -> BoxFuture<'_, Result<bool>> {
        Box::pin(async { Err(unsupported("mute")) })
    }
    /// Converts a volume from [`RemoteEvent::Volume`] to 0–100.
    fn volume_percent(&self, device_volume: u32) -> BoxFuture<'_, u8> {
        Box::pin(async move { u8::try_from(device_volume.min(100)).unwrap_or(100) })
    }
    /// Starts listening to the renderer's own events until `cancel` fires. `None`: it has none.
    /// Called once, on the engine's runtime.
    fn events(
        &self,
        _cancel: CancellationToken,
    ) -> Option<tokio::sync::mpsc::Receiver<RemoteEvent>> {
        None
    }
    /// The name under which the renderer lists `mime`, when it lists only another one
    /// ([`crate::media::other_names`]).
    fn own_name<'a>(&'a self, _mime: &'a str) -> BoxFuture<'a, Option<&'static str>> {
        Box::pin(async { None })
    }
    /// Advisory media-type support; must not fail the cast.
    fn media_support<'a>(&'a self, mime: &'a str) -> BoxFuture<'a, MediaSupport>;
}

fn unsupported(what: &str) -> crate::CoreError {
    crate::CoreError::InvalidState {
        detail: format!("this renderer has no {what} control"),
    }
}
