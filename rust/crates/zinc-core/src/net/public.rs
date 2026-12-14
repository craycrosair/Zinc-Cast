//! Hardened HTTPS client for **public** sources (IPTV playlist files on the internet).
//!
//! This is a separate client from [`super::http::LanHttpClient`] on purpose. The LAN client
//! may only talk to private IP literals; this one may only talk to the public internet. Neither
//! can be used to reach the other's address space.
//!
//! Threat model: the playlist URLs are fixed in the app, but a playlist host's DNS or a
//! compromised or hijacked host is attacker-controlled. The body is untrusted input. Without a
//! policy, a public URL could be pointed (by DNS or redirect) at the phone itself or at devices
//! on the user's LAN (SSRF), or could exhaust memory.
//!
//! Rules enforced here:
//!
//! 1. **HTTPS only**, full TLS verification through [`super::tls`] (OS trust store). Plain
//!    `http` is refused. No user-info in the URL. Port 443 or 1024–65535.
//! 2. **Public addresses only.** An IP-literal host must be a globally routable unicast
//!    address. Host names are resolved by [`PublicResolver`], which drops every non-public
//!    address (loopback, RFC 1918, link-local, CGNAT, ULA, documentation, multicast, …) and
//!    fails if none is left. The connected peer address is checked again after connecting,
//!    so DNS rebinding cannot reach the LAN.
//! 3. **Redirects.** Playlist downloads follow at most [`MAX_PLAYLIST_REDIRECTS`] redirects,
//!    each target re-validated against the policy (https only, never a downgrade), each hop
//!    resolved through [`PublicResolver`] and its peer address checked. The LAN client never
//!    follows redirects.
//!
//!    **Live-stream exception** ([`PublicPolicy::streams`], [`PublicHttpClient::for_streams`]):
//!    the HLS relay ([`crate::relay`]) also accepts plain `http` and follows up to
//!    [`MAX_STREAM_REDIRECTS`] redirects, each hop re-validated. Rule 2 applies unchanged.
//! 4. **No proxy, bounded body, deadlines.** The body is capped (the `Content-Length` is
//!    checked first, chunked bodies are cut off at the limit); a no-data timeout covers headers
//!    and each body chunk, and an overall ceiling covers the whole download; the cap counts
//!    **decoded** bytes. Only playlist downloads negotiate gzip; the stream client keeps
//!    identity encoding.
//! 5. **Cancellation.** Requests run on the engine runtime; dropping the caller's future aborts
//!    the task and closes the connection.
//! 6. **Conditional requests.** Playlist refreshes may send `If-None-Match` /
//!    `If-Modified-Since` (sanitized validators). A 304 is accepted only for such a
//!    request; otherwise it is refused like any unsupported 3xx.
//!
//! `allow_loopback` exists for tests only: it additionally accepts plain `http` to
//! `127.0.0.0/8` so test servers can be used. Production never sets it.

use crate::error::{redact_url, CoreError, Result};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;
use url::{Host, Url};

/// Connect timeout for public sources (mobile networks are slower than the LAN).
pub const PUBLIC_CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
/// Longest accepted URL.
pub const MAX_PUBLIC_URL_LEN: usize = 2048;
/// Redirects followed by the stream client ([`PublicHttpClient::for_streams`]).
pub const MAX_STREAM_REDIRECTS: usize = 5;
/// Redirects followed for one playlist download; every hop is re-validated (see [`PublicHttpClient::get_with_idle`]).
pub const MAX_PLAYLIST_REDIRECTS: usize = 5;

const USER_AGENT: &str = concat!("ZincCast/", env!("CARGO_PKG_VERSION"));

/// Destination policy for public sources.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct PublicPolicy {
    /// **Testing only.** Also accept `http://127.x.x.x`. Production never sets it.
    pub allow_loopback: bool,
    /// Also accept plain `http` (and port 80) to public hosts. Only the live-stream relay
    /// ([`PublicPolicy::streams`]) sets it: many IPTV streams are published over `http`, and the
    /// TV would fetch those same URLs over `http` itself. Rule 2 (public addresses only) is
    /// unchanged, so this does not open the LAN or the phone to the relay.
    pub allow_plain_http: bool,
}

impl PublicPolicy {
    /// Production policy for playlist files: HTTPS only.
    #[must_use]
    pub const fn strict() -> Self {
        Self {
            allow_loopback: false,
            allow_plain_http: false,
        }
    }

    /// Production policy for live-stream media (HLS playlists and segments relayed to a TV):
    /// `http` or `https`, public addresses only.
    #[must_use]
    pub const fn streams() -> Self {
        Self {
            allow_loopback: false,
            allow_plain_http: true,
        }
    }

    /// Validates a public source URL.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] for malformed, overlong, non-HTTPS, credentialed,
    /// non-public or bad-port URLs.
    pub fn validate_url(&self, raw: &str) -> Result<Url> {
        let raw = raw.trim();
        if raw.is_empty() {
            return Err(CoreError::endpoint("source URL is empty"));
        }
        if raw.len() > MAX_PUBLIC_URL_LEN {
            return Err(CoreError::endpoint(format!(
                "source URL longer than {MAX_PUBLIC_URL_LEN} characters"
            )));
        }
        let url = Url::parse(raw).map_err(|e| {
            CoreError::endpoint(format!(
                "malformed source URL {}: {e}",
                crate::error::redact_url_str(raw)
            ))
        })?;
        if !url.username().is_empty() || url.password().is_some() {
            return Err(CoreError::endpoint("credentials in URL refused"));
        }
        let loopback_literal = match url.host() {
            Some(Host::Ipv4(v4)) => v4.is_loopback(),
            _ => false,
        };
        match url.scheme() {
            "https" => {}
            "http" if self.allow_plain_http => {}
            "http" if self.allow_loopback && loopback_literal => {}
            other => {
                return Err(CoreError::endpoint(format!(
                    "scheme '{other}' refused: public sources must use https"
                )));
            }
        }
        match url.host() {
            None => return Err(CoreError::endpoint("URL has no host")),
            Some(Host::Domain("")) => {
                return Err(CoreError::endpoint("URL has no host"));
            }
            Some(Host::Domain(_)) => {}
            Some(Host::Ipv4(v4)) => self.check_ip(IpAddr::V4(v4))?,
            Some(Host::Ipv6(v6)) => self.check_ip(IpAddr::V6(v6))?,
        }
        let port = url
            .port_or_known_default()
            .ok_or_else(|| CoreError::endpoint("URL has no port"))?;
        let plain_http_port = self.allow_plain_http && url.scheme() == "http" && port == 80;
        if !(port == 443 || port >= 1024 || plain_http_port) {
            return Err(CoreError::endpoint(format!(
                "port {port} refused (allowed: 443, 1024-65535)"
            )));
        }
        Ok(url)
    }

    /// Checks that `ip` may be contacted for a public source.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] for any non-public address.
    pub fn check_ip(&self, ip: IpAddr) -> Result<()> {
        if self.allow_loopback && ip.is_loopback() {
            return Ok(());
        }
        if is_public(ip) {
            Ok(())
        } else {
            Err(CoreError::endpoint(format!(
                "address {ip} is not a public internet address"
            )))
        }
    }
}

/// Whether `ip` is a globally routable unicast address. Conservative: anything special-purpose
/// (IANA special registries) is refused.
#[must_use]
pub fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_public_v4(v4),
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                return is_public_v4(v4);
            }
            is_public_v6(v6)
        }
    }
}

fn is_public_v4(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    !(ip.is_private()
        || ip.is_loopback()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_documentation()
        || ip.is_unspecified()
        || ip.is_multicast()
        || o[0] == 0                                  // 0.0.0.0/8 "this network"
        || (o[0] == 100 && (o[1] & 0xC0) == 64)       // 100.64.0.0/10 CGNAT
        || (o[0] == 192 && o[1] == 0 && o[2] == 0)    // 192.0.0.0/24 IETF protocol assignments
        || (o[0] == 198 && (o[1] & 0xFE) == 18)       // 198.18.0.0/15 benchmarking
        || o[0] >= 240) // 240.0.0.0/4 reserved
}

fn is_public_v6(ip: Ipv6Addr) -> bool {
    let s = ip.segments();
    !(ip.is_loopback()
        || ip.is_unspecified()
        || ip.is_multicast()
        || (s[0] & 0xFE00) == 0xFC00                  // fc00::/7 unique local
        || (s[0] & 0xFFC0) == 0xFE80                  // fe80::/10 link-local
        || (s[0] & 0xFFC0) == 0xFEC0                  // fec0::/10 site-local (deprecated)
        || (s[0] == 0x2001 && s[1] == 0x0DB8)         // 2001:db8::/32 documentation
        || (s[0] == 0x0064 && s[1] == 0xFF9B)         // 64:ff9b::/96 NAT64 (embeds IPv4)
        || s[0] == 0x0100                             // 100::/64 discard
        || (s[0] == 0x2002)) // 6to4 (embeds IPv4)
}

/// DNS resolver that only returns public addresses (rule 2). Uses the system resolver
/// (`getaddrinfo` through Tokio) and filters its answer.
#[derive(Debug, Clone, Copy)]
pub struct PublicResolver {
    policy: PublicPolicy,
}

impl reqwest::dns::Resolve for PublicResolver {
    fn resolve(&self, name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        let policy = self.policy;
        let host = name.as_str().to_string();
        Box::pin(async move {
            let addrs: Vec<SocketAddr> =
                tokio::net::lookup_host((host.as_str(), 0)).await?.collect();
            let allowed: Vec<SocketAddr> = addrs
                .iter()
                .copied()
                .filter(|a| policy.check_ip(a.ip()).is_ok())
                .collect();
            if allowed.is_empty() {
                let err: Box<dyn std::error::Error + Send + Sync> = if addrs.is_empty() {
                    format!("{host} did not resolve to any address").into()
                } else {
                    format!("{host} resolves only to non-public addresses; refused").into()
                };
                return Err(err);
            }
            let iter: reqwest::dns::Addrs = Box::new(allowed.into_iter());
            Ok(iter)
        })
    }
}

/// A fully read, size-bounded public response.
#[derive(Debug, Clone)]
pub struct PublicResponse {
    pub body: Vec<u8>,
    pub content_type: Option<String>,
    /// The URL that produced the body: the request URL, or the last redirect target for the
    /// stream client. Relative URIs inside the body resolve against this.
    pub url: Url,
}

/// HTTP cache validators of a playlist response (`ETag`, `Last-Modified`). Untrusted server data: only values of
/// 1..=256 visible ASCII bytes (0x20..=0x7E) are kept or sent; anything else is dropped.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Validators {
    pub etag: Option<String>,
    pub last_modified: Option<String>,
}

impl Validators {
    /// Drops invalid values (see the type docs).
    #[must_use]
    pub fn sanitized(self) -> Self {
        Self {
            etag: self.etag.and_then(|s| sanitize_validator(&s)),
            last_modified: self.last_modified.and_then(|s| sanitize_validator(&s)),
        }
    }

    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.etag.is_none() && self.last_modified.is_none()
    }
}

/// Checks that `v` is 1..=256 visible ASCII bytes (0x20..=0x7E). Drops anything else.
pub(crate) fn sanitize_validator(v: &str) -> Option<String> {
    let bytes = v.as_bytes();
    if bytes.is_empty() || bytes.len() > 256 || v.trim().is_empty() {
        return None;
    }
    if bytes.iter().all(|&b| (0x20..=0x7E).contains(&b)) {
        Some(v.to_string())
    } else {
        None
    }
}

/// Limits of one playlist download: decoded-byte cap, no-data timeout (headers after connect and
/// each body chunk) and overall ceiling.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StreamLimits {
    pub max_bytes: u64,
    pub read_idle: Duration,
    pub ceiling: Duration,
}

/// Result of [`PublicHttpClient::get_conditional_streaming`].
#[derive(Debug, PartialEq, Eq)]
pub enum ConditionalOutcome {
    /// HTTP 304 to a request that carried validators: the caller's copy is current.
    NotModified { validators: Validators },
    /// 2xx: the body went to the sink.
    Body {
        url: Url,
        content_type: Option<String>,
        validators: Validators,
    },
}

fn extract_validators(resp: &reqwest::Response) -> Validators {
    let etag = resp
        .headers()
        .get(reqwest::header::ETAG)
        .and_then(|v| v.to_str().ok())
        .and_then(sanitize_validator);
    let last_modified = resp
        .headers()
        .get(reqwest::header::LAST_MODIFIED)
        .and_then(|v| v.to_str().ok())
        .and_then(sanitize_validator);
    Validators {
        etag,
        last_modified,
    }
}

/// HTTPS client for public sources.
#[derive(Clone)]
pub struct PublicHttpClient {
    client: reqwest::Client,
    policy: PublicPolicy,
    /// Validated per-stream request headers sent with every request (DL-06); none by default.
    extra: Option<std::sync::Arc<crate::stream_headers::StreamHeaders>>,
}

impl std::fmt::Debug for PublicHttpClient {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PublicHttpClient")
            .field("policy", &self.policy)
            .finish_non_exhaustive()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Mode {
    Playlist,
    Stream,
}

impl PublicHttpClient {
    /// Creates a client using the platform TLS verifier.
    ///
    /// # Errors
    /// [`CoreError::Internal`] if TLS or the HTTP client cannot be initialised.
    pub fn new(policy: PublicPolicy) -> Result<Self> {
        Self::with_tls(policy, super::tls::client_config()?)
    }

    /// Client for live-stream media (the HLS relay). Unlike playlist downloads, streaming CDNs
    /// routinely redirect (to an edge or a tokenised URL), so up to
    /// [`MAX_STREAM_REDIRECTS`] redirects are followed. Every hop is re-validated against
    /// `policy`, host names on every hop go through [`PublicResolver`], and the final peer
    /// address is checked again, so a redirect can't reach the LAN or the phone.
    ///
    /// # Errors
    /// [`CoreError::Internal`] if TLS or the HTTP client cannot be initialised.
    pub fn for_streams(policy: PublicPolicy) -> Result<Self> {
        Self::build(policy, super::tls::client_config()?, Mode::Stream)
    }

    /// Same client with a given TLS configuration. Production always passes
    /// [`super::tls::client_config`]; tests pass the same platform verifier with a test root.
    pub(crate) fn with_tls(policy: PublicPolicy, tls: rustls::ClientConfig) -> Result<Self> {
        Self::build(policy, tls, Mode::Playlist)
    }

    fn build(policy: PublicPolicy, tls: rustls::ClientConfig, mode: Mode) -> Result<Self> {
        let mut builder = reqwest::Client::builder()
            .no_proxy()
            .connect_timeout(PUBLIC_CONNECT_TIMEOUT)
            .pool_idle_timeout(Duration::from_secs(30))
            .http1_only()
            .user_agent(USER_AGENT)
            .dns_resolver(Arc::new(PublicResolver { policy }))
            .tls_backend_preconfigured(tls);

        builder = match mode {
            Mode::Stream => {
                let redirect = reqwest::redirect::Policy::custom(move |attempt| {
                    if attempt.previous().len() >= MAX_STREAM_REDIRECTS {
                        attempt.error("too many redirects")
                    } else if policy.validate_url(attempt.url().as_str()).is_err() {
                        attempt.error("redirect target refused by the public-source policy")
                    } else {
                        attempt.follow()
                    }
                });
                // No automatic Referer on redirects: reqwest would overwrite a playlist's
                // Referer with the previous (possibly tokenised) URL on every hop (review S-M1).
                builder.redirect(redirect).referer(false).no_gzip()
            }
            Mode::Playlist => builder
                .redirect(reqwest::redirect::Policy::none())
                .gzip(true),
        };

        let client = builder
            .build()
            .map_err(|e| CoreError::internal(format!("HTTP client setup failed: {e}")))?;
        Ok(Self {
            client,
            policy,
            extra: None,
        })
    }

    /// A copy that sends `headers` (validated `User-Agent` / `Referer` / `Origin`) with every
    /// request, redirects and probes included (DL-06). Header names are fixed constants.
    #[must_use]
    pub fn with_request_headers(&self, headers: &crate::stream_headers::StreamHeaders) -> Self {
        let mut c = self.clone();
        c.extra = (!headers.is_empty()).then(|| std::sync::Arc::new(headers.clone()));
        c
    }

    /// A GET for `url` with the per-stream headers applied; request headers set by the client
    /// itself (e.g. its default `User-Agent`) are replaced by them.
    fn get_request(&self, url: Url) -> reqwest::RequestBuilder {
        let mut req = self.client.get(url);
        if let Some(h) = &self.extra {
            for (name, value) in h.pairs() {
                req = req.header(name, value);
            }
        }
        req
    }

    #[must_use]
    pub fn policy(&self) -> PublicPolicy {
        self.policy
    }

    /// GET `url` with a body limit and one total `deadline` (headers and body), as the HLS relay
    /// uses it. Same checks as [`PublicHttpClient::get_with_idle`], with `deadline` as both the
    /// no-data timeout and the ceiling.
    ///
    /// # Errors
    /// As [`PublicHttpClient::get_with_idle`].
    pub async fn get(&self, url: &Url, limit: u64, deadline: Duration) -> Result<PublicResponse> {
        self.get_with_idle(url, limit, deadline, deadline).await
    }

    /// GET `url` (already validated with [`PublicPolicy::validate_url`]) with a body limit,
    /// a no-data timeout (`read_idle`: headers after connect, and between body chunks) and an
    /// overall `ceiling`. Redirects returned to this code are followed per [`next_hop`]: every
    /// hop's target is re-validated, its host resolved through [`PublicResolver`], and its peer
    /// address checked.
    ///
    /// # Errors
    /// * [`CoreError::InvalidEndpoint`]: URL or peer refused by policy, redirect refused, TLS failure.
    /// * [`CoreError::SourceUnavailable`]: DNS/connect failure, non-2xx status, body cut off.
    /// * [`CoreError::ResponseTooLarge`]: decoded body over `limit`.
    /// * [`CoreError::Timeout`]: idle or ceiling deadline passed.
    pub async fn get_with_idle(
        &self,
        url: &Url,
        limit: u64,
        read_idle: Duration,
        ceiling: Duration,
    ) -> Result<PublicResponse> {
        // Re-validate: callers must not be able to bypass the policy by skipping validation.
        let start = self.policy.validate_url(url.as_str())?;
        let fut = async {
            let (mut resp, current) = self.send_following(&start, read_idle, None).await?;

            let status = resp.status();
            if !status.is_success() {
                return Err(CoreError::SourceUnavailable {
                    detail: format!("{} answered HTTP {}", redact_url(&current), status.as_u16()),
                    http_status: Some(status.as_u16()),
                });
            }
            let content_type = resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .map(str::to_string);
            // The URL that produced the body. For the stream client reqwest follows redirects
            // itself, so this differs from `current`; relative URIs in the body resolve against it.
            let final_url = resp.url().clone();
            let body = super::http::read_bounded_idle(
                &mut resp,
                limit,
                Some(read_idle),
                |e| CoreError::SourceUnavailable {
                    detail: format!("download from {} interrupted: {e}", redact_url(&current)),
                    http_status: None,
                },
                |d| CoreError::Timeout {
                    operation: format!(
                        "download from {} (no data for {} s)",
                        redact_url(&current),
                        d.as_secs()
                    ),
                    after: d,
                },
            )
            .await?;
            Ok(PublicResponse {
                body,
                content_type,
                url: final_url,
            })
        };
        match tokio::time::timeout(ceiling, fut).await {
            Ok(r) => r,
            Err(_) => Err(CoreError::Timeout {
                operation: format!(
                    "download from {} (longer than {} s in total)",
                    redact_url(&start),
                    ceiling.as_secs()
                ),
                after: ceiling,
            }),
        }
    }

    /// Conditional, streaming GET for playlists. Same protections as [`PublicHttpClient::get_with_idle`]. `on_start`
    /// gets the identity `Content-Length` (None when unknown or when the body is decompressed) once the 2xx headers
    /// arrived; `sink` gets each decoded chunk (after the cap check). A 304 (only possible when `validators` were given)
    /// returns `NotModified` without a body; its `ETag`/`Last-Modified` (sanitized) replace the sent ones when present.
    pub async fn get_conditional_streaming(
        &self,
        url: &Url,
        limits: StreamLimits,
        validators: Option<&Validators>,
        on_start: impl FnOnce(Option<u64>) + Send,
        sink: impl FnMut(&[u8]) -> Result<()> + Send,
    ) -> Result<ConditionalOutcome> {
        let StreamLimits {
            max_bytes: limit,
            read_idle,
            ceiling,
        } = limits;
        // Re-validate: callers must not be able to bypass the policy by skipping validation.
        let start = self.policy.validate_url(url.as_str())?;
        let fut = async {
            let (mut resp, current) = self.send_following(&start, read_idle, validators).await?;

            let status = resp.status();
            if status == reqwest::StatusCode::NOT_MODIFIED {
                let resp_validators = extract_validators(&resp);
                let sent = validators.cloned().unwrap_or_default().sanitized();
                let final_validators = Validators {
                    etag: resp_validators.etag.or(sent.etag),
                    last_modified: resp_validators.last_modified.or(sent.last_modified),
                };
                return Ok(ConditionalOutcome::NotModified {
                    validators: final_validators,
                });
            }

            if !status.is_success() {
                return Err(CoreError::SourceUnavailable {
                    detail: format!("{} answered HTTP {}", redact_url(&current), status.as_u16()),
                    http_status: Some(status.as_u16()),
                });
            }

            let content_type = resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .map(str::to_string);
            let final_url = resp.url().clone();
            let resp_validators = extract_validators(&resp);

            on_start(resp.content_length());

            super::http::read_bounded_each(
                &mut resp,
                limit,
                Some(read_idle),
                |e| CoreError::SourceUnavailable {
                    detail: format!("download from {} interrupted: {e}", redact_url(&current)),
                    http_status: None,
                },
                |d| CoreError::Timeout {
                    operation: format!(
                        "download from {} (no data for {} s)",
                        redact_url(&current),
                        d.as_secs()
                    ),
                    after: d,
                },
                sink,
            )
            .await?;

            Ok(ConditionalOutcome::Body {
                url: final_url,
                content_type,
                validators: resp_validators,
            })
        };
        match tokio::time::timeout(ceiling, fut).await {
            Ok(r) => r,
            Err(_) => Err(CoreError::Timeout {
                operation: format!(
                    "download from {} (longer than {} s in total)",
                    redact_url(&start),
                    ceiling.as_secs()
                ),
                after: ceiling,
            }),
        }
    }

    /// Sends GET to `start` following playlist redirects (see module rules), with `conditional` validators as
    /// `If-None-Match` / `If-Modified-Since`. Returns the first non-redirect response (peer already checked) and its URL.
    /// A 304 is returned as such ONLY when `conditional` is Some and non-empty; otherwise 304 is refused exactly as today
    /// (through `next_hop`).
    async fn send_following(
        &self,
        start: &Url,
        read_idle: Duration,
        conditional: Option<&Validators>,
    ) -> Result<(reqwest::Response, Url)> {
        let mut current = start.clone();
        let mut followed = 0;
        loop {
            let send_timeout = PUBLIC_CONNECT_TIMEOUT + read_idle;
            let mut req = self.get_request(current.clone()).header(
                "Accept",
                "audio/x-mpegurl, application/vnd.apple.mpegurl, text/plain;q=0.9, */*;q=0.5",
            );
            let mut validators_sent = false;
            if let Some(v) = conditional {
                if let Some(etag) = v.etag.as_deref().and_then(sanitize_validator) {
                    if let Ok(hv) = reqwest::header::HeaderValue::from_str(&etag) {
                        req = req.header(reqwest::header::IF_NONE_MATCH, hv);
                        validators_sent = true;
                    }
                }
                if let Some(lm) = v.last_modified.as_deref().and_then(sanitize_validator) {
                    if let Ok(hv) = reqwest::header::HeaderValue::from_str(&lm) {
                        req = req.header(reqwest::header::IF_MODIFIED_SINCE, hv);
                        validators_sent = true;
                    }
                }
            }
            let send_fut = req.send();
            let resp = match tokio::time::timeout(send_timeout, send_fut).await {
                Ok(Ok(r)) => r,
                Ok(Err(e)) => return Err(map_send_error(&e, &current)),
                Err(_) => {
                    return Err(CoreError::Timeout {
                        operation: format!("waiting for {}", redact_url(&current)),
                        after: send_timeout,
                    });
                }
            };
            match resp.remote_addr() {
                Some(peer) => self.policy.check_ip(peer.ip())?,
                None => return Err(CoreError::endpoint("response peer address unknown")),
            }
            let status = resp.status();
            if status == reqwest::StatusCode::NOT_MODIFIED && validators_sent {
                return Ok((resp, current));
            }
            if status.is_redirection() {
                let loc = resp
                    .headers()
                    .get(reqwest::header::LOCATION)
                    .and_then(|v| v.to_str().ok());
                let next = next_hop(&self.policy, &current, status.as_u16(), loc, followed)?;
                drop(resp);
                current = next;
                followed += 1;
                continue;
            }
            return Ok((resp, current));
        }
    }

    /// Opens a GET of `url` for streaming, optionally for one byte `range` (`bytes=a-b`), and
    /// returns the response once its headers arrived (2xx only; peer checked). The caller reads
    /// the body with [`StreamingResponse::chunk`]. `deadline` covers connect and headers.
    ///
    /// # Errors
    /// As [`PublicHttpClient::get`].
    pub async fn open(
        &self,
        url: &Url,
        range: Option<&str>,
        deadline: Duration,
    ) -> Result<StreamingResponse> {
        let url = self.policy.validate_url(url.as_str())?;
        let fut = async {
            let mut req = self.get_request(url.clone()).header("Accept", "*/*");
            if let Some(r) = range {
                req = req.header(reqwest::header::RANGE, r);
            }
            let resp = req.send().await.map_err(|e| map_send_error(&e, &url))?;
            match resp.remote_addr() {
                Some(peer) => self.policy.check_ip(peer.ip())?,
                None => return Err(CoreError::endpoint("response peer address unknown")),
            }
            let status = resp.status();
            if !status.is_success() {
                return Err(CoreError::SourceUnavailable {
                    detail: format!("{} answered HTTP {}", redact_url(&url), status.as_u16()),
                    http_status: Some(status.as_u16()),
                });
            }
            let header = |name: reqwest::header::HeaderName| {
                resp.headers()
                    .get(name)
                    .and_then(|v| v.to_str().ok())
                    .map(str::to_string)
            };
            Ok(StreamingResponse {
                status: status.as_u16(),
                content_type: header(reqwest::header::CONTENT_TYPE),
                content_length: resp.content_length(),
                content_range: header(reqwest::header::CONTENT_RANGE),
                accept_ranges: header(reqwest::header::ACCEPT_RANGES),
                url: resp.url().clone(),
                resp,
            })
        };
        match tokio::time::timeout(deadline, fut).await {
            Ok(r) => r,
            Err(_) => Err(CoreError::Timeout {
                operation: format!("download from {}", redact_url(&url)),
                after: deadline,
            }),
        }
    }
}

/// A public response whose body is read incrementally (the media proxy).
#[derive(Debug)]
pub struct StreamingResponse {
    pub status: u16,
    pub content_type: Option<String>,
    pub content_length: Option<u64>,
    pub content_range: Option<String>,
    pub accept_ranges: Option<String>,
    /// Final URL after redirects.
    pub url: Url,
    resp: reqwest::Response,
}

impl StreamingResponse {
    /// Next body chunk; `None` at the end.
    ///
    /// # Errors
    /// [`CoreError::SourceUnavailable`] if the transfer breaks.
    pub async fn chunk(&mut self) -> Result<Option<Vec<u8>>> {
        self.resp
            .chunk()
            .await
            .map(|c| c.map(|b| b.to_vec()))
            .map_err(|e| CoreError::SourceUnavailable {
                detail: format!("transfer interrupted: {e}"),
                http_status: None,
            })
    }

    /// Total resource size from `Content-Range: bytes a-b/total` (206) or the length (200).
    #[must_use]
    pub fn total_size(&self) -> Option<u64> {
        if self.status == 206 {
            self.content_range
                .as_deref()
                .and_then(|r| r.rsplit_once('/'))
                .and_then(|(_, t)| t.trim().parse().ok())
        } else {
            self.content_length
        }
    }

    /// Whether the origin honours byte ranges.
    #[must_use]
    pub fn ranges_supported(&self) -> bool {
        self.status == 206
            || self
                .accept_ranges
                .as_deref()
                .is_some_and(|a| a.eq_ignore_ascii_case("bytes"))
    }
}

fn map_send_error(e: &reqwest::Error, url: &Url) -> CoreError {
    let target = redact_url(url);
    if super::http::is_tls_error(e) {
        return CoreError::endpoint(format!(
            "TLS verification failed for {target}: {}",
            super::http::root_cause(e)
        ));
    }
    if e.is_timeout() {
        return CoreError::Timeout {
            operation: format!("connect to {target}"),
            after: PUBLIC_CONNECT_TIMEOUT,
        };
    }
    let cause = super::http::root_cause(e);
    if cause.contains("non-public addresses") {
        return CoreError::endpoint(format!("{target}: {cause}"));
    }
    CoreError::SourceUnavailable {
        detail: format!("{target}: {cause}"),
        http_status: None,
    }
}

/// Decides the next hop of a playlist redirect. `followed` = redirects already followed.
/// Refuses: statuses other than 301/302/303/307/308, a missing/empty/malformed `Location`, more than
/// [`MAX_PLAYLIST_REDIRECTS`], an https → http downgrade (always, whatever the policy), and any target
/// the policy refuses ([`PublicPolicy::validate_url`]: scheme, credentials, port, non-public IP literal).
pub(crate) fn next_hop(
    policy: &PublicPolicy,
    current: &Url,
    status: u16,
    location: Option<&str>,
    followed: usize,
) -> Result<Url> {
    if !matches!(status, 301 | 302 | 303 | 307 | 308) {
        return Err(CoreError::endpoint(format!(
            "redirect ({status}) from {} refused: unsupported redirect status",
            redact_url(current)
        )));
    }
    if followed >= MAX_PLAYLIST_REDIRECTS {
        return Err(CoreError::endpoint(format!(
            "too many redirects ({followed}) from {}",
            redact_url(current)
        )));
    }
    let loc = location
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            CoreError::endpoint(format!(
                "missing or empty Location header from {}",
                redact_url(current)
            ))
        })?;
    let next = current.join(loc).map_err(|e| {
        CoreError::endpoint(format!(
            "malformed Location in redirect from {}: {e}",
            redact_url(current)
        ))
    })?;
    if current.scheme() == "https" && next.scheme() != "https" {
        return Err(CoreError::endpoint(format!(
            "redirect downgrade from https to {} from {} refused",
            next.scheme(),
            redact_url(current)
        )));
    }
    policy.validate_url(next.as_str())
}

#[cfg(test)]
mod tests {

    #[test]
    fn per_stream_headers_are_sent_with_every_request() {
        let client = PublicHttpClient::for_streams(PublicPolicy::streams()).unwrap();
        let url = Url::parse("https://cdn.example/live.m3u8").unwrap();
        let plain = client.get_request(url.clone()).build().unwrap();
        assert!(plain.headers().get("Referer").is_none());
        let h = crate::stream_headers::StreamHeaders::validated(
            Some("Agent/1"),
            Some("https://site.example/p"),
            Some("https://site.example"),
        )
        .unwrap();
        let headered = client.with_request_headers(&h);
        let req = headered.get_request(url.clone()).build().unwrap();
        assert_eq!(req.headers().get("User-Agent").unwrap(), "Agent/1");
        assert_eq!(
            req.headers().get("Referer").unwrap(),
            "https://site.example/p"
        );
        assert_eq!(req.headers().get("Origin").unwrap(), "https://site.example");
        assert_eq!(req.headers().get_all("User-Agent").iter().count(), 1);
        // The original client is unchanged; empty headers add nothing.
        assert!(client
            .get_request(url.clone())
            .build()
            .unwrap()
            .headers()
            .get("Origin")
            .is_none());
        let none = client.with_request_headers(&crate::stream_headers::StreamHeaders::default());
        assert!(none
            .get_request(url)
            .build()
            .unwrap()
            .headers()
            .get("Origin")
            .is_none());
    }

    use super::*;

    const STRICT: PublicPolicy = PublicPolicy::strict();

    #[test]
    fn accepts_the_shipped_playlist_urls() {
        for u in [
            "https://iptv-org.github.io/iptv/languages/mal.m3u",
            "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plex_all.m3u",
        ] {
            assert!(STRICT.validate_url(u).is_ok(), "{u}");
        }
    }

    #[test]
    fn rejects_unsafe_urls() {
        for bad in [
            "",
            "not a url",
            "http://iptv-org.github.io/x.m3u", // cleartext
            "ftp://example.com/x.m3u",
            "file:///etc/passwd",
            "https://user:pw@example.com/x.m3u",
            "https://127.0.0.1/x.m3u",
            "https://192.168.1.10/x.m3u",
            "https://10.0.0.1/x.m3u",
            "https://169.254.169.254/latest/meta-data",
            "https://100.64.0.1/x",
            "https://[::1]/x",
            "https://[fd00::1]/x",
            "https://[fe80::1]/x",
            "https://[::ffff:192.168.1.1]/x",
            "https://example.com:22/x",
            "http://127.0.0.1:8080/x", // loopback http only in tests
        ] {
            assert!(
                matches!(
                    STRICT.validate_url(bad),
                    Err(CoreError::InvalidEndpoint { .. })
                ),
                "{bad:?} should be refused"
            );
        }
        let long = format!("https://example.com/{}", "a".repeat(MAX_PUBLIC_URL_LEN));
        assert!(STRICT.validate_url(&long).is_err());
    }

    #[test]
    fn loopback_http_only_when_allowed_for_tests() {
        let t = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        assert!(t.validate_url("http://127.0.0.1:8080/x.m3u").is_ok());
        assert!(t.validate_url("http://192.168.1.2:8080/x.m3u").is_err());
        assert!(t.validate_url("http://example.com/x.m3u").is_err());
    }

    #[test]
    fn stream_policy_allows_public_http_but_never_the_lan() {
        let s = PublicPolicy::streams();
        assert!(s.validate_url("http://example.com/live/a.m3u8").is_ok());
        assert!(s.validate_url("http://example.com:8080/a.m3u8").is_ok());
        assert!(s.validate_url("https://example.com/a.m3u8").is_ok());
        assert!(s.validate_url("http://example.com:22/a.m3u8").is_err());
        assert!(s.validate_url("http://192.168.1.2/a.m3u8").is_err());
        assert!(s.validate_url("http://127.0.0.1:8080/a.m3u8").is_err());
        assert!(s.validate_url("http://[::1]:8080/a.m3u8").is_err());
        assert!(s.validate_url("http://169.254.169.254/latest").is_err());
        assert!(s.validate_url("ftp://example.com/a.m3u8").is_err());
        assert!(s.validate_url("http://u:p@example.com/a.m3u8").is_err());
        // The playlist policy is unchanged.
        assert!(STRICT.validate_url("http://example.com/x.m3u").is_err());
    }

    #[test]
    fn public_address_classification() {
        for ok in ["8.8.8.8", "185.199.108.153", "2606:50c0:8000::153"] {
            assert!(is_public(ok.parse().unwrap()), "{ok}");
        }
        for bad in [
            "127.0.0.1",
            "10.1.2.3",
            "172.16.0.1",
            "192.168.0.1",
            "169.254.1.1",
            "100.100.0.1",
            "0.1.2.3",
            "192.0.0.8",
            "198.18.0.1",
            "203.0.113.5",
            "224.0.0.1",
            "255.255.255.255",
            "240.0.0.1",
            "::1",
            "::",
            "fc00::1",
            "fe80::1",
            "2001:db8::1",
            "::ffff:10.0.0.1",
            "64:ff9b::a00:1",
            "2002:c0a8:101::1",
        ] {
            assert!(!is_public(bad.parse().unwrap()), "{bad}");
        }
    }

    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    const GZ: &[u8] = include_bytes!("../../tests/fixtures/small.m3u.gz");
    const BOMB: &[u8] = include_bytes!("../../tests/fixtures/bomb-32mib.gz");

    #[test]
    fn next_hop_follows_permitted_statuses_and_relative_locations() {
        let cur = Url::parse("https://example.com/a/x.m3u").unwrap();
        for st in [301, 302, 303, 307, 308] {
            let next = next_hop(&STRICT, &cur, st, Some("/b.m3u"), 0).unwrap();
            assert_eq!(next.as_str(), "https://example.com/b.m3u");
        }
        let next_abs =
            next_hop(&STRICT, &cur, 302, Some("https://cdn.example.net/y.m3u"), 0).unwrap();
        assert_eq!(next_abs.as_str(), "https://cdn.example.net/y.m3u");
    }

    #[test]
    fn next_hop_refuses_other_3xx() {
        let cur = Url::parse("https://example.com/a/x.m3u").unwrap();
        for st in [300, 304, 305, 306] {
            assert!(
                next_hop(&STRICT, &cur, st, Some("/b.m3u"), 0).is_err(),
                "status {st} should be refused"
            );
        }
    }

    #[test]
    fn next_hop_refuses_missing_or_malformed_location() {
        let cur = Url::parse("https://example.com/a/x.m3u").unwrap();
        for loc in [None, Some(""), Some("   "), Some("https://[::1")] {
            assert!(
                next_hop(&STRICT, &cur, 302, loc, 0).is_err(),
                "location {loc:?} should be refused"
            );
        }
    }

    #[test]
    fn next_hop_limits_redirect_count() {
        let cur = Url::parse("https://example.com/a/x.m3u").unwrap();
        assert!(next_hop(&STRICT, &cur, 302, Some("/b.m3u"), 4).is_ok());
        assert!(next_hop(&STRICT, &cur, 302, Some("/b.m3u"), 5).is_err());
    }

    #[test]
    fn next_hop_refuses_downgrade_even_when_policy_allows_http() {
        let cur = Url::parse("https://example.com/a").unwrap();
        let stream_policy = PublicPolicy::streams();
        assert!(
            next_hop(&stream_policy, &cur, 302, Some("http://example.com/b"), 0).is_err(),
            "downgrade should be refused under stream policy"
        );
        assert!(
            next_hop(&STRICT, &cur, 302, Some("http://example.com/b"), 0).is_err(),
            "downgrade should be refused under strict policy"
        );
    }

    #[test]
    fn next_hop_refuses_restricted_targets() {
        let cur = Url::parse("https://example.com/a").unwrap();
        for target in [
            "https://127.0.0.1/x",
            "https://10.0.0.1/x",
            "https://192.168.1.10/x",
            "https://169.254.169.254/latest/meta-data",
            "https://100.64.0.1/x",
            "https://[::1]/x",
            "https://[fd00::1]/x",
            "https://[fe80::1]/x",
            "https://[::ffff:192.168.1.1]/x",
            "https://user:pw@example.com/x",
            "https://example.com:22/x",
            "ftp://example.com/x",
            "file:///etc/passwd",
        ] {
            assert!(
                next_hop(&STRICT, &cur, 302, Some(target), 0).is_err(),
                "restricted target {target:?} should be refused"
            );
        }
    }

    #[tokio::test]
    async fn stream_client_keeps_identity_encoding_and_ranges() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let _ = tx.send(head);
                let n = GZ.len();
                let resp = format!(
                    "HTTP/1.1 206 Partial Content\r\nContent-Encoding: gzip\r\nContent-Range: bytes 0-{}/{}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    n.saturating_sub(1),
                    n,
                    n
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.write_all(GZ).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::streams()
        };
        let client = PublicHttpClient::for_streams(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/media.mp4")).unwrap();
        let mut resp = client
            .open(&url, Some("bytes=0-"), Duration::from_secs(5))
            .await
            .unwrap();

        let mut body = Vec::new();
        while let Some(chunk) = resp.chunk().await.unwrap() {
            body.extend_from_slice(&chunk);
        }

        assert_eq!(body, GZ);
        assert_eq!(resp.status, 206);
        assert_eq!(resp.content_length, Some(u64::try_from(GZ.len()).unwrap()));

        let head = rx.await.unwrap().to_ascii_lowercase();
        assert!(head.contains("range: bytes=0-"));
        assert!(
            !head.contains("accept-encoding"),
            "stream client must not send accept-encoding: {head}"
        );
    }

    /// Headers survive redirects unchanged: the playlist's Referer reaches the redirect target,
    /// and without one no Referer (the tokenised previous URL) is invented (review S-M1).
    #[tokio::test]
    async fn stream_redirects_keep_the_playlist_referer_and_add_none() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let seen = Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
        let log = seen.clone();
        tokio::spawn(async move {
            while let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let resp = if head.starts_with("GET /live/index.m3u8") {
                    "HTTP/1.1 302 Found\r\nLocation: /edge/7/index.m3u8\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                } else {
                    log.lock().unwrap().push(head.to_ascii_lowercase());
                    "HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\n#EXTM3U\n"
                };
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });
        let base = PublicHttpClient::for_streams(PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::streams()
        })
        .unwrap();
        let url = Url::parse(&format!("http://{addr}/live/index.m3u8?token=SECRET")).unwrap();

        let h = crate::stream_headers::StreamHeaders::validated(
            None,
            Some("https://site.example/watch"),
            None,
        )
        .unwrap();
        base.with_request_headers(&h)
            .get(&url, 4096, Duration::from_secs(5))
            .await
            .unwrap();
        base.get(&url, 4096, Duration::from_secs(5)).await.unwrap();

        let heads = seen.lock().unwrap().clone();
        assert_eq!(heads.len(), 2, "{heads:?}");
        assert!(
            heads[0].contains("\r\nreferer: https://site.example/watch\r\n"),
            "{}",
            heads[0]
        );
        assert!(!heads[0].contains("secret"), "{}", heads[0]);
        assert!(!heads[1].contains("\r\nreferer:"), "{}", heads[1]);
    }

    /// The HLS relay resolves relative segment URIs against `PublicResponse::url`, so for the
    /// stream client (reqwest follows its redirects) it must be the post-redirect URL.
    #[tokio::test]
    async fn stream_client_reports_the_post_redirect_url() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let resp = if head.starts_with("GET /live/index.m3u8 ") {
                    "HTTP/1.1 302 Found\r\nLocation: /edge/7/index.m3u8\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string()
                } else {
                    "HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\n#EXTM3U\n"
                        .to_string()
                };
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });
        let client = PublicHttpClient::for_streams(PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::streams()
        })
        .unwrap();
        let url = Url::parse(&format!("http://{addr}/live/index.m3u8")).unwrap();
        let r = client
            .get(&url, 4096, Duration::from_secs(5))
            .await
            .unwrap();
        assert_eq!(r.url.path(), "/edge/7/index.m3u8");
        assert_eq!(r.url.join("seg1.ts").unwrap().path(), "/edge/7/seg1.ts");
    }

    #[tokio::test]
    async fn playlist_client_negotiates_gzip() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let _ = tx.send(head);
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: audio/x-mpegurl\r\nContent-Encoding: gzip\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    GZ.len()
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.write_all(GZ).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let resp = client
            .get_with_idle(
                &url,
                1 << 20,
                Duration::from_secs(5),
                Duration::from_secs(10),
            )
            .await
            .unwrap();

        let head = rx.await.unwrap().to_ascii_lowercase();
        assert!(
            head.contains("accept-encoding") && head.contains("gzip"),
            "playlist client must negotiate gzip: {head}"
        );
        assert!(
            resp.body.starts_with(b"#EXTM3U"),
            "body must be decoded M3U"
        );
    }

    #[test]
    fn validators_are_sanitized() {
        assert_eq!(
            sanitize_validator("   "),
            None,
            "whitespace-only validators are dropped"
        );
        assert_eq!(sanitize_validator(""), None);
        assert_eq!(sanitize_validator("foo\r\nbar"), None);
        assert_eq!(sanitize_validator("foo\n"), None);
        assert_eq!(sanitize_validator("foo\r"), None);
        assert_eq!(sanitize_validator("\x00abc"), None);
        assert_eq!(sanitize_validator("\x1fabc"), None);
        assert_eq!(sanitize_validator("\x7fabc"), None);
        assert_eq!(sanitize_validator("é"), None);
        assert_eq!(sanitize_validator(&"a".repeat(257)), None);

        let max_len = "a".repeat(256);
        assert_eq!(sanitize_validator(&max_len), Some(max_len));
        assert_eq!(
            sanitize_validator("W/\"abc\""),
            Some("W/\"abc\"".to_string())
        );
        assert_eq!(
            sanitize_validator("Wed, 21 Oct 2015 07:28:00 GMT"),
            Some("Wed, 21 Oct 2015 07:28:00 GMT".to_string())
        );

        let empty = Validators::default();
        assert!(empty.is_empty());
        assert!(empty.sanitized().is_empty());

        let invalid = Validators {
            etag: Some("x\r\n".to_string()),
            last_modified: Some(String::new()),
        };
        assert!(!invalid.is_empty());
        let cleaned = invalid.sanitized();
        assert!(cleaned.is_empty());
        assert_eq!(cleaned.etag, None);
        assert_eq!(cleaned.last_modified, None);

        let valid = Validators {
            etag: Some("W/\"abc\"".to_string()),
            last_modified: Some("Wed, 21 Oct 2015 07:28:00 GMT".to_string()),
        };
        assert!(!valid.is_empty());
        assert_eq!(valid.clone().sanitized(), valid);
    }

    #[tokio::test]
    async fn conditional_request_sends_validators_and_accepts_304() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let _ = tx.send(head);
                let resp = "HTTP/1.1 304 Not Modified\r\nETag: \"v2\"\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let sent_lm = "Wed, 21 Oct 2015 07:28:00 GMT".to_string();
        let validators = Validators {
            etag: Some("\"v1\"".to_string()),
            last_modified: Some(sent_lm.clone()),
        };
        let mut on_start_called = false;
        let mut sink_called = false;
        let outcome = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 1024,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                Some(&validators),
                |_| on_start_called = true,
                |_| {
                    sink_called = true;
                    Ok(())
                },
            )
            .await
            .unwrap();

        match outcome {
            ConditionalOutcome::NotModified { validators: v } => {
                assert_eq!(v.etag.as_deref(), Some("\"v2\""));
                assert_eq!(v.last_modified.as_deref(), Some(sent_lm.as_str()));
            }
            other => panic!("expected NotModified, got {other:?}"),
        }
        assert!(!on_start_called, "on_start must not be called on 304");
        assert!(!sink_called, "sink must not be called on 304");

        let head = rx.await.unwrap().to_ascii_lowercase();
        assert!(
            head.contains("if-none-match: \"v1\""),
            "request should carry if-none-match: {head}"
        );
        assert!(
            head.contains("if-modified-since: wed, 21 oct 2015 07:28:00 gmt"),
            "request should carry if-modified-since: {head}"
        );
    }

    #[tokio::test]
    async fn unconditional_request_still_refuses_304() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf).await;
                let resp = "HTTP/1.1 304 Not Modified\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let res = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 1024,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                None,
                |_| {},
                |_| Ok(()),
            )
            .await;

        assert!(
            matches!(res, Err(CoreError::InvalidEndpoint { .. })),
            "unconditional 304 must return InvalidEndpoint, got {res:?}"
        );
    }

    #[tokio::test]
    async fn empty_validators_do_not_enable_304() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let _ = tx.send(head);
                let resp = "HTTP/1.1 304 Not Modified\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let empty = Validators::default();
        let res = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 1024,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                Some(&empty),
                |_| {},
                |_| Ok(()),
            )
            .await;

        assert!(
            matches!(res, Err(CoreError::InvalidEndpoint { .. })),
            "empty validators + 304 must return InvalidEndpoint, got {res:?}"
        );
        let head = rx.await.unwrap().to_ascii_lowercase();
        assert!(
            !head.contains("if-none-match"),
            "no if-none-match should be sent: {head}"
        );
        assert!(
            !head.contains("if-modified-since"),
            "no if-modified-since should be sent: {head}"
        );
    }

    #[tokio::test]
    async fn invalid_validators_are_never_sent() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let head = String::from_utf8_lossy(&buf).to_string();
                let _ = tx.send(head);
                let resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let bad = Validators {
            etag: Some("x\r\nX-Evil: 1".to_string()),
            last_modified: None,
        };
        let outcome = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 1024,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                Some(&bad),
                |_| {},
                |_| Ok(()),
            )
            .await
            .unwrap();

        assert!(matches!(outcome, ConditionalOutcome::Body { .. }));
        let head = rx.await.unwrap().to_ascii_lowercase();
        assert!(
            !head.contains("if-none-match"),
            "invalid etag must not produce if-none-match: {head}"
        );
        assert!(
            !head.contains("x-evil"),
            "header injection must be prevented: {head}"
        );
    }

    #[tokio::test]
    async fn streaming_body_reaches_sink_with_validators_and_length() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let body_bytes = vec![b'x'; 10_000];
        let body_to_send = body_bytes.clone();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nETag: \"tag-1\"\r\nLast-Modified: Wed, 21 Oct 2015 07:28:00 GMT\r\nConnection: close\r\n\r\n",
                    body_to_send.len()
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.write_all(&body_to_send).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let mut length_seen = None;
        let mut collected = Vec::new();
        let outcome = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 20_000,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                None,
                |len| length_seen = len,
                |chunk| {
                    collected.extend_from_slice(chunk);
                    Ok(())
                },
            )
            .await
            .unwrap();

        assert_eq!(length_seen, Some(10_000));
        assert_eq!(collected, body_bytes);
        match outcome {
            ConditionalOutcome::Body {
                url: out_url,
                content_type,
                validators,
            } => {
                assert_eq!(out_url, url);
                assert_eq!(content_type.as_deref(), Some("text/plain"));
                assert_eq!(validators.etag.as_deref(), Some("\"tag-1\""));
                assert_eq!(
                    validators.last_modified.as_deref(),
                    Some("Wed, 21 Oct 2015 07:28:00 GMT")
                );
            }
            other => panic!("expected Body outcome, got {other:?}"),
        }
    }

    #[tokio::test]
    async fn streaming_gzip_body_reports_no_length_and_is_capped() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = Vec::new();
                let mut tmp = [0u8; 1024];
                loop {
                    let n = stream.read(&mut tmp).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                        break;
                    }
                }
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    BOMB.len()
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.write_all(BOMB).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/bomb.gz")).unwrap();
        let limit = 1024 * 1024; // 1 MiB
        let mut on_start_val = Some(12345);
        let mut sink_total = 0usize;
        let res = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: limit,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                None,
                |len| on_start_val = len,
                |chunk| {
                    sink_total = sink_total.saturating_add(chunk.len());
                    Ok(())
                },
            )
            .await;

        assert!(
            matches!(res, Err(CoreError::ResponseTooLarge { limit_bytes }) if limit_bytes == limit),
            "expected ResponseTooLarge, got {res:?}"
        );
        assert_eq!(
            on_start_val, None,
            "decompressed gzip must report None for Content-Length"
        );
        let limit_usize = usize::try_from(limit).unwrap_or(usize::MAX);
        assert!(
            sink_total <= limit_usize,
            "sink total ({sink_total}) must not exceed limit ({limit})"
        );
    }

    #[tokio::test]
    async fn streaming_sink_error_stops_reading() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let data = vec![b'y'; 10_000];
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf).await;
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    data.len()
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.write_all(&data).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/test")).unwrap();
        let mut chunks_received = 0;
        let res = client
            .get_conditional_streaming(
                &url,
                StreamLimits {
                    max_bytes: 20_000,
                    read_idle: Duration::from_secs(5),
                    ceiling: Duration::from_secs(10),
                },
                None,
                |_| {},
                |_chunk| {
                    chunks_received += 1;
                    Err(CoreError::OperationCancelled)
                },
            )
            .await;

        assert_eq!(res, Err(CoreError::OperationCancelled));
        assert_eq!(
            chunks_received, 1,
            "sink should only be called once before stopping"
        );
    }

    #[tokio::test]
    async fn get_with_idle_behaviour_unchanged() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf).await;
                let resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let url = Url::parse(&format!("http://{addr}/hello.txt")).unwrap();
        let resp = client
            .get_with_idle(&url, 1024, Duration::from_secs(5), Duration::from_secs(10))
            .await
            .unwrap();

        assert_eq!(resp.body, b"hello");
        assert_eq!(resp.content_type.as_deref(), Some("text/plain"));
        assert_eq!(resp.url, url);
    }
}
