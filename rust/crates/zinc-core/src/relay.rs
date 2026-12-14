//! Live-stream relay: turns an HLS stream into one continuous MPEG-TS HTTP stream for a TV.
//!
//! ## Why
//! Live TV channels are HLS (`.m3u8`), usually over HTTPS. Tested on the LG webOS TV on the
//! test LAN (2026-11-19, channel "Asianet HD"):
//! * any `https://` URL is refused by `SetAVTransportURI` with UPnP 716 "Resource not found":
//!   the TV's DLNA player can't fetch HTTPS;
//! * the same stream over `http://` is accepted, but the TV stays in `TRANSITIONING` /
//!   `LG_TRANSITIONING` and never plays it (Phase 0 quirk Q02: HLS accepted at the SOAP level
//!   only). The TV advertises `video/mp2t`, not HLS.
//!
//! The relay fetches the playlist and its MPEG-TS segments on the phone (HTTPS with full
//! verification, through [`crate::net::public`]) and writes the segments back to back to the
//! TV over plain LAN HTTP as `video/mp2t`. Consecutive TS segments of one rendition form a
//! valid transport stream, which the TV plays like a broadcast. Confirmed on the LG TV with a
//! prototype of this exact scheme before it was implemented here.
//!
//! ## Scope
//! Supported: master playlists (one rendition with muxed audio is chosen) and media playlists,
//! live and VOD, MPEG-TS segments, `METHOD=NONE` keys. Refused with
//! [`CoreError::UnsupportedMedia`] up front: encrypted or DRM-protected streams (`EXT-X-KEY` or
//! `EXT-X-SESSION-KEY` other than `NONE`), fMP4/CMAF (`EXT-X-MAP`), byte-range segments,
//! renditions whose audio is a separate track, and segments that are not MPEG-TS.
//!
//! ## Limits
//! Bounded playlist and segment sizes and deadlines; a feed ends when the TV disconnects or
//! stops reading for [`LIVE_WRITE_TIMEOUT`], when a VOD playlist ends, or when the source stops
//! producing segments.

use crate::cast::BoxFuture;
use crate::error::{redact_url, CoreError, Result};
use std::collections::HashSet;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};
use tokio::io::{AsyncWrite, AsyncWriteExt};
use url::Url;

/// Largest accepted HLS playlist.
pub const PLAYLIST_LIMIT: u64 = 2 * 1024 * 1024;
/// Deadline for one playlist download.
pub const PLAYLIST_DEADLINE: Duration = Duration::from_secs(15);
/// Largest accepted segment.
pub const SEGMENT_LIMIT: u64 = 64 * 1024 * 1024;
/// Deadline for one segment download.
pub const SEGMENT_DEADLINE: Duration = Duration::from_secs(60);
/// How long the TV may stop reading (e.g. paused) before the feed ends.
pub const LIVE_WRITE_TIMEOUT: Duration = Duration::from_secs(120);
/// A live feed starts this many segments behind the newest one, so the TV can fill its buffer
/// at once instead of waiting for new segments.
pub const LIVE_EDGE_SEGMENTS: u64 = 3;
/// Highest rendition bandwidth chosen for the TV when a lower one exists (bits per second).
pub const MAX_RELAY_BANDWIDTH: u64 = 12_000_000;

const MAX_VARIANTS: usize = 256;
const MAX_SEGMENTS: usize = 20_000;
const MAX_SEGMENT_FAILURES: u32 = 6;
const MAX_PLAYLIST_FAILURES: u32 = 5;
const TS_SYNC: u8 = 0x47;
/// Longest wait for the next chunk of a segment before moving on.
const CHUNK_IDLE: Duration = Duration::from_secs(30);

/// Downloads stream resources. Implemented by [`crate::net::PublicHttpClient`]; tests use a
/// mock. Returns the body and the URL it came from (after redirects).
pub trait Fetch: Send + Sync + 'static {
    fn fetch<'a>(
        &'a self,
        url: &'a Url,
        limit: u64,
        deadline: Duration,
    ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>>;

    /// Opens `url` for reading chunk by chunk (segments). `deadline` covers the response
    /// headers. The default reads the whole body with [`Fetch::fetch`] and yields it as one
    /// chunk (tests); the HTTP client streams.
    fn open_stream<'a>(
        &'a self,
        url: &'a Url,
        deadline: Duration,
    ) -> BoxFuture<'a, Result<Box<dyn ChunkSource + 'a>>> {
        Box::pin(async move {
            let (body, _) = self.fetch(url, SEGMENT_LIMIT, deadline).await?;
            Ok(Box::new(OneChunk(Some(body))) as Box<dyn ChunkSource + 'a>)
        })
    }
}

/// A body read incrementally.
pub trait ChunkSource: Send {
    /// The next chunk, or `None` at the end.
    fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>>;
}

struct OneChunk(Option<Vec<u8>>);

impl ChunkSource for OneChunk {
    fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>> {
        let c = self.0.take();
        Box::pin(async move { Ok(c) })
    }
}

impl ChunkSource for crate::net::StreamingResponse {
    fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>> {
        Box::pin(self.chunk())
    }
}

impl Fetch for crate::net::PublicHttpClient {
    fn fetch<'a>(
        &'a self,
        url: &'a Url,
        limit: u64,
        deadline: Duration,
    ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
        Box::pin(async move {
            let r = self.get(url, limit, deadline).await?;
            Ok((r.body, r.url))
        })
    }

    fn open_stream<'a>(
        &'a self,
        url: &'a Url,
        deadline: Duration,
    ) -> BoxFuture<'a, Result<Box<dyn ChunkSource + 'a>>> {
        Box::pin(async move {
            let r = self.open(url, None, deadline).await?;
            Ok(Box::new(r) as Box<dyn ChunkSource + 'a>)
        })
    }
}

/// Delivery statistics of a relay, read by the session to tell "the TV is reading the live
/// stream" from "the TV is stuck loading" (LG reports `LG_TRANSITIONING` for both).
#[derive(Debug)]
pub struct FeedMeter {
    origin: Instant,
    /// Milliseconds after `origin` of the last write; meaningful once `bytes > 0`.
    last_write_ms: AtomicU64,
    bytes: AtomicU64,
    /// A feed to the TV ended before a single byte was delivered.
    failed: std::sync::atomic::AtomicBool,
}

impl Default for FeedMeter {
    fn default() -> Self {
        Self::new()
    }
}

impl FeedMeter {
    #[must_use]
    pub fn new() -> Self {
        Self {
            origin: Instant::now(),
            last_write_ms: AtomicU64::new(0),
            bytes: AtomicU64::new(0),
            failed: std::sync::atomic::AtomicBool::new(false),
        }
    }

    /// Records that a feed ended; it counts as a failure only if nothing was ever delivered.
    pub fn feed_ended(&self) {
        if self.bytes() == 0 {
            self.failed.store(true, Ordering::Relaxed);
        }
    }

    /// A feed ended without delivering anything (the TV gave up or the source failed).
    #[must_use]
    pub fn failed(&self) -> bool {
        self.failed.load(Ordering::Relaxed) && self.bytes() == 0
    }

    fn record(&self, n: usize) {
        let ms = u64::try_from(self.origin.elapsed().as_millis()).unwrap_or(u64::MAX);
        self.last_write_ms.store(ms, Ordering::Relaxed);
        self.bytes.fetch_add(n as u64, Ordering::Relaxed);
    }

    /// Total bytes delivered to the TV.
    #[must_use]
    pub fn bytes(&self) -> u64 {
        self.bytes.load(Ordering::Relaxed)
    }

    /// Whether data was delivered within `window`.
    #[must_use]
    pub fn active_within(&self, window: Duration) -> bool {
        if self.bytes() == 0 {
            return false;
        }
        let last = Duration::from_millis(self.last_write_ms.load(Ordering::Relaxed));
        self.origin.elapsed().saturating_sub(last) <= window
    }
}

// ------------------------------------------------------------------------------- parsing

/// One rendition listed by a master playlist.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Variant {
    pub url: Url,
    pub bandwidth: u64,
    /// The rendition's audio is a separate playlist (`AUDIO` group with a `URI`), so its own
    /// segments carry no sound.
    pub separate_audio: bool,
}

/// One media segment.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Segment {
    pub seq: u64,
    pub url: Url,
}

/// A media playlist.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaPlaylist {
    pub target_duration: Duration,
    pub segments: Vec<Segment>,
    /// `EXT-X-ENDLIST`: a finished (VOD) stream.
    pub ended: bool,
}

/// A parsed HLS playlist.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Hls {
    Master(Vec<Variant>),
    Media(MediaPlaylist),
}

fn unsupported(detail: impl Into<String>) -> CoreError {
    CoreError::UnsupportedMedia {
        detail: detail.into(),
    }
}

/// Splits an attribute list (`A=1,B="x,y",C=z`) into pairs; quoted values keep their commas.
fn attributes(list: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let mut rest = list.trim();
    while !rest.is_empty() {
        let Some((key, after)) = rest.split_once('=') else {
            break;
        };
        let key = key.trim().to_ascii_uppercase();
        let (value, tail) = if let Some(q) = after.strip_prefix('"') {
            match q.split_once('"') {
                Some((v, t)) => (v.to_string(), t),
                None => (q.to_string(), ""),
            }
        } else {
            match after.split_once(',') {
                Some((v, t)) => (v.trim().to_string(), t),
                None => (after.trim().to_string(), ""),
            }
        };
        out.push((key, value));
        rest = tail.trim_start_matches(|c: char| c == ',' || c.is_whitespace());
    }
    out
}

fn attr<'a>(attrs: &'a [(String, String)], key: &str) -> Option<&'a str> {
    attrs
        .iter()
        .find(|(k, _)| k == key)
        .map(|(_, v)| v.as_str())
}

/// Why an `EXT-X-KEY` / `EXT-X-SESSION-KEY` makes a stream uncastable, or `None` for
/// `METHOD=NONE`. A key without a METHOD is malformed and refused as encrypted.
fn key_refusal(attrs: &[(String, String)]) -> Option<CoreError> {
    let Some(method) = attr(attrs, "METHOD") else {
        return Some(unsupported(
            "this stream is encrypted, so it can't be sent to the TV",
        ));
    };
    if method.eq_ignore_ascii_case("NONE") {
        return None;
    }
    let is_drm_method = [
        "SAMPLE-AES",
        "SAMPLE-AES-CTR",
        "SAMPLE-AES-CENC",
        "ISO-23001-7",
    ]
    .iter()
    .any(|m| method.eq_ignore_ascii_case(m));
    let is_drm_keyformat =
        attr(attrs, "KEYFORMAT").is_some_and(|kf| !kf.eq_ignore_ascii_case("identity"));

    if is_drm_method || is_drm_keyformat {
        Some(unsupported(
            "this stream is DRM-protected (encrypted), so it can't be cast",
        ))
    } else {
        Some(unsupported(
            "this stream is encrypted, so it can't be sent to the TV",
        ))
    }
}

fn join(base: &Url, reference: &str) -> Result<Url> {
    let u = base
        .join(reference)
        .map_err(|e| unsupported(format!("bad URI in HLS playlist: {e}")))?;
    if matches!(u.scheme(), "http" | "https") {
        Ok(u)
    } else {
        Err(unsupported(format!(
            "HLS playlist refers to a '{}' URI; only http/https are supported",
            u.scheme()
        )))
    }
}

/// Parses an HLS playlist. `base` is the URL the playlist came from.
///
/// # Errors
/// [`CoreError::UnsupportedMedia`] for non-HLS input and for streams the relay can't carry
/// (see the module docs).
pub fn parse(base: &Url, body: &[u8]) -> Result<Hls> {
    let text = String::from_utf8_lossy(body);
    let text = text.trim_start_matches('\u{feff}');
    let mut lines = text.lines().map(str::trim).filter(|l| !l.is_empty());
    if !lines.next().is_some_and(|l| l.starts_with("#EXTM3U")) {
        // Say what came back instead: providers that serve their stream only to their own
        // player often answer an outside request with a web page or a JSON error.
        let got = match text.trim_start().chars().next() {
            Some('<') => "a web page",
            Some('{' | '[') => "JSON data",
            None => "nothing",
            _ => "something else",
        };
        return Err(unsupported(format!(
            "the link answered with {got}, not an HLS playlist"
        )));
    }

    let mut variants = Vec::new();
    let mut separate_audio_groups = HashSet::new();
    let mut pending_variant: Option<(u64, Option<String>)> = None;
    let mut segments = Vec::new();
    let mut expect_segment = false;
    let mut seq: u64 = 0;
    let mut target = Duration::from_secs(6);
    let mut ended = false;

    for line in lines {
        if let Some(rest) = line.strip_prefix('#') {
            let (tag, value) = rest.split_once(':').unwrap_or((rest, ""));
            match tag.to_ascii_uppercase().as_str() {
                "EXT-X-STREAM-INF" => {
                    let a = attributes(value);
                    let bw = attr(&a, "BANDWIDTH")
                        .and_then(|b| b.parse().ok())
                        .unwrap_or(0);
                    pending_variant = Some((bw, attr(&a, "AUDIO").map(str::to_string)));
                }
                "EXT-X-MEDIA" => {
                    let a = attributes(value);
                    if attr(&a, "TYPE").is_some_and(|t| t.eq_ignore_ascii_case("AUDIO"))
                        && attr(&a, "URI").is_some()
                    {
                        if let Some(g) = attr(&a, "GROUP-ID") {
                            separate_audio_groups.insert(g.to_string());
                        }
                    }
                }
                "EXT-X-TARGETDURATION" => {
                    if let Ok(s) = value.trim().parse::<u64>() {
                        target = Duration::from_secs(s.clamp(1, 60));
                    }
                }
                "EXT-X-MEDIA-SEQUENCE" => seq = value.trim().parse().unwrap_or(0),
                "EXTINF" => expect_segment = true,
                "EXT-X-ENDLIST" => ended = true,
                "EXT-X-KEY" | "EXT-X-SESSION-KEY" => {
                    let a = attributes(value);
                    if let Some(err) = key_refusal(&a) {
                        return Err(err);
                    }
                }
                "EXT-X-MAP" => {
                    return Err(unsupported(
                        "this stream uses fMP4 segments, which the TV relay can't carry",
                    ))
                }
                "EXT-X-BYTERANGE" => {
                    return Err(unsupported(
                        "this stream uses byte-range segments, which the TV relay can't carry",
                    ))
                }
                _ => {}
            }
            continue;
        }
        // A URI line.
        if let Some((bandwidth, audio)) = pending_variant.take() {
            if variants.len() < MAX_VARIANTS {
                variants.push((join(base, line)?, bandwidth, audio));
            }
        } else if expect_segment {
            expect_segment = false;
            if segments.len() >= MAX_SEGMENTS {
                return Err(unsupported("HLS playlist has too many segments"));
            }
            segments.push(Segment {
                seq,
                url: join(base, line)?,
            });
            seq = seq.saturating_add(1);
        }
    }

    if !variants.is_empty() {
        return Ok(Hls::Master(
            variants
                .into_iter()
                .map(|(url, bandwidth, audio)| Variant {
                    url,
                    bandwidth,
                    separate_audio: audio.is_some_and(|g| separate_audio_groups.contains(&g)),
                })
                .collect(),
        ));
    }
    Ok(Hls::Media(MediaPlaylist {
        target_duration: target,
        segments,
        ended,
    }))
}

/// Picks the rendition for the TV: muxed audio, the highest bandwidth up to
/// [`MAX_RELAY_BANDWIDTH`] (or the lowest if all are above it).
///
/// # Errors
/// [`CoreError::UnsupportedMedia`] if every rendition has separate audio.
pub fn choose_variant(variants: &[Variant]) -> Result<&Variant> {
    let muxed: Vec<&Variant> = variants.iter().filter(|v| !v.separate_audio).collect();
    let within = muxed
        .iter()
        .filter(|v| v.bandwidth <= MAX_RELAY_BANDWIDTH)
        .max_by_key(|v| v.bandwidth);
    within
        .or_else(|| muxed.iter().min_by_key(|v| v.bandwidth))
        .copied()
        .ok_or_else(|| {
            unsupported("this stream's sound is a separate track, which the TV relay can't carry")
        })
}

/// A media playlist URL to poll, and its current contents.
pub struct Resolved {
    pub media_url: Url,
    pub playlist: MediaPlaylist,
}

async fn fetch_playlist(f: &dyn Fetch, url: &Url) -> Result<Hls> {
    let (body, from) = f.fetch(url, PLAYLIST_LIMIT, PLAYLIST_DEADLINE).await?;
    parse(&from, &body)
}

/// Fetches `source` and, for a master playlist, the chosen rendition.
///
/// # Errors
/// Download errors and [`CoreError::UnsupportedMedia`].
pub async fn resolve(f: &dyn Fetch, source: &Url) -> Result<Resolved> {
    match fetch_playlist(f, source).await? {
        Hls::Media(playlist) => Ok(Resolved {
            media_url: source.clone(),
            playlist,
        }),
        Hls::Master(variants) => {
            let media_url = choose_variant(&variants)?.url.clone();
            match fetch_playlist(f, &media_url).await? {
                Hls::Media(playlist) => Ok(Resolved {
                    media_url,
                    playlist,
                }),
                Hls::Master(_) => Err(unsupported("HLS master playlist points to another master")),
            }
        }
    }
}

/// Checks before casting that the stream can be relayed, so the user gets a clear error
/// instead of a TV that never starts.
///
/// # Errors
/// Download errors and [`CoreError::UnsupportedMedia`].
pub async fn probe(f: &dyn Fetch, source: &Url) -> Result<()> {
    let r = resolve(f, source).await?;
    if r.playlist.ended && r.playlist.segments.is_empty() {
        return Err(unsupported("the HLS stream has no segments"));
    }
    if let Some(s) = r.playlist.segments.first() {
        let path = s.url.path().to_ascii_lowercase();
        if [
            ".aac", ".mp3", ".ac3", ".m4s", ".mp4", ".m4a", ".vtt", ".webvtt",
        ]
        .iter()
        .any(|ext| path.ends_with(ext))
        {
            return Err(unsupported(
                "this stream's segments are not MPEG-TS, so the TV relay can't carry them",
            ));
        }
    }
    Ok(())
}

/// Timing knobs for [`feed`]; production uses [`FeedTiming::default`].
#[derive(Debug, Clone, Copy)]
pub struct FeedTiming {
    /// Shortest pause between playlist polls.
    pub min_poll: Duration,
    /// How long a live source may go without a new segment before the feed ends.
    pub max_idle: Duration,
}

impl Default for FeedTiming {
    fn default() -> Self {
        Self {
            min_poll: Duration::from_secs(1),
            max_idle: Duration::from_secs(60),
        }
    }
}

/// Streams `source` into `out` as continuous MPEG-TS until the TV disconnects, a VOD stream
/// ends, or the source fails. Returns the bytes written.
///
/// # Errors
/// Download errors, [`CoreError::UnsupportedMedia`] and [`CoreError::SourceUnavailable`] when
/// the source stops producing segments. A TV that disconnects is not an error.
pub async fn feed<W>(
    f: &dyn Fetch,
    source: &Url,
    out: &mut W,
    meter: &FeedMeter,
    timing: FeedTiming,
) -> Result<u64>
where
    W: AsyncWrite + Unpin + Send,
{
    let Resolved {
        media_url,
        mut playlist,
    } = resolve(f, source).await?;
    let mut next: Option<u64> = None;
    let mut sent: u64 = 0;
    let mut last_progress = Instant::now();
    let mut segment_failures = 0u32;
    let mut playlist_failures = 0u32;

    loop {
        let first = playlist.segments.first().map(|s| s.seq);
        let last = playlist.segments.last().map(|s| s.seq);
        if let (Some(first), Some(last)) = (first, last) {
            let edge = if playlist.ended {
                first
            } else {
                last.saturating_sub(LIVE_EDGE_SEGMENTS - 1).max(first)
            };
            let from = match next {
                None => edge,
                Some(n) if n < first => {
                    log::info!("[relay] fell behind the live window; jumping to the live edge");
                    edge
                }
                Some(n) => n,
            };
            for seg in playlist.segments.iter().filter(|s| s.seq >= from) {
                // Segments are streamed to the TV as they download: VOD services use segments
                // of 4-11 MB (Rumble, 2026-11-19), and the LG TV drops a connection that stays
                // silent for ~4 s, so waiting for a whole segment lost the TV.
                match f.open_stream(&seg.url, SEGMENT_DEADLINE).await {
                    Ok(mut src) => {
                        segment_failures = 0;
                        let mut seg_bytes: u64 = 0;
                        loop {
                            let chunk =
                                match tokio::time::timeout(CHUNK_IDLE, src.next_chunk()).await {
                                    Ok(Ok(Some(c))) => c,
                                    Ok(Ok(None)) => break,
                                    Ok(Err(e)) => {
                                        log::warn!("[relay] segment {} cut short: {e}", seg.seq);
                                        break;
                                    }
                                    Err(_) => {
                                        log::warn!("[relay] segment {} stalled", seg.seq);
                                        break;
                                    }
                                };
                            if chunk.is_empty() {
                                continue;
                            }
                            if sent == 0 && chunk.first() != Some(&TS_SYNC) {
                                return Err(unsupported(
                                    "this stream's segments are not MPEG-TS, so the TV relay can't carry them",
                                ));
                            }
                            seg_bytes += chunk.len() as u64;
                            if seg_bytes > SEGMENT_LIMIT {
                                log::warn!("[relay] segment {} over the size limit", seg.seq);
                                break;
                            }
                            match tokio::time::timeout(LIVE_WRITE_TIMEOUT, out.write_all(&chunk))
                                .await
                            {
                                Ok(Ok(())) => {}
                                Ok(Err(_)) => return Ok(sent), // the TV closed the connection
                                Err(_) => {
                                    log::info!("[relay] the TV stopped reading; ending the feed");
                                    return Ok(sent);
                                }
                            }
                            sent += chunk.len() as u64;
                            meter.record(chunk.len());
                        }
                    }
                    Err(e) => {
                        segment_failures += 1;
                        log::warn!("[relay] segment {} skipped: {e}", seg.seq);
                        if segment_failures >= MAX_SEGMENT_FAILURES {
                            return Err(e);
                        }
                    }
                }
                next = Some(seg.seq + 1);
                last_progress = Instant::now();
            }
            if next.is_none() {
                next = Some(from);
            }
            if playlist.ended && next.is_some_and(|n| n > last) {
                let _ = out.flush().await;
                return Ok(sent);
            }
        } else if playlist.ended {
            return Ok(sent);
        }

        if last_progress.elapsed() > timing.max_idle {
            return Err(CoreError::SourceUnavailable {
                detail: format!("{} stopped producing new segments", redact_url(&media_url)),
                http_status: None,
            });
        }
        tokio::time::sleep((playlist.target_duration / 2).max(timing.min_poll)).await;
        match fetch_playlist(f, &media_url).await {
            Ok(Hls::Media(p)) => {
                playlist_failures = 0;
                playlist = p;
            }
            Ok(Hls::Master(_)) => {
                return Err(unsupported(
                    "HLS media playlist turned into a master playlist",
                ))
            }
            Err(e) => {
                playlist_failures += 1;
                log::warn!("[relay] playlist refresh failed ({playlist_failures}): {e}");
                if playlist_failures >= MAX_PLAYLIST_FAILURES {
                    return Err(e);
                }
                // Keep the old playlist; nothing new will be sent this round.
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::sync::Mutex;

    fn u(s: &str) -> Url {
        Url::parse(s).unwrap()
    }

    /// Serves playlists (successive bodies per URL, the last one repeating) and segments.
    #[derive(Default)]
    struct Mock {
        playlists: Mutex<HashMap<String, Vec<String>>>,
        segments: HashMap<String, Vec<u8>>,
        redirect: HashMap<String, String>,
        fetched: Mutex<Vec<String>>,
    }

    impl Mock {
        fn playlist(mut self, url: &str, bodies: &[&str]) -> Self {
            self.playlists.get_mut().unwrap().insert(
                url.to_string(),
                bodies.iter().map(ToString::to_string).collect(),
            );
            self
        }
        fn segment(mut self, url: &str, data: &[u8]) -> Self {
            self.segments.insert(url.to_string(), data.to_vec());
            self
        }
    }

    impl Fetch for Mock {
        fn fetch<'a>(
            &'a self,
            url: &'a Url,
            _limit: u64,
            _deadline: Duration,
        ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
            Box::pin(async move {
                self.fetched.lock().unwrap().push(url.to_string());
                let key = url.to_string();
                let final_url = self
                    .redirect
                    .get(&key)
                    .map_or_else(|| url.clone(), |r| u(r));
                if let Some(seg) = self.segments.get(&key) {
                    return Ok((seg.clone(), final_url));
                }
                let mut p = self.playlists.lock().unwrap();
                match p.get_mut(&key) {
                    Some(bodies) => {
                        let body = if bodies.len() > 1 {
                            bodies.remove(0)
                        } else {
                            bodies[0].clone()
                        };
                        Ok((body.into_bytes(), final_url))
                    }
                    None => Err(CoreError::SourceUnavailable {
                        detail: format!("404 {key}"),
                        http_status: Some(404),
                    }),
                }
            })
        }
    }

    fn ts(tag: u8) -> Vec<u8> {
        vec![TS_SYNC, tag, tag, tag]
    }

    fn media(seq: u64, n: u64, ended: bool) -> String {
        let mut s = format!(
            "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:{seq}\n"
        );
        for i in seq..seq + n {
            s.push_str(&format!("#EXTINF:4.0,\nseg{i}.ts\n"));
        }
        if ended {
            s.push_str("#EXT-X-ENDLIST\n");
        }
        s
    }

    const FAST: FeedTiming = FeedTiming {
        min_poll: Duration::from_millis(5),
        max_idle: Duration::from_millis(300),
    };

    #[test]
    fn parses_master_and_marks_separate_audio() {
        let body = "#EXTM3U\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"en\",URI=\"audio/en.m3u8\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.4d401f,mp4a.40.2\",RESOLUTION=640x360\n\
            low/index.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,AUDIO=\"aud\"\n\
            hi/index.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=2500000\n\
            https://cdn.example/mid.m3u8?token=a,b\n";
        let Hls::Master(v) =
            parse(&u("https://s.example/live/master.m3u8"), body.as_bytes()).unwrap()
        else {
            panic!("expected master")
        };
        assert_eq!(v.len(), 3);
        assert_eq!(v[0].url.as_str(), "https://s.example/live/low/index.m3u8");
        assert!(v[1].separate_audio);
        assert!(!v[2].separate_audio);
        assert_eq!(v[2].url.as_str(), "https://cdn.example/mid.m3u8?token=a,b");
        // Muxed audio wins over the higher-bandwidth rendition with a separate audio track.
        assert_eq!(choose_variant(&v).unwrap().bandwidth, 2_500_000);
    }

    #[test]
    fn variant_choice_caps_bandwidth_and_refuses_audio_only_tracks() {
        let mk = |bw, sep| Variant {
            url: u("https://s.example/x.m3u8"),
            bandwidth: bw,
            separate_audio: sep,
        };
        assert_eq!(
            choose_variant(&[mk(20_000_000, false), mk(8_000_000, false)])
                .unwrap()
                .bandwidth,
            8_000_000
        );
        assert_eq!(
            choose_variant(&[mk(30_000_000, false), mk(20_000_000, false)])
                .unwrap()
                .bandwidth,
            20_000_000
        );
        assert!(choose_variant(&[mk(1, true)]).is_err());
    }

    #[test]
    fn parses_media_playlist_with_sequence_and_relative_uris() {
        let Hls::Media(m) = parse(
            &u("https://cdn.example/a/b/chunklist.m3u8"),
            media(67073, 3, false).as_bytes(),
        )
        .unwrap() else {
            panic!("expected media")
        };
        assert_eq!(m.target_duration, Duration::from_secs(4));
        assert!(!m.ended);
        assert_eq!(m.segments.len(), 3);
        assert_eq!(m.segments[0].seq, 67073);
        assert_eq!(
            m.segments[2].url.as_str(),
            "https://cdn.example/a/b/seg67075.ts"
        );
    }

    #[test]
    fn refuses_streams_the_relay_cannot_carry() {
        let base = u("https://s.example/x.m3u8");
        for (body, why) in [
            ("<html>nope</html>", "not an HLS playlist"),
            (
                "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n",
                "encrypted",
            ),
            (
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n",
                "encrypted",
            ),
            (
                "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\na.m4s\n",
                "fMP4",
            ),
            (
                "#EXTM3U\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@0\na.ts\n",
                "byte-range",
            ),
            ("#EXTM3U\n#EXTINF:4,\nrtmp://h/a.ts\n", "only http/https"),
        ] {
            match parse(&base, body.as_bytes()) {
                Err(CoreError::UnsupportedMedia { detail }) => {
                    assert!(detail.contains(why), "{detail} should mention {why}");
                }
                other => panic!("{body:?} → {other:?}"),
            }
        }
        // METHOD=NONE is fine; a BOM and CRLF are tolerated.
        let ok = "\u{feff}#EXTM3U\r\n#EXT-X-KEY:METHOD=NONE\r\n#EXTINF:4,\r\na.ts\r\n";
        assert!(matches!(parse(&base, ok.as_bytes()), Ok(Hls::Media(_))));
    }

    #[test]
    fn attribute_lists_keep_quoted_commas() {
        let a = attributes("BANDWIDTH=1,CODECS=\"a,b\",AUDIO=\"g\", NAME=x");
        assert_eq!(attr(&a, "CODECS"), Some("a,b"));
        assert_eq!(attr(&a, "AUDIO"), Some("g"));
        assert_eq!(attr(&a, "NAME"), Some("x"));
        assert_eq!(attr(&a, "BANDWIDTH"), Some("1"));
    }

    #[tokio::test]
    async fn live_feed_starts_near_the_edge_and_follows_new_segments() {
        let src = "https://cdn.example/live/chunklist.m3u8";
        let mut m = Mock::default().playlist(
            src,
            &[
                &media(10, 5, false),
                &media(12, 5, false),
                &media(13, 5, false),
            ],
        );
        for i in 10..18 {
            m = m.segment(&format!("https://cdn.example/live/seg{i}.ts"), &ts(i as u8));
        }
        let meter = FeedMeter::new();
        let mut out = Vec::new();
        // The mock stops adding segments after the third playlist, so the feed ends with
        // "stopped producing" after max_idle.
        let r = feed(&m, &u(src), &mut out, &meter, FAST).await;
        assert!(
            matches!(r, Err(CoreError::SourceUnavailable { .. })),
            "{r:?}"
        );
        // Edge = last 3 of 10..=14 → 12,13,14, then 15,16, then 17. Nothing repeated.
        let expected: Vec<u8> = (12..18).flat_map(|i| ts(i as u8)).collect();
        assert_eq!(out, expected);
        assert_eq!(meter.bytes(), expected.len() as u64);
        assert!(meter.active_within(Duration::from_secs(5)));
    }

    #[tokio::test]
    async fn vod_feed_sends_everything_then_ends() {
        let src = "https://cdn.example/vod/index.m3u8";
        let mut m = Mock::default().playlist(src, &[&media(0, 4, true)]);
        for i in 0..4 {
            m = m.segment(&format!("https://cdn.example/vod/seg{i}.ts"), &ts(i));
        }
        let mut out = Vec::new();
        let n = feed(&m, &u(src), &mut out, &FeedMeter::new(), FAST)
            .await
            .unwrap();
        assert_eq!(out, (0..4).flat_map(ts).collect::<Vec<u8>>());
        assert_eq!(n, out.len() as u64);
    }

    #[tokio::test]
    async fn master_is_resolved_and_segments_follow_the_redirected_base() {
        let master = "https://s.example/master.m3u8";
        let variant = "https://s.example/v2/index.m3u8";
        let mut m = Mock::default()
            .playlist(
                master,
                &["#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\nv1/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=200\nv2/index.m3u8\n"],
            )
            .playlist(variant, &[&media(0, 2, true)])
            .segment("https://edge.example/x/seg0.ts", &ts(0))
            .segment("https://edge.example/x/seg1.ts", &ts(1));
        m.redirect
            .insert(variant.into(), "https://edge.example/x/index.m3u8".into());
        let mut out = Vec::new();
        feed(&m, &u(master), &mut out, &FeedMeter::new(), FAST)
            .await
            .unwrap();
        assert_eq!(out, [ts(0), ts(1)].concat());
        assert!(!m.fetched.lock().unwrap().iter().any(|f| f.contains("v1/")));
    }

    #[tokio::test]
    async fn non_ts_segments_are_refused_before_anything_is_sent() {
        let src = "https://s.example/a.m3u8";
        let m = Mock::default()
            .playlist(src, &[&media(0, 1, true)])
            .segment(
                "https://s.example/seg0.ts",
                b"ID3\x04 not a transport stream",
            );
        let mut out = Vec::new();
        let r = feed(&m, &u(src), &mut out, &FeedMeter::new(), FAST).await;
        assert!(matches!(r, Err(CoreError::UnsupportedMedia { .. })));
        assert!(out.is_empty());
    }

    #[tokio::test]
    async fn missing_segments_are_skipped_but_persistent_failure_ends_the_feed() {
        let src = "https://s.example/a.m3u8";
        let m = Mock::default()
            .playlist(src, &[&media(0, 3, true)])
            .segment("https://s.example/seg0.ts", &ts(0))
            .segment("https://s.example/seg2.ts", &ts(2)); // seg1 is gone
        let mut out = Vec::new();
        feed(&m, &u(src), &mut out, &FeedMeter::new(), FAST)
            .await
            .unwrap();
        assert_eq!(out, [ts(0), ts(2)].concat());

        let all_missing = Mock::default().playlist(src, &[&media(0, 10, true)]);
        let r = feed(
            &all_missing,
            &u(src),
            &mut Vec::new(),
            &FeedMeter::new(),
            FAST,
        )
        .await;
        assert!(matches!(r, Err(CoreError::SourceUnavailable { .. })));
    }

    #[tokio::test]
    async fn probe_rejects_audio_only_and_empty_streams() {
        let a = "https://s.example/a.m3u8";
        let m = Mock::default().playlist(a, &["#EXTM3U\n#EXTINF:4,\nchunk.aac\n"]);
        assert!(matches!(
            probe(&m, &u(a)).await,
            Err(CoreError::UnsupportedMedia { .. })
        ));
        let e = Mock::default().playlist(a, &["#EXTM3U\n#EXT-X-ENDLIST\n"]);
        assert!(probe(&e, &u(a)).await.is_err());
        let ok = Mock::default().playlist(a, &[&media(5, 3, false)]);
        assert!(probe(&ok, &u(a)).await.is_ok());
    }

    #[test]
    fn idle_meter_is_not_active() {
        let m = FeedMeter::new();
        assert!(!m.active_within(Duration::from_secs(60)));
        m.record(10);
        assert!(m.active_within(Duration::from_secs(1)));
    }

    #[test]
    fn a_feed_that_delivered_nothing_is_a_failure() {
        let m = FeedMeter::new();
        assert!(!m.failed());
        m.feed_ended();
        assert!(m.failed());
        let ok = FeedMeter::new();
        ok.record(188);
        ok.feed_ended();
        assert!(!ok.failed(), "a feed that delivered video is not a failure");
    }

    /// Regression (Rumble VOD, 2026-11-19): a slow multi-megabyte segment must reach the TV as
    /// it downloads. The LG TV drops a connection that stays silent for about 4 s.
    #[tokio::test]
    async fn segments_stream_to_the_tv_while_they_download() {
        let base = crate::source::test_origin::start().await;
        let client = crate::source::test_origin::client();
        let src = Url::parse(&format!("{base}/slow/index.m3u8")).unwrap();
        let (mut tv, mut relay_end) = tokio::io::duplex(64 * 1024);
        let meter = FeedMeter::new();
        let started = Instant::now();
        let feed = async { feed(&client, &src, &mut relay_end, &meter, FAST).await };
        let first = async {
            use tokio::io::AsyncReadExt;
            let mut b = [0u8; 1];
            tv.read_exact(&mut b).await.unwrap();
            (b[0], started.elapsed())
        };
        let (r, (byte, at)) = tokio::join!(feed, first);
        assert_eq!(byte, TS_SYNC);
        assert!(at < Duration::from_millis(1500), "first byte after {at:?}");
        assert_eq!(r.unwrap(), 188 * 2);
    }

    #[test]
    fn session_keys_are_refused_in_the_master_playlist() {
        let base = u("https://s.example/master.m3u8");
        let drm_master = "#EXTM3U\n\
            #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",\
            KEYFORMAT=\"com.apple.streamingkeydelivery\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=1\n\
            v.m3u8\n";
        match parse(&base, drm_master.as_bytes()) {
            Err(CoreError::UnsupportedMedia { detail }) => {
                assert!(detail.contains("DRM"), "{detail} should mention DRM");
            }
            other => panic!("expected UnsupportedMedia, got {other:?}"),
        }

        let none_master = "#EXTM3U\n\
            #EXT-X-SESSION-KEY:METHOD=NONE,URI=\"skd://x\",\
            KEYFORMAT=\"com.apple.streamingkeydelivery\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=1\n\
            v.m3u8\n";
        assert!(matches!(
            parse(&base, none_master.as_bytes()),
            Ok(Hls::Master(_))
        ));
    }

    #[test]
    fn drm_keys_are_named_as_drm() {
        let base = u("https://s.example/media.m3u8");
        let cases = [
            "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\"\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"skd://k\"\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=ISO-23001-7,URI=\"skd://k\"\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",\
             KEYFORMAT=\"com.widevine.alpha\"\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",\
             KEYFORMAT=\"com.microsoft.playready\"\n#EXTINF:4,\na.ts\n",
        ];
        for body in cases {
            match parse(&base, body.as_bytes()) {
                Err(CoreError::UnsupportedMedia { detail }) => {
                    assert!(
                        detail.contains("DRM") && detail.contains("encrypted"),
                        "{detail} should mention both DRM and encrypted"
                    );
                }
                other => panic!("{body:?} → {other:?}"),
            }
        }
    }

    #[test]
    fn plain_aes_is_encrypted_not_drm() {
        let base = u("https://s.example/media.m3u8");
        let plain_cases = [
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",KEYFORMAT=\"identity\"\n\
             #EXTINF:4,\na.ts\n",
        ];
        for body in plain_cases {
            match parse(&base, body.as_bytes()) {
                Err(CoreError::UnsupportedMedia { detail }) => {
                    assert!(
                        detail.contains("encrypted") && !detail.contains("DRM"),
                        "{detail} should mention encrypted but not DRM"
                    );
                }
                other => panic!("{body:?} → {other:?}"),
            }
        }

        // A key without METHOD is malformed: still refused, as before this change.
        match parse(&base, b"#EXTM3U\n#EXT-X-KEY:URI=\"k\"\n#EXTINF:4,\na.ts\n") {
            Err(CoreError::UnsupportedMedia { detail }) => assert!(detail.contains("encrypted")),
            other => panic!("a key without METHOD must be refused: {other:?}"),
        }

        let none_cases = [
            "#EXTM3U\n#EXT-X-KEY:method=none\n#EXTINF:4,\na.ts\n",
            "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\na.ts\n",
        ];
        for body in none_cases {
            assert!(
                matches!(parse(&base, body.as_bytes()), Ok(Hls::Media(_))),
                "{body:?} should be allowed"
            );
        }
    }
}
