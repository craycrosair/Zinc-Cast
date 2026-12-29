//! Cast-readiness of a media source found on a web page, checked **before** casting.
//!
//! The Browser finds candidate stream URLs inside a page's players. A URL being visible to the
//! page does not mean a TV can load it: providers sign stream URLs for their own player session
//! (cookies, tokens, referrer checks), and anything else gets HTTP 401/403. Tested 2026-11-19
//! on the regression page `luciferdonghua.in/oriental-martial-academy-episode-19-…`: the
//! Dailymotion manifest the page's player loaded answered **403** to a request outside that
//! player. Zinc Cast does not imitate a provider's session (no copied cookies, no forged
//! headers), so such a source is reported as [`Verdict::Restricted`] instead of being "cast"
//! and failing on the TV.
//!
//! The check fetches exactly what the TV path would fetch, through the same policy as the
//! relays ([`crate::net::PublicPolicy::streams`]): one byte of a progressive file
//! (`Range: bytes=0-0`) or the HLS playlist chain ([`crate::relay::probe`]).

use crate::error::{CoreError, Result};
use crate::net::PublicHttpClient;
use std::time::Duration;
use url::Url;

/// Deadline for one readiness check.
pub const CHECK_DEADLINE: Duration = Duration::from_secs(15);

/// How a source is delivered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    /// One file (MP4, WebM, …), fetched with byte ranges.
    Progressive,
    /// HLS (`.m3u8`).
    Hls,
    /// MPEG-DASH (`.mpd`).
    Dash,
}

/// Whether the source can be cast.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Verdict {
    /// The TV path can load it.
    Ready,
    /// The provider refuses it outside its own player (HTTP 401/403/451).
    Restricted,
    /// Gone, offline or not answering.
    Unavailable,
    /// Not something a TV can play (web page, image, DASH, encrypted HLS, …).
    Unsupported,
    /// On the local network: handed to the TV directly, not checked from the phone.
    LocalNetwork,
}

/// Result of [`check`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaCheck {
    pub verdict: Verdict,
    pub kind: SourceKind,
    pub mime: Option<String>,
    pub http_status: Option<u16>,
    /// Size in bytes, for progressive files when the origin says.
    pub size: Option<u64>,
    /// The origin honours byte ranges (seeking on the TV).
    pub seekable: bool,
    /// Plain-language reason for anything but `Ready`.
    pub detail: String,
}

/// Facts about a progressive file needed to proxy it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProgressiveInfo {
    pub mime: String,
    pub size: Option<u64>,
    pub ranges: bool,
}

impl ProgressiveInfo {
    /// A TV can seek in it by bytes.
    #[must_use]
    pub fn seekable(&self) -> bool {
        self.ranges && self.size.is_some()
    }
}

/// What a link turned out to be, whatever its name says.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Probed {
    File(ProgressiveInfo),
    /// An HLS playlist behind a link without `.m3u8`.
    Hls,
}

/// The content types HLS playlists are served with.
fn is_hls_type(ct: Option<&str>) -> bool {
    ct.and_then(|c| c.split(';').next()).is_some_and(|c| {
        matches!(
            c.trim().to_ascii_lowercase().as_str(),
            "application/vnd.apple.mpegurl"
                | "application/x-mpegurl"
                | "audio/mpegurl"
                | "audio/x-mpegurl"
                | "vnd.apple.mpegurl"
        )
    })
}

/// Delivery kind by path extension (query and fragment ignored).
#[must_use]
pub fn kind_of(url: &Url) -> SourceKind {
    let path = url.path().to_ascii_lowercase();
    if path.ends_with(".m3u8") {
        SourceKind::Hls
    } else if path.ends_with(".mpd") {
        SourceKind::Dash
    } else {
        SourceKind::Progressive
    }
}

/// Whether a `Content-Type` can be a playable file. `None` (absent) is given the benefit of
/// the doubt; the extension decided the kind already.
#[must_use]
pub fn playable_content_type(ct: Option<&str>) -> bool {
    let Some(ct) = ct else { return true };
    let base = ct
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    base.starts_with("video/")
        || base.starts_with("audio/")
        || matches!(
            base.as_str(),
            "application/octet-stream"
                | "binary/octet-stream"
                | "application/mp4"
                | "application/x-matroska"
                | ""
        )
}

/// Normalises a served `Content-Type` to a MIME for the TV, falling back to the extension.
fn mime_for(ct: Option<&str>, url: &Url) -> String {
    let base = ct.and_then(|c| c.split(';').next()).map(str::trim);
    match base {
        Some(b) if b.starts_with("video/") || b.starts_with("audio/") => b.to_ascii_lowercase(),
        _ => crate::media::detect_mime_type(url.path()).to_string(),
    }
}

/// Fetches the first byte of a file that must not be a playlist. See [`probe`].
///
/// # Errors
/// As [`probe`], and [`CoreError::UnsupportedMedia`] for a playlist.
pub async fn probe_progressive(client: &PublicHttpClient, url: &Url) -> Result<ProgressiveInfo> {
    match probe(client, url).await? {
        Probed::File(info) => Ok(info),
        Probed::Hls => Err(CoreError::UnsupportedMedia {
            detail: "the link answers with a playlist instead of a video".into(),
        }),
    }
}

/// Fetches the first byte of a link and says what it delivers.
///
/// # Errors
/// Download errors; [`CoreError::UnsupportedMedia`] if the link answers with a web page or
/// another non-media type.
pub async fn probe(client: &PublicHttpClient, url: &Url) -> Result<Probed> {
    let r = client.open(url, Some("bytes=0-0"), CHECK_DEADLINE).await?;
    if is_hls_type(r.content_type.as_deref()) {
        return Ok(Probed::Hls);
    }
    if !playable_content_type(r.content_type.as_deref()) {
        return Err(CoreError::UnsupportedMedia {
            detail: format!(
                "the link answers with {} instead of a video",
                r.content_type.as_deref().unwrap_or("something else")
            ),
        });
    }
    Ok(Probed::File(ProgressiveInfo {
        mime: mime_for(r.content_type.as_deref(), url),
        size: r.total_size(),
        ranges: r.ranges_supported(),
    }))
}

/// Maps a failure of the TV path to a verdict.
#[must_use]
pub fn verdict_for(e: &CoreError) -> (Verdict, Option<u16>) {
    match e {
        CoreError::SourceUnavailable {
            http_status: Some(s @ (401 | 403 | 451)),
            ..
        } => (Verdict::Restricted, Some(*s)),
        CoreError::SourceUnavailable { http_status, .. } => (Verdict::Unavailable, *http_status),
        CoreError::Timeout { .. } => (Verdict::Unavailable, None),
        _ => (Verdict::Unsupported, None),
    }
}

fn reason(verdict: Verdict, e: &CoreError) -> String {
    match verdict {
        Verdict::Restricted => {
            "the site only lets its own player load this video, so it can't be cast".into()
        }
        Verdict::Unavailable => match e {
            CoreError::Timeout { .. } => "the video didn't respond in time".into(),
            _ => "the video isn't available right now".into(),
        },
        _ => match e {
            CoreError::UnsupportedMedia { detail } => detail.clone(),
            CoreError::InvalidEndpoint { .. } => "this link can't be opened safely".into(),
            other => other.to_string(),
        },
    }
}

async fn check_hls(
    client: &PublicHttpClient,
    url: &Url,
    base: MediaCheck,
    fail: impl Fn(CoreError) -> MediaCheck,
) -> MediaCheck {
    match crate::relay::probe(client, url, &Default::default()).await {
        Ok(found) => MediaCheck {
            mime: Some(crate::media::HLS_MIME.into()),
            // A finished video can be skipped in: see `crate::relay`.
            seekable: found.playlist.total_duration().is_some(),
            ..base
        },
        Err(e) => MediaCheck {
            kind: base.kind,
            ..fail(e)
        },
    }
}

/// Checks whether `url` can be cast. Never fails: every outcome is a [`MediaCheck`].
pub async fn check(client: &PublicHttpClient, url: &Url) -> MediaCheck {
    let kind = kind_of(url);
    let base = MediaCheck {
        verdict: Verdict::Ready,
        kind,
        mime: None,
        http_status: None,
        size: None,
        seekable: false,
        detail: String::new(),
    };
    let fail = |e: CoreError| {
        let (verdict, http_status) = verdict_for(&e);
        MediaCheck {
            verdict,
            http_status,
            detail: reason(verdict, &e),
            ..base.clone()
        }
    };
    match kind {
        SourceKind::Dash => MediaCheck {
            verdict: Verdict::Unsupported,
            mime: Some("application/dash+xml".into()),
            detail: "DASH streams can't be sent to DLNA TVs".into(),
            ..base
        },
        SourceKind::Hls => check_hls(client, url, base.clone(), fail).await,
        SourceKind::Progressive => match probe(client, url).await {
            Ok(Probed::File(info)) => MediaCheck {
                seekable: info.seekable(),
                mime: Some(info.mime),
                size: info.size,
                ..base
            },
            Ok(Probed::Hls) => {
                let base = MediaCheck {
                    kind: SourceKind::Hls,
                    ..base.clone()
                };
                check_hls(client, url, base, fail).await
            }
            Err(e) => fail(e),
        },
    }
}

/// A loopback HTTP origin for tests: serves fixed responses by path, honouring `Range` for
/// `/file.mp4`.
#[cfg(test)]
pub(crate) mod test_origin {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    /// The body of `/file.mp4`: bytes 0..=255 repeated.
    pub fn file_body() -> Vec<u8> {
        (0..1000u32).map(|i| (i % 256) as u8).collect()
    }

    /// Starts the origin and returns `http://127.0.0.1:port`.
    pub async fn start() -> String {
        let l = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = l.local_addr().unwrap();
        tokio::spawn(async move {
            loop {
                let Ok((mut s, _)) = l.accept().await else {
                    return;
                };
                tokio::spawn(async move {
                    let mut buf = vec![0u8; 4096];
                    let n = s.read(&mut buf).await.unwrap_or(0);
                    let head = String::from_utf8_lossy(&buf[..n]).to_string();
                    let path = head.split(' ').nth(1).unwrap_or("/").to_string();
                    let range = head
                        .lines()
                        .find(|l| l.to_ascii_lowercase().starts_with("range:"))
                        .and_then(|l| l.split('=').nth(1))
                        .map(|r| r.trim().to_string());
                    // A big VOD segment that arrives slowly: one TS packet, a 2 s pause, the rest.
                    if path == "/slow/seg0.ts" {
                        let mut first = vec![0u8; 188];
                        first[0] = 0x47;
                        let out = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            188 * 2
                        );
                        let _ = s.write_all(out.as_bytes()).await;
                        let _ = s.write_all(&first).await;
                        let _ = s.flush().await;
                        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
                        let _ = s.write_all(&first).await;
                        return;
                    }
                    let (status, ct, body, extra) = match path.as_str() {
                        "/slow/index.m3u8" => (
                            "200 OK",
                            "application/vnd.apple.mpegurl",
                            b"#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:10,\nseg0.ts\n#EXT-X-ENDLIST\n".to_vec(),
                            String::new(),
                        ),
                        "/file.mp4" => {
                            let body = file_body();
                            match range.and_then(|r| {
                                let (a, b) = r.split_once('-')?;
                                Some((a.parse::<usize>().ok()?, b.parse::<usize>().ok()?))
                            }) {
                                Some((a, b)) => (
                                    "206 Partial Content",
                                    "video/mp4",
                                    body[a..=b].to_vec(),
                                    format!("Content-Range: bytes {a}-{b}/1000\r\nAccept-Ranges: bytes\r\n"),
                                ),
                                None => ("200 OK", "video/mp4", body, "Accept-Ranges: bytes\r\n".into()),
                            }
                        }
                        "/page.mp4" => (
                            "200 OK",
                            "text/html; charset=UTF-8",
                            b"<html></html>".to_vec(),
                            String::new(),
                        ),
                        "/signed.mp4" | "/signed.m3u8" => {
                            ("403 Forbidden", "text/plain", b"no".to_vec(), String::new())
                        }
                        "/drm/manifest.mpd" | "/drm/stream" => (
                            "200 OK",
                            "application/dash+xml",
                            concat!(
                                "<MPD><ContentProtection ",
                                "schemeIdUri=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"/>",
                                "</MPD>",
                            )
                            .as_bytes()
                            .to_vec(),
                            String::new(),
                        ),
                        "/drm/master.m3u8" => (
                            "200 OK",
                            "application/vnd.apple.mpegurl",
                            concat!(
                                "#EXTM3U\n",
                                "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\",",
                                "KEYFORMAT=\"com.apple.streamingkeydelivery\"\n",
                                "#EXT-X-STREAM-INF:BANDWIDTH=1\n",
                                "v.m3u8\n",
                            )
                            .as_bytes()
                            .to_vec(),
                            String::new(),
                        ),
                        _ => ("404 Not Found", "text/plain", b"x".to_vec(), String::new()),
                    };
                    let out = format!(
                        "HTTP/1.1 {status}\r\nContent-Type: {ct}\r\nContent-Length: {}\r\n{extra}Connection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = s.write_all(out.as_bytes()).await;
                    let _ = s.write_all(&body).await;
                });
            }
        });
        format!("http://{addr}")
    }

    /// A stream client that may reach the loopback origin (tests only).
    pub fn client() -> crate::net::PublicHttpClient {
        crate::net::PublicHttpClient::with_tls(
            crate::net::PublicPolicy {
                allow_loopback: true,
                ..crate::net::PublicPolicy::strict()
            },
            crate::net::tls::build(Vec::new()).unwrap(),
        )
        .unwrap()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn u(s: &str) -> Url {
        Url::parse(s).unwrap()
    }

    #[tokio::test]
    async fn check_reports_ready_restricted_unavailable_and_web_pages() {
        let base = test_origin::start().await;
        let c = test_origin::client();
        let ok = check(&c, &u(&format!("{base}/file.mp4"))).await;
        assert_eq!(ok.verdict, Verdict::Ready, "{ok:?}");
        assert_eq!(ok.size, Some(1000));
        assert!(ok.seekable);
        assert_eq!(ok.mime.as_deref(), Some("video/mp4"));

        let signed = check(&c, &u(&format!("{base}/signed.mp4"))).await;
        assert_eq!(signed.verdict, Verdict::Restricted);
        assert_eq!(signed.http_status, Some(403));
        assert!(signed.detail.contains("own player"));

        let hls = check(&c, &u(&format!("{base}/signed.m3u8"))).await;
        assert_eq!(hls.verdict, Verdict::Restricted);
        assert_eq!(hls.kind, SourceKind::Hls);

        let gone = check(&c, &u(&format!("{base}/missing.mp4"))).await;
        assert_eq!(gone.verdict, Verdict::Unavailable);
        assert_eq!(gone.http_status, Some(404));

        // A web page posing as a video is not one.
        let page = check(&c, &u(&format!("{base}/page.mp4"))).await;
        assert_eq!(page.verdict, Verdict::Unsupported);
        assert!(page.detail.contains("text/html"));

        let dash = check(&c, &u(&format!("{base}/x/manifest.mpd"))).await;
        assert_eq!(dash.verdict, Verdict::Unsupported);
        assert_eq!(dash.kind, SourceKind::Dash);
    }

    #[test]
    fn kinds_by_extension() {
        assert_eq!(
            kind_of(&u("https://a.b/x/master.m3u8?t=1")),
            SourceKind::Hls
        );
        assert_eq!(kind_of(&u("https://a.b/x/manifest.MPD")), SourceKind::Dash);
        assert_eq!(
            kind_of(&u("https://ia.archive.org/OMA%20EP%2019.mp4")),
            SourceKind::Progressive
        );
    }

    #[test]
    fn web_pages_and_images_are_not_videos() {
        assert!(playable_content_type(Some("video/mp4")));
        assert!(playable_content_type(Some("Video/MP4; charset=binary")));
        assert!(playable_content_type(Some("application/octet-stream")));
        assert!(playable_content_type(None));
        assert!(!playable_content_type(Some("text/html; charset=UTF-8")));
        assert!(!playable_content_type(Some("image/jpeg")));
        assert!(!playable_content_type(Some("application/json")));
    }

    #[test]
    fn provider_refusals_are_restricted_not_unavailable() {
        let e = |s| CoreError::SourceUnavailable {
            detail: String::new(),
            http_status: Some(s),
        };
        assert_eq!(verdict_for(&e(403)), (Verdict::Restricted, Some(403)));
        assert_eq!(verdict_for(&e(401)), (Verdict::Restricted, Some(401)));
        assert_eq!(verdict_for(&e(404)), (Verdict::Unavailable, Some(404)));
        assert_eq!(
            verdict_for(&CoreError::UnsupportedMedia { detail: "x".into() }).0,
            Verdict::Unsupported
        );
    }

    #[test]
    fn mime_prefers_the_served_type() {
        let url = u("https://a.b/v/file");
        assert_eq!(mime_for(Some("video/webm"), &url), "video/webm");
        assert_eq!(
            mime_for(Some("application/octet-stream"), &u("https://a.b/a.mkv")),
            "video/x-matroska"
        );
    }

    #[tokio::test]
    async fn drm_protected_sources_are_never_ready() {
        let base = test_origin::start().await;
        let client = test_origin::client();

        let mpd = check(&client, &u(&format!("{base}/drm/manifest.mpd"))).await;
        assert_eq!(mpd.verdict, Verdict::Unsupported);
        assert_eq!(mpd.kind, SourceKind::Dash);

        let stream = check(&client, &u(&format!("{base}/drm/stream"))).await;
        assert_eq!(stream.verdict, Verdict::Unsupported);

        let probe = probe_progressive(&client, &u(&format!("{base}/drm/stream"))).await;
        assert!(matches!(probe, Err(CoreError::UnsupportedMedia { .. })));

        let master = check(&client, &u(&format!("{base}/drm/master.m3u8"))).await;
        assert_eq!(master.verdict, Verdict::Unsupported);
        assert!(master.detail.contains("DRM"));
    }
}
