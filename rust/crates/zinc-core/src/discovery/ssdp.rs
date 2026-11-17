//! SSDP (Simple Service Discovery Protocol) parsing and request generation

/// Standard SSDP IPv4 multicast address and port.
pub const SSDP_MULTICAST_ADDR: &str = "239.255.255.250:1900";

/// Standard UPnP MediaRenderer device search target.
pub const MEDIA_RENDERER_ST: &str = "urn:schemas-upnp-org:device:MediaRenderer:1";

/// Default cache control expiration duration in seconds if unspecified by device.
pub const DEFAULT_CACHE_MAX_AGE_SECS: u64 = 1800;

/// Generates a compliant SSDP M-SEARCH multicast datagram for MediaRenderers.
pub fn build_msearch(mx_secs: u32) -> String {
    let mx = mx_secs.clamp(1, 5);
    format!(
        "M-SEARCH * HTTP/1.1\r\n\
         HOST: {SSDP_MULTICAST_ADDR}\r\n\
         MAN: \"ssdp:discover\"\r\n\
         MX: {mx}\r\n\
         ST: {MEDIA_RENDERER_ST}\r\n\
         \r\n"
    )
}

/// Parsed SSDP response headers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SsdpResponse {
    /// URL to device description XML (from `LOCATION`).
    pub location: String,
    /// Search Target or Notification Type (from `ST` or `NT`).
    pub search_target: Option<String>,
    /// Unique Service Name (from `USN`).
    pub usn: Option<String>,
    /// Extracted device UDN from USN.
    pub udn: Option<String>,
    /// Cache lifetime in seconds (from `CACHE-CONTROL: max-age=...`).
    pub max_age_secs: u64,
    /// Server identification string (from `SERVER`).
    pub server: Option<String>,
}

/// Parses a raw SSDP datagram (response or notification) safely.
///
/// Bounded and tolerant of malformed input, case-insensitive headers,
/// leading status lines, and trailing whitespace.
pub fn parse_ssdp_response(raw_packet: &str) -> Option<SsdpResponse> {
    let mut location: Option<String> = None;
    let mut search_target: Option<String> = None;
    let mut usn: Option<String> = None;
    let mut server: Option<String> = None;
    let mut max_age_secs = DEFAULT_CACHE_MAX_AGE_SECS;

    for line in raw_packet.lines() {
        let line = line.trim();
        if line.is_empty() {
            continue;
        }

        // Must split only on the first colon to avoid breaking URLs (e.g. http://...)
        let Some((key, value)) = line.split_once(':') else {
            continue;
        };

        let key = key.trim().to_ascii_uppercase();
        let value = value.trim();

        match key.as_str() {
            "LOCATION" => {
                if !value.is_empty() {
                    location = Some(value.to_string());
                }
            }
            "ST" | "NT" => {
                if !value.is_empty() {
                    search_target = Some(value.to_string());
                }
            }
            "USN" => {
                if !value.is_empty() {
                    usn = Some(value.to_string());
                }
            }
            "SERVER" => {
                if !value.is_empty() {
                    server = Some(value.to_string());
                }
            }
            "CACHE-CONTROL" => {
                if let Some(parsed_age) = parse_cache_control_max_age(value) {
                    max_age_secs = parsed_age;
                }
            }
            _ => {}
        }
    }

    let location = location?;

    // Extract UDN from USN if available (e.g. "uuid:1234::urn:schemas-upnp-org:...")
    let udn = usn.as_ref().map(|u| extract_udn_from_usn(u));

    Some(SsdpResponse {
        location,
        search_target,
        usn,
        udn,
        max_age_secs,
        server,
    })
}

/// Parses the `max-age` directive from a `Cache-Control` header value.
pub fn parse_cache_control_max_age(header_val: &str) -> Option<u64> {
    for part in header_val.split(',') {
        let part = part.trim();
        if let Some((k, v)) = part.split_once('=') {
            if k.trim().eq_ignore_ascii_case("max-age") {
                if let Ok(secs) = v.trim().parse::<u64>() {
                    // Bound to reasonable limits: between 5 seconds and 7 days
                    return Some(secs.clamp(5, 604800));
                }
            }
        }
    }
    None
}

/// Extracts the clean UDN identifier from a UPnP USN string.
/// Example: `"uuid:9f9ec264-b892-4f0e-8c01-768822002233::urn:schemas-upnp-org:device:MediaRenderer:1"`
/// returns `"uuid:9f9ec264-b892-4f0e-8c01-768822002233"`.
pub fn extract_udn_from_usn(usn: &str) -> String {
    let clean = usn.trim();
    if let Some((udn_part, _)) = clean.split_once("::") {
        udn_part.trim().to_string()
    } else {
        clean.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_build_msearch() {
        let msg = build_msearch(3);
        assert!(msg.starts_with("M-SEARCH * HTTP/1.1\r\n"));
        assert!(msg.contains("HOST: 239.255.255.250:1900\r\n"));
        assert!(msg.contains("MAN: \"ssdp:discover\"\r\n"));
        assert!(msg.contains("MX: 3\r\n"));
        assert!(msg.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"));
        assert!(msg.ends_with("\r\n\r\n"));
    }

    #[test]
    fn test_parse_valid_ssdp_response() {
        let packet = "HTTP/1.1 200 OK\r\n\
            CACHE-CONTROL: max-age=1200\r\n\
            DATE: Mon, 17 Nov 2026 12:00:00 GMT\r\n\
            EXT:\r\n\
            LOCATION: http://192.168.1.150:7676/smp_2_\r\n\
            SERVER: Linux/3.14 UPnP/1.0 DLNADOC/1.50 ZincRenderer/1.0\r\n\
            ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\
            USN: uuid:4c474e53-4d45-524f-0000-000000000001::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\
            \r\n";

        let parsed = parse_ssdp_response(packet).expect("Should parse valid packet");
        assert_eq!(parsed.location, "http://192.168.1.150:7676/smp_2_");
        assert_eq!(
            parsed.search_target.as_deref(),
            Some("urn:schemas-upnp-org:device:MediaRenderer:1")
        );
        assert_eq!(
            parsed.udn.as_deref(),
            Some("uuid:4c474e53-4d45-524f-0000-000000000001")
        );
        assert_eq!(parsed.max_age_secs, 1200);
        assert!(parsed.server.unwrap().contains("ZincRenderer"));
    }

    #[test]
    fn test_parse_ssdp_missing_location() {
        let packet = "HTTP/1.1 200 OK\r\n\
            ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\
            USN: uuid:test\r\n";
        assert!(parse_ssdp_response(packet).is_none());
    }

    #[test]
    fn test_parse_ssdp_case_insensitivity() {
        let packet = "HTTP/1.1 200 OK\r\n\
            location: http://10.0.0.5:8080/desc.xml\r\n\
            cache-control: max-age = 900\r\n\
            usn: uuid:simple-udn\r\n";

        let parsed = parse_ssdp_response(packet).expect("Should parse lowercase headers");
        assert_eq!(parsed.location, "http://10.0.0.5:8080/desc.xml");
        assert_eq!(parsed.max_age_secs, 900);
        assert_eq!(parsed.udn.as_deref(), Some("uuid:simple-udn"));
    }

    #[test]
    fn test_extract_udn_from_usn() {
        assert_eq!(
            extract_udn_from_usn("uuid:12345-67890::urn:schemas-upnp-org:service:AVTransport:1"),
            "uuid:12345-67890"
        );
        assert_eq!(
            extract_udn_from_usn("uuid:standalone-device-id"),
            "uuid:standalone-device-id"
        );
    }

    #[test]
    fn test_parse_cache_control_bounds() {
        assert_eq!(parse_cache_control_max_age("max-age=3600"), Some(3600));
        assert_eq!(
            parse_cache_control_max_age("public, max-age=1800"),
            Some(1800)
        );
        assert_eq!(parse_cache_control_max_age("max-age=1"), Some(5)); // Clamped to min 5
        assert_eq!(parse_cache_control_max_age("no-cache"), None);
    }
}
