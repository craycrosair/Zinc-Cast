//! Network policy, hardened HTTP (LAN control traffic and public playlist sources) and TLS
//! configuration.
//!
//! Rust networking is **not** governed by Android's Network Security Configuration (NSC
//! applies only to the Java/WebView stacks). All destination restrictions for traffic the
//! core sends are enforced here.

pub(crate) mod door;
pub mod http;
pub mod policy;
pub mod public;
pub mod tls;

pub use http::{BoundedResponse, LanHttpClient};
pub use policy::{EndpointPolicy, TrustedOrigin};
pub use public::{PublicHttpClient, PublicPolicy, StreamingResponse};
