//! Zinc Cast shared core.
//!
//! Platform-independent: no JNI, Android, iOS or UI dependencies. Platform bindings live in
//! the `zinc-ffi` crate (UniFFI).
//!
//! * [`engine`]: explicit-lifecycle [`Engine`] with events, cancellation and shutdown.
//! * [`cast`]: protocol-neutral casting abstraction ([`cast::CastBackend`],
//!   [`cast::RendererSession`]).
//! * [`dlna`]: the DLNA/UPnP backend.
//! * [`net`]: endpoint policy, hardened HTTP and TLS. Rust traffic is not covered by Android
//!   NSC, so destination rules are enforced here.
//! * [`media`]: media URL validation and DIDL-Lite.
//! * [`serve`]: the local media server for casting files that live on this device.

pub mod cast;
pub mod dlna;
pub mod engine;
pub mod error;
pub mod media;
pub mod net;
pub mod serve;

pub use cast::{PlaybackState, Protocol, RendererInfo};
pub use engine::{
    DiscoveryOptions, Engine, EngineConfig, EngineEvent, EventSubscription, Operation,
    PlaybackStatus,
};
pub use error::{CoreError, ErrorKind, Result};

/// Core version.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
