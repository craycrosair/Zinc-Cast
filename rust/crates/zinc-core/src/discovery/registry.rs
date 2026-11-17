//! Thread-safe device registry with UDN deduplication and SSDP cache TTL tracking

use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::sync::{Arc, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// A fully discovered and validated DLNA MediaRenderer registered in the application.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DiscoveredDevice {
    /// Unique Device Name (UDN), e.g. `uuid:2f...-MR-1`.
    pub udn: String,
    /// Human-friendly display name (e.g. "Living Room TV").
    pub friendly_name: String,
    /// Device manufacturer (e.g. "Samsung", "LG", "Sony").
    pub manufacturer: String,
    /// Device model name or number.
    pub model_name: String,
    /// Host IP address.
    pub ip: String,
    /// URL to device description XML document.
    pub location: String,
    /// UPnP AVTransport control URL for playback commands.
    pub av_transport_url: Option<String>,
    /// UPnP AVTransport event subscription URL.
    pub event_sub_url: Option<String>,
    /// UPnP RenderingControl control URL for volume/mute.
    pub rendering_control_url: Option<String>,
    /// Epoch timestamp when the device was last observed via SSDP.
    pub last_seen_epoch_secs: u64,
    /// Epoch timestamp after which the SSDP cache is considered expired.
    pub expiration_epoch_secs: u64,
}

impl DiscoveredDevice {
    /// Returns true if this device can be cast to (exposes an AVTransport control endpoint).
    pub fn is_castable(&self) -> bool {
        self.av_transport_url.is_some()
    }

    /// Returns true if this device has expired relative to current wall time.
    pub fn is_expired(&self) -> bool {
        current_epoch_secs() > self.expiration_epoch_secs
    }
}

/// Helper function to get current UTC epoch seconds safely.
pub fn current_epoch_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or(Duration::ZERO)
        .as_secs()
}

/// Thread-safe registry storing discovered devices with TTL expiration and deduplication.
#[derive(Debug, Clone)]
pub struct DeviceRegistry {
    devices: Arc<RwLock<HashMap<String, DiscoveredDevice>>>,
}

impl Default for DeviceRegistry {
    fn default() -> Self {
        Self::new()
    }
}

impl DeviceRegistry {
    /// Creates a new empty device registry.
    pub fn new() -> Self {
        Self {
            devices: Arc::new(RwLock::new(HashMap::new())),
        }
    }

    /// Upserts a device into the registry, deduplicating by stable UDN.
    /// Preserves or updates the last-seen time and SSDP expiration TTL.
    pub fn upsert(&self, mut device: DiscoveredDevice, max_age_secs: u64) {
        let now = current_epoch_secs();
        device.last_seen_epoch_secs = now;
        device.expiration_epoch_secs = now + max_age_secs;

        let mut lock = self.devices.write().expect("Registry lock poisoned");
        lock.insert(device.udn.clone(), device);
    }

    /// Retrieves a device by its UDN.
    pub fn get(&self, udn: &str) -> Option<DiscoveredDevice> {
        let lock = self.devices.read().expect("Registry lock poisoned");
        lock.get(udn).cloned()
    }

    /// Returns all active, unexpired devices.
    pub fn get_active_devices(&self) -> Vec<DiscoveredDevice> {
        let now = current_epoch_secs();
        let lock = self.devices.read().expect("Registry lock poisoned");
        lock.values()
            .filter(|d| now <= d.expiration_epoch_secs)
            .cloned()
            .collect()
    }

    /// Returns all registered devices regardless of expiration (for diagnostic inspection).
    pub fn get_all_devices(&self) -> Vec<DiscoveredDevice> {
        let lock = self.devices.read().expect("Registry lock poisoned");
        lock.values().cloned().collect()
    }

    /// Removes expired devices whose cache lifetime has elapsed.
    /// Returns the number of pruned devices.
    pub fn prune_expired(&self) -> usize {
        let now = current_epoch_secs();
        let mut lock = self.devices.write().expect("Registry lock poisoned");
        let initial_len = lock.len();
        lock.retain(|_, d| now <= d.expiration_epoch_secs);
        initial_len - lock.len()
    }

    /// Removes a device by UDN (e.g., when receiving an explicit `ssdp:byebye`).
    pub fn remove(&self, udn: &str) -> Option<DiscoveredDevice> {
        let mut lock = self.devices.write().expect("Registry lock poisoned");
        lock.remove(udn)
    }

    /// Clears all devices from the registry (e.g., on full discovery refresh).
    pub fn clear(&self) {
        let mut lock = self.devices.write().expect("Registry lock poisoned");
        lock.clear();
    }

    /// Returns the number of stored devices.
    pub fn count(&self) -> usize {
        let lock = self.devices.read().expect("Registry lock poisoned");
        lock.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dummy_device(udn: &str, name: &str) -> DiscoveredDevice {
        DiscoveredDevice {
            udn: udn.to_string(),
            friendly_name: name.to_string(),
            manufacturer: "TestMaker".to_string(),
            model_name: "T100".to_string(),
            ip: "192.168.1.50".to_string(),
            location: "http://192.168.1.50:8080/desc.xml".to_string(),
            av_transport_url: Some("http://192.168.1.50:8080/avt".to_string()),
            event_sub_url: None,
            rendering_control_url: None,
            last_seen_epoch_secs: 0,
            expiration_epoch_secs: 0,
        }
    }

    #[test]
    fn test_upsert_and_deduplication() {
        let registry = DeviceRegistry::new();
        let d1 = dummy_device("uuid:dev1", "Living Room TV");
        let d2 = dummy_device("uuid:dev1", "Living Room TV (Updated)");

        registry.upsert(d1, 1800);
        assert_eq!(registry.count(), 1);

        // Re-adding same UDN updates the record rather than creating a duplicate
        registry.upsert(d2, 1800);
        assert_eq!(registry.count(), 1);

        let retrieved = registry.get("uuid:dev1").unwrap();
        assert_eq!(retrieved.friendly_name, "Living Room TV (Updated)");
        assert!(retrieved.is_castable());
    }

    #[test]
    fn test_expiration_handling() {
        let registry = DeviceRegistry::new();
        let mut dev_expired = dummy_device("uuid:expired", "Old TV");
        let mut dev_fresh = dummy_device("uuid:fresh", "New TV");

        let now = current_epoch_secs();
        dev_expired.last_seen_epoch_secs = now - 100;
        dev_expired.expiration_epoch_secs = now - 10; // Expired 10s ago

        dev_fresh.last_seen_epoch_secs = now;
        dev_fresh.expiration_epoch_secs = now + 1800; // Fresh for 30m

        {
            let mut lock = registry.devices.write().unwrap();
            lock.insert(dev_expired.udn.clone(), dev_expired);
            lock.insert(dev_fresh.udn.clone(), dev_fresh);
        }

        assert_eq!(registry.count(), 2);
        let active = registry.get_active_devices();
        assert_eq!(active.len(), 1);
        assert_eq!(active[0].udn, "uuid:fresh");

        // Pruning removes the expired device
        let pruned = registry.prune_expired();
        assert_eq!(pruned, 1);
        assert_eq!(registry.count(), 1);
        assert!(registry.get("uuid:expired").is_none());
        assert!(registry.get("uuid:fresh").is_some());
    }

    #[test]
    fn test_remove_by_udn() {
        let registry = DeviceRegistry::new();
        let d1 = dummy_device("uuid:dev1", "TV 1");
        registry.upsert(d1, 1800);
        assert_eq!(registry.count(), 1);

        let removed = registry.remove("uuid:dev1");
        assert!(removed.is_some());
        assert_eq!(registry.count(), 0);
    }
}
