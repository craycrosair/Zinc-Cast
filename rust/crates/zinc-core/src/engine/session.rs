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
use super::vod::Vod;
use crate::cast::{
    MediaRequest, MediaSupport, PlaybackState, RemoteEvent, RemoteStatus, RendererInfo,
    RendererSession, VodSpan,
};
use crate::error::{CoreError, Result};
use std::collections::VecDeque;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, mpsc, oneshot, watch, Notify};
use tokio_util::sync::CancellationToken;

const MAX_POLL_FAILURES: u32 = 3;
/// A live relay counts as playing if it delivered data to the TV this recently. The relay
/// writes a segment every few seconds (target durations are typically 2–10 s).
const LIVE_ACTIVE_WINDOW: Duration = Duration::from_secs(15);
/// While loading, the first picture is what the person waits for.
const LOADING_POLL: Duration = Duration::from_secs(1);
/// Shortest pause between two polls asked for by renderer events, however many arrive.
const EVENT_POLL_GAP: Duration = Duration::from_millis(250);
/// Volume is asked for this often at most, and only while the renderer doesn't report it itself.
const VOLUME_POLL: Duration = Duration::from_secs(5);

/// A skip in a relayed video loads it anew, so three quick taps should be one skip: this long
/// after each one, another may replace it.
const SKIP_SETTLE: Duration = Duration::from_millis(400);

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
        live: false,
        vod: None,
        last_poll: None,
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
    /// The loaded media is this device's live relay.
    live: bool,
    /// ... and it carries a finished video.
    vod: Option<Vod>,
    last_poll: Option<Instant>,
    /// The renderer reported a change that a poll has not confirmed yet.
    event_poll_due: bool,
    volume: Level,
}

/// What is known about the renderer's own volume.
#[derive(Default)]
struct Level {
    percent: Option<u8>,
    muted: Option<bool>,
    /// The renderer reports changes by itself: no polling.
    evented: bool,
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
        // Requests read ahead while a skip settled.
        let mut waiting = VecDeque::new();
        loop {
            let next_poll = self.next_poll();
            tokio::select! {
                biased;
                () = self.cancel.cancelled() => break,
                msg = next_request(&mut waiting, &mut rx) => match msg {
                    Some(req) => {
                        let req = self.settle(req, &mut waiting, &mut rx).await;
                        self.handle(req).await;
                    }
                    None => break,
                },
                ev = next_event(&mut remote) => match ev {
                    Some(ev) => self.on_event(ev).await,
                    None => {
                        remote = None;
                        self.volume.evented = false;
                    }
                },
                // Wakes a poll that was suspended because nobody was listening.
                () = observed.notified() => {},
                () = tokio::time::sleep(next_poll.unwrap_or_default()), if next_poll.is_some() => {
                    self.scheduled_poll().await;
                }
            }
        }
        log::debug!("[session] actor for {} stopped", self.session.info().id);
    }

    /// Time until the next poll, or `None` while there is nothing to poll for: nothing is
    /// playing, nobody listens to the engine's events, or the renderer stopped answering.
    fn next_poll(&self) -> Option<Duration> {
        if self.events.receiver_count() == 0 || self.poll_failures >= MAX_POLL_FAILURES {
            return None;
        }
        let interval = match self.current().state {
            _ if self.event_poll_due => EVENT_POLL_GAP,
            PlaybackState::Loading => self.cfg.poll_interval.min(LOADING_POLL),
            PlaybackState::Playing => self.cfg.poll_interval,
            PlaybackState::Paused => self.cfg.paused_poll_interval,
            _ => return None,
        };
        let since = self.last_poll.map_or(Duration::MAX, |t| t.elapsed());
        Some(interval.saturating_sub(since))
    }

    async fn scheduled_poll(&mut self) {
        // A request that arrives meanwhile waits for this poll, as it always has.
        if self.poll().await.is_ok() {
            self.poll_volume().await;
        }
    }

    async fn on_event(&mut self, ev: RemoteEvent) {
        match ev {
            // Something else may be using the TV: only our own media's state matters here.
            RemoteEvent::Transport { raw_state } => {
                let s = self.current();
                self.event_poll_due = s.media_url.is_some() && s.raw_transport_state != raw_state;
            }
            RemoteEvent::Volume {
                device_volume,
                muted,
            } => {
                let percent = match device_volume {
                    Some(v) => Some(self.session.volume_percent(v).await),
                    None => self.volume.percent,
                };
                self.set_level(percent, muted.or(self.volume.muted));
            }
            RemoteEvent::Coverage {
                volume: true,
                active,
            } => self.volume.evented = active,
            // Polling goes on either way: transport events carry no position.
            RemoteEvent::Coverage { volume: false, .. } => {}
        }
    }

    /// Asks for volume and mute if the renderer doesn't report them, each until it has failed
    /// [`MAX_POLL_FAILURES`] times in a row.
    async fn poll_volume(&mut self) {
        let due = self
            .volume
            .last_poll
            .is_none_or(|t| t.elapsed() >= VOLUME_POLL);
        // Once even with events: a renderer need not send its state when a subscription starts.
        if !due || (self.volume.evented && self.volume.last_poll.is_some()) {
            return;
        }
        self.volume.last_poll = Some(Instant::now());
        let (mut percent, mut muted) = (self.volume.percent, self.volume.muted);
        if self.volume.percent_failures < MAX_POLL_FAILURES {
            if let Ok(v) = self.session.volume().await {
                percent = Some(v);
                self.volume.percent_failures = 0;
            } else {
                self.volume.percent_failures += 1;
            }
        }
        if self.volume.mute_failures < MAX_POLL_FAILURES {
            if let Ok(m) = self.session.mute().await {
                muted = Some(m);
                self.volume.mute_failures = 0;
            } else {
                self.volume.mute_failures += 1;
            }
        }
        self.set_level(percent, muted);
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
            Command::Seek(pos) if self.vod.is_some() => self.skip_to(pos).await,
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
        let r = match op {
            Operation::Play => self.session.play().await,
            Operation::Pause => self.session.pause().await,
            _ => self.session.stop().await,
        };
        if r.is_ok() {
            if op == Operation::Stop {
                self.vod = None;
            } else if let Some(vod) = &mut self.vod {
                vod.paused = op == Operation::Pause;
            }
        }
        self.poll_failures = 0;
        // The renderer is the source of truth: re-query instead of assuming the new state.
        let _ = self.poll().await;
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

    async fn poll(&mut self) -> Result<PlaybackStatus> {
        self.event_poll_due = false;
        let answer = self.session.status().await;
        self.last_poll = Some(Instant::now());
        match answer {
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
    use crate::cast::{BoxFuture, Protocol};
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
}
