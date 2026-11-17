//! Zinc Cast Core Library
//!
//! Pure, platform-agnostic shared core. Contains domain logic, state machines,
//! and protocol processing completely independent of mobile UI and platform runtimes.

pub mod discovery;
pub mod dlna;
pub mod engine;
pub mod error;
pub mod media;

pub use discovery::{DeviceRegistry, DiscoveredDevice};
pub use dlna::{PlaybackState, PlaybackStatus};
pub use engine::ZincEngine;
pub use error::{DlnaCoreError, Result};
pub use media::ValidatedMediaUrl;

/// Current version of the Zinc Cast core engine.
pub const VERSION: &str = "0.2.0-alpha";

/// Engine identification string.
pub const ENGINE_NAME: &str = "ZincCast-Core";

/// Status information reported by the core engine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoreInfo {
    pub version: &'static str,
    pub engine: &'static str,
    pub initialized: bool,
}

/// Returns the current core engine version.
#[inline]
pub fn version() -> &'static str {
    VERSION
}

/// Returns core engine info.
pub fn get_core_info() -> CoreInfo {
    CoreInfo {
        version: VERSION,
        engine: ENGINE_NAME,
        initialized: true,
    }
}

/// Diagnostic function: performs deterministic verification transformation on a 64-bit nonce.
/// Used to verify end-to-end FFI roundtrip accuracy and endianness handling across Android/JVM boundary.
#[inline]
pub fn ping(nonce: u64) -> u64 {
    // Deterministic bitwise XOR with magic constant 0x5A17_CA57_0000_0001
    nonce ^ 0x5A17_CA57_0000_0001
}

/// Formats a greeting message from the Rust core.
pub fn format_greeting(caller: &str) -> String {
    let clean_caller = caller.trim();
    if clean_caller.is_empty() {
        format!("Hello from Zinc Cast Rust Core (v{})!", VERSION)
    } else {
        format!(
            "Hello {}, greetings from Zinc Cast Rust Core (v{})!",
            clean_caller, VERSION
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_version() {
        assert_eq!(version(), "0.2.0-alpha");
    }

    #[test]
    fn test_core_info() {
        let info = get_core_info();
        assert_eq!(info.version, "0.2.0-alpha");
        assert_eq!(info.engine, "ZincCast-Core");
        assert!(info.initialized);
    }

    #[test]
    fn test_ping_transformation() {
        let nonce = 123456789_u64;
        let response = ping(nonce);
        assert_ne!(response, nonce);
        // XOR is self-inverting: ping(ping(x)) == x
        assert_eq!(ping(response), nonce);
    }

    #[test]
    fn test_ping_zero() {
        assert_eq!(ping(0), 0x5A17_CA57_0000_0001);
    }

    #[test]
    fn test_format_greeting() {
        assert_eq!(
            format_greeting("Android"),
            "Hello Android, greetings from Zinc Cast Rust Core (v0.2.0-alpha)!"
        );
        assert_eq!(
            format_greeting("   "),
            "Hello from Zinc Cast Rust Core (v0.2.0-alpha)!"
        );
    }
}
