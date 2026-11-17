//! Endpoint policy for local-network control traffic (SSDP → description → SOAP).
//!
//! Threat model: anything on the LAN can answer an M-SEARCH or serve a device description,
//! and the description content is attacker-controlled. Without a policy, those replies can make
//! the phone send HTTP requests anywhere (SSRF) and send playback commands, which carry
//! signed media URLs, to arbitrary hosts.
//!
//! Rules enforced here:
//!
//! 1. **IP literals only.** LOCATION and control URLs must name an IPv4 address, never a DNS
//!    name. Nothing is resolved, so DNS rebinding and host substitution are impossible.
//! 2. **Bound to the responder.** The LOCATION host must equal the source address of the SSDP
//!    datagram that announced it.
//! 3. **Same host for services.** Every service URL in the description (after `URLBase` and
//!    relative resolution) must use the same IP as the trusted LOCATION. A description cannot
//!    redirect commands elsewhere. The port may differ (some renderers use a separate control
//!    port), but it must pass rule 5.
//! 4. **Private networks only.** The address must be RFC 1918 private or IPv4 link-local.
//!    Loopback is refused unless `allow_loopback` is set, which only tests use. Public,
//!    multicast, broadcast and unspecified addresses are refused.
//! 5. **Scheme and port.** `http` or `https`; port 80, 443 or 1024–65535. No user-info.
//!
//! IPv6 is refused: the project's SSDP implementation is IPv4-only (`239.255.255.250`), so an
//! IPv6 LOCATION cannot have come from our own discovery.
//!
//! Redirects are never followed for this traffic (see [`super::http`]), so a validated URL
//! cannot be swapped for another destination after validation. Each response's actual peer
//! address is also checked against the validated host.

use crate::error::{redact_url, redact_url_str, CoreError, Result};
use std::net::{IpAddr, Ipv4Addr};
use url::{Host, Url};

/// Policy configuration for LAN control endpoints.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct EndpointPolicy {
    /// Accept `127.0.0.0/8`. **Testing only**: production renderers are never on loopback, and
    /// allowing it would let LAN replies target services on the phone itself.
    pub allow_loopback: bool,
}

/// A device origin that has passed the policy: the IP the device is reachable at and the
/// validated description URL.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrustedOrigin {
    ip: Ipv4Addr,
    location: Url,
}

impl TrustedOrigin {
    #[must_use]
    pub fn ip(&self) -> Ipv4Addr {
        self.ip
    }

    #[must_use]
    pub fn location(&self) -> &Url {
        &self.location
    }
}

impl EndpointPolicy {
    /// Policy for production use (loopback refused).
    #[must_use]
    pub const fn strict() -> Self {
        Self {
            allow_loopback: false,
        }
    }

    /// Checks that `ip` is an acceptable LAN peer address.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] for IPv6, public, multicast, broadcast, unspecified or
    /// (unless allowed) loopback addresses.
    pub fn check_peer_ip(&self, ip: IpAddr) -> Result<Ipv4Addr> {
        let IpAddr::V4(v4) = ip else {
            return Err(CoreError::endpoint(format!(
                "IPv6 peer {ip} refused: discovery is IPv4-only"
            )));
        };
        if v4.is_loopback() {
            return if self.allow_loopback {
                Ok(v4)
            } else {
                Err(CoreError::endpoint(format!("loopback peer {v4} refused")))
            };
        }
        if v4.is_unspecified() || v4.is_broadcast() || v4.is_multicast() || v4.is_documentation() {
            return Err(CoreError::endpoint(format!(
                "non-unicast peer {v4} refused"
            )));
        }
        if v4.is_private() || v4.is_link_local() {
            Ok(v4)
        } else {
            Err(CoreError::endpoint(format!(
                "peer {v4} is not on a private or link-local network"
            )))
        }
    }

    /// Validates an SSDP `LOCATION` header against the datagram's source address.
    ///
    /// `source` is `None` only for manual pairing (the user typed the address), in which case
    /// the LOCATION host itself becomes the trusted origin after the address checks.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] if the URL is malformed, not an IP literal, uses a refused
    /// scheme/port/address, or does not match `source`.
    pub fn validate_location(
        &self,
        location: &str,
        source: Option<IpAddr>,
    ) -> Result<TrustedOrigin> {
        let url = Url::parse(location.trim()).map_err(|e| {
            CoreError::endpoint(format!(
                "malformed LOCATION {}: {e}",
                redact_url_str(location)
            ))
        })?;
        let ip = self.check_url_shape(&url)?;
        if let Some(src) = source {
            if IpAddr::V4(ip) != src {
                return Err(CoreError::endpoint(format!(
                    "LOCATION host {ip} does not match SSDP responder {src}"
                )));
            }
        }
        Ok(TrustedOrigin { ip, location: url })
    }

    /// Validates a service (control/event) URL that has already been resolved against the
    /// description base. It must be on the origin's IP.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] if the URL leaves the origin host or fails the shape rules.
    pub fn validate_service_url(&self, origin: &TrustedOrigin, url: &Url) -> Result<Url> {
        let ip = self.check_url_shape(url)?;
        if ip != origin.ip {
            return Err(CoreError::endpoint(format!(
                "service URL {} is not on the device host {}",
                redact_url(url),
                origin.ip
            )));
        }
        Ok(url.clone())
    }

    /// Checks a response's actual peer address against the host the request was sent to.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] if the peer differs or is unknown.
    pub fn check_response_peer(&self, url: &Url, peer: Option<IpAddr>) -> Result<()> {
        let expected = self.check_url_shape(url)?;
        match peer {
            Some(IpAddr::V4(p)) if p == expected => Ok(()),
            Some(p) => Err(CoreError::endpoint(format!(
                "response came from {p}, expected {expected}"
            ))),
            None => Err(CoreError::endpoint("response peer address unknown")),
        }
    }

    fn check_url_shape(&self, url: &Url) -> Result<Ipv4Addr> {
        match url.scheme() {
            "http" | "https" => {}
            other => {
                return Err(CoreError::endpoint(format!("scheme '{other}' refused")));
            }
        }
        if !url.username().is_empty() || url.password().is_some() {
            return Err(CoreError::endpoint("credentials in URL refused"));
        }
        let ip = match url.host() {
            Some(Host::Ipv4(v4)) => v4,
            Some(Host::Ipv6(v6)) => {
                return Err(CoreError::endpoint(format!(
                    "IPv6 host {v6} refused: discovery is IPv4-only"
                )));
            }
            Some(Host::Domain(_)) => {
                return Err(CoreError::endpoint(format!(
                    "host name in {} refused: only IP literals are accepted (prevents DNS rebinding)",
                    redact_url(url)
                )));
            }
            None => return Err(CoreError::endpoint("URL has no host")),
        };
        let port = url
            .port_or_known_default()
            .ok_or_else(|| CoreError::endpoint("URL has no port"))?;
        if !(port == 80 || port == 443 || port >= 1024) {
            return Err(CoreError::endpoint(format!(
                "port {port} refused (allowed: 80, 443, 1024-65535)"
            )));
        }
        self.check_peer_ip(IpAddr::V4(ip))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const STRICT: EndpointPolicy = EndpointPolicy::strict();

    fn ip(s: &str) -> IpAddr {
        s.parse().unwrap()
    }

    #[test]
    fn accepts_private_location_matching_source() {
        let o = STRICT
            .validate_location(
                "http://192.168.1.45:1073/desc.xml",
                Some(ip("192.168.1.45")),
            )
            .unwrap();
        assert_eq!(o.ip(), Ipv4Addr::new(192, 168, 1, 45));
    }

    #[test]
    fn rejects_location_not_matching_ssdp_source() {
        let e = STRICT
            .validate_location(
                "http://192.168.1.46:1073/desc.xml",
                Some(ip("192.168.1.45")),
            )
            .unwrap_err();
        assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    }

    #[test]
    fn rejects_public_hostname_ipv6_loopback_and_bad_ports() {
        for (loc, src) in [
            ("http://203.0.113.9/desc.xml", None), // public (documentation range)
            ("http://8.8.8.8/desc.xml", Some("8.8.8.8")), // public
            ("http://tv.local:1073/desc.xml", None), // DNS name
            ("http://[fe80::1]:1073/desc.xml", None), // IPv6
            ("http://127.0.0.1:8080/desc.xml", None), // loopback (strict)
            ("http://192.168.1.45:22/desc.xml", None), // privileged non-HTTP port
            ("ftp://192.168.1.45/desc.xml", None), // scheme
            ("http://u:p@192.168.1.45:1073/", None), // credentials
            ("http://239.255.255.250:1900/", None), // multicast
        ] {
            let r = STRICT.validate_location(loc, src.map(ip));
            assert!(
                matches!(r, Err(CoreError::InvalidEndpoint { .. })),
                "{loc} → {r:?}"
            );
        }
    }

    #[test]
    fn loopback_only_when_explicitly_allowed() {
        let p = EndpointPolicy {
            allow_loopback: true,
        };
        assert!(p
            .validate_location("http://127.0.0.1:8080/d", Some(ip("127.0.0.1")))
            .is_ok());
    }

    #[test]
    fn service_url_must_stay_on_origin_host() {
        let o = STRICT
            .validate_location("http://10.0.0.5:7676/d.xml", Some(ip("10.0.0.5")))
            .unwrap();
        let same_host_other_port = Url::parse("http://10.0.0.5:9197/ctl").unwrap();
        assert!(STRICT
            .validate_service_url(&o, &same_host_other_port)
            .is_ok());
        for bad in [
            "http://203.0.113.9:80/evil", // public host (review probe P2)
            "http://10.0.0.6:7676/ctl",   // other LAN host
            "http://localhost:7676/ctl",  // name
        ] {
            let r = STRICT.validate_service_url(&o, &Url::parse(bad).unwrap());
            assert!(matches!(r, Err(CoreError::InvalidEndpoint { .. })), "{bad}");
        }
    }

    #[test]
    fn response_peer_must_match() {
        let u = Url::parse("http://10.0.0.5:7676/ctl").unwrap();
        assert!(STRICT.check_response_peer(&u, Some(ip("10.0.0.5"))).is_ok());
        assert!(STRICT
            .check_response_peer(&u, Some(ip("10.0.0.9")))
            .is_err());
        assert!(STRICT.check_response_peer(&u, None).is_err());
    }
}
