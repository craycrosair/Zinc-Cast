//! UPnP Device Description XML parsing and service resolution

use crate::error::{DlnaCoreError, Result};
use quick_xml::events::Event;
use quick_xml::Reader;
use url::Url;

/// Standard UPnP service URNs.
pub const UPNP_AV_TRANSPORT_SERVICE: &str = "urn:schemas-upnp-org:service:AVTransport:1";
pub const UPNP_RENDERING_CONTROL_SERVICE: &str = "urn:schemas-upnp-org:service:RenderingControl:1";
pub const UPNP_CONNECTION_MANAGER_SERVICE: &str =
    "urn:schemas-upnp-org:service:ConnectionManager:1";

/// Parsed device description metadata.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedDeviceDescription {
    pub udn: String,
    pub friendly_name: String,
    pub manufacturer: String,
    pub model_name: String,
    pub av_transport_control_url: Option<String>,
    pub av_transport_event_url: Option<String>,
    pub rendering_control_url: Option<String>,
    pub connection_manager_url: Option<String>,
}

/// Resolves a potentially relative URL against a base URL according to UPnP 1.0 rules.
///
/// Rules:
/// 1. If `target` is already absolute (has scheme http/https), return it unchanged.
/// 2. If `target` starts with `/`, join against the scheme + host + port of `base_url`.
/// 3. Otherwise, join relative to the path directory of `base_url`.
pub fn resolve_relative_url(base_url: &str, target: &str) -> String {
    let target = target.trim();
    if target.starts_with("http://") || target.starts_with("https://") {
        return target.to_string();
    }

    if let Ok(base) = Url::parse(base_url) {
        if target.starts_with('/') {
            // Absolute path on the base host
            let mut resolved = base.clone();
            resolved.set_path(target);
            resolved.set_query(None);
            resolved.set_fragment(None);
            return resolved.to_string();
        } else if let Ok(joined) = base.join(target) {
            return joined.to_string();
        }
    }

    // Fallback if URL parsing failed
    let base_trimmed = base_url.trim_end_matches('/');
    let target_trimmed = target.trim_start_matches('/');
    format!("{base_trimmed}/{target_trimmed}")
}

/// Helper to safely decode and unescape text from a quick-xml BytesText event.
fn decode_text(t: &quick_xml::events::BytesText<'_>) -> String {
    let decoded = t.decode().unwrap_or_default();
    quick_xml::escape::unescape(&decoded)
        .map(|s| s.into_owned())
        .unwrap_or_default()
}

/// Parses a UPnP device description XML string with XXE protection and robust service extraction.
pub fn parse_device_description(
    xml_content: &str,
    location_url: &str,
) -> Result<ParsedDeviceDescription> {
    // XXE Defense: UPnP device description documents do not require DTDs or external entities.
    // If <!DOCTYPE is detected, reject to prevent entity expansion / SSRF attacks.
    if xml_content.contains("<!DOCTYPE") || xml_content.contains("<!ENTITY") {
        return Err(DlnaCoreError::XmlError(
            "Security rejection: DOCTYPE and ENTITY declarations are forbidden".to_string(),
        ));
    }

    let mut reader = Reader::from_str(xml_content);
    reader.config_mut().trim_text(true);
    let mut buf = Vec::new();

    let mut url_base: Option<String> = None;
    let mut friendly_name = String::new();
    let mut manufacturer = String::new();
    let mut model_name = String::new();
    let mut udn = String::new();

    let mut av_transport_control_url: Option<String> = None;
    let mut av_transport_event_url: Option<String> = None;
    let mut rendering_control_url: Option<String> = None;
    let mut connection_manager_url: Option<String> = None;

    let mut current_tag = String::new();
    let mut in_service = false;
    let mut service_type = String::new();
    let mut control_url = String::new();
    let mut event_sub_url = String::new();

    loop {
        buf.clear();
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(ref e)) => {
                let name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                let local_name = name
                    .rsplit(':')
                    .next()
                    .unwrap_or(&name)
                    .to_ascii_lowercase();

                if local_name == "service" {
                    in_service = true;
                    service_type.clear();
                    control_url.clear();
                    event_sub_url.clear();
                }
                current_tag = local_name;
            }
            Ok(Event::End(ref e)) => {
                let name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                let local_name = name
                    .rsplit(':')
                    .next()
                    .unwrap_or(&name)
                    .to_ascii_lowercase();

                if local_name == "service" && in_service {
                    let effective_base = url_base.as_deref().unwrap_or(location_url);

                    if service_type.contains(":service:AVTransport:") {
                        if !control_url.is_empty() {
                            av_transport_control_url =
                                Some(resolve_relative_url(effective_base, &control_url));
                        }
                        if !event_sub_url.is_empty() {
                            av_transport_event_url =
                                Some(resolve_relative_url(effective_base, &event_sub_url));
                        }
                    } else if service_type.contains(":service:RenderingControl:")
                        && !control_url.is_empty()
                    {
                        rendering_control_url =
                            Some(resolve_relative_url(effective_base, &control_url));
                    } else if service_type.contains(":service:ConnectionManager:")
                        && !control_url.is_empty()
                    {
                        connection_manager_url =
                            Some(resolve_relative_url(effective_base, &control_url));
                    }
                    in_service = false;
                }
                current_tag.clear();
            }
            Ok(Event::Text(ref t)) => {
                let text = decode_text(t).trim().to_string();

                if text.is_empty() {
                    continue;
                }

                if in_service {
                    match current_tag.as_str() {
                        "servicetype" => service_type = text,
                        "controlurl" => control_url = text,
                        "eventsuburl" => event_sub_url = text,
                        _ => {}
                    }
                } else {
                    match current_tag.as_str() {
                        "urlbase" => url_base = Some(text),
                        "friendlyname" if friendly_name.is_empty() => friendly_name = text,
                        "manufacturer" if manufacturer.is_empty() => manufacturer = text,
                        "modelname" if model_name.is_empty() => model_name = text,
                        "udn" if udn.is_empty() => udn = text,
                        _ => {}
                    }
                }
            }
            Ok(Event::Eof) => break,
            Ok(_) => {}
            Err(e) => return Err(DlnaCoreError::XmlError(format!("XML parse error: {e}"))),
        }
    }

    if udn.is_empty() {
        udn = format!("uuid:generated-{}", location_url.replace('/', "_"));
    }
    if friendly_name.is_empty() {
        friendly_name = "DLNA MediaRenderer".to_string();
    }

    Ok(ParsedDeviceDescription {
        udn,
        friendly_name,
        manufacturer,
        model_name,
        av_transport_control_url,
        av_transport_event_url,
        rendering_control_url,
        connection_manager_url,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE_DEVICE_XML: &str = r#"<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion>
    <major>1</major>
    <minor>0</minor>
  </specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>Living Room Smart TV</friendlyName>
    <manufacturer>LG Electronics</manufacturer>
    <modelName>OLED55C2</modelName>
    <UDN>uuid:01234567-89ab-cdef-0123-456789abcdef</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <controlURL>/upnp/control/AVTransport1</controlURL>
        <eventSubURL>/upnp/event/AVTransport1</eventSubURL>
        <SCPDURL>/avt.xml</SCPDURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <controlURL>/upnp/control/RenderingControl1</controlURL>
        <eventSubURL>/upnp/event/RenderingControl1</eventSubURL>
        <SCPDURL>/rc.xml</SCPDURL>
      </service>
    </serviceList>
  </device>
</root>"#;

    #[test]
    fn test_parse_sample_device_description() {
        let location = "http://192.168.1.100:8080/description.xml";
        let parsed = parse_device_description(SAMPLE_DEVICE_XML, location).unwrap();

        assert_eq!(parsed.udn, "uuid:01234567-89ab-cdef-0123-456789abcdef");
        assert_eq!(parsed.friendly_name, "Living Room Smart TV");
        assert_eq!(parsed.manufacturer, "LG Electronics");
        assert_eq!(parsed.model_name, "OLED55C2");
        assert_eq!(
            parsed.av_transport_control_url.as_deref(),
            Some("http://192.168.1.100:8080/upnp/control/AVTransport1")
        );
        assert_eq!(
            parsed.av_transport_event_url.as_deref(),
            Some("http://192.168.1.100:8080/upnp/event/AVTransport1")
        );
        assert_eq!(
            parsed.rendering_control_url.as_deref(),
            Some("http://192.168.1.100:8080/upnp/control/RenderingControl1")
        );
    }

    #[test]
    fn test_resolve_relative_url_absolute() {
        let base = "http://192.168.1.100:8080/desc.xml";
        let target = "http://other-host:9090/control";
        assert_eq!(resolve_relative_url(base, target), target);
    }

    #[test]
    fn test_resolve_relative_url_root_relative() {
        let base = "http://192.168.1.100:8080/deep/path/desc.xml";
        let target = "/control/avt";
        assert_eq!(
            resolve_relative_url(base, target),
            "http://192.168.1.100:8080/control/avt"
        );
    }

    #[test]
    fn test_resolve_relative_url_directory_relative() {
        let base = "http://192.168.1.100:8080/deep/path/desc.xml";
        let target = "control/avt";
        assert_eq!(
            resolve_relative_url(base, target),
            "http://192.168.1.100:8080/deep/path/control/avt"
        );
    }

    #[test]
    fn test_xxe_protection() {
        let malicious_xml = r#"<?xml version="1.0"?>
        <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
        <root><device><friendlyName>&xxe;</friendlyName></device></root>"#;

        let result = parse_device_description(malicious_xml, "http://10.0.0.1/desc.xml");
        assert!(result.is_err());
        let err = result.unwrap_err();
        assert!(err
            .to_string()
            .contains("DOCTYPE and ENTITY declarations are forbidden"));
    }
}
