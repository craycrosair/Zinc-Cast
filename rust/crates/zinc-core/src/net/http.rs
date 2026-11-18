//! Hardened HTTP client for LAN control traffic (device descriptions and SOAP).
//!
//! * **No redirects.** `redirect::Policy::none()`. A 3xx response is an error. UPnP does not
//!   require redirects for description or control URLs, and following one would bypass the
//!   endpoint policy. There is no documented reason to allow them, so none are allowed.
//! * **No proxy.** LAN control traffic goes directly to the validated IP literal.
//! * **Bounded bodies.** `Content-Length` above the limit is refused before reading. Bodies
//!   without a length are read chunk by chunk and abandoned as soon as the limit is crossed,
//!   so memory never exceeds the limit plus one chunk.
//! * **Timeouts.** A connect timeout plus a per-request total deadline that covers headers and
//!   body.
//! * **Peer check.** The connected peer address must equal the URL's IP literal.
//! * **TLS** (for `https` endpoints) per [`super::tls`]: full verification against the OS trust
//!   store.

use super::policy::EndpointPolicy;
use crate::error::{redact_url, CoreError, Result};
use std::time::Duration;
use url::Url;

/// Maximum accepted size of a UPnP device description document.
pub const MAX_DESCRIPTION_BYTES: u64 = 256 * 1024;
/// Maximum accepted size of a SOAP response (generous for `TrackMetaData` DIDL-Lite).
pub const MAX_SOAP_RESPONSE_BYTES: u64 = 128 * 1024;
/// Deadline for fetching a device description (headers and body).
pub const DESCRIPTION_TIMEOUT: Duration = Duration::from_secs(5);
/// Deadline for one SOAP action (headers and body).
pub const SOAP_TIMEOUT: Duration = Duration::from_secs(7);
/// Deadline for the media-loading actions `SetAVTransportURI` and `Play`. Renderers commonly
/// answer only after probing or starting to buffer the media: an LG webOS TV took ~8 s for
/// `SetAVTransportURI` and > 7 s for `Play` on the test LAN (2026-11-18), failing the 7 s
/// control deadline while the TV was loading the stream.
pub const SOAP_SET_URI_TIMEOUT: Duration = Duration::from_secs(20);

/// Deadline for a SOAP action by name.
#[must_use]
pub fn soap_timeout_for(action: &str) -> Duration {
    if matches!(
        action,
        "SetAVTransportURI" | "SetNextAVTransportURI" | "Play"
    ) {
        SOAP_SET_URI_TIMEOUT
    } else {
        SOAP_TIMEOUT
    }
}
/// TCP connect timeout.
pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(3);

const USER_AGENT: &str = concat!(
    "ZincCast/",
    env!("CARGO_PKG_VERSION"),
    " UPnP/1.0 DLNADOC/1.50"
);

/// HTTP client bound to an [`EndpointPolicy`].
#[derive(Clone)]
pub struct LanHttpClient {
    client: reqwest::Client,
    policy: EndpointPolicy,
}

impl std::fmt::Debug for LanHttpClient {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LanHttpClient")
            .field("policy", &self.policy)
            .finish_non_exhaustive()
    }
}

/// A fully read, size-bounded response.
#[derive(Debug, Clone)]
pub struct BoundedResponse {
    pub status: u16,
    pub body: Vec<u8>,
}

impl LanHttpClient {
    /// Creates a client using the platform TLS verifier.
    ///
    /// # Errors
    /// [`CoreError::Internal`] if TLS or the HTTP client cannot be initialised.
    pub fn new(policy: EndpointPolicy) -> Result<Self> {
        Self::with_tls(policy, super::tls::client_config()?)
    }

    pub(crate) fn with_tls(policy: EndpointPolicy, tls: rustls::ClientConfig) -> Result<Self> {
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .connect_timeout(CONNECT_TIMEOUT)
            .pool_idle_timeout(Duration::from_secs(30))
            .http1_only()
            .user_agent(USER_AGENT)
            .tls_backend_preconfigured(tls)
            .build()
            .map_err(|e| CoreError::internal(format!("HTTP client setup failed: {e}")))?;
        Ok(Self { client, policy })
    }

    #[must_use]
    pub fn policy(&self) -> EndpointPolicy {
        self.policy
    }

    /// GET with body limit and deadline.
    ///
    /// # Errors
    /// See [`Self::execute`].
    pub async fn get(&self, url: &Url, limit: u64, deadline: Duration) -> Result<BoundedResponse> {
        self.execute(self.client.get(url.clone()), url, limit, deadline)
            .await
    }

    /// POST with headers and body, with body limit and deadline.
    ///
    /// # Errors
    /// See [`Self::execute`].
    pub async fn post(
        &self,
        url: &Url,
        headers: &[(&'static str, String)],
        body: String,
        limit: u64,
        deadline: Duration,
    ) -> Result<BoundedResponse> {
        let mut req = self.client.post(url.clone()).body(body);
        for (k, v) in headers {
            req = req.header(*k, v);
        }
        self.execute(req, url, limit, deadline).await
    }

    /// Sends the request and reads the response under the policy, size limit and deadline.
    ///
    /// # Errors
    /// * [`CoreError::Timeout`]: the deadline passed (connect, headers or body).
    /// * [`CoreError::RendererUnavailable`]: connection refused/reset, or the body was cut off.
    /// * [`CoreError::InvalidEndpoint`]: redirect, peer mismatch, or TLS verification failure.
    /// * [`CoreError::ResponseTooLarge`]: body over `limit`.
    async fn execute(
        &self,
        req: reqwest::RequestBuilder,
        url: &Url,
        limit: u64,
        deadline: Duration,
    ) -> Result<BoundedResponse> {
        let fut = async {
            let mut resp = req.send().await.map_err(|e| map_send_error(&e, url))?;
            self.policy
                .check_response_peer(url, resp.remote_addr().map(|a| a.ip()))?;
            let status = resp.status();
            if status.is_redirection() {
                return Err(CoreError::endpoint(format!(
                    "redirect ({}) from {} refused: redirects are disabled for control traffic",
                    status.as_u16(),
                    redact_url(url)
                )));
            }
            if let Some(len) = resp.content_length() {
                if len > limit {
                    return Err(CoreError::ResponseTooLarge { limit_bytes: limit });
                }
            }
            let cap = usize::try_from(limit).unwrap_or(usize::MAX);
            let initial = resp
                .content_length()
                .and_then(|l| usize::try_from(l).ok())
                .unwrap_or(4096)
                .min(cap);
            let mut body = Vec::with_capacity(initial);
            loop {
                match resp.chunk().await {
                    Ok(Some(chunk)) => {
                        if body.len().saturating_add(chunk.len()) > cap {
                            return Err(CoreError::ResponseTooLarge { limit_bytes: limit });
                        }
                        body.extend_from_slice(&chunk);
                    }
                    Ok(None) => break,
                    Err(e) => {
                        return Err(CoreError::RendererUnavailable {
                            detail: format!(
                                "response body from {} interrupted: {e}",
                                redact_url(url)
                            ),
                        });
                    }
                }
            }
            Ok(BoundedResponse {
                status: status.as_u16(),
                body,
            })
        };
        match tokio::time::timeout(deadline, fut).await {
            Ok(r) => r,
            Err(_) => Err(CoreError::Timeout {
                operation: format!("HTTP request to {}", redact_url(url)),
                after: deadline,
            }),
        }
    }
}

fn map_send_error(e: &reqwest::Error, url: &Url) -> CoreError {
    let target = redact_url(url);

    if is_tls_error(e) {
        return CoreError::endpoint(format!(
            "TLS verification failed for {target}: {}",
            root_cause(e)
        ));
    }
    if e.is_timeout() {
        return CoreError::Timeout {
            operation: format!("connect to {target}"),
            after: CONNECT_TIMEOUT,
        };
    }
    CoreError::RendererUnavailable {
        detail: format!("{target}: {}", root_cause(e)),
    }
}

fn root_cause(e: &(dyn std::error::Error + 'static)) -> String {
    let mut cur: &(dyn std::error::Error + 'static) = e;
    while let Some(next) = cur.source() {
        cur = next;
    }
    cur.to_string()
}

fn is_tls_error(e: &reqwest::Error) -> bool {
    contains_rustls_error(e)
}

/// Searches the error chain for a `rustls::Error`. `std::io::Error::source()` skips its own
/// wrapped error (TLS failures arrive as `io::Error(Other, io::Error(InvalidData,
/// rustls::Error))`), so wrapped errors are unwrapped explicitly with `get_ref`.
fn contains_rustls_error(err: &(dyn std::error::Error + 'static)) -> bool {
    if err.downcast_ref::<rustls::Error>().is_some() {
        return true;
    }
    if let Some(inner) = err
        .downcast_ref::<std::io::Error>()
        .and_then(std::io::Error::get_ref)
    {
        if contains_rustls_error(inner) {
            return true;
        }
    }
    err.source().is_some_and(contains_rustls_error)
}

#[cfg(test)]
mod tls_tests {
    //! TLS regression tests using the production verifier path
    //! (`rustls-platform-verifier`). A test-only root is added through the verifier's
    //! extra-roots constructor, which exists only on developer hosts.
    use super::*;
    use rcgen::{BasicConstraints, CertificateParams, CertifiedIssuer, IsCa, KeyPair};
    use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    struct Pki {
        ca_der: CertificateDer<'static>,
        issuer: CertifiedIssuer<'static, KeyPair>,
    }

    fn pki() -> Pki {
        let mut p = CertificateParams::new(Vec::<String>::new()).unwrap();
        p.is_ca = IsCa::Ca(BasicConstraints::Unconstrained);
        p.distinguished_name
            .push(rcgen::DnType::CommonName, "Zinc Test CA");
        let issuer = CertifiedIssuer::self_signed(p, KeyPair::generate().unwrap()).unwrap();
        Pki {
            ca_der: issuer.der().clone(),
            issuer,
        }
    }

    fn leaf(
        issuer: Option<&CertifiedIssuer<'static, KeyPair>>,
        sans: &[&str],
    ) -> (Vec<CertificateDer<'static>>, PrivateKeyDer<'static>) {
        let key = KeyPair::generate().unwrap();
        let params =
            CertificateParams::new(sans.iter().map(|s| (*s).to_string()).collect::<Vec<_>>())
                .unwrap();
        let cert = match issuer {
            Some(i) => params.signed_by(&key, i).unwrap(),
            None => params.self_signed(&key).unwrap(),
        };
        let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(key.serialize_der()));
        (vec![cert.der().clone()], key)
    }

    /// Serves one HTTPS response; returns the URL.
    async fn serve(chain: Vec<CertificateDer<'static>>, key: PrivateKeyDer<'static>) -> Url {
        let cfg = rustls::ServerConfig::builder_with_provider(Arc::new(
            rustls::crypto::ring::default_provider(),
        ))
        .with_safe_default_protocol_versions()
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(chain, key)
        .unwrap();
        let acceptor = tokio_rustls::TlsAcceptor::from(Arc::new(cfg));
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((tcp, _)) = listener.accept().await {
                let acceptor = acceptor.clone();
                tokio::spawn(async move {
                    if let Ok(mut tls) = acceptor.accept(tcp).await {
                        let mut buf = [0u8; 1024];
                        let _ = tls.read(&mut buf).await;
                        let _ = tls
                            .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
                            .await;
                        let _ = tls.shutdown().await;
                    }
                });
            }
        });
        Url::parse(&format!("https://{addr}/")).unwrap()
    }

    fn client(extra: Vec<CertificateDer<'static>>) -> LanHttpClient {
        let policy = EndpointPolicy {
            allow_loopback: true,
        };
        LanHttpClient::with_tls(policy, super::super::tls::build(extra).unwrap()).unwrap()
    }

    /// Regression 12: a valid HTTPS endpoint (trusted chain, matching IP SAN) succeeds.
    #[tokio::test]
    async fn valid_https_endpoint_succeeds() {
        let pki = pki();
        let (chain, key) = leaf(Some(&pki.issuer), &["127.0.0.1"]);
        let url = serve(chain, key).await;
        let r = client(vec![pki.ca_der.clone()])
            .get(&url, 1024, Duration::from_secs(5))
            .await
            .unwrap();
        assert_eq!((r.status, r.body.as_slice()), (200, b"ok".as_slice()));
    }

    /// Regression 10: a certificate from an untrusted issuer is rejected.
    #[tokio::test]
    async fn untrusted_certificate_is_rejected() {
        let pki = pki();
        let (chain, key) = leaf(None, &["127.0.0.1"]); // self-signed, not in any trust store
        let url = serve(chain, key).await;
        let e = client(vec![pki.ca_der.clone()])
            .get(&url, 1024, Duration::from_secs(5))
            .await
            .unwrap_err();
        assert!(
            matches!(&e, CoreError::InvalidEndpoint { detail } if detail.contains("TLS")),
            "{e}"
        );
    }

    /// Regression 11: a trusted certificate for a different host/IP is rejected.
    #[tokio::test]
    async fn hostname_mismatch_is_rejected() {
        let pki = pki();
        let (chain, key) = leaf(Some(&pki.issuer), &["10.9.9.9", "tv.example"]);
        let url = serve(chain, key).await;
        let e = client(vec![pki.ca_der.clone()])
            .get(&url, 1024, Duration::from_secs(5))
            .await
            .unwrap_err();
        assert!(
            matches!(&e, CoreError::InvalidEndpoint { detail } if detail.contains("TLS")),
            "{e}"
        );
    }

    /// The production constructor (system trust only) builds and rejects the test CA.
    #[tokio::test]
    async fn production_client_does_not_trust_test_ca() {
        let pki = pki();
        let (chain, key) = leaf(Some(&pki.issuer), &["127.0.0.1"]);
        let url = serve(chain, key).await;
        let c = LanHttpClient::new(EndpointPolicy {
            allow_loopback: true,
        })
        .unwrap();
        assert!(c.get(&url, 1024, Duration::from_secs(5)).await.is_err());
    }
}

#[cfg(test)]
mod timeout_tests {
    use super::*;

    #[test]
    fn set_uri_gets_the_long_deadline_and_controls_do_not() {
        assert_eq!(soap_timeout_for("SetAVTransportURI"), SOAP_SET_URI_TIMEOUT);
        assert_eq!(soap_timeout_for("Play"), SOAP_SET_URI_TIMEOUT);
        assert_eq!(soap_timeout_for("Pause"), SOAP_TIMEOUT);
        assert_eq!(soap_timeout_for("Seek"), SOAP_TIMEOUT);
        assert!(SOAP_SET_URI_TIMEOUT > SOAP_TIMEOUT);
    }
}
