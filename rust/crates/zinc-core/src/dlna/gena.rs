//! UPnP eventing (GENA): `SUBSCRIBE` / renewal / `UNSUBSCRIBE`, and the `NOTIFY` listener.
//!
//! Events only make the remote faster; polling stays the source of truth, so every failure here
//! ends in "poll as before", never in an error for the person.
//!
//! Security model: the listener accepts connections from anywhere on the Wi-Fi, so
//! * it binds to the one LAN address that routes to the renderer, on a random port, and only
//!   while a renderer is selected;
//! * a connection from any other address than the renderer's is closed without an answer;
//! * the callback path holds a 128-bit random token, and the `SID` must be the one the renderer
//!   itself gave for that service;
//! * head and body sizes, time and concurrent connections are bounded **before** anything is
//!   parsed ([`MAX_NOTIFY_BYTES`]); a document type declaration is refused;
//! * a notification only says "something changed": the values it carries are a transport state
//!   name, a number and a flag, and the transport state is always confirmed by asking the renderer.

use super::xmltext::TextBuf;
use crate::cast::RemoteEvent;
use crate::error::{CoreError, Result};
use crate::net::LanHttpClient;
use quick_xml::events::{BytesStart, Event};
use quick_xml::Reader;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch, Semaphore};
use tokio_util::sync::CancellationToken;
use url::Url;

/// Largest accepted `NOTIFY` body.
pub const MAX_NOTIFY_BYTES: usize = 64 * 1024;
const MAX_HEAD_BYTES: usize = 8 * 1024;
const MAX_CONNECTIONS: usize = 4;
/// Time for one whole `NOTIFY` request.
const NOTIFY_TIMEOUT: Duration = Duration::from_secs(5);
/// A renderer may send its first event before its answer to `SUBSCRIBE` has arrived.
const SID_WAIT: Duration = Duration::from_secs(2);
/// Deepest XML nesting accepted in an event.
const MAX_DEPTH: usize = 32;

/// Timing of subscriptions; tests shorten it.
#[derive(Debug, Clone, Copy)]
pub struct GenaConfig {
    /// Subscription length asked for. The renderer's answer decides.
    pub requested: Duration,
    /// Shortest and longest length believed, whatever the renderer answers.
    pub min_granted: Duration,
    pub max_granted: Duration,
    /// First wait after a failed subscription; it doubles up to `max_retry`.
    pub retry: Duration,
    pub max_retry: Duration,
}

impl Default for GenaConfig {
    fn default() -> Self {
        Self {
            requested: Duration::from_secs(300),
            min_granted: Duration::from_secs(30),
            max_granted: Duration::from_secs(1800),
            retry: Duration::from_secs(30),
            max_retry: Duration::from_secs(300),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Service {
    AvTransport,
    RenderingControl,
}

impl Service {
    fn path(self) -> &'static str {
        match self {
            Self::AvTransport => "avt",
            Self::RenderingControl => "rc",
        }
    }
}

// ------------------------------------------------------------------ messages

/// The values read from a `LastChange` event of instance 0. Volume is on the device's own scale.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LastChange {
    pub transport_state: Option<String>,
    pub volume: Option<u32>,
    pub muted: Option<bool>,
}

/// Reads the `LastChange` document out of a `NOTIFY` body (`propertyset` › `property` ›
/// `LastChange`, whose text is itself an escaped XML document). `None` if it has none.
///
/// # Errors
/// [`CoreError::ProtocolError`] for malformed XML, a DOCTYPE or absurd nesting.
pub fn last_change_text(body: &str) -> Result<Option<String>> {
    let mut reader = Reader::from_str(body);
    let mut path: Vec<Vec<u8>> = Vec::new();
    let mut text = TextBuf::default();
    let mut found = None;
    loop {
        match next_event(&mut reader)? {
            Event::Start(e) => {
                path.push(e.local_name().as_ref().to_vec());
                if path.len() > MAX_DEPTH {
                    return Err(CoreError::protocol("event nested too deeply"));
                }
                text = TextBuf::default();
            }
            Event::Text(t) => text.push_text(&t)?,
            Event::CData(c) => text.push_cdata(&c)?,
            Event::GeneralRef(r) => text.push_ref(&r)?,
            Event::End(_) => {
                let value = text.take();
                let at: Vec<&[u8]> = path.iter().map(Vec::as_slice).collect();
                if at == [b"propertyset".as_slice(), b"property", b"LastChange"] {
                    found = value;
                }
                path.pop();
            }
            Event::Eof if path.is_empty() => return Ok(found),
            Event::Eof => return Err(CoreError::protocol("event ends too early")),
            _ => {}
        }
    }
}

/// Parses a `LastChange` document. Unknown variables, other instances and channels other than
/// `Master` are ignored; so are values that make no sense.
///
/// # Errors
/// As [`last_change_text`].
pub fn parse_last_change(xml: &str) -> Result<LastChange> {
    let mut reader = Reader::from_str(xml);
    let mut depth = 0usize;
    // Depth at which the wanted InstanceID was opened.
    let mut instance: Option<usize> = None;
    let mut out = LastChange::default();
    loop {
        let event = next_event(&mut reader)?;
        let empty = matches!(event, Event::Empty(_));
        match event {
            Event::Start(ref e) | Event::Empty(ref e) => {
                let name = e.local_name();
                if name.as_ref() == b"InstanceID" {
                    if !empty && attribute(e, b"val")?.as_deref() == Some("0") {
                        instance = Some(depth);
                    }
                } else if instance.is_some() {
                    read_variable(e, name.as_ref(), &mut out)?;
                }
                if !empty {
                    depth += 1;
                    if depth > MAX_DEPTH {
                        return Err(CoreError::protocol("event nested too deeply"));
                    }
                }
            }
            Event::End(_) => {
                depth = depth.saturating_sub(1);
                if instance == Some(depth) {
                    instance = None;
                }
            }
            Event::Eof if depth == 0 => return Ok(out),
            Event::Eof => return Err(CoreError::protocol("event ends too early")),
            _ => {}
        }
    }
}

fn next_event<'a>(reader: &mut Reader<&'a [u8]>) -> Result<Event<'a>> {
    match reader.read_event() {
        Ok(Event::DocType(_)) => Err(CoreError::protocol("DOCTYPE is not allowed in events")),
        Ok(e) => Ok(e),
        Err(e) => Err(CoreError::protocol(format!("malformed event: {e}"))),
    }
}

fn read_variable(e: &BytesStart<'_>, name: &[u8], out: &mut LastChange) -> Result<()> {
    if !matches!(name, b"TransportState" | b"Volume" | b"Mute") {
        return Ok(());
    }
    let channel = attribute(e, b"channel")?;
    if channel.is_some_and(|c| !c.eq_ignore_ascii_case("Master")) {
        return Ok(());
    }
    let Some(val) = attribute(e, b"val")? else {
        return Ok(());
    };
    let val = val.trim();
    match name {
        b"TransportState" if is_state_name(val) => out.transport_state = Some(val.to_string()),
        b"Volume" => {
            out.volume = val
                .parse()
                .ok()
                .filter(|v| *v <= super::actions::VolumeRange::LIMIT);
        }
        b"Mute" => out.muted = super::actions::parse_upnp_bool(val),
        _ => {}
    }
    Ok(())
}

fn is_state_name(s: &str) -> bool {
    !s.is_empty() && s.len() <= 64 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn attribute(e: &BytesStart<'_>, name: &[u8]) -> Result<Option<String>> {
    for a in e.attributes() {
        let a = a.map_err(|e| CoreError::protocol(format!("malformed event attribute: {e}")))?;
        if a.key.local_name().as_ref().eq_ignore_ascii_case(name) {
            let raw = std::str::from_utf8(&a.value)
                .map_err(|_| CoreError::protocol("event attribute is not UTF-8"))?;
            // State names, numbers and flags need no entities: a value with one is not ours.
            return Ok((!raw.contains('&')).then(|| raw.to_string()));
        }
    }
    Ok(None)
}

/// `Second-1800` or `infinite`, kept within the configured bounds.
fn granted(header: Option<&str>, cfg: &GenaConfig) -> Duration {
    let h = header.unwrap_or("").trim().to_ascii_lowercase();
    let wanted = if h.ends_with("infinite") {
        cfg.max_granted
    } else {
        h.strip_prefix("second-")
            .and_then(|s| s.parse().ok())
            .map_or(cfg.min_granted, Duration::from_secs)
    };
    wanted.clamp(cfg.min_granted, cfg.max_granted)
}

fn valid_sid(sid: &str) -> bool {
    !sid.is_empty() && sid.len() <= 256 && sid.bytes().all(|b| b.is_ascii_graphic())
}

/// Whether event `seq` is news after `last`. The counter starts at 0 and wraps to 1.
fn is_new_seq(last: Option<u32>, seq: u32) -> bool {
    match last {
        None => true,
        // Half the number space behind is older; anything else is ahead (events were missed).
        Some(last) => seq != last && seq.wrapping_sub(last) < u32::MAX / 2,
    }
}

// ------------------------------------------------------------------ subscriptions

/// What the listener knows about one service's subscription.
struct Slot {
    service: Service,
    path: String,
    /// The renderer's SID; `None` while there is no subscription (or its answer is on its way).
    sid: watch::Sender<Option<String>>,
    last_seq: std::sync::Mutex<Option<u32>>,
}

impl Slot {
    fn set_sid(&self, sid: Option<String>) {
        *self
            .last_seq
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner) = None;
        self.sid.send_replace(sid);
    }

    /// Records `seq`; false for a duplicate or an older event.
    fn accept_seq(&self, seq: u32) -> bool {
        let mut last = self
            .last_seq
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let new = is_new_seq(*last, seq);
        if new {
            *last = Some(seq);
        }
        new
    }

    async fn sid_is(&self, sid: &str) -> bool {
        let mut rx = self.sid.subscribe();
        let known = tokio::time::timeout(SID_WAIT, rx.wait_for(Option::is_some)).await;
        matches!(known, Ok(Ok(s)) if s.as_deref() == Some(sid))
    }
}

/// Runs eventing for one renderer until `cancel` fires, then unsubscribes. `services` holds the
/// validated event URLs. Everything it learns goes to `tx`; when nothing can be subscribed it
/// simply says so ([`RemoteEvent::Coverage`]) and the caller keeps polling.
pub(crate) async fn run(
    http: LanHttpClient,
    peer: Ipv4Addr,
    services: Vec<(Service, Url)>,
    cfg: GenaConfig,
    tx: mpsc::Sender<RemoteEvent>,
    cancel: CancellationToken,
) {
    let bound = async {
        let local = crate::serve::local_address_towards(peer)?;
        let listener = TcpListener::bind(SocketAddrV4::new(local, 0))
            .await
            .map_err(|e| CoreError::NetworkUnavailable {
                detail: format!("can't listen for events on {local}: {e}"),
            })?;
        let addr = listener
            .local_addr()
            .map_err(|e| CoreError::internal(format!("event listener address: {e}")))?;
        Ok::<_, CoreError>((listener, addr, crate::serve::new_token()?))
    };
    let (listener, addr, token) = match bound.await {
        Ok(b) => b,
        Err(e) => {
            log::info!("[gena] no event listener, polling only: {e}");
            return;
        }
    };
    let slots: Arc<Vec<Slot>> = Arc::new(
        services
            .iter()
            .map(|(service, _)| Slot {
                service: *service,
                path: format!("/event/{token}/{}", service.path()),
                sid: watch::Sender::new(None),
                last_seq: std::sync::Mutex::new(None),
            })
            .collect(),
    );
    let mut tasks = tokio::task::JoinSet::new();
    for (i, (_, url)) in services.into_iter().enumerate() {
        let (http, slots, tx, cancel) = (http.clone(), slots.clone(), tx.clone(), cancel.clone());
        tasks.spawn(async move {
            subscription(&http, &url, addr, &slots[i], &cfg, &tx, &cancel).await;
        });
    }
    tokio::select! {
        () = cancel.cancelled() => {}
        () = accept_loop(listener, IpAddr::V4(peer), slots, tx) => {}
    }
    // The subscription tasks see the same cancellation and say goodbye, within a time limit.
    while tasks.join_next().await.is_some() {}
}

/// Keeps one service subscribed: renews at half time, subscribes afresh when the renderer forgot
/// us, waits longer after each failure, and stops trying when the renderer says it has no eventing.
async fn subscription(
    http: &LanHttpClient,
    url: &Url,
    callback: SocketAddr,
    slot: &Slot,
    cfg: &GenaConfig,
    tx: &mpsc::Sender<RemoteEvent>,
    cancel: &CancellationToken,
) {
    let mut retry = cfg.retry;
    let mut sid: Option<String> = None;
    loop {
        let requested = format!("Second-{}", cfg.requested.as_secs().max(1));
        let headers = match &sid {
            Some(s) => vec![("SID", s.clone()), ("TIMEOUT", requested)],
            None => vec![
                ("CALLBACK", format!("<http://{callback}{}>", slot.path)),
                ("NT", "upnp:event".to_string()),
                ("TIMEOUT", requested),
            ],
        };
        let answer = tokio::select! {
            biased;
            () = cancel.cancelled() => break,
            r = http.gena("SUBSCRIBE", url, &headers) => r,
        };
        let renewing = sid.is_some();
        let wait = match answer {
            Ok(a) if a.status == 200 => {
                let new = a.sid.filter(|s| valid_sid(s));
                if let Some(id) = new.or_else(|| sid.clone()) {
                    if sid.as_deref() != Some(id.as_str()) {
                        slot.set_sid(Some(id.clone()));
                        let _ = tx.send(coverage(slot.service, true)).await;
                    }
                    sid = Some(id);
                    retry = cfg.retry;
                    granted(a.timeout.as_deref(), cfg) / 2
                } else {
                    log::info!("[gena] SUBSCRIBE without a usable SID; polling only");
                    return;
                }
            }
            // 412: the renderer restarted or the subscription ran out. Start again at once.
            Ok(_) if renewing => {
                lose(slot, &mut sid, tx).await;
                Duration::ZERO
            }
            Ok(a) if matches!(a.status, 400..=499 | 501 | 505) => {
                log::info!(
                    "[gena] renderer refuses events ({}); polling only",
                    a.status
                );
                return;
            }
            other => {
                if let Err(e) = other {
                    log::debug!("[gena] SUBSCRIBE failed: {e}");
                }
                lose(slot, &mut sid, tx).await;
                let now = retry;
                retry = (retry * 2).min(cfg.max_retry);
                now
            }
        };
        tokio::select! {
            biased;
            () = cancel.cancelled() => break,
            () = tokio::time::sleep(wait) => {}
        }
    }
    slot.set_sid(None);
    if let Some(s) = sid {
        // Best effort: the renderer drops a silent subscriber by itself when the time runs out.
        let _ = http.gena("UNSUBSCRIBE", url, &[("SID", s)]).await;
    }
}

async fn lose(slot: &Slot, sid: &mut Option<String>, tx: &mpsc::Sender<RemoteEvent>) {
    if sid.take().is_some() {
        slot.set_sid(None);
        let _ = tx.send(coverage(slot.service, false)).await;
    }
}

fn coverage(service: Service, active: bool) -> RemoteEvent {
    RemoteEvent::Coverage {
        volume: service == Service::RenderingControl,
        active,
    }
}

// ------------------------------------------------------------------ listener

async fn accept_loop(
    listener: TcpListener,
    peer: IpAddr,
    slots: Arc<Vec<Slot>>,
    tx: mpsc::Sender<RemoteEvent>,
) {
    let permits = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    // Connections end with this loop (dropped on cancellation).
    let mut open = tokio::task::JoinSet::new();
    loop {
        let accepted = tokio::select! {
            a = listener.accept() => a,
            Some(_) = open.join_next() => continue,
        };
        let Ok((stream, from)) = accepted else {
            // Out of file descriptors, for example: don't spin.
            tokio::time::sleep(Duration::from_millis(100)).await;
            continue;
        };
        if from.ip() != peer {
            log::debug!("[gena] connection from {} refused", from.ip());
            continue;
        }
        let Ok(permit) = permits.clone().try_acquire_owned() else {
            continue;
        };
        let (slots, tx) = (slots.clone(), tx.clone());
        open.spawn(async move {
            let _ = tokio::time::timeout(NOTIFY_TIMEOUT, notification(stream, &slots, &tx)).await;
            drop(permit);
        });
    }
}

async fn notification(mut stream: TcpStream, slots: &[Slot], tx: &mpsc::Sender<RemoteEvent>) {
    let status = match receive(&mut stream, slots).await {
        Ok(None) => 200,
        Ok(Some((service, change))) => {
            for ev in remote_events(service, change) {
                // A full queue means polls are already due: dropping an event loses nothing.
                let _ = tx.try_send(ev);
            }
            200
        }
        Err(status) => status,
    };
    let reason = match status {
        200 => "OK",
        404 => "Not Found",
        405 => "Method Not Allowed",
        411 => "Length Required",
        412 => "Precondition Failed",
        413 => "Content Too Large",
        431 => "Request Header Fields Too Large",
        _ => "Bad Request",
    };
    let head =
        format!("HTTP/1.1 {status} {reason}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    let _ = stream.write_all(head.as_bytes()).await;
    let _ = stream.shutdown().await;
}

fn remote_events(service: Service, c: LastChange) -> Vec<RemoteEvent> {
    match service {
        Service::AvTransport => c
            .transport_state
            .map(|raw_state| RemoteEvent::Transport {
                state: super::actions::map_transport_state(&raw_state),
                raw_state,
            })
            .into_iter()
            .collect(),
        Service::RenderingControl if c.volume.is_some() || c.muted.is_some() => {
            vec![RemoteEvent::Volume {
                device_volume: c.volume,
                muted: c.muted,
            }]
        }
        Service::RenderingControl => Vec::new(),
    }
}

/// Reads and checks one request. `Ok(None)`: valid but nothing new. `Err`: the HTTP status.
async fn receive(
    stream: &mut TcpStream,
    slots: &[Slot],
) -> std::result::Result<Option<(Service, LastChange)>, u16> {
    let mut buf = Vec::with_capacity(2048);
    let mut chunk = [0u8; 4096];
    let body_at = loop {
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i + 4;
        }
        if buf.len() > MAX_HEAD_BYTES {
            return Err(431);
        }
        match stream.read(&mut chunk).await {
            Ok(n) if n > 0 => buf.extend_from_slice(&chunk[..n]),
            _ => return Err(400),
        }
    };
    let head = NotifyHead::parse(std::str::from_utf8(&buf[..body_at]).map_err(|_| 400u16)?)?;
    let slot = slots.iter().find(|s| s.path == head.path).ok_or(404u16)?;
    if !slot.sid_is(&head.sid).await {
        return Err(412);
    }
    let mut body = buf.split_off(body_at);
    while body.len() < head.length {
        match stream.read(&mut chunk).await {
            Ok(n) if n > 0 => body.extend_from_slice(&chunk[..n]),
            _ => return Err(400),
        }
    }
    body.truncate(head.length);
    let body = String::from_utf8(body).map_err(|_| 400u16)?;
    let change = last_change_text(&body)
        .and_then(|t| t.map(|t| parse_last_change(&t)).transpose())
        .map_err(|e| {
            log::debug!("[gena] event ignored: {e}");
            400u16
        })?;
    // Only now: a broken event must not make a good one with the same number look old.
    Ok(change
        .filter(|_| slot.accept_seq(head.seq))
        .map(|c| (slot.service, c)))
}

#[derive(Debug, PartialEq, Eq)]
struct NotifyHead {
    path: String,
    sid: String,
    seq: u32,
    length: usize,
}

impl NotifyHead {
    /// Checks everything that can be checked before the body is read.
    fn parse(head: &str) -> std::result::Result<Self, u16> {
        let mut lines = head.split("\r\n");
        let mut first = lines.next().unwrap_or("").split(' ');
        let (method, path, version) = (first.next(), first.next(), first.next());
        if first.next().is_some() || !version.is_some_and(|v| v.starts_with("HTTP/1.")) {
            return Err(400);
        }
        if method != Some("NOTIFY") {
            return Err(405);
        }
        let (mut nt, mut nts, mut sid, mut seq, mut length) = (None, None, None, None, None);
        for line in lines.take_while(|l| !l.is_empty()) {
            let (name, value) = line.split_once(':').ok_or(400u16)?;
            let slot = match name.to_ascii_lowercase().as_str() {
                "nt" => &mut nt,
                "nts" => &mut nts,
                "sid" => &mut sid,
                "seq" => &mut seq,
                "content-length" => &mut length,
                // One framing only: a second one could smuggle bytes past the size check.
                "transfer-encoding" => return Err(411),
                _ => continue,
            };
            if slot.replace(value.trim()).is_some() {
                return Err(400);
            }
        }
        let length: usize = length.ok_or(411u16)?.parse().map_err(|_| 400u16)?;
        if length > MAX_NOTIFY_BYTES {
            return Err(413);
        }
        let (Some(nt), Some(nts)) = (nt, nts) else {
            return Err(400);
        };
        if nt != "upnp:event" || nts != "upnp:propchange" {
            return Err(412);
        }
        let sid = sid.filter(|s| valid_sid(s)).ok_or(412u16)?;
        Ok(Self {
            path: path.unwrap_or("").to_string(),
            sid: sid.to_string(),
            seq: seq.unwrap_or("").parse().map_err(|_| 400u16)?,
            length,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn escape(s: &str) -> String {
        s.replace('&', "&amp;")
            .replace('<', "&lt;")
            .replace('>', "&gt;")
    }

    fn propertyset(inner: &str) -> String {
        format!(
            r#"<?xml version="1.0"?><e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0"><e:property><LastChange>{}</LastChange></e:property></e:propertyset>"#,
            escape(inner)
        )
    }

    const AVT: &str = r#"<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/"><InstanceID val="0"><TransportState val="PLAYING"/><CurrentTrackMetaData val="&lt;DIDL-Lite&gt;&amp;x&lt;/DIDL-Lite&gt;"/></InstanceID></Event>"#;

    fn change(body: &str) -> LastChange {
        parse_last_change(&last_change_text(body).unwrap().unwrap()).unwrap()
    }

    #[test]
    fn reads_transport_state_volume_and_mute() {
        assert_eq!(
            change(&propertyset(AVT)).transport_state.as_deref(),
            Some("PLAYING")
        );
        let rc = r#"<Event xmlns="urn:schemas-upnp-org:metadata-1-0/RCS/"><InstanceID val="0"><Volume channel="LF" val="3"/><Volume channel="Master" val="12"/><Mute Channel="MASTER" val="1"/></InstanceID></Event>"#;
        assert_eq!(
            change(&propertyset(rc)),
            LastChange {
                transport_state: None,
                volume: Some(12),
                muted: Some(true)
            }
        );
        // CDATA instead of escaping, and long-form elements.
        let cdata = "<propertyset><property><LastChange><![CDATA[<Event><InstanceID val=\"0\"><Mute val=\"false\"></Mute></InstanceID></Event>]]></LastChange></property></propertyset>";
        assert_eq!(change(cdata).muted, Some(false));
    }

    #[test]
    fn ignores_what_is_not_ours() {
        for inner in [
            r#"<Event><InstanceID val="1"><TransportState val="PLAYING"/></InstanceID></Event>"#,
            r#"<Event><TransportState val="PLAYING"/></Event>"#,
            r#"<Event><InstanceID val="0"/><TransportState val="PLAYING"/></Event>"#,
            r#"<Event><InstanceID val="0"><TransportState val="A B"/><Volume val="-3"/><Mute val="maybe"/></InstanceID></Event>"#,
            r#"<Event><InstanceID val="0"><Volume val="70000"/><TransportState val="&lt;x&gt;"/><TransportState/></InstanceID></Event>"#,
            "<Event/>",
        ] {
            assert_eq!(
                change(&propertyset(inner)),
                LastChange::default(),
                "{inner}"
            );
        }
        assert_eq!(
            last_change_text("<propertyset><property><Other>x</Other></property></propertyset>")
                .unwrap(),
            None
        );
        assert_eq!(
            last_change_text("<LastChange>x</LastChange>").unwrap(),
            None
        );
    }

    #[test]
    fn refuses_hostile_xml() {
        let deep = "<a>".repeat(MAX_DEPTH + 1);
        for bad in [
            "<!DOCTYPE x [<!ENTITY a 'b'>]><propertyset/>",
            "<propertyset>",
            "<a></b>",
            &deep,
            "<propertyset>&custom;</propertyset>",
        ] {
            assert!(last_change_text(bad).is_err(), "{bad}");
        }
        for bad in [
            "<!DOCTYPE x><Event/>",
            "<Event><InstanceID val=\"0\">",
            &deep,
        ] {
            assert!(parse_last_change(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn granted_time_is_bounded() {
        let cfg = GenaConfig::default();
        let secs = |h: Option<&str>| granted(h, &cfg).as_secs();
        assert_eq!(secs(Some("Second-600")), 600);
        assert_eq!(secs(Some("second-1")), 30);
        assert_eq!(secs(Some("Second-infinite")), 1800);
        assert_eq!(secs(Some("infinite")), 1800);
        assert_eq!(secs(Some("Second-99999999999999999999999")), 30);
        assert_eq!(secs(Some("junk")), 30);
        assert_eq!(secs(None), 30);
    }

    #[test]
    fn sequence_numbers() {
        assert!(is_new_seq(None, 0) && is_new_seq(None, 7));
        assert!(is_new_seq(Some(0), 1) && is_new_seq(Some(1), 5));
        assert!(!is_new_seq(Some(5), 5) && !is_new_seq(Some(5), 4));
        assert!(is_new_seq(Some(u32::MAX), 1), "wraps to 1");
    }

    fn head(first: &str, extra: &str) -> String {
        format!("{first}\r\nHost: x\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\n{extra}\r\n")
    }

    #[test]
    fn heads_are_checked_before_the_body() {
        let ok = "SID: uuid:1\r\nSEQ: 3\r\nContent-Length: 10\r\n";
        let parse = |h: &str| NotifyHead::parse(h);
        let line = "NOTIFY /event/x HTTP/1.1";
        assert_eq!(
            parse(&head(line, ok)),
            Ok(NotifyHead {
                path: "/event/x".into(),
                sid: "uuid:1".into(),
                seq: 3,
                length: 10
            })
        );
        assert_eq!(parse(&head("POST /event/x HTTP/1.1", ok)), Err(405));
        assert_eq!(parse(&head("NOTIFY /event/x y HTTP/1.1", ok)), Err(400));
        assert_eq!(parse("garbage"), Err(400));
        for (extra, status) in [
            ("SEQ: 3\r\nContent-Length: 10\r\n", 412),
            ("SID: a b\r\nSEQ: 3\r\nContent-Length: 10\r\n", 412),
            ("SID: a\r\nContent-Length: 10\r\n", 400),
            ("SID: a\r\nSEQ: -1\r\nContent-Length: 10\r\n", 400),
            ("SID: a\r\nSEQ: 3\r\n", 411),
            ("SID: a\r\nSEQ: 3\r\nContent-Length: 65537\r\n", 413),
            (
                "SID: a\r\nSEQ: 3\r\nContent-Length: 99999999999999999999999\r\n",
                400,
            ),
            ("SID: a\r\nSID: b\r\nSEQ: 3\r\nContent-Length: 10\r\n", 400),
            (
                "SID: a\r\nSEQ: 3\r\nContent-Length: 10\r\nTransfer-Encoding: chunked\r\n",
                411,
            ),
            (
                "no colon here\r\nSID: a\r\nSEQ: 3\r\nContent-Length: 10\r\n",
                400,
            ),
        ] {
            assert_eq!(parse(&head(line, extra)), Err(status), "{extra}");
        }
        assert_eq!(
            parse("NOTIFY /event/x HTTP/1.1\r\nSID: a\r\nSEQ: 3\r\nContent-Length: 1\r\n\r\n"),
            Err(400)
        );
        assert_eq!(
            parse("NOTIFY /event/x HTTP/1.1\r\nNT: other\r\nNTS: upnp:propchange\r\nSID: a\r\nSEQ: 3\r\nContent-Length: 1\r\n\r\n"),
            Err(412)
        );
    }

    /// A listener for one subscribed service, driven over real sockets.
    async fn listener(
        peer: IpAddr,
        sid: Option<&str>,
    ) -> (SocketAddr, Arc<Vec<Slot>>, mpsc::Receiver<RemoteEvent>) {
        let l = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = l.local_addr().unwrap();
        let slots = Arc::new(vec![Slot {
            service: Service::AvTransport,
            path: "/event/t/avt".into(),
            sid: watch::Sender::new(sid.map(Into::into)),
            last_seq: std::sync::Mutex::new(None),
        }]);
        let (tx, rx) = mpsc::channel(16);
        tokio::spawn(accept_loop(l, peer, slots.clone(), tx));
        (addr, slots, rx)
    }

    async fn notify(addr: SocketAddr, path: &str, sid: &str, seq: u32, body: &str) -> String {
        let mut s = TcpStream::connect(addr).await.unwrap();
        let req = format!(
            "NOTIFY {path} HTTP/1.1\r\nHost: x\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: {sid}\r\nSEQ: {seq}\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        );
        let _ = s.write_all(req.as_bytes()).await;
        let mut out = String::new();
        let _ = s.read_to_string(&mut out).await;
        out.get(9..12).unwrap_or("").to_string()
    }

    const LOCAL: IpAddr = IpAddr::V4(Ipv4Addr::LOCALHOST);

    #[tokio::test]
    async fn accepts_the_renderers_events_once() {
        let (addr, _slots, mut rx) = listener(LOCAL, Some("uuid:1")).await;
        let body = propertyset(AVT);
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, &body).await,
            "200"
        );
        let ev = RemoteEvent::Transport {
            raw_state: "PLAYING".into(),
            state: crate::cast::PlaybackState::Playing,
        };
        assert_eq!(rx.recv().await, Some(ev.clone()));
        // The same event again, then an older one: answered, not repeated.
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, &body).await,
            "200"
        );
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 5, &body).await,
            "200"
        );
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 4, &body).await,
            "200"
        );
        assert_eq!(rx.recv().await, Some(ev));
        assert!(rx.try_recv().is_err());
    }

    #[tokio::test]
    async fn rejects_wrong_sid_path_and_content() {
        let (addr, _slots, mut rx) = listener(LOCAL, Some("uuid:1")).await;
        let body = propertyset(AVT);
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:2", 0, &body).await,
            "412"
        );
        assert_eq!(notify(addr, "/event/t/rc", "uuid:1", 0, &body).await, "404");
        assert_eq!(
            notify(addr, "/event/other/avt", "uuid:1", 0, &body).await,
            "404"
        );
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, "<broken").await,
            "400"
        );
        let huge = "x".repeat(MAX_NOTIFY_BYTES + 1);
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, &huge).await,
            "413"
        );
        assert!(rx.try_recv().is_err());
        // None of that used up the number.
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, &body).await,
            "200"
        );
        assert!(rx.recv().await.is_some());
    }

    #[tokio::test]
    async fn other_hosts_get_no_answer() {
        let (addr, _slots, mut rx) =
            listener("192.168.1.45".parse().unwrap(), Some("uuid:1")).await;
        assert_eq!(
            notify(addr, "/event/t/avt", "uuid:1", 0, &propertyset(AVT)).await,
            ""
        );
        assert!(rx.try_recv().is_err());
    }

    #[tokio::test]
    async fn an_event_before_the_subscribe_answer_waits_for_its_sid() {
        let (addr, slots, mut rx) = listener(LOCAL, None).await;
        let sent = tokio::spawn(async move {
            notify(addr, "/event/t/avt", "uuid:9", 0, &propertyset(AVT)).await
        });
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert!(rx.try_recv().is_err());
        slots[0].set_sid(Some("uuid:9".into()));
        assert_eq!(sent.await.unwrap(), "200");
        assert!(rx.recv().await.is_some());
    }
}
