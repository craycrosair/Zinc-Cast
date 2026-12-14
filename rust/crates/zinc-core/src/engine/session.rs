//! Session actor: the single owner of a selected renderer's control session and playback
//! status.
//!
//! Commands arrive over an `mpsc` channel and are executed one at a time, so playback state
//! has exactly one writer. This removes the Phase 2 race where `select_device` reset the
//! status while a cast was in flight.
//!
//! Cancellation: each command carries a `oneshot` reply. If the caller goes away (its future
//! was dropped or aborted), `reply.closed()` fires and the in-flight request future is
//! dropped, which aborts the HTTP request.

use super::events::{EngineEvent, Operation, PlaybackStatus};
use crate::cast::{
    MediaRequest, MediaSupport, PlaybackState, RemoteStatus, RendererInfo, RendererSession,
};
use crate::error::{CoreError, Result};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, mpsc, oneshot, watch};
use tokio_util::sync::CancellationToken;

const MAX_POLL_FAILURES: u32 = 3;
/// A live relay counts as playing if it delivered data to the TV this recently. The relay
/// writes a segment every few seconds (target durations are typically 2–10 s).
const LIVE_ACTIVE_WINDOW: Duration = Duration::from_secs(15);

pub(crate) enum Command {
    Load(MediaRequest),
    Play,
    Pause,
    Stop,
    Seek(Duration),
    Refresh,
    SetVolume(u8),
    GetVolume,
}

impl Command {
    fn operation(&self) -> Operation {
        match self {
            Self::Load(_) => Operation::Cast,
            Self::Play => Operation::Play,
            Self::Pause => Operation::Pause,
            Self::Stop => Operation::Stop,
            Self::Seek(_) => Operation::Seek,
            Self::Refresh => Operation::RefreshStatus,
            Self::SetVolume(_) => Operation::SetVolume,
            Self::GetVolume => Operation::GetVolume,
        }
    }
}

#[derive(Debug)]
pub(crate) enum Reply {
    Unit,
    Status(PlaybackStatus),
    Volume(u8),
}

pub(crate) struct Request {
    pub cmd: Command,
    pub reply: oneshot::Sender<Result<Reply>>,
}

/// Handle to a running actor.
pub(crate) struct SessionHandle {
    pub info: RendererInfo,
    pub tx: mpsc::Sender<Request>,
    pub cancel: CancellationToken,
}

pub(crate) struct ActorConfig {
    pub poll_interval: Duration,
    pub stall_threshold: Duration,
    /// The engine's media server, consulted for live relay delivery.
    pub media: Option<crate::serve::MediaServer>,
}

pub(crate) fn spawn(
    handle: &tokio::runtime::Handle,
    session: Arc<dyn RendererSession>,
    status: Arc<watch::Sender<PlaybackStatus>>,
    events: broadcast::Sender<EngineEvent>,
    cfg: ActorConfig,
    cancel: CancellationToken,
) -> SessionHandle {
    let (tx, rx) = mpsc::channel(16);
    let info = session.info().clone();
    let mut actor = Actor {
        session,
        status,
        events,
        cfg,
        cancel: cancel.clone(),
        loading_since: None,
        stall_reported: false,
        poll_failures: 0,
        live: false,
    };
    actor.publish(PlaybackStatus {
        renderer_id: Some(info.id.clone()),
        ..PlaybackStatus::default()
    });
    // Detached: the actor stops when `cancel` fires (selection replaced or engine shutdown)
    // or when every command sender has been dropped.
    drop(handle.spawn(actor.run(rx)));
    SessionHandle { info, tx, cancel }
}

struct Actor {
    session: Arc<dyn RendererSession>,
    status: Arc<watch::Sender<PlaybackStatus>>,
    events: broadcast::Sender<EngineEvent>,
    cfg: ActorConfig,
    cancel: CancellationToken,
    loading_since: Option<Instant>,
    stall_reported: bool,
    poll_failures: u32,
    /// The loaded media is this device's live relay.
    live: bool,
}

impl Actor {
    async fn run(mut self, mut rx: mpsc::Receiver<Request>) {
        loop {
            let poll = self.should_poll();
            tokio::select! {
                biased;
                () = self.cancel.cancelled() => break,
                msg = rx.recv() => match msg {
                    Some(req) => self.handle(req).await,
                    None => break,
                },
                () = tokio::time::sleep(self.cfg.poll_interval), if poll => {
                    let _ = self.poll().await;
                }
            }
        }
        log::debug!("[session] actor for {} stopped", self.session.info().id);
    }

    fn should_poll(&self) -> bool {
        matches!(
            self.current().state,
            PlaybackState::Loading | PlaybackState::Playing | PlaybackState::Paused
        ) && self.poll_failures < MAX_POLL_FAILURES
    }

    fn current(&self) -> PlaybackStatus {
        self.status.borrow().clone()
    }

    fn emit(&self, ev: EngineEvent) {
        if !self.cancel.is_cancelled() {
            let _ = self.events.send(ev);
        }
    }

    fn publish(&mut self, next: PlaybackStatus) {
        if self.cancel.is_cancelled() {
            return; // A replaced session must not overwrite the new session's status.
        }
        let prev = self.current();
        let state_changed = prev.state != next.state
            || prev.raw_transport_state != next.raw_transport_state
            || prev.last_error != next.last_error
            || prev.media_url != next.media_url
            || prev.renderer_id != next.renderer_id;
        let position_changed = prev.position != next.position || prev.duration != next.duration;
        self.status.send_replace(next.clone());
        if state_changed {
            self.emit(EngineEvent::PlaybackStateChanged(next.clone()));
        }
        if position_changed {
            self.emit(EngineEvent::PositionUpdated {
                position: next.position,
                duration: next.duration,
            });
        }
    }

    async fn handle(&mut self, req: Request) {
        let Request { cmd, mut reply } = req;
        let op = cmd.operation();
        let cancel = self.cancel.clone();
        let result = {
            let fut = self.exec(cmd);
            tokio::pin!(fut);
            tokio::select! {
                biased;
                () = reply.closed() => Err(CoreError::OperationCancelled),
                () = cancel.cancelled() => Err(CoreError::OperationCancelled),
                r = &mut fut => r,
            }
        };
        self.emit(EngineEvent::OperationCompleted {
            operation: op,
            error: result.as_ref().err().cloned(),
        });
        let _ = reply.send(result);
    }

    async fn exec(&mut self, cmd: Command) -> Result<Reply> {
        match cmd {
            Command::Load(media) => self.load(media).await.map(|()| Reply::Unit),
            Command::Play => self.transport(Operation::Play).await,
            Command::Pause => self.transport(Operation::Pause).await,
            Command::Stop => self.transport(Operation::Stop).await,
            Command::Seek(pos) => {
                let r = self.session.seek(pos).await;
                // After a failed seek the renderer may be latched (Q05). Re-query, don't assume.
                let _ = self.poll().await;
                r.map(|()| Reply::Unit)
            }
            Command::Refresh => {
                self.poll_failures = 0;
                self.poll().await.map(Reply::Status)
            }
            Command::SetVolume(v) => self.session.set_volume(v).await.map(|()| Reply::Unit),
            Command::GetVolume => self.session.volume().await.map(Reply::Volume),
        }
    }

    async fn transport(&mut self, op: Operation) -> Result<Reply> {
        let r = match op {
            Operation::Play => self.session.play().await,
            Operation::Pause => self.session.pause().await,
            _ => self.session.stop().await,
        };
        self.poll_failures = 0;
        // The renderer is the source of truth: re-query instead of assuming the new state.
        let _ = self.poll().await;
        r.map(|()| Reply::Unit)
    }

    async fn load(&mut self, media: MediaRequest) -> Result<()> {
        let mut s = self.current();
        s.state = PlaybackState::Loading;
        s.raw_transport_state.clear();
        s.media_url = Some(
            media
                .origin
                .clone()
                .unwrap_or_else(|| media.url.as_str().to_string()),
        );
        self.live = media.live;
        s.media_title = media
            .title
            .clone()
            .or_else(|| Some(media.url.default_title()));
        s.position = Duration::ZERO;
        s.duration = None;
        s.last_error = None;
        self.publish(s);
        self.loading_since = Some(Instant::now());
        self.stall_reported = false;
        self.poll_failures = 0;

        if let Err(e) = self.session.load(&media).await {
            let mut s = self.current();
            s.state = PlaybackState::Unknown;
            s.last_error = Some(e.clone());
            self.publish(s);
            self.emit(EngineEvent::CastFailed { error: e.clone() });
            return Err(e);
        }
        // Advisory capability check (quirk Q02): never blocks the cast.
        let mime = media.url.mime_type();
        let support = self.session.media_support(mime).await;
        if support == MediaSupport::NotAdvertised {
            self.emit(EngineEvent::MediaSupportAdvisory {
                mime: mime.to_string(),
                support,
            });
        }
        // State stays Loading until the renderer itself reports PLAYING (no optimistic state).
        let _ = self.poll().await;
        Ok(())
    }

    async fn poll(&mut self) -> Result<PlaybackStatus> {
        match self.session.status().await {
            Ok(rs) => {
                self.poll_failures = 0;
                Ok(self.apply(rs))
            }
            Err(e) => {
                self.poll_failures += 1;
                if self.poll_failures >= MAX_POLL_FAILURES {
                    let mut s = self.current();
                    s.state = PlaybackState::Unknown;
                    s.last_error = Some(e.clone());
                    self.publish(s);
                }
                Err(e)
            }
        }
    }

    fn apply(&mut self, mut rs: RemoteStatus) -> PlaybackStatus {
        // LG webOS reports a live MPEG-TS stream as LG_TRANSITIONING for as long as it plays.
        // While it keeps reading from the relay, it is playing (raw state is kept as reported).
        if rs.state == PlaybackState::Loading
            && self.live
            && self
                .cfg
                .media
                .as_ref()
                .is_some_and(|m| m.live_feed_active(LIVE_ACTIVE_WINDOW))
        {
            rs.state = PlaybackState::Playing;
        }
        // The TV hung up on the relay before any video reached it: it will sit in
        // (LG_)TRANSITIONING forever. Report the cast as failed instead of "loading".
        if rs.state == PlaybackState::Loading
            && self.live
            && self
                .cfg
                .media
                .as_ref()
                .is_some_and(crate::serve::MediaServer::live_feed_failed)
        {
            self.live = false;
            let err = CoreError::PlaybackFailed {
                detail: "the TV closed the stream from this phone before any video arrived".into(),
            };
            log::warn!("[session] live relay delivered nothing; cast failed");
            let mut s = self.current();
            s.state = PlaybackState::Unknown;
            s.raw_transport_state.clone_from(&rs.raw_state);
            s.last_error = Some(err.clone());
            self.publish(s.clone());
            self.emit(EngineEvent::CastFailed { error: err });
            return s;
        }
        let mut s = self.current();
        s.state = rs.state;
        s.raw_transport_state.clone_from(&rs.raw_state);
        s.position = rs.position;
        s.duration = rs.duration;
        if s.media_url.is_none() {
            s.media_url = rs.track_uri;
        }
        if rs.state != PlaybackState::Unknown {
            s.last_error = None;
        }
        self.publish(s.clone());

        if rs.state == PlaybackState::Loading {
            let since = *self.loading_since.get_or_insert_with(Instant::now);
            let waited = since.elapsed();
            if waited >= self.cfg.stall_threshold && !self.stall_reported {
                self.stall_reported = true;
                log::warn!(
                    "[session] renderer stalled in {} for {waited:?}",
                    rs.raw_state
                );
                self.emit(EngineEvent::PlaybackStalled {
                    raw_state: rs.raw_state,
                    stalled_for: waited,
                });
            }
        } else {
            self.loading_since = None;
            self.stall_reported = false;
        }
        s
    }
}
