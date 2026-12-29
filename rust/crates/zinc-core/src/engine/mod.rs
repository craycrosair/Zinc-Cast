//! The engine: explicit lifecycle, one owned Tokio runtime, discovery task, session actor and
//! events.
//!
//! ## Runtime and task model
//! * Each [`Engine`] creates and owns exactly **one** multi-threaded Tokio runtime. No other
//!   runtime exists. The bridge must not enable UniFFI's `tokio` async-runtime option, which
//!   starts a separate global runtime through `async-compat`.
//! * Every async operation is **spawned onto the engine runtime** and the caller awaits the
//!   `JoinHandle` through [`AbortOnDrop`]. The returned future is therefore runtime-agnostic
//!   (UniFFI polls it from Kotlin/Swift threads), and **dropping it aborts the task**. A
//!   cancelled Kotlin coroutine or Swift `Task` thus cancels the Rust work and its in-flight
//!   network I/O.
//! * A root `CancellationToken` is cancelled by [`Engine::shutdown`]. Every spawned task
//!   selects on it, and the runtime is then shut down with a bounded timeout.
//! * Locks: `std::sync::Mutex` only, and never held across an `.await`.

pub mod events;
mod playlist_fetch;
mod session;
mod vod;

pub use events::{EngineEvent, EventSubscription, Operation, PlaybackStatus};
pub use playlist_fetch::{FetchOutcome, FetchProgress, FetchStage, PlaylistFetch};

use crate::cast::{CastBackend, MediaRequest, RendererChange, RendererInfo, ScanRequest, VodSpan};
use crate::dlna::{DlnaBackend, DlnaConfig};
use crate::error::{CoreError, Result};
use crate::media::ValidatedMediaUrl;
use crate::net::public::Validators;
use crate::relay::{Choice, Choices, Resolved};
use crate::stream_headers::StreamHeaders;
use crate::subtitles::Subtitles;
use session::{ActorConfig, Command, Reply, Request, SessionHandle};
use std::future::Future;
use std::net::Ipv4Addr;
use std::pin::Pin;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::task::{Context, Poll};
use std::time::Duration;
use tokio::runtime::{Handle, Runtime};
use tokio::sync::{broadcast, oneshot, watch, Notify};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;

/// Engine configuration.
#[derive(Debug, Clone)]
pub struct EngineConfig {
    pub dlna: DlnaConfig,
    pub worker_threads: usize,
    /// Longest interval between renderer status polls while media is loading or playing. Nothing
    /// is polled while nobody is subscribed to events.
    pub status_poll_interval: Duration,
    /// The same while media is paused.
    pub paused_poll_interval: Duration,
    /// The longest interval for half a minute after each command or [`Engine::refresh_status`]:
    /// somebody is watching.
    pub attentive_poll_interval: Duration,
    /// How long a renderer may stay loading/transitioning before `PlaybackStalled` is emitted.
    pub stall_threshold: Duration,
    pub event_capacity: usize,
    /// Bound on graceful runtime shutdown.
    pub shutdown_timeout: Duration,
    /// Live TV playlist downloads from public sources.
    pub playlist: PlaylistConfig,
}

/// Limits for playlist downloads (see [`crate::net::public`]).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PlaylistConfig {
    pub policy: crate::net::PublicPolicy,
    /// Largest accepted **decoded** playlist body.
    pub max_bytes: u64,
    /// Overall ceiling for one download, including redirects.
    pub timeout: Duration,
    /// No-data timeout: headers after connect, and between body chunks.
    pub read_idle: Duration,
}

impl Default for PlaylistConfig {
    fn default() -> Self {
        Self {
            policy: crate::net::PublicPolicy::strict(),
            max_bytes: 16 * 1024 * 1024,
            timeout: Duration::from_secs(180),
            read_idle: Duration::from_secs(20),
        }
    }
}

impl Default for EngineConfig {
    fn default() -> Self {
        Self {
            dlna: DlnaConfig::default(),
            worker_threads: 2,
            status_poll_interval: Duration::from_secs(2),
            paused_poll_interval: Duration::from_secs(5),
            attentive_poll_interval: Duration::from_secs(1),
            stall_threshold: Duration::from_secs(20),
            event_capacity: 256,
            shutdown_timeout: Duration::from_secs(2),
            playlist: PlaylistConfig::default(),
        }
    }
}

/// Largest TV guide download, as sent (guides are usually sent packed).
const MAX_GUIDE_DOWNLOAD: u64 = 64 * 1024 * 1024;
const GUIDE_TIMEOUT: Duration = Duration::from_secs(300);

/// Reads the chunks of a download as one file.
struct ChunkReader {
    chunks: std::sync::mpsc::Receiver<Vec<u8>>,
    current: std::io::Cursor<Vec<u8>>,
}

impl ChunkReader {
    fn new(chunks: std::sync::mpsc::Receiver<Vec<u8>>) -> Self {
        Self {
            chunks,
            current: std::io::Cursor::default(),
        }
    }
}

impl std::io::Read for ChunkReader {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        loop {
            let n = self.current.read(buf)?;
            if n > 0 || buf.is_empty() {
                return Ok(n);
            }
            match self.chunks.recv() {
                Ok(next) => self.current = std::io::Cursor::new(next),
                Err(_) => return Ok(0),
            }
        }
    }
}

/// Options for continuous discovery.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscoveryOptions {
    /// Listening window per scan round.
    pub scan_duration: Duration,
    /// Pause between rounds.
    pub interval: Duration,
}

impl Default for DiscoveryOptions {
    fn default() -> Self {
        Self {
            scan_duration: Duration::from_secs(3),
            interval: Duration::from_secs(30),
        }
    }
}

/// How to cast something, beyond its address.
#[derive(Debug, Clone, Default)]
pub struct CastOptions {
    /// Request headers the source needs (DL-06, ADR-0002). A DLNA TV can't send them, so the
    /// phone fetches the source with them.
    pub headers: StreamHeaders,
    /// Subtitles for the TV to show, if it does that at all ([`crate::media`]).
    pub subtitles: Option<Subtitles>,
    /// Language and picture quality, for a stream that comes in several.
    pub choice: Choice,
}

/// A link on its way to the TV.
struct Link {
    url: ValidatedMediaUrl,
    title: Option<String>,
    start: Duration,
    subtitles: Option<Arc<Subtitles>>,
    choice: Choice,
}

struct DiscoveryTask {
    cancel: CancellationToken,
    task: JoinHandle<()>,
}

struct Inner {
    config: EngineConfig,
    backends: Vec<Arc<dyn CastBackend>>,
    events: broadcast::Sender<EngineEvent>,
    status: Arc<watch::Sender<PlaybackStatus>>,
    shutdown: CancellationToken,
    session: Mutex<Option<SessionHandle>>,
    discovery: Mutex<Option<DiscoveryTask>>,
    interface: Mutex<Option<Ipv4Addr>>,
    network_changed: Notify,
    /// Fires when somebody subscribes to events (wakes a suspended status poll).
    observed: Arc<Notify>,
    media: crate::serve::MediaServer,
    /// Created on first use: TLS needs the platform verifier, which Android initialises
    /// after process start.
    public_http: Mutex<Option<crate::net::PublicHttpClient>>,
    /// Client for the live-stream relay ([`crate::net::PublicPolicy::streams`]), created on
    /// first use for the same reason.
    stream_http: Mutex<Option<crate::net::PublicHttpClient>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    // Guarded values are plain Options replaced atomically, so poisoning cannot leave them
    // half-updated.
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The Zinc Cast engine. Create one per process (or per test), and call
/// [`Engine::shutdown`] when done. Dropping the engine also shuts it down.
pub struct Engine {
    runtime: Mutex<Option<Runtime>>,
    handle: Handle,
    inner: Arc<Inner>,
}

impl Engine {
    /// Creates an engine with the DLNA backend.
    ///
    /// # Errors
    /// [`CoreError::Internal`] if the runtime, TLS or HTTP client cannot be initialised.
    pub fn new(config: EngineConfig) -> Result<Self> {
        let dlna: Arc<dyn CastBackend> = Arc::new(DlnaBackend::new(config.dlna.clone())?);
        Self::with_backends(config, vec![dlna])
    }

    /// Creates an engine with explicit backends (used by tests with mock backends).
    ///
    /// # Errors
    /// [`CoreError::Internal`] if the runtime cannot be created.
    pub fn with_backends(
        config: EngineConfig,
        backends: Vec<Arc<dyn CastBackend>>,
    ) -> Result<Self> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(config.worker_threads.max(1))
            .thread_name("zinc-core")
            .enable_all()
            .build()
            .map_err(|e| CoreError::internal(format!("Tokio runtime: {e}")))?;
        let (events, _) = broadcast::channel(config.event_capacity.max(16));
        let (status, _) = watch::channel(PlaybackStatus::default());
        let shutdown = CancellationToken::new();
        let media =
            crate::serve::MediaServer::new(shutdown.clone(), config.dlna.policy.allow_loopback);
        Ok(Self {
            handle: runtime.handle().clone(),
            runtime: Mutex::new(Some(runtime)),
            inner: Arc::new(Inner {
                config,
                backends,
                events,
                status: Arc::new(status),
                shutdown,
                session: Mutex::new(None),
                discovery: Mutex::new(None),
                interface: Mutex::new(None),
                network_changed: Notify::new(),
                observed: Arc::new(Notify::new()),
                media,
                public_http: Mutex::new(None),
                stream_http: Mutex::new(None),
            }),
        })
    }

    // ---------------------------------------------------------------- events

    /// Subscribes to events (see [`events`] for the delivery contract).
    #[must_use]
    pub fn subscribe(&self) -> EventSubscription {
        let sub =
            EventSubscription::new(self.inner.events.subscribe(), self.inner.shutdown.clone());
        self.inner.observed.notify_one();
        sub
    }

    /// Number of live event subscriptions (diagnostics).
    #[must_use]
    pub fn subscriber_count(&self) -> usize {
        self.inner.events.receiver_count()
    }

    // ---------------------------------------------------------------- discovery

    /// Runs one discovery round across all backends and returns the known renderers.
    /// Changes are also published as events.
    ///
    /// # Errors
    /// [`CoreError::NetworkUnavailable`], [`CoreError::OperationCancelled`],
    /// [`CoreError::ShutDown`].
    pub async fn scan(&self, duration: Duration) -> Result<Vec<RendererInfo>> {
        let inner = self.inner.clone();
        let res = self
            .run(async move {
                let req = ScanRequest {
                    duration,
                    interface: *lock(&inner.interface),
                };
                let cancel = inner.shutdown.child_token();
                inner.scan_all(&req, &cancel).await?;
                Ok(inner.renderers())
            })
            .await;
        self.inner.emit(EngineEvent::OperationCompleted {
            operation: Operation::Scan,
            error: res.as_ref().err().cloned(),
        });
        res
    }

    /// Starts continuous discovery. Rounds repeat every `interval`, and immediately after a
    /// network change. A running discovery is replaced.
    ///
    /// # Errors
    /// [`CoreError::ShutDown`].
    pub fn start_discovery(&self, options: DiscoveryOptions) -> Result<()> {
        self.ensure_running()?;
        self.stop_discovery_inner();
        let inner = self.inner.clone();
        let cancel = self.inner.shutdown.child_token();
        let token = cancel.clone();
        let task = self.handle.spawn(async move {
            inner.emit(EngineEvent::DiscoveryStateChanged { active: true });
            loop {
                let req = ScanRequest {
                    duration: options.scan_duration,
                    interface: *lock(&inner.interface),
                };
                match inner.scan_all(&req, &token).await {
                    Err(CoreError::OperationCancelled) => break,
                    Err(e) => {
                        log::warn!("[discovery] round failed: {e}");
                        inner.emit(EngineEvent::OperationCompleted {
                            operation: Operation::Scan,
                            error: Some(e),
                        });
                    }
                    Ok(()) => inner.emit(EngineEvent::OperationCompleted {
                        operation: Operation::Scan,
                        error: None,
                    }),
                }
                tokio::select! {
                    biased;
                    () = token.cancelled() => break,
                    () = inner.network_changed.notified() => {}
                    () = tokio::time::sleep(options.interval) => {}
                }
            }
            inner.emit(EngineEvent::DiscoveryStateChanged { active: false });
        });
        *lock(&self.inner.discovery) = Some(DiscoveryTask { cancel, task });
        Ok(())
    }

    /// Stops continuous discovery (idempotent). The task exits at its next await point.
    pub fn stop_discovery(&self) {
        self.stop_discovery_inner();
    }

    /// Whether continuous discovery is running.
    #[must_use]
    pub fn is_discovering(&self) -> bool {
        lock(&self.inner.discovery)
            .as_ref()
            .is_some_and(|d| !d.task.is_finished())
    }

    fn stop_discovery_inner(&self) {
        if let Some(d) = lock(&self.inner.discovery).take() {
            d.cancel.cancel();
        }
    }

    /// Adds a renderer by explicit address (DLNA: device description URL, or the
    /// plain IPv4 address of a device that answers a unicast search). This is the
    /// manual-pairing path for networks or platforms without multicast.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`], [`CoreError::InvalidDevice`], network errors.
    pub async fn add_renderer(&self, address: String) -> Result<RendererInfo> {
        let inner = self.inner.clone();
        self.run(async move {
            let mut last_err = None;
            for b in &inner.backends {
                match b.add_by_address(&address).await {
                    Ok((info, change)) => {
                        let conflict = match &change {
                            Some(RendererChange::Conflict { trusted_address, .. }) => Some(*trusted_address),
                            _ => None,
                        };
                        inner.publish_changes(change.into_iter().collect());
                        if let Some(trusted) = conflict {
                            return Err(CoreError::InvalidDevice {
                                detail: format!(
                                    "{} is already known at {trusted}; a second address is refused while it is live",
                                    info.id
                                ),
                            });
                        }
                        return Ok(info);
                    }
                    Err(e) => last_err = Some(e),
                }
            }
            Err(last_err.unwrap_or_else(|| CoreError::device("no backend accepted the address")))
        })
        .await
    }

    /// Currently known renderers across backends.
    #[must_use]
    pub fn renderers(&self) -> Vec<RendererInfo> {
        self.inner.renderers()
    }

    // ---------------------------------------------------------------- session

    /// Selects a renderer and starts its session actor, replacing any previous session.
    ///
    /// # Errors
    /// [`CoreError::RendererNotFound`], [`CoreError::ShutDown`].
    pub async fn select_renderer(&self, id: String) -> Result<RendererInfo> {
        let inner = self.inner.clone();
        let handle = self.handle.clone();
        self.run(async move {
            let backend = inner
                .backends
                .iter()
                .find(|b| b.renderers().iter().any(|r| r.id == id))
                .ok_or_else(|| CoreError::RendererNotFound { id: id.clone() })?;
            let session = backend.open_session(&id)?;
            let new = session::spawn(
                &handle,
                session,
                inner.status.clone(),
                inner.events.clone(),
                ActorConfig {
                    poll_interval: inner.config.status_poll_interval,
                    paused_poll_interval: inner.config.paused_poll_interval,
                    attentive_poll_interval: inner.config.attentive_poll_interval,
                    observed: inner.observed.clone(),
                    stall_threshold: inner.config.stall_threshold,
                    media: Some(inner.media.clone()),
                },
                inner.shutdown.child_token(),
            );
            let info = new.info.clone();
            if let Some(old) = lock(&inner.session).replace(new) {
                old.cancel.cancel();
            }
            inner.emit(EngineEvent::RendererSelected(info.clone()));
            Ok(info)
        })
        .await
    }

    /// The selected renderer, if any.
    #[must_use]
    pub fn selected_renderer(&self) -> Option<RendererInfo> {
        lock(&self.inner.session).as_ref().map(|s| s.info.clone())
    }

    /// Casts a direct media URL to the selected renderer.
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`], [`CoreError::NoRendererSelected`], renderer errors.
    ///
    /// HLS links (`.m3u8`, i.e. live TV) are not given to the TV directly: they are relayed
    /// through this device as continuous MPEG-TS (see [`crate::relay`] for why). The stream is
    /// checked first, so an unplayable channel fails here with a clear error.
    ///
    /// A `#t=90` at the end of `url` (a [media fragment](https://www.w3.org/TR/media-frags/))
    /// asks for a relayed video to begin there. Everything else begins at the start and is told
    /// to [`Self::seek`] once it plays; the position in [`Self::playback_status`] shows which.
    pub async fn cast(&self, url: String, title: Option<String>) -> Result<()> {
        self.cast_with(url, title, CastOptions::default())
            .await
            .map(drop)
    }

    /// [`Self::cast`] with [`CastOptions`]. Returns whether the TV was given the subtitles; it may
    /// ignore them all the same, and doesn't say so.
    ///
    /// # Errors
    /// Those of [`Self::cast`], and [`CoreError::UnsupportedMedia`] for a source that needs
    /// headers and can't be carried by the phone (it would fail on the TV).
    pub async fn cast_with(
        &self,
        url: String,
        title: Option<String>,
        options: CastOptions,
    ) -> Result<bool> {
        let CastOptions {
            headers,
            subtitles,
            choice,
        } = options;
        let (url, start) = split_start(&url);
        let mut link = Link {
            url: ValidatedMediaUrl::parse(url)?,
            title: clean_title(title),
            start,
            subtitles: subtitles.map(Arc::new),
            choice,
        };
        let url = &link.url;
        // Only public sources are relayed (the relay never fetches from the LAN). HLS on the
        // LAN, e.g. a home media server, is handed to the TV directly as before.
        let public = crate::net::PublicPolicy::streams()
            .validate_url(url.as_str())
            .is_ok();
        let client = || -> Result<_> {
            let client = self.stream_client()?;
            Ok(if headers.is_empty() {
                client
            } else {
                client.with_request_headers(&headers)
            })
        };
        if url.is_hls() && public {
            return self.cast_via_relay(link, client()?).await;
        }
        // Public https files go through the phone too: TVs such as the LG webOS TV can't fetch
        // https at all (UPnP 716). DASH is refused by the probe as a web page / unsupported.
        if public && url.url().scheme() == "https" {
            return self.cast_via_proxy(link, client()?).await;
        }
        if !headers.is_empty() {
            return Err(CoreError::UnsupportedMedia {
                detail: "this channel needs request headers the TV can't send".into(),
            });
        }
        let ours = self.inner.media.serves(url.url());
        let mut byte_seekable = ours;
        if public && !ours {
            // A TV told nothing about a file believes it can't seek in it (LG webOS answers
            // `Seek` with 200 and plays on). Not being able to look doesn't stop the cast.
            match self.probe_public(client()?, url).await {
                Ok(crate::source::Probed::Hls) => {
                    return self.cast_via_relay(link, client()?).await
                }
                // Subtitles need a place on this phone next to the video.
                Ok(crate::source::Probed::File(_)) if link.subtitles.is_some() => {
                    return self.cast_via_proxy(link, client()?).await
                }
                Ok(crate::source::Probed::File(f)) => byte_seekable = f.seekable(),
                Err(e) => log::info!("[engine] the source can't be looked at first: {e}"),
            }
        }
        if ours {
            // Subtitles of the cast before this one go, too.
            self.inner.media.detach_srt(url.url());
        } else {
            // Something else replaces a live channel: end its relay.
            self.inner.media.stop_relays();
            link.subtitles = None;
        }
        self.load(MediaRequest {
            subtitle: self.subtitle_for(&link.url, link.subtitles),
            url: link.url,
            title: link.title,
            byte_seekable,
            live: false,
            vod: None,
            origin: None,
        })
        .await
    }

    /// Puts `subtitles` next to the shared `url`.
    fn subtitle_for(
        &self,
        url: &ValidatedMediaUrl,
        subtitles: Option<Arc<Subtitles>>,
    ) -> Option<String> {
        self.inner.media.attach_srt(url.url(), subtitles?).ok()
    }

    /// Gives `media` to the TV; returns whether it has subtitles.
    async fn load(&self, media: MediaRequest) -> Result<bool> {
        let url = media.url.url().clone();
        self.command(Command::Load(Box::new(media))).await?;
        // They are taken away again if the TV refuses the video with them.
        Ok(self.inner.media.srt_url(&url).is_some())
    }

    /// The languages and picture qualities of a public HLS stream; none for anything else.
    ///
    /// # Errors
    /// Download errors, [`CoreError::UnsupportedMedia`], [`CoreError::ShutDown`].
    pub async fn stream_choices(&self, url: String, headers: StreamHeaders) -> Result<Choices> {
        let url = ValidatedMediaUrl::parse(split_start(&url).0)?;
        let source = crate::net::PublicPolicy::streams().validate_url(url.as_str())?;
        let mut client = self.stream_client()?;
        if !headers.is_empty() {
            client = client.with_request_headers(&headers);
        }
        self.run(async move {
            if !url.is_hls() {
                let found = crate::source::probe(&client, &source).await?;
                if !matches!(found, crate::source::Probed::Hls) {
                    return Ok(Choices::default());
                }
            }
            crate::relay::choices(&client, &source).await
        })
        .await
    }

    /// Casts a file whose sound the platform converts on the way ([`crate::converted`]). `origin`
    /// is what the status reports as the `media_url`. The platform must already answer what
    /// `film` asks for: many TVs answer only once they have something to show. Returns whether
    /// the TV was given the subtitles.
    ///
    /// # Errors
    /// [`CoreError::NoRendererSelected`], renderer errors.
    pub async fn cast_converted(
        &self,
        film: &crate::converted::ConvertedFilm,
        title: Option<String>,
        origin: String,
        start: Duration,
        subtitles: Option<Subtitles>,
    ) -> Result<bool> {
        let (source, found) = film.source()?;
        let link = Link {
            url: ValidatedMediaUrl::parse(source.as_str())?,
            title: clean_title(title),
            start,
            subtitles: subtitles.map(Arc::new),
            choice: Choice::default(),
        };
        let fetcher = film.fetcher();
        self.relay(link, source, found, fetcher, origin).await
    }

    /// Casts a playlist stream that needs request headers (DL-06, ADR-0002). A DLNA TV can't
    /// send them, so the phone fetches the source with them: public HLS through the relay,
    /// public https through the proxy. Anything else is refused (it would fail on the TV).
    /// Empty `headers` behave exactly like [`Self::cast`].
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for a headered source the phone can't carry, plus the
    /// errors of [`Self::cast`].
    pub async fn cast_with_headers(
        &self,
        url: String,
        title: Option<String>,
        headers: StreamHeaders,
    ) -> Result<()> {
        let options = CastOptions {
            headers,
            ..CastOptions::default()
        };
        self.cast_with(url, title, options).await.map(drop)
    }

    /// Looks at what a public link delivers.
    async fn probe_public(
        &self,
        client: crate::net::PublicHttpClient,
        url: &ValidatedMediaUrl,
    ) -> Result<crate::source::Probed> {
        let source = crate::net::PublicPolicy::streams().validate_url(url.as_str())?;
        self.run(async move { crate::source::probe(&client, &source).await })
            .await
    }

    async fn cast_via_relay(
        &self,
        link: Link,
        client: crate::net::PublicHttpClient,
    ) -> Result<bool> {
        self.ensure_running()?;
        if self.selected_renderer().is_none() {
            return Err(CoreError::NoRendererSelected);
        }
        let source = crate::net::PublicPolicy::streams().validate_url(link.url.as_str())?;
        let fetcher: Arc<dyn crate::relay::Fetch> = Arc::new(client);
        let found = {
            let (fetcher, source, choice) = (fetcher.clone(), source.clone(), link.choice.clone());
            self.run(async move { crate::relay::probe(&*fetcher, &source, &choice).await })
                .await?
        };
        let origin = link.url.as_str().to_string();
        self.relay(link, source, found, fetcher, origin).await
    }

    /// Shares `source`, whose contents are `found`, as one stream and gives it to the TV.
    async fn relay(
        &self,
        link: Link,
        source: url::Url,
        found: Resolved,
        fetcher: Arc<dyn crate::relay::Fetch>,
        origin: String,
    ) -> Result<bool> {
        self.ensure_running()?;
        let renderer = self
            .selected_renderer()
            .ok_or(CoreError::NoRendererSelected)?;
        let peer = renderer.address;
        let local = match *lock(&self.inner.interface) {
            Some(ip) => ip,
            None => crate::serve::local_address_towards(peer)?,
        };
        let server = self.inner.media.clone();
        let handle = self.handle.clone();
        let Link {
            title,
            start,
            subtitles,
            choice,
            ..
        } = link;
        let (relay_url, vod) = self
            .run(async move {
                let vod = found.playlist.total_duration().map(|duration| VodSpan {
                    duration,
                    // So close to the end there is nothing left to watch.
                    start: if start + MIN_REST < duration {
                        start
                    } else {
                        Duration::ZERO
                    },
                });
                let start = vod.map_or(Duration::ZERO, |v| v.start);
                let known = vod.map(|_| Arc::new(found));
                let url = server
                    .share_live(&handle, source, fetcher, known, choice, start, peer, local)
                    .await?;
                Ok((url, vod))
            })
            .await?;
        log::info!("[engine] casting through the relay ({vod:?})");
        let url = ValidatedMediaUrl::parse(&relay_url)?;
        let result = self
            .load(MediaRequest {
                // A live channel has no place in a subtitle file.
                subtitle: self.subtitle_for(&url, subtitles.filter(|_| vod.is_some())),
                url,
                title,
                byte_seekable: false,
                live: true,
                vod,
                origin: Some(origin),
            })
            .await;
        if result.is_err() {
            self.inner.media.stop_relays();
        }
        result
    }

    async fn cast_via_proxy(
        &self,
        link: Link,
        client: crate::net::PublicHttpClient,
    ) -> Result<bool> {
        self.ensure_running()?;
        let renderer = self
            .selected_renderer()
            .ok_or(CoreError::NoRendererSelected)?;
        let peer = renderer.address;
        let local = match *lock(&self.inner.interface) {
            Some(ip) => ip,
            None => crate::serve::local_address_towards(peer)?,
        };
        let source = crate::net::PublicPolicy::streams().validate_url(link.url.as_str())?;
        if crate::source::kind_of(&source) == crate::source::SourceKind::Dash {
            return Err(CoreError::UnsupportedMedia {
                detail: "DASH streams can't be sent to DLNA TVs".into(),
            });
        }
        let crate::source::Probed::File(info) =
            self.probe_public(client.clone(), &link.url).await?
        else {
            return self.cast_via_relay(link, client).await;
        };
        let server = self.inner.media.clone();
        let handle = self.handle.clone();
        let name = link.url.default_title();
        let (proxy_url, seekable) = self
            .run(async move {
                let seekable = info.seekable();
                let u = server
                    .share_proxy(&handle, source, client, info, &name, peer, local)
                    .await?;
                Ok((u, seekable))
            })
            .await?;
        log::info!("[engine] casting a web video through the phone (seekable: {seekable})");
        let url = ValidatedMediaUrl::parse(&proxy_url)?;
        let result = self
            .load(MediaRequest {
                subtitle: self.subtitle_for(&url, link.subtitles),
                url,
                title: link.title,
                byte_seekable: seekable,
                live: false,
                vod: None,
                origin: Some(link.url.as_str().to_string()),
            })
            .await;
        if result.is_err() {
            self.inner.media.stop_relays();
        }
        result
    }

    /// The client for stream relays, proxies and checks ([`crate::net::PublicPolicy::streams`]).
    fn stream_client(&self) -> Result<crate::net::PublicHttpClient> {
        let mut slot = lock(&self.inner.stream_http);
        if let Some(c) = slot.as_ref() {
            return Ok(c.clone());
        }
        let c = crate::net::PublicHttpClient::for_streams(crate::net::PublicPolicy::streams())?;
        *slot = Some(c.clone());
        Ok(c)
    }

    /// Checks whether a media URL found on a web page can be cast, without casting it: it
    /// fetches exactly what the TV path would (see [`crate::source`]). A source on the local
    /// network is not fetched from the phone and reports [`crate::source::Verdict::LocalNetwork`].
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for a URL that is not http(s); [`CoreError::ShutDown`].
    pub async fn check_media(&self, url: String) -> Result<crate::source::MediaCheck> {
        let media = ValidatedMediaUrl::parse(&url)?;
        let kind = crate::source::kind_of(media.url());
        let Ok(source) = crate::net::PublicPolicy::streams().validate_url(media.as_str()) else {
            let lan = match media.url().host() {
                Some(url::Host::Ipv4(ip)) => ip.is_private() || ip.is_link_local(),
                _ => false,
            };
            return Ok(crate::source::MediaCheck {
                verdict: if lan {
                    crate::source::Verdict::LocalNetwork
                } else {
                    crate::source::Verdict::Unsupported
                },
                kind,
                mime: Some(media.mime_type().to_string()),
                http_status: None,
                size: None,
                seekable: false,
                detail: if lan {
                    "on your local network; the TV loads it directly".into()
                } else {
                    "this link can't be opened safely".into()
                },
            });
        };
        let client = self.stream_client()?;
        self.run(async move { Ok(crate::source::check(&client, &source).await) })
            .await
    }

    /// # Errors
    /// See [`Engine::cast`].
    pub async fn play(&self) -> Result<()> {
        self.command(Command::Play).await.map(drop)
    }

    /// # Errors
    /// See [`Engine::cast`].
    pub async fn pause(&self) -> Result<()> {
        self.command(Command::Pause).await.map(drop)
    }

    /// # Errors
    /// See [`Engine::cast`].
    pub async fn stop(&self) -> Result<()> {
        let r = self.command(Command::Stop).await.map(drop);
        // A live relay has nothing to resume from; end it with the cast.
        self.inner.media.stop_relays();
        r
    }

    /// Seeks (REL_TIME, whole seconds). Refused unless the renderer is playing or paused
    /// (quirk Q05).
    ///
    /// # Errors
    /// [`CoreError::InvalidState`] and renderer errors.
    pub async fn seek(&self, position: Duration) -> Result<()> {
        self.command(Command::Seek(position)).await.map(drop)
    }

    /// # Errors
    /// Renderer errors; [`CoreError::InvalidState`] without RenderingControl.
    pub async fn set_volume(&self, volume: u8) -> Result<()> {
        self.command(Command::SetVolume(volume.min(100)))
            .await
            .map(drop)
    }

    /// # Errors
    /// Renderer errors; [`CoreError::InvalidState`] without RenderingControl.
    pub async fn volume(&self) -> Result<u8> {
        match self.command(Command::GetVolume).await? {
            Reply::Volume(v) => Ok(v),
            other => Err(CoreError::internal(format!("unexpected reply {other:?}"))),
        }
    }

    /// Mutes or unmutes the renderer.
    ///
    /// # Errors
    /// Renderer errors; [`CoreError::InvalidState`] if it has no mute control.
    pub async fn set_muted(&self, muted: bool) -> Result<()> {
        self.command(Command::SetMute(muted)).await.map(drop)
    }

    /// # Errors
    /// As [`Self::set_muted`].
    pub async fn muted(&self) -> Result<bool> {
        match self.command(Command::GetMute).await? {
            Reply::Mute(m) => Ok(m),
            other => Err(CoreError::internal(format!("unexpected reply {other:?}"))),
        }
    }

    /// Queries the renderer now and returns the updated status.
    ///
    /// # Errors
    /// Renderer errors.
    pub async fn refresh_status(&self) -> Result<PlaybackStatus> {
        match self.command(Command::Refresh).await? {
            Reply::Status(s) => Ok(s),
            other => Err(CoreError::internal(format!("unexpected reply {other:?}"))),
        }
    }

    /// The latest known playback status (no network).
    #[must_use]
    pub fn playback_status(&self) -> PlaybackStatus {
        self.inner.status.borrow().clone()
    }

    // ---------------------------------------------------------------- local media

    /// Converts subtitle files and serves them next to the video that is shared at `media_url`
    /// (from [`Engine::share_file`] or a relayed cast), each shifted by `offset`. Returns one URL
    /// per file; calling it again replaces them. See [`crate::subtitles`] and [`crate::serve`].
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for a file without usable subtitles or over a limit,
    /// [`CoreError::InvalidState`] if `media_url` isn't shared.
    pub fn attach_subtitles(
        &self,
        media_url: &str,
        files: &[Vec<u8>],
        offset_ms: i64,
    ) -> Result<Vec<String>> {
        self.ensure_running()?;
        let url = url::Url::parse(media_url).map_err(|_| CoreError::InvalidState {
            detail: "subtitles need an active share".into(),
        })?;
        let tracks = files
            .iter()
            .map(|f| crate::subtitles::to_webvtt(f, None, offset_ms))
            .collect::<std::result::Result<Vec<_>, _>>()?;
        self.inner.media.attach_subtitles(&url, tracks)
    }

    /// Shares a file on this device with the selected renderer and returns the URL to pass to
    /// [`Engine::cast`]. Only that renderer may fetch it; any previous share is revoked. See
    /// [`crate::serve`] for the security model.
    ///
    /// # Errors
    /// [`CoreError::NoRendererSelected`], [`CoreError::NetworkUnavailable`] (no route to the
    /// renderer), [`CoreError::UnsupportedMedia`] (unreadable or empty file).
    pub async fn share_file(
        &self,
        file: std::fs::File,
        mime: Option<String>,
        file_name: String,
    ) -> Result<String> {
        self.ensure_running()?;
        let renderer = self
            .selected_renderer()
            .ok_or(CoreError::NoRendererSelected)?;
        self.share_file_with(file, mime, file_name, renderer.address)
            .await
    }

    /// Shares a file on this device with a receiver the engine did not discover — a Chromecast,
    /// whose address the app's Google Cast session knows — and returns the URL for that receiver
    /// to load. Same server, token, expiry and one-share rules as [`Engine::share_file`]: only
    /// `peer` may fetch the file, and any previous share is revoked.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] unless `peer` is a unicast IPv4 address on a private or
    /// link-local network (the DLNA endpoint policy: no public, loopback, multicast or IPv6
    /// peers), [`CoreError::NetworkUnavailable`] (no route), [`CoreError::UnsupportedMedia`].
    pub async fn share_file_to(
        &self,
        file: std::fs::File,
        mime: Option<String>,
        file_name: String,
        peer: std::net::IpAddr,
    ) -> Result<String> {
        self.ensure_running()?;
        let peer = self.inner.config.dlna.policy.check_peer_ip(peer)?;
        self.share_file_with(file, mime, file_name, peer).await
    }

    async fn share_file_with(
        &self,
        file: std::fs::File,
        mime: Option<String>,
        file_name: String,
        peer: std::net::Ipv4Addr,
    ) -> Result<String> {
        let local = match *lock(&self.inner.interface) {
            Some(ip) => ip,
            None => crate::serve::local_address_towards(peer)?,
        };
        // The type comes from the platform (a content provider): it must be a clean media type
        // before it reaches the response header and DIDL metadata, and it must be true.
        let head = crate::serve::file_head(&file, crate::media::FILE_HEAD_BYTES);
        let mime = crate::media::file_type(mime.as_deref(), &file_name, &head);
        let server = self.inner.media.clone();
        let handle = self.handle.clone();
        self.run(async move {
            server
                .share(&handle, file, &mime, &file_name, peer, local)
                .await
        })
        .await
    }

    /// Revokes the shared file and closes the media server. Idempotent.
    pub fn stop_sharing(&self) {
        self.inner.media.stop();
    }

    /// Whether a file on this device is currently shared.
    #[must_use]
    pub fn is_sharing(&self) -> bool {
        self.inner.media.is_sharing()
    }

    // ---------------------------------------------------------------- live playlists

    /// Downloads and parses an M3U playlist from a public HTTPS source.
    ///
    /// The download runs on the engine runtime under [`crate::net::public`]'s policy
    /// (HTTPS only, public addresses only, size cap, deadline). Redirects are followed
    /// and re-validated per hop. Dropping the returned future aborts the download.
    ///
    /// # Errors
    /// [`CoreError::InvalidEndpoint`] (URL or redirect hop refused by policy, TLS failure),
    /// [`CoreError::SourceUnavailable`] (unreachable, HTTP error status, cut off),
    /// [`CoreError::Timeout`], [`CoreError::ResponseTooLarge`],
    /// [`CoreError::InvalidPlaylist`], [`CoreError::OperationCancelled`],
    /// [`CoreError::ShutDown`].
    pub async fn fetch_playlist(&self, url: String) -> Result<crate::playlist::ParsedPlaylist> {
        self.ensure_running()?;
        let cfg = self.inner.config.playlist;
        let url = cfg.policy.validate_url(&url)?;
        let client = self.public_client()?;
        self.run(async move {
            let resp = client
                .get_with_idle(&url, cfg.max_bytes, cfg.read_idle, cfg.timeout)
                .await?;
            // Parsing is CPU-bound (bounded by max_bytes); keep it off the async workers that
            // poll the TV.
            tokio::task::spawn_blocking(move || crate::playlist::parse_m3u(&resp.body))
                .await
                .map_err(|_| CoreError::internal("playlist parser task failed"))?
        })
        .await
    }

    /// Starts a playlist download with progress and cancellation (WP-4b). Same network rules as
    /// [`Engine::fetch_playlist`]. With `validators` the request is conditional and may end in `NotModified`.
    ///
    /// # Errors
    /// [`CoreError::ShutDown`] if the engine is stopped; [`CoreError::InvalidEndpoint`] if the URL is refused by policy;
    /// [`CoreError::Internal`] if the HTTP client can't be created. Download errors arrive through `PlaylistFetch::result`.
    pub fn start_playlist_fetch(
        &self,
        url: String,
        validators: Option<Validators>,
    ) -> Result<PlaylistFetch> {
        self.ensure_running()?;
        let cfg = self.inner.config.playlist;
        let url = cfg.policy.validate_url(&url)?;
        let client = self.public_client()?;
        Ok(playlist_fetch::start(
            &self.handle,
            self.inner.shutdown.clone(),
            client,
            cfg,
            url,
            validators.map(Validators::sanitized),
        ))
    }

    /// The client for public text sources, made at first use.
    fn public_client(&self) -> Result<crate::net::PublicHttpClient> {
        let mut slot = lock(&self.inner.public_http);
        if let Some(c) = slot.as_ref() {
            return Ok(c.clone());
        }
        let c = crate::net::PublicHttpClient::new(self.inner.config.playlist.policy)?;
        *slot = Some(c.clone());
        Ok(c)
    }

    // ---------------------------------------------------------------- filter lists and guides

    /// Downloads an ad filter list ([`crate::ads`]) under the network rules of playlists. With
    /// `validators` of the saved copy, `Ok(None)` for the text means that copy is current.
    ///
    /// # Errors
    /// As [`Engine::fetch_playlist`]; [`CoreError::UnsupportedMedia`] if it isn't a filter list.
    pub async fn fetch_filter_list(
        &self,
        url: String,
        validators: Option<Validators>,
    ) -> Result<(Option<String>, Validators)> {
        let cfg = self.inner.config.playlist;
        let url = cfg.policy.validate_url(&url)?;
        let client = self.public_client()?;
        self.run(async move {
            let limits = crate::net::public::StreamLimits {
                max_bytes: crate::ads::MAX_LIST_BYTES as u64,
                read_idle: cfg.read_idle,
                ceiling: cfg.timeout,
            };
            let validators = validators.map(Validators::sanitized);
            let mut body = Vec::new();
            let outcome = client
                .get_conditional_streaming(
                    &url,
                    limits,
                    validators.as_ref().filter(|v| !v.is_empty()),
                    |_| {},
                    |chunk| {
                        body.extend_from_slice(chunk);
                        Ok(())
                    },
                )
                .await?;
            match outcome {
                crate::net::public::ConditionalOutcome::NotModified { validators } => {
                    Ok((None, validators))
                }
                crate::net::public::ConditionalOutcome::Body { validators, .. } => {
                    let text = String::from_utf8_lossy(&body).into_owned();
                    crate::ads::check_list(&text)?;
                    Ok((Some(text), validators))
                }
            }
        })
        .await
    }

    /// Downloads a TV guide (XMLTV, plain or gzip) under the network rules of playlists and keeps
    /// the programmes of the `wanted` channels between `from_ms` and `to_ms` ([`crate::guide`]).
    /// The file itself is never kept.
    ///
    /// # Errors
    /// As [`Engine::fetch_playlist`].
    pub async fn fetch_guide(
        &self,
        url: String,
        wanted: Vec<crate::guide::WantedChannel>,
        from_ms: i64,
        to_ms: i64,
    ) -> Result<Vec<crate::guide::ChannelGuide>> {
        let cfg = self.inner.config.playlist;
        let url = cfg.policy.validate_url(&url)?;
        let client = self.public_client()?;
        self.run(async move {
            let (tx, rx) = std::sync::mpsc::channel::<Vec<u8>>();
            // Unpacking and reading are CPU work: not on the workers that poll the TV. When the
            // download ends in any way the sender is dropped and the reader sees the end.
            let reading = tokio::task::spawn_blocking(move || {
                crate::guide::read_guide(ChunkReader::new(rx), &wanted, from_ms, to_ms)
            });
            let limits = crate::net::public::StreamLimits {
                max_bytes: MAX_GUIDE_DOWNLOAD,
                read_idle: cfg.read_idle,
                ceiling: GUIDE_TIMEOUT,
            };
            client
                .get_conditional_streaming(
                    &url,
                    limits,
                    None,
                    |_| {},
                    move |chunk| {
                        // The reader may stop early (not a guide, or enough read): its answer counts.
                        let _ = tx.send(chunk.to_vec());
                        Ok(())
                    },
                )
                .await?;
            reading
                .await
                .map_err(|_| CoreError::internal("guide reader task failed"))?
        })
        .await
    }

    // ---------------------------------------------------------------- platform signals

    /// Informs the engine of a network change. `interface` is the local IPv4 address to use
    /// for discovery (e.g. Wi-Fi). Continuous discovery runs a new round immediately.
    pub fn notify_network_changed(&self, available: bool, interface: Option<Ipv4Addr>) {
        *lock(&self.inner.interface) = if available { interface } else { None };
        self.inner.emit(EngineEvent::NetworkChanged {
            available,
            interface,
        });
        if available {
            self.inner.network_changed.notify_waiters();
        }
    }

    // ---------------------------------------------------------------- lifecycle

    /// Whether [`Engine::shutdown`] has been called.
    #[must_use]
    pub fn is_shut_down(&self) -> bool {
        self.inner.shutdown.is_cancelled()
    }

    /// Shuts the engine down: emits `EngineShutDown`, cancels all operations, stops
    /// discovery and the session, then stops the runtime (bounded by
    /// [`EngineConfig::shutdown_timeout`]). Idempotent. Every later call returns
    /// [`CoreError::ShutDown`].
    pub fn shutdown(&self) {
        let Some(runtime) = lock(&self.runtime).take() else {
            return;
        };
        self.inner.emit(EngineEvent::EngineShutDown);
        self.inner.shutdown.cancel();
        self.inner.media.stop();
        self.stop_discovery_inner();
        if let Some(s) = lock(&self.inner.session).take() {
            s.cancel.cancel();
        }
        if Handle::try_current().is_ok() {
            // Called from inside an async context: a blocking shutdown would panic.
            runtime.shutdown_background();
        } else {
            runtime.shutdown_timeout(self.inner.config.shutdown_timeout);
        }
    }

    fn ensure_running(&self) -> Result<()> {
        if self.inner.shutdown.is_cancelled() {
            Err(CoreError::ShutDown)
        } else {
            Ok(())
        }
    }

    /// Runs `op` on the engine runtime. The returned future is runtime-agnostic, and dropping
    /// it aborts the task.
    async fn run<T, F>(&self, op: F) -> Result<T>
    where
        T: Send + 'static,
        F: Future<Output = Result<T>> + Send + 'static,
    {
        self.ensure_running()?;
        let token = self.inner.shutdown.clone();
        let task = self.handle.spawn(async move {
            tokio::select! {
                biased;
                () = token.cancelled() => Err(CoreError::ShutDown),
                r = op => r,
            }
        });
        match AbortOnDrop(task).await {
            Ok(r) => r,
            Err(e) if e.is_panic() => Err(CoreError::internal("operation panicked")),
            Err(_) => Err(if self.inner.shutdown.is_cancelled() {
                CoreError::ShutDown
            } else {
                CoreError::OperationCancelled
            }),
        }
    }

    async fn command(&self, cmd: Command) -> Result<Reply> {
        self.ensure_running()?;
        let tx = lock(&self.inner.session)
            .as_ref()
            .map(|s| s.tx.clone())
            .ok_or(CoreError::NoRendererSelected)?;
        self.run(async move {
            let (reply, rx) = oneshot::channel();
            tx.send(Request { cmd, reply })
                .await
                .map_err(|_| CoreError::InvalidState {
                    detail: "renderer session has ended; select the renderer again".into(),
                })?;
            rx.await.map_err(|_| CoreError::OperationCancelled)?
        })
        .await
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        self.shutdown();
    }
}

impl Inner {
    /// Publishes an event. Nothing is published after shutdown, so `EngineShutDown` (sent
    /// just before the shutdown token is cancelled) is always the last event.
    fn emit(&self, ev: EngineEvent) {
        if !self.shutdown.is_cancelled() {
            let _ = self.events.send(ev);
        }
    }

    fn renderers(&self) -> Vec<RendererInfo> {
        self.backends.iter().flat_map(|b| b.renderers()).collect()
    }

    async fn scan_all(&self, req: &ScanRequest, cancel: &CancellationToken) -> Result<()> {
        for b in &self.backends {
            let changes = b.scan(req, cancel).await?;
            self.publish_changes(changes);
        }
        Ok(())
    }

    fn publish_changes(&self, changes: Vec<RendererChange>) {
        for c in changes {
            self.emit(match c {
                RendererChange::Added(i) => EngineEvent::RendererDiscovered(i),
                RendererChange::Updated(i) => EngineEvent::RendererUpdated(i),
                RendererChange::Removed(i) => EngineEvent::RendererLost(i),
                RendererChange::Conflict {
                    id,
                    trusted_address,
                    rejected_address,
                } => EngineEvent::RendererConflict {
                    id,
                    trusted_address,
                    rejected_address,
                },
                RendererChange::Rejected { address, reason } => {
                    EngineEvent::RendererRejected { address, reason }
                }
            });
        }
    }
}

/// A `JoinHandle` that aborts its task when dropped.
pub struct AbortOnDrop<T>(pub JoinHandle<T>);

impl<T> Future for AbortOnDrop<T> {
    type Output = std::result::Result<T, tokio::task::JoinError>;

    fn poll(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        Pin::new(&mut self.0).poll(cx)
    }
}

impl<T> Drop for AbortOnDrop<T> {
    fn drop(&mut self) {
        self.0.abort();
    }
}

/// A video asked to begin later than this before its end begins at the start.
const MIN_REST: Duration = Duration::from_secs(5);

fn clean_title(title: Option<String>) -> Option<String> {
    title
        .map(|t| t.trim().to_string())
        .filter(|t| !t.is_empty())
}

/// Splits a `#t=<seconds>` fragment off `url`.
fn split_start(url: &str) -> (&str, Duration) {
    url.rsplit_once("#t=")
        .and_then(|(rest, t)| {
            let t = t.split(',').next()?.parse::<f64>().ok()?;
            Some((rest, Duration::try_from_secs_f64(t).ok()?))
        })
        .unwrap_or((url, Duration::ZERO))
}

#[cfg(test)]
mod start_tests {
    use super::split_start;
    use std::time::Duration;

    #[test]
    fn the_start_is_split_off_the_link() {
        for (link, url, ms) in [
            ("https://a.example/v.m3u8", "https://a.example/v.m3u8", 0),
            (
                "https://a.example/v.m3u8#t=90",
                "https://a.example/v.m3u8",
                90_000,
            ),
            (
                "https://a.example/v.mp4?x=1#t=1.5,20",
                "https://a.example/v.mp4?x=1",
                1500,
            ),
            (
                "https://a.example/v.mp4#t=-4",
                "https://a.example/v.mp4#t=-4",
                0,
            ),
            (
                "https://a.example/v.mp4#t=inf",
                "https://a.example/v.mp4#t=inf",
                0,
            ),
            (
                "https://a.example/v.mp4#part",
                "https://a.example/v.mp4#part",
                0,
            ),
        ] {
            assert_eq!(split_start(link), (url, Duration::from_millis(ms)));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn playlist_defaults_match_owner_decision() {
        let cfg = PlaylistConfig::default();
        assert_eq!(cfg.max_bytes, 16 * 1024 * 1024);
        assert_eq!(cfg.timeout, Duration::from_secs(180));
        assert_eq!(cfg.read_idle, Duration::from_secs(20));
        assert_eq!(cfg.policy, crate::net::PublicPolicy::strict());
    }
}
