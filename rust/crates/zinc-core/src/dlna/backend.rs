//! DLNA implementation of [`CastBackend`]: SSDP discovery, description fetch, identity-bound
//! registry and session creation.

use super::description::{parse_description, validate_renderer, DlnaEndpoints};
use super::session::DlnaSession;
use super::ssdp::{self, SsdpCandidate};
use crate::cast::registry::Registry;
use crate::cast::{
    BoxFuture, CastBackend, Protocol, RendererChange, RendererInfo, RendererSession, ScanRequest,
};
use crate::error::{redact_url, CoreError, Result};
use crate::net::http::{DESCRIPTION_TIMEOUT, MAX_DESCRIPTION_BYTES};
use crate::net::{EndpointPolicy, LanHttpClient, TrustedOrigin};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};
use tokio::net::UdpSocket;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;
use tokio_util::sync::CancellationToken;

/// Lifetime given to manually added renderers (no SSDP `max-age` exists for them).
const MANUAL_TTL: Duration = Duration::from_secs(6 * 3600);

/// How long a TV that is asked at its own address has to answer.
const ADDRESS_SEARCH: Duration = Duration::from_secs(4);

/// DLNA backend configuration.
#[derive(Debug, Clone)]
pub struct DlnaConfig {
    pub policy: EndpointPolicy,
    /// Where M-SEARCH is sent: the SSDP multicast group by default. A unicast address is valid
    /// for UPnP 1.1 unicast search and is used by tests.
    pub ssdp_target: SocketAddr,
    /// Number of M-SEARCH transmissions per scan (UDP is lossy).
    pub probes: u32,
    pub probe_interval: Duration,
    /// MX value advertised in M-SEARCH.
    pub mx_secs: u32,
    /// Cap on distinct LOCATIONs accepted per scan.
    pub max_responses: usize,
    /// Concurrent description fetches.
    pub max_concurrent_fetches: usize,
    /// Event subscriptions of the selected renderer.
    pub gena: super::gena::GenaConfig,
}

impl Default for DlnaConfig {
    fn default() -> Self {
        Self {
            policy: EndpointPolicy::strict(),
            ssdp_target: SocketAddr::V4(ssdp::SSDP_MULTICAST),
            probes: 3,
            probe_interval: Duration::from_millis(400),
            mx_secs: 2,
            max_responses: 64,
            max_concurrent_fetches: 8,
            gena: super::gena::GenaConfig::default(),
        }
    }
}

/// State shared with spawned description-fetch tasks.
struct Shared {
    config: DlnaConfig,
    http: LanHttpClient,
    registry: Mutex<Registry<DlnaEndpoints>>,
}

impl Shared {
    fn registry(&self) -> MutexGuard<'_, Registry<DlnaEndpoints>> {
        // Each registry operation is a single map update with no multi-step invariant, so a
        // poisoned lock is safe to recover. This avoids cascading panics.
        self.registry.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Fetches and validates one description, then registers it.
    async fn ingest(
        &self,
        origin: TrustedOrigin,
        ssdp_udn: Option<String>,
        ttl: Duration,
    ) -> Result<(RendererInfo, Option<RendererChange>)> {
        let resp = self
            .http
            .get(
                origin.location(),
                MAX_DESCRIPTION_BYTES,
                DESCRIPTION_TIMEOUT,
            )
            .await?;
        if !(200..300).contains(&resp.status) {
            return Err(CoreError::RendererUnavailable {
                detail: format!(
                    "description {} returned HTTP {}",
                    redact_url(origin.location()),
                    resp.status
                ),
            });
        }
        let xml = String::from_utf8(resp.body)
            .map_err(|_| CoreError::protocol("device description is not UTF-8"))?;
        let parsed = parse_description(&xml)?;
        let r = validate_renderer(&self.config.policy, &origin, &parsed, ssdp_udn.as_deref())?;
        let info = RendererInfo {
            id: r.udn,
            protocol: Protocol::Dlna,
            name: r.friendly_name,
            manufacturer: r.manufacturer,
            model: r.model_name,
            address: origin.ip(),
        };
        let change = self
            .registry()
            .upsert(info.clone(), r.endpoints, ttl, Instant::now());
        Ok((info, change))
    }
}

/// DLNA/UPnP MediaRenderer backend.
pub struct DlnaBackend {
    shared: Arc<Shared>,
}

impl DlnaBackend {
    /// # Errors
    /// [`CoreError::Internal`] if the HTTP/TLS client cannot be built.
    pub fn new(config: DlnaConfig) -> Result<Self> {
        let http = LanHttpClient::new(config.policy)?;
        Ok(Self::with_http(config, http))
    }

    pub(crate) fn with_http(config: DlnaConfig, http: LanHttpClient) -> Self {
        Self {
            shared: Arc::new(Shared {
                config,
                http,
                registry: Mutex::new(Registry::default()),
            }),
        }
    }

    async fn scan_impl(
        &self,
        req: &ScanRequest,
        cancel: &CancellationToken,
    ) -> Result<Vec<RendererChange>> {
        let cfg = &self.shared.config;
        let socket = bind_search_socket(req.interface)?;
        let msearch = ssdp::build_msearch(cfg.mx_secs);
        let mut changes = Vec::new();
        let mut candidates: HashMap<String, SsdpCandidate> = HashMap::new();
        let mut rejected_sources: HashSet<IpAddr> = HashSet::new();
        let mut buf = vec![0u8; ssdp::MAX_DATAGRAM_BYTES];

        let deadline = tokio::time::Instant::now() + req.duration;
        let mut probes_sent = 0u32;
        let mut probe_timer = tokio::time::interval(cfg.probe_interval);
        probe_timer.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

        loop {
            tokio::select! {
                biased;
                () = cancel.cancelled() => return Err(CoreError::OperationCancelled),
                () = tokio::time::sleep_until(deadline) => break,
                _ = probe_timer.tick(), if probes_sent < cfg.probes.max(1) => {
                    probes_sent += 1;
                    if let Err(e) = socket.send_to(msearch.as_bytes(), cfg.ssdp_target).await {
                        if probes_sent == 1 {
                            return Err(CoreError::NetworkUnavailable { detail: format!("M-SEARCH send failed: {e}") });
                        }
                        log::warn!("[ssdp] M-SEARCH retransmission failed: {e}");
                    }
                }
                r = socket.recv_from(&mut buf) => {
                    let (len, src) = r.map_err(|e| CoreError::NetworkUnavailable { detail: format!("SSDP receive failed: {e}") })?;
                    match ssdp::accept_datagram(&cfg.policy, src, &buf[..len]) {
                        Ok(c) => {
                            if candidates.len() < cfg.max_responses {
                                candidates.entry(c.origin.location().to_string()).or_insert(c);
                            }
                        }
                        Err(reason) => {
                            log::debug!("[ssdp] ignored datagram from {}: {reason}", src.ip());
                            if matches!(reason, CoreError::InvalidEndpoint { .. }) && rejected_sources.insert(src.ip()) {
                                changes.push(RendererChange::Rejected { address: src.ip().to_string(), reason });
                            }
                        }
                    }
                }
            }
        }

        changes.extend(
            self.fetch_all(candidates.into_values().collect(), cancel)
                .await?,
        );
        changes.extend(self.expire());
        Ok(changes)
    }

    /// Asks the device at `ip` itself for its description (UPnP 1.1 unicast search), so that a TV
    /// can be added by the plain number its network settings show. Only answers from `ip` count.
    async fn search_at(&self, ip: Ipv4Addr) -> Result<SsdpCandidate> {
        let cfg = &self.shared.config;
        cfg.policy.check_peer_ip(IpAddr::V4(ip))?;
        let target = SocketAddr::from((ip, cfg.ssdp_target.port()));
        let socket = bind_search_socket(None)?;
        let msearch = ssdp::build_msearch(cfg.mx_secs);
        let mut buf = vec![0u8; ssdp::MAX_DATAGRAM_BYTES];
        let deadline = tokio::time::Instant::now() + ADDRESS_SEARCH;
        let mut probes_sent = 0u32;
        let mut probe_timer = tokio::time::interval(cfg.probe_interval);
        probe_timer.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            tokio::select! {
                biased;
                () = tokio::time::sleep_until(deadline) => {
                    return Err(CoreError::RendererUnavailable {
                        detail: format!("no media renderer answered at {ip}"),
                    });
                }
                _ = probe_timer.tick(), if probes_sent < cfg.probes.max(1) => {
                    probes_sent += 1;
                    socket.send_to(msearch.as_bytes(), target).await.map_err(|e| {
                        CoreError::NetworkUnavailable { detail: format!("M-SEARCH send failed: {e}") }
                    })?;
                }
                r = socket.recv_from(&mut buf) => {
                    let (len, src) = r.map_err(|e| CoreError::NetworkUnavailable { detail: format!("SSDP receive failed: {e}") })?;
                    if src.ip() != IpAddr::V4(ip) {
                        continue;
                    }
                    match ssdp::accept_datagram(&cfg.policy, src, &buf[..len]) {
                        Ok(c) => return Ok(c),
                        Err(reason) => log::debug!("[ssdp] ignored answer from {ip}: {reason}"),
                    }
                }
            }
        }
    }

    /// Fetches descriptions concurrently (bounded), aborting all fetches on cancellation.
    async fn fetch_all(
        &self,
        candidates: Vec<SsdpCandidate>,
        cancel: &CancellationToken,
    ) -> Result<Vec<RendererChange>> {
        let limit = Arc::new(Semaphore::new(
            self.shared.config.max_concurrent_fetches.max(1),
        ));
        let mut set = JoinSet::new();
        for c in candidates {
            let limit = limit.clone();
            let shared = self.shared.clone();
            set.spawn(async move {
                let Ok(_permit) = limit.acquire_owned().await else {
                    return Vec::new();
                };
                let address = c.origin.ip().to_string();
                let ttl = Duration::from_secs(c.response.max_age_secs);
                match shared.ingest(c.origin, c.response.udn, ttl).await {
                    Ok((_, change)) => change.into_iter().collect(),
                    Err(reason) => {
                        log::info!("[dlna] renderer at {address} rejected: {reason}");
                        vec![RendererChange::Rejected { address, reason }]
                    }
                }
            });
        }
        let mut changes = Vec::new();
        loop {
            tokio::select! {
                biased;
                () = cancel.cancelled() => {
                    set.abort_all();
                    return Err(CoreError::OperationCancelled);
                }
                next = set.join_next() => match next {
                    None => break,
                    Some(Ok(c)) => changes.extend(c),
                    Some(Err(join)) if join.is_panic() => log::error!("[dlna] description task panicked"),
                    Some(Err(_)) => {}
                },
            }
        }
        Ok(changes)
    }
}

/// Binds the M-SEARCH socket. With an explicit interface address the socket is bound to it and
/// `IP_MULTICAST_IF` is set, so the search leaves on that interface (e.g. Wi-Fi rather than
/// mobile data or VPN).
fn bind_search_socket(interface: Option<Ipv4Addr>) -> Result<UdpSocket> {
    let net_err = |what: &str, e: std::io::Error| CoreError::NetworkUnavailable {
        detail: format!("{what}: {e}"),
    };
    let sock = socket2::Socket::new(
        socket2::Domain::IPV4,
        socket2::Type::DGRAM,
        Some(socket2::Protocol::UDP),
    )
    .map_err(|e| net_err("UDP socket", e))?;
    let local = interface.unwrap_or(Ipv4Addr::UNSPECIFIED);
    if let Some(ifaddr) = interface {
        sock.set_multicast_if_v4(&ifaddr)
            .map_err(|e| net_err("IP_MULTICAST_IF", e))?;
    }
    sock.set_multicast_ttl_v4(2)
        .map_err(|e| net_err("IP_MULTICAST_TTL", e))?;
    sock.bind(&SocketAddrV4::new(local, 0).into())
        .map_err(|e| net_err("UDP bind", e))?;
    sock.set_nonblocking(true)
        .map_err(|e| net_err("non-blocking", e))?;
    UdpSocket::from_std(sock.into()).map_err(|e| net_err("tokio UDP socket", e))
}

impl CastBackend for DlnaBackend {
    fn protocol(&self) -> Protocol {
        Protocol::Dlna
    }

    fn scan<'a>(
        &'a self,
        request: &'a ScanRequest,
        cancel: &'a CancellationToken,
    ) -> BoxFuture<'a, Result<Vec<RendererChange>>> {
        Box::pin(self.scan_impl(request, cancel))
    }

    fn add_by_address<'a>(
        &'a self,
        address: &'a str,
    ) -> BoxFuture<'a, Result<(RendererInfo, Option<RendererChange>)>> {
        Box::pin(async move {
            // The plain number of a TV: it says itself where its description is.
            if let Ok(ip) = address.trim().parse::<Ipv4Addr>() {
                let c = self.search_at(ip).await?;
                return self
                    .shared
                    .ingest(c.origin, c.response.udn, MANUAL_TTL)
                    .await;
            }
            // Manual pairing: no SSDP source exists, so the typed LOCATION is the origin.
            let origin = self.shared.config.policy.validate_location(address, None)?;
            self.shared.ingest(origin, None, MANUAL_TTL).await
        })
    }

    fn expire(&self) -> Vec<RendererChange> {
        self.shared.registry().prune(Instant::now())
    }

    fn renderers(&self) -> Vec<RendererInfo> {
        self.shared.registry().list(Instant::now())
    }

    fn open_session(&self, id: &str) -> Result<Arc<dyn RendererSession>> {
        let entry = self
            .shared
            .registry()
            .get(id, Instant::now())
            .cloned()
            .ok_or_else(|| CoreError::RendererNotFound { id: id.to_string() })?;
        Ok(Arc::new(DlnaSession::new(
            entry.info,
            entry.endpoints,
            self.shared.http.clone(),
            self.shared.config.gena,
        )))
    }
}
