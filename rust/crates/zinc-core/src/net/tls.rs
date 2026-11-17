//! TLS configuration.
//!
//! * **Implementation:** rustls 0.23 with the `ring` crypto provider. The provider is passed
//!   explicitly, so no process-global default is installed and nothing depends on another
//!   crate's feature flags.
//! * **Trust:** the operating system's verifier through `rustls-platform-verifier`:
//!   - Android: the system `X509TrustManager`, which follows the OS CA store and its updates.
//!     Requires `rustls_platform_verifier::android::init_with_env` once per process. The
//!     `zinc-ffi` crate exposes that call, and the app makes it from `Application.onCreate`.
//!   - iOS/macOS: Security.framework.
//!   - Linux (developer hosts, JVM unit tests): the system CA bundle.
//! * **Root updates:** roots come from the OS, so they update with the OS. No root bundle is
//!   compiled into the binary.
//! * **Verification is never disabled.** Certificate chain, validity period and host name (DNS
//!   name or IP SAN) are always checked. There is no "accept invalid" switch.

use crate::error::{CoreError, Result};
use rustls::ClientConfig;
use std::sync::Arc;

/// Builds the client TLS configuration backed by the platform verifier.
///
/// # Errors
/// [`CoreError::Internal`] if the platform verifier or protocol versions cannot be set up.
pub fn client_config() -> Result<ClientConfig> {
    build(Vec::new())
}

#[cfg_attr(any(target_os = "android", target_os = "ios"), allow(unused_variables))]
pub(crate) fn build(
    extra_roots: Vec<rustls::pki_types::CertificateDer<'static>>,
) -> Result<ClientConfig> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = if extra_roots.is_empty() {
        rustls_platform_verifier::Verifier::new(provider.clone())
    } else {
        // Extra roots are only used by tests on developer hosts. The Android and iOS
        // verifiers do not support them.
        #[cfg(not(any(target_os = "android", target_os = "ios")))]
        {
            rustls_platform_verifier::Verifier::new_with_extra_roots(extra_roots, provider.clone())
        }
        #[cfg(any(target_os = "android", target_os = "ios"))]
        {
            return Err(CoreError::internal(
                "extra TLS roots are not supported on this platform",
            ));
        }
    }
    .map_err(|e| CoreError::internal(format!("TLS verifier setup failed: {e}")))?;

    let config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| CoreError::internal(format!("TLS protocol setup failed: {e}")))?
        // `dangerous()` is the API path for plugging in a verifier. It does not weaken
        // verification: the platform verifier performs full chain and host name validation.
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(verifier))
        .with_no_client_auth();
    Ok(config)
}
