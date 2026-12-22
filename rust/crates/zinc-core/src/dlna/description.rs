//! UPnP device description parsing, identity validation and policy-checked service resolution.

use super::xmltext::TextBuf;
use crate::error::{CoreError, Result};
use crate::net::{EndpointPolicy, TrustedOrigin};
use quick_xml::events::Event;
use quick_xml::Reader;
use url::Url;

const MAX_UDN_CHARS: usize = 128;
const MAX_DISPLAY_CHARS: usize = 128;
const MAX_DEVICES: usize = 16;
const MAX_SERVICES: usize = 64;

/// One `<device>` element (root or embedded).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DeviceElement {
    pub device_type: String,
    pub udn: String,
    pub friendly_name: String,
    pub manufacturer: String,
    pub model_name: String,
}

/// One `<service>` entry, URLs still unresolved.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ServiceElement {
    pub service_type: String,
    pub control_url: String,
    pub event_sub_url: String,
    pub scpd_url: String,
}

/// Raw parse result.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedDescription {
    pub url_base: Option<String>,
    /// Devices in document order; index 0 is the root device.
    pub devices: Vec<DeviceElement>,
    pub services: Vec<ServiceElement>,
}

/// Parses a description document. DTDs are refused. `quick-xml` never resolves external or
/// custom entities, and this check is structural (the `DocType` event), not a text search.
///
/// # Errors
/// [`CoreError::ProtocolError`] for malformed XML, a DOCTYPE, or too many devices/services.
pub fn parse_description(xml: &str) -> Result<ParsedDescription> {
    let mut reader = Reader::from_str(xml);
    let mut out = ParsedDescription::default();
    let mut text = TextBuf::default();
    let mut path: Vec<String> = Vec::new();
    let mut device_stack: Vec<DeviceElement> = Vec::new();
    let mut service: Option<ServiceElement> = None;

    loop {
        match reader
            .read_event()
            .map_err(|e| CoreError::protocol(format!("malformed device description: {e}")))?
        {
            Event::DocType(_) => {
                return Err(CoreError::protocol(
                    "DOCTYPE is not allowed in device descriptions",
                ));
            }
            Event::Start(e) => {
                if let Some(t) = text.take() {
                    apply_text(&path, t, service.as_mut(), &mut device_stack, &mut out);
                }
                let local = String::from_utf8_lossy(e.local_name().as_ref()).into_owned();
                match local.as_str() {
                    "device" => {
                        if out.devices.len() + device_stack.len() >= MAX_DEVICES {
                            return Err(CoreError::protocol("too many embedded devices"));
                        }
                        device_stack.push(DeviceElement::default());
                    }
                    "service" if path.last().is_some_and(|p| p == "serviceList") => {
                        if out.services.len() >= MAX_SERVICES {
                            return Err(CoreError::protocol("too many services"));
                        }
                        service = Some(ServiceElement::default());
                    }
                    _ => {}
                }
                path.push(local);
            }
            Event::End(_) => {
                if let Some(t) = text.take() {
                    apply_text(&path, t, service.as_mut(), &mut device_stack, &mut out);
                }
                if let Some(local) = path.pop() {
                    match local.as_str() {
                        "device" => {
                            if let Some(d) = device_stack.pop() {
                                // Keep document order with the root first: the root closes last,
                                // so embedded devices are inserted after it.
                                if device_stack.is_empty() {
                                    out.devices.insert(0, d);
                                } else {
                                    out.devices.push(d);
                                }
                            }
                        }
                        "service" => {
                            if let Some(s) = service.take() {
                                out.services.push(s);
                            }
                        }
                        _ => {}
                    }
                }
            }
            Event::Text(t) => text.push_text(&t)?,
            Event::CData(c) => text.push_cdata(&c)?,
            Event::GeneralRef(r) => text.push_ref(&r)?,
            Event::Eof => break,
            _ => {}
        }
    }
    if out.devices.is_empty() {
        return Err(CoreError::protocol("device description has no <device>"));
    }
    Ok(out)
}

/// Assigns an element's complete text according to its position in the document.
fn apply_text(
    path: &[String],
    text: String,
    service: Option<&mut ServiceElement>,
    device_stack: &mut [DeviceElement],
    out: &mut ParsedDescription,
) {
    let leaf = path.last().map_or("", String::as_str);
    let parent = path.len().checked_sub(2).map_or("", |i| path[i].as_str());
    if parent == "service" {
        if let Some(s) = service {
            match leaf {
                "serviceType" => s.service_type = text,
                "controlURL" => s.control_url = text,
                "eventSubURL" => s.event_sub_url = text,
                "SCPDURL" => s.scpd_url = text,
                _ => {}
            }
        }
    } else if parent == "device" {
        if let Some(d) = device_stack.last_mut() {
            match leaf {
                "deviceType" => d.device_type = text,
                "UDN" => d.udn = text,
                "friendlyName" => d.friendly_name = text,
                "manufacturer" => d.manufacturer = text,
                "modelName" => d.model_name = text,
                _ => {}
            }
        }
    } else if leaf == "URLBase" && parent == "root" {
        out.url_base = Some(text);
    }
}

/// Validates a UPnP UDN (`uuid:` followed by a bounded set of identifier characters).
///
/// # Errors
/// [`CoreError::InvalidDevice`] if the UDN is missing or malformed.
pub fn validate_udn(raw: &str) -> Result<String> {
    let udn = raw.trim();
    let ok_prefix = udn.len() > 5 && udn[..5].eq_ignore_ascii_case("uuid:");
    let ok_len = udn.chars().count() <= MAX_UDN_CHARS;
    let ok_chars = udn
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.' | ':'));
    if ok_prefix && ok_len && ok_chars {
        Ok(format!("uuid:{}", &udn[5..]))
    } else {
        Err(CoreError::device(format!(
            "invalid UDN '{}'",
            udn.chars().take(40).collect::<String>()
        )))
    }
}

/// Removes control characters and bounds length for display strings from the network.
#[must_use]
pub fn sanitize_display(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_control())
        .take(MAX_DISPLAY_CHARS)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Policy-validated control endpoints of a renderer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DlnaEndpoints {
    pub av_transport_control: Url,
    pub av_transport_event: Option<Url>,
    pub rendering_control: Option<Url>,
    pub rendering_control_event: Option<Url>,
    /// RenderingControl service description (declares the volume range, DL-05).
    pub rendering_control_scpd: Option<Url>,
    pub connection_manager: Option<Url>,
}

/// A renderer whose identity and endpoints passed validation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ValidatedRenderer {
    pub udn: String,
    pub friendly_name: String,
    pub manufacturer: String,
    pub model_name: String,
    pub endpoints: DlnaEndpoints,
}

/// Turns a parsed description into a validated renderer.
///
/// * Identity: the MediaRenderer device (embedded or root) supplies the UDN and names. If the
///   SSDP `USN` carried a UDN, it must belong to one of the description's devices.
/// * Endpoints: every service URL is resolved against `URLBase` (or the LOCATION) and must
///   pass [`EndpointPolicy::validate_service_url`]. A rejected AVTransport URL makes the whole
///   device invalid. Rejected optional services are dropped and logged.
///
/// # Errors
/// [`CoreError::InvalidDevice`] for identity problems or a missing AVTransport;
/// [`CoreError::InvalidEndpoint`] when AVTransport resolves outside the origin.
pub fn validate_renderer(
    policy: &EndpointPolicy,
    origin: &TrustedOrigin,
    parsed: &ParsedDescription,
    ssdp_udn: Option<&str>,
) -> Result<ValidatedRenderer> {
    let renderer_dev = parsed
        .devices
        .iter()
        .find(|d| d.device_type.contains(":device:MediaRenderer:"))
        .unwrap_or(&parsed.devices[0]);
    let udn = validate_udn(&renderer_dev.udn)?;
    if let Some(ssdp_udn) = ssdp_udn {
        let ssdp_udn = validate_udn(ssdp_udn)?;
        let known = parsed
            .devices
            .iter()
            .filter_map(|d| validate_udn(&d.udn).ok())
            .any(|u| u.eq_ignore_ascii_case(&ssdp_udn));
        if !known {
            return Err(CoreError::device(format!(
                "SSDP USN {ssdp_udn} does not match any device in the description"
            )));
        }
    }

    // URLBase is itself untrusted: resolved service URLs are validated, so a foreign URLBase
    // only makes the services fail validation.
    let base = match &parsed.url_base {
        Some(b) => Url::parse(b).unwrap_or_else(|_| origin.location().clone()),
        None => origin.location().clone(),
    };
    let resolve = |raw: &str| -> Option<Result<Url>> {
        let raw = raw.trim();
        if raw.is_empty() {
            return None;
        }
        Some(
            base.join(raw)
                .map_err(|e| CoreError::endpoint(format!("unresolvable service URL: {e}")))
                .and_then(|u| policy.validate_service_url(origin, &u)),
        )
    };

    let mut avt: Option<Result<Url>> = None;
    let mut avt_event = None;
    let mut rc = None;
    let mut rc_event = None;
    let mut rc_scpd = None;
    let mut cm = None;
    for s in &parsed.services {
        if s.service_type.contains(":service:AVTransport:") && avt.is_none() {
            avt = resolve(&s.control_url);
            avt_event = resolve(&s.event_sub_url).and_then(|r| log_drop("AVTransport event", r));
        } else if s.service_type.contains(":service:RenderingControl:") && rc.is_none() {
            rc = resolve(&s.control_url).and_then(|r| log_drop("RenderingControl", r));
            rc_event =
                resolve(&s.event_sub_url).and_then(|r| log_drop("RenderingControl event", r));
            rc_scpd = resolve(&s.scpd_url).and_then(|r| log_drop("RenderingControl SCPD", r));
        } else if s.service_type.contains(":service:ConnectionManager:") && cm.is_none() {
            cm = resolve(&s.control_url).and_then(|r| log_drop("ConnectionManager", r));
        }
    }
    let av_transport_control = match avt {
        Some(r) => r?,
        None => {
            return Err(CoreError::device(format!(
                "{udn} exposes no AVTransport service"
            )));
        }
    };

    Ok(ValidatedRenderer {
        friendly_name: {
            let n = sanitize_display(&renderer_dev.friendly_name);
            if n.is_empty() {
                "DLNA renderer".to_string()
            } else {
                n
            }
        },
        manufacturer: sanitize_display(&renderer_dev.manufacturer),
        model_name: sanitize_display(&renderer_dev.model_name),
        udn,
        endpoints: DlnaEndpoints {
            av_transport_control,
            av_transport_event: avt_event,
            rendering_control: rc,
            rendering_control_event: rc_event,
            rendering_control_scpd: rc_scpd,
            connection_manager: cm,
        },
    })
}

fn log_drop(what: &str, r: Result<Url>) -> Option<Url> {
    match r {
        Ok(u) => Some(u),
        Err(e) => {
            log::warn!("[dlna] dropping {what} endpoint: {e}");
            None
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::IpAddr;

    fn origin(loc: &str) -> TrustedOrigin {
        let ip: IpAddr = Url::parse(loc)
            .unwrap()
            .host_str()
            .unwrap()
            .parse()
            .unwrap();
        EndpointPolicy::strict()
            .validate_location(loc, Some(ip))
            .unwrap()
    }

    fn doc(url_base: &str, avt_ctl: &str) -> String {
        format!(
            r#"<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">{url_base}
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>Living Room&#x7; TV</friendlyName>
    <manufacturer>LG Electronics</manufacturer>
    <modelName>OLED55C2</modelName>
    <UDN>uuid:01234567-89ab-cdef-0123-456789abcdef</UDN>
    <serviceList>
      <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <controlURL>{avt_ctl}</controlURL><eventSubURL>/upnp/event/AVTransport1</eventSubURL></service>
      <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <controlURL>http://203.0.113.9/rc</controlURL></service>
      <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <controlURL>cm/control</controlURL></service>
    </serviceList>
  </device>
</root>"#
        )
    }

    #[test]
    fn resolves_relative_urls_and_drops_foreign_optional_service() {
        let o = origin("http://192.168.1.100:8080/dev/description.xml");
        let p = parse_description(&doc("", "/upnp/control/AVTransport1")).unwrap();
        let r = validate_renderer(
            &EndpointPolicy::strict(),
            &o,
            &p,
            Some("uuid:01234567-89ab-cdef-0123-456789abcdef"),
        )
        .unwrap();
        assert_eq!(
            r.endpoints.av_transport_control.as_str(),
            "http://192.168.1.100:8080/upnp/control/AVTransport1"
        );
        assert_eq!(
            r.endpoints.connection_manager.unwrap().as_str(),
            "http://192.168.1.100:8080/dev/cm/control"
        );
        assert!(
            r.endpoints.rendering_control.is_none(),
            "foreign RenderingControl must be dropped"
        );
        assert_eq!(
            r.friendly_name, "Living Room TV",
            "control characters are stripped"
        );
    }

    /// Regression (remediation F-03, review probe P2): AVTransport on a foreign host.
    #[test]
    fn rejects_avtransport_on_unrelated_public_host() {
        let o = origin("http://192.168.1.45:1073/desc.xml");
        let p = parse_description(&doc("", "http://203.0.113.9:80/evil")).unwrap();
        let e = validate_renderer(&EndpointPolicy::strict(), &o, &p, None).unwrap_err();
        assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    }

    /// Regression (remediation F-03): `URLBase` pointing at an unrelated host.
    #[test]
    fn rejects_url_base_pointing_to_unrelated_host() {
        let o = origin("http://192.168.1.45:1073/desc.xml");
        let p =
            parse_description(&doc("<URLBase>http://192.168.1.99:80/</URLBase>", "/ctl")).unwrap();
        assert_eq!(p.url_base.as_deref(), Some("http://192.168.1.99:80/"));
        let e = validate_renderer(&EndpointPolicy::strict(), &o, &p, None).unwrap_err();
        assert!(matches!(e, CoreError::InvalidEndpoint { .. }), "{e}");
    }

    #[test]
    fn usn_must_match_a_described_device() {
        let o = origin("http://192.168.1.45:1073/desc.xml");
        let p = parse_description(&doc("", "/ctl")).unwrap();
        let e = validate_renderer(&EndpointPolicy::strict(), &o, &p, Some("uuid:someone-else"))
            .unwrap_err();
        assert!(matches!(e, CoreError::InvalidDevice { .. }));
    }

    #[test]
    fn embedded_media_renderer_supplies_identity() {
        let xml = r#"<root><device><deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType><UDN>uuid:root-1</UDN><friendlyName>Root</friendlyName>
            <deviceList><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><UDN>uuid:mr-1</UDN><friendlyName>Renderer</friendlyName>
            <serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/avt</controlURL></service></serviceList>
            </device></deviceList></device></root>"#;
        let p = parse_description(xml).unwrap();
        assert_eq!(p.devices[0].udn, "uuid:root-1");
        let r = validate_renderer(
            &EndpointPolicy::strict(),
            &origin("http://10.1.1.2:49152/d.xml"),
            &p,
            Some("uuid:mr-1"),
        )
        .unwrap();
        assert_eq!(r.udn, "uuid:mr-1");
        assert_eq!(r.friendly_name, "Renderer");
    }

    #[test]
    fn rejects_doctype_missing_udn_and_missing_avtransport() {
        let xxe = r#"<?xml version="1.0"?><!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]><root><device><UDN>&xxe;</UDN></device></root>"#;
        assert!(parse_description(xxe).is_err());
        let no_udn = "<root><device><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/a</controlURL></service></serviceList></device></root>";
        let p = parse_description(no_udn).unwrap();
        let o = origin("http://10.1.1.2:49152/d.xml");
        assert!(matches!(
            validate_renderer(&EndpointPolicy::strict(), &o, &p, None),
            Err(CoreError::InvalidDevice { .. })
        ));
        let no_avt = "<root><device><UDN>uuid:x1</UDN></device></root>";
        let p = parse_description(no_avt).unwrap();
        assert!(matches!(
            validate_renderer(&EndpointPolicy::strict(), &o, &p, None),
            Err(CoreError::InvalidDevice { .. })
        ));
    }

    #[test]
    fn udn_validation() {
        assert_eq!(validate_udn(" UUID:abc-123 ").unwrap(), "uuid:abc-123");
        for bad in [
            "",
            "abc",
            "uuid:",
            "uuid:a b",
            "uuid:<x>",
            &format!("uuid:{}", "a".repeat(200)),
        ] {
            assert!(validate_udn(bad).is_err(), "{bad}");
        }
    }
}
