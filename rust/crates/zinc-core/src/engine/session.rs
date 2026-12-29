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
//!
//! What is shown runs ahead of the TV, but never away from it: Play, Pause and a skip show at once
//! what was asked for ([`Expected`], [`Skip`]), polls that still tell the old state are passed over
//! for a moment, and then the TV's own word counts again. A command never waits for a poll.

use super::events::{EngineEvent, Operation, PlaybackStatus};
use super::vod::Vod;
use crate::cast::{
    BoxFuture, MediaRequest, MediaSupport, PlaybackState, RemoteEvent, RemoteStatus, RendererInfo,
    RendererSession, VodSpan,
};
use crate::error::{CoreError, Result};
use std::collections::VecDeque;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, mpsc, oneshot, watch, Notify};
use tokio_util::sync::CancellationToken;

const MAX_POLL_FAILURES: u32 = 3;
/// A renderer that answers nothing for this long, too, is lost.
const LOST_AFTER: Duration = Duration::from_secs(5);
/// A lost renderer is asked again this often at first (a short Wi-Fi drop), then more rarely, and
/// after [`GIVE_UP_AFTER`] no more.
const LOST_POLL: Duration = Duration::from_secs(3);
const LOST_POLL_LATER: Duration = Duration::from_secs(15);
const LOST_SOON: Duration = Duration::from_secs(60);
const GIVE_UP_AFTER: Duration = Duration::from_secs(15 * 60);
/// A live relay counts as playing if it delivered data to the TV this recently. The relay
/// writes a segment every few seconds (target durations are typically 2–10 s).
const LIVE_ACTIVE_WINDOW: Duration = Duration::from_secs(15);
/// While loading, the first picture is what the person waits for.
const LOADING_POLL: Duration = Duration::from_millis(500);
/// Right after a command: until the renderer says what was asked for.
const FOLLOW_POLL: Duration = Duration::from_millis(300);
/// How long the renderer may take to do what was asked before its own word counts again.
const FOLLOW_TIME: Duration = Duration::from_secs(4);
/// Somebody gave a command or looked at the status this recently: they are watching.
const ATTENTION: Duration = Duration::from_secs(30);
/// How long a skip waits for a renderer that is busy, and how often it tries.
const SKIP_PATIENCE: Duration = Duration::from_secs(12);
const SKIP_RETRY: Duration = Duration::from_millis(150);
/// Shortest pause between two polls asked for by renderer events, however many arrive.
const EVENT_POLL_GAP: Duration = Duration::from_millis(250);
/// Volume is asked for this often. While somebody watches a renderer that has not shown yet that it
/// reports changes by itself, it is asked with every poll: some promise events and send none.
const VOLUME_POLL: Duration = Duration::from_secs(5);

/// A skip in a relayed video loads it anew, so three quick taps should be one skip: this long
/// after each one, another may replace it.
const SKIP_SETTLE: Duration = Duration::from_millis(350);

pub(crate) enum Command {
    Load(Box<MediaRequest>),
    Play,
    Pause,
    Stop,
    Seek(Duration),
    Refresh,
    SetVolume(u8),
    GetVolume,
    SetMute(bool),
    GetMute,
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
            Self::SetMute(_) => Operation::SetMute,
            Self::GetMute => Operation::GetMute,
        }
    }
}

#[derive(Debug)]
pub(crate) enum Reply {
    Unit,
    Status(PlaybackStatus),
    Volume(u8),
    Mute(bool),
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
    pub paused_poll_interval: Duration,
    /// Longest interval while somebody watches ([`ATTENTION`]).
    pub attentive_poll_interval: Duration,
    /// Fires when somebody subscribes to events.
    pub observed: Arc<Notify>,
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
        failing_since: None,
        live: false,
        vod: None,
        last_poll: None,
        placed: Instant::now(),
        attended: None,
        expected: None,
        skip: None,
        skipped: None,
        event_poll_due: false,
        volume: Level::default(),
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
    failing_since: Option<Instant>,
    /// The loaded media is this device's live relay.
    live: bool,
    /// ... and it carries a finished video.
    vod: Option<Vod>,
    last_poll: Option<Instant>,
    /// When the position shown was right.
    placed: Instant,
    /// The last command.
    attended: Option<Instant>,
    expected: Option<Expected>,
    /// A skip in a file that the renderer has not accepted yet.
    skip: Option<Skip>,
    /// The last skip it accepted.
    skipped: Option<Skipped>,
    /// The renderer reported a change that a poll has not confirmed yet.
    event_poll_due: bool,
    volume: Level,
}

/// The state that was asked for and is shown until the renderer has it, or its time is up.
struct Expected {
    state: PlaybackState,
    until: Instant,
}

/// A skip that waits for the renderer. Of several only the newest counts.
struct Skip {
    to: Duration,
    until: Instant,
    next_try: Instant,
    tries: u32,
    reply: oneshot::Sender<Result<Reply>>,
}

/// Until a renderer has followed a skip, it may still report the place before it.
struct Skipped {
    from: Duration,
    to: Duration,
    at: Instant,
}

/// What the actor waits for.
enum Step {
    Stop,
    Request(Option<Request>),
    Event(Option<RemoteEvent>),
    Look,
    Polled(Polled),
    Skip,
}

/// Everything asked of the renderer in one go.
struct Polled {
    status: Result<RemoteStatus>,
    /// `None`: not asked.
    volume: Option<Result<u8>>,
    muted: Option<Result<bool>>,
}

/// What is known about the renderer's own volume.
#[derive(Default)]
struct Level {
    percent: Option<u8>,
    muted: Option<bool>,
    /// The renderer promised to report changes by itself, and how often it did since.
    evented: bool,
    heard: u32,
    last_poll: Option<Instant>,
    percent_failures: u32,
    mute_failures: u32,
}

impl Actor {
    async fn run(mut self, mut rx: mpsc::Receiver<Request>) {
        // The event tasks end with this actor, whichever way it ends.
        let events_cancel = self.cancel.child_token();
        let _stop_events = events_cancel.clone().drop_guard();
        let mut remote = self.session.events(events_cancel);
        let observed = self.cfg.observed.clone();
        // What it can play is asked for now, so that the first cast needn't wait for it.
        let session = self.session.clone();
        drop(tokio::spawn(async move {
            let _ = session.own_name("video/mp4").await;
        }));
        // Requests read ahead while a skip settled.
        let mut waiting = VecDeque::new();
        // A poll runs beside everything else. A command drops it: its answer would be old.
        let mut poll: Option<BoxFuture<'static, Polled>> = None;
        loop {
            let next_poll = self.next_poll();
            let next_skip = self.skip.as_ref().map(|s| s.next_try);
            let step = tokio::select! {
                biased;
                () = self.cancel.cancelled() => Step::Stop,
                msg = next_request(&mut waiting, &mut rx) => Step::Request(msg),
                () = until(next_skip) => Step::Skip,
                ev = next_event(&mut remote) => Step::Event(ev),
                p = answer(&mut poll) => Step::Polled(p),
                // Wakes a poll that was suspended because nobody was listening.
                () = observed.notified() => Step::Look,
                () = tokio::time::sleep(next_poll.unwrap_or_default()),
                    if next_poll.is_some() && poll.is_none() =>
                {
                    poll = Some(self.ask(self.volume_due()));
                    Step::Look
                }
            };
            match step {
                Step::Stop | Step::Request(None) => break,
                Step::Request(Some(req)) => {
                    poll = None;
                    self.attended = Some(Instant::now());
                    let req = self.settle(req, &mut waiting, &mut rx).await;
                    match req.cmd {
                        Command::Seek(to) if self.vod.is_none() => self.want_skip(to, req.reply),
                        _ => self.handle(req).await,
                    }
                }
                Step::Skip => {
                    poll = None;
                    self.try_skip().await;
                }
                Step::Event(Some(ev)) => self.on_event(ev).await,
                Step::Event(None) => {
                    remote = None;
                    self.volume.evented = false;
                }
                Step::Polled(p) => {
                    poll = None;
                    let _ = self.polled(p);
                }
                Step::Look => {}
            }
        }
        log::debug!("[session] actor for {} stopped", self.session.info().id);
    }

    /// Time until the next poll, or `None` while there is nothing to poll for: nothing is
    /// playing, nobody listens to the engine's events, or the renderer is gone for good.
    fn next_poll(&self) -> Option<Duration> {
        if self.events.receiver_count() == 0 {
            return None;
        }
        let since = self.last_poll.map_or(Duration::MAX, |t| t.elapsed());
        if let Some(lost) = self.failing_since.filter(|_| self.lost()) {
            let pace = if lost.elapsed() < LOST_SOON {
                LOST_POLL
            } else {
                LOST_POLL_LATER
            };
            return (lost.elapsed() < GIVE_UP_AFTER).then(|| pace.saturating_sub(since));
        }
        let watched = self.attended.is_some_and(|t| t.elapsed() < ATTENTION);
        let calm = |interval: Duration| {
            if watched {
                interval.min(self.cfg.attentive_poll_interval)
            } else {
                interval
            }
        };
        let interval = match self.current().state {
            _ if self.event_poll_due => EVENT_POLL_GAP,
            _ if self.expected.is_some() || self.skipped.is_some() => {
                FOLLOW_POLL.min(self.cfg.poll_interval)
            }
            PlaybackState::Loading => self.cfg.poll_interval.min(LOADING_POLL),
            PlaybackState::Playing => calm(self.cfg.poll_interval),
            PlaybackState::Paused => calm(self.cfg.paused_poll_interval),
            _ => return None,
        };
        Some(interval.saturating_sub(since))
    }

    /// The renderer has not answered for a while; [`Self::polled`] has told so.
    fn lost(&self) -> bool {
        self.poll_failures >= MAX_POLL_FAILURES
            && self
                .failing_since
                .is_some_and(|t| t.elapsed() >= LOST_AFTER.min(self.cfg.poll_interval * 3))
    }

    /// Asks the renderer for its state, and for its volume if that is due. The answer goes to
    /// [`Self::polled`].
    fn ask(&mut self, volume: bool) -> BoxFuture<'static, Polled> {
        self.event_poll_due = false;
        self.last_poll = Some(Instant::now());
        if volume {
            self.volume.last_poll = Some(Instant::now());
        }
        let percent = volume && self.volume.percent_failures < MAX_POLL_FAILURES;
        let muted = volume && self.volume.mute_failures < MAX_POLL_FAILURES;
        let session = self.session.clone();
        Box::pin(async move {
            let status = session.status().await;
            let answers = status.is_ok();
            Polled {
                status,
                volume: if answers && percent {
                    Some(session.volume().await)
                } else {
                    None
                },
                muted: if answers && muted {
                    Some(session.mute().await)
                } else {
                    None
                },
            }
        })
    }

    fn volume_due(&self) -> bool {
        // The first event only says how things are; the second one that it does report changes.
        let reports = self.volume.evented && self.volume.heard > 1;
        let watched = self.attended.is_some_and(|t| t.elapsed() < ATTENTION);
        let pace = if watched && !reports {
            self.cfg.attentive_poll_interval.min(VOLUME_POLL)
        } else {
            VOLUME_POLL
        };
        // A little early is fine: it goes along with a poll of the state.
        self.volume
            .last_poll
            .is_none_or(|t| t.elapsed() + pace / 10 >= pace)
    }

    /// Takes in what the renderer answered.
    fn polled(&mut self, p: Polled) -> Result<PlaybackStatus> {
        let (mut percent, mut muted) = (self.volume.percent, self.volume.muted);
        match p.volume {
            Some(Ok(v)) => {
                percent = Some(v);
                self.volume.percent_failures = 0;
            }
            Some(Err(_)) => self.volume.percent_failures += 1,
            None => {}
        }
        match p.muted {
            Some(Ok(m)) => {
                muted = Some(m);
                self.volume.mute_failures = 0;
            }
            Some(Err(_)) => self.volume.mute_failures += 1,
            None => {}
        }
        if (percent, muted) != (self.volume.percent, self.volume.muted) {
            // It changed, and no event had told so.
            self.volume.heard = 0;
        }
        self.set_level(percent, muted);
        match p.status {
            Ok(rs) => {
                self.poll_failures = 0;
                self.failing_since = None;
                Ok(self.apply(rs))
            }
            Err(e) => {
                self.poll_failures += 1;
                self.failing_since.get_or_insert_with(Instant::now);
                self.expected = None;
                self.skipped = None;
                if self.lost() {
                    let mut s = self.current();
                    s.state = PlaybackState::Unknown;
                    s.last_error = Some(e.clone());
                    self.publish(s);
                }
                Err(e)
            }
        }
    }

    async fn on_event(&mut self, ev: RemoteEvent) {
        match ev {
            // Something else may be using the TV: only our own media's state matters here.
            RemoteEvent::Transport { raw_state, state } => {
                let mut s = self.current();
                if s.media_url.is_none() || s.raw_transport_state == raw_state {
                    return;
                }
                // Paused or playing on is shown at once; the poll that follows confirms it. The end
                // is not: the app goes on to the next video when it sees it.
                let flips = matches!(
                    (s.state, state),
                    (PlaybackState::Playing, PlaybackState::Paused)
                        | (PlaybackState::Paused, PlaybackState::Playing)
                );
                if flips && self.expected.is_none() {
                    s.position = self.place(&s);
                    s.state = state;
                    s.raw_transport_state = raw_state;
                    self.publish(s);
                }
                self.event_poll_due = true;
            }
            RemoteEvent::Volume {
                device_volume,
                muted,
            } => {
                self.volume.heard = self.volume.heard.saturating_add(1);
                let percent = match device_volume {
                    Some(v) => Some(self.session.volume_percent(v).await),
                    None => self.volume.percent,
                };
                self.set_level(percent, muted.or(self.volume.muted));
            }
            RemoteEvent::Coverage {
                volume: true,
                active,
            } => {
                self.volume.evented = active;
                self.volume.heard = 0;
            }
            // Polling goes on either way: transport events carry no position.
            RemoteEvent::Coverage { volume: false, .. } => {}
        }
    }

    fn set_level(&mut self, percent: Option<u8>, muted: Option<bool>) {
        if (percent, muted) == (self.volume.percent, self.volume.muted) {
            return;
        }
        (self.volume.percent, self.volume.muted) = (percent, muted);
        self.emit(EngineEvent::VolumeChanged {
            volume: percent,
            muted,
        });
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

    /// Where the video is by now.
    fn place(&self, s: &PlaybackStatus) -> Duration {
        let run = if s.state == PlaybackState::Playing {
            self.placed.elapsed().min(FOLLOW_TIME)
        } else {
            Duration::ZERO
        };
        let at = s.position + run;
        s.duration.map_or(at, |d| at.min(d))
    }

    /// A skip in a file. The new place is shown at once; the renderer gets it as soon as it can.
    fn want_skip(&mut self, to: Duration, reply: oneshot::Sender<Result<Reply>>) {
        let mut s = self.current();
        let from = match (self.skip.take(), &self.skipped) {
            // The one before it was never sent: this one counts instead.
            (Some(older), before) => {
                let _ = older.reply.send(Ok(Reply::Unit));
                before.as_ref().map_or(s.position, |b| b.from)
            }
            (None, Some(before)) => before.to,
            (None, None) => self.place(&s),
        };
        let now = Instant::now();
        s.position = to;
        self.publish(s);
        self.placed = now;
        self.skipped = Some(Skipped { from, to, at: now });
        self.skip = Some(Skip {
            to,
            until: now + SKIP_PATIENCE,
            next_try: now,
            tries: 0,
            reply,
        });
    }

    async fn try_skip(&mut self) {
        let Some(mut skip) = self.skip.take() else {
            return;
        };
        let cancel = self.cancel.clone();
        let sent = tokio::select! {
            biased;
            () = cancel.cancelled() => Err(CoreError::OperationCancelled),
            () = skip.reply.closed() => Err(CoreError::OperationCancelled),
            r = self.session.seek(skip.to) => r,
        };
        let refused = match &sent {
            Err(CoreError::InvalidState { .. }) => true,
            Err(CoreError::SoapFault { upnp_code, .. }) => *upnp_code == Some(701),
            _ => false,
        };
        // Busy with the skip before it, or not started yet: nothing is wrong, it needs a moment.
        // A skip sent to an LG that is still loading can leave it stuck (quirk Q05).
        if refused && Instant::now() < skip.until {
            skip.tries += 1;
            let busy = self
                .poll()
                .await
                .is_ok_and(|s| s.state == PlaybackState::Loading || skip.tries < 3);
            if busy {
                skip.next_try = Instant::now() + SKIP_RETRY;
                self.skip = Some(skip);
                return;
            }
        }
        let error = sent.as_ref().err().cloned();
        if error.is_some() {
            // After a failed seek the renderer may be latched (Q05). Re-query, don't assume.
            self.skipped = None;
            let _ = self.poll().await;
        } else if let Some(s) = &mut self.skipped {
            s.at = Instant::now();
            self.last_poll = None;
        }
        self.emit(EngineEvent::OperationCompleted {
            operation: Operation::Seek,
            error,
        });
        let _ = skip.reply.send(sent.map(|()| Reply::Unit));
    }

    /// Lets a skip in a relayed video settle: of several in a row only the last is carried out.
    /// The new place is shown right away.
    async fn settle(
        &mut self,
        mut req: Request,
        waiting: &mut VecDeque<Request>,
        rx: &mut mpsc::Receiver<Request>,
    ) -> Request {
        while let (Command::Seek(to), Some(vod)) = (&req.cmd, &self.vod) {
            let mut s = self.current();
            s.position = vod.clamp(*to);
            if let Some(m) = &self.cfg.media {
                m.prepare(s.position);
            }
            self.publish(s);
            match tokio::time::timeout(SKIP_SETTLE, next_request(waiting, rx)).await {
                Ok(Some(next)) if matches!(next.cmd, Command::Seek(_)) => {
                    let _ = std::mem::replace(&mut req, next)
                        .reply
                        .send(Ok(Reply::Unit));
                }
                Ok(Some(next)) => {
                    waiting.push_front(next);
                    break;
                }
                Ok(None) | Err(_) => break,
            }
        }
        req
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
            Command::Load(media) => self.load(*media).await.map(|()| Reply::Unit),
            Command::Play => self.transport(Operation::Play).await,
            Command::Pause => self.transport(Operation::Pause).await,
            Command::Stop => self.transport(Operation::Stop).await,
            Command::Seek(pos) => self.skip_to(pos).await,
            Command::Refresh => self.poll().await.map(Reply::Status),
            Command::SetVolume(v) => {
                self.session.set_volume(v).await?;
                self.set_level(Some(v), self.volume.muted);
                Ok(Reply::Unit)
            }
            Command::GetVolume => {
                let v = self.session.volume().await?;
                self.set_level(Some(v), self.volume.muted);
                Ok(Reply::Volume(v))
            }
            Command::SetMute(m) => {
                self.session.set_mute(m).await?;
                self.set_level(self.volume.percent, Some(m));
                Ok(Reply::Unit)
            }
            Command::GetMute => {
                let m = self.session.mute().await?;
                self.set_level(self.volume.percent, Some(m));
                Ok(Reply::Mute(m))
            }
        }
    }

    /// Goes to another place in a relayed video. The TV can't seek in the stream it has, so it
    /// gets a new one that begins there; a paused TV stays paused and gets it when it goes on.
    async fn skip_to(&mut self, to: Duration) -> Result<Reply> {
        let paused = self.current().state == PlaybackState::Paused;
        let Some(vod) = &mut self.vod else {
            return Err(CoreError::internal("no relayed video to skip in"));
        };
        let to = vod.clamp(to);
        if paused {
            vod.pending = Some(to);
            let mut s = self.current();
            s.position = to;
            self.publish(s);
            return Ok(Reply::Unit);
        }
        let duration = vod.duration;
        let mut media = vod.media.clone();
        let url = self
            .cfg
            .media
            .as_ref()
            .and_then(|m| m.reposition(to))
            .ok_or_else(|| CoreError::InvalidState {
                detail: "the video is no longer being sent to the TV".into(),
            })?;
        log::info!("[session] skipping to {to:?} of {duration:?}");
        media.url = crate::media::ValidatedMediaUrl::parse(&url)?;
        media.subtitle = self
            .cfg
            .media
            .as_ref()
            .and_then(|m| m.srt_url(media.url.url()));
        media.vod = Some(VodSpan {
            duration,
            start: to,
        });
        self.load(media).await.map(|()| Reply::Unit)
    }

    /// Where a relayed video has to be loaded anew before the TV can play on: a skip was made
    /// while it was paused, or its connection ended meanwhile.
    fn play_from(&self) -> Option<Duration> {
        let vod = self.vod.as_ref()?;
        vod.pending.or_else(|| {
            let meter = self.cfg.media.as_ref()?.live_meter()?;
            meter.broken_off().then(|| self.current().position)
        })
    }

    async fn transport(&mut self, op: Operation) -> Result<Reply> {
        if let Some(from) = (op == Operation::Play).then(|| self.play_from()).flatten() {
            if let Some(vod) = &mut self.vod {
                vod.pending = None;
            }
            let mut s = self.current();
            s.state = PlaybackState::Loading; // no longer paused: skip_to loads right away
            self.publish(s);
            return self.skip_to(from).await;
        }
        let before = self.current();
        let wanted = match op {
            Operation::Play => PlaybackState::Playing,
            Operation::Pause => PlaybackState::Paused,
            _ => PlaybackState::Stopped,
        };
        let running = matches!(before.state, PlaybackState::Playing | PlaybackState::Paused);
        if running && op != Operation::Stop {
            let mut s = before.clone();
            s.position = self.place(&before);
            s.state = wanted;
            s.raw_transport_state.clear();
            self.publish(s);
            self.placed = Instant::now();
            self.expected = Some(Expected {
                state: wanted,
                until: Instant::now() + FOLLOW_TIME,
            });
        }
        let asked = Instant::now();
        let r = loop {
            let r = match op {
                Operation::Play => self.session.play().await,
                Operation::Pause => self.session.pause().await,
                _ => self.session.stop().await,
            };
            // Busy with a skip, for example: it takes the command in a moment.
            let busy = matches!(
                &r,
                Err(CoreError::SoapFault {
                    upnp_code: Some(701),
                    ..
                })
            );
            if busy && self.expected.is_some() && asked.elapsed() < FOLLOW_TIME {
                tokio::time::sleep(SKIP_RETRY).await;
                continue;
            }
            break r;
        };
        if r.is_ok() {
            if op == Operation::Stop {
                self.vod = None;
            } else if let Some(vod) = &mut self.vod {
                vod.paused = op == Operation::Pause;
            }
        }
        if let (Ok(()), Some(e)) = (&r, &mut self.expected) {
            // The polls that follow confirm it, or say what is really the case.
            e.until = Instant::now() + FOLLOW_TIME;
            self.last_poll = None;
        } else {
            if self.expected.take().is_some() {
                self.publish(before);
            }
            let _ = self.poll().await;
        }
        r.map(|()| Reply::Unit)
    }

    async fn load(&mut self, mut media: MediaRequest) -> Result<()> {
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
        self.vod = media
            .vod
            .map(|v| Vod::new(media.clone(), v.duration, v.start, Instant::now()));
        s.media_title = media
            .title
            .clone()
            .or_else(|| Some(media.url.default_title()));
        s.position = media.vod.map_or(Duration::ZERO, |v| v.start);
        s.duration = media.vod.map(|v| v.duration);
        s.last_error = None;
        self.publish(s);
        self.loading_since = Some(Instant::now());
        self.stall_reported = false;
        self.poll_failures = 0;
        self.failing_since = None;
        self.expected = None;
        self.skipped = None;
        if let Some(skip) = self.skip.take() {
            let _ = skip.reply.send(Err(CoreError::OperationCancelled));
        }

        if !media.live {
            if let Some(name) = self.session.own_name(media.url.mime_type()).await {
                log::info!("[engine] the renderer calls this type {name}");
                if let Some(server) = &self.cfg.media {
                    server.rename_type(media.url.url(), name);
                }
                media.url = media.url.described_as(name);
            }
        }
        let mut loaded = self.session.load(&media).await;
        // A TV that can't make sense of the subtitles may refuse the video with them.
        if media.subtitle.is_some() && matches!(loaded, Err(CoreError::SoapFault { .. })) {
            log::info!("[session] refused; trying without subtitles");
            media.subtitle = None;
            if let Some(server) = &self.cfg.media {
                server.detach_srt(media.url.url());
            }
            loaded = self.session.load(&media).await;
        }
        if let Err(e) = loaded {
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

    /// Asks for the state and waits for the answer.
    async fn poll(&mut self) -> Result<PlaybackStatus> {
        let p = self.ask(false).await;
        self.polled(p)
    }

    /// Passes over what the renderer says about the time before the last command.
    fn look_ahead(&mut self, rs: &mut RemoteStatus) {
        if let Some(e) = &self.expected {
            let behind = matches!(
                rs.state,
                PlaybackState::Playing | PlaybackState::Paused | PlaybackState::Loading
            );
            if rs.state != e.state && behind && Instant::now() < e.until {
                rs.state = e.state;
                rs.raw_state.clear();
                if let Some(vod) = &mut self.vod {
                    vod.paused = e.state == PlaybackState::Paused;
                }
            } else {
                self.expected = None;
            }
        }
        if let Some(s) = &self.skipped {
            let from = s.from + s.at.elapsed();
            let old = rs.state == PlaybackState::Loading
                || rs.position.abs_diff(from) < rs.position.abs_diff(s.to)
                || rs.position.is_zero();
            if self.skip.is_some() || (old && s.at.elapsed() < FOLLOW_TIME) {
                rs.position = s.to;
            } else {
                self.skipped = None;
            }
        }
    }

    fn apply(&mut self, mut rs: RemoteStatus) -> PlaybackStatus {
        if let Some(vod) = &mut self.vod {
            let meter = self.cfg.media.as_ref().and_then(|m| m.live_meter());
            vod.correct(&mut rs, meter.as_deref(), Instant::now());
        }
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
        self.look_ahead(&mut rs);
        self.placed = Instant::now();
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

async fn next_request(
    waiting: &mut VecDeque<Request>,
    rx: &mut mpsc::Receiver<Request>,
) -> Option<Request> {
    match waiting.pop_front() {
        Some(r) => Some(r),
        None => rx.recv().await,
    }
}

async fn until(at: Option<Instant>) {
    match at {
        Some(at) => tokio::time::sleep_until(at.into()).await,
        None => std::future::pending().await,
    }
}

/// The answer to the poll under way; never completes while there is none.
async fn answer(poll: &mut Option<BoxFuture<'static, Polled>>) -> Polled {
    match poll {
        Some(p) => p.await,
        None => std::future::pending().await,
    }
}

/// The next renderer event; never completes for a renderer without events.
async fn next_event(remote: &mut Option<mpsc::Receiver<RemoteEvent>>) -> Option<RemoteEvent> {
    match remote {
        Some(rx) => rx.recv().await,
        None => std::future::pending().await,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cast::Protocol;
    use crate::relay::Fetch;
    use crate::serve::MediaServer;
    use crate::ts::fixtures::{pictures, segment};
    use std::net::Ipv4Addr;
    use std::sync::Mutex;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    const fn secs(s: u64) -> Duration {
        Duration::from_secs(s)
    }

    /// Ten minutes of video: sixty segments of ten seconds, a key frame every second.
    struct Video;

    impl Fetch for Video {
        fn fetch<'a>(
            &'a self,
            url: &'a url::Url,
            _limit: u64,
            _deadline: Duration,
        ) -> BoxFuture<'a, Result<(Vec<u8>, url::Url)>> {
            Box::pin(async move {
                let body = if url.path().ends_with(".m3u8") {
                    use std::fmt::Write;
                    let mut l = String::from("#EXTM3U\n#EXT-X-TARGETDURATION:10\n");
                    for i in 0..60 {
                        let _ = write!(l, "#EXTINF:10,\n{i}.ts\n");
                    }
                    l.push_str("#EXT-X-ENDLIST\n");
                    l.into_bytes()
                } else {
                    segment(0, 10, 1, true)
                };
                Ok((body, url.clone()))
            })
        }
    }

    /// A TV like the LG: `Seek` does nothing for it, it reads whatever address it is given.
    struct FakeTv {
        info: RendererInfo,
        state: Mutex<PlaybackState>,
        position: Mutex<Duration>,
        loads: Mutex<Vec<MediaRequest>>,
        seeks: Mutex<u32>,
        /// First picture of each stream it read.
        first: Mutex<Vec<u8>>,
        /// It answers a video with subtitles with an error.
        refuses_subtitles: bool,
    }

    impl FakeTv {
        fn set(&self, state: PlaybackState, position: Duration) {
            *self.state.lock().unwrap() = state;
            *self.position.lock().unwrap() = position;
        }

        fn loads(&self) -> usize {
            self.loads.lock().unwrap().len()
        }

        fn last_start(&self) -> Duration {
            self.loads
                .lock()
                .unwrap()
                .last()
                .unwrap()
                .vod
                .unwrap()
                .start
        }
    }

    impl RendererSession for FakeTv {
        fn info(&self) -> &RendererInfo {
            &self.info
        }

        fn load<'a>(&'a self, media: &'a MediaRequest) -> BoxFuture<'a, Result<()>> {
            Box::pin(async move {
                if self.refuses_subtitles && media.subtitle.is_some() {
                    return Err(CoreError::SoapFault {
                        action: "SetAVTransportURI".into(),
                        upnp_code: Some(714),
                        description: "Illegal MIME-type".into(),
                    });
                }
                let u = media.url.url();
                let addr = format!("{}:{}", u.host_str().unwrap(), u.port().unwrap());
                let mut s = tokio::net::TcpStream::connect(addr).await.unwrap();
                s.write_all(format!("GET {} HTTP/1.1\r\n\r\n", u.path()).as_bytes())
                    .await
                    .unwrap();
                let mut answer = Vec::new();
                s.read_to_end(&mut answer).await.unwrap();
                let body = answer.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4;
                self.first
                    .lock()
                    .unwrap()
                    .push(pictures(&answer[body..])[0]);
                self.loads.lock().unwrap().push(media.clone());
                self.set(PlaybackState::Playing, Duration::ZERO);
                Ok(())
            })
        }

        fn play(&self) -> BoxFuture<'_, Result<()>> {
            *self.state.lock().unwrap() = PlaybackState::Playing;
            Box::pin(async { Ok(()) })
        }

        fn pause(&self) -> BoxFuture<'_, Result<()>> {
            *self.state.lock().unwrap() = PlaybackState::Paused;
            Box::pin(async { Ok(()) })
        }

        fn stop(&self) -> BoxFuture<'_, Result<()>> {
            *self.state.lock().unwrap() = PlaybackState::Stopped;
            Box::pin(async { Ok(()) })
        }

        fn seek(&self, _position: Duration) -> BoxFuture<'_, Result<()>> {
            *self.seeks.lock().unwrap() += 1;
            Box::pin(async { Ok(()) })
        }

        fn status(&self) -> BoxFuture<'_, Result<RemoteStatus>> {
            let status = RemoteStatus {
                state: *self.state.lock().unwrap(),
                raw_state: String::new(),
                position: *self.position.lock().unwrap(),
                duration: None,
                track_uri: None,
            };
            Box::pin(async move { Ok(status) })
        }

        fn set_volume(&self, _volume: u8) -> BoxFuture<'_, Result<()>> {
            Box::pin(async { Ok(()) })
        }

        fn volume(&self) -> BoxFuture<'_, Result<u8>> {
            Box::pin(async { Ok(10) })
        }

        fn media_support<'a>(&'a self, _mime: &'a str) -> BoxFuture<'a, MediaSupport> {
            Box::pin(async { MediaSupport::Unknown })
        }
    }

    struct Rig {
        tv: Arc<FakeTv>,
        handle: Arc<SessionHandle>,
        status: Arc<watch::Sender<PlaybackStatus>>,
    }

    impl Rig {
        async fn casting() -> Self {
            Self::with_subtitles(None, false).await
        }

        async fn with_subtitles(srt: Option<&str>, refuses_subtitles: bool) -> Self {
            let cancel = CancellationToken::new();
            let server = MediaServer::new(cancel.clone(), true);
            let rt = tokio::runtime::Handle::current();
            let source = url::Url::parse("https://s.example/v/index.m3u8").unwrap();
            let found = crate::relay::probe(&Video, &source, &Default::default())
                .await
                .unwrap();
            let duration = found.playlist.total_duration().unwrap();
            let lo = Ipv4Addr::LOCALHOST;
            let url = server
                .share_live(
                    &rt,
                    source,
                    Arc::new(Video),
                    Some(Arc::new(found)),
                    Default::default(),
                    Duration::ZERO,
                    lo,
                    lo,
                )
                .await
                .unwrap();
            let tv = Arc::new(FakeTv {
                info: RendererInfo {
                    id: "tv".into(),
                    protocol: Protocol::Dlna,
                    name: "TV".into(),
                    manufacturer: String::new(),
                    model: String::new(),
                    address: lo,
                },
                state: Mutex::new(PlaybackState::Idle),
                position: Mutex::new(Duration::ZERO),
                loads: Mutex::default(),
                seeks: Mutex::default(),
                first: Mutex::default(),
                refuses_subtitles,
            });
            let subtitle = srt.map(|srt| {
                let s = crate::subtitles::Subtitles::parse(srt.as_bytes(), 0).unwrap();
                let url = url::Url::parse(&url).unwrap();
                server.attach_srt(&url, Arc::new(s)).unwrap()
            });
            let status = Arc::new(watch::Sender::new(PlaybackStatus::default()));
            let handle = spawn(
                &rt,
                tv.clone(),
                status.clone(),
                broadcast::channel(64).0,
                ActorConfig {
                    poll_interval: secs(2),
                    paused_poll_interval: secs(5),
                    attentive_poll_interval: secs(1),
                    observed: Arc::new(Notify::new()),
                    stall_threshold: secs(30),
                    media: Some(server),
                },
                cancel,
            );
            let rig = Self {
                tv,
                handle: Arc::new(handle),
                status,
            };
            let media = MediaRequest {
                url: crate::media::ValidatedMediaUrl::parse(&url).unwrap(),
                title: Some("Film".into()),
                byte_seekable: false,
                live: true,
                vod: Some(VodSpan {
                    duration,
                    start: Duration::ZERO,
                }),
                origin: Some("https://s.example/v/index.m3u8".into()),
                subtitle,
            };
            rig.send(Command::Load(Box::new(media))).await.unwrap();
            rig
        }

        async fn send(&self, cmd: Command) -> Result<Reply> {
            let (reply, answer) = oneshot::channel();
            let sent = self.handle.tx.send(Request { cmd, reply }).await;
            assert!(sent.is_ok(), "the actor runs");
            answer.await.unwrap()
        }

        fn now(&self) -> PlaybackStatus {
            self.status.borrow().clone()
        }
    }

    #[tokio::test]
    async fn a_relayed_film_shows_its_length_and_skips() {
        let rig = Rig::casting().await;
        assert_eq!(rig.now().duration, Some(secs(600)));
        assert_eq!(rig.now().state, PlaybackState::Playing);

        rig.send(Command::Seek(Duration::from_millis(123_400)))
            .await
            .unwrap();
        assert_eq!(rig.tv.loads(), 2, "a skip gives the TV a new stream");
        assert_eq!(*rig.tv.seeks.lock().unwrap(), 0);
        assert_eq!(rig.tv.first.lock().unwrap()[..], [0, 3]);
        let s = rig.now();
        assert_eq!(s.position, secs(123), "the key frame before 2:03.4");
        assert_eq!(s.duration, Some(secs(600)));
        assert_eq!(
            s.media_url.as_deref(),
            Some("https://s.example/v/index.m3u8")
        );

        // The TV counts from the beginning of the stream it got.
        rig.tv.set(PlaybackState::Playing, secs(7));
        rig.send(Command::Refresh).await.unwrap();
        assert_eq!(rig.now().position, secs(130));
    }

    const SRT: &str = "1\n00:02:05,000 --> 00:02:06,000\nHello\n";

    #[tokio::test]
    async fn subtitles_move_with_a_skip() {
        let rig = Rig::with_subtitles(Some(SRT), false).await;
        rig.send(Command::Seek(Duration::from_millis(123_400)))
            .await
            .unwrap();
        let given: Vec<_> = rig
            .tv
            .loads
            .lock()
            .unwrap()
            .iter()
            .map(|m| m.subtitle.clone().unwrap())
            .collect();
        assert!(given[0].ends_with("/subtitles.srt"), "{given:?}");
        assert!(given[1].ends_with("/subtitles-123400.srt"), "{given:?}");
        // The stream begins at the key frame at 2:03, so the line is two seconds in.
        let u = url::Url::parse(&given[1]).unwrap();
        let addr = format!("{}:{}", u.host_str().unwrap(), u.port().unwrap());
        let mut s = tokio::net::TcpStream::connect(addr).await.unwrap();
        s.write_all(format!("GET {} HTTP/1.1\r\n\r\n", u.path()).as_bytes())
            .await
            .unwrap();
        let mut answer = String::new();
        s.read_to_string(&mut answer).await.unwrap();
        assert!(answer.contains("Content-Type: text/srt"), "{answer}");
        assert!(answer.contains("00:00:02,000 --> 00:00:03,000"), "{answer}");
    }

    #[tokio::test]
    async fn a_tv_that_refuses_subtitles_gets_the_video_without() {
        let rig = Rig::with_subtitles(Some(SRT), true).await;
        assert_eq!(rig.tv.loads(), 1);
        rig.send(Command::Seek(secs(60))).await.unwrap();
        assert_eq!(rig.tv.loads(), 2);
        assert!(rig.tv.loads.lock().unwrap()[1].subtitle.is_none());
        assert_eq!(rig.now().state, PlaybackState::Playing);
    }

    #[tokio::test]
    async fn quick_taps_become_one_skip() {
        let rig = Rig::casting().await;
        let (a, b, c) = tokio::join!(
            rig.send(Command::Seek(secs(10))),
            rig.send(Command::Seek(secs(20))),
            rig.send(Command::Seek(secs(30))),
        );
        assert!(a.is_ok() && b.is_ok() && c.is_ok());
        assert_eq!(rig.tv.loads(), 2);
        assert_eq!(rig.tv.last_start(), secs(30));
    }

    #[tokio::test]
    async fn a_skip_while_paused_waits_for_play() {
        let rig = Rig::casting().await;
        rig.send(Command::Pause).await.unwrap();
        rig.send(Command::Seek(secs(300))).await.unwrap();
        assert_eq!(rig.tv.loads(), 1);
        assert_eq!(rig.now().state, PlaybackState::Paused);
        assert_eq!(rig.now().position, secs(300));
        rig.send(Command::Refresh).await.unwrap();
        assert_eq!(rig.now().position, secs(300));
        rig.send(Command::Play).await.unwrap();
        assert_eq!(rig.tv.loads(), 2);
        assert_eq!(rig.tv.last_start(), secs(300));
        assert_eq!(rig.now().state, PlaybackState::Playing);
        // And once it plays, Play is just Play.
        rig.send(Command::Pause).await.unwrap();
        rig.send(Command::Play).await.unwrap();
        assert_eq!(rig.tv.loads(), 2);
    }

    #[tokio::test]
    async fn a_command_that_follows_a_skip_is_not_lost() {
        let rig = Rig::casting().await;
        let (a, b) = tokio::join!(
            rig.send(Command::Seek(secs(60))),
            rig.send(Command::SetVolume(20)),
        );
        assert!(a.is_ok() && b.is_ok());
        assert_eq!(rig.tv.last_start(), secs(60));
    }

    /// A TV that plays a file and takes its time.
    #[derive(Default)]
    struct SlowTv {
        info: Option<RendererInfo>,
        now: Mutex<Now>,
    }

    struct Now {
        state: PlaybackState,
        position: Duration,
        volume: u8,
        /// Loading, and refusing commands, until then.
        busy: Option<Instant>,
        refuses_pause: bool,
        /// It does what it is told only this much later.
        slow: Duration,
        gone: bool,
        seeks: Vec<Duration>,
    }

    impl Default for Now {
        fn default() -> Self {
            Self {
                state: PlaybackState::Playing,
                position: secs(100),
                volume: 10,
                busy: None,
                refuses_pause: false,
                slow: Duration::ZERO,
                gone: false,
                seeks: Vec::new(),
            }
        }
    }

    fn not_now() -> CoreError {
        CoreError::SoapFault {
            action: "x".into(),
            upnp_code: Some(701),
            description: "Transition not available".into(),
        }
    }

    impl SlowTv {
        fn is_busy(&self) -> bool {
            let now = self.now.lock().unwrap();
            now.busy.is_some_and(|t| Instant::now() < t)
        }

        fn change<T>(&self, f: impl FnOnce(&mut Now) -> T) -> T {
            f(&mut self.now.lock().unwrap())
        }
    }

    impl RendererSession for SlowTv {
        fn info(&self) -> &RendererInfo {
            self.info.as_ref().unwrap()
        }
        fn load<'a>(&'a self, _media: &'a MediaRequest) -> BoxFuture<'a, Result<()>> {
            Box::pin(async { Ok(()) })
        }
        fn play(&self) -> BoxFuture<'_, Result<()>> {
            self.change(|n| n.state = PlaybackState::Playing);
            Box::pin(async { Ok(()) })
        }
        fn pause(&self) -> BoxFuture<'_, Result<()>> {
            Box::pin(async {
                if self.is_busy() {
                    return Err(not_now());
                }
                let slow = self.change(|n| n.slow);
                tokio::time::sleep(slow).await;
                if self.change(|n| n.refuses_pause) {
                    return Err(CoreError::protocol("no"));
                }
                self.change(|n| n.state = PlaybackState::Paused);
                Ok(())
            })
        }
        fn stop(&self) -> BoxFuture<'_, Result<()>> {
            self.change(|n| n.state = PlaybackState::Stopped);
            Box::pin(async { Ok(()) })
        }
        fn seek(&self, to: Duration) -> BoxFuture<'_, Result<()>> {
            Box::pin(async move {
                if self.is_busy() {
                    return Err(CoreError::InvalidState {
                        detail: "loading".into(),
                    });
                }
                self.change(|n| {
                    n.seeks.push(to);
                    n.position = to;
                    n.busy = Some(Instant::now() + Duration::from_millis(400));
                });
                Ok(())
            })
        }
        fn status(&self) -> BoxFuture<'_, Result<RemoteStatus>> {
            let busy = self.is_busy();
            let answer = self.change(|n| {
                if n.gone {
                    return Err(CoreError::protocol("gone"));
                }
                Ok(RemoteStatus {
                    state: if busy {
                        PlaybackState::Loading
                    } else {
                        n.state
                    },
                    raw_state: String::new(),
                    position: n.position,
                    duration: Some(secs(600)),
                    track_uri: None,
                })
            });
            Box::pin(async move { answer })
        }
        fn set_volume(&self, _volume: u8) -> BoxFuture<'_, Result<()>> {
            Box::pin(async { Ok(()) })
        }
        fn volume(&self) -> BoxFuture<'_, Result<u8>> {
            let v = self.change(|n| n.volume);
            Box::pin(async move { Ok(v) })
        }
        fn media_support<'a>(&'a self, _mime: &'a str) -> BoxFuture<'a, MediaSupport> {
            Box::pin(async { MediaSupport::Unknown })
        }
    }

    struct FileRig {
        tv: Arc<SlowTv>,
        handle: Arc<SessionHandle>,
        status: Arc<watch::Sender<PlaybackStatus>>,
        _events: broadcast::Receiver<EngineEvent>,
    }

    impl FileRig {
        async fn casting() -> Self {
            let tv = Arc::new(SlowTv {
                info: Some(RendererInfo {
                    id: "tv".into(),
                    protocol: Protocol::Dlna,
                    name: "TV".into(),
                    manufacturer: String::new(),
                    model: String::new(),
                    address: Ipv4Addr::LOCALHOST,
                }),
                ..SlowTv::default()
            });
            let status = Arc::new(watch::Sender::new(PlaybackStatus::default()));
            let (events, _events) = broadcast::channel(256);
            let handle = spawn(
                &tokio::runtime::Handle::current(),
                tv.clone(),
                status.clone(),
                events,
                ActorConfig {
                    poll_interval: Duration::from_millis(100),
                    paused_poll_interval: Duration::from_millis(100),
                    attentive_poll_interval: Duration::from_millis(100),
                    observed: Arc::new(Notify::new()),
                    stall_threshold: secs(30),
                    media: None,
                },
                CancellationToken::new(),
            );
            let rig = Self {
                tv,
                handle: Arc::new(handle),
                status,
                _events,
            };
            let url = crate::media::ValidatedMediaUrl::parse("http://192.168.1.2/a.mp4").unwrap();
            rig.send(Command::Load(Box::new(MediaRequest {
                url,
                title: None,
                byte_seekable: true,
                live: false,
                vod: None,
                origin: None,
                subtitle: None,
            })))
            .await
            .unwrap();
            rig
        }

        async fn send(&self, cmd: Command) -> Result<Reply> {
            let (reply, answer) = oneshot::channel();
            assert!(self.handle.tx.send(Request { cmd, reply }).await.is_ok());
            answer.await.unwrap()
        }

        fn now(&self) -> PlaybackStatus {
            self.status.borrow().clone()
        }

        async fn until(&self, what: impl Fn(&PlaybackStatus) -> bool) {
            let mut rx = self.status.subscribe();
            tokio::time::timeout(secs(8), rx.wait_for(|s| what(s)))
                .await
                .expect("in time")
                .unwrap();
        }
    }

    #[tokio::test]
    async fn a_pause_shows_before_the_tv_answers_and_is_taken_back_if_it_refuses() {
        let rig = FileRig::casting().await;
        rig.tv.change(|n| {
            n.slow = Duration::from_millis(400);
            n.refuses_pause = true;
        });
        let t = Instant::now();
        let (r, ()) = tokio::join!(rig.send(Command::Pause), async {
            rig.until(|s| s.state == PlaybackState::Paused).await;
            assert!(
                t.elapsed() < Duration::from_millis(200),
                "{:?}",
                t.elapsed()
            );
        });
        assert!(r.is_err());
        assert_eq!(rig.now().state, PlaybackState::Playing);
    }

    #[tokio::test]
    async fn a_tv_that_says_yes_and_does_nothing_is_shown_as_it_is() {
        let rig = FileRig::casting().await;
        rig.send(Command::Pause).await.unwrap();
        rig.tv.change(|n| n.state = PlaybackState::Playing);
        assert_eq!(rig.now().state, PlaybackState::Paused);
        rig.until(|s| s.state == PlaybackState::Playing).await;
    }

    #[tokio::test]
    async fn skips_wait_for_a_busy_tv_and_only_the_newest_is_made() {
        let rig = FileRig::casting().await;
        rig.send(Command::Seek(secs(110))).await.unwrap();
        let (a, b, c) = tokio::join!(
            rig.send(Command::Seek(secs(120))),
            rig.send(Command::Seek(secs(130))),
            rig.send(Command::Seek(secs(140))),
        );
        assert!(a.is_ok() && b.is_ok() && c.is_ok());
        assert_eq!(rig.tv.change(|n| n.seeks.clone()), [secs(110), secs(140)]);
        assert_eq!(rig.now().position, secs(140));
        // A pause right after a skip waits as well.
        rig.send(Command::Pause).await.unwrap();
        assert_eq!(rig.tv.change(|n| n.state), PlaybackState::Paused);
    }

    #[tokio::test]
    async fn the_place_before_a_skip_is_not_shown_again() {
        let rig = FileRig::casting().await;
        rig.send(Command::Seek(secs(300))).await.unwrap();
        // The TV still tells the old place for a moment.
        rig.tv.change(|n| {
            n.position = secs(101);
            n.busy = None;
        });
        tokio::time::sleep(Duration::from_millis(400)).await;
        assert_eq!(rig.now().position, secs(300));
        rig.tv.change(|n| n.position = secs(298));
        rig.until(|s| s.position == secs(298)).await;
    }

    #[tokio::test]
    async fn a_tv_that_was_away_is_found_again_without_a_command() {
        let rig = FileRig::casting().await;
        rig.tv.change(|n| n.gone = true);
        rig.until(|s| s.last_error.is_some()).await;
        assert_eq!(rig.now().state, PlaybackState::Unknown);
        rig.tv.change(|n| n.gone = false);
        rig.until(|s| s.state == PlaybackState::Playing).await;
        assert!(rig.now().last_error.is_none());
    }
}
