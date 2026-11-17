//! Zinc Cast Core Error Definitions

use std::time::Duration;
use thiserror::Error;

/// Result type alias for Zinc Cast core operations.
pub type Result<T> = std::result::Result<T, DlnaCoreError>;

/// Core error enumeration for DLNA, SSDP, and URL casting operations.
#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum DlnaCoreError {
    #[error("Invalid media URL: {0}")]
    InvalidUrl(String),

    #[error("Unsupported URL scheme '{0}' (only HTTP and HTTPS are supported)")]
    UnsupportedScheme(String),

    #[error("Missing host in media URL: '{0}'")]
    MissingHost(String),

    #[error("No DLNA MediaRenderer is currently selected")]
    NoDeviceSelected,

    #[error("Selected device '{0}' does not expose an AVTransport service")]
    NoAvTransportService(String),

    #[error("Device with UDN '{0}' was not found in registry")]
    DeviceNotFound(String),

    #[error("SSDP discovery failed: {0}")]
    DiscoveryFailed(String),

    #[error("Local network multicast socket blocked or permission denied")]
    MulticastBlocked,

    #[error("SOAP action '{0}' failed: {1}")]
    SoapActionError(String, String),

    #[error("Renderer returned UPnP fault: {0}")]
    UpnpFault(String),

    #[error("Renderer operation timed out after {0:?}")]
    Timeout(Duration),

    #[error("XML parsing or validation error: {0}")]
    XmlError(String),

    #[error("Network connection error: {0}")]
    NetworkError(String),

    #[error("Serialization error: {0}")]
    SerializationError(String),
}

impl From<tv_rs_dlna::DlnaError> for DlnaCoreError {
    fn from(err: tv_rs_dlna::DlnaError) -> Self {
        match err {
            tv_rs_dlna::DlnaError::MulticastBlocked => DlnaCoreError::MulticastBlocked,
            tv_rs_dlna::DlnaError::NoDevicesFound => DlnaCoreError::DiscoveryFailed(
                "No DLNA MediaRenderers found on network".to_string(),
            ),
            tv_rs_dlna::DlnaError::DeviceNotFound(udn) => DlnaCoreError::DeviceNotFound(udn),
            tv_rs_dlna::DlnaError::IncompatibleDevice(msg) => {
                DlnaCoreError::NoAvTransportService(msg)
            }
            tv_rs_dlna::DlnaError::AvTransportFault(fault) => DlnaCoreError::UpnpFault(fault),
            tv_rs_dlna::DlnaError::ServiceNotFound(srv) => DlnaCoreError::NoAvTransportService(srv),
            tv_rs_dlna::DlnaError::SoapError(msg) => {
                DlnaCoreError::SoapActionError("SoapAction".to_string(), msg)
            }
            tv_rs_dlna::DlnaError::ParseError(msg) | tv_rs_dlna::DlnaError::Xml(msg) => {
                DlnaCoreError::XmlError(msg)
            }
            tv_rs_dlna::DlnaError::Network(io_err) => {
                DlnaCoreError::NetworkError(io_err.to_string())
            }
            tv_rs_dlna::DlnaError::Http(http_err) => {
                DlnaCoreError::NetworkError(http_err.to_string())
            }
        }
    }
}
