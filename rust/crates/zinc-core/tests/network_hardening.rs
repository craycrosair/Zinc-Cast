//! Regression tests for redirect, oversized-response, slow-response and truncated-response
//! handling on the LAN control client (remediation F-04, review probe P3).

mod common;

use common::*;
use std::time::Duration;
use url::Url;
use zinc_core::net::http::{MAX_DESCRIPTION_BYTES, MAX_SOAP_RESPONSE_BYTES};
use zinc_core::net::{EndpointPolicy, LanHttpClient};
use zinc_core::{CoreError, Engine};

fn client() -> LanHttpClient {
    LanHttpClient::new(EndpointPolicy {
        allow_loopback: true,
    })
    .unwrap()
}

fn u(s: &str) -> Url {
    Url::parse(s).unwrap()
}

/// Review probe P3, part 1: a cross-host redirect must not be followed.
#[tokio::test]
async fn cross_host_redirect_is_refused_and_not_followed() {
    let b = HttpServer::start("127.0.0.2", |_| ok_xml(description(UDN, "/avt"))).await;
    let target = b.url("/desc.xml");
    let a = HttpServer::start("127.0.0.1", move |_| {
        Resp::Full(302, vec![("Location".into(), target.clone())], vec![])
    })
    .await;
    let e = client()
        .get(
            &u(&a.url("/desc.xml")),
            MAX_DESCRIPTION_BYTES,
            Duration::from_secs(5),
        )
        .await
        .unwrap_err();
    assert!(
        matches!(&e, CoreError::InvalidEndpoint { detail } if detail.contains("redirect")),
        "{e}"
    );
    assert_eq!(b.hits(), 0, "redirect target must never be contacted");
}

/// Same-host redirects are refused too: no documented UPnP need exists, and allowing them
/// would let a validated URL be swapped after validation.
#[tokio::test]
async fn same_host_redirect_is_refused() {
    let a = HttpServer::start("127.0.0.1", |req| {
        if req.path == "/desc.xml" {
            Resp::Full(301, vec![("Location".into(), "/real.xml".into())], vec![])
        } else {
            ok_xml(description(UDN, "/avt"))
        }
    })
    .await;
    let e = client()
        .get(
            &u(&a.url("/desc.xml")),
            MAX_DESCRIPTION_BYTES,
            Duration::from_secs(5),
        )
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }));
    assert_eq!(a.hits(), 1, "the redirect was not followed");
}

/// Review probe P3, part 2: a 48 MiB description was accepted. It is refused from
/// Content-Length before any body is read.
#[tokio::test]
async fn oversized_description_with_content_length_is_refused() {
    let a = HttpServer::start("127.0.0.1", |_| {
        Resp::Full(200, vec![], vec![b'A'; 48 * 1024 * 1024])
    })
    .await;
    let e = client()
        .get(
            &u(&a.url("/desc.xml")),
            MAX_DESCRIPTION_BYTES,
            Duration::from_secs(10),
        )
        .await
        .unwrap_err();
    assert_eq!(
        e,
        CoreError::ResponseTooLarge {
            limit_bytes: MAX_DESCRIPTION_BYTES
        }
    );
}

/// Without Content-Length (chunked), the cap is enforced while streaming.
#[tokio::test]
async fn oversized_chunked_description_is_cut_off() {
    let a = HttpServer::start("127.0.0.1", |_| Resp::Chunked {
        total: 8 * 1024 * 1024,
    })
    .await;
    let e = client()
        .get(
            &u(&a.url("/desc.xml")),
            MAX_DESCRIPTION_BYTES,
            Duration::from_secs(10),
        )
        .await
        .unwrap_err();
    assert_eq!(
        e,
        CoreError::ResponseTooLarge {
            limit_bytes: MAX_DESCRIPTION_BYTES
        }
    );
}

/// A response that exceeds the deadline fails with Timeout.
#[tokio::test]
async fn slow_response_times_out() {
    let a = HttpServer::start("127.0.0.1", |_| {
        Resp::Delayed(Duration::from_secs(30), Box::new(ok_xml("x")))
    })
    .await;
    let started = std::time::Instant::now();
    let e = client()
        .get(&u(&a.url("/slow")), 1024, Duration::from_millis(300))
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::Timeout { .. }), "{e}");
    assert!(started.elapsed() < Duration::from_secs(3));
}

/// The server closes the connection mid-body.
#[tokio::test]
async fn connection_terminated_mid_response_is_an_error() {
    let a = HttpServer::start("127.0.0.1", |_| Resp::Truncated {
        declared: 10_000,
        sent: 100,
    })
    .await;
    let e = client()
        .get(
            &u(&a.url("/d")),
            MAX_DESCRIPTION_BYTES,
            Duration::from_secs(5),
        )
        .await
        .unwrap_err();
    assert!(matches!(e, CoreError::RendererUnavailable { .. }), "{e}");
}

/// Oversized SOAP response, end to end through the engine.
#[tokio::test]
async fn oversized_soap_response_is_refused() {
    let r = MockRenderer::start("127.0.0.1", UDN).await;
    let engine = Engine::new(test_config(None)).unwrap();
    let info = engine.add_renderer(r.location()).await.unwrap();
    engine.select_renderer(info.id).await.unwrap();
    *r.script.huge_transport_info.lock().unwrap() =
        Some(usize::try_from(MAX_SOAP_RESPONSE_BYTES).unwrap() + 1);
    let e = engine.refresh_status().await.unwrap_err();
    assert_eq!(
        e,
        CoreError::ResponseTooLarge {
            limit_bytes: MAX_SOAP_RESPONSE_BYTES
        }
    );
    engine.shutdown();
}

/// A description whose AVTransport points at an unrelated host is refused during manual
/// pairing (review probe P2, end to end).
#[tokio::test]
async fn description_with_foreign_control_url_is_refused() {
    let a = HttpServer::start("127.0.0.1", |_| {
        ok_xml(description(UDN, "http://127.0.0.2:8080/avt"))
    })
    .await;
    let engine = Engine::new(test_config(None)).unwrap();
    let e = engine.add_renderer(a.url("/desc.xml")).await.unwrap_err();
    assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    assert!(engine.renderers().is_empty());
    engine.shutdown();
}

/// Manual pairing refuses host names (no DNS, which prevents rebinding) and public addresses.
#[tokio::test]
async fn manual_pairing_refuses_names_and_public_hosts() {
    let engine = Engine::new(test_config(None)).unwrap();
    for loc in [
        "http://localhost:8080/desc.xml",
        "http://8.8.8.8/desc.xml",
        "file:///etc/passwd",
    ] {
        let e = engine.add_renderer(loc.to_string()).await.unwrap_err();
        assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{loc}: {e}");
    }
    engine.shutdown();
}
