//! SOAP 1.1 envelope construction and **structural** response parsing.
//!
//! The previous implementation treated any response containing the text `Fault` or
//! `UPnPError` as a fault. A successful `GetPositionInfo` for `San_Andreas_Fault.mp4` was
//! therefore reported as a TV error (review probe P1). This parser resolves namespaces and
//! looks only at the first element child of `s:Body`:
//!
//! * `{SOAP-ENV}Fault` → [`SoapOutcome::Fault`], with `UPnPError/errorCode` and
//!   `errorDescription` taken from `detail`.
//! * `{any ns}<Action>Response` → [`SoapOutcome::Success`], with each direct child's text
//!   keyed by local name.
//! * Anything else → protocol error.

use super::xmltext::TextBuf;
use crate::error::{CoreError, Result};
use quick_xml::events::Event;
use quick_xml::name::{Namespace, ResolveResult};
use quick_xml::NsReader;
use std::collections::HashMap;

/// SOAP 1.1 envelope namespace.
pub const SOAP_ENV_NS: &[u8] = b"http://schemas.xmlsoap.org/soap/envelope/";

/// Builds a SOAP 1.1 envelope around an already-escaped action body.
#[must_use]
pub fn build_envelope(body: &str) -> String {
    format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\
         <s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" \
         s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\
         <s:Body>{body}</s:Body></s:Envelope>"
    )
}

/// Parsed UPnP fault.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SoapFault {
    pub fault_string: Option<String>,
    pub upnp_code: Option<u32>,
    pub upnp_description: Option<String>,
}

/// Outcome of parsing a SOAP response body.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SoapOutcome {
    /// `<Action>Response` arguments by local element name.
    Success(HashMap<String, String>),
    Fault(SoapFault),
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum State {
    Start,
    InEnvelope,
    InBody,
    InResponse { depth: usize },
    InFault { depth: usize },
    Done,
}

fn is_soap_env(ns: &ResolveResult<'_>) -> bool {
    matches!(ns, ResolveResult::Bound(Namespace(n)) if *n == SOAP_ENV_NS)
}

/// Parses a SOAP response for `action` (e.g. `"GetPositionInfo"`).
///
/// # Errors
/// [`CoreError::ProtocolError`] if the document is not well-formed, contains a DTD, or lacks a
/// SOAP envelope/body with a recognised first child.
pub fn parse_response(xml: &str, action: &str) -> Result<SoapOutcome> {
    let mut reader = NsReader::from_str(xml);
    let expected = format!("{action}Response");

    let mut state = State::Start;
    let mut values: HashMap<String, String> = HashMap::new();
    let mut fault = SoapFault {
        fault_string: None,
        upnp_code: None,
        upnp_description: None,
    };
    let mut current_leaf: Option<String> = None;
    let mut saw_fault = false;
    let mut text = TextBuf::default();

    loop {
        let (ns, event) = reader
            .read_resolved_event()
            .map_err(|e| CoreError::protocol(format!("malformed SOAP XML: {e}")))?;
        match event {
            Event::DocType(_) => {
                return Err(CoreError::protocol(
                    "DOCTYPE is not allowed in SOAP responses",
                ));
            }
            Event::Start(ref e) | Event::Empty(ref e) => {
                if let Some(t) = text.take() {
                    record_text(state, current_leaf.as_deref(), t, &mut values, &mut fault);
                }
                let is_empty = matches!(event, Event::Empty(_));
                let local = String::from_utf8_lossy(e.local_name().as_ref()).into_owned();
                state = match state {
                    State::Start if local == "Envelope" && is_soap_env(&ns) => State::InEnvelope,
                    State::Start => {
                        return Err(CoreError::protocol(
                            "SOAP response has no SOAP 1.1 Envelope",
                        ));
                    }
                    State::InEnvelope if local == "Body" && is_soap_env(&ns) => State::InBody,
                    State::InEnvelope => State::InEnvelope, // e.g. s:Header — ignored
                    State::InBody if local == "Fault" && is_soap_env(&ns) => {
                        saw_fault = true;
                        if is_empty {
                            State::Done
                        } else {
                            State::InFault { depth: 1 }
                        }
                    }
                    State::InBody if local == expected => {
                        if is_empty {
                            State::Done
                        } else {
                            State::InResponse { depth: 1 }
                        }
                    }
                    State::InBody => {
                        return Err(CoreError::protocol(format!(
                            "unexpected SOAP body element <{local}> (expected {expected} or Fault)"
                        )));
                    }
                    State::InResponse { depth } => {
                        if depth == 1 {
                            current_leaf = Some(local.clone());
                            if is_empty {
                                values.insert(local, String::new());
                            }
                        }
                        if is_empty {
                            State::InResponse { depth }
                        } else {
                            State::InResponse { depth: depth + 1 }
                        }
                    }
                    State::InFault { depth } => {
                        current_leaf = Some(local);
                        if is_empty {
                            State::InFault { depth }
                        } else {
                            State::InFault { depth: depth + 1 }
                        }
                    }
                    State::Done => State::Done,
                };
            }
            Event::Text(ref t) => text.push_text(t)?,
            Event::CData(ref c) => text.push_cdata(c)?,
            Event::GeneralRef(ref r) => text.push_ref(r)?,
            Event::End(_) => {
                if let Some(t) = text.take() {
                    record_text(state, current_leaf.as_deref(), t, &mut values, &mut fault);
                }
                state = match state {
                    State::InResponse { depth: 1 } | State::InFault { depth: 1 } => State::Done,
                    State::InResponse { depth } => State::InResponse { depth: depth - 1 },
                    State::InFault { depth } => State::InFault { depth: depth - 1 },
                    other => other,
                };
                current_leaf = None;
            }
            Event::Eof => break,
            _ => {}
        }
    }

    match state {
        State::Done if saw_fault => Ok(SoapOutcome::Fault(fault)),
        State::Done => Ok(SoapOutcome::Success(values)),
        _ => Err(CoreError::protocol(format!(
            "SOAP response is missing a complete {expected} or Fault element"
        ))),
    }
}

fn record_text(
    state: State,
    leaf: Option<&str>,
    text: String,
    values: &mut HashMap<String, String>,
    fault: &mut SoapFault,
) {
    let Some(leaf) = leaf else { return };
    match state {
        State::InResponse { depth: 2 } => {
            values.insert(leaf.to_string(), text);
        }
        State::InFault { .. } => match leaf {
            "faultstring" => fault.fault_string = Some(text),
            "errorCode" => fault.upnp_code = text.parse().ok(),
            "errorDescription" => fault.upnp_description = Some(text),
            _ => {}
        },
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn envelope(body: &str) -> String {
        format!(
            r#"<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>{body}</s:Body></s:Envelope>"#
        )
    }

    /// Regression for review probe P1 / remediation F-02.
    #[test]
    fn fault_word_in_track_uri_is_not_a_fault() {
        let xml = envelope(
            r#"<u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                <Track>1</Track><TrackDuration>00:01:00</TrackDuration>
                <TrackMetaData>&lt;DIDL-Lite&gt;&lt;dc:title&gt;San Andreas Fault UPnPError&lt;/dc:title&gt;&lt;/DIDL-Lite&gt;</TrackMetaData>
                <TrackURI>http://nas/San_Andreas_Fault.mp4</TrackURI>
                <RelTime>00:00:10</RelTime><AbsTime>00:00:10</AbsTime>
              </u:GetPositionInfoResponse>"#,
        );
        match parse_response(&xml, "GetPositionInfo").unwrap() {
            SoapOutcome::Success(v) => {
                assert_eq!(v["TrackURI"], "http://nas/San_Andreas_Fault.mp4");
                assert_eq!(v["RelTime"], "00:00:10");
                assert!(v["TrackMetaData"].contains("San Andreas Fault"));
            }
            SoapOutcome::Fault(f) => panic!("false fault: {f:?}"),
        }
    }

    #[test]
    fn parses_upnp_fault_with_namespaces() {
        let xml = envelope(
            r#"<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>
               <detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
               <errorCode>701</errorCode><errorDescription>Transition not available</errorDescription>
               </UPnPError></detail></s:Fault>"#,
        );
        assert_eq!(
            parse_response(&xml, "Play").unwrap(),
            SoapOutcome::Fault(SoapFault {
                fault_string: Some("UPnPError".into()),
                upnp_code: Some(701),
                upnp_description: Some("Transition not available".into()),
            })
        );
    }

    #[test]
    fn fault_element_outside_soap_namespace_is_not_a_fault() {
        // <Fault> without the SOAP envelope namespace is not a SOAP fault.
        let xml = envelope("<Fault>x</Fault>");
        assert!(matches!(
            parse_response(&xml, "Play"),
            Err(CoreError::ProtocolError { .. })
        ));
    }

    #[test]
    fn empty_response_element_is_success() {
        let xml =
            envelope(r#"<u:PlayResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>"#);
        assert_eq!(
            parse_response(&xml, "Play").unwrap(),
            SoapOutcome::Success(HashMap::new())
        );
    }

    #[test]
    fn rejects_non_soap_doctype_and_wrong_action() {
        assert!(parse_response("<html><body>Fault</body></html>", "Play").is_err());
        let dtd = format!(
            "<!DOCTYPE x [<!ENTITY a 'b'>]>{}",
            envelope("<u:PlayResponse/>")
        );
        assert!(parse_response(&dtd, "Play").is_err());
        let wrong = envelope("<u:StopResponse xmlns:u=\"urn:x\"/>");
        assert!(parse_response(&wrong, "Play").is_err());
        assert!(parse_response("", "Play").is_err());
    }

    #[test]
    fn nested_metadata_elements_do_not_leak_into_arguments() {
        let xml = envelope(
            r#"<u:GetMediaInfoResponse xmlns:u="urn:x"><CurrentURI>http://a/b</CurrentURI><Nested><Inner>x</Inner></Nested></u:GetMediaInfoResponse>"#,
        );
        let SoapOutcome::Success(v) = parse_response(&xml, "GetMediaInfo").unwrap() else {
            panic!()
        };
        assert_eq!(v.get("CurrentURI").map(String::as_str), Some("http://a/b"));
        assert!(!v.contains_key("Inner"));
    }
}
