//! DLNA renderer control session (AVTransport, RenderingControl, ConnectionManager).

use super::actions::{self, AV_TRANSPORT_URN, CONNECTION_MANAGER_URN, RENDERING_CONTROL_URN};
use super::description::DlnaEndpoints;
use super::soap::{self, SoapOutcome};
use crate::cast::{
    BoxFuture, MediaRequest, MediaSupport, RemoteStatus, RendererInfo, RendererSession,
};
use crate::error::{CoreError, Result};
use crate::net::http::{soap_timeout_for, MAX_SOAP_RESPONSE_BYTES};
use crate::net::LanHttpClient;
use std::collections::HashMap;
use std::time::Duration;
use tokio::sync::OnceCell;
use url::Url;

/// Control session bound to the endpoints that were trusted when it was opened.
pub struct DlnaSession {
    info: RendererInfo,
    endpoints: DlnaEndpoints,
    http: LanHttpClient,
    sinks: OnceCell<Option<Vec<String>>>,
}

impl DlnaSession {
    pub(crate) fn new(info: RendererInfo, endpoints: DlnaEndpoints, http: LanHttpClient) -> Self {
        Self {
            info,
            endpoints,
            http,
            sinks: OnceCell::new(),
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

    async fn load_impl(&self, media: &MediaRequest) -> Result<()> {
        let didl = media.url.didl_lite(media.title.as_deref());
        self.avt(
            "SetAVTransportURI",
            &actions::set_av_transport_uri_args(media.url.as_str(), &didl),
        )
        .await?;
        self.avt("Play", actions::PLAY_ARGS).await?;
        Ok(())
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
        Ok(actions::remote_status(&t, &p))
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
            let url = self.rc_url()?;
            self.call(
                url,
                RENDERING_CONTROL_URN,
                "SetVolume",
                &actions::set_volume_args(volume),
            )
            .await
            .map(drop)
        })
    }

    fn volume(&self) -> BoxFuture<'_, Result<u8>> {
        Box::pin(async move {
            let url = self.rc_url()?;
            let v = self
                .call(
                    url,
                    RENDERING_CONTROL_URN,
                    "GetVolume",
                    actions::GET_VOLUME_ARGS,
                )
                .await?;
            actions::parse_volume(&v)
        })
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
