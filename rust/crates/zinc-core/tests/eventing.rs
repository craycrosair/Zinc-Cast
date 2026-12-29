//! GENA eventing, adaptive polling and capability downgrade against a scripted renderer on
//! loopback. No real TV is involved.

mod common;

use common::*;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use zinc_core::dlna::gena::GenaConfig;
use zinc_core::engine::CastOptions;
use zinc_core::subtitles::Subtitles;
use zinc_core::{CoreError, Engine, EngineEvent, EventSubscription, PlaybackState};

struct Tv {
    http: HttpServer,
    state: Arc<Mutex<String>>,
    /// `SUBSCRIBE` answers with this status; 200 grants a subscription.
    subscribe_status: Arc<AtomicU32>,
    /// Refuses renewals once with 412.
    forget: Arc<AtomicBool>,
    grants: Arc<AtomicUsize>,
    /// UPnP error for GetMute/SetMute, 0 = works.
    mute_fault: Arc<AtomicU32>,
}

impl Tv {
    async fn start() -> Self {
        Self::made_by("Zinc Test").await
    }

    async fn made_by(maker: &'static str) -> Self {
        let state = Arc::new(Mutex::new("STOPPED".to_string()));
        let subscribe_status = Arc::new(AtomicU32::new(200));
        let forget = Arc::new(AtomicBool::new(false));
        let grants = Arc::new(AtomicUsize::new(0));
        let mute_fault = Arc::new(AtomicU32::new(0));
        let (s, sub, f, g, m) = (
            state.clone(),
            subscribe_status.clone(),
            forget.clone(),
            grants.clone(),
            mute_fault.clone(),
        );
        let http = HttpServer::start("127.0.0.1", move |req| {
            match req.method.as_str() {
                "GET" if req.path == "/desc.xml" => {
                    return ok_xml(description(UDN, "/avt").replace("Zinc Test", maker))
                }
                "SUBSCRIBE" => {
                    let status = u16::try_from(sub.load(Ordering::SeqCst)).unwrap();
                    let renewal = req.headers.contains_key("sid");
                    if status != 200 {
                        return Resp::Full(status, vec![], vec![]);
                    }
                    if renewal && f.swap(false, Ordering::SeqCst) {
                        return Resp::Full(412, vec![], vec![]);
                    }
                    let sid = req.headers.get("sid").cloned().unwrap_or_else(|| {
                        format!(
                            "uuid:{}-{}",
                            req.path.trim_matches('/'),
                            g.fetch_add(1, Ordering::SeqCst)
                        )
                    });
                    return Resp::Full(
                        200,
                        vec![("SID".into(), sid), ("TIMEOUT".into(), "Second-300".into())],
                        vec![],
                    );
                }
                "UNSUBSCRIBE" => return Resp::Full(200, vec![], vec![]),
                _ => {}
            }
            let action = req.soap_action();
            let mute = m.load(Ordering::SeqCst);
            let mut st = s.lock().unwrap();
            let inner = match action.as_str() {
                "SetAVTransportURI" => String::new(),
                "Play" => {
                    *st = "PLAYING".into();
                    String::new()
                }
                "Pause" => {
                    *st = "PAUSED_PLAYBACK".into();
                    String::new()
                }
                "Stop" => {
                    *st = "STOPPED".into();
                    String::new()
                }
                "GetTransportInfo" => {
                    format!("<CurrentTransportState>{st}</CurrentTransportState>")
                }
                "GetPositionInfo" => {
                    "<TrackDuration>00:10:00</TrackDuration><RelTime>00:00:42</RelTime>".into()
                }
                "GetVolume" => "<CurrentVolume>37</CurrentVolume>".into(),
                "SetVolume" => String::new(),
                "GetMute" | "SetMute" if mute != 0 => return soap_fault(mute, "Invalid Action"),
                "GetMute" => "<CurrentMute>0</CurrentMute>".into(),
                "SetMute" | "X_SetSubtitle" => String::new(),
                "GetProtocolInfo" => "<Source></Source><Sink>http-get:*:video/mp4:*</Sink>".into(),
                _ => return Resp::Full(404, vec![], vec![]),
            };
            ok_xml(soap(&action, &inner))
        })
        .await;
        Self {
            http,
            state,
            subscribe_status,
            forget,
            grants,
            mute_fault,
        }
    }

    fn count(&self, action: &str) -> usize {
        self.http.actions().iter().filter(|a| *a == action).count()
    }

    fn requests(&self, method: &str) -> Vec<Req> {
        let all = self.http.requests.lock().unwrap();
        all.iter().filter(|r| r.method == method).cloned().collect()
    }

    /// Callback address and path of the newest subscription for `service` ("avt" or "rc").
    fn callback(&self, service: &str) -> Option<(String, String)> {
        let event_path = if service == "avt" { "/evt" } else { "/rcevt" };
        let requests = self.requests("SUBSCRIBE");
        let r = requests
            .iter()
            .rev()
            .find(|r| r.path == event_path && r.headers.contains_key("callback"))?;
        let url = r.headers["callback"].trim_matches(['<', '>']);
        let (addr, path) = url.strip_prefix("http://")?.split_once('/')?;
        Some((addr.to_string(), format!("/{path}")))
    }

    /// Sends an event as the TV, trying the SIDs it has granted for `service`.
    async fn notify(&self, service: &str, seq: u32, vars: &str) -> u16 {
        let (addr, path) = self.callback(service).expect("subscribed");
        let name = if service == "avt" { "evt" } else { "rcevt" };
        let inner = format!(
            "&lt;Event&gt;&lt;InstanceID val=\"0\"&gt;{vars}&lt;/InstanceID&gt;&lt;/Event&gt;"
        );
        let body = format!("<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\"><e:property><LastChange>{inner}</LastChange></e:property></e:propertyset>");
        let mut last = 0;
        for n in (0..self.grants.load(Ordering::SeqCst)).rev() {
            let mut s = TcpStream::connect(&addr).await.unwrap();
            let req = format!("NOTIFY {path} HTTP/1.1\r\nHost: x\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: uuid:{name}-{n}\r\nSEQ: {seq}\r\nContent-Length: {}\r\n\r\n{body}", body.len());
            s.write_all(req.as_bytes()).await.unwrap();
            let mut out = String::new();
            let _ = s.read_to_string(&mut out).await;
            last = out.get(9..12).and_then(|c| c.parse().ok()).unwrap_or(0);
            if last == 200 {
                break;
            }
        }
        last
    }
}

/// Polling slow enough that anything quick must come from an event.
fn config() -> zinc_core::EngineConfig {
    let mut c = test_config(None);
    c.status_poll_interval = Duration::from_secs(20);
    c.paused_poll_interval = Duration::from_secs(20);
    c.attentive_poll_interval = Duration::from_secs(20);
    c.stall_threshold = Duration::from_secs(20);
    c
}

async fn casting(tv: &Tv, cfg: zinc_core::EngineConfig) -> (Engine, EventSubscription) {
    let engine = Engine::new(cfg).unwrap();
    let info = engine.add_renderer(tv.http.url("/desc.xml")).await.unwrap();
    let events = engine.subscribe();
    engine.select_renderer(info.id).await.unwrap();
    engine
        .cast("http://192.168.1.42/a.mp4".into(), None)
        .await
        .unwrap();
    (engine, events)
}

async fn until(what: &str, cond: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(5);
    while !cond() {
        assert!(Instant::now() < end, "timed out waiting for {what}");
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}

async fn next_volume(events: &EventSubscription) -> (Option<u8>, Option<bool>) {
    let wait = async {
        loop {
            if let Some(EngineEvent::VolumeChanged { volume, muted }) = events.next().await {
                return (volume, muted);
            }
        }
    };
    tokio::time::timeout(Duration::from_secs(5), wait)
        .await
        .expect("a volume event")
}

#[tokio::test]
async fn a_pause_on_the_tv_shows_without_waiting_for_a_poll() {
    let tv = Tv::start().await;
    let (engine, _events) = casting(&tv, config()).await;
    until("subscriptions", || tv.requests("SUBSCRIBE").len() >= 2).await;
    assert_eq!(engine.playback_status().state, PlaybackState::Playing);
    let first = &tv.requests("SUBSCRIBE")[0];
    assert_eq!(first.headers["nt"], "upnp:event");
    assert_eq!(first.headers["timeout"], "Second-300");

    *tv.state.lock().unwrap() = "PAUSED_PLAYBACK".into();
    assert_eq!(
        tv.notify("avt", 0, "&lt;TransportState val=\"PAUSED_PLAYBACK\"/&gt;")
            .await,
        200
    );
    until("paused", || {
        engine.playback_status().state == PlaybackState::Paused
    })
    .await;
    engine.shutdown();
}

#[tokio::test]
async fn an_event_is_confirmed_with_the_tv_and_never_trusted_alone() {
    let tv = Tv::start().await;
    let (engine, _events) = casting(&tv, config()).await;
    until("subscriptions", || tv.requests("SUBSCRIBE").len() >= 2).await;
    let before = tv.count("GetTransportInfo");
    // A burst of claims the TV itself does not confirm.
    for seq in 0..10 {
        assert_eq!(
            tv.notify("avt", seq, "&lt;TransportState val=\"STOPPED\"/&gt;")
                .await,
            200
        );
    }
    until("a confirming poll", || {
        tv.count("GetTransportInfo") > before
    })
    .await;
    tokio::time::sleep(Duration::from_millis(600)).await;
    assert_eq!(engine.playback_status().state, PlaybackState::Playing);
    assert!(
        tv.count("GetTransportInfo") - before <= 5,
        "polls are paced, not one per event"
    );
    engine.shutdown();
}

#[tokio::test]
async fn volume_and_mute_follow_the_tvs_own_remote() {
    let tv = Tv::start().await;
    let (engine, events) = casting(&tv, config()).await;
    until("subscriptions", || tv.requests("SUBSCRIBE").len() >= 2).await;
    assert_eq!(tv.notify("rc", 0, "&lt;Volume channel=\"Master\" val=\"55\"/&gt;&lt;Mute channel=\"Master\" val=\"1\"/&gt;").await, 200);
    loop {
        if next_volume(&events).await == (Some(55), Some(true)) {
            break;
        }
    }
    assert_eq!(
        tv.notify("rc", 1, "&lt;Mute channel=\"Master\" val=\"0\"/&gt;")
            .await,
        200
    );
    assert_eq!(next_volume(&events).await, (Some(55), Some(false)));
    engine.set_muted(true).await.unwrap();
    assert_eq!(next_volume(&events).await, (Some(55), Some(true)));
    engine.shutdown();
}

#[tokio::test]
async fn a_forgotten_subscription_is_made_again_and_the_last_one_is_ended() {
    let tv = Tv::start().await;
    let mut cfg = config();
    cfg.dlna.gena = GenaConfig {
        requested: Duration::from_secs(2),
        min_granted: Duration::from_millis(100),
        max_granted: Duration::from_millis(200),
        ..GenaConfig::default()
    };
    let (engine, _events) = casting(&tv, cfg).await;
    until("a renewal", || {
        tv.requests("SUBSCRIBE")
            .iter()
            .any(|r| r.headers.contains_key("sid") && !r.headers.contains_key("callback"))
    })
    .await;
    let granted = tv.grants.load(Ordering::SeqCst);
    assert_eq!(granted, 2, "renewing keeps the subscription");
    tv.forget.store(true, Ordering::SeqCst);
    until("a fresh subscription", || {
        tv.grants.load(Ordering::SeqCst) == granted + 1
    })
    .await;

    // Choosing the TV again replaces the session: the old one says goodbye.
    let id = engine.selected_renderer().unwrap().id;
    engine.select_renderer(id).await.unwrap();
    until("two unsubscribes", || tv.requests("UNSUBSCRIBE").len() == 2).await;
    assert!(tv
        .requests("UNSUBSCRIBE")
        .iter()
        .all(|r| r.headers["sid"].starts_with("uuid:")));
    engine.shutdown();
}

#[tokio::test]
async fn a_tv_without_events_is_polled_at_the_pace_of_its_state() {
    let tv = Tv::start().await;
    tv.subscribe_status.store(501, Ordering::SeqCst);
    let mut cfg = config();
    cfg.status_poll_interval = Duration::from_millis(100);
    cfg.paused_poll_interval = Duration::from_millis(400);
    cfg.attentive_poll_interval = Duration::from_millis(400);
    let (engine, _events) = casting(&tv, cfg).await;
    let polls_in = |ms: u64| {
        let tv = &tv;
        async move {
            let n = tv.count("GetTransportInfo");
            tokio::time::sleep(Duration::from_millis(ms)).await;
            tv.count("GetTransportInfo") - n
        }
    };
    let playing = polls_in(1_200).await;
    assert!((6..=13).contains(&playing), "{playing}");
    engine.pause().await.unwrap();
    let paused = polls_in(1_200).await;
    assert!((1..=4).contains(&paused), "{paused}");
    assert_eq!(
        tv.requests("SUBSCRIBE").len(),
        2,
        "refused for good: not asked again"
    );
    engine.stop().await.unwrap();
    assert_eq!(polls_in(500).await, 0);
    engine.shutdown();
}

#[tokio::test]
async fn nothing_is_polled_while_nobody_listens_and_it_resumes_at_once() {
    let tv = Tv::start().await;
    tv.subscribe_status.store(501, Ordering::SeqCst);
    let mut cfg = config();
    cfg.status_poll_interval = Duration::from_millis(100);
    let (engine, events) = casting(&tv, cfg).await;
    drop(events);
    tokio::time::sleep(Duration::from_millis(200)).await;
    let n = tv.count("GetTransportInfo");
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!(tv.count("GetTransportInfo"), n);
    *tv.state.lock().unwrap() = "PAUSED_PLAYBACK".into();
    let _again = engine.subscribe();
    until("the first poll", || {
        engine.playback_status().state == PlaybackState::Paused
    })
    .await;
    engine.shutdown();
}

#[tokio::test]
async fn a_missing_mute_action_is_asked_for_once() {
    let tv = Tv::start().await;
    tv.mute_fault.store(401, Ordering::SeqCst);
    let engine = Engine::new(config()).unwrap();
    let info = engine.add_renderer(tv.http.url("/desc.xml")).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    assert!(matches!(
        engine.set_muted(true).await,
        Err(CoreError::SoapFault { .. })
    ));
    assert!(matches!(
        engine.set_muted(true).await,
        Err(CoreError::InvalidState { .. })
    ));
    assert_eq!(tv.count("SetMute"), 1);
    // A fault that means "not now" downgrades nothing, and volume is a separate action.
    tv.mute_fault.store(501, Ordering::SeqCst);
    for _ in 0..2 {
        assert!(matches!(
            engine.muted().await,
            Err(CoreError::SoapFault { .. })
        ));
    }
    assert_eq!(tv.count("GetMute"), 2);
    assert_eq!(engine.volume().await.unwrap(), 37);
    engine.shutdown();
}

/// LG TVs can be set to show no subtitles at all, and then ignore the file that comes with a video.
#[tokio::test]
async fn an_lg_tv_is_told_once_to_show_the_subtitles_it_got() {
    let path = std::env::temp_dir().join(format!("zinc-lg-{}.mp4", std::process::id()));
    std::fs::write(&path, b"film").unwrap();
    let srt = b"1\n00:00:01,000 --> 00:00:02,000\nHello\n";
    for (maker, with, asked) in [
        ("LG Electronics.", true, 1),
        ("LG Electronics.", false, 0),
        ("Zinc Test", true, 0),
    ] {
        let tv = Tv::made_by(maker).await;
        let mut cfg = config();
        cfg.status_poll_interval = Duration::from_millis(50);
        let engine = Engine::new(cfg).unwrap();
        let info = engine.add_renderer(tv.http.url("/desc.xml")).await.unwrap();
        let _listening = engine.subscribe();
        engine.select_renderer(info.id).await.unwrap();
        let film = std::fs::File::open(&path).unwrap();
        let url = engine
            .share_file(film, Some("video/mp4".into()), "film.mp4".into())
            .await
            .unwrap();
        let subtitles = with.then(|| Subtitles::parse(srt, 0).unwrap());
        let options = CastOptions {
            subtitles,
            ..CastOptions::default()
        };
        assert_eq!(engine.cast_with(url, None, options).await.unwrap(), with);
        let polls = tv.count("GetTransportInfo");
        until("a few answers of the TV", || {
            tv.count("GetTransportInfo") > polls + 4
        })
        .await;
        assert_eq!(tv.count("X_SetSubtitle"), asked, "{maker}, {with}");
        engine.shutdown();
    }
    let _ = std::fs::remove_file(&path);
}
