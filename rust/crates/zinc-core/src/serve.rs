//! Local media server: lets a renderer fetch a file that lives on this device.
//!
//! Requirements come from Phase 0 P0-13 (LG webOS): `HEAD` must succeed (a 405 aborts
//! `SetAVTransportURI` with UPnP 716), and responses carry `Content-Length`, `Content-Type`,
//! `Accept-Ranges: bytes` and `Content-Range` on 206. DLNA headers are optional but sent for
//! compatibility with stricter renderers.
//!
//! Security model (Blueprint §3, P0-13 §7, P0-24):
//! * Binds to one LAN IPv4 address (the one that routes to the TV), never `0.0.0.0`.
//! * Each shared file gets a 128-bit token from the OS CSPRNG; only one file is shared at a time.
//! * Only the renderer the file was shared for may fetch it (peer-address allowlist). Every
//!   other request, including a wrong token or a wrong peer, gets the same `404`.
//! * Shares end on [`MediaServer::stop`], on a new share, on engine shutdown, and after
//!   [`MAX_SHARE_LIFETIME`].
//! * Read-only, `GET`/`HEAD` only, bounded request head, bounded time per request, bounded
//!   concurrent connections. Tokens never appear in logs.

use crate::error::{CoreError, Result};
use std::collections::HashMap;
use std::fs::File;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4, UdpSocket};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::runtime::Handle;
use tokio::sync::Semaphore;
use tokio_util::sync::CancellationToken;

/// Hard upper bound on how long one share stays valid.
pub const MAX_SHARE_LIFETIME: Duration = Duration::from_secs(12 * 3600);
const MAX_HEAD_BYTES: usize = 8 * 1024;
const HEAD_TIMEOUT: Duration = Duration::from_secs(10);
const WRITE_TIMEOUT: Duration = Duration::from_secs(30);
const MAX_CONNECTIONS: usize = 16;
const CHUNK: usize = 64 * 1024;

/// One shared file.
struct Asset {
    file: Arc<File>,
    size: u64,
    mime: String,
    peer: IpAddr,
    expires: Instant,
}

struct Listening {
    addr: SocketAddrV4,
    cancel: CancellationToken,
}

#[derive(Default)]
struct State {
    listening: Option<Listening>,
    assets: HashMap<String, Asset>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The local media server. Cheap to clone; all clones share state.
#[derive(Clone)]
pub struct MediaServer {
    state: Arc<Mutex<State>>,
    parent: CancellationToken,
    allow_loopback: bool,
}

impl MediaServer {
    /// `parent` is the engine's shutdown token; the listener stops with it.
    #[must_use]
    pub fn new(parent: CancellationToken, allow_loopback: bool) -> Self {
        Self {
            state: Arc::new(Mutex::new(State::default())),
            parent,
            allow_loopback,
        }
    }

    /// Shares `file` with the renderer at `peer` and returns the URL to cast.
    ///
    /// Any previously shared file is revoked first (one active share). The listener is bound
    /// to `local` (or rebound if it was bound to another address).
    ///
    /// # Errors
    /// [`CoreError::InvalidDevice`] for a non-LAN peer, [`CoreError::UnsupportedMedia`] for an
    /// unreadable or empty file, [`CoreError::NetworkUnavailable`] if the address can't be bound.
    pub async fn share(
        &self,
        handle: &Handle,
        file: File,
        mime: &str,
        file_name: &str,
        peer: Ipv4Addr,
        local: Ipv4Addr,
    ) -> Result<String> {
        if !self.allow_loopback && (peer.is_loopback() || local.is_loopback()) {
            return Err(CoreError::InvalidDevice {
                detail: "loopback addresses are not allowed for media sharing".into(),
            });
        }
        let meta = file.metadata().map_err(|e| CoreError::UnsupportedMedia {
            detail: format!("file can't be read: {e}"),
        })?;
        if !meta.is_file() || meta.len() == 0 {
            return Err(CoreError::UnsupportedMedia {
                detail: "not a readable, non-empty file".into(),
            });
        }
        let addr = self.ensure_listening(handle, local).await?;
        let token = new_token()?;
        let path_name = safe_file_name(file_name, mime);
        let mut st = lock(&self.state);
        st.assets.clear(); // one active share
        st.assets.insert(
            token.clone(),
            Asset {
                file: Arc::new(file),
                size: meta.len(),
                mime: mime.to_string(),
                peer: IpAddr::V4(peer),
                expires: Instant::now() + MAX_SHARE_LIFETIME,
            },
        );
        Ok(format!("http://{addr}/media/{token}/{path_name}"))
    }

    /// Revokes every share and closes the listener. Idempotent.
    pub fn stop(&self) {
        let mut st = lock(&self.state);
        st.assets.clear();
        if let Some(l) = st.listening.take() {
            l.cancel.cancel();
        }
    }

    /// Whether a file is currently shared.
    #[must_use]
    pub fn is_sharing(&self) -> bool {
        !lock(&self.state).assets.is_empty()
    }

    async fn ensure_listening(&self, handle: &Handle, local: Ipv4Addr) -> Result<SocketAddrV4> {
        {
            let mut st = lock(&self.state);
            if let Some(l) = &st.listening {
                if *l.addr.ip() == local && !l.cancel.is_cancelled() {
                    return Ok(l.addr);
                }
            }
            if let Some(old) = st.listening.take() {
                old.cancel.cancel();
            }
        }
        let listener = TcpListener::bind(SocketAddrV4::new(local, 0))
            .await
            .map_err(|e| CoreError::NetworkUnavailable {
                detail: format!("can't open the media server on {local}: {e}"),
            })?;
        let addr = match listener.local_addr() {
            Ok(SocketAddr::V4(a)) => a,
            _ => {
                return Err(CoreError::internal(
                    "media server bound to a non-IPv4 address",
                ))
            }
        };
        let cancel = self.parent.child_token();
        lock(&self.state).listening = Some(Listening {
            addr,
            cancel: cancel.clone(),
        });
        let state = Arc::clone(&self.state);
        handle.spawn(accept_loop(listener, state, cancel));
        log::info!("media server listening on {addr}");
        Ok(addr)
    }
}

/// The local IPv4 address the OS would use to reach `peer` (no packet is sent).
///
/// # Errors
/// [`CoreError::NetworkUnavailable`] if there is no route.
pub fn local_address_towards(peer: Ipv4Addr) -> Result<Ipv4Addr> {
    let sock =
        UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).map_err(|e| CoreError::NetworkUnavailable {
            detail: format!("no local socket: {e}"),
        })?;
    sock.connect((peer, 9))
        .map_err(|e| CoreError::NetworkUnavailable {
            detail: format!("no route to {peer}: {e}"),
        })?;
    match sock.local_addr() {
        Ok(SocketAddr::V4(a)) if !a.ip().is_unspecified() => Ok(*a.ip()),
        _ => Err(CoreError::NetworkUnavailable {
            detail: format!("no local IPv4 address towards {peer}"),
        }),
    }
}

fn new_token() -> Result<String> {
    use ring::rand::SecureRandom;
    let mut b = [0u8; 16];
    ring::rand::SystemRandom::new()
        .fill(&mut b)
        .map_err(|_| CoreError::internal("secure random source unavailable"))?;
    Ok(b.iter().map(|x| format!("{x:02x}")).collect())
}

/// ASCII-only name ending in an extension that matches `mime`, so renderers that sniff the
/// URL see the right type.
#[must_use]
pub fn safe_file_name(name: &str, mime: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or(name);
    let stem: String = base
        .rsplit_once('.')
        .map_or(name, |(s, _)| s)
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .take(60)
        .collect();
    let stem = if stem.trim_matches('_').is_empty() {
        "media".to_string()
    } else {
        stem
    };
    format!("{stem}.{}", extension_for(mime))
}

fn extension_for(mime: &str) -> &'static str {
    match mime {
        "video/x-matroska" => "mkv",
        "video/webm" => "webm",
        "video/mp2t" => "ts",
        "video/quicktime" => "mov",
        "video/x-msvideo" => "avi",
        "audio/mpeg" => "mp3",
        "audio/aac" => "aac",
        "audio/mp4" | "audio/x-m4a" => "m4a",
        "audio/flac" => "flac",
        "audio/wav" | "audio/x-wav" => "wav",
        "audio/ogg" => "ogg",
        _ => "mp4",
    }
}

async fn accept_loop(listener: TcpListener, state: Arc<Mutex<State>>, cancel: CancellationToken) {
    let permits = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    loop {
        let accepted = tokio::select! {
            () = cancel.cancelled() => break,
            a = listener.accept() => a,
        };
        let Ok((stream, peer)) = accepted else {
            continue;
        };
        let Ok(permit) = Arc::clone(&permits).try_acquire_owned() else {
            drop(stream); // over capacity: refuse rather than queue
            continue;
        };
        let state = Arc::clone(&state);
        let cancel = cancel.clone();
        tokio::spawn(async move {
            tokio::select! {
                () = cancel.cancelled() => {},
                () = handle_connection(stream, peer.ip(), state) => {},
            }
            drop(permit);
        });
    }
    log::info!("media server stopped");
}

/// Parsed request head.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct RequestHead {
    pub method: String,
    pub path: String,
    pub range: Option<String>,
}

/// Parses an HTTP/1.x request head. `None` for anything malformed.
pub(crate) fn parse_head(head: &str) -> Option<RequestHead> {
    let mut lines = head.split("\r\n");
    let mut parts = lines.next()?.split(' ');
    let method = parts.next()?.to_string();
    let path = parts.next()?.to_string();
    let version = parts.next()?;
    if parts.next().is_some() || !version.starts_with("HTTP/1.") || !path.starts_with('/') {
        return None;
    }
    let mut range = None;
    for line in lines {
        if line.is_empty() {
            break;
        }
        let (name, value) = line.split_once(':')?;
        if name.trim().eq_ignore_ascii_case("range") {
            range = Some(value.trim().to_string());
        }
    }
    Some(RequestHead {
        method,
        path,
        range,
    })
}

/// Byte range to serve.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum RangeSpec {
    Full,
    Partial(u64, u64), // inclusive
    Unsatisfiable,
}

/// RFC 9110 single byte range. Multiple ranges are answered with the full body (allowed).
pub(crate) fn parse_range(header: Option<&str>, size: u64) -> RangeSpec {
    let Some(h) = header else {
        return RangeSpec::Full;
    };
    let Some(spec) = h.strip_prefix("bytes=") else {
        return RangeSpec::Full;
    };
    if spec.contains(',') {
        return RangeSpec::Full;
    }
    let Some((a, b)) = spec.trim().split_once('-') else {
        return RangeSpec::Unsatisfiable;
    };
    let (a, b) = (a.trim(), b.trim());
    let last = size.saturating_sub(1);
    match (a.is_empty(), b.is_empty()) {
        (true, false) => match b.parse::<u64>() {
            Ok(0) | Err(_) => RangeSpec::Unsatisfiable,
            Ok(n) => RangeSpec::Partial(size.saturating_sub(n), last),
        },
        (false, _) => {
            let Ok(start) = a.parse::<u64>() else {
                return RangeSpec::Unsatisfiable;
            };
            if start >= size {
                return RangeSpec::Unsatisfiable;
            }
            let end = if b.is_empty() {
                last
            } else {
                match b.parse::<u64>() {
                    Ok(e) if e >= start => e.min(last),
                    _ => return RangeSpec::Unsatisfiable,
                }
            };
            RangeSpec::Partial(start, end)
        }
        (true, true) => RangeSpec::Unsatisfiable,
    }
}

/// `/media/<32 hex>/<name>` → token.
pub(crate) fn token_from_path(path: &str) -> Option<&str> {
    let rest = path.strip_prefix("/media/")?;
    let (token, name) = rest.split_once('/')?;
    let ok = token.len() == 32
        && token.bytes().all(|b| b.is_ascii_hexdigit())
        && !name.is_empty()
        && !name.contains('/');
    ok.then_some(token)
}

const DLNA_FEATURES: &str =
    "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

async fn handle_connection(mut stream: TcpStream, peer: IpAddr, state: Arc<Mutex<State>>) {
    let head = match tokio::time::timeout(HEAD_TIMEOUT, read_head(&mut stream)).await {
        Ok(Ok(h)) => h,
        Ok(Err(status)) => {
            let _ = respond_empty(&mut stream, status, &[]).await;
            return;
        }
        Err(_) => return,
    };
    let Some(req) = parse_head(&head) else {
        let _ = respond_empty(&mut stream, 400, &[]).await;
        return;
    };
    // Same answer for a wrong token, an expired share or a wrong peer: nothing to probe.
    let asset = token_from_path(&req.path).and_then(|t| {
        let mut st = lock(&state);
        let expired = st.assets.get(t).is_some_and(|a| Instant::now() > a.expires);
        if expired {
            st.assets.remove(t);
        }
        st.assets
            .get(t)
            .filter(|a| a.peer == peer)
            .map(|a| (Arc::clone(&a.file), a.size, a.mime.clone()))
    });
    let Some((file, size, mime)) = asset else {
        log::info!("media server: 404 for {peer} {}", req.method);
        let _ = respond_empty(&mut stream, 404, &[]).await;
        return;
    };
    let is_head = match req.method.as_str() {
        "GET" => false,
        "HEAD" => true,
        _ => {
            let _ = respond_empty(&mut stream, 405, &[("Allow", "GET, HEAD".to_string())]).await;
            return;
        }
    };
    let (status, start, end) = match parse_range(req.range.as_deref(), size) {
        RangeSpec::Full => (200, 0, size - 1),
        RangeSpec::Partial(s, e) => (206, s, e),
        RangeSpec::Unsatisfiable => {
            let _ = respond_empty(
                &mut stream,
                416,
                &[("Content-Range", format!("bytes */{size}"))],
            )
            .await;
            return;
        }
    };
    let len = end - start + 1;
    log::info!(
        "media server: {} {status} {peer} bytes {start}-{end}/{size}",
        req.method
    );
    let mut headers = vec![
        ("Content-Type", mime),
        ("Content-Length", len.to_string()),
        ("Accept-Ranges", "bytes".to_string()),
        ("transferMode.dlna.org", "Streaming".to_string()),
        ("contentFeatures.dlna.org", DLNA_FEATURES.to_string()),
    ];
    if status == 206 {
        headers.push(("Content-Range", format!("bytes {start}-{end}/{size}")));
    }
    if write_head(&mut stream, status, &headers).await.is_err() || is_head {
        return;
    }
    let mut offset = start;
    let stop = end + 1;
    while offset < stop {
        let want = usize::try_from((stop - offset).min(CHUNK as u64)).unwrap_or(CHUNK);
        let f = Arc::clone(&file);
        let read = tokio::task::spawn_blocking(move || read_at(&f, offset, want)).await;
        let Ok(Ok(buf)) = read else { return };
        if buf.is_empty() {
            return; // file shrank
        }
        match tokio::time::timeout(WRITE_TIMEOUT, stream.write_all(&buf)).await {
            Ok(Ok(())) => offset += buf.len() as u64,
            _ => return, // client went away or stalled
        }
    }
    let _ = stream.flush().await;
}

#[cfg(unix)]
fn read_at(file: &File, offset: u64, len: usize) -> std::io::Result<Vec<u8>> {
    use std::os::unix::fs::FileExt;
    let mut buf = vec![0u8; len];
    let n = file.read_at(&mut buf, offset)?;
    buf.truncate(n);
    Ok(buf)
}

#[cfg(not(unix))]
fn read_at(file: &File, offset: u64, len: usize) -> std::io::Result<Vec<u8>> {
    use std::os::windows::fs::FileExt;
    let mut buf = vec![0u8; len];
    let n = file.seek_read(&mut buf, offset)?;
    buf.truncate(n);
    Ok(buf)
}

/// Reads up to the blank line. `Err(status)` for an oversized or non-UTF-8 head.
async fn read_head(stream: &mut TcpStream) -> std::result::Result<String, u16> {
    let mut buf = Vec::with_capacity(1024);
    let mut chunk = [0u8; 1024];
    loop {
        let n = stream.read(&mut chunk).await.map_err(|_| 400u16)?;
        if n == 0 {
            return Err(400);
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(end) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            buf.truncate(end + 2);
            return String::from_utf8(buf).map_err(|_| 400);
        }
        if buf.len() > MAX_HEAD_BYTES {
            return Err(431);
        }
    }
}

fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        206 => "Partial Content",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        416 => "Range Not Satisfiable",
        431 => "Request Header Fields Too Large",
        _ => "Error",
    }
}

async fn write_head(
    stream: &mut TcpStream,
    status: u16,
    headers: &[(&str, String)],
) -> std::io::Result<()> {
    let mut out = format!("HTTP/1.1 {status} {}\r\n", reason(status));
    for (k, v) in headers {
        out.push_str(k);
        out.push_str(": ");
        out.push_str(v);
        out.push_str("\r\n");
    }
    out.push_str("Server: ZincCast\r\nConnection: close\r\n\r\n");
    match tokio::time::timeout(WRITE_TIMEOUT, stream.write_all(out.as_bytes())).await {
        Ok(r) => r,
        Err(_) => Err(std::io::ErrorKind::TimedOut.into()),
    }
}

async fn respond_empty(
    stream: &mut TcpStream,
    status: u16,
    extra: &[(&str, String)],
) -> std::io::Result<()> {
    let mut headers: Vec<(&str, String)> = extra.to_vec();
    headers.push(("Content-Length", "0".to_string()));
    write_head(stream, status, &headers).await?;
    stream.flush().await
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn parses_ranges() {
        assert_eq!(parse_range(None, 100), RangeSpec::Full);
        assert_eq!(
            parse_range(Some("bytes=0-"), 100),
            RangeSpec::Partial(0, 99)
        );
        assert_eq!(
            parse_range(Some("bytes=10-19"), 100),
            RangeSpec::Partial(10, 19)
        );
        assert_eq!(
            parse_range(Some("bytes=90-500"), 100),
            RangeSpec::Partial(90, 99)
        );
        assert_eq!(
            parse_range(Some("bytes=-10"), 100),
            RangeSpec::Partial(90, 99)
        );
        assert_eq!(
            parse_range(Some("bytes=-500"), 100),
            RangeSpec::Partial(0, 99)
        );
        assert_eq!(
            parse_range(Some("bytes=100-"), 100),
            RangeSpec::Unsatisfiable
        );
        assert_eq!(
            parse_range(Some("bytes=20-10"), 100),
            RangeSpec::Unsatisfiable
        );
        assert_eq!(parse_range(Some("bytes=-0"), 100), RangeSpec::Unsatisfiable);
        assert_eq!(
            parse_range(Some("bytes=abc"), 100),
            RangeSpec::Unsatisfiable
        );
        assert_eq!(parse_range(Some("bytes=0-1,5-6"), 100), RangeSpec::Full);
        assert_eq!(parse_range(Some("items=0-1"), 100), RangeSpec::Full);
    }

    #[test]
    fn parses_heads_and_tokens() {
        let h = parse_head("HEAD /media/0123456789abcdef0123456789abcdef/a.mp4 HTTP/1.1\r\nHost: x\r\nRANGE: bytes=0-1\r\n").unwrap();
        assert_eq!(h.method, "HEAD");
        assert_eq!(h.range.as_deref(), Some("bytes=0-1"));
        assert_eq!(
            token_from_path(&h.path),
            Some("0123456789abcdef0123456789abcdef")
        );
        assert!(parse_head("GET http://evil/ HTTP/1.1\r\n").is_none());
        assert!(parse_head("GET / HTTP/2\r\n").is_none());
        assert!(parse_head("GET /a HTTP/1.1 extra\r\n").is_none());
        assert_eq!(token_from_path("/media/short/a.mp4"), None);
        assert_eq!(
            token_from_path("/media/0123456789abcdef0123456789abcdef/../x"),
            None
        );
        assert_eq!(token_from_path("/etc/passwd"), None);
    }

    #[test]
    fn names_are_ascii_with_the_right_extension() {
        assert_eq!(
            safe_file_name("Holiday clip (1).MOV", "video/quicktime"),
            "Holiday_clip__1_.mov"
        );
        assert_eq!(
            safe_file_name("../../etc/passwd", "video/mp4"),
            "______etc_passwd.mp4"
        );
        assert_eq!(safe_file_name("日本", "video/x-matroska"), "media.mkv");
    }

    #[test]
    fn tokens_are_128_bit_hex_and_unique() {
        let a = new_token().unwrap();
        let b = new_token().unwrap();
        assert_eq!(a.len(), 32);
        assert!(a.bytes().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(a, b);
    }

    async fn request(addr: &str, raw: &str) -> (String, Vec<u8>) {
        let mut s = TcpStream::connect(addr).await.unwrap();
        s.write_all(raw.as_bytes()).await.unwrap();
        let mut out = Vec::new();
        s.read_to_end(&mut out).await.unwrap();
        let split = out.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4;
        (
            String::from_utf8_lossy(&out[..split]).to_string(),
            out[split..].to_vec(),
        )
    }

    fn temp_file(bytes: &[u8]) -> File {
        let path = std::env::temp_dir().join(format!("zinc-serve-{}", new_token().unwrap()));
        std::fs::File::create(&path)
            .unwrap()
            .write_all(bytes)
            .unwrap();
        let f = File::open(&path).unwrap();
        let _ = std::fs::remove_file(&path); // the open handle keeps the data readable
        f
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn serves_head_full_and_ranges_only_to_the_renderer() {
        let data: Vec<u8> = (0..=255u8).cycle().take(200_000).collect();
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let url = server
            .share(
                &Handle::current(),
                temp_file(&data),
                "video/mp4",
                "clip.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        let rest = url.strip_prefix("http://").unwrap();
        let (addr, path) = rest.split_once('/').unwrap();
        let path = format!("/{path}");
        assert!(path.ends_with("/clip.mp4"));

        let (h, body) = request(addr, &format!("HEAD {path} HTTP/1.1\r\nHost: x\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 200"), "{h}");
        assert!(h.contains("Content-Length: 200000") && h.contains("Accept-Ranges: bytes"));
        assert!(h.contains("Content-Type: video/mp4") && h.contains("contentFeatures.dlna.org"));
        assert!(body.is_empty());

        let (h, body) = request(addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 200"));
        assert_eq!(body, data);

        let (h, body) = request(
            addr,
            &format!("GET {path} HTTP/1.1\r\nRange: bytes=100000-100009\r\n\r\n"),
        )
        .await;
        assert!(
            h.starts_with("HTTP/1.1 206")
                && h.contains("Content-Range: bytes 100000-100009/200000"),
            "{h}"
        );
        assert_eq!(body, &data[100_000..100_010]);

        let (h, _) = request(
            addr,
            &format!("GET {path} HTTP/1.1\r\nRange: bytes=999999-\r\n\r\n"),
        )
        .await;
        assert!(h.starts_with("HTTP/1.1 416") && h.contains("bytes */200000"));

        let (h, _) = request(addr, &format!("POST {path} HTTP/1.1\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 405") && h.contains("Allow: GET, HEAD"));

        let wrong = format!("/media/{}/clip.mp4", "0".repeat(32));
        let (h, _) = request(addr, &format!("GET {wrong} HTTP/1.1\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 404"));

        // Oversized head: the server answers 431 and closes; the client may see the reply or,
        // because it was still sending, a connection reset. Either way nothing is served.
        let huge = format!("GET {path} HTTP/1.1\r\nX: {}\r\n\r\n", "a".repeat(10_000));
        let mut s = TcpStream::connect(addr).await.unwrap();
        let _ = s.write_all(huge.as_bytes()).await;
        let mut out = Vec::new();
        let _ = s.read_to_end(&mut out).await;
        let text = String::from_utf8_lossy(&out);
        assert!(out.is_empty() || text.starts_with("HTTP/1.1 431"), "{text}");

        server.stop();
        assert!(!server.is_sharing());
        assert!(
            TcpStream::connect(addr).await.is_err() || {
                // the accept loop may need a moment to drop the listener
                tokio::time::sleep(Duration::from_millis(100)).await;
                TcpStream::connect(addr).await.is_err()
            }
        );
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn other_peers_and_revoked_shares_get_404() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        // Shared for a different renderer: the loopback client is not allowed.
        let url = server
            .share(
                &Handle::current(),
                temp_file(b"hello"),
                "video/mp4",
                "a.mp4",
                Ipv4Addr::new(192, 168, 1, 45),
                lo,
            )
            .await
            .unwrap();
        let rest = url.strip_prefix("http://").unwrap();
        let (addr, path) = rest.split_once('/').unwrap();
        let (h, _) = request(addr, &format!("GET /{path} HTTP/1.1\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 404"), "{h}");

        // A new share revokes the old token.
        let first = server
            .share(
                &Handle::current(),
                temp_file(b"one"),
                "video/mp4",
                "1.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        let _second = server
            .share(
                &Handle::current(),
                temp_file(b"two"),
                "video/mp4",
                "2.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        let p1 = first
            .strip_prefix("http://")
            .unwrap()
            .split_once('/')
            .unwrap()
            .1
            .to_string();
        let (h, _) = request(addr, &format!("GET /{p1} HTTP/1.1\r\n\r\n")).await;
        assert!(h.starts_with("HTTP/1.1 404"), "{h}");
        server.stop();
    }

    #[tokio::test]
    async fn refuses_loopback_unless_allowed() {
        let server = MediaServer::new(CancellationToken::new(), false);
        let lo = Ipv4Addr::LOCALHOST;
        let e = server
            .share(
                &Handle::current(),
                temp_file(b"x"),
                "video/mp4",
                "a.mp4",
                lo,
                lo,
            )
            .await
            .unwrap_err();
        assert!(matches!(e, CoreError::InvalidDevice { .. }));
    }

    #[tokio::test]
    async fn refuses_empty_files() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let e = server
            .share(
                &Handle::current(),
                temp_file(b""),
                "video/mp4",
                "a.mp4",
                lo,
                lo,
            )
            .await
            .unwrap_err();
        assert!(matches!(e, CoreError::UnsupportedMedia { .. }));
    }
}
