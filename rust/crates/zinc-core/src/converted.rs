//! A film on this phone whose sound the TV can't play (DTS, TrueHD), converted while it plays.
//!
//! The platform has the decoders, so the platform does the work: it reads the film, leaves the
//! picture as it is and turns the sound into AAC. This side says which few seconds are needed next
//! and sends them to the TV through the relay ([`crate::relay`]), which already knows how to put
//! pictures and sound into one stream, to begin at a key frame and to keep a waiting TV on the
//! line. To the relay the film is a finished stream with segments of [`PIECE`].
//!
//! The platform pulls ([`ConvertedFilm::next_request`]) and answers ([`ConvertedFilm::deliver`]);
//! nothing here calls into it (ADR-0001). Requests end with the share: when the TV is given
//! something else, `next_request` returns `None` and the platform can put the film away.

use crate::cast::BoxFuture;
use crate::error::{CoreError, Result};
use crate::fmp4;
use crate::mux::{AudioFormat, Unit, Units, VideoFormat};
use crate::relay::{Fetch, Made, MediaPlaylist, Part, Resolved, Segment};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;
use tokio::sync::Notify;
use url::Url;

/// How much of the film one request asks for. Short: a UHD disc has 10 MB a second.
pub const PIECE: Duration = Duration::from_secs(2);
/// Pieces are kept for a TV that opens a second connection, up to this many and this much.
const KEPT: usize = 4;
const KEPT_BYTES: usize = 48 * 1024 * 1024;
/// How long a piece may take. A seek in a large file on slow storage is part of it.
const PATIENCE: Duration = Duration::from_secs(45);
const MAX_LENGTH: Duration = Duration::from_secs(24 * 3600);

/// What the film consists of.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FilmFormat {
    /// H.264 or H.265.
    pub video: VideoFormat,
    /// The decoder's settings (SPS, PPS, VPS), each after a start code.
    pub parameter_sets: Vec<u8>,
    /// Sampling rate of the converted sound.
    pub sample_rate: u32,
    /// Its channels.
    pub channels: u8,
}

/// One picture (NAL units after start codes) or one plain AAC frame in a block of data.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Sample {
    /// When it is shown or heard, and when it is decoded, in microseconds of the film.
    pub pts_us: i64,
    pub dts_us: i64,
    pub key: bool,
    /// Its bytes; they follow those of the sample before it.
    pub size: usize,
}

/// A part of the film the relay needs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PieceRequest {
    /// Its number: it holds what lies from `piece` to `piece + 1` times [`PIECE`].
    pub piece: u64,
    /// The TV begins here: the piece has to reach back to the last key frame before it.
    pub first: bool,
}

/// The platform's side of the film.
#[derive(Debug)]
pub struct ConvertedFilm {
    shared: Arc<Shared>,
    duration: Duration,
}

#[derive(Debug)]
struct Shared {
    video: VideoFormat,
    parameter_sets: Vec<u8>,
    adts: [u8; 7],
    state: Mutex<State>,
    /// Wakes both sides after any change.
    changed: Notify,
}

#[derive(Debug, Default)]
struct State {
    closed: bool,
    wanted: VecDeque<PieceRequest>,
    /// The request the platform works on.
    making: Option<PieceRequest>,
    made: VecDeque<(PieceRequest, Result<Arc<Units>>, usize)>,
}

impl Shared {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn close(&self) {
        let mut s = self.state();
        s.closed = true;
        s.wanted.clear();
        s.made.clear();
        drop(s);
        self.changed.notify_waiters();
    }

    /// Waits until `look` finds what it is after.
    async fn until<T>(&self, mut look: impl FnMut(&mut State) -> Option<T>) -> T {
        loop {
            let changed = self.changed.notified();
            tokio::pin!(changed);
            changed.as_mut().enable(); // a change from here on isn't missed
            let found = look(&mut self.state());
            if let Some(t) = found {
                return t;
            }
            changed.await;
        }
    }

    async fn piece(&self, want: PieceRequest) -> Result<Units> {
        let _withdraw = Withdraw(self, want);
        let found = self.until(|s| {
            if s.closed {
                return Some(Err(CoreError::OperationCancelled));
            }
            if let Some(i) = s.made.iter().position(|m| m.0 == want) {
                // A piece that failed may be asked for again.
                return Some(match &s.made[i].1 {
                    Ok(units) => Ok(Arc::clone(units)),
                    Err(e) => {
                        let e = e.clone();
                        s.made.remove(i);
                        Err(e)
                    }
                });
            }
            if s.making != Some(want) && !s.wanted.contains(&want) {
                s.wanted.push_back(want);
                self.changed.notify_waiters();
            }
            None
        });
        match tokio::time::timeout(PATIENCE, found).await {
            Ok(found) => found.map(|units| (*units).clone()),
            Err(_) => Err(CoreError::Timeout {
                operation: "converting the sound".into(),
                after: PATIENCE,
            }),
        }
    }
}

/// Takes a request back if whoever made it is gone (the TV skipped or hung up).
struct Withdraw<'a>(&'a Shared, PieceRequest);

impl Drop for Withdraw<'_> {
    fn drop(&mut self) {
        let mut s = self.0.state();
        let before = s.wanted.len();
        s.wanted.retain(|w| *w != self.1);
        let withdrawn = s.wanted.len() != before;
        drop(s);
        if withdrawn {
            // Another connection may want the same piece; it asks again.
            self.0.changed.notify_waiters();
        }
    }
}

impl ConvertedFilm {
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for a format that a TV stream can't carry, or a film
    /// without a length.
    pub fn new(format: FilmFormat, duration: Duration) -> Result<Self> {
        /// The sampling rates of AAC, by their number in its headers.
        const RATES: [u32; 13] = [
            96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025,
            8_000, 7_350,
        ];
        let refuse = |detail: &str| CoreError::UnsupportedMedia {
            detail: detail.into(),
        };
        if format.video == VideoFormat::Mpeg2 {
            return Err(refuse("only H.264 and H.265 pictures can be sent on"));
        }
        if duration.is_zero() || duration > MAX_LENGTH {
            return Err(refuse("the film's length is unknown"));
        }
        let adts = RATES
            .iter()
            .position(|r| *r == format.sample_rate)
            .and_then(|i| u16::try_from(i).ok())
            // AudioSpecificConfig: AAC LC, sampling rate, channels.
            .map(|rate| 2 << 11 | rate << 7 | u16::from(format.channels.min(15)) << 3)
            .and_then(|config| fmp4::adts(&config.to_be_bytes()))
            .ok_or_else(|| refuse("the converted sound has an unusual format"))?;
        Ok(Self {
            shared: Arc::new(Shared {
                video: format.video,
                parameter_sets: format.parameter_sets,
                adts,
                state: Mutex::default(),
                changed: Notify::new(),
            }),
            duration,
        })
    }

    /// The next part of the film the TV needs; `None` once it needs no more, for good. Dropping
    /// the future loses nothing.
    pub async fn next_request(&self) -> Option<PieceRequest> {
        self.shared
            .until(|s| {
                if s.closed {
                    return Some(None);
                }
                let next = s.wanted.pop_front()?;
                s.making = Some(next);
                Some(Some(next))
            })
            .await
    }

    /// Answers `request`: the pictures in decoding order and the sound frames. An empty piece is
    /// fine, where the film has nothing.
    pub fn deliver(
        &self,
        request: PieceRequest,
        (pictures, picture_data): (&[Sample], &[u8]),
        (frames, frame_data): (&[Sample], &[u8]),
    ) {
        let units = self
            .shared
            .units((pictures, picture_data), (frames, frame_data))
            .ok_or_else(|| CoreError::UnsupportedMedia {
                detail: "the converted film doesn't add up".into(),
            });
        self.answer(request, units.map(Arc::new));
    }

    /// Answers `request` with a failure. `lasting`: the film can't be converted at all.
    pub fn fail(&self, request: PieceRequest, detail: String, lasting: bool) {
        let e = if lasting {
            CoreError::UnsupportedMedia { detail }
        } else {
            CoreError::SourceUnavailable {
                detail,
                http_status: None,
            }
        };
        self.answer(request, Err(e));
    }

    /// Ends the film. Idempotent.
    pub fn close(&self) {
        self.shared.close();
    }

    fn answer(&self, request: PieceRequest, piece: Result<Arc<Units>>) {
        let size = piece.as_ref().map_or(0, |u| {
            u.video.iter().chain(&u.audio).map(|u| u.data.len()).sum()
        });
        let mut s = self.shared.state();
        s.making = s.making.filter(|m| *m != request);
        if s.closed {
            return;
        }
        s.made.retain(|m| m.0 != request);
        s.made.push_back((request, piece, size));
        while s.made.len() > KEPT
            || (s.made.len() > 1 && s.made.iter().map(|m| m.2).sum::<usize>() > KEPT_BYTES)
        {
            s.made.pop_front();
        }
        drop(s);
        self.shared.changed.notify_waiters();
    }

    /// The film as the relay sees it.
    pub(crate) fn source(&self) -> Result<(Url, Resolved)> {
        // Never fetched, and never leaves this phone: the TV gets the relay's own address.
        let url = Url::parse("http://film.invalid/film.ts")
            .map_err(|e| CoreError::internal(e.to_string()))?;
        let whole = self.duration.as_millis().div_ceil(PIECE.as_millis());
        let segments = (0..u64::try_from(whole).unwrap_or(0))
            .map(|seq| {
                let begins = PIECE * u32::try_from(seq).unwrap_or(u32::MAX);
                Segment {
                    seq,
                    part: Part {
                        url: url.clone(),
                        range: None,
                        key: None,
                    },
                    duration: PIECE.min(self.duration.saturating_sub(begins)),
                    init: None,
                    discontinuity: 0,
                }
            })
            .collect();
        let playlist = MediaPlaylist {
            target_duration: PIECE,
            segments,
            ended: true,
        };
        let found = Resolved {
            media_url: url.clone(),
            playlist,
            audio: None,
        };
        Ok((url, found))
    }

    /// Where the relay gets the segments. The film ends when the last of its clones is dropped.
    pub(crate) fn fetcher(&self) -> Arc<dyn Fetch> {
        Arc::new(Feeder(Arc::clone(&self.shared)))
    }
}

impl Drop for ConvertedFilm {
    fn drop(&mut self) {
        self.close();
    }
}

impl Shared {
    fn units(
        &self,
        (pictures, picture_data): (&[Sample], &[u8]),
        (frames, frame_data): (&[Sample], &[u8]),
    ) -> Option<Units> {
        Some(Units {
            video_format: Some(self.video),
            audio_format: Some(AudioFormat::Aac),
            video: split(pictures, picture_data, |s, d| Some(self.picture(s.key, d)))?,
            audio: split(frames, frame_data, |_, d| {
                let mut frame = fmp4::adts_header(self.adts, d.len())?.to_vec();
                frame.extend_from_slice(d);
                Some(frame)
            })?,
        })
    }

    /// A picture the way a transport stream wants it: a delimiter first, and the decoder's
    /// settings in front of every key frame, because the TV may begin there.
    fn picture(&self, key: bool, data: &[u8]) -> Vec<u8> {
        let rest = match first_nal(data) {
            Some((nal, after)) if self.video.is_delimiter(nal) => after,
            _ => data,
        };
        let sets: &[u8] = if key { &self.parameter_sets } else { &[] };
        [self.video.delimiter(), sets, rest].concat()
    }
}

/// The samples in a block of data, each as `write` puts it; `None` if they don't fill it exactly.
fn split(
    samples: &[Sample],
    mut data: &[u8],
    write: impl Fn(&Sample, &[u8]) -> Option<Vec<u8>>,
) -> Option<Vec<Unit>> {
    let mut out = Vec::with_capacity(samples.len());
    for s in samples {
        let (one, rest) = data.split_at_checked(s.size)?;
        data = rest;
        out.push(Unit {
            pts: ticks(s.pts_us),
            dts: ticks(s.dts_us.min(s.pts_us)),
            key: s.key,
            data: write(s, one)?,
        });
    }
    data.is_empty().then_some(out)
}

/// The first NAL unit after a start code, and what follows it (from the next start code on).
fn first_nal(data: &[u8]) -> Option<(&[u8], &[u8])> {
    let zeros = data.iter().take(3).take_while(|b| **b == 0).count();
    let body = data
        .get(zeros..)
        .filter(|_| zeros >= 2)?
        .strip_prefix(&[1])?;
    // A delimiter is a few bytes long: no need to look through the whole picture.
    let end = body
        .windows(3)
        .take(16)
        .position(|w| w == [0, 0, 1])
        .unwrap_or(body.len());
    (!body[..end].is_empty()).then(|| body.split_at(end))
}

fn ticks(us: i64) -> i64 {
    us.saturating_mul(9) / 100
}

/// The relay's side of the film.
struct Feeder(Arc<Shared>);

impl Drop for Feeder {
    fn drop(&mut self) {
        self.0.close();
    }
}

impl Fetch for Feeder {
    fn fetch<'a>(
        &'a self,
        _url: &'a Url,
        _limit: u64,
        _deadline: Duration,
    ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
        Box::pin(async { Err(CoreError::internal("a converted film has no address")) })
    }

    fn made(&self) -> Option<&dyn Made> {
        Some(self)
    }
}

impl Made for Feeder {
    fn units(&self, seq: u64, first: bool) -> BoxFuture<'_, Result<Units>> {
        Box::pin(self.0.piece(PieceRequest { piece: seq, first }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::mux::demux;
    use crate::relay::{feed, FeedMeter, FeedPlan, FeedTiming};

    const SPS: &[u8] = &[0, 0, 0, 1, 0x67, 1, 2, 3];

    fn film(seconds: u64) -> ConvertedFilm {
        let format = FilmFormat {
            video: VideoFormat::H264,
            parameter_sets: SPS.to_vec(),
            sample_rate: 48_000,
            channels: 2,
        };
        ConvertedFilm::new(format, Duration::from_secs(seconds)).unwrap()
    }

    /// Answers like the platform: ten pictures a second with a key frame every three seconds,
    /// which is never where a piece begins, and a sound frame every tenth of a second.
    async fn platform(film: &ConvertedFilm, asked: &Mutex<Vec<PieceRequest>>) {
        while let Some(r) = film.next_request().await {
            asked.lock().unwrap().push(r);
            let from = i64::try_from(r.piece).unwrap() * 20;
            let begin = if r.first { from / 30 * 30 } else { from };
            let mut pictures = Vec::new();
            let mut data = Vec::new();
            for n in begin..from + 20 {
                let key = n % 30 == 0;
                let nal = if key { 0x65 } else { 0x41 };
                let picture = [0, 0, 0, 1, nal, u8::try_from(n % 250).unwrap() + 1];
                data.extend(picture);
                pictures.push(Sample {
                    pts_us: n * 100_000,
                    dts_us: n * 100_000 - 50_000,
                    key,
                    size: picture.len(),
                });
            }
            let frames: Vec<_> = (begin..from + 20)
                .map(|n| Sample {
                    pts_us: n * 100_000,
                    dts_us: n * 100_000,
                    key: true,
                    size: 2,
                })
                .collect();
            let sound = vec![7; frames.len() * 2];
            film.deliver(r, (&pictures, &data), (&frames, &sound));
        }
    }

    async fn play(film: &ConvertedFilm, start: Duration) -> (Vec<u8>, FeedMeter) {
        let (source, found) = film.source().unwrap();
        let fetcher = film.fetcher();
        let plan = FeedPlan {
            start,
            vod: Some(Arc::new(found)),
            ..FeedPlan::default()
        };
        let meter = FeedMeter::starting_at(start);
        let mut out = Vec::new();
        feed(
            &*fetcher,
            &source,
            &plan,
            &mut out,
            &meter,
            FeedTiming::default(),
        )
        .await
        .unwrap();
        (out, meter)
    }

    #[tokio::test]
    async fn a_film_is_sent_from_the_key_frame_before_the_start() {
        let film = film(9);
        let asked = Mutex::default();
        let ((out, meter), ()) = tokio::join!(
            play(&film, Duration::from_millis(4500)),
            platform(&film, &asked)
        );
        assert_eq!(meter.began(), Duration::from_secs(3));
        assert!(meter.complete());
        let asked: Vec<_> = asked
            .into_inner()
            .unwrap()
            .into_iter()
            .map(|r| (r.piece, r.first))
            .collect();
        assert_eq!(asked, [(2, true), (3, false), (4, false)]);

        let units = demux(&out);
        assert_eq!(units.video_format, Some(VideoFormat::H264));
        assert_eq!(units.audio_format, Some(AudioFormat::Aac));
        assert_eq!(units.video.len(), 70, "3 s to 10 s, ten a second");
        assert_eq!(units.audio.len(), 70);
        let head = [VideoFormat::H264.delimiter(), SPS, &[0, 0, 0, 1, 0x65, 31]].concat();
        assert_eq!(units.video[0].data, head);
        assert_eq!(units.audio[0].data[..2], [0xff, 0xf1]);
        assert_eq!(units.audio[0].data[7..], [7, 7]);
        // Evenly spaced across the pieces, and in step with the sound.
        for (i, pair) in units.video.windows(2).enumerate() {
            assert_eq!(pair[1].pts - pair[0].pts, 9000, "picture {i}");
        }
        assert_eq!(units.video[0].pts, units.audio[0].pts);
    }

    #[tokio::test]
    async fn a_second_connection_gets_the_same_piece() {
        let film = film(10);
        let feeder = film.fetcher();
        let asked = Mutex::default();
        let both = async {
            let made = feeder.made().unwrap();
            let (a, b) = tokio::join!(made.units(0, true), made.units(0, true));
            assert_eq!(a.unwrap(), b.unwrap());
            assert!(!made.units(0, true).await.unwrap().video.is_empty());
            film.close();
        };
        tokio::join!(both, platform(&film, &asked));
        assert_eq!(asked.into_inner().unwrap().len(), 1);
    }

    #[tokio::test]
    async fn requests_end_with_the_share_and_failures_are_passed_on() {
        let film = film(10);
        let feeder = film.fetcher();
        let made = feeder.made().unwrap();
        let (r, ()) = tokio::join!(made.units(1, false), async {
            let r = film.next_request().await.unwrap();
            film.fail(r, "no decoder".into(), true);
        });
        assert!(matches!(r, Err(CoreError::UnsupportedMedia { .. })));
        // Someone who stops waiting leaves no request behind.
        let brief = tokio::time::timeout(Duration::from_millis(20), made.units(2, false)).await;
        assert!(brief.is_err());
        assert!(film.shared.state().wanted.is_empty());
        drop(feeder);
        assert_eq!(film.next_request().await, None);
    }

    #[test]
    fn odd_films_are_refused() {
        let format = |video, sample_rate| FilmFormat {
            video,
            parameter_sets: Vec::new(),
            sample_rate,
            channels: 2,
        };
        let day = Duration::from_secs(100 * 3600);
        let ok = Duration::from_secs(60);
        for (f, d) in [
            (format(VideoFormat::Mpeg2, 48_000), ok),
            (format(VideoFormat::Hevc, 47_999), ok),
            (format(VideoFormat::Hevc, 48_000), Duration::ZERO),
            (format(VideoFormat::Hevc, 48_000), day),
        ] {
            assert!(ConvertedFilm::new(f, d).is_err());
        }
    }

    #[test]
    fn a_delimiter_is_not_doubled_and_sizes_must_fit() {
        let film = film(10);
        let s = &film.shared;
        let aud = VideoFormat::H264.delimiter();
        let slice: &[u8] = &[0, 0, 1, 0x41, 9];
        assert_eq!(
            s.picture(false, &[aud, slice].concat()),
            [aud, slice].concat()
        );
        assert_eq!(s.picture(false, slice), [aud, slice].concat());
        assert_eq!(s.picture(true, slice), [aud, SPS, slice].concat());
        let sample = Sample {
            pts_us: 0,
            dts_us: 0,
            key: true,
            size: 3,
        };
        assert!(s.units((&[sample], &[1, 2]), (&[], &[])).is_none());
        assert!(s.units((&[sample], &[1, 2, 3, 4]), (&[], &[])).is_none());
        assert!(s.units((&[sample], &[1, 2, 3]), (&[], &[])).is_some());
    }
}
