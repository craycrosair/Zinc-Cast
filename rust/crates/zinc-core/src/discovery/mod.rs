//! DLNA Device Discovery Module

pub mod description;
pub mod registry;
pub mod ssdp;

pub use description::{
    parse_device_description, resolve_relative_url, ParsedDeviceDescription,
    UPNP_AV_TRANSPORT_SERVICE, UPNP_RENDERING_CONTROL_SERVICE,
};
pub use registry::{DeviceRegistry, DiscoveredDevice};
pub use ssdp::{
    build_msearch, parse_ssdp_response, SsdpResponse, DEFAULT_CACHE_MAX_AGE_SECS,
    MEDIA_RENDERER_ST, SSDP_MULTICAST_ADDR,
};

use crate::error::{DlnaCoreError, Result};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::net::UdpSocket;

/// Lightweight cancellation token for async discovery operations.
#[derive(Debug, Clone, Default)]
pub struct CancellationToken {
    cancelled: Arc<AtomicBool>,
}

impl CancellationToken {
    pub fn new() -> Self {
        Self {
            cancelled: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::SeqCst)
    }
}

/// Discovery configuration parameters.
#[derive(Debug, Clone)]
pub struct DiscoveryConfig {
    /// Bounded duration to listen for SSDP replies (default: 3s).
    pub timeout: Duration,
    /// SSDP MX value (seconds) in M-SEARCH packet (default: 3s).
    pub mx_secs: u32,
    /// Number of probe retries (default: 2).
    pub probe_retries: u32,
}

impl Default for DiscoveryConfig {
    fn default() -> Self {
        Self {
            timeout: Duration::from_secs(3),
            mx_secs: 3,
            probe_retries: 2,
        }
    }
}

/// Asynchronous Discovery Manager for DLNA MediaRenderers.
pub struct DiscoveryManager {
    registry: Arc<DeviceRegistry>,
    http_client: reqwest::Client,
}

impl DiscoveryManager {
    /// Creates a new discovery manager attached to the given device registry.
    pub fn new(registry: Arc<DeviceRegistry>) -> Self {
        let http_client = reqwest::Client::builder()
            .timeout(Duration::from_secs(5))
            .build()
            .unwrap_or_default();

        Self {
            registry,
            http_client,
        }
    }

    /// Executes SSDP discovery scan with cancellation support.
    /// Discovered devices are parsed, validated, and registered in the registry.
    pub async fn run_discovery(
        &self,
        config: DiscoveryConfig,
        cancel_token: Option<CancellationToken>,
    ) -> Result<Vec<DiscoveredDevice>> {
        let socket = match UdpSocket::bind("0.0.0.0:0").await {
            Ok(s) => s,
            Err(e) => {
                log::error!("[ZincDiscovery] Failed to bind UDP socket for SSDP: {e}");
                return Err(DlnaCoreError::MulticastBlocked);
            }
        };

        if socket.set_broadcast(true).is_err() {
            log::warn!("[ZincDiscovery] Could not set broadcast on socket");
        }

        let multicast_addr: std::net::SocketAddr = SSDP_MULTICAST_ADDR.parse().map_err(|e| {
            DlnaCoreError::DiscoveryFailed(format!("Invalid SSDP multicast address: {e}"))
        })?;

        let msearch_packet = build_msearch(config.mx_secs);

        // Send initial probe
        if let Err(e) = socket
            .send_to(msearch_packet.as_bytes(), multicast_addr)
            .await
        {
            log::error!("[ZincDiscovery] Failed to send SSDP M-SEARCH packet: {e}");
            return Err(DlnaCoreError::MulticastBlocked);
        }

        // Map location URL -> (parsed SSDP response, discovery epoch)
        let mut discovered_locations: HashMap<String, SsdpResponse> = HashMap::new();
        let mut buf = vec![0u8; 4096];
        let deadline = tokio::time::Instant::now() + config.timeout;

        loop {
            if let Some(ref token) = cancel_token {
                if token.is_cancelled() {
                    log::info!("[ZincDiscovery] Discovery cancelled by token");
                    break;
                }
            }

            let now = tokio::time::Instant::now();
            if now >= deadline {
                break;
            }
            let remaining = deadline - now;

            let recv_result = tokio::time::timeout(remaining, socket.recv_from(&mut buf)).await;
            match recv_result {
                Ok(Ok((len, _addr))) => {
                    let text = String::from_utf8_lossy(&buf[..len]);
                    if let Some(ssdp_resp) = parse_ssdp_response(&text) {
                        if !discovered_locations.contains_key(&ssdp_resp.location) {
                            discovered_locations.insert(ssdp_resp.location.clone(), ssdp_resp);
                        }
                    }
                }
                Ok(Err(e)) => {
                    log::warn!("[ZincDiscovery] UDP receive error: {e}");
                    break;
                }
                Err(_) => {
                    // Timeout window reached
                    break;
                }
            }
        }

        // Fetch and parse UPnP device descriptions for all unique discovered locations
        let mut newly_discovered = Vec::new();

        for (location, ssdp_resp) in discovered_locations {
            if let Some(ref token) = cancel_token {
                if token.is_cancelled() {
                    break;
                }
            }

            match self.fetch_and_parse_description(&location).await {
                Ok(desc) => {
                    let host_ip = extract_ip_from_url(&location);
                    let device = DiscoveredDevice {
                        udn: desc.udn,
                        friendly_name: desc.friendly_name,
                        manufacturer: desc.manufacturer,
                        model_name: desc.model_name,
                        ip: host_ip,
                        location: location.clone(),
                        av_transport_url: desc.av_transport_control_url,
                        event_sub_url: desc.av_transport_event_url,
                        rendering_control_url: desc.rendering_control_url,
                        last_seen_epoch_secs: 0,
                        expiration_epoch_secs: 0,
                    };

                    self.registry.upsert(device.clone(), ssdp_resp.max_age_secs);
                    newly_discovered.push(device);
                }
                Err(e) => {
                    log::warn!(
                        "[ZincDiscovery] Failed to fetch device description at {location}: {e}"
                    );
                }
            }
        }

        // Return all currently active devices in the registry
        Ok(self.registry.get_active_devices())
    }

    /// Fetches the device description XML from a location URL and parses it.
    pub async fn fetch_and_parse_description(
        &self,
        location: &str,
    ) -> Result<ParsedDeviceDescription> {
        let resp =
            self.http_client.get(location).send().await.map_err(|e| {
                DlnaCoreError::NetworkError(format!("Failed to GET {location}: {e}"))
            })?;

        let xml_text = resp
            .text()
            .await
            .map_err(|e| DlnaCoreError::NetworkError(format!("Failed to read XML body: {e}")))?;

        parse_device_description(&xml_text, location)
    }
}

/// Helper function to extract IP or hostname from a URL.
pub fn extract_ip_from_url(url_str: &str) -> String {
    if let Ok(parsed) = url::Url::parse(url_str) {
        if let Some(host) = parsed.host_str() {
            return host.to_string();
        }
    }
    url_str
        .split("://")
        .nth(1)
        .and_then(|s| s.split(':').next())
        .and_then(|s| s.split('/').next())
        .unwrap_or("")
        .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_extract_ip_from_url() {
        assert_eq!(
            extract_ip_from_url("http://192.168.1.105:8080/description.xml"),
            "192.168.1.105"
        );
        assert_eq!(
            extract_ip_from_url("http://tv.local:7676/root.xml"),
            "tv.local"
        );
        assert_eq!(extract_ip_from_url("invalid-url"), "");
    }
}
