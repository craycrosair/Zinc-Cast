//! SOAP AVTransport and RenderingControl client implementation

use crate::dlna::types::{format_upnp_duration, parse_upnp_duration, PositionInfo, TransportInfo};
use crate::error::{DlnaCoreError, Result};
use crate::media::escape_xml;
use quick_xml::events::Event;
use quick_xml::Reader;
use std::time::Duration;

pub const AV_TRANSPORT_URN: &str = "urn:schemas-upnp-org:service:AVTransport:1";
pub const RENDERING_CONTROL_URN: &str = "urn:schemas-upnp-org:service:RenderingControl:1";
const USER_AGENT: &str = "ZincCast/0.1.0 DLNADOC/1.50";

/// Constructs a standard UPnP SOAP 1.1 Envelope wrapping the action body.
pub fn build_soap_envelope(body: &str) -> String {
    format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\
         <s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" \
                     s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\
             <s:Body>{body}</s:Body>\
         </s:Envelope>"
    )
}

/// Generates the SOAP XML payload for `SetAVTransportURI`.
pub fn build_set_av_transport_uri_payload(media_url: &str, didl_metadata: &str) -> String {
    let escaped_url = escape_xml(media_url);
    let escaped_didl = escape_xml(didl_metadata);

    format!(
        "<u:SetAVTransportURI xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
            <CurrentURI>{escaped_url}</CurrentURI>\
            <CurrentURIMetaData>{escaped_didl}</CurrentURIMetaData>\
         </u:SetAVTransportURI>"
    )
}

/// Generates the SOAP XML payload for `Play`.
pub fn build_play_payload() -> String {
    format!(
        "<u:Play xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
            <Speed>1</Speed>\
         </u:Play>"
    )
}

/// Generates the SOAP XML payload for `Pause`.
pub fn build_pause_payload() -> String {
    format!(
        "<u:Pause xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
         </u:Pause>"
    )
}

/// Generates the SOAP XML payload for `Stop`.
pub fn build_stop_payload() -> String {
    format!(
        "<u:Stop xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
         </u:Stop>"
    )
}

/// Generates the SOAP XML payload for `Seek`.
pub fn build_seek_payload(target: Duration) -> String {
    let target_str = format_upnp_duration(target);
    format!(
        "<u:Seek xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
            <Unit>REL_TIME</Unit>\
            <Target>{target_str}</Target>\
         </u:Seek>"
    )
}

/// Generates the SOAP XML payload for `GetTransportInfo`.
pub fn build_get_transport_info_payload() -> String {
    format!(
        "<u:GetTransportInfo xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
         </u:GetTransportInfo>"
    )
}

/// Generates the SOAP XML payload for `GetPositionInfo`.
pub fn build_get_position_info_payload() -> String {
    format!(
        "<u:GetPositionInfo xmlns:u=\"{AV_TRANSPORT_URN}\">\
            <InstanceID>0</InstanceID>\
         </u:GetPositionInfo>"
    )
}

/// Generates the SOAP XML payload for RenderingControl `GetVolume`.
pub fn build_get_volume_payload() -> String {
    format!(
        "<u:GetVolume xmlns:u=\"{RENDERING_CONTROL_URN}\">\
            <InstanceID>0</InstanceID>\
            <Channel>Master</Channel>\
         </u:GetVolume>"
    )
}

/// Generates the SOAP XML payload for RenderingControl `SetVolume`.
pub fn build_set_volume_payload(volume: u8) -> String {
    let vol = volume.min(100);
    format!(
        "<u:SetVolume xmlns:u=\"{RENDERING_CONTROL_URN}\">\
            <InstanceID>0</InstanceID>\
            <Channel>Master</Channel>\
            <DesiredVolume>{vol}</DesiredVolume>\
         </u:SetVolume>"
    )
}

/// Helper to safely decode and unescape text from a quick-xml BytesText event.
fn decode_text(t: &quick_xml::events::BytesText<'_>) -> String {
    let decoded = t.decode().unwrap_or_default();
    quick_xml::escape::unescape(&decoded)
        .map(|s| s.into_owned())
        .unwrap_or_default()
}

/// Extracts text within a given XML tag safely.
pub fn extract_xml_tag_value(xml: &str, tag_name: &str) -> Option<String> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(true);
    let mut buf = Vec::new();
    let mut in_target_tag = false;

    loop {
        buf.clear();
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(ref e)) => {
                let name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                let local = name.rsplit(':').next().unwrap_or(&name);
                if local.eq_ignore_ascii_case(tag_name) {
                    in_target_tag = true;
                }
            }
            Ok(Event::End(ref e)) => {
                let name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                let local = name.rsplit(':').next().unwrap_or(&name);
                if local.eq_ignore_ascii_case(tag_name) {
                    in_target_tag = false;
                }
            }
            Ok(Event::Text(ref t)) => {
                if in_target_tag {
                    let val = decode_text(t);
                    return Some(val.trim().to_string());
                }
            }
            Ok(Event::Eof) => break,
            Ok(_) => {}
            Err(_) => break,
        }
    }
    None
}

/// Parses a SOAP response for `GetTransportInfo`.
pub fn parse_get_transport_info_response(xml: &str) -> Result<TransportInfo> {
    if let Some(fault) = parse_soap_fault(xml) {
        return Err(DlnaCoreError::UpnpFault(fault));
    }

    let state = extract_xml_tag_value(xml, "CurrentTransportState")
        .unwrap_or_else(|| "UNKNOWN".to_string());
    let status =
        extract_xml_tag_value(xml, "CurrentTransportStatus").unwrap_or_else(|| "OK".to_string());
    let speed = extract_xml_tag_value(xml, "CurrentSpeed").unwrap_or_else(|| "1".to_string());

    Ok(TransportInfo {
        current_transport_state: state,
        current_transport_status: status,
        current_speed: speed,
    })
}

/// Parses a SOAP response for `GetPositionInfo`.
pub fn parse_get_position_info_response(xml: &str) -> Result<PositionInfo> {
    if let Some(fault) = parse_soap_fault(xml) {
        return Err(DlnaCoreError::UpnpFault(fault));
    }

    let track_str = extract_xml_tag_value(xml, "Track").unwrap_or_else(|| "1".to_string());
    let track = track_str.parse::<u32>().unwrap_or(1);

    let duration_str = extract_xml_tag_value(xml, "TrackDuration").unwrap_or_default();
    let track_duration = parse_upnp_duration(&duration_str);

    let rel_time_str = extract_xml_tag_value(xml, "RelTime").unwrap_or_default();
    let rel_time = parse_upnp_duration(&rel_time_str).unwrap_or(Duration::ZERO);

    let track_uri = extract_xml_tag_value(xml, "TrackURI");

    Ok(PositionInfo {
        track,
        track_duration,
        rel_time,
        track_uri,
    })
}

/// Checks and parses a UPnP SOAP Fault or ErrorCode block from response XML.
pub fn parse_soap_fault(xml: &str) -> Option<String> {
    if !xml.contains("Fault") && !xml.contains("UPnPError") {
        return None;
    }

    let error_code = extract_xml_tag_value(xml, "errorCode");
    let error_desc = extract_xml_tag_value(xml, "errorDescription");
    let fault_string = extract_xml_tag_value(xml, "faultstring");

    match (error_code, error_desc, fault_string) {
        (Some(code), Some(desc), _) => Some(format!("UPnP Error {code}: {desc}")),
        (Some(code), None, _) => Some(format!("UPnP Error {code}")),
        (None, _, Some(fault)) => Some(format!("SOAP Fault: {fault}")),
        _ => Some("Unknown UPnP SOAP Fault".to_string()),
    }
}

/// Dispatches an HTTP POST SOAP request to a renderer control endpoint.
pub async fn send_soap_action(
    http_client: &reqwest::Client,
    control_url: &str,
    service_urn: &str,
    action: &str,
    action_body: &str,
) -> Result<String> {
    let envelope = build_soap_envelope(action_body);
    let soap_action_header = format!("\"{service_urn}#{action}\"");

    let response = http_client
        .post(control_url)
        .header("Content-Type", "text/xml; charset=\"utf-8\"")
        .header("SOAPACTION", soap_action_header)
        .header("USER-AGENT", USER_AGENT)
        .body(envelope)
        .send()
        .await
        .map_err(|e| {
            if e.is_timeout() {
                DlnaCoreError::Timeout(Duration::from_secs(5))
            } else {
                DlnaCoreError::SoapActionError(action.to_string(), e.to_string())
            }
        })?;

    let status = response.status();
    let body_text = response.text().await.unwrap_or_default();

    if !status.is_success() {
        if let Some(fault) = parse_soap_fault(&body_text) {
            return Err(DlnaCoreError::UpnpFault(fault));
        }
        return Err(DlnaCoreError::SoapActionError(
            action.to_string(),
            format!("HTTP status {status}: {body_text}"),
        ));
    }

    Ok(body_text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_build_set_av_transport_uri_payload() {
        let uri = "http://example.com/movie.mp4?id=1&token=xyz";
        let didl = "<DIDL-Lite><item></item></DIDL-Lite>";
        let payload = build_set_av_transport_uri_payload(uri, didl);

        assert!(payload.contains("<InstanceID>0</InstanceID>"));
        assert!(payload.contains("http://example.com/movie.mp4?id=1&amp;token=xyz"));
        assert!(payload.contains("&lt;DIDL-Lite&gt;&lt;item&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;"));
        assert!(payload.contains(AV_TRANSPORT_URN));
    }

    #[test]
    fn test_build_play_pause_stop_seek() {
        let play = build_play_payload();
        assert!(play.contains("<Speed>1</Speed>"));

        let pause = build_pause_payload();
        assert!(pause.contains("<u:Pause"));

        let stop = build_stop_payload();
        assert!(stop.contains("<u:Stop"));

        let seek = build_seek_payload(Duration::from_secs(90));
        assert!(seek.contains("<Target>00:01:30</Target>"));
        assert!(seek.contains("<Unit>REL_TIME</Unit>"));
    }

    #[test]
    fn test_parse_get_transport_info_response() {
        let xml = r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
            <s:Body>
                <u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                    <CurrentTransportState>PLAYING</CurrentTransportState>
                    <CurrentTransportStatus>OK</CurrentTransportStatus>
                    <CurrentSpeed>1</CurrentSpeed>
                </u:GetTransportInfoResponse>
            </s:Body>
        </s:Envelope>"#;

        let info = parse_get_transport_info_response(xml).unwrap();
        assert_eq!(info.current_transport_state, "PLAYING");
        assert_eq!(info.current_transport_status, "OK");
        assert_eq!(info.current_speed, "1");
    }

    #[test]
    fn test_parse_get_position_info_response() {
        let xml = r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
            <s:Body>
                <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                    <Track>1</Track>
                    <TrackDuration>01:23:45</TrackDuration>
                    <TrackMetaData></TrackMetaData>
                    <TrackURI>http://test.lan/stream.mp4</TrackURI>
                    <RelTime>00:10:30</RelTime>
                    <AbsTime>00:10:30</RelTime>
                    <RelCount>2147483647</RelCount>
                    <AbsCount>2147483647</AbsCount>
                </u:GetPositionInfoResponse>
            </s:Body>
        </s:Envelope>"#;

        let pos = parse_get_position_info_response(xml).unwrap();
        assert_eq!(pos.track, 1);
        assert_eq!(pos.track_duration, Some(Duration::from_secs(5025)));
        assert_eq!(pos.rel_time, Duration::from_secs(630));
        assert_eq!(pos.track_uri.as_deref(), Some("http://test.lan/stream.mp4"));
    }

    #[test]
    fn test_parse_soap_fault() {
        let fault_xml = r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
            <s:Body>
                <s:Fault>
                    <faultcode>s:Client</faultcode>
                    <faultstring>UPnPError</faultstring>
                    <detail>
                        <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
                            <errorCode>701</errorCode>
                            <errorDescription>Transition not available</errorDescription>
                        </UPnPError>
                    </detail>
                </s:Fault>
            </s:Body>
        </s:Envelope>"#;

        let fault = parse_soap_fault(fault_xml).expect("Should detect fault");
        assert!(fault.contains("UPnP Error 701: Transition not available"));
    }
}
