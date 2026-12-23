//! Filter lists and TV guides through the engine: download, validators, packed files, refusals.

mod common;

use common::{HttpServer, Resp};
use std::io::Write;
use zinc_core::guide::WantedChannel;
use zinc_core::net::PublicPolicy;
use zinc_core::{CoreError, Engine, EngineConfig, PlaylistConfig, Validators};

fn engine() -> Engine {
    Engine::new(EngineConfig {
        playlist: PlaylistConfig {
            policy: PublicPolicy {
                allow_loopback: true,
                ..PublicPolicy::strict()
            },
            ..PlaylistConfig::default()
        },
        ..EngineConfig::default()
    })
    .unwrap()
}

#[tokio::test(flavor = "multi_thread")]
async fn a_filter_list_is_fetched_once_and_then_only_checked() {
    let srv = HttpServer::start("127.0.0.1", |r| {
        if r.headers.get("if-none-match").map(String::as_str) == Some("\"v1\"") {
            return Resp::Full(304, vec![("ETag".into(), "\"v1\"".into())], vec![]);
        }
        Resp::Full(
            200,
            vec![("ETag".into(), "\"v1\"".into())],
            b"! Title: T\n||ads.example^\n".to_vec(),
        )
    })
    .await;
    let e = engine();
    let (text, v) = e.fetch_filter_list(srv.url("/l.txt"), None).await.unwrap();
    assert!(text.unwrap().contains("||ads.example^"));
    assert_eq!(v.etag.as_deref(), Some("\"v1\""));
    let (text, v) = e
        .fetch_filter_list(srv.url("/l.txt"), Some(v))
        .await
        .unwrap();
    assert!(text.is_none(), "the saved copy is current");
    assert_eq!(v.etag.as_deref(), Some("\"v1\""));
}

#[tokio::test(flavor = "multi_thread")]
async fn a_web_page_is_not_a_filter_list() {
    let srv = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(200, vec![], b"<html>sign in</html>".to_vec())
    })
    .await;
    let e = engine()
        .fetch_filter_list(srv.url("/l.txt"), Some(Validators::default()))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::UnsupportedMedia { .. }), "{e}");
}

#[tokio::test(flavor = "multi_thread")]
async fn a_packed_guide_is_cut_down_to_the_wanted_channel() {
    let srv = HttpServer::start("127.0.0.1", |r| {
        if r.path.starts_with("/page") {
            return Resp::Full(200, vec![], b"<html></html>".to_vec());
        }
        let xml = "<tv><programme start=\"20261223060000\" stop=\"20261223070000\" channel=\"a\"><title>A</title></programme><programme start=\"20261223060000\" stop=\"20261223070000\" channel=\"b\"><title>B</title></programme></tv>";
        let mut z = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        z.write_all(xml.as_bytes()).unwrap();
        Resp::Full(200, vec![], z.finish().unwrap())
    })
    .await;
    let e = engine();
    let wanted = || {
        vec![WantedChannel {
            tvg_id: Some("a".into()),
            name: "A".into(),
        }]
    };
    let six = 1_798_005_600_000;
    let g = e
        .fetch_guide(srv.url("/g.xml.gz"), wanted(), six, six + 3_600_000)
        .await
        .unwrap();
    assert_eq!(g.len(), 1);
    assert_eq!(g[0].programmes[0].title, "A");
    let bad = e
        .fetch_guide(srv.url("/page"), wanted(), six, six + 3_600_000)
        .await
        .unwrap_err();
    assert!(matches!(bad, CoreError::InvalidPlaylist { .. }), "{bad}");
    assert!(e
        .fetch_guide("http://example.com/g.xml".into(), wanted(), 0, 1)
        .await
        .is_err());
}
