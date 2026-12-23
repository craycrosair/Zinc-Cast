//! Zinc Cast shared core.
//!
//! Platform-independent: no JNI, Android, iOS or UI dependencies. Platform bindings live in
//! the `zinc-ffi` crate (UniFFI).
//!
//! * [`engine`]: explicit-lifecycle [`Engine`] with events, cancellation and shutdown.
//! * [`cast`]: protocol-neutral casting abstraction ([`cast::CastBackend`],
//!   [`cast::RendererSession`]).
//! * [`dlna`]: the DLNA/UPnP backend.
//! * [`net`]: endpoint policies, hardened HTTP (LAN control and public playlist sources) and
//!   TLS. Rust traffic is not covered by Android NSC, so destination rules are enforced here.
//! * [`media`]: media URL validation and DIDL-Lite.
//! * [`serve`]: the local media server for casting files that live on this device.
//! * [`playlist`]: M3U/M3U8 playlist parsing (untrusted input) for Live TV playlists.
//! * [`guide`]: XMLTV programme guides (untrusted input), cut down to a playlist's channels.
//! * [`ads`]: ad and tracker blocking for the Browser, on Brave's engine and public filter lists.
//! * [`subtitles`]: SRT, ASS and WebVTT files → clean WebVTT with the viewer's timing offset.
//! * [`relay`]: HLS → continuous MPEG-TS relay, so TVs that can't play HLS or fetch HTTPS can
//!   show live channels.

pub mod ads;
pub mod cast;
pub mod dlna;
pub mod engine;
pub mod error;
pub mod guide;
pub mod media;
pub mod net;
pub mod playlist;
pub mod relay;
pub mod serve;
pub mod source;
pub mod stream_headers;
pub mod subtitles;

pub use cast::{PlaybackState, Protocol, RendererInfo};
pub use engine::{
    DiscoveryOptions, Engine, EngineConfig, EngineEvent, EventSubscription, FetchOutcome,
    FetchProgress, FetchStage, Operation, PlaybackStatus, PlaylistConfig, PlaylistFetch,
};
pub use error::{CoreError, ErrorKind, Result};
pub use net::public::Validators;

/// Core version.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
