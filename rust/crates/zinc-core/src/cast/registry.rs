//! Identity-bound renderer registry, shared by all backends.
//!
//! Fixes the duplicate-identity takeover (review probe P4): previously a second announcement
//! of an existing UDN overwrote the stored control endpoint.
//!
//! Rules (deterministic, evaluated in order):
//!
//! | Existing entry | Announcement from | Outcome |
//! | :--- | :--- | :--- |
//! | none | any | **Added** |
//! | live | same address | **Refreshed** (TTL extended; endpoints and names updated; `Updated` if anything changed) |
//! | live | different address | **Conflict**: existing entry kept unchanged, announcement dropped |
//! | expired | any address | **Replaced**: legitimate rediscovery (e.g. new DHCP lease), reported as `Updated` |
//!
//! An entry stays bound to the address it was first trusted at for as long as it is live. A
//! session opened on a renderer keeps its own copy of the endpoints, so registry changes never
//! redirect an active session.

use super::{RendererChange, RendererInfo};
use std::collections::HashMap;
use std::time::{Duration, Instant};

/// Registry entry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry<E> {
    pub info: RendererInfo,
    pub endpoints: E,
    pub expires_at: Instant,
}

/// Renderer registry keyed by identity, generic over protocol endpoint data `E`.
#[derive(Debug)]
pub struct Registry<E> {
    entries: HashMap<String, Entry<E>>,
    max_entries: usize,
}

impl<E: Clone + PartialEq> Default for Registry<E> {
    fn default() -> Self {
        Self::new(256)
    }
}

impl<E: Clone + PartialEq> Registry<E> {
    #[must_use]
    pub fn new(max_entries: usize) -> Self {
        Self {
            entries: HashMap::new(),
            max_entries,
        }
    }

    /// Applies an announcement according to the rules in the module docs.
    pub fn upsert(
        &mut self,
        info: RendererInfo,
        endpoints: E,
        ttl: Duration,
        now: Instant,
    ) -> Option<RendererChange> {
        let expires_at = now + ttl;
        match self.entries.get_mut(&info.id) {
            None => {
                if self.entries.len() >= self.max_entries {
                    log::warn!(
                        "[registry] full ({} entries); ignoring {}",
                        self.max_entries,
                        info.id
                    );
                    return None;
                }
                self.entries.insert(
                    info.id.clone(),
                    Entry {
                        info: info.clone(),
                        endpoints,
                        expires_at,
                    },
                );
                Some(RendererChange::Added(info))
            }
            Some(existing)
                if now < existing.expires_at && existing.info.address != info.address =>
            {
                log::warn!(
                    "[registry] identity conflict for {}: trusted at {}, announcement from {} ignored",
                    info.id,
                    existing.info.address,
                    info.address
                );
                Some(RendererChange::Conflict {
                    id: info.id,
                    trusted_address: existing.info.address,
                    rejected_address: info.address,
                })
            }
            Some(existing) => {
                let changed = existing.info != info
                    || existing.endpoints != endpoints
                    || now >= existing.expires_at;
                existing.info = info.clone();
                existing.endpoints = endpoints;
                existing.expires_at = expires_at;
                changed.then_some(RendererChange::Updated(info))
            }
        }
    }

    /// Live entry by id.
    #[must_use]
    pub fn get(&self, id: &str, now: Instant) -> Option<&Entry<E>> {
        self.entries.get(id).filter(|e| now < e.expires_at)
    }

    /// Live renderers.
    #[must_use]
    pub fn list(&self, now: Instant) -> Vec<RendererInfo> {
        let mut v: Vec<_> = self
            .entries
            .values()
            .filter(|e| now < e.expires_at)
            .map(|e| e.info.clone())
            .collect();
        v.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.id.cmp(&b.id)));
        v
    }

    /// Removes expired entries and reports them.
    pub fn prune(&mut self, now: Instant) -> Vec<RendererChange> {
        let expired: Vec<String> = self
            .entries
            .iter()
            .filter(|(_, e)| now >= e.expires_at)
            .map(|(k, _)| k.clone())
            .collect();
        expired
            .into_iter()
            .filter_map(|k| self.entries.remove(&k))
            .map(|e| RendererChange::Removed(e.info))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cast::Protocol;
    use std::net::Ipv4Addr;

    fn info(addr: [u8; 4], name: &str) -> RendererInfo {
        RendererInfo {
            id: "uuid:tv".into(),
            protocol: Protocol::Dlna,
            name: name.into(),
            manufacturer: String::new(),
            model: String::new(),
            address: Ipv4Addr::from(addr),
        }
    }

    const TTL: Duration = Duration::from_secs(1800);

    /// Regression for review probe P4 / remediation F-05.
    #[test]
    fn duplicate_udn_from_different_source_does_not_take_over() {
        let mut r: Registry<&str> = Registry::default();
        let t0 = Instant::now();
        assert!(matches!(
            r.upsert(
                info([192, 168, 1, 45], "TV"),
                "http://192.168.1.45/avt",
                TTL,
                t0
            ),
            Some(RendererChange::Added(_))
        ));
        let out = r.upsert(
            info([192, 168, 1, 66], "TV"),
            "http://192.168.1.66/attacker",
            TTL,
            t0 + Duration::from_secs(1),
        );
        assert_eq!(
            out,
            Some(RendererChange::Conflict {
                id: "uuid:tv".into(),
                trusted_address: Ipv4Addr::new(192, 168, 1, 45),
                rejected_address: Ipv4Addr::new(192, 168, 1, 66),
            })
        );
        let e = r.get("uuid:tv", t0 + Duration::from_secs(2)).unwrap();
        assert_eq!(e.endpoints, "http://192.168.1.45/avt");
        assert_eq!(e.info.address, Ipv4Addr::new(192, 168, 1, 45));
    }

    /// Regression: an expired device rediscovered at a new address is accepted.
    #[test]
    fn expired_device_rediscovery_is_accepted() {
        let mut r: Registry<&str> = Registry::default();
        let t0 = Instant::now();
        r.upsert(
            info([192, 168, 1, 45], "TV"),
            "old",
            Duration::from_secs(10),
            t0,
        );
        let later = t0 + Duration::from_secs(11);
        assert!(
            r.get("uuid:tv", later).is_none(),
            "expired entries are not served"
        );
        assert!(matches!(
            r.upsert(info([192, 168, 1, 77], "TV"), "new", TTL, later),
            Some(RendererChange::Updated(_))
        ));
        assert_eq!(r.get("uuid:tv", later).unwrap().endpoints, "new");
    }

    #[test]
    fn same_source_refresh_and_prune() {
        let mut r: Registry<&str> = Registry::default();
        let t0 = Instant::now();
        r.upsert(info([10, 0, 0, 5], "TV"), "a", Duration::from_secs(10), t0);
        assert_eq!(
            r.upsert(
                info([10, 0, 0, 5], "TV"),
                "a",
                Duration::from_secs(10),
                t0 + Duration::from_secs(5)
            ),
            None,
            "unchanged refresh is silent"
        );
        assert!(matches!(
            r.upsert(
                info([10, 0, 0, 5], "TV 2"),
                "a",
                Duration::from_secs(10),
                t0 + Duration::from_secs(6)
            ),
            Some(RendererChange::Updated(_))
        ));
        assert!(
            r.prune(t0 + Duration::from_secs(15)).is_empty(),
            "TTL was extended by the refresh"
        );
        let removed = r.prune(t0 + Duration::from_secs(17));
        assert!(matches!(removed.as_slice(), [RendererChange::Removed(i)] if i.name == "TV 2"));
        assert!(r.list(t0 + Duration::from_secs(17)).is_empty());
    }
}
