//! DLNA Core Controller and Playback State Management

pub mod av_transport;
pub mod types;

pub use av_transport::{
    build_get_position_info_payload, build_get_transport_info_payload, build_pause_payload,
    build_play_payload, build_seek_payload, build_set_av_transport_uri_payload, build_stop_payload,
    parse_get_position_info_response, parse_get_transport_info_response, send_soap_action,
    AV_TRANSPORT_URN, RENDERING_CONTROL_URN,
};
pub use types::{
    format_upnp_duration, parse_upnp_duration, PlaybackState, PlaybackStatus, PositionInfo,
    TransportInfo,
};

use crate::discovery::{DeviceRegistry, DiscoveredDevice};
use crate::error::{DlnaCoreError, Result};
use crate::media::ValidatedMediaUrl;
use std::sync::{Arc, RwLock};
use std::time::Duration;

/// Main DLNA Player controller managing device selection, AVTransport actions,
/// and live playback state.
pub struct DlnaPlayer {
    registry: Arc<DeviceRegistry>,
    selected_device: Arc<RwLock<Option<DiscoveredDevice>>>,
    status: Arc<RwLock<PlaybackStatus>>,
    http_client: reqwest::Client,
}

impl DlnaPlayer {
    /// Creates a new DLNA player linked to the device registry.
    pub fn new(registry: Arc<DeviceRegistry>) -> Self {
        let http_client = reqwest::Client::builder()
            .timeout(Duration::from_secs(7))
            .build()
            .unwrap_or_default();

        Self {
            registry,
            selected_device: Arc::new(RwLock::new(None)),
            status: Arc::new(RwLock::new(PlaybackStatus::default())),
            http_client,
        }
    }

    /// Selects a discovered device by its UDN as the active target for casting.
    pub fn select_device(&self, udn: &str) -> Result<DiscoveredDevice> {
        let device = self
            .registry
            .get(udn)
            .ok_or_else(|| DlnaCoreError::DeviceNotFound(udn.to_string()))?;

        if !device.is_castable() {
            return Err(DlnaCoreError::NoAvTransportService(
                device.friendly_name.clone(),
            ));
        }

        {
            let mut sel_lock = self.selected_device.write().unwrap();
            *sel_lock = Some(device.clone());
        }

        // Reset status on new device selection
        {
            let mut status_lock = self.status.write().unwrap();
            *status_lock = PlaybackStatus::default();
        }

        log::info!(
            "[DlnaPlayer] Selected renderer: {} ({})",
            device.friendly_name,
            device.udn
        );
        Ok(device)
    }

    /// Returns the currently selected renderer, if any.
    pub fn get_selected_device(&self) -> Option<DiscoveredDevice> {
        let lock = self.selected_device.read().unwrap();
        lock.clone()
    }

    /// Returns the active playback status.
    pub fn get_status(&self) -> PlaybackStatus {
        let lock = self.status.read().unwrap();
        lock.clone()
    }

    /// Helper to get the AVTransport control URL of the selected renderer.
    fn get_av_transport_url(&self) -> Result<String> {
        let lock = self.selected_device.read().unwrap();
        let device = lock.as_ref().ok_or(DlnaCoreError::NoDeviceSelected)?;
        device
            .av_transport_url
            .clone()
            .ok_or_else(|| DlnaCoreError::NoAvTransportService(device.friendly_name.clone()))
    }

    /// Casts a direct HTTP/HTTPS media URL to the selected DLNA MediaRenderer.
    ///
    /// Steps:
    /// 1. Validates the media URL syntax and ensures direct accessibility.
    /// 2. Infers appropriate MIME type and constructs DIDL-Lite metadata.
    /// 3. Sends `SetAVTransportURI` SOAP command.
    /// 4. Sends `Play` SOAP command.
    /// 5. Updates internal playback state machine.
    pub async fn cast_url(&self, raw_url: &str, title: Option<&str>) -> Result<()> {
        let validated = ValidatedMediaUrl::parse(raw_url)?;
        let didl = validated.build_didl_lite(title);
        let control_url = self.get_av_transport_url()?;

        // Update state to Loading
        {
            let mut status = self.status.write().unwrap();
            status.state = PlaybackState::Loading;
            status.media_url = Some(validated.raw_url.clone());
            status.media_title = Some(title.unwrap_or("Media Stream").to_string());
            status.error_message = None;
            status.position_ms = 0;
            status.duration_ms = None;
        }

        // 1. Send SetAVTransportURI
        let set_payload =
            av_transport::build_set_av_transport_uri_payload(&validated.raw_url, &didl);
        if let Err(e) = av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "SetAVTransportURI",
            &set_payload,
        )
        .await
        {
            self.set_error(format!("SetAVTransportURI failed: {e}"));
            return Err(e);
        }

        // 2. Send Play
        let play_payload = av_transport::build_play_payload();
        if let Err(e) = av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "Play",
            &play_payload,
        )
        .await
        {
            self.set_error(format!("Play failed: {e}"));
            return Err(e);
        }

        // Update state to Playing
        {
            let mut status = self.status.write().unwrap();
            status.state = PlaybackState::Playing;
            status.raw_transport_state = "PLAYING".to_string();
        }

        log::info!(
            "[DlnaPlayer] Successfully initiated playback of {}",
            validated.raw_url
        );
        Ok(())
    }

    /// Resumes playback on the selected renderer (`Play` action).
    pub async fn play(&self) -> Result<()> {
        let control_url = self.get_av_transport_url()?;
        let payload = av_transport::build_play_payload();

        av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "Play",
            &payload,
        )
        .await?;

        {
            let mut status = self.status.write().unwrap();
            status.state = PlaybackState::Playing;
            status.raw_transport_state = "PLAYING".to_string();
            status.error_message = None;
        }

        Ok(())
    }

    /// Pauses playback on the selected renderer (`Pause` action).
    pub async fn pause(&self) -> Result<()> {
        let control_url = self.get_av_transport_url()?;
        let payload = av_transport::build_pause_payload();

        av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "Pause",
            &payload,
        )
        .await?;

        {
            let mut status = self.status.write().unwrap();
            status.state = PlaybackState::Paused;
            status.raw_transport_state = "PAUSED_PLAYBACK".to_string();
            status.error_message = None;
        }

        Ok(())
    }

    /// Stops playback on the selected renderer (`Stop` action).
    pub async fn stop(&self) -> Result<()> {
        let control_url = self.get_av_transport_url()?;
        let payload = av_transport::build_stop_payload();

        av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "Stop",
            &payload,
        )
        .await?;

        {
            let mut status = self.status.write().unwrap();
            status.state = PlaybackState::Stopped;
            status.raw_transport_state = "STOPPED".to_string();
            status.position_ms = 0;
            status.error_message = None;
        }

        Ok(())
    }

    /// Seeks to a specific target position in milliseconds (`Seek` action).
    pub async fn seek(&self, position_ms: u64) -> Result<()> {
        let control_url = self.get_av_transport_url()?;
        let target = Duration::from_millis(position_ms);
        let payload = av_transport::build_seek_payload(target);

        av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "Seek",
            &payload,
        )
        .await?;

        {
            let mut status = self.status.write().unwrap();
            status.position_ms = position_ms;
        }

        Ok(())
    }

    /// Polls `GetTransportInfo` and `GetPositionInfo` from the renderer and updates status.
    pub async fn refresh_status(&self) -> Result<PlaybackStatus> {
        let control_url = self.get_av_transport_url()?;

        // Query GetTransportInfo
        let t_payload = av_transport::build_get_transport_info_payload();
        let t_resp = av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "GetTransportInfo",
            &t_payload,
        )
        .await?;
        let transport_info = av_transport::parse_get_transport_info_response(&t_resp)?;

        // Query GetPositionInfo
        let p_payload = av_transport::build_get_position_info_payload();
        let p_resp = av_transport::send_soap_action(
            &self.http_client,
            &control_url,
            AV_TRANSPORT_URN,
            "GetPositionInfo",
            &p_payload,
        )
        .await?;
        let position_info = av_transport::parse_get_position_info_response(&p_resp)?;

        // Update local status
        let mut status = self.status.write().unwrap();
        status.raw_transport_state = transport_info.current_transport_state.clone();

        match transport_info.current_transport_state.as_str() {
            "PLAYING" => status.state = PlaybackState::Playing,
            "PAUSED_PLAYBACK" => status.state = PlaybackState::Paused,
            "STOPPED" => status.state = PlaybackState::Stopped,
            "TRANSITIONING" => status.state = PlaybackState::Loading,
            "NO_MEDIA_PRESENT" => status.state = PlaybackState::Idle,
            _ => {}
        }

        status.position_ms = position_info.rel_time.as_millis() as u64;
        status.duration_ms = position_info.track_duration.map(|d| d.as_millis() as u64);

        if let Some(uri) = position_info.track_uri {
            if !uri.is_empty() {
                status.media_url = Some(uri);
            }
        }

        Ok(status.clone())
    }

    /// Sets playback volume (0 - 100) via RenderingControl if available.
    pub async fn set_volume(&self, volume: u8) -> Result<()> {
        let rc_url = {
            let lock = self.selected_device.read().unwrap();
            let device = lock.as_ref().ok_or(DlnaCoreError::NoDeviceSelected)?;
            device.rendering_control_url.clone().ok_or_else(|| {
                DlnaCoreError::SoapActionError(
                    "SetVolume".into(),
                    "No RenderingControl service on device".into(),
                )
            })?
        };

        let payload = av_transport::build_set_volume_payload(volume);
        av_transport::send_soap_action(
            &self.http_client,
            &rc_url,
            RENDERING_CONTROL_URN,
            "SetVolume",
            &payload,
        )
        .await?;

        Ok(())
    }

    /// Gets current volume (0 - 100) via RenderingControl if available.
    pub async fn get_volume(&self) -> Result<u8> {
        let rc_url = {
            let lock = self.selected_device.read().unwrap();
            let device = lock.as_ref().ok_or(DlnaCoreError::NoDeviceSelected)?;
            device.rendering_control_url.clone().ok_or_else(|| {
                DlnaCoreError::SoapActionError(
                    "GetVolume".into(),
                    "No RenderingControl service on device".into(),
                )
            })?
        };

        let payload = av_transport::build_get_volume_payload();
        let resp = av_transport::send_soap_action(
            &self.http_client,
            &rc_url,
            RENDERING_CONTROL_URN,
            "GetVolume",
            &payload,
        )
        .await?;

        let vol_str = av_transport::extract_xml_tag_value(&resp, "CurrentVolume")
            .unwrap_or_else(|| "0".to_string());
        Ok(vol_str.parse::<u8>().unwrap_or(0))
    }

    fn set_error(&self, msg: String) {
        let mut status = self.status.write().unwrap();
        status.state = PlaybackState::Error;
        status.error_message = Some(msg);
    }
}
