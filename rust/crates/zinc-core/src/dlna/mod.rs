//! DLNA/UPnP backend: SSDP discovery, description parsing, SOAP control.
//!
//! Everything protocol-specific lives here. The rest of the core sees only the
//! [`crate::cast`] traits.

pub mod actions;
pub mod backend;
pub mod description;
pub mod session;
pub mod soap;
pub mod ssdp;
mod xmltext;

pub use backend::{DlnaBackend, DlnaConfig};
pub use session::DlnaSession;
