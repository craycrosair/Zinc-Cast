//! DLNA renderer control session (AVTransport, RenderingControl, ConnectionManager).

use super::actions::{self, AV_TRANSPORT_URN, CONNECTION_MANAGER_URN, RENDERING_CONTROL_URN};
use super::description::DlnaEndpoints;
use super::gena::{self, GenaConfig, Service};
use super::soap::{self, SoapOutcome};
use crate::cast::{
    BoxFuture, MediaRequest, MediaSupport, RemoteEvent, RemoteStatus, RendererInfo, RendererSession,
};
use crate::error::{CoreError, Result};
use crate::net::http::{soap_timeout_for, MAX_SOAP_RESPONSE_BYTES};
use crate::net::LanHttpClient;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::{Mutex, PoisonError};
use std::time::Duration;
use tokio::sync::{mpsc, OnceCell};
use tokio_util::sync::CancellationToken;
use url::Url;

/// Control session bound to the endpoints that were trusted when it was opened.
pub struct DlnaSession {
    info: RendererInfo,
    endpoints: DlnaEndpoints,
    http: LanHttpClient,
    sinks: OnceCell<Option<Vec<String>>>,
    volume_range: OnceCell<actions::VolumeRange>,
    /// RenderingControl actions this renderer said it doesn't have; never asked for again.
    missing: Mutex<HashSet<&'static str>>,
    /// The video has subtitles that still have to be switched on: 1 plus the status answers since
    /// it was loaded, 0 if there is nothing to do.
    subtitles_wait: AtomicU8,
    gena: GenaConfig,
}

/// A TV that says "transitioning" for as long as it plays a stream is asked after this many
/// status answers.
const SUBTITLES_LATEST: u8 = 5;

impl DlnaSession {
    pub(crate) fn new(
        info: RendererInfo,
        endpoints: DlnaEndpoints,
        http: LanHttpClient,
        gena: GenaConfig,
    ) -> Self {
        Self {
            info,
            endpoints,
            http,
            sinks: OnceCell::new(),
            volume_range: OnceCell::new(),
            missing: Mutex::new(HashSet::new()),
            subtitles_wait: AtomicU8::new(0),
            gena,
        }
    }

    async fn call(
        &self,
        url: &Url,
        urn: &str,
        action: &str,
        args: &str,
    ) -> Result<HashMap<String, String>> {
        let envelope = soap::build_envelope(&actions::action_body(urn, action, args));
        let headers = [
            ("Content-Type", "text/xml; charset=\"utf-8\"".to_string()),
            ("SOAPACTION", format!("\"{urn}#{action}\"")),
        ];
        let resp = self
            .http
            .post(
                url,
                &headers,
                envelope,
                MAX_SOAP_RESPONSE_BYTES,
                soap_timeout_for(action),
            )
            .await?;
        let body = String::from_utf8(resp.body)
            .map_err(|_| CoreError::protocol(format!("{action}: response is not UTF-8")))?;
        match soap::parse_response(&body, action) {
            Ok(SoapOutcome::Fault(f)) => Err(CoreError::SoapFault {
                action: action.to_string(),
                upnp_code: f.upnp_code,
                description: f
                    .upnp_description
                    .or(f.fault_string)
                    .unwrap_or_else(|| "unspecified fault".into()),
            }),
            Ok(SoapOutcome::Success(values)) if (200..300).contains(&resp.status) => Ok(values),
            Ok(SoapOutcome::Success(_)) => Err(CoreError::protocol(format!(
                "{action}: HTTP {} with a non-fault body",
                resp.status
            ))),
            Err(e) if !(200..300).contains(&resp.status) => Err(CoreError::RendererUnavailable {
                detail: format!("{action}: HTTP {} ({e})", resp.status),
            }),
            Err(e) => Err(e),
        }
    }

    async fn avt(&self, action: &str, args: &str) -> Result<HashMap<String, String>> {
        self.call(
            &self.endpoints.av_transport_control,
            AV_TRANSPORT_URN,
            action,
            args,
        )
        .await
    }

    fn rc_url(&self) -> Result<&Url> {
        self.endpoints
            .rendering_control
            .as_ref()
            .ok_or_else(|| CoreError::InvalidState {
                detail: format!("{} has no usable RenderingControl service", self.info.name),
            })
    }

    /// One RenderingControl action. A renderer that answers "no such action" is not asked again.
    async fn rc(&self, action: &'static str, args: &str) -> Result<HashMap<String, String>> {
        let url = self.rc_url()?;
        let missing = || self.missing.lock().unwrap_or_else(PoisonError::into_inner);
        if missing().contains(action) {
            return Err(CoreError::InvalidState {
                detail: format!("{} doesn't support {action}", self.info.name),
            });
        }
        let r = self.call(url, RENDERING_CONTROL_URN, action, args).await;
        if r.as_ref().is_err_and(actions::is_unsupported_fault) {
            log::info!("[dlna] {} has no {action}", self.info.id);
            missing().insert(action);
        }
        r
    }

    /// Has an LG TV show the subtitles it was given, once the video plays; before that it has
    /// none to switch. It may be set to show none, and whether this worked it doesn't say.
    async fn show_subtitles(&self, raw_state: &str) {
        let waited = self.subtitles_wait.load(Ordering::Relaxed);
        if waited == 0 {
            return;
        }
        if raw_state != "PLAYING" && waited < SUBTITLES_LATEST {
            self.subtitles_wait.store(waited + 1, Ordering::Relaxed);
            return;
        }
        self.subtitles_wait.store(0, Ordering::Relaxed);
        if let Err(e) = self.rc("X_SetSubtitle", actions::SUBTITLES_ON_ARGS).await {
            log::info!("[dlna] subtitles not switched on: {}", e.code());
        }
    }

    async fn load_impl(&self, media: &MediaRequest) -> Result<()> {
        let lg = self.info.manufacturer.starts_with("LG");
        self.subtitles_wait
            .store(u8::from(lg && media.subtitle.is_some()), Ordering::Relaxed);
        let didl = if media.live {
            media.url.didl_lite_with(
                media.title.as_deref(),
                crate::media::DLNA_LIVE_FEATURES,
                media.vod.map(|v| v.remaining()),
                media.subtitle.as_deref(),
            )
        } else if media.byte_seekable && media.subtitle.is_some() {
            media.url.didl_lite_with(
                media.title.as_deref(),
                crate::media::DLNA_BYTE_SEEK_FEATURES,
                None,
                media.subtitle.as_deref(),
            )
        } else {
            media
                .url
                .didl_lite(media.title.as_deref(), media.byte_seekable)
        };
        let args = actions::set_av_transport_uri_args(media.url.as_str(), &didl);
        match self.avt("SetAVTransportURI", &args).await {
            // UPnP 701 "Transition not available": the renderer is stuck on the previous media
            // (LG webOS stays in LG_TRANSITIONING on a stream that died and then accepts only
            // Stop, 2026-11-19). Stop it and try the new media once.
            Err(CoreError::SoapFault {
                upnp_code: Some(701),
                ..
            }) => {
                log::info!("[dlna] renderer busy with the previous media (701); stopping it");
                let _ = self.avt("Stop", actions::INSTANCE_ARGS).await;
                // The LG answers Stop at once but needs a moment to leave TRANSITIONING; a
                // retry sent right away got 701 again. Wait (bounded) until it has settled.
                for _ in 0..16 {
                    let settled = self
                        .avt("GetTransportInfo", actions::INSTANCE_ARGS)
                        .await
                        .ok()
                        .and_then(|t| t.get("CurrentTransportState").cloned())
                        .is_some_and(|s| !s.ends_with("TRANSITIONING"));
                    if settled {
                        break;
                    }
                    tokio::time::sleep(Duration::from_millis(500)).await;
                }
                self.avt("SetAVTransportURI", &args).await?;
            }
            r => {
                r?;
            }
        }
        match self.avt("Play", actions::PLAY_ARGS).await {
            // The LG TV answers `Play` on a live relay only after buffering, which can exceed the
            // deadline while it is in fact starting. The URI was accepted; the status poll
            // decides from here.
            Err(CoreError::Timeout { .. }) if media.live => {
                log::info!("[dlna] Play on a live stream timed out; waiting for the TV's status");
                Ok(())
            }
            r => r.map(drop),
        }
    }

    async fn seek_impl(&self, position: Duration) -> Result<()> {
        // Quirk Q05: check the current transport state first and never seek while
        // (LG_)TRANSITIONING.
        let t = self.avt("GetTransportInfo", actions::INSTANCE_ARGS).await?;
        let raw = t
            .get("CurrentTransportState")
            .map_or("UNKNOWN", String::as_str);
        actions::check_seek_allowed(raw)?;
        self.avt("Seek", &actions::seek_args(position)).await?;
        Ok(())
    }

    async fn status_impl(&self) -> Result<RemoteStatus> {
        let t = self.avt("GetTransportInfo", actions::INSTANCE_ARGS).await?;
        let p = self.avt("GetPositionInfo", actions::INSTANCE_ARGS).await?;
        let raw = t.get("CurrentTransportState").map_or("", String::as_str);
        self.show_subtitles(raw).await;
        Ok(actions::remote_status(&t, &p))
    }

    /// The renderer's declared volume range, read once from its RenderingControl SCPD (same
    /// LAN-only client, size and time limits as the description); 0–100 if absent (DL-05).
    async fn volume_range(&self) -> actions::VolumeRange {
        *self
            .volume_range
            .get_or_init(|| async {
                let Some(url) = self.endpoints.rendering_control_scpd.as_ref() else {
                    return actions::VolumeRange::DEFAULT;
                };
                let resp = self
                    .http
                    .get(
                        url,
                        crate::net::http::MAX_DESCRIPTION_BYTES,
                        crate::net::http::DESCRIPTION_TIMEOUT,
                    )
                    .await;
                match resp {
                    Ok(r) if (200..300).contains(&r.status) => {
                        let text = String::from_utf8_lossy(&r.body);
                        actions::parse_volume_range(&text).unwrap_or(actions::VolumeRange::DEFAULT)
                    }
                    Ok(_) | Err(_) => {
                        log::info!(
                            "[dlna] volume range unavailable for {}; using 0-100",
                            self.info.id
                        );
                        actions::VolumeRange::DEFAULT
                    }
                }
            })
            .await
    }

    async fn sink_protocols(&self) -> Option<&Vec<String>> {
        self.sinks
            .get_or_init(|| async {
                let url = self.endpoints.connection_manager.as_ref()?;
                match self
                    .call(url, CONNECTION_MANAGER_URN, "GetProtocolInfo", "")
                    .await
                {
                    Ok(v) => Some(actions::parse_sink_protocols(&v)),
                    Err(e) => {
                        log::info!(
                            "[dlna] GetProtocolInfo unavailable for {}: {e}",
                            self.info.id
                        );
                        None
                    }
                }
            })
            .await
            .as_ref()
    }
}

impl RendererSession for DlnaSession {
    fn info(&self) -> &RendererInfo {
        &self.info
    }

    fn load<'a>(&'a self, media: &'a MediaRequest) -> BoxFuture<'a, Result<()>> {
        Box::pin(self.load_impl(media))
    }

    fn play(&self) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move { self.avt("Play", actions::PLAY_ARGS).await.map(drop) })
    }

    fn pause(&self) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move { self.avt("Pause", actions::INSTANCE_ARGS).await.map(drop) })
    }

    fn stop(&self) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move { self.avt("Stop", actions::INSTANCE_ARGS).await.map(drop) })
    }

    fn seek(&self, position: Duration) -> BoxFuture<'_, Result<()>> {
        Box::pin(self.seek_impl(position))
    }

    fn status(&self) -> BoxFuture<'_, Result<RemoteStatus>> {
        Box::pin(self.status_impl())
    }

    fn set_volume(&self, volume: u8) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move {
            self.rc_url()?;
            let device = self.volume_range().await.to_device(volume);
            self.rc("SetVolume", &actions::set_device_volume_args(device))
                .await
                .map(drop)
        })
    }

    fn volume(&self) -> BoxFuture<'_, Result<u8>> {
        Box::pin(async move {
            let v = self.rc("GetVolume", actions::GET_VOLUME_ARGS).await?;
            let range = self.volume_range().await;
            Ok(range.to_percent(actions::parse_device_volume(&v)?))
        })
    }

    fn set_mute(&self, muted: bool) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move {
            self.rc("SetMute", &actions::set_mute_args(muted))
                .await
                .map(drop)
        })
    }

    fn mute(&self) -> BoxFuture<'_, Result<bool>> {
        // GetMute takes the same arguments as GetVolume.
        Box::pin(async move {
            actions::parse_mute(&self.rc("GetMute", actions::GET_VOLUME_ARGS).await?)
        })
    }

    fn volume_percent(&self, device_volume: u32) -> BoxFuture<'_, u8> {
        Box::pin(async move { self.volume_range().await.to_percent(device_volume) })
    }

    fn events(&self, cancel: CancellationToken) -> Option<mpsc::Receiver<RemoteEvent>> {
        let e = &self.endpoints;
        let services: Vec<_> = [
            (Service::AvTransport, &e.av_transport_event),
            (Service::RenderingControl, &e.rendering_control_event),
        ]
        .into_iter()
        .filter_map(|(s, url)| Some((s, url.clone()?)))
        .collect();
        if services.is_empty() {
            return None;
        }
        let (tx, rx) = mpsc::channel(16);
        drop(tokio::spawn(gena::run(
            self.http.clone(),
            self.info.address,
            services,
            self.gena,
            tx,
            cancel,
        )));
        Some(rx)
    }

    fn own_name<'a>(&'a self, mime: &'a str) -> BoxFuture<'a, Option<&'static str>> {
        Box::pin(async move { actions::sink_name(self.sink_protocols().await?, mime) })
    }

    fn media_support<'a>(&'a self, mime: &'a str) -> BoxFuture<'a, MediaSupport> {
        Box::pin(async move {
            match self.sink_protocols().await {
                Some(sinks) if actions::sink_advertises(sinks, mime) => MediaSupport::Advertised,
                Some(_) => MediaSupport::NotAdvertised,
                None => MediaSupport::Unknown,
            }
        })
    }
}
