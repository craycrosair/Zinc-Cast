//! Live TV playlist downloads through the engine: success, HTTP and network errors, invalid
//! bodies, size limit, redirects followed (≤ 5, re-validated), gzip decompression and bomb capping,
//! read-idle and ceiling timeouts, and cancellation. Test servers run on loopback, which only the
//! test policy (`allow_loopback`) accepts.

mod common;

use common::{HttpServer, Resp};
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::sync::Mutex;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use zinc_core::net::PublicPolicy;
use zinc_core::{CoreError, Engine, EngineConfig, PlaylistConfig};

const M3U: &str = "#EXTM3U\r\n#EXTINF:-1 tvg-id=\"a\" group-title=\"News\",Channel A\r\nhttps://s.example/a.m3u8\r\n#EXTINF:-1,Channel B\r\nhttps://s.example/b.m3u8?token=x\r\n#EXTINF:-1,Broken\r\nsrt://1.2.3.4:4001\r\n";

fn engine_with(max_bytes: u64, timeout: Duration) -> Engine {
    let mut cfg = EngineConfig {
        playlist: PlaylistConfig {
            policy: PublicPolicy {
                allow_loopback: true,
                ..PublicPolicy::strict()
            },
            max_bytes,
            timeout,
            ..PlaylistConfig::default()
        },
        ..EngineConfig::default()
    };
    cfg.dlna.policy.allow_loopback = true;
    Engine::new(cfg).unwrap()
}

fn engine_idle(max_bytes: u64, ceiling: Duration, read_idle: Duration) -> Engine {
    let mut cfg = EngineConfig {
        playlist: PlaylistConfig {
            policy: PublicPolicy {
                allow_loopback: true,
                ..PublicPolicy::strict()
            },
            max_bytes,
            timeout: ceiling,
            read_idle,
        },
        ..EngineConfig::default()
    };
    cfg.dlna.policy.allow_loopback = true;
    Engine::new(cfg).unwrap()
}

fn engine() -> Engine {
    engine_with(1024 * 1024, Duration::from_secs(5))
}

fn ok(body: &str) -> Resp {
    Resp::Full(
        200,
        vec![("Content-Type".into(), "audio/x-mpegurl".into())],
        body.as_bytes().to_vec(),
    )
}

#[tokio::test(flavor = "multi_thread")]
async fn valid_playlist_is_downloaded_and_parsed() {
    let srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let e = engine();
    let p = e.fetch_playlist(srv.url("/mal.m3u")).await.unwrap();
    let names: Vec<_> = p.channels.iter().map(|c| c.name.as_str()).collect();
    assert_eq!(names, ["Channel A", "Channel B"]);
    assert_eq!(
        p.channels[1].stream_url, "https://s.example/b.m3u8?token=x",
        "stream URL handed over exactly"
    );
    assert_eq!(p.skipped, 1);
    assert_eq!(srv.requests.lock().unwrap()[0].method, "GET");
}

#[tokio::test(flavor = "multi_thread")]
async fn empty_playlist_is_not_an_error() {
    let srv = HttpServer::start("127.0.0.1", |_| ok("#EXTM3U\n")).await;
    let p = engine().fetch_playlist(srv.url("/e.m3u")).await.unwrap();
    assert!(p.channels.is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn html_page_is_an_invalid_playlist() {
    let srv = HttpServer::start("127.0.0.1", |_| ok("<html><body>Moved</body></html>")).await;
    let e = engine()
        .fetch_playlist(srv.url("/x.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidPlaylist { .. }), "{e}");
}

#[tokio::test(flavor = "multi_thread")]
async fn http_error_status_is_source_unavailable_with_status() {
    let srv = HttpServer::start("127.0.0.1", |_| Resp::Full(404, vec![], b"nope".to_vec())).await;
    let e = engine()
        .fetch_playlist(srv.url("/gone.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(
            e,
            CoreError::SourceUnavailable {
                http_status: Some(404),
                ..
            }
        ),
        "{e}"
    );
    assert_eq!(e.code(), "source_unavailable");
}

#[tokio::test(flavor = "multi_thread")]
async fn connection_refused_is_source_unavailable() {
    // Bind and drop to get a port with nothing listening.
    let port = std::net::TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let e = engine()
        .fetch_playlist(format!("http://127.0.0.1:{port}/x.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(
            e,
            CoreError::SourceUnavailable {
                http_status: None,
                ..
            }
        ),
        "{e}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_chain_up_to_five_hops_is_followed() {
    let direct_srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let expected = engine()
        .fetch_playlist(direct_srv.url("/direct.m3u"))
        .await
        .unwrap();

    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    let final_url = target.url("/final.m3u");

    let srv = HttpServer::start("127.0.0.1", {
        let final_url = final_url.clone();
        move |req| match req.path.as_str() {
            "/r1" => Resp::Full(302, vec![("Location".into(), "/r2".into())], Vec::new()),
            "/r2" => Resp::Full(302, vec![("Location".into(), "/r3".into())], Vec::new()),
            "/r3" => Resp::Full(302, vec![("Location".into(), "/r4".into())], Vec::new()),
            "/r4" => Resp::Full(302, vec![("Location".into(), "/r5".into())], Vec::new()),
            "/r5" => Resp::Full(
                301,
                vec![("Location".into(), final_url.clone())],
                Vec::new(),
            ),
            _ => Resp::Full(404, vec![], Vec::new()),
        }
    })
    .await;

    let p = engine().fetch_playlist(srv.url("/r1")).await.unwrap();
    assert_eq!(p.channels.len(), expected.channels.len());
    assert_eq!(srv.hits(), 5);
    assert_eq!(target.hits(), 1);
}

#[tokio::test(flavor = "multi_thread")]
async fn sixth_redirect_is_refused_and_target_not_contacted() {
    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    let r7_url = target.url("/r7");

    let srv = HttpServer::start("127.0.0.1", {
        let r7_url = r7_url.clone();
        move |req| match req.path.as_str() {
            "/r1" => Resp::Full(302, vec![("Location".into(), "/r2".into())], Vec::new()),
            "/r2" => Resp::Full(302, vec![("Location".into(), "/r3".into())], Vec::new()),
            "/r3" => Resp::Full(302, vec![("Location".into(), "/r4".into())], Vec::new()),
            "/r4" => Resp::Full(302, vec![("Location".into(), "/r5".into())], Vec::new()),
            "/r5" => Resp::Full(302, vec![("Location".into(), "/r6".into())], Vec::new()),
            "/r6" => Resp::Full(302, vec![("Location".into(), r7_url.clone())], Vec::new()),
            _ => Resp::Full(404, vec![], Vec::new()),
        }
    })
    .await;

    let e = engine().fetch_playlist(srv.url("/r1")).await.unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    assert_eq!(target.hits(), 0, "target server must not be contacted");
}

#[tokio::test(flavor = "multi_thread")]
async fn each_redirect_status_is_followed() {
    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    for status in [301, 302, 303, 307, 308] {
        let loc = target.url("/final.m3u");
        let srv = HttpServer::start("127.0.0.1", move |_| {
            Resp::Full(status, vec![("Location".into(), loc.clone())], Vec::new())
        })
        .await;
        let p = engine()
            .fetch_playlist(srv.url("/r.m3u"))
            .await
            .unwrap_or_else(|e| panic!("status {status} failed: {e}"));
        assert_eq!(p.channels.len(), 2, "status {status}");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn non_redirect_3xx_and_missing_location_are_refused() {
    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    let target_loc = target.url("/final.m3u");

    // 300 with a Location
    let srv_300 = HttpServer::start("127.0.0.1", {
        let loc = target_loc.clone();
        move |_| Resp::Full(300, vec![("Location".into(), loc.clone())], Vec::new())
    })
    .await;
    let e = engine()
        .fetch_playlist(srv_300.url("/r300.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "300: {e}");

    // 304 with none
    let srv_304 = HttpServer::start("127.0.0.1", |_| Resp::Full(304, vec![], Vec::new())).await;
    let e = engine()
        .fetch_playlist(srv_304.url("/r304.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "304: {e}");

    // 302 without Location
    let srv_302_no_loc =
        HttpServer::start("127.0.0.1", |_| Resp::Full(302, vec![], Vec::new())).await;
    let e = engine()
        .fetch_playlist(srv_302_no_loc.url("/r302.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(e, CoreError::InvalidEndpoint { .. }),
        "302 no loc: {e}"
    );

    assert_eq!(target.hits(), 0, "target must not be contacted");
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_to_restricted_targets_is_refused_before_any_contact() {
    let targets = [
        "https://10.0.0.1/x.m3u",
        "https://192.168.1.10/x.m3u",
        "https://169.254.169.254/latest/meta-data",
        "https://100.64.0.1/x",
        "https://[fd00::1]/x",
        "https://[fe80::1]/x",
        "https://[::ffff:192.168.1.1]/x",
        "https://example.com:22/x",
    ];

    let srv = HttpServer::start("127.0.0.1", move |req| {
        let idx: usize = req.path.trim_start_matches("/r").parse().unwrap_or(0);
        Resp::Full(
            302,
            vec![("Location".into(), targets[idx].to_string())],
            Vec::new(),
        )
    })
    .await;

    for (i, loc) in targets.iter().enumerate() {
        let started = std::time::Instant::now();
        let e = engine()
            .fetch_playlist(srv.url(&format!("/r{i}")))
            .await
            .unwrap_err();
        assert!(
            matches!(e, CoreError::InvalidEndpoint { .. }),
            "{loc} expected InvalidEndpoint, got: {e}"
        );
        assert!(
            started.elapsed() < Duration::from_secs(2),
            "{loc} took too long: {:?}",
            started.elapsed()
        );
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_to_plain_http_hostname_is_refused_and_not_contacted() {
    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    let target_port = target.addr.port();
    let loc = format!("http://localhost:{target_port}/x.m3u");
    let srv = HttpServer::start("127.0.0.1", move |_| {
        Resp::Full(302, vec![("Location".into(), loc.clone())], Vec::new())
    })
    .await;

    let e = engine()
        .fetch_playlist(srv.url("/r.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    assert_eq!(target.hits(), 0, "target must not be contacted");
}

#[tokio::test(flavor = "multi_thread")]
async fn redirect_with_credentials_is_refused_and_not_contacted() {
    let target = HttpServer::start("127.0.0.2", |_| ok(M3U)).await;
    let port = target.addr.port();
    let loc = format!("http://user:pw@127.0.0.2:{port}/x.m3u");
    let srv = HttpServer::start("127.0.0.1", move |_| {
        Resp::Full(302, vec![("Location".into(), loc.clone())], Vec::new())
    })
    .await;

    let e = engine()
        .fetch_playlist(srv.url("/r.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    assert_eq!(target.hits(), 0, "target must not be contacted");
}

#[tokio::test(flavor = "multi_thread")]
async fn oversized_playlist_is_refused() {
    let big = format!(
        "#EXTM3U\n{}",
        "#EXTINF:-1,x\nhttps://a.example/x\n".repeat(200)
    );
    let srv = HttpServer::start("127.0.0.1", move |_| ok(&big)).await;
    let e = engine_with(1024, Duration::from_secs(5))
        .fetch_playlist(srv.url("/big.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(e, CoreError::ResponseTooLarge { limit_bytes: 1024 }),
        "{e}"
    );

    let chunked = HttpServer::start("127.0.0.1", |_| Resp::Chunked { total: 64 * 1024 }).await;
    let e = engine_with(1024, Duration::from_secs(5))
        .fetch_playlist(chunked.url("/big.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::ResponseTooLarge { .. }), "{e}");
}

#[tokio::test(flavor = "multi_thread")]
async fn truncated_download_is_source_unavailable() {
    let srv = HttpServer::start("127.0.0.1", |_| Resp::Truncated {
        declared: 4000,
        sent: 10,
    })
    .await;
    let e = engine()
        .fetch_playlist(srv.url("/t.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::SourceUnavailable { .. }), "{e}");
}

#[tokio::test(flavor = "multi_thread")]
async fn slow_source_times_out() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Delayed(Duration::from_secs(10), Box::new(ok(M3U)))
    })
    .await;
    let started = std::time::Instant::now();
    let e = engine_with(1024 * 1024, Duration::from_millis(400))
        .fetch_playlist(srv.url("/slow.m3u"))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::Timeout { .. }), "{e}");
    assert_eq!(e.code(), "timeout");
    assert!(started.elapsed() < Duration::from_secs(3));
}

#[tokio::test(flavor = "multi_thread")]
async fn dropping_the_request_cancels_the_download() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Delayed(Duration::from_secs(10), Box::new(ok(M3U)))
    })
    .await;
    let e = engine();
    let fut = e.fetch_playlist(srv.url("/slow.m3u"));
    // The caller gives up (a cancelled Kotlin coroutine drops the future the same way).
    assert!(tokio::time::timeout(Duration::from_millis(300), fut)
        .await
        .is_err());
    // The aborted task closes its connection; the server observes the client going away.
    let deadline = std::time::Instant::now() + Duration::from_secs(3);
    while srv.client_aborts.load(Ordering::SeqCst) == 0 {
        assert!(
            std::time::Instant::now() < deadline,
            "connection was not closed after cancellation"
        );
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn production_policy_refuses_unsafe_urls_before_any_io() {
    let srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let e = Engine::new(EngineConfig::default()).unwrap();
    for bad in [
        srv.url("/x.m3u"),                                              // loopback + http
        "http://iptv-org.github.io/iptv/languages/mal.m3u".to_string(), // cleartext
        "https://192.168.1.20/list.m3u".to_string(),
        "not a url".to_string(),
        String::new(),
    ] {
        let r = e.fetch_playlist(bad.clone()).await;
        assert!(
            matches!(r, Err(CoreError::InvalidEndpoint { .. })),
            "{bad:?} → {r:?}"
        );
    }
    assert_eq!(srv.hits(), 0);
}

#[tokio::test(flavor = "multi_thread")]
async fn fetch_after_shutdown_fails() {
    let e = engine();
    e.shutdown();
    let r = e.fetch_playlist("http://127.0.0.1:9/x.m3u".into()).await;
    assert!(matches!(r, Err(CoreError::ShutDown)), "{r:?}");
}

/// The playlist sources shipped in the app, fetched through the **production** policy (HTTPS,
/// public addresses, ≤ 5 re-validated redirects, 16 MiB decoded cap). Needs internet, so it is opt-in:
/// `cargo test -p zinc-core --test playlists -- --ignored --nocapture`.
/// Keep in sync with `LivePlaylists.kt`.
#[tokio::test(flavor = "multi_thread")]
#[ignore = "needs internet access"]
async fn shipped_sources_are_reachable_and_valid() {
    let sources = [
        ("Malayalam Channels", "https://iptv-org.github.io/iptv/languages/mal.m3u"),
        ("Global Movies", "https://iptv-org.github.io/iptv/categories/movies.m3u"),
        ("English Channels", "https://iptv-org.github.io/iptv/languages/eng.m3u"),
        ("Indian Channels", "https://iptv-org.github.io/iptv/countries/in.m3u"),
        ("Plex", "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_all.m3u"),
        ("Pluto TV", "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_all.m3u"),
        ("Samsung TV Plus", "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_all.m3u"),
    ];
    let e = Engine::new(EngineConfig::default()).unwrap();
    let mut failed = Vec::new();
    for (name, url) in sources {
        let t = std::time::Instant::now();
        match e.fetch_playlist(url.to_string()).await {
            Ok(p) if !p.channels.is_empty() => println!(
                "OK    {name:<18} {:>5} channels, {:>4} skipped, {:?}",
                p.channels.len(),
                p.skipped,
                t.elapsed()
            ),
            Ok(_) => {
                println!("EMPTY {name:<18} no playable channels");
                failed.push(name);
            }
            Err(err) => {
                println!("FAIL  {name:<18} {}: {err}", err.code());
                failed.push(name);
            }
        }
    }
    assert!(failed.is_empty(), "unavailable or invalid: {failed:?}");
}

// ------------------------------------------------------------------ compression and size (WP-4a)

#[tokio::test(flavor = "multi_thread")]
async fn gzip_playlist_is_decoded_and_parsed() {
    let direct = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let expected = engine()
        .fetch_playlist(direct.url("/direct.m3u"))
        .await
        .unwrap();

    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            200,
            vec![
                ("Content-Encoding".into(), "gzip".into()),
                ("Content-Type".into(), "audio/x-mpegurl".into()),
            ],
            include_bytes!("fixtures/small.m3u.gz").to_vec(),
        )
    })
    .await;

    let p = engine().fetch_playlist(srv.url("/gz.m3u")).await.unwrap();
    assert_eq!(p.channels.len(), expected.channels.len());

    let reqs = srv.requests.lock().unwrap();
    let ae = reqs[0]
        .headers
        .get("accept-encoding")
        .map(|s| s.as_str())
        .unwrap_or("");
    assert!(
        ae.contains("gzip"),
        "accept-encoding header must contain gzip, got {ae:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn gzip_bomb_is_capped_on_decoded_bytes() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            200,
            vec![
                ("Content-Encoding".into(), "gzip".into()),
                ("Content-Type".into(), "audio/x-mpegurl".into()),
            ],
            include_bytes!("fixtures/bomb-32mib.gz").to_vec(),
        )
    })
    .await;

    let started = std::time::Instant::now();
    let e1 = engine_with(1024 * 1024, Duration::from_secs(30))
        .fetch_playlist(srv.url("/bomb1.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(e1, CoreError::ResponseTooLarge { .. }),
        "expected ResponseTooLarge, got: {e1}"
    );
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "bomb took too long: {:?}",
        started.elapsed()
    );

    let e2 = engine_idle(
        16 * 1024 * 1024,
        Duration::from_secs(60),
        Duration::from_secs(20),
    )
    .fetch_playlist(srv.url("/bomb2.m3u"))
    .await
    .unwrap_err();
    assert!(
        matches!(e2, CoreError::ResponseTooLarge { .. }),
        "expected ResponseTooLarge with production cap, got: {e2}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn decoded_body_just_under_the_cap_is_accepted() {
    let srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;

    let p = engine_with(200, Duration::from_secs(30))
        .fetch_playlist(srv.url("/ok.m3u"))
        .await
        .unwrap();
    assert_eq!(p.channels.len(), 2);

    let e = engine_with(181, Duration::from_secs(30))
        .fetch_playlist(srv.url("/too_small.m3u"))
        .await
        .unwrap_err();
    assert!(
        matches!(e, CoreError::ResponseTooLarge { limit_bytes: 181 }),
        "expected ResponseTooLarge {{ limit_bytes: 181 }}, got: {e}"
    );
}

// ------------------------------------------------------------------ paced server (WP-4a)

/// The decoded content of `fixtures/t2-4mib.m3u.gz`: `#EXTM3U\r\n`, then entries until ≥ 4 MiB.
fn t2_playlist() -> Vec<u8> {
    let mut out = b"#EXTM3U\r\n".to_vec();
    let mut i = 0usize;
    while out.len() < 4 * 1024 * 1024 {
        out.extend_from_slice(
            format!("#EXTINF:-1 tvg-id=\"c{i}\" group-title=\"G{}\",Channel {i}\r\nhttps://s.example/live/{i}.m3u8\r\n", i % 20)
                .as_bytes(),
        );
        i += 1;
    }
    out
}
const T2_GZ: &[u8] = include_bytes!("fixtures/t2-4mib.m3u.gz");
const T2_CHANNELS: usize = 44_737;

/// How the paced server answers.
#[derive(Clone)]
struct Paced {
    /// Identity body (sent when the client does not accept gzip, or no gzip body is set).
    plain: Option<Vec<u8>>,
    /// Pre-compressed body, sent with `Content-Encoding: gzip` when `Accept-Encoding` contains `gzip`.
    gzip: Option<Vec<u8>>,
    /// Body bytes per second (≥ 1).
    bytes_per_sec: u64,
    /// After this many body bytes: `Some((n, true))` stop writing and keep the socket open for 300 s
    /// (stall); `Some((n, false))` close the connection (network drop).
    cut_after: Option<(usize, bool)>,
    /// Extra response headers.
    headers: Vec<(String, String)>,
    /// Status code (200 normally).
    status: u16,
}

impl Default for Paced {
    fn default() -> Self {
        Self {
            plain: None,
            gzip: None,
            bytes_per_sec: 64_000,
            cut_after: None,
            headers: Vec::new(),
            status: 200,
        }
    }
}

struct PacedServer {
    base: String,
    hits: Arc<std::sync::atomic::AtomicUsize>,
    /// Lower-cased request headers of every request, in order.
    requests: Arc<Mutex<Vec<HashMap<String, String>>>>,
}

impl PacedServer {
    fn url(&self, path: &str) -> String {
        format!("{}{}", self.base, path)
    }
}

async fn serve_paced(
    mut stream: tokio::net::TcpStream,
    p: Paced,
    hits: Arc<std::sync::atomic::AtomicUsize>,
    requests: Arc<Mutex<Vec<HashMap<String, String>>>>,
) {
    let mut buf = Vec::new();
    let mut tmp = [0u8; 4096];
    let header_end = loop {
        let n = match stream.read(&mut tmp).await {
            Ok(0) | Err(_) => return,
            Ok(n) => n,
        };
        buf.extend_from_slice(&tmp[..n]);
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i + 4;
        }
        if buf.len() > 64 * 1024 {
            return;
        }
    };

    let head = String::from_utf8_lossy(&buf[..header_end]);
    let headers: HashMap<String, String> = head
        .lines()
        .filter_map(|l| l.split_once(':'))
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string()))
        .collect();

    hits.fetch_add(1, Ordering::SeqCst);
    requests.lock().unwrap().push(headers.clone());

    let accept_encoding = headers
        .get("accept-encoding")
        .map(|s| s.as_str())
        .unwrap_or("");
    let (status, extra_headers, body) = match (p.gzip, p.plain) {
        (Some(gz), _) if accept_encoding.contains("gzip") => {
            let mut hdrs = p.headers;
            hdrs.push(("Content-Encoding".to_string(), "gzip".to_string()));
            (p.status, hdrs, gz)
        }
        (_, Some(plain)) => (p.status, p.headers, plain),
        (_, None) => (406, p.headers, Vec::new()),
    };

    let mut resp_head = format!(
        "HTTP/1.1 {status} X\r\nContent-Length: {}\r\nContent-Type: audio/x-mpegurl\r\nConnection: close\r\n",
        body.len()
    );
    for (k, v) in &extra_headers {
        resp_head.push_str(&format!("{k}: {v}\r\n"));
    }
    resp_head.push_str("\r\n");

    if stream.write_all(resp_head.as_bytes()).await.is_err() {
        return;
    }

    let mut written = 0usize;
    if let Some((cut_at, stall)) = p.cut_after {
        if written >= cut_at {
            if stall {
                tokio::time::sleep(Duration::from_secs(300)).await;
            }
            return;
        }
    }

    for chunk in body.chunks(1024) {
        let piece = if let Some((cut_at, _)) = p.cut_after {
            let to_take = cut_at.saturating_sub(written).min(chunk.len());
            &chunk[..to_take]
        } else {
            chunk
        };

        if !piece.is_empty() {
            if stream.write_all(piece).await.is_err() {
                return;
            }
            written += piece.len();
            if let Some(micros) = ((piece.len() as u64) * 1_000_000).checked_div(p.bytes_per_sec) {
                tokio::time::sleep(Duration::from_micros(micros)).await;
            }
        }

        if let Some((cut_at, stall)) = p.cut_after {
            if written >= cut_at {
                if stall {
                    tokio::time::sleep(Duration::from_secs(300)).await;
                }
                return;
            }
        }
    }

    let _ = stream.shutdown().await;
}

async fn paced_server(ip: &str, p: Paced) -> PacedServer {
    let listener = TcpListener::bind(format!("{ip}:0")).await.unwrap();
    let addr = listener.local_addr().unwrap();
    let hits = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let requests = Arc::new(Mutex::new(Vec::new()));
    let base = format!("http://{addr}");
    let (h, r) = (hits.clone(), requests.clone());
    tokio::spawn(async move {
        while let Ok((stream, _)) = listener.accept().await {
            let (p, h, r) = (p.clone(), h.clone(), r.clone());
            tokio::spawn(async move {
                serve_paced(stream, p, h, r).await;
            });
        }
    });
    PacedServer {
        base,
        hits,
        requests,
    }
}

/// Production playlist limits (defaults), loopback test policy only.
fn measuring_engine() -> Engine {
    let mut cfg = EngineConfig {
        playlist: PlaylistConfig {
            policy: PublicPolicy {
                allow_loopback: true,
                ..PublicPolicy::strict()
            },
            ..PlaylistConfig::default()
        },
        ..EngineConfig::default()
    };
    cfg.dlna.policy.allow_loopback = true;
    Engine::new(cfg).unwrap()
}

async fn measure(label: &str, url: String) -> (std::time::Duration, Result<usize, CoreError>) {
    let started = std::time::Instant::now();
    let r = measuring_engine()
        .fetch_playlist(url)
        .await
        .map(|p| p.channels.len());
    let took = started.elapsed();
    match &r {
        Ok(n) => println!("{label}: OK {n} channels in {} ms", took.as_millis()),
        Err(e) => println!(
            "{label}: ERR code={} '{e}' after {} ms",
            e.code(),
            took.as_millis()
        ),
    }
    (took, r)
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "WP-4a throttled measurement; run explicitly"]
async fn t1_128kbps_1mib_plain() {
    let full = t2_playlist();
    let limit = 1024 * 1024;
    let cut_pos = full[..limit]
        .iter()
        .rposition(|&b| b == b'\n')
        .map(|p| p + 1)
        .unwrap_or(limit);
    let plain = full[..cut_pos].to_vec();
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(plain),
            bytes_per_sec: 16_000,
            ..Paced::default()
        },
    )
    .await;
    let _ = measure("t1_128kbps_1mib_plain", srv.url("/t1.m3u")).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "WP-4a throttled measurement; run explicitly"]
async fn t2a_512kbps_4mib_plain() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            ..Paced::default()
        },
    )
    .await;
    let (_, r) = measure("t2a_512kbps_4mib_plain", srv.url("/t2a.m3u")).await;
    if let Ok(n) = r {
        assert_eq!(n, T2_CHANNELS);
    }
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "WP-4a throttled measurement; run explicitly"]
async fn t2b_512kbps_4mib_gzip_offered() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            gzip: Some(T2_GZ.to_vec()),
            bytes_per_sec: 64_000,
            ..Paced::default()
        },
    )
    .await;
    let (_, r) = measure("t2b_512kbps_4mib_gzip_offered", srv.url("/t2b.m3u")).await;
    let reqs = srv.requests.lock().unwrap();
    let ae = reqs
        .first()
        .and_then(|h| h.get("accept-encoding"))
        .map(|s| s.as_str());
    println!("t2b_512kbps_4mib_gzip_offered: accept-encoding = {:?}", ae);
    if let Ok(n) = r {
        assert_eq!(n, T2_CHANNELS);
    }
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "WP-4a throttled measurement; run explicitly"]
async fn t3_headers_then_stall() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            cut_after: Some((0, true)),
            ..Paced::default()
        },
    )
    .await;
    let _ = measure("t3_headers_then_stall", srv.url("/t3.m3u")).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "WP-4a throttled measurement; run explicitly"]
async fn t4_drop_mid_body_then_retry() {
    let srv_a = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            cut_after: Some((512 * 1024, false)),
            ..Paced::default()
        },
    )
    .await;
    let (_, r_a) = measure(
        "t4_drop_mid_body_then_retry (server A)",
        srv_a.url("/t4_a.m3u"),
    )
    .await;
    assert!(r_a.is_err(), "expected server A to error, got {r_a:?}");
    assert_eq!(srv_a.hits.load(Ordering::SeqCst), 1);

    let srv_b = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(M3U.as_bytes().to_vec()),
            bytes_per_sec: 64_000,
            ..Paced::default()
        },
    )
    .await;
    let (_, r_b) = measure(
        "t4_drop_mid_body_then_retry (server B)",
        srv_b.url("/t4_b.m3u"),
    )
    .await;
    assert!(r_b.is_ok(), "expected server B to succeed, got {r_b:?}");
}

// ------------------------------------------------------------------ timeouts (WP-4a)

#[tokio::test(flavor = "multi_thread")]
async fn headers_then_stall_fails_at_read_idle() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            cut_after: Some((0, true)),
            ..Paced::default()
        },
    )
    .await;

    let started = std::time::Instant::now();
    let err = engine_idle(
        16 * 1024 * 1024,
        Duration::from_secs(30),
        Duration::from_millis(500),
    )
    .fetch_playlist(srv.url("/stall.m3u"))
    .await
    .unwrap_err();
    let elapsed = started.elapsed();

    assert!(matches!(err, CoreError::Timeout { .. }), "{err}");
    assert!(
        elapsed >= Duration::from_millis(400),
        "elapsed was {elapsed:?}"
    );
    assert!(
        elapsed < Duration::from_millis(1500),
        "elapsed was {elapsed:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn stall_mid_body_fails_at_read_idle() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            cut_after: Some((8 * 1024, true)),
            ..Paced::default()
        },
    )
    .await;

    let started = std::time::Instant::now();
    let err = engine_idle(
        16 * 1024 * 1024,
        Duration::from_secs(30),
        Duration::from_millis(500),
    )
    .fetch_playlist(srv.url("/stall_mid.m3u"))
    .await
    .unwrap_err();
    let elapsed = started.elapsed();

    assert!(matches!(err, CoreError::Timeout { .. }), "{err}");
    assert!(
        elapsed < Duration::from_millis(2000),
        "elapsed was {elapsed:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn slow_but_steady_body_outlives_read_idle() {
    let full = t2_playlist();
    let limit = 24 * 1024;
    let cut_pos = full[..limit]
        .iter()
        .rposition(|&b| b == b'\n')
        .map(|p| p + 1)
        .unwrap_or(limit);
    let plain = full[..cut_pos].to_vec();

    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(plain),
            bytes_per_sec: 12_000,
            ..Paced::default()
        },
    )
    .await;

    let p = engine_idle(
        16 * 1024 * 1024,
        Duration::from_secs(30),
        Duration::from_millis(500),
    )
    .fetch_playlist(srv.url("/steady.m3u"))
    .await
    .unwrap();
    assert!(!p.channels.is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn ceiling_stops_an_endless_trickle() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 2_000,
            ..Paced::default()
        },
    )
    .await;

    let started = std::time::Instant::now();
    let err = engine_idle(
        16 * 1024 * 1024,
        Duration::from_millis(1500),
        Duration::from_secs(1),
    )
    .fetch_playlist(srv.url("/trickle.m3u"))
    .await
    .unwrap_err();
    let elapsed = started.elapsed();

    assert!(matches!(err, CoreError::Timeout { .. }), "{err}");
    // It must be the overall ceiling that fired, not the 1 s no-data timer.
    assert!(
        matches!(err, CoreError::Timeout { after, .. } if after == Duration::from_millis(1500)),
        "{err}"
    );
    assert!(
        elapsed >= Duration::from_millis(1400),
        "elapsed was {elapsed:?}"
    );
    assert!(
        elapsed < Duration::from_millis(2500),
        "elapsed was {elapsed:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn production_playlist_defaults() {
    let cfg = PlaylistConfig::default();
    assert_eq!(cfg.max_bytes, 16 * 1024 * 1024);
    assert_eq!(cfg.timeout, Duration::from_secs(180));
    assert_eq!(cfg.read_idle, Duration::from_secs(20));
    assert_eq!(cfg.policy, PublicPolicy::strict());
}

// ------------------------------------------------------------------ WP-4b part 3t tests: playlist fetch handle

use zinc_core::{FetchOutcome, FetchStage, Validators};

fn validators(etag: &str, lm: &str) -> Validators {
    Validators {
        etag: Some(etag.to_string()),
        last_modified: Some(lm.to_string()),
    }
}

// ------------------------------------------------------------------ Fetch API basics

#[tokio::test(flavor = "multi_thread")]
async fn fetch_handle_returns_playlist_with_validators() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            200,
            vec![
                ("Content-Type".into(), "audio/x-mpegurl".into()),
                ("ETag".into(), "\"v1\"".into()),
                (
                    "Last-Modified".into(),
                    "Wed, 21 Oct 2015 07:28:00 GMT".into(),
                ),
            ],
            M3U.as_bytes().to_vec(),
        )
    })
    .await;
    let e = engine();
    let expected = e.fetch_playlist(srv.url("/direct.m3u")).await.unwrap();

    let handle = e.start_playlist_fetch(srv.url("/fetch.m3u"), None).unwrap();
    let outcome = handle.result().await.unwrap();
    match outcome {
        FetchOutcome::Fetched {
            playlist,
            validators,
        } => {
            assert_eq!(playlist.channels, expected.channels);
            assert_eq!(validators.etag.as_deref(), Some("\"v1\""));
            assert_eq!(
                validators.last_modified.as_deref(),
                Some("Wed, 21 Oct 2015 07:28:00 GMT")
            );
        }
        FetchOutcome::NotModified { .. } => panic!("expected Fetched outcome"),
    }
    let prog = handle.progress();
    assert_eq!(prog.stage, FetchStage::Done);
    assert_eq!(prog.channels as usize, expected.channels.len());
}

#[tokio::test(flavor = "multi_thread")]
async fn fetch_handle_large_playlist_matches_fetch_playlist() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 50_000_000,
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let expected = e.fetch_playlist(srv.url("/direct.m3u")).await.unwrap();
    let handle = e
        .start_playlist_fetch(srv.url("/handle.m3u"), None)
        .unwrap();
    let outcome = handle.result().await.unwrap();
    let playlist = match outcome {
        FetchOutcome::Fetched { playlist, .. } => playlist,
        FetchOutcome::NotModified { .. } => panic!("expected Fetched"),
    };
    assert_eq!(playlist.channels.len(), T2_CHANNELS);
    assert_eq!(playlist.channels, expected.channels);
}

#[tokio::test(flavor = "multi_thread")]
async fn fetch_handle_gzip_streams_and_reports_no_total() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            gzip: Some(T2_GZ.to_vec()),
            bytes_per_sec: 100_000,
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let handle = e.start_playlist_fetch(srv.url("/gz.m3u"), None).unwrap();
    let started = std::time::Instant::now();
    let mut last_bytes = 0u64;
    while handle.progress().stage != FetchStage::Done {
        let p = handle.progress();
        assert_eq!(p.bytes_total, None, "gzip must report no total");
        assert!(
            p.bytes_received >= last_bytes,
            "bytes_received must be non-decreasing: {} < {}",
            p.bytes_received,
            last_bytes
        );
        last_bytes = p.bytes_received;
        tokio::time::sleep(Duration::from_millis(20)).await;
        assert!(
            started.elapsed() < Duration::from_secs(8),
            "download timed out"
        );
    }
    let final_p = handle.progress();
    assert_eq!(final_p.bytes_total, None);
    assert!(final_p.bytes_received >= last_bytes);

    let outcome = handle.result().await.unwrap();
    match outcome {
        FetchOutcome::Fetched { playlist, .. } => {
            assert_eq!(playlist.channels.len(), T2_CHANNELS);
        }
        FetchOutcome::NotModified { .. } => panic!("expected Fetched"),
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn progress_is_monotonic_and_reaches_done() {
    let mut body = b"#EXTM3U\r\n".to_vec();
    let mut i = 0usize;
    while body.len() < 200 * 1024 {
        body.extend_from_slice(
            format!("#EXTINF:-1,Channel {i}\r\nhttps://s.example/{i}.m3u8\r\n").as_bytes(),
        );
        i += 1;
    }
    let body_len = body.len() as u64;

    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(body),
            bytes_per_sec: 400_000,
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let handle = e
        .start_playlist_fetch(srv.url("/monotonic.m3u"), None)
        .unwrap();

    let stage_rank = |s: FetchStage| -> u8 {
        match s {
            FetchStage::Connecting => 0,
            FetchStage::Downloading => 1,
            FetchStage::Reading => 2,
            FetchStage::Done => 3,
        }
    };

    let started = std::time::Instant::now();
    let mut last_rank = 0u8;
    let mut last_bytes = 0u64;
    loop {
        let p = handle.progress();
        let rank = stage_rank(p.stage);
        assert!(
            rank >= last_rank,
            "stage order must never go backwards: {rank} < {last_rank}"
        );
        last_rank = rank;

        assert!(
            p.bytes_received >= last_bytes,
            "bytes_received must be non-decreasing: {} < {}",
            p.bytes_received,
            last_bytes
        );
        last_bytes = p.bytes_received;

        if rank >= stage_rank(FetchStage::Downloading) {
            assert_eq!(
                p.bytes_total,
                Some(body_len),
                "bytes_total must be Some(len) once Downloading"
            );
        }

        if p.stage == FetchStage::Done {
            break;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
        assert!(started.elapsed() < Duration::from_secs(8), "timed out");
    }

    let final_p = handle.progress();
    assert_eq!(final_p.stage, FetchStage::Done);
    assert_eq!(final_p.bytes_received, body_len);
    assert_eq!(final_p.bytes_total, Some(body_len));

    let outcome = handle.result().await.unwrap();
    assert!(matches!(outcome, FetchOutcome::Fetched { .. }));
}

// ------------------------------------------------------------------ HTTP 304

#[tokio::test(flavor = "multi_thread")]
async fn conditional_fetch_304_is_not_modified() {
    const LM: &str = "Wed, 21 Oct 2015 07:28:00 GMT";
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(304, vec![("ETag".into(), "\"v2\"".into())], Vec::new())
    })
    .await;
    let e = engine();
    let handle = e
        .start_playlist_fetch(srv.url("/p.m3u"), Some(validators("\"v1\"", LM)))
        .unwrap();
    let outcome = handle.result().await.unwrap();
    match outcome {
        FetchOutcome::NotModified { validators: v } => {
            assert_eq!(v.etag.as_deref(), Some("\"v2\""));
            assert_eq!(v.last_modified.as_deref(), Some(LM));
        }
        FetchOutcome::Fetched { .. } => panic!("expected NotModified, got Fetched"),
    }
    let reqs = srv.requests.lock().unwrap();
    assert_eq!(reqs.len(), 1);
    assert_eq!(
        reqs[0].headers.get("if-none-match").map(String::as_str),
        Some("\"v1\"")
    );
    assert_eq!(
        reqs[0].headers.get("if-modified-since").map(String::as_str),
        Some(LM)
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn unconditional_fetch_still_refuses_304() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(304, vec![("ETag".into(), "\"v2\"".into())], Vec::new())
    })
    .await;
    let e = engine();
    let handle = e.start_playlist_fetch(srv.url("/p.m3u"), None).unwrap();
    let err = handle.result().await.unwrap_err();
    assert!(
        matches!(err, CoreError::InvalidEndpoint { .. }),
        "expected InvalidEndpoint, got: {err:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn conditional_fetch_after_redirect_reaches_304() {
    const LM: &str = "Wed, 21 Oct 2015 07:28:00 GMT";
    let target = HttpServer::start("127.0.0.2", |_| {
        Resp::Full(304, vec![("ETag".into(), "\"v2\"".into())], Vec::new())
    })
    .await;
    let target_url = target.url("/final.m3u");

    let srv = HttpServer::start("127.0.0.1", {
        let target_url = target_url.clone();
        move |_| {
            Resp::Full(
                302,
                vec![("Location".into(), target_url.clone())],
                Vec::new(),
            )
        }
    })
    .await;

    let e = engine();
    let handle = e
        .start_playlist_fetch(srv.url("/r.m3u"), Some(validators("\"v1\"", LM)))
        .unwrap();
    let outcome = handle.result().await.unwrap();
    match outcome {
        FetchOutcome::NotModified { validators: v } => {
            assert_eq!(v.etag.as_deref(), Some("\"v2\""));
            assert_eq!(v.last_modified.as_deref(), Some(LM));
        }
        FetchOutcome::Fetched { .. } => panic!("expected NotModified, got Fetched"),
    }
    let target_reqs = target.requests.lock().unwrap();
    assert_eq!(target_reqs.len(), 1);
    assert_eq!(
        target_reqs[0]
            .headers
            .get("if-none-match")
            .map(String::as_str),
        Some("\"v1\"")
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn conditional_fetch_200_replaces_validators() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            200,
            vec![
                ("Content-Type".into(), "audio/x-mpegurl".into()),
                ("ETag".into(), "\"v3\"".into()),
            ],
            M3U.as_bytes().to_vec(),
        )
    })
    .await;
    let e = engine();
    let handle = e
        .start_playlist_fetch(
            srv.url("/p.m3u"),
            Some(validators("\"v1\"", "Wed, 21 Oct 2015 07:28:00 GMT")),
        )
        .unwrap();
    let outcome = handle.result().await.unwrap();
    match outcome {
        FetchOutcome::Fetched {
            playlist,
            validators,
        } => {
            assert_eq!(playlist.channels.len(), 2);
            assert_eq!(validators.etag.as_deref(), Some("\"v3\""));
            assert_eq!(validators.last_modified, None);
        }
        FetchOutcome::NotModified { .. } => panic!("expected Fetched, got NotModified"),
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn injected_validators_are_not_sent() {
    let srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let e = engine();
    let evil_validators = Validators {
        etag: Some("a\r\nX-Evil: 1".to_string()),
        last_modified: None,
    };
    let handle = e
        .start_playlist_fetch(srv.url("/p.m3u"), Some(evil_validators))
        .unwrap();
    let outcome = handle.result().await.unwrap();
    assert!(matches!(outcome, FetchOutcome::Fetched { .. }));

    let reqs = srv.requests.lock().unwrap();
    assert_eq!(reqs.len(), 1);
    assert!(
        !reqs[0].headers.contains_key("if-none-match"),
        "must not send header if-none-match"
    );
    assert!(
        !reqs[0].headers.contains_key("x-evil"),
        "must not inject header x-evil"
    );
}

// ------------------------------------------------------------------ Cancellation

#[tokio::test(flavor = "multi_thread")]
async fn cancel_while_connecting() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Delayed(Duration::from_secs(10), Box::new(ok(M3U)))
    })
    .await;
    let e = engine();
    let handle = e.start_playlist_fetch(srv.url("/slow.m3u"), None).unwrap();
    tokio::time::sleep(Duration::from_millis(100)).await;
    handle.cancel();

    let started = std::time::Instant::now();
    let res = handle.result().await;
    assert!(
        started.elapsed() < Duration::from_millis(500),
        "result took too long: {:?}",
        started.elapsed()
    );
    assert_eq!(res.unwrap_err(), CoreError::OperationCancelled);

    let deadline = std::time::Instant::now() + Duration::from_secs(2);
    while srv.client_aborts.load(Ordering::SeqCst) == 0 {
        assert!(
            std::time::Instant::now() < deadline,
            "connection was not closed after cancellation"
        );
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn cancel_while_downloading() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let handle = e
        .start_playlist_fetch(srv.url("/cancel.m3u"), None)
        .unwrap();
    let started = std::time::Instant::now();
    loop {
        let p = handle.progress();
        if p.stage == FetchStage::Downloading && p.bytes_received > 0 {
            break;
        }
        assert!(
            started.elapsed() < Duration::from_secs(3),
            "timed out waiting for Downloading"
        );
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    handle.cancel();

    let res_start = std::time::Instant::now();
    let res = handle.result().await;
    assert!(
        res_start.elapsed() < Duration::from_millis(500),
        "result took too long: {:?}",
        res_start.elapsed()
    );
    assert_eq!(res.unwrap_err(), CoreError::OperationCancelled);

    let snap1 = handle.progress();
    tokio::time::sleep(Duration::from_millis(300)).await;
    let snap2 = handle.progress();
    assert_eq!(
        snap1, snap2,
        "progress must not change after cancellation: {snap1:?} vs {snap2:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn dropping_the_handle_cancels() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 16_000,
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let handle = e.start_playlist_fetch(srv.url("/slow.m3u"), None).unwrap();
    let started = std::time::Instant::now();
    loop {
        let p = handle.progress();
        if p.stage == FetchStage::Downloading && p.bytes_received > 0 {
            break;
        }
        assert!(
            started.elapsed() < Duration::from_secs(3),
            "timed out waiting for Downloading"
        );
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    drop(handle);

    // Verify a fresh request succeeds and the engine remains operational without panic
    let quick_srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let fresh = e
        .start_playlist_fetch(quick_srv.url("/quick.m3u"), None)
        .unwrap();
    let outcome = fresh.result().await.unwrap();
    assert!(matches!(outcome, FetchOutcome::Fetched { .. }));
    assert!(started.elapsed() < Duration::from_secs(5));
}

#[tokio::test(flavor = "multi_thread")]
async fn result_twice_is_cancelled() {
    let srv = HttpServer::start("127.0.0.1", |_| ok(M3U)).await;
    let e = engine();
    let handle = e.start_playlist_fetch(srv.url("/p.m3u"), None).unwrap();
    let first = handle.result().await;
    assert!(matches!(first, Ok(FetchOutcome::Fetched { .. })));
    let second = handle.result().await;
    assert_eq!(second.unwrap_err(), CoreError::OperationCancelled);
}

// ------------------------------------------------------------------ Interrupted / limits

#[tokio::test(flavor = "multi_thread")]
async fn drop_mid_body_is_source_unavailable_without_partial() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 1_000_000,
            cut_after: Some((512 * 1024, false)),
            ..Paced::default()
        },
    )
    .await;
    let e = measuring_engine();
    let handle = e.start_playlist_fetch(srv.url("/drop.m3u"), None).unwrap();
    let err = handle.result().await.unwrap_err();
    assert!(
        matches!(err, CoreError::SourceUnavailable { .. }),
        "expected SourceUnavailable, got {err:?}"
    );
    assert_eq!(err.code(), "source_unavailable");
}

#[tokio::test(flavor = "multi_thread")]
async fn stall_mid_body_hits_read_idle() {
    let srv = paced_server(
        "127.0.0.1",
        Paced {
            plain: Some(t2_playlist()),
            bytes_per_sec: 64_000,
            cut_after: Some((8 * 1024, true)),
            ..Paced::default()
        },
    )
    .await;
    let started = std::time::Instant::now();
    let e = engine_idle(
        16 * 1024 * 1024,
        Duration::from_secs(30),
        Duration::from_millis(500),
    );
    let handle = e.start_playlist_fetch(srv.url("/stall.m3u"), None).unwrap();
    let err = handle.result().await.unwrap_err();
    let elapsed = started.elapsed();
    assert!(
        matches!(err, CoreError::Timeout { .. }),
        "expected Timeout, got {err:?}"
    );
    assert_eq!(err.code(), "timeout");
    assert!(
        elapsed < Duration::from_millis(2000),
        "elapsed was {elapsed:?}"
    );
    assert!(
        elapsed >= Duration::from_millis(400),
        "elapsed was {elapsed:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn gzip_bomb_capped_in_streaming_path() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            200,
            vec![
                ("Content-Encoding".into(), "gzip".into()),
                ("Content-Type".into(), "audio/x-mpegurl".into()),
            ],
            include_bytes!("fixtures/bomb-32mib.gz").to_vec(),
        )
    })
    .await;
    let started = std::time::Instant::now();
    let e = engine_with(1024 * 1024, Duration::from_secs(30));
    let handle = e.start_playlist_fetch(srv.url("/bomb.m3u"), None).unwrap();
    let err = handle.result().await.unwrap_err();
    assert!(
        matches!(err, CoreError::ResponseTooLarge { .. }),
        "expected ResponseTooLarge, got: {err:?}"
    );
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "bomb took too long: {:?}",
        started.elapsed()
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn restricted_redirect_refused_in_streaming_path() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(
            302,
            vec![("Location".into(), "https://10.0.0.1/x.m3u".into())],
            Vec::new(),
        )
    })
    .await;
    let e = engine();

    // validators None
    let handle_none = e
        .start_playlist_fetch(srv.url("/r_none.m3u"), None)
        .unwrap();
    let err_none = handle_none.result().await.unwrap_err();
    assert!(
        matches!(err_none, CoreError::InvalidEndpoint { .. }),
        "expected InvalidEndpoint for None, got: {err_none:?}"
    );

    // validators Some
    let handle_some = e
        .start_playlist_fetch(
            srv.url("/r_some.m3u"),
            Some(validators("\"v1\"", "Wed, 21 Oct 2015 07:28:00 GMT")),
        )
        .unwrap();
    let err_some = handle_some.result().await.unwrap_err();
    assert!(
        matches!(err_some, CoreError::InvalidEndpoint { .. }),
        "expected InvalidEndpoint for Some, got: {err_some:?}"
    );
}

#[tokio::test(flavor = "multi_thread")]
async fn invalid_playlist_in_streaming_path() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        ok("<!DOCTYPE html><html><body>Moved or Not Found</body></html>")
    })
    .await;
    let e = engine();
    let handle = e.start_playlist_fetch(srv.url("/html.m3u"), None).unwrap();
    let err = handle.result().await.unwrap_err();
    assert!(
        matches!(err, CoreError::InvalidPlaylist { .. }),
        "expected InvalidPlaylist, got: {err:?}"
    );
    assert_eq!(err.code(), "invalid_playlist");
}
