//! Feeds a stream whose segments a TV can't take as they are: fMP4 segments, and sound that is in
//! a playlist of its own. Pictures and sound frames are read out of the segments and written into
//! one transport stream; nothing is decoded or encoded.
//!
//! One task-internal future loads and rewrites segments ahead of the other, which writes to the
//! TV, so the next segment is ready when the TV wants it. While neither has anything to send, empty
//! packets keep the connection from going silent: the LG TV gives up after about four seconds.

use super::{
    announce, fetch_media, unsupported, FeedMeter, FeedTiming, Loader, MediaPlaylist, Part,
    Resolved, Segment, Tv, Written, LIVE_EDGE_SEGMENTS, LIVE_WRITE_TIMEOUT, MAX_PLAYLIST_FAILURES,
    MAX_SEGMENT_FAILURES, PICTURES, SEGMENT_RESUMES, SOUND, TS_SYNC, VOD_WRITE_TIMEOUT,
};
use crate::error::{redact_url, CoreError, Result};
use crate::fmp4::Init;
use crate::mux::{demux, near, null_packet, packed_aac, Muxer, Unit, Units, TICKS_PER_SECOND};
use std::collections::VecDeque;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncWrite, AsyncWriteExt};
use tokio::sync::mpsc;
use url::Url;

/// Nothing sent for this long: send an empty packet.
const SILENCE: Duration = Duration::from_secs(2);
/// Written to the TV at a time.
const PIECE: usize = 64 * 1024;
/// The first picture's time in the stream written. The clock runs ahead of it, so not 0.
const FIRST: i64 = TICKS_PER_SECOND;
/// Step from the last picture before a break in the time stamps to the first one after it.
const FRAME: i64 = TICKS_PER_SECOND / 25;

/// One playlist and how far it has been read.
struct Track<'a> {
    loader: &'a Loader<'a>,
    media_url: Url,
    playlist: MediaPlaylist,
    timing: FeedTiming,
    /// The sequence number to read next.
    next: Option<u64>,
    /// A segment was read.
    begun: bool,
    /// How many segments before the newest one a live stream begins.
    behind: u64,
    /// See [`Fetch::soon`](super::Fetch::soon).
    lane: u8,
    init: Option<(Arc<Part>, Arc<Init>)>,
    last_progress: Instant,
    segment_failures: u32,
}

/// A segment that was read.
struct Loaded {
    /// Where it is in a finished video.
    begins: Duration,
    ends: Duration,
    discontinuity: u64,
    units: Units,
}

impl<'a> Track<'a> {
    fn new(
        loader: &'a Loader<'a>,
        (media_url, playlist): (Url, MediaPlaylist),
        timing: FeedTiming,
        behind: u64,
        lane: u8,
    ) -> Self {
        Self {
            loader,
            media_url,
            playlist,
            timing,
            next: None,
            begun: false,
            behind,
            lane,
            init: None,
            last_progress: Instant::now(),
            segment_failures: 0,
        }
    }

    /// Begins a finished video with the segment that holds `at`.
    fn begin_at(&mut self, at: Duration) {
        self.next = self
            .playlist
            .segment_at(at)
            .and_then(|(i, _)| self.playlist.segments.get(i))
            .map(|s| s.seq);
    }

    /// The segment to read next, as an index into the playlist.
    fn due(&self) -> Option<usize> {
        let segments = &self.playlist.segments;
        let (first, last) = (segments.first()?.seq, segments.last()?.seq);
        let start = if self.playlist.ended {
            first
        } else {
            last.saturating_sub(self.behind - 1).max(first)
        };
        let from = self.next.filter(|n| *n >= first).unwrap_or(start);
        segments.iter().position(|s| s.seq >= from)
    }

    /// The next segment; `None` at the end of the stream. Waits for new ones of a live stream.
    async fn next(&mut self) -> Result<Option<Loaded>> {
        let mut playlist_failures = 0;
        loop {
            if let Some(i) = self.due() {
                let seg = self.playlist.segments[i].clone();
                announce(self.loader.f, self.lane, &self.playlist.segments[i..]);
                self.next = Some(seg.seq + 1);
                match self.load(&seg, !self.begun).await {
                    Ok(units) => {
                        self.begun = true;
                        self.segment_failures = 0;
                        self.last_progress = Instant::now();
                        let begins = self.playlist.segments[..i].iter().map(|s| s.duration).sum();
                        return Ok(Some(Loaded {
                            begins,
                            ends: begins + seg.duration,
                            discontinuity: seg.discontinuity,
                            units,
                        }));
                    }
                    Err(e) => {
                        self.segment_failures += 1;
                        log::warn!("[relay] segment {} skipped: {e}", seg.seq);
                        if self.segment_failures >= MAX_SEGMENT_FAILURES
                            || matches!(e, CoreError::UnsupportedMedia { .. })
                        {
                            return Err(e);
                        }
                    }
                }
                continue;
            }
            if self.playlist.ended {
                return Ok(None);
            }
            if self.last_progress.elapsed() > self.timing.max_idle {
                return Err(CoreError::SourceUnavailable {
                    detail: format!(
                        "{} stopped producing new segments",
                        redact_url(&self.media_url)
                    ),
                    http_status: None,
                });
            }
            let pause = (self.playlist.target_duration / 2).max(self.timing.min_poll);
            tokio::time::sleep(pause).await;
            match fetch_media(self.loader.f, &self.media_url).await {
                Ok(p) => {
                    playlist_failures = 0;
                    self.playlist = p;
                }
                Err(e) => {
                    playlist_failures += 1;
                    log::warn!("[relay] playlist refresh failed ({playlist_failures}): {e}");
                    if playlist_failures >= MAX_PLAYLIST_FAILURES {
                        return Err(e);
                    }
                }
            }
        }
    }

    async fn load(&mut self, seg: &Segment, first: bool) -> Result<Units> {
        if let Some(made) = self.loader.f.made() {
            return made.units(seg.seq, first).await;
        }
        let again = if self.playlist.ended {
            SEGMENT_RESUMES
        } else {
            0
        };
        let init = match &seg.init {
            Some(part) => Some(self.init(part).await?),
            None => None,
        };
        let data = self.loader.whole(&seg.part, again).await?;
        if let Some(init) = init {
            return init.units(&data, seg.part.range.map_or(0, |r| r.offset));
        }
        if data.first() == Some(&TS_SYNC) {
            return Ok(demux(&data));
        }
        packed_aac(&data).ok_or_else(|| {
            unsupported("this stream's segments are in a format the TV relay can't carry")
        })
    }

    async fn init(&mut self, part: &Arc<Part>) -> Result<Arc<Init>> {
        if let Some((_, init)) = self.init.as_ref().filter(|i| i.0 == *part) {
            return Ok(init.clone());
        }
        let init = Arc::new(Init::parse(
            &self.loader.whole(part, SEGMENT_RESUMES).await?,
        )?);
        self.init = Some((part.clone(), init.clone()));
        Ok(init)
    }
}

/// Puts the parts of a stream, each with time stamps of its own, onto one running time.
#[derive(Default)]
struct Timeline {
    /// Per part between two breaks: its number, a time in it, and what is added to its times.
    parts: Vec<(u64, i64, i64)>,
    /// The newest decoding time written.
    end: i64,
}

impl Timeline {
    /// Begins a part of the stream whose first unit has the decoding time `first`.
    fn begin(&mut self, part: u64, first: i64) {
        if self.parts.iter().all(|p| p.0 != part) {
            let at = if self.parts.is_empty() {
                FIRST
            } else {
                self.end + FRAME
            };
            self.parts.push((part, first, at - first));
        }
    }

    /// Puts `u` on the running time; `false` if its part has not begun.
    fn place(&self, part: u64, u: &mut Unit) -> bool {
        let Some((_, reference, shift)) = self.parts.iter().find(|p| p.0 == part) else {
            return false;
        };
        // Stamps of a transport stream have 33 bits, those of an fMP4 file 64.
        let late = u.pts - u.dts;
        u.dts = near(u.dts, *reference) + shift;
        u.pts = u.dts + late;
        true
    }
}

/// A rewritten segment on its way to the TV.
struct Piece {
    bytes: Vec<u8>,
    /// Where the feed really begins (first piece).
    began: Option<Duration>,
    /// Up to where in the video the TV has data once this is written.
    ends: Duration,
}

/// See [`super::feed`].
pub(super) async fn feed<W>(
    loader: &Loader<'_>,
    found: Resolved,
    start: Duration,
    out: &mut W,
    meter: &FeedMeter,
    timing: FeedTiming,
) -> Result<u64>
where
    W: AsyncWrite + Unpin + Send,
{
    let vod = found.playlist.ended;
    let mut tv = Tv {
        out,
        meter,
        patience: if vod {
            VOD_WRITE_TIMEOUT
        } else {
            LIVE_WRITE_TIMEOUT
        },
        sent: 0,
    };
    let (to_tv, pieces) = mpsc::channel(1);
    let mut failed = None;
    let written = {
        let load = rewrite(loader, found, start, timing, to_tv);
        let send = deliver(pieces, &mut tv);
        tokio::pin!(load, send);
        let mut loading = true;
        loop {
            tokio::select! {
                biased;
                w = &mut send => break w,
                r = &mut load, if loading => {
                    loading = false;
                    failed = r.err();
                }
            }
        }
    };
    if matches!(written, Written::TvGone) {
        return Ok(tv.sent);
    }
    if let Some(e) = failed {
        return Err(e);
    }
    let _ = tv.out.flush().await;
    if vod {
        meter.complete.store(true, Ordering::Relaxed);
    }
    Ok(tv.sent)
}

/// Writes pieces to the TV until there are no more.
async fn deliver<W>(mut pieces: mpsc::Receiver<Piece>, tv: &mut Tv<'_, W>) -> Written
where
    W: AsyncWrite + Unpin + Send,
{
    loop {
        let piece = match tokio::time::timeout(SILENCE, pieces.recv()).await {
            Ok(Some(p)) => p,
            Ok(None) => return Written::Yes,
            Err(_) => {
                // Not counted: it is no sign that the TV gets anything to play.
                let empty = null_packet();
                let sent = tokio::time::timeout(tv.patience, tv.out.write_all(&empty));
                if !matches!(sent.await, Ok(Ok(()))) {
                    return Written::TvGone;
                }
                continue;
            }
        };
        if let Some(at) = piece.began {
            tv.meter.began_at(at);
        }
        for bytes in piece.bytes.chunks(PIECE) {
            if matches!(tv.write(bytes).await, Written::TvGone) {
                return Written::TvGone;
            }
        }
        tv.meter.sent_up_to(piece.ends);
    }
}

/// Loads the segments one after the other and sends them on, rewritten.
async fn rewrite(
    loader: &Loader<'_>,
    found: Resolved,
    start: Duration,
    timing: FeedTiming,
    to_tv: mpsc::Sender<Piece>,
) -> Result<()> {
    let Resolved {
        media_url,
        playlist,
        audio,
    } = found;
    let mut video = Track::new(
        loader,
        (media_url, playlist),
        timing,
        LIVE_EDGE_SEGMENTS,
        PICTURES,
    );
    // One more segment of sound: the two playlists needn't be cut at the same places.
    let mut sound = audio.map(|a| Track::new(loader, a, timing, LIVE_EDGE_SEGMENTS + 1, SOUND));
    if video.playlist.ended {
        video.begin_at(start);
    }
    let mut timeline = Timeline::default();
    let mut muxer: Option<Muxer> = None;
    // Sound that was read but not written yet, with the part it belongs to.
    let mut waiting: VecDeque<(u64, Unit)> = VecDeque::new();
    let mut sound_format = None;

    while let Some(mut v) = video.next().await? {
        let first = muxer.is_none();
        let mut began = None;
        if first {
            // Times in a made segment are those of the video, and it may begin before its place.
            let begins = match v.units.video.first().filter(|_| loader.f.made().is_some()) {
                Some(u) => Duration::from_millis(u64::try_from(u.pts / 90).unwrap_or(0)),
                None => v.begins,
            };
            let cut = trim(&mut v.units, start.saturating_sub(begins));
            began = Some(begins + cut);
            if let Some(s) = sound.as_mut().filter(|s| s.playlist.ended) {
                s.begin_at(v.begins);
            }
        }
        let part = v.discontinuity;
        if sound.is_none() {
            sound_format = v.units.audio_format;
            waiting.extend(v.units.audio.drain(..).map(|u| (part, u)));
        }
        let begin = v.units.video.first().or(waiting.front().map(|w| &w.1));
        if let Some(first) = begin {
            timeline.begin(part, first.dts);
        }
        for u in &mut v.units.video {
            timeline.place(part, u);
        }
        let until = v.units.video.last().map(|u| u.dts);

        if let (Some(track), Some(until)) = (&mut sound, until) {
            loop {
                let enough = waiting.back().is_some_and(|(p, u)| {
                    let mut u = u.clone_times();
                    *p > part || (timeline.place(*p, &mut u) && u.dts >= until)
                });
                if enough {
                    break;
                }
                let Some(s) = track.next().await? else {
                    break;
                };
                sound_format = sound_format.or(s.units.audio_format);
                waiting.extend(s.units.audio.into_iter().map(|u| (s.discontinuity, u)));
            }
        }

        let mut heard = Vec::new();
        while let Some((p, u)) = waiting.front() {
            if *p > part {
                break;
            }
            let mut placed = u.clone_times();
            let known = timeline.place(*p, &mut placed);
            // Sound in the same segments goes out with them; other sound up to this picture.
            if known && sound.is_some() && until.is_some_and(|t| placed.dts > t) {
                break;
            }
            let Some((_, mut u)) = waiting.pop_front() else {
                break;
            };
            (u.pts, u.dts) = (placed.pts, placed.dts);
            if known && u.pts >= FIRST {
                heard.push(u); // sound from before the first picture is dropped
            }
        }

        let muxer = muxer.get_or_insert_with(|| Muxer::new(v.units.video_format, sound_format));
        let bytes = interleave(muxer, &v.units.video, &heard);
        timeline.end = [until, heard.last().map(|u| u.dts), Some(timeline.end)]
            .into_iter()
            .flatten()
            .max()
            .unwrap_or_default();
        let piece = Piece {
            bytes,
            began,
            ends: v.ends,
        };
        if to_tv.send(piece).await.is_err() {
            return Ok(()); // the TV is gone
        }
    }
    Ok(())
}

impl Unit {
    /// The times without the data.
    fn clone_times(&self) -> Self {
        Self {
            pts: self.pts,
            dts: self.dts,
            key: self.key,
            data: Vec::new(),
        }
    }
}

/// Lets a segment begin at the last key frame at or before `want`; returns how much was cut.
fn trim(units: &mut Units, want: Duration) -> Duration {
    let ticks = |d: Duration| i64::try_from(d.as_millis()).unwrap_or(i64::MAX / 90) * 90;
    let time = |t: i64| Duration::from_millis(u64::try_from(t / 90).unwrap_or(0));
    let Some(first) = units.video.first().map(|u| u.pts) else {
        let Some(first) = units.audio.first().map(|u| u.pts) else {
            return Duration::ZERO;
        };
        units.audio.retain(|u| u.pts - first >= ticks(want));
        return want;
    };
    let from = units
        .video
        .iter()
        .rposition(|u| u.key && u.pts - first <= ticks(want))
        .unwrap_or(0);
    units.video.drain(..from);
    units
        .video
        .first()
        .map_or(Duration::ZERO, |u| time(u.pts - first))
}

/// Writes pictures and sound in the order of their decoding times.
fn interleave(muxer: &mut Muxer, video: &[Unit], sound: &[Unit]) -> Vec<u8> {
    let mut out = Vec::new();
    muxer.tables(&mut out);
    let (mut v, mut s) = (video.iter().peekable(), sound.iter().peekable());
    loop {
        match (v.peek(), s.peek()) {
            (Some(a), b) if b.is_none_or(|b| a.dts <= b.dts) => {
                muxer.video(a, &mut out);
                v.next();
            }
            (_, Some(b)) => {
                muxer.audio(b, &mut out);
                s.next();
            }
            _ => return out,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::tests::{u, Mock, FAST};
    use super::super::{feed, probe, Choice, FeedPlan};
    use super::*;
    use crate::fmp4::fixtures::{audio_init, fragment, picture, video_init};
    use crate::mux::{AudioFormat, VideoFormat};

    const MASTER: &str = "https://s.example/v/master.m3u8";

    /// Ten seconds per segment, one picture per second with a key frame every five; numbers run
    /// on through the video.
    fn pictures(segment: u8) -> Vec<u8> {
        let samples: Vec<_> = (0..10)
            .map(|i| picture(segment * 10 + i, i % 5 == 0))
            .collect();
        // The file's time begins at 1000 s, not at 0.
        fragment(1, 1_000_000 + u64::from(segment) * 10_000, 1000, &samples)
    }

    /// Six seconds of sound per segment, in half-second frames for the test's sake.
    fn sound(segment: u8) -> Vec<u8> {
        let samples: Vec<_> = (0..12).map(|i| (vec![segment * 12 + i; 9], true)).collect();
        fragment(
            2,
            48_000_000 + u64::from(segment) * 288_000,
            24_000,
            &samples,
        )
    }

    fn list(name: &str, count: u8, seconds: u8) -> String {
        use std::fmt::Write;
        let mut l = format!("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-MAP:URI=\"{name}.mp4\"\n");
        for i in 0..count {
            let _ = write!(l, "#EXTINF:{seconds},\n{name}{i}.m4s\n");
        }
        l + "#EXT-X-ENDLIST\n"
    }

    /// Thirty seconds of video with its sound in a playlist of its own.
    fn cmaf() -> Mock {
        let master = "#EXTM3U\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"de\",URI=\"other.m3u8\"\n\
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",DEFAULT=YES,URI=\"a.m3u8\"\n\
            #EXT-X-STREAM-INF:BANDWIDTH=9000000,CODECS=\"av01.0.08M.08,mp4a.40.2\",AUDIO=\"a\"\n\
            av1.m3u8\n\
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.640028,mp4a.40.2\",AUDIO=\"a\"\n\
            v.m3u8\n";
        let mut m = Mock::default()
            .playlist(MASTER, &[master])
            .playlist("https://s.example/v/v.m3u8", &[&list("v", 3, 10)])
            .playlist("https://s.example/v/a.m3u8", &[&list("a", 5, 6)])
            .segment("https://s.example/v/v.mp4", &video_init(false))
            .segment("https://s.example/v/a.mp4", &audio_init());
        for i in 0..3 {
            m = m.segment(&format!("https://s.example/v/v{i}.m4s"), &pictures(i));
        }
        for i in 0..5 {
            m = m.segment(&format!("https://s.example/v/a{i}.m4s"), &sound(i));
        }
        m
    }

    async fn play(m: &Mock, start: u64) -> (Units, FeedMeter) {
        let src = u(MASTER);
        let plan = FeedPlan {
            start: Duration::from_secs(start),
            vod: Some(Arc::new(probe(m, &src, &Choice::default()).await.unwrap())),
            choice: Choice::default(),
        };
        let meter = FeedMeter::starting_at(plan.start);
        let mut out = Vec::new();
        feed(m, &src, &plan, &mut out, &meter, FAST).await.unwrap();
        (demux(&out), meter)
    }

    /// Number and time in seconds of each unit.
    fn numbers(units: &[Unit]) -> Vec<(u8, f64)> {
        units
            .iter()
            .map(|u| {
                (
                    *u.data.last().unwrap(),
                    f64::from(u32::try_from(u.pts).unwrap()) / 90_000.0,
                )
            })
            .collect()
    }

    #[tokio::test]
    async fn fmp4_with_separate_sound_becomes_one_stream() {
        let m = cmaf();
        let (got, meter) = play(&m, 0).await;
        assert_eq!(got.video_format, Some(VideoFormat::H264));
        assert_eq!(got.audio_format, Some(AudioFormat::Aac));
        let expected: Vec<_> = (0..30).map(|i| (i, 1.0 + f64::from(i))).collect();
        assert_eq!(numbers(&got.video), expected);
        // Sound and picture begin together and stay together; the last frame of sound comes after
        // the last picture and is left out.
        let expected: Vec<_> = (0..59).map(|i| (i, 1.0 + f64::from(i) / 2.0)).collect();
        assert_eq!(numbers(&got.audio), expected);
        assert!(got.video[0].key && got.video[5].key && !got.video[1].key);
        assert!(meter.complete());
        assert_eq!(meter.sent(), Duration::from_secs(30));
    }

    #[tokio::test]
    async fn a_skip_begins_at_a_key_frame_with_its_sound() {
        let m = cmaf();
        let (got, meter) = play(&m, 17).await;
        assert_eq!(meter.began(), Duration::from_secs(15));
        assert_eq!(numbers(&got.video)[0], (15, 1.0));
        assert_eq!(numbers(&got.audio)[0], (30, 1.0));
        assert_eq!(got.video.len(), 15);
        assert!(!m
            .fetched
            .lock()
            .unwrap()
            .iter()
            .any(|u| u.ends_with("v0.m4s") || u.ends_with("a0.m4s")));
    }

    #[tokio::test]
    async fn protected_fmp4_is_refused_before_casting() {
        let m = cmaf().segment("https://s.example/v/v.mp4", &video_init(true));
        let e = probe(&m, &u(MASTER), &Choice::default())
            .await
            .unwrap_err()
            .to_string();
        assert!(e.contains("DRM"), "{e}");
    }

    #[tokio::test]
    async fn one_file_with_byte_ranges_and_a_break_in_time() {
        // Init and segments in one file; the second segment is an advertisement with other times.
        let ad = fragment(1, 5_000, 1000, &[picture(90, true), picture(91, false)]);
        let parts = [video_init(false), pictures(0), ad, pictures(1)];
        let mut list = format!(
            "#EXTM3U\n#EXT-X-MAP:URI=\"all.mp4\",BYTERANGE=\"{}@0\"\n",
            parts[0].len()
        );
        list += &format!(
            "#EXTINF:10,\n#EXT-X-BYTERANGE:{}@{}\nall.mp4\n",
            parts[1].len(),
            parts[0].len()
        );
        for (p, s) in [(&parts[2], 2), (&parts[3], 10)] {
            list += &format!(
                "#EXT-X-DISCONTINUITY\n#EXTINF:{s},\n#EXT-X-BYTERANGE:{}\nall.mp4\n",
                p.len()
            );
        }
        list += "#EXT-X-ENDLIST\n";
        let m = Mock::default()
            .playlist(MASTER, &[&list])
            .segment("https://s.example/v/all.mp4", &parts.concat());
        let (got, _) = play(&m, 0).await;
        let n = numbers(&got.video);
        assert_eq!(n.iter().map(|x| x.0).collect::<Vec<_>>(), {
            let mut all: Vec<u8> = (0..10).collect();
            all.extend([90, 91]);
            all.extend(10..20);
            all
        });
        assert!(n
            .windows(2)
            .all(|w| w[1].1 > w[0].1 && w[1].1 < w[0].1 + 1.1));
        assert_eq!(got.audio_format, None);
    }
}
