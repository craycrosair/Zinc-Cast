//! Test fixtures: a scriptable HTTP server, a mock UPnP MediaRenderer and an SSDP responder.
//! Distinct loopback addresses (127.0.0.1, .2, .3) stand in for distinct LAN hosts.
#![allow(dead_code)]

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};

/// A parsed HTTP request.
#[derive(Debug, Clone)]
pub struct Req {
    pub method: String,
    pub path: String,
    pub headers: HashMap<String, String>,
    pub body: String,
}

impl Req {
    pub fn soap_action(&self) -> String {
        self.headers
            .get("soapaction")
            .and_then(|v| {
                v.trim_matches('"')
                    .split('#')
                    .nth(1)
                    .map(ToString::to_string)
            })
            .unwrap_or_default()
    }
}

/// What the server does for a request.
pub enum Resp {
    /// Full response: status, extra headers, body.
    Full(u16, Vec<(String, String)>, Vec<u8>),
    /// Sends headers with `Content-Length: declared`, writes `sent` bytes, then closes.
    Truncated { declared: usize, sent: usize },
    /// Chunked body of `total` bytes without Content-Length.
    Chunked { total: usize },
    /// Waits, then sends the inner response.
    Delayed(Duration, Box<Resp>),
}

pub fn ok_xml(body: impl Into<String>) -> Resp {
    Resp::Full(
        200,
        vec![("Content-Type".into(), "text/xml".into())],
        body.into().into_bytes(),
    )
}

type Handler = Arc<dyn Fn(&Req) -> Resp + Send + Sync>;

/// A scriptable HTTP/1.1 server.
pub struct HttpServer {
    pub addr: SocketAddr,
    pub hits: Arc<AtomicUsize>,
    pub requests: Arc<Mutex<Vec<Req>>>,
    /// Number of connections that the client closed before the response was written.
    pub client_aborts: Arc<AtomicUsize>,
}

impl HttpServer {
    pub async fn start(ip: &str, handler: impl Fn(&Req) -> Resp + Send + Sync + 'static) -> Self {
        let listener = TcpListener::bind(format!("{ip}:0")).await.unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let requests = Arc::new(Mutex::new(Vec::new()));
        let client_aborts = Arc::new(AtomicUsize::new(0));
        let handler: Handler = Arc::new(handler);
        let (h, r, a) = (hits.clone(), requests.clone(), client_aborts.clone());
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let (handler, h, r, a) = (handler.clone(), h.clone(), r.clone(), a.clone());
                tokio::spawn(async move {
                    let _ = serve_conn(stream, handler, h, r, a).await;
                });
            }
        });
        Self {
            addr,
            hits,
            requests,
            client_aborts,
        }
    }

    pub fn url(&self, path: &str) -> String {
        format!("http://{}{}", self.addr, path)
    }

    pub fn hits(&self) -> usize {
        self.hits.load(Ordering::SeqCst)
    }

    pub fn actions(&self) -> Vec<String> {
        self.requests
            .lock()
            .unwrap()
            .iter()
            .map(Req::soap_action)
            .filter(|a| !a.is_empty())
            .collect()
    }
}

async fn read_request(stream: &mut TcpStream) -> std::io::Result<Option<Req>> {
    let mut buf = Vec::new();
    let mut tmp = [0u8; 4096];
    let header_end = loop {
        let n = stream.read(&mut tmp).await?;
        if n == 0 {
            return Ok(None);
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i + 4;
        }
    };
    let head = String::from_utf8_lossy(&buf[..header_end]).to_string();
    let mut lines = head.lines();
    let mut first = lines.next().unwrap_or("").split_whitespace();
    let method = first.next().unwrap_or("").to_string();
    let path = first.next().unwrap_or("").to_string();
    let headers: HashMap<String, String> = lines
        .filter_map(|l| l.split_once(':'))
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string()))
        .collect();
    let len: usize = headers
        .get("content-length")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);
    let mut body = buf[header_end..].to_vec();
    while body.len() < len {
        let n = stream.read(&mut tmp).await?;
        if n == 0 {
            break;
        }
        body.extend_from_slice(&tmp[..n]);
    }
    Ok(Some(Req {
        method,
        path,
        headers,
        body: String::from_utf8_lossy(&body).to_string(),
    }))
}

async fn serve_conn(
    mut stream: TcpStream,
    handler: Handler,
    hits: Arc<AtomicUsize>,
    requests: Arc<Mutex<Vec<Req>>>,
    aborts: Arc<AtomicUsize>,
) -> std::io::Result<()> {
    let Some(req) = read_request(&mut stream).await? else {
        return Ok(());
    };
    hits.fetch_add(1, Ordering::SeqCst);
    requests.lock().unwrap().push(req.clone());
    let mut resp = handler(&req);
    loop {
        match resp {
            Resp::Delayed(d, inner) => {
                // Detect the client giving up while we wait.
                let mut probe = [0u8; 1];
                tokio::select! {
                    () = tokio::time::sleep(d) => { resp = *inner; }
                    r = stream.read(&mut probe) => {
                        if matches!(r, Ok(0) | Err(_)) { aborts.fetch_add(1, Ordering::SeqCst); }
                        return Ok(());
                    }
                }
            }
            Resp::Full(status, headers, body) => {
                let mut head = format!(
                    "HTTP/1.1 {status} X\r\nContent-Length: {}\r\nConnection: close\r\n",
                    body.len()
                );
                for (k, v) in headers {
                    head.push_str(&format!("{k}: {v}\r\n"));
                }
                head.push_str("\r\n");
                stream.write_all(head.as_bytes()).await?;
                stream.write_all(&body).await?;
                return stream.shutdown().await;
            }
            Resp::Truncated { declared, sent } => {
                let head = format!("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: {declared}\r\n\r\n");
                stream.write_all(head.as_bytes()).await?;
                stream.write_all(&vec![b'x'; sent]).await?;
                return stream.shutdown().await;
            }
            Resp::Chunked { total } => {
                stream
                    .write_all(b"HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nTransfer-Encoding: chunked\r\n\r\n")
                    .await?;
                let chunk = vec![b'A'; 16 * 1024];
                let mut written = 0;
                while written < total {
                    let n = chunk.len().min(total - written);
                    let head = format!("{n:x}\r\n");
                    if stream.write_all(head.as_bytes()).await.is_err()
                        || stream.write_all(&chunk[..n]).await.is_err()
                        || stream.write_all(b"\r\n").await.is_err()
                    {
                        return Ok(()); // client stopped reading (expected when it enforces a cap)
                    }
                    written += n;
                }
                let _ = stream.write_all(b"0\r\n\r\n").await;
                return Ok(());
            }
        }
    }
}

// ------------------------------------------------------------------ mock renderer

pub const UDN: &str = "uuid:5a17ca57-0000-4000-8000-00000000e001";

pub fn description(udn: &str, avt_control: &str) -> String {
    format!(
        r#"<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
<friendlyName>Mock Renderer</friendlyName><manufacturer>Zinc Test</manufacturer><modelName>MR-1</modelName>
<UDN>{udn}</UDN><serviceList>
<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
<controlURL>{avt_control}</controlURL><eventSubURL>/evt</eventSubURL><SCPDURL>/avt.xml</SCPDURL></service>
<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
<controlURL>/rc</controlURL><eventSubURL>/rcevt</eventSubURL><SCPDURL>/rc.xml</SCPDURL></service>
<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
<controlURL>/cm</controlURL><eventSubURL>/cmevt</eventSubURL><SCPDURL>/cm.xml</SCPDURL></service>
</serviceList></device></root>"#
    )
}

pub fn soap(action: &str, inner: &str) -> String {
    format!(
        r#"<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:{action}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">{inner}</u:{action}Response></s:Body></s:Envelope>"#
    )
}

pub fn soap_fault(code: u32, desc: &str) -> Resp {
    let body = format!(
        r#"<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>{code}</errorCode><errorDescription>{desc}</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"#
    );
    Resp::Full(500, vec![], body.into_bytes())
}

/// Behaviour switches for the mock renderer.
#[derive(Default)]
pub struct RendererScript {
    pub transport_state: Mutex<String>,
    /// Delay applied to every SetAVTransportURI.
    pub load_delay: Mutex<Option<Duration>>,
    /// If set, GetTransportInfo returns a body of this many bytes (oversize test).
    pub huge_transport_info: Mutex<Option<usize>>,
    /// Fault returned by Seek.
    pub seek_fault: Mutex<Option<(u32, String)>>,
    /// If set, the state never leaves TRANSITIONING after Play (stall test).
    pub latch_transitioning: Mutex<Option<String>>,
    pub sink: Mutex<String>,
}

pub struct MockRenderer {
    pub http: HttpServer,
    pub script: Arc<RendererScript>,
}

impl MockRenderer {
    pub async fn start(ip: &str, udn: &str) -> Self {
        let script = Arc::new(RendererScript {
            transport_state: Mutex::new("NO_MEDIA_PRESENT".into()),
            sink: Mutex::new("http-get:*:video/mp4:*,http-get:*:audio/mpeg:*".into()),
            ..RendererScript::default()
        });
        let s = script.clone();
        let udn = udn.to_string();
        let http = HttpServer::start(ip, move |req| renderer_handler(&s, &udn, req)).await;
        Self { http, script }
    }

    pub fn location(&self) -> String {
        self.http.url("/desc.xml")
    }

    pub fn set_state(&self, s: &str) {
        *self.script.transport_state.lock().unwrap() = s.into();
    }
}

fn renderer_handler(s: &RendererScript, udn: &str, req: &Req) -> Resp {
    if req.method == "GET" && req.path == "/desc.xml" {
        return ok_xml(description(udn, "/avt"));
    }
    let action = req.soap_action();
    let state = || s.transport_state.lock().unwrap().clone();
    match action.as_str() {
        "SetAVTransportURI" => {
            // Like LG webOS: stuck on dead media, it accepts nothing but Stop.
            if state().ends_with("TRANSITIONING") {
                return soap_fault(701, "Transition not available");
            }
            *s.transport_state.lock().unwrap() = "STOPPED".into();
            let r = ok_xml(soap(&action, ""));
            match *s.load_delay.lock().unwrap() {
                Some(d) => Resp::Delayed(d, Box::new(r)),
                None => r,
            }
        }
        "Play" => {
            let next = s.latch_transitioning.lock().unwrap().clone().unwrap_or_else(|| "PLAYING".into());
            *s.transport_state.lock().unwrap() = next;
            ok_xml(soap(&action, ""))
        }
        "Pause" => {
            *s.transport_state.lock().unwrap() = "PAUSED_PLAYBACK".into();
            ok_xml(soap(&action, ""))
        }
        "Stop" => {
            *s.transport_state.lock().unwrap() = "STOPPED".into();
            ok_xml(soap(&action, ""))
        }
        "Seek" => match s.seek_fault.lock().unwrap().clone() {
            Some((code, desc)) => soap_fault(code, &desc),
            None => ok_xml(soap(&action, "")),
        },
        "GetTransportInfo" => {
            if let Some(n) = *s.huge_transport_info.lock().unwrap() {
                return Resp::Full(200, vec![], vec![b' '; n]);
            }
            ok_xml(soap(
                &action,
                &format!("<CurrentTransportState>{}</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>", state()),
            ))
        }
        "GetPositionInfo" => ok_xml(soap(
            &action,
            "<Track>1</Track><TrackDuration>00:10:00</TrackDuration><TrackMetaData>&lt;DIDL-Lite&gt;San Andreas Fault&lt;/DIDL-Lite&gt;</TrackMetaData>\
             <TrackURI>http://192.168.1.42/San_Andreas_Fault.mp4</TrackURI><RelTime>00:00:42</RelTime><AbsTime>00:00:42</AbsTime>",
        )),
        "GetVolume" => ok_xml(soap(&action, "<CurrentVolume>37</CurrentVolume>")),
        "SetVolume" => ok_xml(soap(&action, "")),
        "GetProtocolInfo" => ok_xml(soap(&action, &format!("<Source></Source><Sink>{}</Sink>", s.sink.lock().unwrap()))),
        _ => Resp::Full(404, vec![], Vec::new()),
    }
}

// ------------------------------------------------------------------ SSDP responder

/// One SSDP answer: sent from a socket bound to `from_ip`, advertising `location`/`usn`.
#[derive(Clone)]
pub struct SsdpAnswer {
    pub from_ip: String,
    pub location: String,
    pub udn: String,
}

/// Listens for M-SEARCH on 127.0.0.1 and answers every search with each configured answer.
pub struct SsdpResponder {
    pub addr: SocketAddr,
    pub searches: Arc<AtomicUsize>,
}

impl SsdpResponder {
    pub async fn start(answers: Vec<SsdpAnswer>) -> Self {
        let sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let addr = sock.local_addr().unwrap();
        let searches = Arc::new(AtomicUsize::new(0));
        let mut senders = Vec::new();
        for a in &answers {
            senders.push((
                UdpSocket::bind(format!("{}:0", a.from_ip)).await.unwrap(),
                a.clone(),
            ));
        }
        let count = searches.clone();
        tokio::spawn(async move {
            let mut buf = [0u8; 2048];
            while let Ok((n, peer)) = sock.recv_from(&mut buf).await {
                if !String::from_utf8_lossy(&buf[..n]).starts_with("M-SEARCH") {
                    continue;
                }
                count.fetch_add(1, Ordering::SeqCst);
                for (s, a) in &senders {
                    let msg = format!(
                        "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: {}\r\nSERVER: Test UPnP/1.0\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nUSN: {}::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n",
                        a.location, a.udn
                    );
                    let _ = s.send_to(msg.as_bytes(), peer).await;
                }
            }
        });
        Self { addr, searches }
    }
}

// ------------------------------------------------------------------ engine config

pub fn test_config(ssdp_target: Option<SocketAddr>) -> zinc_core::EngineConfig {
    let mut c = zinc_core::EngineConfig::default();
    c.dlna.policy = zinc_core::net::EndpointPolicy {
        allow_loopback: true,
    };
    if let Some(t) = ssdp_target {
        c.dlna.ssdp_target = t;
    }
    c.dlna.probe_interval = Duration::from_millis(100);
    c.status_poll_interval = Duration::from_millis(100);
    c.stall_threshold = Duration::from_millis(400);
    c
}
