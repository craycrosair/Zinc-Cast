//! Engine events, playback status and event subscriptions.
//!
//! ## Delivery contract
//! * **Channel:** one `tokio::sync::broadcast` channel per engine, with bounded capacity
//!   ([`super::EngineConfig::event_capacity`]).
//! * **Who receives what:** every [`EventSubscription`] receives every event published after
//!   it was created. Nothing is replayed. Use [`super::Engine::renderers`] and
//!   [`super::Engine::playback_status`] for the current state at subscription time.
//! * **Ordering:** events from one producer arrive in the order they were produced. There are
//!   two producers: the discovery task and the active session actor. Events from different
//!   producers may interleave.
//! * **Slow consumers:** a subscriber that falls more than `event_capacity` events behind gets
//!   [`EngineEvent::EventsDropped`] with the number lost, then continues with the newest
//!   events. Producers never block on consumers.
//! * **Threading:** `next()` is runtime-agnostic and completes on whichever thread polls it
//!   (the Kotlin coroutine dispatcher or the Swift executor). No engine thread ever calls into
//!   foreign code.
//! * **Lifetime:** `close()` (or dropping the subscription) unsubscribes immediately, and a
//!   pending `next()` returns `None`. After engine shutdown, `next()` delivers any events
//!   already queued and then returns `None`. [`EngineEvent::EngineShutDown`] is always the last event
//!   an engine publishes.

use crate::cast::{MediaSupport, PlaybackState, RendererInfo};
use crate::error::CoreError;
use std::net::Ipv4Addr;
use std::time::Duration;
use tokio::sync::{broadcast, Mutex};
use tokio_util::sync::CancellationToken;

/// The app-facing playback status, owned by the session actor.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlaybackStatus {
    pub renderer_id: Option<String>,
    pub state: PlaybackState,
    pub raw_transport_state: String,
    pub media_url: Option<String>,
    pub media_title: Option<String>,
    pub position: Duration,
    pub duration: Option<Duration>,
    pub last_error: Option<CoreError>,
}

impl Default for PlaybackStatus {
    fn default() -> Self {
        Self {
            renderer_id: None,
            state: PlaybackState::Idle,
            raw_transport_state: String::new(),
            media_url: None,
            media_title: None,
            position: Duration::ZERO,
            duration: None,
            last_error: None,
        }
    }
}

/// Operations reported through [`EngineEvent::OperationCompleted`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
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
    SetMute,
    GetMute,
    RefreshStatus,
}

/// Events published by the engine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineEvent {
    RendererDiscovered(RendererInfo),
    RendererUpdated(RendererInfo),
    /// The renderer expired (no longer announced) or was removed.
    RendererLost(RendererInfo),
    /// A second source claimed a known identity. The trusted entry was kept.
    RendererConflict {
        id: String,
        trusted_address: Ipv4Addr,
        rejected_address: Ipv4Addr,
    },
    /// A responder was ignored by the network policy or validation (diagnostic).
    RendererRejected {
        address: String,
        reason: CoreError,
    },
    DiscoveryStateChanged {
        active: bool,
    },
    RendererSelected(RendererInfo),
    PlaybackStateChanged(PlaybackStatus),
    PositionUpdated {
        position: Duration,
        duration: Option<Duration>,
    },
    /// The renderer's own volume (0–100) or mute changed, from its remote control for example.
    /// `None`: it doesn't say.
    VolumeChanged {
        volume: Option<u8>,
        muted: Option<bool>,
    },
    /// The renderer stayed in a loading/transitioning state longer than the stall threshold.
    /// Phase 0 quirk Q05 observed a renderer latched in `LG_TRANSITIONING`. Recovery is not
    /// automated because no recovery procedure has been verified on hardware.
    PlaybackStalled {
        raw_state: String,
        stalled_for: Duration,
    },
    /// Loading media onto the renderer failed.
    CastFailed {
        error: CoreError,
    },
    /// The renderer does not advertise the media type. Advisory only (quirk Q02).
    MediaSupportAdvisory {
        mime: String,
        support: MediaSupport,
    },
    NetworkChanged {
        available: bool,
        interface: Option<Ipv4Addr>,
    },
    OperationCompleted {
        operation: Operation,
        error: Option<CoreError>,
    },
    /// This subscriber missed `count` events because it fell behind.
    EventsDropped {
        count: u64,
    },
    EngineShutDown,
}

/// A subscription to engine events. See the module docs for the delivery contract.
pub struct EventSubscription {
    rx: Mutex<Option<broadcast::Receiver<EngineEvent>>>,
    closed: CancellationToken,
    engine_shutdown: CancellationToken,
}

impl EventSubscription {
    pub(crate) fn new(
        rx: broadcast::Receiver<EngineEvent>,
        engine_shutdown: CancellationToken,
    ) -> Self {
        Self {
            rx: Mutex::new(Some(rx)),
            closed: CancellationToken::new(),
            engine_shutdown,
        }
    }

    /// Waits for the next event. Returns `None` once the subscription is closed or the
    /// engine has shut down and the queue is drained.
    pub async fn next(&self) -> Option<EngineEvent> {
        let mut guard = self.rx.lock().await;
        let rx = guard.as_mut()?;
        let received = tokio::select! {
            biased;
            () = self.closed.cancelled() => None,
            r = rx.recv() => Some(r),
            // Listed after recv: queued events are delivered before shutdown ends the stream.
            () = self.engine_shutdown.cancelled() => None,
        };
        match received {
            Some(Ok(ev)) => Some(ev),
            Some(Err(broadcast::error::RecvError::Lagged(count))) => {
                Some(EngineEvent::EventsDropped { count })
            }
            Some(Err(broadcast::error::RecvError::Closed)) | None => {
                *guard = None; // release the receiver: unsubscribed
                None
            }
        }
    }

    /// Unsubscribes. A pending [`Self::next`] returns `None`. Idempotent.
    pub fn close(&self) {
        self.closed.cancel();
        if let Ok(mut guard) = self.rx.try_lock() {
            *guard = None;
        }
        // If `next()` currently holds the lock, it observes the cancellation and drops the
        // receiver itself.
    }

    #[must_use]
    pub fn is_closed(&self) -> bool {
        self.closed.is_cancelled()
    }
}
