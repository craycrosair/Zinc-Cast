//! Engine lifecycle, playback flow, cancellation, events and shutdown.

mod common;

use common::*;
use std::net::Ipv4Addr;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio_util::sync::CancellationToken;
use zinc_core::cast::{
    BoxFuture, CastBackend, MediaRequest, MediaSupport, Protocol, RemoteStatus, RendererChange,
    RendererSession, ScanRequest,
};
use zinc_core::{CoreError, Engine, EngineEvent, PlaybackState, RendererInfo};

async fn wait_for<F: Fn(&EngineEvent) -> bool>(
    sub: &zinc_core::EventSubscription,
    within: Duration,
    f: F,
) -> Option<EngineEvent> {
    let deadline = tokio::time::Instant::now() + within;
    loop {
        let left = deadline.saturating_duration_since(tokio::time::Instant::now());
        match tokio::time::timeout(left, sub.next()).await {
            Ok(Some(ev)) if f(&ev) => return Some(ev),
            Ok(Some(_)) => {}
            _ => return None,
        }
    }
}

/// Full DLNA flow against the mock renderer. State follows what the renderer reports.
/// Includes the P1 regression end to end: TrackURI/TrackMetaData containing "Fault".
#[tokio::test]
async fn dlna_cast_flow_follows_renderer_state() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    let engine = Engine::new(test_config(None)).unwrap();
    let sub = engine.subscribe();
    let info = engine.add_renderer(r.location()).await.unwrap();
    assert_eq!(info.name, "Mock Renderer");
    engine.select_renderer(info.id.clone()).await.unwrap();

    engine
        .cast(
            "http://192.168.1.42/San_Andreas_Fault.mp4?token=abc".into(),
            Some("Quake".into()),
        )
        .await
        .unwrap();
    let ev = wait_for(
        &sub,
        Duration::from_secs(3),
        |e| matches!(e, EngineEvent::PlaybackStateChanged(s) if s.state == PlaybackState::Playing),
    )
    .await;
    assert!(
        ev.is_some(),
        "PLAYING reported by the renderer must reach the app"
    );
    let st = engine
        .refresh_status()
        .await
        .expect("a 'Fault' substring must not be treated as a SOAP fault");
    assert_eq!(st.state, PlaybackState::Playing);
    assert_eq!(st.position, Duration::from_secs(42));
    assert_eq!(st.duration, Some(Duration::from_secs(600)));

    engine.pause().await.unwrap();
    assert_eq!(
        engine.refresh_status().await.unwrap().state,
        PlaybackState::Paused
    );
    engine.seek(Duration::from_secs(90)).await.unwrap();
    assert_eq!(engine.volume().await.unwrap(), 37);
    engine.set_volume(55).await.unwrap();
    engine.stop().await.unwrap();
    assert_eq!(
        engine.refresh_status().await.unwrap().state,
        PlaybackState::Stopped
    );

    let actions = r.http.actions();
    for a in [
        "SetAVTransportURI",
        "Play",
        "Pause",
        "GetTransportInfo",
        "Seek",
        "Stop",
        "GetVolume",
        "SetVolume",
    ] {
        assert!(actions.iter().any(|x| x == a), "missing {a}: {actions:?}");
    }
    let set_uri = r
        .http
        .requests
        .lock()
        .unwrap()
        .iter()
        .find(|q| q.soap_action() == "SetAVTransportURI")
        .unwrap()
        .body
        .clone();
    assert!(set_uri.contains("token=abc"), "signed query preserved");
    assert!(
        set_uri.contains("&lt;DIDL-Lite"),
        "Q01: DIDL-Lite metadata always sent"
    );
    engine.shutdown();
}

/// Q05: seek is refused while the renderer is transitioning. A seek fault is typed.
#[tokio::test]
async fn seek_guard_and_typed_soap_fault() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    let engine = Engine::new(test_config(None)).unwrap();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    r.set_state("LG_TRANSITIONING");
    let e = engine.seek(Duration::from_secs(5)).await.unwrap_err();
    assert!(matches!(e, CoreError::InvalidState { .. }), "{e}");
    assert!(
        !r.http.actions().contains(&"Seek".to_string()),
        "Seek must not be sent while transitioning"
    );

    r.set_state("PLAYING");
    *r.script.seek_fault.lock().unwrap() = Some((710, "Seek mode not supported".into()));
    let e = engine.seek(Duration::from_secs(5)).await.unwrap_err();
    assert_eq!(
        e,
        CoreError::SoapFault {
            action: "Seek".into(),
            upnp_code: Some(710),
            description: "Seek mode not supported".into()
        }
    );
    assert_eq!(e.code(), "soap_fault");
    engine.shutdown();
}

/// Q05: a renderer latched in a transitioning state produces PlaybackStalled.
#[tokio::test]
async fn latched_transitioning_emits_stall_event() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    *r.script.latch_transitioning.lock().unwrap() = Some("LG_TRANSITIONING".into());
    let engine = Engine::new(test_config(None)).unwrap();
    let sub = engine.subscribe();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    engine
        .cast("http://192.168.1.42/a.mp4".into(), None)
        .await
        .unwrap();
    let ev = wait_for(&sub, Duration::from_secs(5), |e| {
        matches!(e, EngineEvent::PlaybackStalled { .. })
    })
    .await;
    assert!(
        matches!(ev, Some(EngineEvent::PlaybackStalled { raw_state, .. }) if raw_state == "LG_TRANSITIONING")
    );
    assert_eq!(
        engine.playback_status().state,
        PlaybackState::Loading,
        "never reported as Playing"
    );
    engine.shutdown();
}

/// Q02: HLS that is not in the Sink list is still cast, with an advisory event.
#[tokio::test]
async fn unadvertised_hls_is_cast_with_advisory() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    let engine = Engine::new(test_config(None)).unwrap();
    let sub = engine.subscribe();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    engine
        .cast("http://192.168.1.42/live/media.m3u8".into(), None)
        .await
        .unwrap();
    let ev = wait_for(&sub, Duration::from_secs(3), |e| {
        matches!(e, EngineEvent::MediaSupportAdvisory { .. })
    })
    .await;
    assert!(
        matches!(ev, Some(EngineEvent::MediaSupportAdvisory { mime, support: MediaSupport::NotAdvertised }) if mime == "application/vnd.apple.mpegurl")
    );
    let body = r
        .http
        .requests
        .lock()
        .unwrap()
        .iter()
        .find(|q| q.soap_action() == "SetAVTransportURI")
        .unwrap()
        .body
        .clone();
    assert!(body.contains("application/vnd.apple.mpegurl"));
    engine.shutdown();
}

/// Regression 13: dropping an operation's future cancels the Rust work and aborts the HTTP
/// request. The engine remains usable afterwards.
#[tokio::test]
async fn dropping_operation_cancels_rust_work_and_http_request() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    *r.script.load_delay.lock().unwrap() = Some(Duration::from_secs(30));
    let engine = Engine::new(test_config(None)).unwrap();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();

    let started = std::time::Instant::now();
    let res = tokio::time::timeout(
        Duration::from_millis(300),
        engine.cast("http://192.168.1.42/a.mp4".into(), None),
    )
    .await;
    assert!(res.is_err(), "the cast was cut off by the caller");
    // The server observes the client closing the connection (request aborted, not leaked).
    let deadline = std::time::Instant::now() + Duration::from_secs(3);
    while r.http.client_aborts.load(Ordering::SeqCst) == 0 && std::time::Instant::now() < deadline {
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert_eq!(
        r.http.client_aborts.load(Ordering::SeqCst),
        1,
        "in-flight HTTP request was aborted"
    );
    assert!(started.elapsed() < Duration::from_secs(5));

    *r.script.load_delay.lock().unwrap() = None;
    engine
        .cast("http://192.168.1.42/b.mp4".into(), None)
        .await
        .expect("engine still usable after cancellation");
    engine.shutdown();
}

/// Regression 14: closing a subscription unsubscribes it and ends a pending `next()`.
#[tokio::test]
async fn event_listener_removal() {
    let engine = Engine::with_backends(test_config(None), vec![MockBackend::new()]).unwrap();
    let a = Arc::new(engine.subscribe());
    let b = engine.subscribe();
    assert_eq!(engine.subscriber_count(), 2);

    let pending = {
        let a = a.clone();
        tokio::spawn(async move { a.next().await })
    };
    tokio::time::sleep(Duration::from_millis(50)).await;
    a.close();
    assert_eq!(
        tokio::time::timeout(Duration::from_secs(1), pending)
            .await
            .unwrap()
            .unwrap(),
        None
    );
    assert_eq!(
        engine.subscriber_count(),
        1,
        "closed subscription released its receiver"
    );

    engine.notify_network_changed(true, Some(Ipv4Addr::new(192, 168, 1, 42)));
    assert!(matches!(
        b.next().await,
        Some(EngineEvent::NetworkChanged {
            available: true,
            ..
        })
    ));
    assert_eq!(a.next().await, None, "closed subscription receives nothing");
    drop(b);
    assert_eq!(engine.subscriber_count(), 0);
    engine.shutdown();
}

/// Regression 15: shutdown from outside any runtime (blocking path), with operations
/// refused afterwards and subscribers ended.
#[test]
fn engine_shutdown_blocking_path() {
    let engine = Engine::with_backends(test_config(None), vec![MockBackend::new()]).unwrap();
    let sub = engine.subscribe();
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let found = rt.block_on(engine.scan(Duration::from_millis(10))).unwrap();
    assert_eq!(found.len(), 1);
    rt.block_on(engine.select_renderer("mock:1".into()))
        .unwrap();

    let started = std::time::Instant::now();
    engine.shutdown();
    engine.shutdown(); // idempotent
    assert!(
        started.elapsed() < Duration::from_secs(3),
        "bounded shutdown"
    );
    assert!(engine.is_shut_down());
    assert_eq!(rt.block_on(engine.play()), Err(CoreError::ShutDown));
    assert_eq!(
        rt.block_on(engine.scan(Duration::from_millis(10))),
        Err(CoreError::ShutDown)
    );
    assert_eq!(
        engine.start_discovery(zinc_core::DiscoveryOptions::default()),
        Err(CoreError::ShutDown)
    );
    let mut events = Vec::new();
    while let Some(ev) = rt.block_on(sub.next()) {
        events.push(ev);
    }
    assert_eq!(
        events.last(),
        Some(&EngineEvent::EngineShutDown),
        "{events:?}"
    );
}

/// Shutdown while an operation is in flight ends that operation with ShutDown.
#[tokio::test]
async fn shutdown_cancels_in_flight_operations() {
    let backend = MockBackend::new();
    backend.slow_load.store(true, Ordering::SeqCst);
    let dropped = backend.load_dropped.clone();
    let engine = Arc::new(Engine::with_backends(test_config(None), vec![backend]).unwrap());
    engine.scan(Duration::from_millis(10)).await.unwrap();
    engine.select_renderer("mock:1".into()).await.unwrap();
    let e2 = engine.clone();
    let op = tokio::spawn(async move { e2.cast("http://192.168.1.42/a.mp4".into(), None).await });
    tokio::time::sleep(Duration::from_millis(100)).await;
    engine.shutdown();
    let r = tokio::time::timeout(Duration::from_secs(2), op)
        .await
        .unwrap()
        .unwrap();
    assert!(
        matches!(r, Err(CoreError::ShutDown | CoreError::OperationCancelled)),
        "{r:?}"
    );
    assert!(dropped.load(Ordering::SeqCst), "backend future was dropped");
}

/// The protocol-neutral abstraction is implementable outside the crate, and engine calls
/// before selection fail with a typed error.
#[tokio::test]
async fn mock_backend_through_engine() {
    let backend = MockBackend::new();
    let loads = backend.loads.clone();
    let engine = Engine::with_backends(test_config(None), vec![backend]).unwrap();
    assert_eq!(engine.play().await, Err(CoreError::NoRendererSelected));
    assert!(matches!(
        engine.select_renderer("nope".into()).await,
        Err(CoreError::RendererNotFound { .. })
    ));
    assert!(matches!(
        engine.cast("ftp://x/a.mp4".into(), None).await,
        Err(CoreError::UnsupportedMedia { .. })
    ));
    let r = engine.scan(Duration::from_millis(10)).await.unwrap();
    assert_eq!(r[0].protocol, Protocol::Dlna);
    engine.select_renderer("mock:1".into()).await.unwrap();
    engine
        .cast("http://192.168.1.42/a.mp4".into(), None)
        .await
        .unwrap();
    assert_eq!(loads.load(Ordering::SeqCst), 1);
    assert_eq!(engine.selected_renderer().unwrap().id, "mock:1");
    engine.shutdown();
}

// ------------------------------------------------------------------ mock backend

struct MockBackend {
    slow_load: AtomicBool,
    load_dropped: Arc<AtomicBool>,
    loads: Arc<AtomicUsize>,
    info: RendererInfo,
}

impl MockBackend {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            slow_load: AtomicBool::new(false),
            load_dropped: Arc::new(AtomicBool::new(false)),
            loads: Arc::new(AtomicUsize::new(0)),
            info: RendererInfo {
                id: "mock:1".into(),
                protocol: Protocol::Dlna,
                name: "Mock".into(),
                manufacturer: String::new(),
                model: String::new(),
                address: Ipv4Addr::new(192, 168, 1, 50),
            },
        })
    }
}

struct DropFlag(Arc<AtomicBool>);
impl Drop for DropFlag {
    fn drop(&mut self) {
        self.0.store(true, Ordering::SeqCst);
    }
}

impl CastBackend for MockBackend {
    fn protocol(&self) -> Protocol {
        Protocol::Dlna
    }
    fn scan<'a>(
        &'a self,
        _r: &'a ScanRequest,
        _c: &'a CancellationToken,
    ) -> BoxFuture<'a, zinc_core::Result<Vec<RendererChange>>> {
        Box::pin(async move { Ok(vec![RendererChange::Added(self.info.clone())]) })
    }
    fn add_by_address<'a>(
        &'a self,
        _a: &'a str,
    ) -> BoxFuture<'a, zinc_core::Result<(RendererInfo, Option<RendererChange>)>> {
        Box::pin(async move {
            Err(CoreError::InvalidDevice {
                detail: "mock".into(),
            })
        })
    }
    fn expire(&self) -> Vec<RendererChange> {
        Vec::new()
    }
    fn renderers(&self) -> Vec<RendererInfo> {
        vec![self.info.clone()]
    }
    fn open_session(&self, id: &str) -> zinc_core::Result<Arc<dyn RendererSession>> {
        if id != self.info.id {
            return Err(CoreError::RendererNotFound { id: id.into() });
        }
        Ok(Arc::new(MockSession {
            info: self.info.clone(),
            slow: self.slow_load.load(Ordering::SeqCst),
            dropped: self.load_dropped.clone(),
            loads: self.loads.clone(),
        }))
    }
}

struct MockSession {
    info: RendererInfo,
    slow: bool,
    dropped: Arc<AtomicBool>,
    loads: Arc<AtomicUsize>,
}

impl RendererSession for MockSession {
    fn info(&self) -> &RendererInfo {
        &self.info
    }
    fn load<'a>(&'a self, _m: &'a MediaRequest) -> BoxFuture<'a, zinc_core::Result<()>> {
        Box::pin(async move {
            let _guard = DropFlag(self.dropped.clone());
            if self.slow {
                tokio::time::sleep(Duration::from_secs(60)).await;
            }
            self.loads.fetch_add(1, Ordering::SeqCst);
            std::mem::forget(_guard);
            Ok(())
        })
    }
    fn play(&self) -> BoxFuture<'_, zinc_core::Result<()>> {
        Box::pin(async { Ok(()) })
    }
    fn pause(&self) -> BoxFuture<'_, zinc_core::Result<()>> {
        Box::pin(async { Ok(()) })
    }
    fn stop(&self) -> BoxFuture<'_, zinc_core::Result<()>> {
        Box::pin(async { Ok(()) })
    }
    fn seek(&self, _p: Duration) -> BoxFuture<'_, zinc_core::Result<()>> {
        Box::pin(async { Ok(()) })
    }
    fn status(&self) -> BoxFuture<'_, zinc_core::Result<RemoteStatus>> {
        Box::pin(async {
            Ok(RemoteStatus {
                state: PlaybackState::Stopped,
                raw_state: "STOPPED".into(),
                position: Duration::ZERO,
                duration: None,
                track_uri: None,
            })
        })
    }
    fn set_volume(&self, _v: u8) -> BoxFuture<'_, zinc_core::Result<()>> {
        Box::pin(async { Ok(()) })
    }
    fn volume(&self) -> BoxFuture<'_, zinc_core::Result<u8>> {
        Box::pin(async { Ok(10) })
    }
    fn media_support<'a>(&'a self, _m: &'a str) -> BoxFuture<'a, MediaSupport> {
        Box::pin(async { MediaSupport::Unknown })
    }
}

/// Browser hand-off: sources are checked without casting. LAN and non-public links are never
/// fetched from the phone (no request leaves for them); non-http links are refused.
#[tokio::test]
async fn check_media_classifies_without_casting() {
    use zinc_core::source::{SourceKind, Verdict};
    let engine = Engine::with_backends(test_config(None), vec![MockBackend::new()]).unwrap();
    let lan = engine
        .check_media("http://192.168.1.42/a.mp4".into())
        .await
        .unwrap();
    assert_eq!(lan.verdict, Verdict::LocalNetwork);
    assert_eq!(lan.kind, SourceKind::Progressive);
    let lan_hls = engine
        .check_media("http://10.0.0.5/live/index.m3u8".into())
        .await
        .unwrap();
    assert_eq!(lan_hls.verdict, Verdict::LocalNetwork);
    assert_eq!(lan_hls.kind, SourceKind::Hls);
    // Loopback / odd ports are not "local network" and not fetched either.
    let lo = engine
        .check_media("http://127.0.0.1:8080/a.mp4".into())
        .await
        .unwrap();
    assert_eq!(lo.verdict, Verdict::Unsupported);
    assert!(matches!(
        engine.check_media("ftp://x/a.mp4".into()).await,
        Err(CoreError::UnsupportedMedia { .. })
    ));
    // Nothing was cast.
    assert_eq!(engine.playback_status().media_url, None);
    engine.shutdown();
}

/// Regression (LG webOS, 2026-11-19): after a cast whose stream died, the TV stays in
/// LG_TRANSITIONING and refuses new media with UPnP 701 until it is stopped. The next cast must
/// stop it and go through instead of failing.
#[tokio::test]
async fn a_renderer_stuck_on_dead_media_is_stopped_before_the_next_cast() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    r.set_state("LG_TRANSITIONING");
    let engine = Engine::new(test_config(None)).unwrap();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    engine
        .cast("http://192.168.1.42/a.mp4".into(), Some("Next".into()))
        .await
        .unwrap();
    let actions = r.http.actions();
    let set: Vec<_> = actions
        .iter()
        .filter(|a| a.as_str() == "SetAVTransportURI" || a.as_str() == "Stop")
        .cloned()
        .collect();
    assert_eq!(set, ["SetAVTransportURI", "Stop", "SetAVTransportURI"]);
    engine.shutdown();
}

/// Minimal HTTP/1.1 GET over a raw socket: (status, body), or the I/O error (refused/reset).
async fn raw_get(url: &str) -> std::io::Result<(u16, Vec<u8>)> {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let rest = url.strip_prefix("http://").expect("http url");
    let (host, path) = rest.split_once('/').expect("path");
    let mut s = tokio::net::TcpStream::connect(host).await?;
    s.write_all(
        format!("GET /{path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n").as_bytes(),
    )
    .await?;
    let mut buf = Vec::new();
    s.read_to_end(&mut buf).await?;
    let split = buf
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .expect("headers");
    let head = String::from_utf8_lossy(&buf[..split]).to_string();
    let status = head.split_whitespace().nth(1).unwrap().parse().unwrap();
    Ok((status, buf[split + 4..].to_vec()))
}

/// Chromecast (Batch C2): a file is shared with a receiver the engine did not discover, by address.
#[tokio::test]
async fn share_file_to_serves_only_a_lan_peer_given_by_address() {
    let engine = Engine::new(test_config(None)).unwrap();
    let path = std::env::temp_dir().join(format!("zinc-share-to-{}.jpg", std::process::id()));
    std::fs::write(&path, b"\xFF\xD8photo-bytes").unwrap();

    // Public, IPv6, multicast, broadcast and unspecified receivers are refused; nothing is shared.
    for bad in [
        "8.8.8.8",
        "::1",
        "224.0.0.251",
        "255.255.255.255",
        "0.0.0.0",
        "198.51.100.7",
    ] {
        let f = std::fs::File::open(&path).unwrap();
        let e = engine
            .share_file_to(
                f,
                Some("image/jpeg".into()),
                "Photo_1.jpg".into(),
                bad.parse().unwrap(),
            )
            .await
            .unwrap_err();
        assert!(
            matches!(e, CoreError::InvalidEndpoint { .. }),
            "{bad}: {e:?}"
        );
    }
    assert!(!engine.is_sharing());

    // The test config allows loopback (production refuses it): the URL is served to that peer.
    let f = std::fs::File::open(&path).unwrap();
    let url = engine
        .share_file_to(
            f,
            Some("image/jpeg".into()),
            "Photo_1.jpg".into(),
            "127.0.0.1".parse().unwrap(),
        )
        .await
        .unwrap();
    assert!(url.starts_with("http://127.0.0.1:"), "{url}");
    assert!(engine.is_sharing());
    let (status, body) = raw_get(&url).await.unwrap();
    assert_eq!(status, 200);
    assert_eq!(body, b"\xFF\xD8photo-bytes");

    engine.stop_sharing();
    assert!(!engine.is_sharing());
    // After stop the server is closed: refused/reset, or at least not a 200.
    if let Ok((status, _)) = raw_get(&url).await {
        assert_ne!(status, 200, "a stopped share must not be served");
    }
    let _ = std::fs::remove_file(&path);
    engine.shutdown();
}

/// DLNA behaviour is unchanged: sharing without a selected renderer still fails.
#[tokio::test]
async fn share_file_still_needs_a_selected_renderer() {
    let engine = Engine::new(test_config(None)).unwrap();
    let path = std::env::temp_dir().join(format!("zinc-share-sel-{}.jpg", std::process::id()));
    std::fs::write(&path, b"x").unwrap();
    let f = std::fs::File::open(&path).unwrap();
    let e = engine
        .share_file(f, None, "a.jpg".into())
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::NoRendererSelected), "{e:?}");
    let _ = std::fs::remove_file(&path);
    engine.shutdown();
}
