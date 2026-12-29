//! SSDP discovery regression tests using a unicast SSDP responder.

mod common;

use common::*;
use std::net::Ipv4Addr;
use std::time::Duration;
use zinc_core::{Engine, EngineEvent};

async fn collect_until_idle(sub: &zinc_core::EventSubscription) -> Vec<EngineEvent> {
    let mut out = Vec::new();
    while let Ok(Some(ev)) = tokio::time::timeout(Duration::from_millis(300), sub.next()).await {
        out.push(ev);
    }
    out
}

/// A responder whose LOCATION points at another host is rejected. The legitimate renderer
/// is discovered, and its control endpoints stay bound to its own address.
#[tokio::test]
async fn location_must_match_ssdp_source() {
    let renderer = MockRenderer::start("127.0.0.1", UDN).await;
    let victim = HttpServer::start("127.0.0.2", |_| {
        ok_xml(description("uuid:victim-1", "/avt"))
    })
    .await;
    let ssdp = SsdpResponder::start(vec![
        // Legitimate: datagram from 127.0.0.1 advertising 127.0.0.1.
        SsdpAnswer {
            from_ip: "127.0.0.1".into(),
            location: renderer.location(),
            udn: UDN.into(),
        },
        // Spoofed: datagram from 127.0.0.1 advertising a different host (SSRF attempt).
        SsdpAnswer {
            from_ip: "127.0.0.1".into(),
            location: victim.url("/desc.xml"),
            udn: "uuid:victim-1".into(),
        },
    ])
    .await;

    let engine = Engine::new(test_config(Some(ssdp.addr))).unwrap();
    let sub = engine.subscribe();
    let found = engine.scan(Duration::from_millis(600)).await.unwrap();

    assert_eq!(found.len(), 1, "{found:?}");
    assert_eq!(found[0].id, UDN);
    assert_eq!(found[0].address, Ipv4Addr::LOCALHOST);
    assert_eq!(
        victim.hits(),
        0,
        "the spoofed LOCATION must never be fetched"
    );
    assert!(
        ssdp.searches.load(std::sync::atomic::Ordering::SeqCst) >= 2,
        "M-SEARCH is retransmitted"
    );

    let events = collect_until_idle(&sub).await;
    assert!(events
        .iter()
        .any(|e| matches!(e, EngineEvent::RendererDiscovered(i) if i.id == UDN)));
    assert!(
        events
            .iter()
            .any(|e| matches!(e, EngineEvent::RendererRejected { .. })),
        "{events:?}"
    );
    engine.shutdown();
}

/// Regression for review probe P4: the same UDN announced from a second host while the first
/// is live is a conflict. The trusted endpoint is kept, including for the selected session.
#[tokio::test]
async fn duplicate_udn_from_different_source_is_a_conflict() {
    let real = MockRenderer::start("127.0.0.1", UDN).await;
    let impostor = MockRenderer::start("127.0.0.3", UDN).await;
    let ssdp = SsdpResponder::start(vec![SsdpAnswer {
        from_ip: "127.0.0.1".into(),
        location: real.location(),
        udn: UDN.into(),
    }])
    .await;
    let engine = Engine::new(test_config(Some(ssdp.addr))).unwrap();
    engine.scan(Duration::from_millis(400)).await.unwrap();
    engine.select_renderer(UDN.into()).await.unwrap();

    let sub = engine.subscribe();
    let e = engine.add_renderer(impostor.location()).await.unwrap_err();
    assert!(
        matches!(e, zinc_core::CoreError::InvalidDevice { .. }),
        "{e}"
    );
    let events = collect_until_idle(&sub).await;
    assert!(
        events.iter().any(|ev| matches!(ev, EngineEvent::RendererConflict { trusted_address, rejected_address, .. }
            if *trusted_address == Ipv4Addr::new(127, 0, 0, 1) && *rejected_address == Ipv4Addr::new(127, 0, 0, 3))),
        "{events:?}"
    );

    // Commands still go to the trusted renderer only.
    engine
        .cast("http://192.168.1.42/a.mp4".into(), None)
        .await
        .unwrap();
    assert!(real
        .http
        .actions()
        .contains(&"SetAVTransportURI".to_string()));
    assert!(
        impostor.http.actions().is_empty(),
        "impostor received commands: {:?}",
        impostor.http.actions()
    );
    assert_eq!(engine.renderers()[0].address, Ipv4Addr::LOCALHOST);
    engine.shutdown();
}

/// Continuous discovery starts, reports state, and stops.
#[tokio::test]
async fn continuous_discovery_start_stop() {
    let renderer = MockRenderer::start("127.0.0.1", UDN).await;
    let ssdp = SsdpResponder::start(vec![SsdpAnswer {
        from_ip: "127.0.0.1".into(),
        location: renderer.location(),
        udn: UDN.into(),
    }])
    .await;
    let engine = Engine::new(test_config(Some(ssdp.addr))).unwrap();
    let sub = engine.subscribe();
    engine
        .start_discovery(zinc_core::DiscoveryOptions {
            scan_duration: Duration::from_millis(300),
            interval: Duration::from_secs(60),
        })
        .unwrap();
    let mut saw_active = false;
    let mut saw_found = false;
    while let Ok(Some(ev)) = tokio::time::timeout(Duration::from_secs(3), sub.next()).await {
        match ev {
            EngineEvent::DiscoveryStateChanged { active: true } => saw_active = true,
            EngineEvent::RendererDiscovered(_) => {
                saw_found = true;
                break;
            }
            _ => {}
        }
    }
    assert!(saw_active && saw_found);
    assert!(engine.is_discovering());
    engine.stop_discovery();
    let mut saw_inactive = false;
    while let Ok(Some(ev)) = tokio::time::timeout(Duration::from_secs(2), sub.next()).await {
        if ev == (EngineEvent::DiscoveryStateChanged { active: false }) {
            saw_inactive = true;
            break;
        }
    }
    assert!(saw_inactive);
    engine.shutdown();
}

/// A TV is added by the plain number its settings show; a spoofed answer isn't followed.
#[tokio::test]
async fn a_tv_is_added_by_its_plain_address() {
    let renderer = MockRenderer::start("127.0.0.1", UDN).await;
    let victim = HttpServer::start("127.0.0.2", |_| {
        ok_xml(description("uuid:victim-1", "/avt"))
    })
    .await;
    let answer = |from_ip: &str, location: String, udn: &str| SsdpAnswer {
        from_ip: from_ip.into(),
        location,
        udn: udn.into(),
    };
    let ssdp = SsdpResponder::start(vec![
        // Another device answers for itself, and one address answers for another.
        answer("127.0.0.2", victim.url("/desc.xml"), "uuid:victim-1"),
        answer("127.0.0.1", victim.url("/desc.xml"), "uuid:victim-1"),
        answer("127.0.0.1", renderer.location(), UDN),
    ])
    .await;
    let engine = Engine::new(test_config(Some(ssdp.addr))).unwrap();
    let info = engine.add_renderer(" 127.0.0.1 ".into()).await.unwrap();
    assert_eq!(info.id, UDN);
    assert_eq!(info.address, Ipv4Addr::LOCALHOST);
    assert_eq!(engine.renderers().len(), 1);
    assert_eq!(victim.hits(), 0);
    engine.shutdown();
}

/// Nothing at that address, or an address that is on no home network.
#[tokio::test]
async fn a_plain_address_without_a_tv_says_so() {
    let ssdp = SsdpResponder::start(Vec::new()).await;
    let engine = Engine::new(test_config(Some(ssdp.addr))).unwrap();
    let e = engine.add_renderer("127.0.0.1".into()).await.unwrap_err();
    assert!(
        matches!(e, zinc_core::CoreError::RendererUnavailable { .. }),
        "{e}"
    );
    let e = engine.add_renderer("8.8.8.8".into()).await.unwrap_err();
    assert!(
        matches!(e, zinc_core::CoreError::InvalidEndpoint { .. }),
        "{e}"
    );
    engine.shutdown();
}
