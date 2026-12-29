//! How long the remote takes, measured against a scripted TV that behaves like an LG: it needs a
//! moment for every answer and longer for every change, and refuses to skip while it is busy.
//! The numbers depend on the machine, so this is run by hand:
//! `cargo test -p zinc-core --release --test latency -- --ignored --nocapture --test-threads 1`

mod common;

use common::*;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use zinc_core::{Engine, EventSubscription, PlaybackState};

const fn ms(n: u64) -> Duration {
    Duration::from_millis(n)
}

/// The way to the TV and back, and its thinking time.
const ANSWER: Duration = ms(25);
const PAUSING: Duration = ms(300);
const SEEKING: Duration = ms(800);
const STARTING: Duration = ms(900);

#[derive(Clone, Copy, PartialEq)]
enum Events {
    /// Changes are reported at once.
    Sent,
    /// Subscriptions are granted, but nothing is ever sent.
    Promised,
    None,
}

struct Lg {
    /// Transport state, and the one before it until `since`.
    state: &'static str,
    before: &'static str,
    since: Instant,
    position: Duration,
    volume: u8,
    seeks: Vec<Duration>,
    refused: usize,
    callbacks: Vec<(String, String, String)>,
    requests: usize,
}

impl Lg {
    fn now(&self) -> &'static str {
        if Instant::now() < self.since {
            self.before
        } else {
            self.state
        }
    }

    fn go(&mut self, before: &'static str, state: &'static str, after: Duration) {
        self.position = self.place();
        self.before = before;
        self.state = state;
        self.since = Instant::now() + after;
    }

    fn place(&self) -> Duration {
        match self.state {
            "PLAYING" => self.position + Instant::now().saturating_duration_since(self.since),
            _ => self.position,
        }
    }
}

struct Tv {
    http: HttpServer,
    lg: Arc<Mutex<Lg>>,
}

fn hms(d: Duration) -> String {
    let s = d.as_secs();
    format!("{:02}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60)
}

fn from_hms(s: &str) -> Duration {
    let secs = s
        .split(':')
        .fold(0.0, |a, p| a * 60.0 + p.parse::<f64>().unwrap());
    Duration::from_secs_f64(secs)
}

fn between<'a>(s: &'a str, a: &str, b: &str) -> &'a str {
    s.split_once(a)
        .and_then(|(_, r)| r.split_once(b))
        .map_or("", |(v, _)| v)
}

impl Tv {
    async fn start(events: Events) -> Self {
        let lg = Arc::new(Mutex::new(Lg {
            state: "STOPPED",
            before: "STOPPED",
            since: Instant::now(),
            position: Duration::ZERO,
            volume: 31,
            seeks: vec![],
            refused: 0,
            callbacks: vec![],
            requests: 0,
        }));
        let l = lg.clone();
        let rt = tokio::runtime::Handle::current();
        let http = HttpServer::start("127.0.0.1", move |req| {
            let mut tv = l.lock().unwrap();
            tv.requests += 1;
            if req.path == "/desc.xml" {
                return ok_xml(description(UDN, "/avt"));
            }
            if req.method == "SUBSCRIBE" {
                if events == Events::None {
                    return Resp::Full(501, vec![], vec![]);
                }
                let sid = format!("uuid:{}", req.path.trim_matches('/'));
                if let Some(cb) = req.headers.get("callback") {
                    let url = cb.trim_matches(['<', '>']);
                    let (addr, path) = url["http://".len()..].split_once('/').unwrap();
                    tv.callbacks
                        .push((req.path.clone(), addr.to_string(), format!("/{path}")));
                }
                let headers = vec![("SID".into(), sid), ("TIMEOUT".into(), "Second-300".into())];
                return Resp::Full(200, headers, vec![]);
            }
            let action = req.soap_action();
            let inner = match action.as_str() {
                "SetAVTransportURI" => {
                    tv.position = Duration::ZERO;
                    tv.go("STOPPED", "STOPPED", ms(0));
                    String::new()
                }
                "Play" if tv.state == "STOPPED" => {
                    tv.go("LG_TRANSITIONING", "PLAYING", STARTING);
                    String::new()
                }
                "Play" => {
                    tv.go("PAUSED_PLAYBACK", "PLAYING", PAUSING);
                    String::new()
                }
                "Pause" => {
                    tv.go("PLAYING", "PAUSED_PLAYBACK", PAUSING);
                    String::new()
                }
                "Seek" if tv.now() == "LG_TRANSITIONING" => {
                    tv.refused += 1;
                    return soap_fault(701, "Transition not available");
                }
                "Seek" => {
                    let to = from_hms(between(&req.body, "<Target>", "</Target>"));
                    let state = tv.state;
                    tv.go("LG_TRANSITIONING", state, SEEKING);
                    tv.position = to;
                    tv.seeks.push(to);
                    String::new()
                }
                "GetTransportInfo" => format!(
                    "<CurrentTransportState>{}</CurrentTransportState>",
                    tv.now()
                ),
                "GetPositionInfo" => format!(
                    "<TrackDuration>00:20:00</TrackDuration><RelTime>{}</RelTime>",
                    hms(tv.place())
                ),
                "GetVolume" => format!("<CurrentVolume>{}</CurrentVolume>", tv.volume),
                "SetVolume" => {
                    tv.volume = between(&req.body, "<DesiredVolume>", "</").parse().unwrap();
                    String::new()
                }
                "GetMute" => "<CurrentMute>0</CurrentMute>".into(),
                "GetProtocolInfo" => "<Source></Source><Sink>http-get:*:video/mp4:*</Sink>".into(),
                _ => return Resp::Full(404, vec![], vec![]),
            };
            if events == Events::Sent
                && matches!(action.as_str(), "Play" | "Pause" | "Seek" | "SetVolume")
            {
                let (l, wait) = (
                    l.clone(),
                    tv.since.saturating_duration_since(Instant::now()),
                );
                rt.spawn(async move {
                    tell(&l).await;
                    tokio::time::sleep(wait + ms(5)).await;
                    tell(&l).await;
                });
            }
            Resp::Delayed(ANSWER, Box::new(ok_xml(soap(&action, &inner))))
        })
        .await;
        Self { http, lg }
    }

    /// Somebody uses the TV's own remote.
    async fn by_hand(&self, events: Events, change: impl FnOnce(&mut Lg)) {
        change(&mut self.lg.lock().unwrap());
        if events == Events::Sent {
            tell(&self.lg).await;
        }
    }
}

static SEQ: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

/// Sends the TV's state to everybody who subscribed.
async fn tell(lg: &Arc<Mutex<Lg>>) {
    let (calls, state, volume) = {
        let l = lg.lock().unwrap();
        (l.callbacks.clone(), l.now(), l.volume)
    };
    for (service, addr, path) in calls {
        let vars = if service == "/evt" {
            format!("&lt;TransportState val=\"{state}\"/&gt;")
        } else {
            format!("&lt;Volume channel=\"Master\" val=\"{volume}\"/&gt;")
        };
        let body = format!("<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\"><e:property><LastChange>&lt;Event&gt;&lt;InstanceID val=\"0\"&gt;{vars}&lt;/InstanceID&gt;&lt;/Event&gt;</LastChange></e:property></e:propertyset>");
        let seq = SEQ.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        let req = format!("NOTIFY {path} HTTP/1.1\r\nHost: x\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: uuid:{}\r\nSEQ: {seq}\r\nContent-Length: {}\r\n\r\n{body}", service.trim_matches('/'), body.len());
        let Ok(mut s) = TcpStream::connect(&addr).await else {
            continue;
        };
        let _ = s.write_all(req.as_bytes()).await;
        let _ = s.read_to_end(&mut Vec::new()).await;
    }
}

struct Rig {
    tv: Tv,
    engine: Engine,
    events: EventSubscription,
    level: Arc<Mutex<Option<u8>>>,
}

async fn casting(events: Events) -> Rig {
    let tv = Tv::start(events).await;
    let mut cfg = zinc_core::EngineConfig::default();
    cfg.dlna.policy = zinc_core::net::EndpointPolicy {
        allow_loopback: true,
    };
    let engine = Engine::new(cfg).unwrap();
    let info = engine.add_renderer(tv.http.url("/desc.xml")).await.unwrap();
    let sub = engine.subscribe();
    engine.select_renderer(info.id).await.unwrap();
    engine
        .cast("http://192.168.1.42/a.mp4".into(), None)
        .await
        .unwrap();
    Rig {
        tv,
        engine,
        events: sub,
        level: Arc::default(),
    }
}

impl Rig {
    /// Time until the app is told of a status that satisfies `want`.
    async fn shows(&self, what: &str, want: impl Fn(PlaybackState, Duration) -> bool) -> Duration {
        let t = Instant::now();
        let until = async {
            loop {
                let s = self.engine.playback_status();
                if want(s.state, s.position) {
                    return;
                }
                tokio::select! {
                    e = self.events.next() => self.note(e),
                    () = tokio::time::sleep(ms(2)) => {}
                }
            }
        };
        assert!(
            tokio::time::timeout(ms(12_000), until).await.is_ok(),
            "{what}: {:?}",
            self.engine.playback_status()
        );
        t.elapsed()
    }

    /// Until the TV itself plays from `goal` on.
    async fn plays_at(&self, goal: Duration) {
        while {
            let l = self.tv.lg.lock().unwrap();
            l.seeks.last() != Some(&goal) || l.now() != "PLAYING"
        } {
            tokio::time::sleep(ms(5)).await;
        }
    }

    fn note(&self, e: Option<zinc_core::EngineEvent>) {
        if let Some(zinc_core::EngineEvent::VolumeChanged { volume, .. }) = e {
            *self.level.lock().unwrap() = volume;
        }
    }

    async fn volume_is(&self, v: u8) -> Option<Duration> {
        let t = Instant::now();
        while *self.level.lock().unwrap() != Some(v) {
            if t.elapsed() > ms(6_500) {
                return None;
            }
            if let Ok(e) = tokio::time::timeout(ms(100), self.events.next()).await {
                self.note(e);
            }
        }
        Some(t.elapsed())
    }
}

/// Not in step with the polls: they would make a change look faster or slower than it is.
async fn a_while(i: u64) {
    tokio::time::sleep(ms(700 + i * 430)).await;
}

fn line(what: &str, mut all: Vec<Duration>) {
    all.sort();
    let m = |d: Duration| d.as_millis();
    println!(
        "| {what} | {} | {} |",
        m(all[all.len() / 2]),
        m(*all.last().unwrap())
    );
}

const ROUNDS: u64 = 4;

async fn remote(events: Events, name: &str) {
    let rig = casting(events).await;
    let t = rig
        .shows("playing", |s, _| s == PlaybackState::Playing)
        .await;
    line(
        &format!("{name}: cast accepted, until shown as playing"),
        vec![t],
    );
    let (mut pause, mut play, mut hand, mut level) = (vec![], vec![], vec![], vec![]);
    for i in 0..ROUNDS {
        a_while(i).await;
        let (_, t) = tokio::join!(
            rig.engine.pause(),
            rig.shows("paused", |s, _| s == PlaybackState::Paused)
        );
        pause.push(t);
        a_while(i).await;
        let (_, t) = tokio::join!(
            rig.engine.play(),
            rig.shows("on", |s, _| s == PlaybackState::Playing)
        );
        play.push(t);
        a_while(i).await;
        rig.tv
            .by_hand(events, |l| {
                l.go("PAUSED_PLAYBACK", "PAUSED_PLAYBACK", ms(0))
            })
            .await;
        hand.push(
            rig.shows("paused by hand", |s, _| s == PlaybackState::Paused)
                .await,
        );
        a_while(i).await;
        rig.tv
            .by_hand(events, |l| l.go("PLAYING", "PLAYING", ms(0)))
            .await;
        hand.push(
            rig.shows("on by hand", |s, _| s == PlaybackState::Playing)
                .await,
        );
        a_while(i).await;
        let v = 40 + i as u8;
        rig.tv.by_hand(events, |l| l.volume = v).await;
        level.push(rig.volume_is(v).await.unwrap_or(ms(99_999)));
    }
    line(&format!("{name}: pause tapped, until shown"), pause);
    line(&format!("{name}: play tapped, until shown"), play);
    line(
        &format!("{name}: paused or played with the TV's remote, until shown"),
        hand,
    );
    line(
        &format!("{name}: volume changed with the TV's remote, until shown"),
        level,
    );
    let before = rig.tv.lg.lock().unwrap().requests;
    tokio::time::sleep(ms(4_000)).await;
    println!(
        "| {name}: requests to the TV in a quiet minute | {} | |",
        (rig.tv.lg.lock().unwrap().requests - before) * 15
    );
    rig.engine.shutdown();
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn a_tv_that_sends_events() {
    remote(Events::Sent, "events").await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn a_tv_that_promises_events() {
    remote(Events::Promised, "promised events").await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn a_tv_without_events() {
    remote(Events::None, "no events").await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn skipping() {
    let rig = casting(Events::None).await;
    rig.shows("playing", |s, _| s == PlaybackState::Playing)
        .await;
    let (mut one, mut five, mut lost) = (vec![], vec![], 0);
    for i in 0..ROUNDS {
        a_while(i).await;
        let to = Duration::from_secs(100 + i * 60);
        let (r, t) = tokio::join!(
            rig.engine.seek(to),
            rig.shows("skipped", |s, p| s == PlaybackState::Playing
                && p >= to
                && p < to + ms(9_000))
        );
        r.unwrap();
        one.push(t);
        a_while(i).await;
        // Five taps, a fifth of a second apart.
        let start = Instant::now();
        let from = to + Duration::from_secs(20);
        let taps = (1..=5).map(|n| {
            let engine = &rig.engine;
            async move {
                tokio::time::sleep(ms(200) * (n - 1)).await;
                engine.seek(from + Duration::from_secs(10) * n).await
            }
        });
        let mut results = vec![];
        let mut set = futures_lite_join(taps.collect(), &mut results);
        set.as_mut().await;
        drop(set);
        lost += results.iter().filter(|r| r.is_err()).count();
        let goal = from + Duration::from_secs(50);
        let ok = tokio::time::timeout(ms(6_000), rig.plays_at(goal))
            .await
            .is_ok();
        five.push(if ok {
            start.elapsed() - ms(800)
        } else {
            ms(99_999)
        });
    }
    line("one skip in a phone file, until it plays there", one);
    line("five quick taps, last tap until it plays there", five);
    let l = rig.tv.lg.lock().unwrap();
    println!("| five quick taps: skips with an error message, of 20 | {lost} | |");
    println!(
        "| skips the TV had to do for 4 single ones and 20 taps | {} | |",
        l.seeks.len()
    );
}

/// Awaits all of `fs` at the same time.
fn futures_lite_join<'a, F: std::future::Future + 'a>(
    fs: Vec<F>,
    out: &'a mut Vec<F::Output>,
) -> std::pin::Pin<Box<dyn std::future::Future<Output = ()> + 'a>> {
    let mut fs: Vec<_> = fs.into_iter().map(|f| Some(Box::pin(f))).collect();
    Box::pin(std::future::poll_fn(move |cx| {
        for f in &mut fs {
            if let Some(p) = f {
                if let std::task::Poll::Ready(r) = p.as_mut().poll(cx) {
                    out.push(r);
                    *f = None;
                }
            }
        }
        if fs.iter().all(Option::is_none) {
            std::task::Poll::Ready(())
        } else {
            std::task::Poll::Pending
        }
    }))
}
