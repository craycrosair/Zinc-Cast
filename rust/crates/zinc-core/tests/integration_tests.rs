//! Zinc Cast DLNA Integration Tests
//!
//! Validates end-to-end device registration, device-description fetching,
//! AVTransport SOAP actions (SetAVTransportURI, Play, Pause, Stop, Seek, GetTransportInfo, GetPositionInfo),
//! error handling, fault parsing, timeouts, and network failure resilience against mock UPnP servers.

use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::Mutex;
use zinc_core::discovery::{DeviceRegistry, DiscoveredDevice, DiscoveryManager};
use zinc_core::dlna::types::PlaybackState;
use zinc_core::dlna::DlnaPlayer;
use zinc_core::error::DlnaCoreError;

struct MockUpnpServer {
    pub port: u16,
    pub last_action: Arc<Mutex<Option<String>>>,
    pub last_uri: Arc<Mutex<Option<String>>>,
    pub last_seek_target: Arc<Mutex<Option<String>>>,
    pub simulate_fault: Arc<AtomicU32>,
}

impl MockUpnpServer {
    async fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();

        let last_action = Arc::new(Mutex::new(None));
        let last_uri = Arc::new(Mutex::new(None));
        let last_seek_target = Arc::new(Mutex::new(None));
        let simulate_fault = Arc::new(AtomicU32::new(0));

        let action_clone = last_action.clone();
        let uri_clone = last_uri.clone();
        let seek_clone = last_seek_target.clone();
        let fault_clone = simulate_fault.clone();

        tokio::spawn(async move {
            loop {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };

                let action_c = action_clone.clone();
                let uri_c = uri_clone.clone();
                let seek_c = seek_clone.clone();
                let fault_c = fault_clone.clone();

                tokio::spawn(async move {
                    let mut buf = vec![0u8; 8192];
                    let n = match socket.read(&mut buf).await {
                        Ok(n) if n > 0 => n,
                        _ => return,
                    };
                    let req = String::from_utf8_lossy(&buf[..n]).to_string();

                    // Check path
                    if req.starts_with("GET /desc.xml") {
                        let desc_xml = format!(
                            r#"<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <friendlyName>Mock Living Room TV</friendlyName>
    <manufacturer>MockCorp</manufacturer>
    <modelName>ZincTestDisplay</modelName>
    <UDN>uuid:mock-renderer-12345</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <controlURL>/control/avt</controlURL>
        <eventSubURL>/event/avt</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"#
                        );
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                            desc_xml.len(),
                            desc_xml
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        return;
                    }

                    if req.starts_with("POST /control/avt") {
                        // Check if fault simulation is triggered
                        let fault_code = fault_c.load(Ordering::SeqCst);
                        if fault_code != 0 {
                            let fault_xml = format!(
                                r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <s:Fault>
      <faultcode>s:Client</faultcode>
      <faultstring>UPnPError</faultstring>
      <detail>
        <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
          <errorCode>{}</errorCode>
          <errorDescription>Simulated UPnP Error</errorDescription>
        </UPnPError>
      </detail>
    </s:Fault>
  </s:Body>
</s:Envelope>"#,
                                fault_code
                            );
                            let resp = format!(
                                "HTTP/1.1 500 Internal Server Error\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                                fault_xml.len(),
                                fault_xml
                            );
                            let _ = socket.write_all(resp.as_bytes()).await;
                            return;
                        }

                        // Extract SOAPACTION header
                        let soapaction = req
                            .lines()
                            .find(|l| l.to_ascii_uppercase().starts_with("SOAPACTION:"))
                            .map(|l| l.to_string())
                            .unwrap_or_default();

                        let mut body_resp = String::new();

                        if soapaction.contains("SetAVTransportURI") {
                            *action_c.lock().await = Some("SetAVTransportURI".into());
                            // Extract CurrentURI
                            if let Some(start) = req.find("<CurrentURI>") {
                                if let Some(end) = req[start..].find("</CurrentURI>") {
                                    let raw_u = &req[start + 12..start + end];
                                    *uri_c.lock().await = Some(raw_u.replace("&amp;", "&"));
                                }
                            }
                            body_resp = r#"<u:SetAVTransportURIResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#.into();
                        } else if soapaction.contains("Play") {
                            *action_c.lock().await = Some("Play".into());
                            body_resp = r#"<u:PlayResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#.into();
                        } else if soapaction.contains("Pause") {
                            *action_c.lock().await = Some("Pause".into());
                            body_resp = r#"<u:PauseResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#.into();
                        } else if soapaction.contains("Stop") {
                            *action_c.lock().await = Some("Stop".into());
                            body_resp = r#"<u:StopResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#.into();
                        } else if soapaction.contains("Seek") {
                            *action_c.lock().await = Some("Seek".into());
                            if let Some(start) = req.find("<Target>") {
                                if let Some(end) = req[start..].find("</Target>") {
                                    let target = &req[start + 8..start + end];
                                    *seek_c.lock().await = Some(target.to_string());
                                }
                            }
                            body_resp = r#"<u:SeekResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#.into();
                        } else if soapaction.contains("GetTransportInfo") {
                            *action_c.lock().await = Some("GetTransportInfo".into());
                            body_resp = r#"<u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
  <CurrentTransportState>PLAYING</CurrentTransportState>
  <CurrentTransportStatus>OK</CurrentTransportStatus>
  <CurrentSpeed>1</CurrentSpeed>
</u:GetTransportInfoResponse>"#.into();
                        } else if soapaction.contains("GetPositionInfo") {
                            *action_c.lock().await = Some("GetPositionInfo".into());
                            body_resp = r#"<u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
  <Track>1</Track>
  <TrackDuration>00:10:00</TrackDuration>
  <TrackURI>http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4</TrackURI>
  <RelTime>00:02:30</RelTime>
</u:GetPositionInfoResponse>"#.into();
                        }

                        let envelope = format!(
                            r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>{body_resp}</s:Body></s:Envelope>"#
                        );
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                            envelope.len(),
                            envelope
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        return;
                    }

                    // 404 for other endpoints
                    let _ = socket.write_all(b"HTTP/1.1 404 Not Found\r\n\r\n").await;
                });
            }
        });

        Self {
            port,
            last_action,
            last_uri,
            last_seek_target,
            simulate_fault,
        }
    }
}

#[tokio::test]
async fn test_device_description_fetch_and_parse() {
    let server = MockUpnpServer::start().await;
    let registry = Arc::new(DeviceRegistry::new());
    let dm = DiscoveryManager::new(registry.clone());

    let location = format!("http://127.0.0.1:{}/desc.xml", server.port);
    let desc = dm.fetch_and_parse_description(&location).await.unwrap();

    assert_eq!(desc.udn, "uuid:mock-renderer-12345");
    assert_eq!(desc.friendly_name, "Mock Living Room TV");
    assert_eq!(desc.manufacturer, "MockCorp");
    assert_eq!(desc.model_name, "ZincTestDisplay");
    let expected_av_url = format!("http://127.0.0.1:{}/control/avt", server.port);
    assert_eq!(
        desc.av_transport_control_url.as_deref(),
        Some(expected_av_url.as_str())
    );
}

#[tokio::test]
async fn test_end_to_end_casting_and_control_flow() {
    let server = MockUpnpServer::start().await;
    let registry = Arc::new(DeviceRegistry::new());
    let player = DlnaPlayer::new(registry.clone());

    let location = format!("http://127.0.0.1:{}/desc.xml", server.port);
    let av_url = format!("http://127.0.0.1:{}/control/avt", server.port);

    let device = DiscoveredDevice {
        udn: "uuid:mock-renderer-12345".to_string(),
        friendly_name: "Mock Living Room TV".to_string(),
        manufacturer: "MockCorp".to_string(),
        model_name: "ZincTestDisplay".to_string(),
        ip: "127.0.0.1".to_string(),
        location,
        av_transport_url: Some(av_url),
        event_sub_url: None,
        rendering_control_url: None,
        last_seen_epoch_secs: 0,
        expiration_epoch_secs: 0,
    };

    registry.upsert(device, 1800);

    // 1. Select device
    let selected = player.select_device("uuid:mock-renderer-12345").unwrap();
    assert_eq!(selected.friendly_name, "Mock Living Room TV");
    assert_eq!(player.get_status().state, PlaybackState::Idle);

    // 2. Cast URL
    let media_url = "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4?signed=true&token=xyz123";
    player
        .cast_url(media_url, Some("Big Buck Bunny"))
        .await
        .unwrap();

    // Verify SetAVTransportURI received exact URL with query params
    assert_eq!(server.last_uri.lock().await.as_deref(), Some(media_url));
    assert_eq!(server.last_action.lock().await.as_deref(), Some("Play"));
    assert_eq!(player.get_status().state, PlaybackState::Playing);

    // 3. Pause
    player.pause().await.unwrap();
    assert_eq!(server.last_action.lock().await.as_deref(), Some("Pause"));
    assert_eq!(player.get_status().state, PlaybackState::Paused);

    // 4. Play (Resume)
    player.play().await.unwrap();
    assert_eq!(server.last_action.lock().await.as_deref(), Some("Play"));
    assert_eq!(player.get_status().state, PlaybackState::Playing);

    // 5. Seek to 2m 15s (135,000 ms)
    player.seek(135_000).await.unwrap();
    assert_eq!(server.last_action.lock().await.as_deref(), Some("Seek"));
    assert_eq!(
        server.last_seek_target.lock().await.as_deref(),
        Some("00:02:15")
    );
    assert_eq!(player.get_status().position_ms, 135_000);

    // 6. Stop
    player.stop().await.unwrap();
    assert_eq!(server.last_action.lock().await.as_deref(), Some("Stop"));
    assert_eq!(player.get_status().state, PlaybackState::Stopped);

    // 7. Refresh status
    let refreshed = player.refresh_status().await.unwrap();
    assert_eq!(refreshed.state, PlaybackState::Playing);
    assert_eq!(refreshed.position_ms, 150_000); // 00:02:30 -> 150s -> 150,000ms
    assert_eq!(refreshed.duration_ms, Some(600_000)); // 00:10:00 -> 600s -> 600,000ms
}

#[tokio::test]
async fn test_upnp_fault_handling() {
    let server = MockUpnpServer::start().await;
    let registry = Arc::new(DeviceRegistry::new());
    let player = DlnaPlayer::new(registry.clone());

    let device = DiscoveredDevice {
        udn: "uuid:mock-fault-renderer".to_string(),
        friendly_name: "Faulty TV".to_string(),
        manufacturer: "MockCorp".to_string(),
        model_name: "ZincFaulty".to_string(),
        ip: "127.0.0.1".to_string(),
        location: format!("http://127.0.0.1:{}/desc.xml", server.port),
        av_transport_url: Some(format!("http://127.0.0.1:{}/control/avt", server.port)),
        event_sub_url: None,
        rendering_control_url: None,
        last_seen_epoch_secs: 0,
        expiration_epoch_secs: 0,
    };
    registry.upsert(device, 1800);
    player.select_device("uuid:mock-fault-renderer").unwrap();

    // Trigger UPnP error 701 (Transition not available)
    server.simulate_fault.store(701, Ordering::SeqCst);

    let cast_res = player
        .cast_url("http://media.lan/sample.mp4", Some("Sample"))
        .await;

    assert!(cast_res.is_err());
    let err = cast_res.unwrap_err();
    assert!(matches!(err, DlnaCoreError::UpnpFault(_)));
    assert!(err.to_string().contains("701"));

    // Player status reflects Error state
    assert_eq!(player.get_status().state, PlaybackState::Error);
}

#[tokio::test]
async fn test_unreachable_renderer_network_failure() {
    let registry = Arc::new(DeviceRegistry::new());
    let player = DlnaPlayer::new(registry.clone());

    // Point to non-listening port on localhost
    let device = DiscoveredDevice {
        udn: "uuid:unreachable".to_string(),
        friendly_name: "Offline TV".to_string(),
        manufacturer: "Mock".to_string(),
        model_name: "Mock".to_string(),
        ip: "127.0.0.1".to_string(),
        location: "http://127.0.0.1:59999/desc.xml".to_string(),
        av_transport_url: Some("http://127.0.0.1:59999/control/avt".to_string()),
        event_sub_url: None,
        rendering_control_url: None,
        last_seen_epoch_secs: 0,
        expiration_epoch_secs: 0,
    };
    registry.upsert(device, 1800);
    player.select_device("uuid:unreachable").unwrap();

    let play_res = player.play().await;
    assert!(play_res.is_err());
    assert!(matches!(
        play_res.unwrap_err(),
        DlnaCoreError::SoapActionError(_, _)
    ));
}

#[tokio::test]
async fn test_invalid_device_selection_missing_avtransport() {
    let registry = Arc::new(DeviceRegistry::new());
    let player = DlnaPlayer::new(registry.clone());

    // Device without AVTransport service
    let device = DiscoveredDevice {
        udn: "uuid:printer-device".to_string(),
        friendly_name: "Network Printer".to_string(),
        manufacturer: "PrintCorp".to_string(),
        model_name: "LaserJet".to_string(),
        ip: "192.168.1.20".to_string(),
        location: "http://192.168.1.20/desc.xml".to_string(),
        av_transport_url: None, // No AVTransport!
        event_sub_url: None,
        rendering_control_url: None,
        last_seen_epoch_secs: 0,
        expiration_epoch_secs: 0,
    };
    registry.upsert(device, 1800);

    let sel_res = player.select_device("uuid:printer-device");
    assert!(sel_res.is_err());
    assert!(matches!(
        sel_res.unwrap_err(),
        DlnaCoreError::NoAvTransportService(_)
    ));
}
