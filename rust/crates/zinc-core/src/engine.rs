//! Zinc Cast Core Engine Coordinator

use crate::discovery::{DeviceRegistry, DiscoveredDevice, DiscoveryConfig, DiscoveryManager};
use crate::dlna::{DlnaPlayer, PlaybackStatus};
use crate::error::Result;
use std::sync::{Arc, OnceLock};
use std::time::Duration;
use tokio::runtime::{Builder, Runtime};

/// Unified singleton core engine instance.
static ENGINE_INSTANCE: OnceLock<ZincEngine> = OnceLock::new();

/// Zinc Cast Core Engine coordinating discovery, device registry, and DLNA playback.
pub struct ZincEngine {
    runtime: Arc<Runtime>,
    registry: Arc<DeviceRegistry>,
    discovery_manager: Arc<DiscoveryManager>,
    player: Arc<DlnaPlayer>,
}

impl ZincEngine {
    /// Initializes and returns the global singleton `ZincEngine`.
    pub fn get_instance() -> &'static ZincEngine {
        ENGINE_INSTANCE.get_or_init(|| {
            let runtime = Builder::new_multi_thread()
                .worker_threads(2)
                .thread_name("zinc-core-worker")
                .enable_all()
                .build()
                .expect("Failed to initialize Tokio runtime for Zinc Core");

            let registry = Arc::new(DeviceRegistry::new());
            let discovery_manager = Arc::new(DiscoveryManager::new(registry.clone()));
            let player = Arc::new(DlnaPlayer::new(registry.clone()));

            ZincEngine {
                runtime: Arc::new(runtime),
                registry,
                discovery_manager,
                player,
            }
        })
    }

    /// Runs SSDP discovery synchronously on the engine runtime, returning all active devices.
    pub fn start_discovery(&self, timeout_secs: u32) -> Result<Vec<DiscoveredDevice>> {
        let config = DiscoveryConfig {
            timeout: Duration::from_secs(timeout_secs.clamp(1, 10) as u64),
            mx_secs: timeout_secs.clamp(1, 5),
            probe_retries: 2,
        };

        let dm = self.discovery_manager.clone();
        self.runtime
            .block_on(async move { dm.run_discovery(config, None).await })
    }

    /// Returns the currently active, unexpired devices from the registry.
    pub fn get_discovered_devices(&self) -> Vec<DiscoveredDevice> {
        self.registry.get_active_devices()
    }

    /// Selects a renderer by its UDN.
    pub fn select_device(&self, udn: &str) -> Result<DiscoveredDevice> {
        self.player.select_device(udn)
    }

    /// Returns the currently selected renderer, if any.
    pub fn get_selected_device(&self) -> Option<DiscoveredDevice> {
        self.player.get_selected_device()
    }

    /// Initiates direct URL casting on the selected renderer.
    pub fn cast_url(&self, url: &str, title: Option<&str>) -> Result<()> {
        let p = self.player.clone();
        let url = url.to_string();
        let title = title.map(|t| t.to_string());

        self.runtime
            .block_on(async move { p.cast_url(&url, title.as_deref()).await })
    }

    /// Resumes playback on the selected renderer.
    pub fn play(&self) -> Result<()> {
        let p = self.player.clone();
        self.runtime.block_on(async move { p.play().await })
    }

    /// Pauses playback on the selected renderer.
    pub fn pause(&self) -> Result<()> {
        let p = self.player.clone();
        self.runtime.block_on(async move { p.pause().await })
    }

    /// Stops playback on the selected renderer.
    pub fn stop(&self) -> Result<()> {
        let p = self.player.clone();
        self.runtime.block_on(async move { p.stop().await })
    }

    /// Seeks to a position in milliseconds on the selected renderer.
    pub fn seek(&self, position_ms: u64) -> Result<()> {
        let p = self.player.clone();
        self.runtime
            .block_on(async move { p.seek(position_ms).await })
    }

    /// Returns the current local playback status.
    pub fn get_playback_status(&self) -> PlaybackStatus {
        self.player.get_status()
    }

    /// Queries the selected renderer for transport and position status.
    pub fn refresh_playback_status(&self) -> Result<PlaybackStatus> {
        let p = self.player.clone();
        self.runtime
            .block_on(async move { p.refresh_status().await })
    }

    /// Sets volume (0-100) via RenderingControl.
    pub fn set_volume(&self, volume: u8) -> Result<()> {
        let p = self.player.clone();
        self.runtime
            .block_on(async move { p.set_volume(volume).await })
    }

    /// Gets current volume (0-100) via RenderingControl.
    pub fn get_volume(&self) -> Result<u8> {
        let p = self.player.clone();
        self.runtime.block_on(async move { p.get_volume().await })
    }

    /// Returns access to the internal DeviceRegistry (for tests or diagnostics).
    pub fn registry(&self) -> &DeviceRegistry {
        &self.registry
    }
}
