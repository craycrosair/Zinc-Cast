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
//!
//! **Live relay shares** ([`MediaServer::share_live`]) follow the same rules (token, single
//! renderer, one active share, lifetime). Instead of a file, a `GET` streams a public HLS
//! source as continuous MPEG-TS through [`crate::relay::feed`], with no `Content-Length` and
//! no byte ranges. Revoking the share ends every feed in progress. A finished video can begin
//! anywhere: [`MediaServer::reposition`] gives a new address under the same token.
//!
//! **Proxy shares** ([`MediaServer::share_proxy`]) pass a public file through for TVs that
//! can't fetch it themselves (the LG webOS TV can't fetch `https`, UPnP 716). The TV's byte
//! range is forwarded to the origin through the stream policy's client; nothing is cached.
//!
//! **Subtitles** ([`MediaServer::attach_subtitles`]) join the current share: the video and its
//! WebVTT tracks sit behind the same token, renderer and lifetime
//! (`/media/<token>/subtitles-0.vtt`), and go when the share goes. Only the subtitle resources
//! answer cross-origin requests (`Access-Control-Allow-Origin: *`, and `OPTIONS` preflights): a
//! Chromecast's player loads them from its own web page. The token and the renderer are checked
//! before anything else, a preflight included, so a page elsewhere learns nothing.
//!
//! A DLNA TV gets one SRT file instead ([`MediaServer::attach_srt`], `/media/<token>/subtitles.srt`),
//! made when it asks for it: its times count from where the stream it was given begins.

use crate::error::{CoreError, Result};
use crate::net::door::Door;
use crate::relay::{Choice, FeedMeter, FeedPlan, FeedTiming, Fetch, Resolved};
use crate::subtitles::Subtitles;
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
/// Largest piece of a file after which the connection stays open.
const KEEP_FOR: u64 = 4 * 1024 * 1024;
/// How long a connection waits for its next request.
const IDLE_TIMEOUT: Duration = Duration::from_secs(20);
const WRITE_TIMEOUT: Duration = Duration::from_secs(30);
/// How long a TV may leave a film unread: a paused TV stops reading and goes on where it was. One
/// that is gone is noticed by TCP itself.
const FILM_PATIENCE: Duration = Duration::from_secs(45 * 60);
const MAX_CONNECTIONS: usize = 32;
const CHUNK: usize = 256 * 1024;
/// How long an SRT file waits for the stream it belongs to; less than a TV waits for a file.
const SRT_PATIENCE: Duration = Duration::from_secs(4);
/// Most subtitle tracks on one share.
pub const MAX_SUBTITLE_TRACKS: usize = 8;

/// What a share serves.
#[derive(Clone)]
enum Source {
    File {
        file: Arc<File>,
        size: u64,
        mime: String,
    },
    Live {
        source: url::Url,
        fetcher: Arc<dyn Fetch>,
        /// The playlist of a finished video.
        vod: Option<Arc<Resolved>>,
        choice: Choice,
        /// Delivery at the address given out last ([`live_name`] of its start).
        meter: Arc<FeedMeter>,
        start: Duration,
        /// Cancelled when the share is revoked; ends feeds in progress.
        cancel: CancellationToken,
    },
    /// A public file the TV can't fetch itself (https), passed through with byte ranges.
    Proxy {
        source: url::Url,
        client: crate::net::PublicHttpClient,
        mime: String,
        size: Option<u64>,
        ranges: bool,
        cancel: CancellationToken,
    },
}

/// One share.
struct Asset {
    source: Source,
    /// Converted WebVTT documents ([`crate::subtitles`]).
    subtitles: Vec<Arc<[u8]>>,
    /// Subtitles for a TV that wants an SRT file.
    srt: Option<Arc<Subtitles>>,
    peer: IpAddr,
    expires: Instant,
}

/// What one request path names inside a share.
enum Resource {
    /// The media, and the address of its SRT file for a TV that asks for it in a header.
    Media(Source, Option<String>),
    Subtitle(Arc<[u8]>),
    /// An SRT file for a stream that was asked to begin at a place. The meter knows where it
    /// did begin, if it is the stream given out last.
    Srt(Arc<Subtitles>, Duration, Option<Arc<FeedMeter>>),
}

impl Asset {
    /// Where the stream behind the address given out last begins.
    fn start(&self) -> Duration {
        match &self.source {
            Source::Live { start, .. } => *start,
            Source::File { .. } | Source::Proxy { .. } => Duration::ZERO,
        }
    }

    /// What the last part of a path names.
    fn resource(&self, path: &str, address: impl Fn(&str) -> String) -> Option<Resource> {
        if path.ends_with(SUBTITLE_SUFFIX) {
            let i = subtitle_index(path)?;
            return self.subtitles.get(i).cloned().map(Resource::Subtitle);
        }
        if let Some(at) = srt_start(path) {
            let meter = match &self.source {
                Source::Live { start, meter, .. } if *start == at => Some(Arc::clone(meter)),
                _ => None,
            };
            return Some(Resource::Srt(self.srt.clone()?, at, meter));
        }
        let at = live_start(path).unwrap_or(self.start());
        let srt = self.srt.as_ref().map(|_| address(&srt_name(at)));
        Some(Resource::Media(self.source.clone(), srt))
    }

    fn revoke(&self) {
        if let Source::Live { cancel, .. } | Source::Proxy { cancel, .. } = &self.source {
            cancel.cancel();
        }
    }

    fn is_relay(&self) -> bool {
        matches!(self.source, Source::Live { .. } | Source::Proxy { .. })
    }
}

/// Revokes every share (one active share at a time).
fn revoke_all(st: &mut State) {
    for a in st.assets.values() {
        a.revoke();
    }
    st.assets.clear();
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
        revoke_all(&mut st); // one active share
        st.assets.insert(
            token.clone(),
            Asset {
                source: Source::File {
                    file: Arc::new(file),
                    size: meta.len(),
                    mime: mime.to_string(),
                },
                subtitles: Vec::new(),
                srt: None,
                peer: IpAddr::V4(peer),
                expires: Instant::now() + MAX_SHARE_LIFETIME,
            },
        );
        Ok(format!("http://{addr}/media/{token}/{path_name}"))
    }

    /// Shares an HLS `source` with the renderer at `peer` as continuous MPEG-TS and returns
    /// the URL to cast. `source` must already be validated by the stream policy; `fetcher`
    /// downloads it. `vod` is the playlist of a finished video, which may begin at `start`.
    /// Any previous share is revoked first.
    ///
    /// # Errors
    /// [`CoreError::InvalidDevice`] for a loopback peer, [`CoreError::NetworkUnavailable`] if
    /// the address can't be bound.
    #[allow(clippy::too_many_arguments)]
    pub async fn share_live(
        &self,
        handle: &Handle,
        source: url::Url,
        fetcher: Arc<dyn Fetch>,
        vod: Option<Arc<Resolved>>,
        choice: Choice,
        start: Duration,
        peer: Ipv4Addr,
        local: Ipv4Addr,
    ) -> Result<String> {
        if !self.allow_loopback && (peer.is_loopback() || local.is_loopback()) {
            return Err(CoreError::InvalidDevice {
                detail: "loopback addresses are not allowed for media sharing".into(),
            });
        }
        let addr = self.ensure_listening(handle, local).await?;
        let token = new_token()?;
        // Downloaded ahead of the TV; what is made on this phone is made ahead by its maker.
        let fetcher: Arc<dyn Fetch> = if fetcher.made().is_some() {
            fetcher
        } else {
            Arc::new(crate::relay::ahead::Ahead::new(fetcher))
        };
        if let Some(v) = &vod {
            v.prepare(&*fetcher, start);
        }
        let mut st = lock(&self.state);
        revoke_all(&mut st);
        let cancel = st
            .listening
            .as_ref()
            .map_or_else(CancellationToken::new, |l| l.cancel.child_token());
        st.assets.insert(
            token.clone(),
            Asset {
                source: Source::Live {
                    source,
                    fetcher,
                    vod,
                    choice,
                    meter: Arc::new(FeedMeter::starting_at(start)),
                    start,
                    cancel,
                },
                subtitles: Vec::new(),
                srt: None,
                peer: IpAddr::V4(peer),
                expires: Instant::now() + MAX_SHARE_LIFETIME,
            },
        );
        Ok(format!("http://{addr}/media/{token}/{}", live_name(start)))
    }

    /// The finished video being relayed will go on at `at`: it is fetched from there at once.
    pub(crate) fn prepare(&self, at: Duration) {
        let found = lock(&self.state)
            .assets
            .values()
            .find_map(|a| match &a.source {
                Source::Live { fetcher, vod, .. } => Some((fetcher.clone(), vod.clone()?)),
                _ => None,
            });
        if let Some((fetcher, vod)) = found {
            vod.prepare(&*fetcher, at);
        }
    }

    /// A new address for the finished video being relayed, beginning at `start`. The old address
    /// keeps working for a TV that is still reading it, but no longer counts for the state of
    /// the relay. `None` if no finished video is relayed.
    #[must_use]
    pub fn reposition(&self, to: Duration) -> Option<String> {
        let mut st = lock(&self.state);
        let addr = st.listening.as_ref().map(|l| l.addr)?;
        st.assets
            .iter_mut()
            .find_map(|(token, a)| match &mut a.source {
                Source::Live {
                    vod: Some(_),
                    meter,
                    start,
                    ..
                } => {
                    *meter = Arc::new(FeedMeter::starting_at(to));
                    *start = to;
                    Some(format!("http://{addr}/media/{token}/{}", live_name(to)))
                }
                _ => None,
            })
    }

    /// Delivery of the relayed stream, at the address given out last.
    #[must_use]
    pub fn live_meter(&self) -> Option<Arc<FeedMeter>> {
        lock(&self.state)
            .assets
            .values()
            .find_map(|a| match &a.source {
                Source::Live { meter, .. } => Some(Arc::clone(meter)),
                Source::File { .. } | Source::Proxy { .. } => None,
            })
    }

    /// Shares a public file (normally `https`, which many TVs can't fetch) with the renderer
    /// at `peer` by passing it through, byte ranges included when the origin supports them.
    /// `source` must already be validated by the stream policy and probed
    /// ([`crate::source::probe_progressive`]). Any previous share is revoked first.
    ///
    /// # Errors
    /// As [`MediaServer::share_live`].
    #[allow(clippy::too_many_arguments)]
    pub async fn share_proxy(
        &self,
        handle: &Handle,
        source: url::Url,
        client: crate::net::PublicHttpClient,
        info: crate::source::ProgressiveInfo,
        file_name: &str,
        peer: Ipv4Addr,
        local: Ipv4Addr,
    ) -> Result<String> {
        if !self.allow_loopback && (peer.is_loopback() || local.is_loopback()) {
            return Err(CoreError::InvalidDevice {
                detail: "loopback addresses are not allowed for media sharing".into(),
            });
        }
        let addr = self.ensure_listening(handle, local).await?;
        let token = new_token()?;
        let path_name = safe_file_name(file_name, &info.mime);
        let mut st = lock(&self.state);
        revoke_all(&mut st);
        let cancel = st
            .listening
            .as_ref()
            .map_or_else(CancellationToken::new, |l| l.cancel.child_token());
        st.assets.insert(
            token.clone(),
            Asset {
                source: Source::Proxy {
                    source,
                    client,
                    mime: info.mime,
                    size: info.size,
                    ranges: info.ranges,
                    cancel,
                },
                subtitles: Vec::new(),
                srt: None,
                peer: IpAddr::V4(peer),
                expires: Instant::now() + MAX_SHARE_LIFETIME,
            },
        );
        Ok(format!("http://{addr}/media/{token}/{path_name}"))
    }

    /// Adds WebVTT `tracks` to the share behind `media_url` and returns one URL per track, in
    /// order. Tracks attached before are replaced (a new timing offset, another language). The
    /// tracks must come from [`crate::subtitles::to_webvtt`], which makes them safe to serve.
    ///
    /// # Errors
    /// [`CoreError::InvalidState`] if `media_url` is not an active share of this server,
    /// [`CoreError::UnsupportedMedia`] for more than [`MAX_SUBTITLE_TRACKS`] or a track larger
    /// than [`crate::subtitles::MAX_OUTPUT_BYTES`].
    pub fn attach_subtitles(
        &self,
        media_url: &url::Url,
        tracks: Vec<crate::subtitles::WebVtt>,
    ) -> Result<Vec<String>> {
        if tracks.len() > MAX_SUBTITLE_TRACKS
            || tracks
                .iter()
                .any(|t| t.text.len() > crate::subtitles::MAX_OUTPUT_BYTES)
        {
            return Err(CoreError::UnsupportedMedia {
                detail: "too many or too large subtitle tracks".into(),
            });
        }
        let not_shared = || CoreError::InvalidState {
            detail: "subtitles need an active share".into(),
        };
        let mut st = lock(&self.state);
        let addr = st
            .listening
            .as_ref()
            .filter(|l| !l.cancel.is_cancelled() && is_listener(media_url, l.addr))
            .map(|l| l.addr)
            .ok_or_else(not_shared)?;
        let token = token_from_path(media_url.path()).ok_or_else(not_shared)?;
        let asset = st.assets.get_mut(token).ok_or_else(not_shared)?;
        asset.subtitles = tracks
            .into_iter()
            .map(|t| Arc::from(t.text.into_bytes()))
            .collect();
        Ok((0..asset.subtitles.len())
            .map(|i| format!("http://{addr}/media/{token}/{SUBTITLE_PREFIX}{i}{SUBTITLE_SUFFIX}"))
            .collect())
    }

    /// Gives the share behind `media_url` an SRT file and returns its address. It must be a video.
    ///
    /// # Errors
    /// [`CoreError::InvalidState`] if `media_url` is not an active share of this server.
    pub fn attach_srt(&self, media_url: &url::Url, subtitles: Arc<Subtitles>) -> Result<String> {
        self.with_share(media_url, |a| a.srt = Some(subtitles));
        self.srt_url(media_url)
            .ok_or_else(|| CoreError::InvalidState {
                detail: "subtitles need an active share".into(),
            })
    }

    /// The SRT file's address for the stream behind `media_url`, if it has one.
    #[must_use]
    pub fn srt_url(&self, media_url: &url::Url) -> Option<String> {
        let name =
            self.with_share(media_url, |a| a.srt.as_ref().map(|_| srt_name(a.start())))??;
        let base = media_url.as_str().rsplit_once('/')?.0;
        Some(format!("{base}/{name}"))
    }

    /// Takes the SRT file away again: the TV refused the video with it.
    pub fn detach_srt(&self, media_url: &url::Url) {
        self.with_share(media_url, |a| a.srt = None);
    }

    fn with_share<T>(&self, url: &url::Url, f: impl FnOnce(&mut Asset) -> T) -> Option<T> {
        let mut st = lock(&self.state);
        st.listening
            .as_ref()
            .filter(|l| !l.cancel.is_cancelled() && is_listener(url, l.addr))?;
        st.assets.get_mut(token_from_path(url.path())?).map(f)
    }

    /// Revokes every share and closes the listener. Idempotent.
    pub fn stop(&self) {
        let mut st = lock(&self.state);
        revoke_all(&mut st);
        if let Some(l) = st.listening.take() {
            l.cancel.cancel();
        }
    }

    /// Revokes a live relay or proxy share, if there is one; a shared file is kept. Idempotent.
    pub fn stop_relays(&self) {
        let mut st = lock(&self.state);
        st.assets.retain(|_, a| {
            let relay = a.is_relay();
            if relay {
                a.revoke();
            }
            !relay
        });
    }

    /// Whether a file or a live relay is currently shared.
    #[must_use]
    pub fn is_sharing(&self) -> bool {
        !lock(&self.state).assets.is_empty()
    }

    /// Whether a live relay delivered data to the TV within `window`.
    #[must_use]
    pub fn live_feed_active(&self, window: Duration) -> bool {
        self.live_meter().is_some_and(|m| m.active_within(window))
    }

    /// Whether the live relay's feed to the TV ended before delivering anything.
    #[must_use]
    pub fn live_feed_failed(&self) -> bool {
        self.live_meter().is_some_and(|m| m.failed())
    }

    /// Whether `url` points at a file this server is sharing right now (same listener address
    /// and a live token). Such URLs honour byte ranges, so they can be advertised as seekable.
    /// Live relay URLs don't.
    #[must_use]
    pub fn serves(&self, url: &url::Url) -> bool {
        let st = lock(&self.state);
        let Some(l) = st.listening.as_ref().filter(|l| !l.cancel.is_cancelled()) else {
            return false;
        };
        is_listener(url, l.addr)
            && subtitle_index(url.path()).is_none()
            && srt_start(url.path()).is_none()
            && token_from_path(url.path()).is_some_and(|t| {
                st.assets
                    .get(t)
                    .is_some_and(|a| matches!(a.source, Source::File { .. }))
            })
    }

    /// Serves the file at `url` under another name for its type ([`crate::media::other_names`]):
    /// some TVs compare it with what they were told. Nothing happens for any other URL.
    pub fn rename_type(&self, url: &url::Url, to: &str) {
        let mut st = lock(&self.state);
        let ours = st
            .listening
            .as_ref()
            .is_some_and(|l| is_listener(url, l.addr));
        let Some(asset) = token_from_path(url.path())
            .filter(|_| ours)
            .and_then(|t| st.assets.get_mut(t))
        else {
            return;
        };
        if let Source::File { mime, .. } | Source::Proxy { mime, .. } = &mut asset.source {
            *mime = to.to_string();
        }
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
        let door = Door::new(listener)
            .map_err(|e| CoreError::internal(format!("media server address: {e}")))?;
        let cancel = self.parent.child_token();
        lock(&self.state).listening = Some(Listening {
            addr,
            cancel: cancel.clone(),
        });
        let state = Arc::clone(&self.state);
        handle.spawn(accept_loop(door, state, cancel));
        log::info!("media server listening on {addr}");
        Ok(addr)
    }
}

fn is_listener(url: &url::Url, addr: SocketAddrV4) -> bool {
    url.scheme() == "http"
        && url.host_str() == Some(addr.ip().to_string().as_str())
        && url.port() == Some(addr.port())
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

pub(crate) fn new_token() -> Result<String> {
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
        "video/webm" => "webm",
        "video/mp2t" => "ts",
        "video/quicktime" => "mov",
        "video/x-matroska" | "video/x-mkv" | "video/mkv" | "video/matroska" => "mkv",
        "video/x-msvideo" | "video/avi" | "video/msvideo" | "video/divx" => "avi",
        "video/mp2ts" | "video/mpeg-tts" | "video/vnd.dlna.mpeg-tts" => "ts",
        "video/3gpp" => "3gp",
        "video/3gpp2" => "3g2",
        "video/mpeg" | "video/mp2p" => "mpg",
        "video/x-ms-wmv" => "wmv",
        "video/x-flv" => "flv",
        "video/ogg" => "ogv",
        "audio/mpeg" | "audio/mp3" => "mp3",
        "audio/aac" => "aac",
        "audio/mp4" | "audio/x-m4a" => "m4a",
        "audio/flac" | "audio/x-flac" => "flac",
        "audio/wav" | "audio/x-wav" => "wav",
        "audio/ogg" => "ogg",
        "image/jpeg" => "jpg",
        "image/png" => "png",
        _ => "mp4",
    }
}

fn transfer_mode_for(mime: &str) -> &'static str {
    if mime.starts_with("image/") {
        "Interactive"
    } else {
        "Streaming"
    }
}

async fn accept_loop(mut door: Door, state: Arc<Mutex<State>>, cancel: CancellationToken) {
    let permits = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    loop {
        let (stream, peer) = tokio::select! {
            () = cancel.cancelled() => break,
            a = door.accept() => a,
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
    /// Another request may follow on the same connection.
    pub keep: bool,
    /// `getCaptionInfo.sec`: a Samsung TV asks where the subtitles are.
    pub captions: bool,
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
    let mut captions = false;
    let mut keep = version != "HTTP/1.0";
    for line in lines {
        if line.is_empty() {
            break;
        }
        let (name, value) = line.split_once(':')?;
        if name.trim().eq_ignore_ascii_case("range") {
            range = Some(value.trim().to_string());
        }
        if name.trim().eq_ignore_ascii_case("connection") {
            keep &= !value.to_ascii_lowercase().contains("close");
        }
        captions |= name.trim().eq_ignore_ascii_case("getCaptionInfo.sec");
    }
    Some(RequestHead {
        method,
        path,
        range,
        keep,
        captions,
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

/// The name a relayed stream has when it begins at `start`: `live.ts`, `live-90000.ts` (ms).
fn live_name(start: Duration) -> String {
    match start.as_millis() {
        0 => "live.ts".into(),
        ms => format!("live-{ms}.ts"),
    }
}

/// The name of the SRT file for a stream that begins at `start`: `subtitles.srt`,
/// `subtitles-90000.srt` (ms). A TV may keep a file it knows, so each skip has its own name.
fn srt_name(start: Duration) -> String {
    match start.as_millis() {
        0 => "subtitles.srt".into(),
        ms => format!("subtitles-{ms}.srt"),
    }
}

/// The start in the last part of `path`, if it is spelled as `name` does.
fn start_in(
    path: &str,
    stem: &str,
    ending: &str,
    name: fn(Duration) -> String,
) -> Option<Duration> {
    let given = path.rsplit('/').next()?;
    let middle = given.strip_prefix(stem)?.strip_suffix(ending)?;
    let ms = match middle.strip_prefix('-') {
        Some(ms) => ms.parse().ok()?,
        None => 0,
    };
    let start = Duration::from_millis(ms);
    (name(start) == given).then_some(start)
}

/// The inverse of [`live_name`].
fn live_start(path: &str) -> Option<Duration> {
    start_in(path, "live", ".ts", live_name)
}

/// The inverse of [`srt_name`]. Shared media never has such a name, as with [`subtitle_index`].
fn srt_start(path: &str) -> Option<Duration> {
    start_in(path, "subtitles", ".srt", srt_name)
}

const SUBTITLE_PREFIX: &str = "subtitles-";
const SUBTITLE_SUFFIX: &str = ".vtt";

/// `/media/<token>/subtitles-<n>.vtt` → n. Shared media never has such a name: its extension
/// comes from its MIME type ([`safe_file_name`]).
fn subtitle_index(path: &str) -> Option<usize> {
    let n = path
        .rsplit('/')
        .next()?
        .strip_prefix(SUBTITLE_PREFIX)?
        .strip_suffix(SUBTITLE_SUFFIX)?;
    let index: usize = n.parse().ok()?;
    // One spelling per track: not "+1" or "01".
    (index < MAX_SUBTITLE_TRACKS && n == index.to_string()).then_some(index)
}

use crate::media::DLNA_BYTE_SEEK_FEATURES as DLNA_FEATURES;

/// Answers one request after the other. A TV that looks around in a file before it plays needn't
/// open a connection for each piece.
async fn handle_connection(mut stream: TcpStream, peer: IpAddr, state: Arc<Mutex<State>>) {
    // Small answers go out at once instead of waiting for more to send.
    let _ = stream.set_nodelay(true);
    let mut early = Vec::new();
    let mut patience = HEAD_TIMEOUT;
    loop {
        let head = match tokio::time::timeout(patience, read_head(&mut stream, &mut early)).await {
            Ok(Ok(h)) => h,
            Ok(Err(400)) if patience == IDLE_TIMEOUT => return, // it hung up between two requests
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
        if !answer(&mut stream, peer, &state, req).await {
            return;
        }
        patience = IDLE_TIMEOUT;
    }
}

/// Answers `req`; whether another one may follow on the same connection.
async fn answer(
    stream: &mut TcpStream,
    peer: IpAddr,
    state: &Mutex<State>,
    req: RequestHead,
) -> bool {
    // Same answer for a wrong token, an expired share or a wrong peer: nothing to probe.
    let asset = token_from_path(&req.path).and_then(|t| {
        let mut st = lock(state);
        let expired = st.assets.get(t).is_some_and(|a| Instant::now() > a.expires);
        if expired {
            if let Some(a) = st.assets.remove(t) {
                a.revoke();
            }
        }
        let addr = st.listening.as_ref()?.addr;
        let address = |name: &str| format!("http://{addr}/media/{t}/{name}");
        st.assets
            .get(t)
            .filter(|a| a.peer == peer)
            .and_then(|a| a.resource(&req.path, address))
    });
    let Some(resource) = asset else {
        log::info!("media server: 404 for {peer} {}", req.method);
        let _ = respond_empty(stream, 404, &[]).await;
        return false;
    };
    let (source, srt) = match resource {
        Resource::Media(source, srt) => (source, srt),
        Resource::Subtitle(vtt) => {
            return serve_subtitle(stream, &req, "text/vtt; charset=utf-8", &vtt)
                .await
                .is_ok()
                && req.keep;
        }
        Resource::Srt(subtitles, start, meter) => {
            log::info!("media server: subtitles for {peer} from {start:?}");
            // The stream may begin a little before it was asked to. Known once it runs.
            let begins = match meter.filter(|_| !start.is_zero()) {
                Some(m) => m.began_for_certain(SRT_PATIENCE).await,
                None => None,
            }
            .unwrap_or(start);
            let begins = i64::try_from(begins.as_millis()).unwrap_or(i64::MAX);
            let srt = subtitles.to_srt(begins);
            return serve_subtitle(stream, &req, "text/srt", srt.as_bytes())
                .await
                .is_ok()
                && req.keep;
        }
    };
    let caption = srt
        .filter(|_| req.captions)
        .map(|url| ("CaptionInfo.sec", url));
    let is_head = match req.method.as_str() {
        "GET" => false,
        "HEAD" => true,
        _ => {
            let _ = respond_empty(stream, 405, &[("Allow", "GET, HEAD".to_string())]).await;
            return false;
        }
    };
    let (file, size, mime) = match source {
        Source::File { file, size, mime } => (file, size, mime),
        Source::Live {
            source,
            fetcher,
            vod,
            choice,
            meter,
            start,
            cancel,
        } => {
            // An address given out earlier: the TV may still finish reading it.
            let asked = live_start(&req.path).unwrap_or(start);
            let meter = if asked == start {
                meter
            } else {
                Arc::new(FeedMeter::starting_at(asked))
            };
            let plan = FeedPlan {
                start: asked,
                vod,
                choice,
            };
            serve_live(
                stream, peer, is_head, &source, &plan, &*fetcher, &meter, &cancel, caption,
            )
            .await;
            return false;
        }
        Source::Proxy {
            source,
            client,
            mime,
            size,
            ranges,
            cancel,
        } => {
            let p = ProxyTarget {
                source: &source,
                client: &client,
                mime: &mime,
                size,
                ranges,
            };
            tokio::select! {
                () = cancel.cancelled() => {},
                () = serve_proxy(stream, peer, is_head, req.range.as_deref(), &p, caption) => {},
            }
            return false;
        }
    };
    let (status, start, end) = match parse_range(req.range.as_deref(), size) {
        RangeSpec::Full => (200, 0, size - 1),
        RangeSpec::Partial(s, e) => (206, s, e),
        RangeSpec::Unsatisfiable => {
            let _ =
                respond_empty(stream, 416, &[("Content-Range", format!("bytes */{size}"))]).await;
            return false;
        }
    };
    let len = end - start + 1;
    log::info!(
        "media server: {} {status} {peer} bytes {start}-{end}/{size}",
        req.method
    );
    let is_image = mime.starts_with("image/");
    let transfer_mode = transfer_mode_for(&mime);
    let mut headers = vec![
        ("Content-Type", mime),
        ("Content-Length", len.to_string()),
        ("Accept-Ranges", "bytes".to_string()),
        ("transferMode.dlna.org", transfer_mode.to_string()),
    ];
    headers.extend(caption);
    if !is_image {
        headers.push(("contentFeatures.dlna.org", DLNA_FEATURES.to_string()));
    }
    if status == 206 {
        headers.push(("Content-Range", format!("bytes {start}-{end}/{size}")));
    }
    // The film itself ends its connection, as it always has.
    let keep = req.keep && (is_head || len <= KEEP_FOR);
    if write_head(stream, status, &headers, keep).await.is_err() {
        return false;
    }
    if is_head {
        return keep;
    }
    let mut offset = start;
    let stop = end + 1;
    while offset < stop {
        let want = usize::try_from((stop - offset).min(CHUNK as u64)).unwrap_or(CHUNK);
        let f = Arc::clone(&file);
        let read = tokio::task::spawn_blocking(move || read_at(&f, offset, want)).await;
        let Ok(Ok(buf)) = read else { return false };
        if buf.is_empty() {
            return false; // file shrank
        }
        match tokio::time::timeout(FILM_PATIENCE, stream.write_all(&buf)).await {
            Ok(Ok(())) => offset += buf.len() as u64,
            _ => return false, // client went away or stalled
        }
    }
    stream.flush().await.is_ok() && keep
}

/// Answers a request for a subtitle track. Reached only with the right token and renderer.
async fn serve_subtitle(
    stream: &mut TcpStream,
    req: &RequestHead,
    mime: &str,
    text: &[u8],
) -> std::io::Result<()> {
    let origin = ("Access-Control-Allow-Origin", "*".to_string());
    let is_head = match req.method.as_str() {
        "GET" => false,
        "HEAD" => true,
        "OPTIONS" => {
            let headers = [
                origin,
                (
                    "Access-Control-Allow-Methods",
                    "GET, HEAD, OPTIONS".to_string(),
                ),
                (
                    "Access-Control-Allow-Headers",
                    "Content-Type, Accept-Encoding, Range".to_string(),
                ),
                ("Access-Control-Max-Age", "600".to_string()),
            ];
            write_head(stream, 204, &headers, req.keep).await?;
            return stream.flush().await;
        }
        _ => {
            let allow = ("Allow", "GET, HEAD, OPTIONS".to_string());
            return refuse(stream, 405, &[allow]).await;
        }
    };
    let size = text.len() as u64;
    let (status, start, end) = match parse_range(req.range.as_deref(), size) {
        RangeSpec::Full => (200, 0, size),
        RangeSpec::Partial(s, e) => (206, s, e + 1),
        RangeSpec::Unsatisfiable => {
            let range = ("Content-Range", format!("bytes */{size}"));
            return refuse(stream, 416, &[origin, range]).await;
        }
    };
    let mut headers = vec![
        origin,
        (
            "Access-Control-Expose-Headers",
            "Content-Length, Content-Range".to_string(),
        ),
        ("Content-Type", mime.to_string()),
        ("X-Content-Type-Options", "nosniff".to_string()),
        ("Content-Length", (end - start).to_string()),
        ("Accept-Ranges", "bytes".to_string()),
    ];
    if status == 206 {
        headers.push(("Content-Range", format!("bytes {start}-{}/{size}", end - 1)));
    }
    write_head(stream, status, &headers, req.keep).await?;
    if is_head {
        return Ok(());
    }
    let slice = usize::try_from(start)
        .ok()
        .zip(usize::try_from(end).ok())
        .and_then(|(s, e)| text.get(s..e))
        .unwrap_or_default();
    match tokio::time::timeout(WRITE_TIMEOUT, stream.write_all(slice)).await {
        Ok(r) => r?,
        Err(_) => return Err(std::io::ErrorKind::TimedOut.into()),
    }
    stream.flush().await
}

/// Answers a request for a live relay share: headers, then (for `GET`) the MPEG-TS feed until
/// the TV disconnects, the share is revoked or the source ends.
#[allow(clippy::too_many_arguments)]
async fn serve_live(
    stream: &mut TcpStream,
    peer: IpAddr,
    is_head: bool,
    source: &url::Url,
    plan: &FeedPlan,
    fetcher: &dyn Fetch,
    meter: &FeedMeter,
    cancel: &CancellationToken,
    caption: Option<(&'static str, String)>,
) {
    log::info!(
        "media server: live {} 200 {peer}",
        if is_head { "HEAD" } else { "GET" }
    );
    // No Content-Length and no byte ranges: the body runs until the connection closes.
    let mut headers = vec![
        ("Content-Type", "video/mp2t".to_string()),
        ("Cache-Control", "no-cache".to_string()),
        ("transferMode.dlna.org", "Streaming".to_string()),
        (
            "contentFeatures.dlna.org",
            crate::media::DLNA_LIVE_FEATURES.to_string(),
        ),
    ];
    headers.extend(caption);
    if write_head(stream, 200, &headers, false).await.is_err() || is_head {
        return;
    }
    meter.feed_started();
    let result = tokio::select! {
        () = cancel.cancelled() => {
            meter.feed_ended();
            return;
        }
        r = crate::relay::feed(fetcher, source, plan, stream, meter, FeedTiming::default()) => r,
    };
    match result {
        Ok(bytes) => log::info!("media server: live feed to {peer} ended after {bytes} bytes"),
        Err(e) => log::warn!("media server: live feed to {peer} failed: {e}"),
    }
    meter.feed_ended();
}

/// A proxied public file.
struct ProxyTarget<'a> {
    source: &'a url::Url,
    client: &'a crate::net::PublicHttpClient,
    mime: &'a str,
    size: Option<u64>,
    ranges: bool,
}

/// How much of a proxied file may wait for the TV.
const PROXY_AHEAD: usize = 8 * 1024 * 1024;
/// How often one transfer may go on after breaking off, with a pause that grows.
const PROXY_RESUMES: u32 = 6;
const PROXY_PAUSE: Duration = Duration::from_millis(500);
/// Deadline for the origin's response headers on a proxied request.
const PROXY_OPEN_DEADLINE: Duration = Duration::from_secs(20);

/// Answers a request for a proxied file: the TV's byte range is forwarded to the origin when
/// both the size is known and the origin honours ranges; otherwise the whole file is sent.
async fn serve_proxy(
    stream: &mut TcpStream,
    peer: IpAddr,
    is_head: bool,
    range: Option<&str>,
    p: &ProxyTarget<'_>,
    caption: Option<(&'static str, String)>,
) {
    let is_image = p.mime.starts_with("image/");
    let seekable = !is_image && p.ranges && p.size.is_some();
    let mut headers = vec![
        ("Content-Type", p.mime.to_string()),
        (
            "transferMode.dlna.org",
            transfer_mode_for(p.mime).to_string(),
        ),
    ];
    headers.extend(caption);
    if !is_image {
        let features = if seekable {
            DLNA_FEATURES
        } else {
            crate::media::DLNA_LIVE_FEATURES
        };
        headers.push(("contentFeatures.dlna.org", features.to_string()));
    }
    if seekable {
        headers.push(("Accept-Ranges", "bytes".to_string()));
    }
    // The bytes promised to the TV.
    let mut first = 0;
    let mut last = p.size.and_then(|s| s.checked_sub(1));
    let (status, upstream_range) = match (seekable, p.size) {
        (true, Some(size)) => match parse_range(range, size) {
            RangeSpec::Full => {
                headers.push(("Content-Length", size.to_string()));
                (200, None)
            }
            RangeSpec::Partial(s, e) => {
                headers.push(("Content-Length", (e - s + 1).to_string()));
                headers.push(("Content-Range", format!("bytes {s}-{e}/{size}")));
                (first, last) = (s, Some(e));
                (206, Some(format!("bytes={s}-{e}")))
            }
            RangeSpec::Unsatisfiable => {
                let _ = respond_empty(stream, 416, &[("Content-Range", format!("bytes */{size}"))])
                    .await;
                return;
            }
        },
        (_, size) => {
            if let Some(n) = size {
                headers.push(("Content-Length", n.to_string()));
            }
            (200, None)
        }
    };
    log::info!(
        "media server: proxy {} {status} {peer}",
        if is_head { "HEAD" } else { "GET" }
    );
    if is_head {
        let _ = write_head(stream, status, &headers, false).await;
        return;
    }
    let mut upstream = match p
        .client
        .open(p.source, upstream_range.as_deref(), PROXY_OPEN_DEADLINE)
        .await
    {
        Ok(u) => u,
        Err(e) => {
            log::warn!("media server: proxy origin failed: {e}");
            let _ = respond_empty(stream, 502, &[]).await;
            return;
        }
    };
    // The origin must answer the range that was promised to the TV.
    if status == 206 && upstream.status != 206 {
        log::warn!("media server: proxy origin ignored the byte range");
        let _ = respond_empty(stream, 502, &[]).await;
        return;
    }
    if write_head(stream, status, &headers, false).await.is_err() {
        return;
    }
    // The web side runs ahead of the TV, so a slow moment there needn't reach the TV.
    let (to_tv, mut pieces) = tokio::sync::mpsc::channel(PROXY_AHEAD / CHUNK);
    let from_web = async move {
        let mut sent = 0;
        let mut failures = 0;
        loop {
            match pass_on(&mut upstream, &to_tv, &mut sent).await {
                Ok(()) => return,
                Err(e) => log::warn!("media server: proxy transfer broke off: {e}"),
            }
            // The rest is asked for again, if the origin can begin in the middle.
            let Some(last) = last.filter(|_| seekable) else {
                return;
            };
            loop {
                failures += 1;
                if failures > PROXY_RESUMES {
                    return;
                }
                tokio::time::sleep(PROXY_PAUSE * failures).await;
                let range = format!("bytes={}-{last}", first + sent);
                let again = p.client.open(p.source, Some(&range), PROXY_OPEN_DEADLINE);
                match again.await {
                    Ok(u) if u.status == 206 => {
                        upstream = u;
                        break;
                    }
                    Ok(_) => return,
                    Err(e) => log::warn!("media server: proxy origin failed: {e}"),
                }
            }
        }
    };
    let to_stream = async {
        while let Some(buf) = pieces.recv().await {
            match tokio::time::timeout(FILM_PATIENCE, stream.write_all(&buf)).await {
                Ok(Ok(())) => {}
                _ => return, // the TV went away or stalled
            }
        }
        let _ = stream.flush().await;
    };
    tokio::pin!(from_web, to_stream);
    let mut loading = true;
    loop {
        tokio::select! {
            () = &mut to_stream => return,
            () = &mut from_web, if loading => loading = false,
        }
    }
}

/// Passes on what `upstream` sends, in larger pieces as soon as the TV is behind. Adds to `sent`
/// what was passed on.
async fn pass_on(
    upstream: &mut crate::net::StreamingResponse,
    to_tv: &tokio::sync::mpsc::Sender<Vec<u8>>,
    sent: &mut u64,
) -> Result<()> {
    let mut piece = Vec::new();
    loop {
        let next = upstream.chunk().await;
        let over = !matches!(&next, Ok(Some(_)));
        if let Ok(Some(c)) = &next {
            piece.extend_from_slice(c);
        }
        let hungry = to_tv.capacity() == to_tv.max_capacity();
        if !piece.is_empty() && (over || hungry || piece.len() >= CHUNK) {
            *sent += piece.len() as u64;
            if to_tv.send(std::mem::take(&mut piece)).await.is_err() {
                return Ok(());
            }
        }
        if over {
            return next.map(drop);
        }
    }
}

/// The first bytes of `file`, wherever its own position is; fewer or none if it can't be read.
pub(crate) fn file_head(file: &File, len: usize) -> Vec<u8> {
    read_at(file, 0, len).unwrap_or_default()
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

/// Reads up to the blank line. `Err(status)` for an oversized or non-UTF-8 head. `early` holds what
/// came after it: the beginning of the next request.
async fn read_head(
    stream: &mut TcpStream,
    early: &mut Vec<u8>,
) -> std::result::Result<String, u16> {
    let mut buf = std::mem::take(early);
    let mut chunk = [0u8; 1024];
    loop {
        if let Some(end) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            *early = buf.split_off(end + 4);
            buf.truncate(end + 2);
            return String::from_utf8(buf).map_err(|_| 400);
        }
        if buf.len() > MAX_HEAD_BYTES {
            return Err(431);
        }
        let n = stream.read(&mut chunk).await.map_err(|_| 400u16)?;
        if n == 0 {
            return Err(400);
        }
        buf.extend_from_slice(&chunk[..n]);
    }
}

fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        204 => "No Content",
        206 => "Partial Content",
        400 => "Bad Request",
        404 => "Not Found",
        405 => "Method Not Allowed",
        416 => "Range Not Satisfiable",
        431 => "Request Header Fields Too Large",
        502 => "Bad Gateway",
        _ => "Error",
    }
}

async fn write_head(
    stream: &mut TcpStream,
    status: u16,
    headers: &[(&str, String)],
    keep: bool,
) -> std::io::Result<()> {
    let mut out = format!("HTTP/1.1 {status} {}\r\n", reason(status));
    for (k, v) in headers {
        out.push_str(k);
        out.push_str(": ");
        out.push_str(v);
        out.push_str("\r\n");
    }
    let after = if keep { "keep-alive" } else { "close" };
    out.push_str("Server: ZincCast\r\nConnection: ");
    out.push_str(after);
    out.push_str("\r\n\r\n");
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
    write_head(stream, status, &headers, false).await?;
    stream.flush().await
}

/// An answer after which the connection ends.
async fn refuse(
    stream: &mut TcpStream,
    status: u16,
    extra: &[(&str, String)],
) -> std::io::Result<()> {
    respond_empty(stream, status, extra).await?;
    Err(std::io::ErrorKind::InvalidInput.into())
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
        let raw = raw.strip_suffix("\r\n\r\n").unwrap();
        s.write_all(format!("{raw}\r\nConnection: close\r\n\r\n").as_bytes())
            .await
            .unwrap();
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
    async fn recognises_only_its_live_share_urls() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let parse = |s: &str| url::Url::parse(s).unwrap();
        assert!(!server.serves(&parse(
            "http://127.0.0.1:1/media/00000000000000000000000000000000/a.mp4"
        )));
        let url = server
            .share(
                &Handle::current(),
                temp_file(b"abc"),
                "video/mp4",
                "a.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        assert!(server.serves(&parse(&url)));
        let (base, name) = url.rsplit_once('/').unwrap();
        let wrong_token = format!(
            "{}/{}/{name}",
            base.rsplit_once('/').unwrap().0,
            "0".repeat(32)
        );
        assert!(!server.serves(&parse(&wrong_token)));
        assert!(!server.serves(&parse(&url.replacen("127.0.0.1", "127.0.0.2", 1))));
        assert!(!server.serves(&parse(
            "https://example.com/media/00000000000000000000000000000000/a.mp4"
        )));
        server.stop();
        assert!(!server.serves(&parse(&url)));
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

    /// A finished two-segment HLS stream served from memory.
    struct TwoSegments;

    impl Fetch for TwoSegments {
        fn fetch<'a>(
            &'a self,
            url: &'a url::Url,
            _limit: u64,
            _deadline: Duration,
        ) -> crate::cast::BoxFuture<'a, Result<(Vec<u8>, url::Url)>> {
            Box::pin(async move {
                let body = match url.path() {
                    "/live/index.m3u8" => b"#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\ns0.ts\n#EXTINF:2,\ns1.ts\n#EXT-X-ENDLIST\n".to_vec(),
                    "/live/s0.ts" => vec![0x47, 0, 0],
                    "/live/s1.ts" => vec![0x47, 1, 1],
                    _ => {
                        return Err(CoreError::SourceUnavailable {
                            detail: "404".into(),
                            http_status: Some(404),
                        })
                    }
                };
                Ok((body, url.clone()))
            })
        }
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn live_share_streams_mpeg_ts_and_ends_when_revoked() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let url = server
            .share_live(
                &Handle::current(),
                url::Url::parse("https://cdn.example/live/index.m3u8").unwrap(),
                Arc::new(TwoSegments),
                None,
                Choice::default(),
                Duration::ZERO,
                lo,
                lo,
            )
            .await
            .unwrap();
        let parsed = url::Url::parse(&url).unwrap();
        assert!(parsed.path().ends_with("/live.ts"));
        assert!(server.is_sharing());
        assert!(!server.serves(&parsed), "a live relay is not byte-seekable");
        assert!(!server.live_feed_active(Duration::from_secs(60)));

        let addr = format!("{}:{}", parsed.host_str().unwrap(), parsed.port().unwrap());
        let path = parsed.path();
        let (head, body) = request(&addr, &format!("HEAD {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert!(head.contains("Content-Type: video/mp2t"));
        assert!(head.contains("DLNA.ORG_OP=00"));
        assert!(!head.contains("Content-Length"));
        assert!(body.is_empty());

        let (head, body) = request(&addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert_eq!(body, vec![0x47, 0, 0, 0x47, 1, 1]);
        assert!(server.live_feed_active(Duration::from_secs(60)));

        // Revoking the relay keeps nothing behind; the URL is dead.
        server.stop_relays();
        assert!(!server.is_sharing());
        let (head, _) = request(&addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 404"), "{head}");
        server.stop();
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn a_file_has_an_srt_for_its_tv() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let url = server
            .share(
                &Handle::current(),
                temp_file(b"abc"),
                "video/mp4",
                "a.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        let film = url::Url::parse(&url).unwrap();
        assert_eq!(server.srt_url(&film), None);
        let srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n";
        let subtitles = Subtitles::parse(srt.as_bytes(), 500).unwrap();
        let address = server.attach_srt(&film, Arc::new(subtitles)).unwrap();
        let srt = url::Url::parse(&address).unwrap();
        assert!(srt.path().ends_with("/subtitles.srt"));
        assert!(server.serves(&film) && !server.serves(&srt));

        let addr = format!("{}:{}", film.host_str().unwrap(), film.port().unwrap());
        let (head, body) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", srt.path())).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        let body = String::from_utf8(body).unwrap();
        assert!(body.contains("00:00:01,500 --> 00:00:02,500"), "{body}");

        // A Samsung TV asks with a header; others aren't told.
        for (ask, told) in [("getCaptionInfo.sec: 1\r\n", true), ("", false)] {
            let head = format!("HEAD {} HTTP/1.1\r\n{ask}\r\n", film.path());
            let (head, _) = request(&addr, &head).await;
            assert_eq!(head.contains(&format!("CaptionInfo.sec: {address}")), told);
        }

        server.detach_srt(&film);
        let (head, _) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", srt.path())).await;
        assert!(head.starts_with("HTTP/1.1 404"), "{head}");
        let (head, _) = request(&addr, &format!("HEAD {} HTTP/1.1\r\n\r\n", film.path())).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        server.stop();
    }

    #[test]
    fn stream_names_have_one_spelling() {
        let at = Duration::from_millis;
        assert_eq!(live_start("/media/t/live.ts"), Some(at(0)));
        assert_eq!(live_start("/media/t/live-90000.ts"), Some(at(90_000)));
        assert_eq!(srt_start("/media/t/subtitles.srt"), Some(at(0)));
        assert_eq!(srt_start("/media/t/subtitles-1500.srt"), Some(at(1500)));
        for odd in ["live-0.ts", "live-+1.ts", "live-01.ts", "live.mp4", "x.ts"] {
            assert_eq!(live_start(odd), None, "{odd}");
        }
        assert_eq!(srt_start("subtitles-0.vtt"), None);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn stop_relays_keeps_a_shared_file() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let url = server
            .share(
                &Handle::current(),
                temp_file(b"abc"),
                "video/mp4",
                "a.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        server.stop_relays();
        assert!(server.serves(&url::Url::parse(&url).unwrap()));
        server.stop();
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn proxy_share_forwards_byte_ranges_to_the_origin() {
        let origin = crate::source::test_origin::start().await;
        let client = crate::source::test_origin::client();
        let source = url::Url::parse(&format!("{origin}/file.mp4")).unwrap();
        let info = crate::source::probe_progressive(&client, &source)
            .await
            .unwrap();
        assert!(info.ranges);
        assert_eq!(info.size, Some(1000));

        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let url = server
            .share_proxy(
                &Handle::current(),
                source,
                client,
                info,
                "OMA EP 19.mp4",
                lo,
                lo,
            )
            .await
            .unwrap();
        let parsed = url::Url::parse(&url).unwrap();
        assert!(parsed.path().ends_with(".mp4"));
        let addr = format!("{}:{}", parsed.host_str().unwrap(), parsed.port().unwrap());
        let path = parsed.path();

        let (head, body) = request(&addr, &format!("HEAD {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert!(head.contains("Content-Length: 1000"));
        assert!(head.contains("Accept-Ranges: bytes"));
        assert!(head.contains("DLNA.ORG_OP=01"));
        assert!(body.is_empty());

        let (head, body) = request(
            &addr,
            &format!("GET {path} HTTP/1.1\r\nRange: bytes=300-309\r\n\r\n"),
        )
        .await;
        assert!(head.starts_with("HTTP/1.1 206"), "{head}");
        assert!(head.contains("Content-Range: bytes 300-309/1000"));
        assert_eq!(
            body,
            crate::source::test_origin::file_body()[300..310].to_vec()
        );

        let (head, body) = request(&addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert_eq!(body, crate::source::test_origin::file_body());

        server.stop_relays();
        assert!(!server.is_sharing());
        let (head, _) = request(&addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 404"), "{head}");
        server.stop();
    }

    #[tokio::test]
    async fn small_pieces_share_a_connection() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let file = temp_file(b"0123456789");
        let url = server
            .share(&Handle::current(), file, "video/mp4", "a.mp4", lo, lo)
            .await
            .unwrap();
        let url = url::Url::parse(&url).unwrap();
        let mut s = TcpStream::connect(("127.0.0.1", url.port().unwrap()))
            .await
            .unwrap();
        // The second request is sent before the first one is answered.
        let ask = |r: &str| format!("GET {} HTTP/1.1\r\nRange: bytes={r}\r\n\r\n", url.path());
        s.write_all(format!("{}{}", ask("0-3"), ask("4-9")).as_bytes())
            .await
            .unwrap();
        let mut got = Vec::new();
        while !got.ends_with(b"456789") {
            let mut b = [0; 512];
            let n = s.read(&mut b).await.unwrap();
            assert!(n > 0, "{}", String::from_utf8_lossy(&got));
            got.extend_from_slice(&b[..n]);
        }
        let text = String::from_utf8(got).unwrap();
        assert_eq!(text.matches("Connection: keep-alive").count(), 2, "{text}");
        assert!(text.contains("\r\n\r\n0123HTTP/1.1 206"), "{text}");
        // One that asks for the end gets it.
        let bye = format!("GET {} HTTP/1.1\r\nConnection: Close\r\n\r\n", url.path());
        s.write_all(bye.as_bytes()).await.unwrap();
        let mut rest = String::new();
        s.read_to_string(&mut rest).await.unwrap();
        assert!(rest.contains("Connection: close") && rest.ends_with("0123456789"));
        server.stop();
    }

    /// A site that hangs up after 400 bytes, each time.
    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn a_proxied_file_goes_on_where_the_site_hung_up() {
        let all: Vec<u8> = (0..1000u16).map(|i| (i / 7) as u8).collect();
        let site = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let at = site.local_addr().unwrap();
        let body = all.clone();
        tokio::spawn(async move {
            while let Ok((mut s, _)) = site.accept().await {
                let head = read_head(&mut s, &mut Vec::new()).await.unwrap();
                let req = parse_head(&head).unwrap();
                let from: usize = req
                    .range
                    .and_then(|r| r["bytes=".len()..].split('-').next()?.parse().ok())
                    .unwrap_or(0);
                let head = format!(
                    "HTTP/1.1 206 X\r\nContent-Type: video/mp4\r\nContent-Length: {}\r\nContent-Range: bytes {from}-999/1000\r\n\r\n",
                    1000 - from
                );
                let _ = s.write_all(head.as_bytes()).await;
                let _ = s.write_all(&body[from..(from + 400).min(1000)]).await;
            }
        });
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let info = crate::source::ProgressiveInfo {
            mime: "video/mp4".into(),
            size: Some(1000),
            ranges: true,
        };
        let source = url::Url::parse(&format!("http://{at}/a.mp4")).unwrap();
        let client = crate::source::test_origin::client();
        let url = server
            .share_proxy(&Handle::current(), source, client, info, "a", lo, lo)
            .await
            .unwrap();
        let url = url::Url::parse(&url).unwrap();
        let addr = format!("127.0.0.1:{}", url.port().unwrap());
        let ask = format!("GET {} HTTP/1.1\r\nRange: bytes=100-\r\n\r\n", url.path());
        let (head, got) = request(&addr, &ask).await;
        assert!(head.contains("bytes 100-999/1000"), "{head}");
        assert!(got == all[100..]);
        server.stop();
    }

    #[test]
    fn image_names_get_expected_extensions() {
        assert_eq!(safe_file_name("x", "image/jpeg"), "x.jpg");
        assert!(safe_file_name("x", "image/jpeg").ends_with(".jpg"));
        assert_eq!(safe_file_name("photo.PNG", "image/png"), "photo.png");
        assert_eq!(safe_file_name("IMG_001.JPEG", "image/jpeg"), "IMG_001.jpg");
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn serves_images_with_interactive_transfer_mode() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let lo = Ipv4Addr::LOCALHOST;
        let payload = b"\xff\xd8\xff\xe0jpegdata";
        let url = server
            .share(
                &Handle::current(),
                temp_file(payload),
                "image/jpeg",
                "photo.jpg",
                lo,
                lo,
            )
            .await
            .unwrap();
        let rest = url.strip_prefix("http://").unwrap();
        let (addr, path) = rest.split_once('/').unwrap();
        let path = format!("/{path}");
        assert!(path.ends_with("/photo.jpg"));

        let (head, body) = request(addr, &format!("HEAD {path} HTTP/1.1\r\nHost: x\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert!(head.contains("Content-Type: image/jpeg"), "{head}");
        assert!(
            head.contains("transferMode.dlna.org: Interactive"),
            "{head}"
        );
        assert!(!head.contains("transferMode.dlna.org: Streaming"), "{head}");
        assert!(!head.contains("DLNA.ORG_OP=01"), "{head}");
        assert!(body.is_empty());

        let (head, body) = request(addr, &format!("GET {path} HTTP/1.1\r\n\r\n")).await;
        assert!(head.starts_with("HTTP/1.1 200"), "{head}");
        assert_eq!(body, payload);

        let audio_url = server
            .share(
                &Handle::current(),
                temp_file(b"mp3data"),
                "audio/mpeg",
                "track.mp3",
                lo,
                lo,
            )
            .await
            .unwrap();
        let audio_rest = audio_url.strip_prefix("http://").unwrap();
        let (audio_addr, audio_path) = audio_rest.split_once('/').unwrap();
        let (audio_head, _) = request(
            audio_addr,
            &format!("HEAD /{audio_path} HTTP/1.1\r\nHost: x\r\n\r\n"),
        )
        .await;
        assert!(audio_head.starts_with("HTTP/1.1 200"), "{audio_head}");
        assert!(
            audio_head.contains("transferMode.dlna.org: Streaming"),
            "{audio_head}"
        );

        server.stop();
    }

    fn track(text: &str) -> crate::subtitles::WebVtt {
        crate::subtitles::to_webvtt(
            format!("00:00:01,000 --> 00:00:02,000\n{text}\n").as_bytes(),
            None,
            0,
        )
        .unwrap()
    }

    /// A shared video with two subtitle tracks: listener address, video path, track paths.
    async fn bundle(server: &MediaServer, peer: Ipv4Addr) -> (String, String, Vec<String>) {
        let lo = Ipv4Addr::LOCALHOST;
        let video = server
            .share(
                &Handle::current(),
                temp_file(b"0123456789"),
                "video/mp4",
                "Film.mp4",
                peer,
                lo,
            )
            .await
            .unwrap();
        let tracks = server
            .attach_subtitles(&video.parse().unwrap(), vec![track("eins"), track("zwei")])
            .unwrap();
        let path = |u: &str| {
            let (addr, p) = u.strip_prefix("http://").unwrap().split_once('/').unwrap();
            (addr.to_string(), format!("/{p}"))
        };
        let (addr, video_path) = path(&video);
        let paths = tracks.iter().map(|t| path(t).1).collect();
        (addr, video_path, paths)
    }

    #[tokio::test]
    async fn subtitles_share_the_videos_token_and_answer_cross_origin_requests() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let (addr, video, subs) = bundle(&server, Ipv4Addr::LOCALHOST).await;
        assert_eq!(subs.len(), 2);
        let token = token_from_path(&video).unwrap();
        assert!(subs.iter().all(|s| token_from_path(s) == Some(token)));

        let (h, body) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", subs[1])).await;
        assert!(h.starts_with("HTTP/1.1 200"), "{h}");
        assert!(
            h.contains("Content-Type: text/vtt; charset=utf-8\r\n"),
            "{h}"
        );
        assert!(h.contains("Access-Control-Allow-Origin: *\r\n"), "{h}");
        assert_eq!(body, track("zwei").text.as_bytes());

        let (h, body) = request(&addr, &format!("HEAD {} HTTP/1.1\r\n\r\n", subs[0])).await;
        assert!(h.starts_with("HTTP/1.1 200") && body.is_empty(), "{h}");
        let (h, body) = request(
            &addr,
            &format!("GET {} HTTP/1.1\r\nRange: bytes=0-5\r\n\r\n", subs[0]),
        )
        .await;
        assert!(h.starts_with("HTTP/1.1 206"), "{h}");
        assert_eq!(body, b"WEBVTT");
        let (h, _) = request(
            &addr,
            &format!("GET {} HTTP/1.1\r\nRange: bytes=99999-\r\n\r\n", subs[0]),
        )
        .await;
        assert!(h.starts_with("HTTP/1.1 416"), "{h}");

        let (h, body) = request(
            &addr,
            &format!("OPTIONS {} HTTP/1.1\r\nOrigin: https://www.gstatic.com\r\nAccess-Control-Request-Method: GET\r\n\r\n", subs[0]),
        )
        .await;
        assert!(h.starts_with("HTTP/1.1 204") && body.is_empty(), "{h}");
        assert!(
            h.contains("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n"),
            "{h}"
        );
        let (h, _) = request(&addr, &format!("POST {} HTTP/1.1\r\n\r\n", subs[0])).await;
        assert!(h.starts_with("HTTP/1.1 405"), "{h}");

        // The video itself never becomes readable to other web pages.
        for method in ["GET", "HEAD", "OPTIONS"] {
            let (h, _) = request(&addr, &format!("{method} {video} HTTP/1.1\r\n\r\n")).await;
            assert!(!h.contains("Access-Control"), "{h}");
            assert_eq!(h.starts_with("HTTP/1.1 405"), method == "OPTIONS", "{h}");
        }
        server.stop();
    }

    #[tokio::test]
    async fn subtitle_paths_give_nothing_away() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let (addr, video, subs) = bundle(&server, Ipv4Addr::LOCALHOST).await;
        let token = token_from_path(&video).unwrap().to_string();
        let wrong = "0".repeat(32);
        for path in [
            format!("/media/{wrong}/subtitles-0.vtt"),
            format!("/media/{token}/subtitles-2.vtt"),
            format!("/media/{token}/subtitles-00.vtt"),
            format!("/media/{token}/subtitles-+1.vtt"),
            format!("/media/{token}/subtitles--1.vtt"),
            format!("/media/{token}/subtitles-99999999999999999999.vtt"),
            format!("/media/{token}/.vtt"),
            format!("/media/{token}/../{token}/subtitles-0.vtt"),
            format!("/media/{token}/%2e%2e/subtitles-0.vtt"),
            format!("/media/{token}/"),
            format!("/media/{token}"),
            "/media//subtitles-0.vtt".to_string(),
            "/subtitles-0.vtt".to_string(),
            "/../../etc/passwd".to_string(),
            "/".to_string(),
        ] {
            for method in ["GET", "OPTIONS"] {
                let (h, body) = request(&addr, &format!("{method} {path} HTTP/1.1\r\n\r\n")).await;
                assert!(
                    h.starts_with("HTTP/1.1 404") && body.is_empty(),
                    "{method} {path}: {h}"
                );
                assert!(!h.contains("Access-Control"), "{method} {path}: {h}");
            }
        }
        // The same share for another TV: a preflight learns no more than a GET.
        let (addr, _, other) = bundle(&server, Ipv4Addr::new(192, 168, 1, 45)).await;
        let (h, _) = request(&addr, &format!("OPTIONS {} HTTP/1.1\r\n\r\n", other[0])).await;
        assert!(
            h.starts_with("HTTP/1.1 404") && !h.contains("Access-Control"),
            "{h}"
        );
        // And the first share's tracks went with it.
        let (h, _) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", subs[0])).await;
        assert!(h.starts_with("HTTP/1.1 404"), "{h}");
        server.stop();
    }

    #[tokio::test]
    async fn subtitles_can_be_replaced_and_need_an_active_share() {
        let server = MediaServer::new(CancellationToken::new(), true);
        let (addr, video, subs) = bundle(&server, Ipv4Addr::LOCALHOST).await;
        let url: url::Url = format!("http://{addr}{video}").parse().unwrap();
        assert_eq!(
            server
                .attach_subtitles(&url, vec![track("neu")])
                .unwrap()
                .len(),
            1
        );
        let (_, body) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", subs[0])).await;
        assert!(String::from_utf8(body).unwrap().contains("neu"));
        let (h, _) = request(&addr, &format!("GET {} HTTP/1.1\r\n\r\n", subs[1])).await;
        assert!(h.starts_with("HTTP/1.1 404"), "{h}");

        let many = vec![track("x"); MAX_SUBTITLE_TRACKS + 1];
        assert!(matches!(
            server.attach_subtitles(&url, many),
            Err(CoreError::UnsupportedMedia { .. })
        ));
        let foreign: url::Url = format!("http://192.168.1.9:80{video}").parse().unwrap();
        for u in [
            &foreign,
            &format!("http://{addr}/media/{}/a.mp4", "0".repeat(32))
                .parse()
                .unwrap(),
        ] {
            assert!(matches!(
                server.attach_subtitles(u, vec![]),
                Err(CoreError::InvalidState { .. })
            ));
        }
        assert!(server.serves(&url));
        assert!(!server.serves(&format!("http://{addr}{}", subs[0]).parse().unwrap()));
        server.stop();
        assert!(server.attach_subtitles(&url, vec![track("x")]).is_err());
    }
}
