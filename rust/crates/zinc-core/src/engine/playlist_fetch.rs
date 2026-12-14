//! A running playlist download with progress and cancellation (WP-4b). Network rules: `crate::net::public`.

pub use crate::net::public::Validators;

use crate::error::{CoreError, Result};
use crate::net::public::{ConditionalOutcome, PublicHttpClient, StreamLimits};
use crate::playlist::{ParsedPlaylist, StreamParser};
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use tokio::runtime::Handle;
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;
use url::Url;

use super::PlaylistConfig;

/// Where a playlist fetch is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FetchStage {
    Connecting,
    Downloading,
    Reading,
    Done,
}

impl FetchStage {
    const fn as_u8(self) -> u8 {
        match self {
            Self::Connecting => 0,
            Self::Downloading => 1,
            Self::Reading => 2,
            Self::Done => 3,
        }
    }

    const fn from_u8(v: u8) -> Self {
        match v {
            0 => Self::Connecting,
            1 => Self::Downloading,
            2 => Self::Reading,
            _ => Self::Done,
        }
    }
}

/// A snapshot of progress. `bytes_received` counts decoded body bytes; `bytes_total` is the identity
/// `Content-Length` (None if unknown or compressed); `channels` = channels parsed so far.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FetchProgress {
    pub stage: FetchStage,
    pub bytes_received: u64,
    pub bytes_total: Option<u64>,
    pub channels: u32,
}

/// Result of a fetch.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FetchOutcome {
    /// The server answered 304 to the given validators: the caller's saved copy is current.
    NotModified { validators: Validators },
    /// A new playlist and the validators to store with it (possibly empty).
    Fetched {
        playlist: ParsedPlaylist,
        validators: Validators,
    },
}

#[derive(Debug)]
struct ProgressCell {
    stage: AtomicU8,
    bytes_received: AtomicU64,
    bytes_total: AtomicU64,
    channels: AtomicU32,
}

impl ProgressCell {
    fn new() -> Self {
        Self {
            stage: AtomicU8::new(FetchStage::Connecting.as_u8()),
            bytes_received: AtomicU64::new(0),
            bytes_total: AtomicU64::new(u64::MAX),
            channels: AtomicU32::new(0),
        }
    }

    fn snapshot(&self) -> FetchProgress {
        let stage = FetchStage::from_u8(self.stage.load(Ordering::Acquire));
        let bytes_received = self.bytes_received.load(Ordering::Acquire);
        let raw_total = self.bytes_total.load(Ordering::Acquire);
        let bytes_total = if raw_total == u64::MAX {
            None
        } else {
            Some(raw_total)
        };
        let channels = self.channels.load(Ordering::Acquire);
        FetchProgress {
            stage,
            bytes_received,
            bytes_total,
            channels,
        }
    }

    fn set_stage(&self, stage: FetchStage) {
        self.stage.store(stage.as_u8(), Ordering::Release);
    }

    fn set_total(&self, total: Option<u64>) {
        self.bytes_total
            .store(total.unwrap_or(u64::MAX), Ordering::Release);
    }

    fn add_bytes(&self, count: u64) {
        self.bytes_received.fetch_add(count, Ordering::AcqRel);
    }

    fn set_channels(&self, count: u32) {
        self.channels.store(count, Ordering::Release);
    }
}

/// Handle of a running fetch. Cheap to poll; cancelling or dropping it stops the download (no partial result).
pub struct PlaylistFetch {
    progress: Arc<ProgressCell>,
    cancel: CancellationToken,
    task: Mutex<Option<JoinHandle<Result<FetchOutcome>>>>,
    shutdown: CancellationToken,
}

impl std::fmt::Debug for PlaylistFetch {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PlaylistFetch")
            .field("progress", &self.progress())
            .field("cancelled", &self.cancel.is_cancelled())
            .finish_non_exhaustive()
    }
}

impl PlaylistFetch {
    /// Current progress (lock-free).
    #[must_use]
    pub fn progress(&self) -> FetchProgress {
        self.progress.snapshot()
    }

    /// Stops the fetch. Idempotent. A fetch still running ends with `CoreError::OperationCancelled`;
    /// a fetch that already finished keeps its result (callers that cancel must ignore a result
    /// that arrives afterwards).
    pub fn cancel(&self) {
        self.cancel.cancel();
    }

    /// Waits for the result. Call once; a second call returns `CoreError::OperationCancelled`.
    /// Runtime-agnostic (awaits the task's JoinHandle). **Dropping the returned future before it
    /// completes cancels the fetch** (as dropping `Engine::fetch_playlist` does), so a cancelled
    /// caller never leaves a download running.
    pub async fn result(&self) -> Result<FetchOutcome> {
        let handle = {
            let mut guard = self
                .task
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard.take()
        };
        let Some(handle) = handle else {
            return Err(CoreError::OperationCancelled);
        };
        let mut guard = CancelOnDrop {
            token: &self.cancel,
            abort: Some(handle.abort_handle()),
        };
        let joined = handle.await;
        guard.abort = None; // completed: nothing to cancel
        match joined {
            Ok(res) => res,
            Err(e) if e.is_panic() => Err(CoreError::internal("operation panicked")),
            Err(_) => Err(if self.shutdown.is_cancelled() {
                CoreError::ShutDown
            } else {
                CoreError::OperationCancelled
            }),
        }
    }
}

/// Cancels and aborts the fetch task if `result()` is dropped while awaiting it.
struct CancelOnDrop<'a> {
    token: &'a CancellationToken,
    abort: Option<tokio::task::AbortHandle>,
}

impl Drop for CancelOnDrop<'_> {
    fn drop(&mut self) {
        if let Some(abort) = self.abort.take() {
            self.token.cancel();
            abort.abort();
        }
    }
}

impl Drop for PlaylistFetch {
    fn drop(&mut self) {
        self.cancel.cancel();
        let mut guard = self
            .task
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if let Some(handle) = guard.take() {
            handle.abort();
        }
    }
}

pub(crate) fn start(
    handle: &Handle,
    shutdown: CancellationToken,
    client: PublicHttpClient,
    cfg: PlaylistConfig,
    url: Url,
    validators: Option<Validators>,
) -> PlaylistFetch {
    let progress = Arc::new(ProgressCell::new());
    let cancel = CancellationToken::new();

    let shutdown_for_task = shutdown.clone();
    let cancel_for_task = cancel.clone();
    let cancel_parser = cancel.clone();
    let shutdown_parser = shutdown.clone();
    let progress_for_task = progress.clone();

    let work = async move {
        progress_for_task.set_stage(FetchStage::Connecting);
        // Parsing runs on ONE blocking-pool thread, never on the engine's async workers (they
        // poll the TV). The queue is bounded by the decoded-byte cap; when the download stops
        // (done, error or cancel) the sender is dropped and the parser thread ends.
        let (chunk_tx, chunk_rx) = std::sync::mpsc::channel::<Vec<u8>>();
        let progress_parser = progress_for_task.clone();
        let parser_task = tokio::task::spawn_blocking(move || {
            let mut parser = StreamParser::new();
            while let Ok(chunk) = chunk_rx.recv() {
                // A cancelled or shut-down fetch stops parsing at once: no CPU spent on a result
                // nobody will read, and progress stays frozen after cancel.
                if cancel_parser.is_cancelled() || shutdown_parser.is_cancelled() {
                    break;
                }
                parser.push(&chunk);
                progress_parser.set_channels(u32::try_from(parser.channels()).unwrap_or(u32::MAX));
            }
            parser
        });

        let progress_on_start = progress_for_task.clone();
        let on_start = move |len: Option<u64>| {
            progress_on_start.set_total(len);
            progress_on_start.set_stage(FetchStage::Downloading);
        };

        let progress_sink = progress_for_task.clone();
        let sink = move |chunk: &[u8]| -> Result<()> {
            chunk_tx
                .send(chunk.to_vec())
                .map_err(|_| CoreError::internal("playlist parser stopped"))?;
            progress_sink.add_bytes(chunk.len() as u64);
            Ok(())
        };

        let limits = StreamLimits {
            max_bytes: cfg.max_bytes,
            read_idle: cfg.read_idle,
            ceiling: cfg.timeout,
        };

        let outcome = client
            .get_conditional_streaming(&url, limits, validators.as_ref(), on_start, sink)
            .await?;

        match outcome {
            ConditionalOutcome::NotModified { validators } => {
                progress_for_task.set_stage(FetchStage::Done);
                Ok(FetchOutcome::NotModified { validators })
            }
            ConditionalOutcome::Body { validators, .. } => {
                progress_for_task.set_stage(FetchStage::Reading);
                // The sink (and with it the sender) was consumed by the download; the parser
                // thread drains the queue and returns the parser.
                let stream_parser = parser_task
                    .await
                    .map_err(|_| CoreError::internal("playlist parser task failed"))?;
                let playlist = tokio::task::spawn_blocking(move || stream_parser.finish())
                    .await
                    .map_err(|_| CoreError::internal("playlist parser task failed"))??;
                let channel_count = u32::try_from(playlist.channels.len()).unwrap_or(u32::MAX);
                progress_for_task.set_channels(channel_count);
                progress_for_task.set_stage(FetchStage::Done);
                Ok(FetchOutcome::Fetched {
                    playlist,
                    validators,
                })
            }
        }
    };

    let task = handle.spawn(async move {
        tokio::select! {
            biased;
            () = shutdown_for_task.cancelled() => Err(CoreError::ShutDown),
            () = cancel_for_task.cancelled() => Err(CoreError::OperationCancelled),
            r = work => r,
        }
    });

    PlaylistFetch {
        progress,
        cancel,
        task: Mutex::new(Some(task)),
        shutdown,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::net::public::PublicPolicy;
    use std::time::Duration;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    #[test]
    fn stage_u8_roundtrip() {
        let stages = [
            (FetchStage::Connecting, 0),
            (FetchStage::Downloading, 1),
            (FetchStage::Reading, 2),
            (FetchStage::Done, 3),
        ];
        for (stage, byte) in stages {
            assert_eq!(stage.as_u8(), byte);
            assert_eq!(FetchStage::from_u8(byte), stage);
        }
        assert_eq!(FetchStage::from_u8(99), FetchStage::Done);
    }

    #[test]
    fn progress_cell_updates() {
        let cell = ProgressCell::new();
        let snap = cell.snapshot();
        assert_eq!(snap.stage, FetchStage::Connecting);
        assert_eq!(snap.bytes_received, 0);
        assert_eq!(snap.bytes_total, None);
        assert_eq!(snap.channels, 0);

        cell.set_total(Some(1024));
        cell.set_stage(FetchStage::Downloading);
        cell.add_bytes(512);
        cell.set_channels(10);

        let snap = cell.snapshot();
        assert_eq!(snap.stage, FetchStage::Downloading);
        assert_eq!(snap.bytes_received, 512);
        assert_eq!(snap.bytes_total, Some(1024));
        assert_eq!(snap.channels, 10);

        cell.set_total(None);
        assert_eq!(cell.snapshot().bytes_total, None);
    }

    #[tokio::test]
    async fn cancel_stops_fetch() {
        // The test runtime itself (a second, undriven runtime would never run the task).
        let handle = tokio::runtime::Handle::current();
        let handle = &handle;
        let progress = Arc::new(ProgressCell::new());
        let cancel = CancellationToken::new();
        let shutdown = CancellationToken::new();

        let cancel_task = cancel.clone();
        let task = handle.spawn(async move {
            tokio::select! {
                biased;
                () = cancel_task.cancelled() => Err(CoreError::OperationCancelled),
                () = tokio::time::sleep(Duration::from_secs(60)) => Ok(FetchOutcome::NotModified {
                    validators: Validators::default(),
                }),
            }
        });

        let fetch = PlaylistFetch {
            progress,
            cancel,
            task: Mutex::new(Some(task)),
            shutdown,
        };

        fetch.cancel();
        let res = fetch.result().await;
        assert_eq!(res, Err(CoreError::OperationCancelled));

        let res2 = fetch.result().await;
        assert_eq!(res2, Err(CoreError::OperationCancelled));
    }

    #[tokio::test]
    async fn drop_aborts_task() {
        // The test runtime itself (a second, undriven runtime would never run the task).
        let handle = tokio::runtime::Handle::current();
        let handle = &handle;
        let cancel = CancellationToken::new();
        let shutdown = CancellationToken::new();

        let (started_tx, started_rx) = tokio::sync::oneshot::channel();
        let task = handle.spawn(async move {
            let _ = started_tx.send(());
            tokio::time::sleep(Duration::from_secs(60)).await;
            Ok(FetchOutcome::NotModified {
                validators: Validators::default(),
            })
        });

        let fetch = PlaylistFetch {
            progress: Arc::new(ProgressCell::new()),
            cancel: cancel.clone(),
            task: Mutex::new(Some(task)),
            shutdown,
        };

        let _ = started_rx.await;
        drop(fetch);

        assert!(cancel.is_cancelled());
    }

    #[tokio::test]
    async fn shutdown_maps_to_shutdown_error() {
        // The test runtime itself (a second, undriven runtime would never run the task).
        let handle = tokio::runtime::Handle::current();
        let handle = &handle;
        let cancel = CancellationToken::new();
        let shutdown = CancellationToken::new();

        let shutdown_task = shutdown.clone();
        let task = handle.spawn(async move {
            tokio::select! {
                biased;
                () = shutdown_task.cancelled() => Err(CoreError::ShutDown),
                () = tokio::time::sleep(Duration::from_secs(60)) => Ok(FetchOutcome::NotModified {
                    validators: Validators::default(),
                }),
            }
        });

        let fetch = PlaylistFetch {
            progress: Arc::new(ProgressCell::new()),
            cancel,
            task: Mutex::new(Some(task)),
            shutdown: shutdown.clone(),
        };

        shutdown.cancel();
        let res = fetch.result().await;
        assert_eq!(res, Err(CoreError::ShutDown));
    }

    #[test]
    fn outcome_equality() {
        let v1 = Validators {
            etag: Some("abc".into()),
            last_modified: None,
        };
        let o1 = FetchOutcome::NotModified {
            validators: v1.clone(),
        };
        let o2 = FetchOutcome::NotModified { validators: v1 };
        assert_eq!(o1, o2);
    }

    #[tokio::test]
    async fn fetch_body_success() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf).await;
                let body = "#EXTM3U\n#EXTINF:-1,Test Channel\nhttp://example.com/live.m3u8\n";
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: audio/x-mpegurl\r\nContent-Length: {}\r\nETag: \"etag-123\"\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let cfg = PlaylistConfig {
            policy,
            ..PlaylistConfig::default()
        };
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let shutdown = CancellationToken::new();
        let handle = tokio::runtime::Handle::current();

        let fetch = start(&handle, shutdown, client, cfg, url, None);
        let outcome = fetch.result().await.unwrap();

        match outcome {
            FetchOutcome::Fetched {
                playlist,
                validators,
            } => {
                assert_eq!(playlist.channels.len(), 1);
                assert_eq!(playlist.channels[0].name, "Test Channel");
                assert_eq!(validators.etag.as_deref(), Some("\"etag-123\""));
            }
            FetchOutcome::NotModified { .. } => panic!("expected Fetched"),
        }

        let progress = fetch.progress();
        assert_eq!(progress.stage, FetchStage::Done);
        assert_eq!(progress.channels, 1);
        assert!(progress.bytes_received > 0);
    }

    #[tokio::test]
    async fn fetch_not_modified_success() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf).await;
                let resp =
                    "HTTP/1.1 304 Not Modified\r\nETag: \"etag-123\"\r\nConnection: close\r\n\r\n";
                let _ = stream.write_all(resp.as_bytes()).await;
                let _ = stream.shutdown().await;
            }
        });

        let policy = PublicPolicy {
            allow_loopback: true,
            ..PublicPolicy::strict()
        };
        let client = PublicHttpClient::new(policy).unwrap();
        let cfg = PlaylistConfig {
            policy,
            ..PlaylistConfig::default()
        };
        let url = Url::parse(&format!("http://{addr}/playlist.m3u")).unwrap();
        let shutdown = CancellationToken::new();
        let handle = tokio::runtime::Handle::current();
        let sent_validators = Validators {
            etag: Some("\"etag-123\"".into()),
            last_modified: None,
        };

        let fetch = start(&handle, shutdown, client, cfg, url, Some(sent_validators));
        let outcome = fetch.result().await.unwrap();

        match outcome {
            FetchOutcome::NotModified { validators } => {
                assert_eq!(validators.etag.as_deref(), Some("\"etag-123\""));
            }
            FetchOutcome::Fetched { .. } => panic!("expected NotModified"),
        }

        let progress = fetch.progress();
        assert_eq!(progress.stage, FetchStage::Done);
        assert_eq!(progress.channels, 0);
        assert_eq!(progress.bytes_received, 0);
    }

    #[tokio::test]
    async fn dropping_a_pending_result_cancels_the_fetch() {
        let handle = tokio::runtime::Handle::current();
        let (alive_tx, alive_rx) = tokio::sync::oneshot::channel::<()>();
        let cancel = CancellationToken::new();
        let task = handle.spawn(async move {
            let _alive = alive_tx; // dropped when the task stops
            tokio::time::sleep(Duration::from_secs(60)).await;
            Ok(FetchOutcome::NotModified {
                validators: Validators::default(),
            })
        });
        let fetch = PlaylistFetch {
            progress: Arc::new(ProgressCell::new()),
            cancel: cancel.clone(),
            task: Mutex::new(Some(task)),
            shutdown: CancellationToken::new(),
        };
        // The caller gives up (e.g. its coroutine was cancelled): the future is dropped.
        assert!(
            tokio::time::timeout(Duration::from_millis(50), fetch.result())
                .await
                .is_err()
        );
        assert!(
            cancel.is_cancelled(),
            "dropping result() must cancel the fetch"
        );
        // The task itself is aborted, not detached.
        assert!(tokio::time::timeout(Duration::from_secs(2), alive_rx)
            .await
            .is_ok());
        // A later result() reports the cancellation.
        assert_eq!(fetch.result().await, Err(CoreError::OperationCancelled));
    }
}
