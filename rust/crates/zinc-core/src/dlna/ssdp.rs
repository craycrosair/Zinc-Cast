//! SSDP M-SEARCH construction, response parsing and source-bound acceptance.

use crate::error::{CoreError, Result};
use crate::net::{EndpointPolicy, TrustedOrigin};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};

/// SSDP IPv4 multicast group and port.
pub const SSDP_MULTICAST: SocketAddrV4 = SocketAddrV4::new(Ipv4Addr::new(239, 255, 255, 250), 1900);
/// UPnP MediaRenderer search target.
pub const MEDIA_RENDERER_ST: &str = "urn:schemas-upnp-org:device:MediaRenderer:1";
/// Cache lifetime assumed when a response carries no usable `max-age`.
pub const DEFAULT_MAX_AGE_SECS: u64 = 1800;
/// Largest datagram we read. SSDP responses are a few hundred bytes.
pub const MAX_DATAGRAM_BYTES: usize = 4096;
const MAX_HEADER_VALUE_CHARS: usize = 1024;

/// Builds an M-SEARCH request. `mx_secs` is clamped to the UPnP-allowed 1–5.
#[must_use]
pub fn build_msearch(mx_secs: u32) -> String {
    let mx = mx_secs.clamp(1, 5);
    format!(
        "M-SEARCH * HTTP/1.1\r\nHOST: {SSDP_MULTICAST}\r\nMAN: \"ssdp:discover\"\r\nMX: {mx}\r\nST: {MEDIA_RENDERER_ST}\r\n\r\n"
    )
}

/// Parsed SSDP response or notification headers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SsdpResponse {
    pub location: String,
    pub search_target: Option<String>,
    pub usn: Option<String>,
    /// UDN extracted from `USN` (`uuid:...` before `::`).
    pub udn: Option<String>,
    pub max_age_secs: u64,
    pub server: Option<String>,
}

/// Parses a raw SSDP datagram. Header names are case-insensitive. Returns `None` without
/// `LOCATION` or for oversized header values.
#[must_use]
pub fn parse_ssdp_response(raw: &str) -> Option<SsdpResponse> {
    let mut location = None;
    let mut search_target = None;
    let mut usn = None;
    let mut server = None;
    let mut max_age_secs = DEFAULT_MAX_AGE_SECS;

    for line in raw.lines() {
        let Some((key, value)) = line.trim().split_once(':') else {
            continue;
        };
        let value = value.trim();
        if value.is_empty() {
            continue;
        }
        if value.chars().count() > MAX_HEADER_VALUE_CHARS {
            return None;
        }
        match key.trim().to_ascii_uppercase().as_str() {
            "LOCATION" => location = Some(value.to_string()),
            "ST" | "NT" => search_target = Some(value.to_string()),
            "USN" => usn = Some(value.to_string()),
            "SERVER" => server = Some(value.to_string()),
            "CACHE-CONTROL" => {
                if let Some(age) = parse_cache_control_max_age(value) {
                    max_age_secs = age;
                }
            }
            _ => {}
        }
    }

    let location = location?;
    let udn = usn.as_deref().map(extract_udn_from_usn);
    Some(SsdpResponse {
        location,
        search_target,
        usn,
        udn,
        max_age_secs,
        server,
    })
}

/// Parses `max-age` from `Cache-Control`, bounded to 5 s – 7 days.
#[must_use]
pub fn parse_cache_control_max_age(value: &str) -> Option<u64> {
    value.split(',').find_map(|part| {
        let (k, v) = part.split_once('=')?;
        if k.trim().eq_ignore_ascii_case("max-age") {
            v.trim().parse::<u64>().ok().map(|s| s.clamp(5, 604_800))
        } else {
            None
        }
    })
}

/// Extracts `uuid:...` from a USN such as `uuid:abc::urn:schemas-upnp-org:device:...`.
#[must_use]
pub fn extract_udn_from_usn(usn: &str) -> String {
    usn.trim()
        .split_once("::")
        .map_or(usn.trim(), |(udn, _)| udn.trim())
        .to_string()
}

/// An SSDP answer whose LOCATION passed the endpoint policy for its datagram source.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SsdpCandidate {
    pub origin: TrustedOrigin,
    pub response: SsdpResponse,
}

/// Validates one received datagram: it must parse, must answer a MediaRenderer search (or
/// carry no ST), and its LOCATION must be an IP literal equal to the datagram source.
///
/// # Errors
/// [`CoreError::ProtocolError`] for unparsable datagrams, [`CoreError::InvalidEndpoint`] for
/// policy violations.
pub fn accept_datagram(
    policy: &EndpointPolicy,
    source: SocketAddr,
    bytes: &[u8],
) -> Result<SsdpCandidate> {
    let text = std::str::from_utf8(bytes).map_err(|_| {
        CoreError::protocol(format!("non-UTF-8 SSDP datagram from {}", source.ip()))
    })?;
    let response = parse_ssdp_response(text).ok_or_else(|| {
        CoreError::protocol(format!(
            "SSDP datagram from {} has no LOCATION",
            source.ip()
        ))
    })?;
    if let Some(st) = &response.search_target {
        if !st.starts_with("urn:schemas-upnp-org:device:MediaRenderer:")
            && st != "ssdp:all"
            && !st.starts_with("uuid:")
        {
            return Err(CoreError::protocol(format!(
                "SSDP answer for unrelated target '{st}'"
            )));
        }
    }
    policy.check_peer_ip(source.ip())?;
    let origin = policy.validate_location(&response.location, Some(source.ip()))?;
    Ok(SsdpCandidate { origin, response })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn datagram(location: &str) -> String {
        format!(
            "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1200\r\nEXT:\r\nLOCATION: {location}\r\n\
             SERVER: Linux/3.14 UPnP/1.0 DLNADOC/1.50\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\
             USN: uuid:4c474e53-0001::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        )
    }

    #[test]
    fn msearch_format() {
        let m = build_msearch(9);
        assert!(m.starts_with("M-SEARCH * HTTP/1.1\r\n"));
        assert!(m.contains("HOST: 239.255.255.250:1900\r\n"));
        assert!(m.contains("MX: 5\r\n"));
        assert!(m.ends_with("\r\n\r\n"));
    }

    #[test]
    fn parses_headers_case_insensitively() {
        let p = parse_ssdp_response(&datagram("http://192.168.1.150:7676/smp_2_")).unwrap();
        assert_eq!(p.location, "http://192.168.1.150:7676/smp_2_");
        assert_eq!(p.udn.as_deref(), Some("uuid:4c474e53-0001"));
        assert_eq!(p.max_age_secs, 1200);
        let lower = parse_ssdp_response(
            "location: http://10.0.0.5:8080/d\r\ncache-control: max-age = 1\r\n",
        )
        .unwrap();
        assert_eq!(lower.max_age_secs, 5);
        assert!(parse_ssdp_response("ST: x\r\nUSN: uuid:a\r\n").is_none());
    }

    /// Regression (remediation: unchecked SSDP replies): LOCATION must match the datagram
    /// source.
    #[test]
    fn accept_requires_location_to_match_source() {
        let p = EndpointPolicy::strict();
        let src: SocketAddr = "192.168.1.45:1900".parse().unwrap();
        assert!(accept_datagram(
            &p,
            src,
            datagram("http://192.168.1.45:1073/d.xml").as_bytes()
        )
        .is_ok());
        let spoof = accept_datagram(&p, src, datagram("http://192.168.1.1:80/admin").as_bytes());
        assert!(
            matches!(spoof, Err(CoreError::InvalidEndpoint { .. })),
            "{spoof:?}"
        );
        let public = accept_datagram(&p, src, datagram("http://203.0.113.9/d.xml").as_bytes());
        assert!(matches!(public, Err(CoreError::InvalidEndpoint { .. })));
        let from_public: SocketAddr = "198.51.100.7:1900".parse().unwrap();
        assert!(accept_datagram(
            &p,
            from_public,
            datagram("http://198.51.100.7:1073/d").as_bytes()
        )
        .is_err());
    }

    #[test]
    fn accept_rejects_garbage_and_unrelated_targets() {
        let p = EndpointPolicy::strict();
        let src: SocketAddr = "192.168.1.45:1900".parse().unwrap();
        assert!(accept_datagram(&p, src, &[0xff, 0xfe, 0x00]).is_err());
        let other = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.45:80/x\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n";
        assert!(accept_datagram(&p, src, other.as_bytes()).is_err());
        let huge = format!("LOCATION: http://192.168.1.45/{}\r\n", "a".repeat(2000));
        assert!(accept_datagram(&p, src, huge.as_bytes()).is_err());
    }
}
