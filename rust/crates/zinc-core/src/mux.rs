//! Writes an MPEG transport stream from single pictures and sound frames, and reads them out of
//! one. The relay uses it to bring together what a TV wants in one stream but a web video keeps
//! apart: fMP4 segments ([`crate::fmp4`]) and sound in a playlist of its own.
//!
//! Times are in 90 kHz ticks. The writer passes the data on unchanged, nothing is re-encoded.

use crate::ts::{self, Packet, PACKET};

/// Tick rate of a transport stream.
pub const TICKS_PER_SECOND: i64 = 90_000;
const WRAP: i64 = 1 << 33;
const PMT_PID: u16 = 0x1000;
const VIDEO_PID: u16 = 0x100;
const AUDIO_PID: u16 = 0x101;
const NULL_PID: u16 = 0x1fff;
/// The clock runs this far ahead of the picture, so that the TV can fill its buffer.
const CLOCK_LEAD: i64 = 63_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VideoFormat {
    H264,
    Hevc,
    Mpeg2,
}

impl VideoFormat {
    fn stream_type(self) -> u8 {
        match self {
            Self::H264 => 0x1b,
            Self::Hevc => 0x24,
            Self::Mpeg2 => 0x02,
        }
    }

    fn from_stream_type(t: u8) -> Option<Self> {
        match t {
            0x1b => Some(Self::H264),
            0x24 => Some(Self::Hevc),
            0x01 | 0x02 => Some(Self::Mpeg2),
            _ => None,
        }
    }

    /// The access unit delimiter that a transport stream wants in front of every picture.
    pub(crate) fn delimiter(self) -> &'static [u8] {
        match self {
            Self::H264 => &[0, 0, 0, 1, 0x09, 0xf0],
            Self::Hevc => &[0, 0, 0, 1, 0x46, 0x01, 0x50],
            Self::Mpeg2 => &[],
        }
    }

    pub(crate) fn is_delimiter(self, nal: &[u8]) -> bool {
        match self {
            Self::H264 => nal[0] & 0x1f == 9,
            Self::Hevc => nal[0] >> 1 & 0x3f == 35,
            Self::Mpeg2 => false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AudioFormat {
    Aac,
    /// AAC in LATM framing, from another transport stream.
    AacLatm,
    Mp2,
    Mp3,
    Ac3,
    Eac3,
}

impl AudioFormat {
    fn stream_type(self) -> u8 {
        match self {
            Self::Aac => 0x0f,
            Self::AacLatm => 0x11,
            Self::Mp3 => 0x03,
            Self::Mp2 => 0x04,
            Self::Ac3 => 0x81,
            Self::Eac3 => 0x87,
        }
    }

    fn from_stream_type(t: u8) -> Option<Self> {
        match t {
            0x0f => Some(Self::Aac),
            0x11 => Some(Self::AacLatm),
            0x03 => Some(Self::Mp3),
            0x04 => Some(Self::Mp2),
            0x81 => Some(Self::Ac3),
            0x87 => Some(Self::Eac3),
            _ => None,
        }
    }

    /// Private formats say what they are in a registration descriptor.
    fn descriptors(self) -> &'static [u8] {
        match self {
            Self::Ac3 => &[5, 4, b'A', b'C', b'-', b'3'],
            Self::Eac3 => &[5, 4, b'E', b'A', b'C', b'3'],
            _ => &[],
        }
    }

    fn stream_id(self) -> u8 {
        match self {
            Self::Ac3 | Self::Eac3 => 0xbd,
            _ => 0xc0,
        }
    }
}

/// One picture, or one or more whole sound frames.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Unit {
    pub pts: i64,
    pub dts: i64,
    pub key: bool,
    pub data: Vec<u8>,
}

/// What a segment holds, in decoding order per track.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Units {
    pub video_format: Option<VideoFormat>,
    pub audio_format: Option<AudioFormat>,
    pub video: Vec<Unit>,
    pub audio: Vec<Unit>,
}

// ------------------------------------------------------------------------------- writing

/// Writes one program with up to one video and one audio stream.
#[derive(Debug)]
pub struct Muxer {
    video: Option<VideoFormat>,
    audio: Option<AudioFormat>,
    /// Packet counters of the tables, video and audio.
    counters: [(u16, u8); 4],
}

impl Muxer {
    #[must_use]
    pub fn new(video: Option<VideoFormat>, audio: Option<AudioFormat>) -> Self {
        Self {
            video,
            audio,
            counters: [(0, 0), (PMT_PID, 0), (VIDEO_PID, 0), (AUDIO_PID, 0)],
        }
    }

    fn header(&mut self, pid: u16, start: bool, adaptation: bool) -> [u8; 4] {
        let counter = self
            .counters
            .iter_mut()
            .find(|c| c.0 == pid)
            .map_or(0, |c| {
                let now = c.1;
                c.1 = (now + 1) & 0x0f;
                now
            });
        let [high, low] = pid.to_be_bytes();
        [
            0x47,
            high | if start { 0x40 } else { 0 },
            low,
            if adaptation { 0x30 } else { 0x10 } | counter,
        ]
    }

    /// The program tables. They go in front of the stream and are repeated so that a TV that
    /// joins late finds them.
    pub fn tables(&mut self, out: &mut Vec<u8>) {
        let [high, low] = PMT_PID.to_be_bytes();
        self.table(0, 0x00, &[0, 1, 0xe0 | high, low], out);

        let clock = if self.video.is_some() {
            VIDEO_PID
        } else {
            AUDIO_PID
        };
        let [high, low] = clock.to_be_bytes();
        let mut body = vec![0xe0 | high, low, 0xf0, 0];
        let mut stream = |kind: u8, pid: u16, descriptors: &[u8]| {
            let [high, low] = pid.to_be_bytes();
            body.extend([kind, 0xe0 | high, low, 0xf0]);
            body.push(descriptors.len().to_le_bytes()[0]);
            body.extend_from_slice(descriptors);
        };
        if let Some(v) = self.video {
            stream(v.stream_type(), VIDEO_PID, &[]);
        }
        if let Some(a) = self.audio {
            stream(a.stream_type(), AUDIO_PID, a.descriptors());
        }
        self.table(PMT_PID, 0x02, &body, out);
    }

    /// One table that fits into a packet. Both have the number 1 in the field after the length:
    /// the stream's id in one, the program's in the other.
    fn table(&mut self, pid: u16, id: u8, body: &[u8], out: &mut Vec<u8>) {
        let length = (body.len() + 9).to_le_bytes()[0];
        let mut section = vec![id, 0xb0, length, 0, 1, 0xc1, 0, 0];
        section.extend_from_slice(body);
        let crc = crc32(&section);
        section.extend(crc.to_be_bytes());
        out.extend(self.header(pid, true, false));
        out.push(0); // the section begins right here
        out.extend_from_slice(&section);
        out.resize(out.len() + PACKET - 5 - section.len(), 0xff);
    }

    pub fn video(&mut self, u: &Unit, out: &mut Vec<u8>) {
        self.unit(VIDEO_PID, 0xe0, u, true, out);
    }

    pub fn audio(&mut self, u: &Unit, out: &mut Vec<u8>) {
        let id = self.audio.map_or(0xc0, AudioFormat::stream_id);
        let clock = self.video.is_none();
        self.unit(AUDIO_PID, id, u, clock, out);
    }

    fn unit(&mut self, pid: u16, stream_id: u8, u: &Unit, clock: bool, out: &mut Vec<u8>) {
        let both = u.pts != u.dts;
        let mut head = vec![0, 0, 1, stream_id, 0, 0, 0x84];
        head.push(if both { 0xc0 } else { 0x80 });
        head.push(if both { 10 } else { 5 });
        stamp(if both { 0x31 } else { 0x21 }, u.pts, &mut head);
        if both {
            stamp(0x11, u.dts, &mut head);
        }
        // A picture may be longer than the field can say; then it stays 0, as is allowed.
        if let Ok(n) = u16::try_from(head.len() - 6 + u.data.len()) {
            head[4..6].copy_from_slice(&n.to_be_bytes());
        }

        out.reserve(u.data.len() + u.data.len() / 40 + 2 * PACKET);
        let mut data = &u.data[..];
        let mut first = true;
        while first || !data.is_empty() {
            let start = std::mem::take(&mut first);
            let head: &[u8] = if start { &head } else { &[] };
            // The adaptation field: clock and key frame mark, then filling up the last packet.
            let mut fields = Vec::new();
            if start && (clock || u.key) {
                fields.push(if u.key { 0x40 } else { 0 } | if clock { 0x10 } else { 0 });
                if clock {
                    pcr(u.dts - CLOCK_LEAD, &mut fields);
                }
            }
            let mut space = PACKET - 4 - head.len();
            if !fields.is_empty() {
                space -= 1 + fields.len();
            }
            let n = data.len().min(space);
            let mut spare = space - n;
            let adaptation = !fields.is_empty() || spare > 0;
            out.extend(self.header(pid, start, adaptation));
            if adaptation {
                if fields.is_empty() {
                    spare -= 1; // the length byte itself
                    if spare > 0 {
                        fields.push(0);
                        spare -= 1;
                    }
                }
                fields.resize(fields.len() + spare, 0xff);
                out.push(fields.len().to_le_bytes()[0]);
                out.extend_from_slice(&fields);
            }
            out.extend_from_slice(head);
            out.extend_from_slice(&data[..n]);
            data = &data[n..];
        }
    }
}

/// A packet without content. Keeps a connection alive while nothing is there to send.
#[must_use]
pub fn null_packet() -> [u8; PACKET] {
    let mut p = [0xff; PACKET];
    let [high, low] = NULL_PID.to_be_bytes();
    p[..4].copy_from_slice(&[0x47, high, low, 0x10]);
    p
}

/// A time stamp's 33 bits, spread over five bytes with marker bits.
fn stamp(mark: u8, t: i64, out: &mut Vec<u8>) {
    let t = t.rem_euclid(WRAP);
    let b = |v: i64| v.to_le_bytes()[0];
    out.push(mark & 0xf1 | b(t >> 29) & 0x0e);
    out.push(b(t >> 22));
    out.push(b(t >> 14) | 1);
    out.push(b(t >> 7));
    out.push(b(t << 1) | 1);
}

fn pcr(t: i64, out: &mut Vec<u8>) {
    let t = t.rem_euclid(WRAP);
    let b = |v: i64| v.to_le_bytes()[0];
    out.extend([
        b(t >> 25),
        b(t >> 17),
        b(t >> 9),
        b(t >> 1),
        b(t << 7) | 0x7e,
        0,
    ]);
}

/// The checksum of MPEG tables.
fn crc32(data: &[u8]) -> u32 {
    data.iter().fold(0xffff_ffff, |crc, b| {
        (0..8).fold(crc ^ u32::from(*b) << 24, |c, _| {
            c << 1 ^ if c & 0x8000_0000 != 0 { 0x04c1_1db7 } else { 0 }
        })
    })
}

// ------------------------------------------------------------------------------- reading

/// Pictures and sound of a whole transport stream segment.
#[must_use]
pub fn demux(data: &[u8]) -> Units {
    struct Stream {
        pid: u16,
        video: Option<VideoFormat>,
        /// The unit being put together: its data so far, and whether it is marked a key frame.
        open: Option<(Vec<u8>, bool)>,
        units: Vec<Unit>,
    }

    impl Stream {
        fn close(&mut self) {
            let Some((pes, marked)) = self.open.take() else {
                return;
            };
            let Some((pts, dts, es)) = pes_times(&pes) else {
                return;
            };
            let key = marked
                || self
                    .video
                    .is_none_or(|v| ts::begins_with_key_frame(v.stream_type(), es));
            self.units.push(Unit {
                pts,
                dts,
                key,
                data: es.to_vec(),
            });
        }
    }

    let mut out = Units::default();
    let mut pmt_pid = None;
    let mut video: Option<Stream> = None;
    let mut audio: Option<Stream> = None;
    for packet in data.as_chunks::<PACKET>().0 {
        let p = Packet(packet);
        if packet[0] != ts::SYNC {
            continue;
        }
        let pid = p.pid();
        if pid == 0 && p.starts_unit() {
            pmt_pid = ts::section(p.payload()).and_then(ts::pmt_pid).or(pmt_pid);
        } else if Some(pid) == pmt_pid && p.starts_unit() {
            for (stream, kind) in ts::section(p.payload())
                .map(ts::streams)
                .unwrap_or_default()
            {
                let new = |video| Stream {
                    pid: stream,
                    video,
                    open: None,
                    units: Vec::new(),
                };
                if let Some(v) = VideoFormat::from_stream_type(kind) {
                    if video.is_none() {
                        out.video_format = Some(v);
                        video = Some(new(Some(v)));
                    }
                } else if let Some(a) = AudioFormat::from_stream_type(kind) {
                    if audio.is_none() {
                        out.audio_format = Some(a);
                        audio = Some(new(None));
                    }
                }
            }
        } else if let Some(s) = [&mut video, &mut audio]
            .into_iter()
            .flatten()
            .find(|s| s.pid == pid)
        {
            if p.starts_unit() {
                s.close();
                s.open = Some((Vec::new(), p.random_access()));
            }
            if let Some((data, _)) = &mut s.open {
                data.extend_from_slice(p.payload());
            }
        }
    }
    let finish = |s: Option<Stream>| {
        s.map(|mut s| {
            s.close();
            s.units
        })
        .unwrap_or_default()
    };
    out.video = finish(video);
    out.audio = finish(audio);
    out
}

/// Presentation and decoding time and the data of a PES packet.
fn pes_times(pes: &[u8]) -> Option<(i64, i64, &[u8])> {
    let head = pes.get(..9)?;
    if head[..3] != [0, 0, 1] || head[7] & 0x80 == 0 {
        return None;
    }
    let time = |at: usize| -> Option<i64> {
        let b = pes.get(at..at + 5)?;
        let b = |i: usize| i64::from(b[i]);
        Some((b(0) >> 1 & 7) << 30 | b(1) << 22 | (b(2) >> 1) << 15 | b(3) << 7 | b(4) >> 1)
    };
    let pts = time(9)?;
    let dts = if head[7] & 0x40 != 0 { time(14)? } else { pts };
    // The time stamps wrap; decoding never comes long after showing.
    let dts = if dts > pts + WRAP / 2 {
        dts - WRAP
    } else {
        dts
    };
    let end = match usize::from(u16::from_be_bytes([head[4], head[5]])) {
        0 => pes.len(),
        n => pes.len().min(6 + n),
    };
    Some((pts, dts, pes.get(9 + usize::from(head[8])..end)?))
}

/// AAC frames as they are, with an ID3 tag in front that says when they begin.
///
/// Returns `None` if `data` isn't that.
#[must_use]
pub fn packed_aac(data: &[u8]) -> Option<Units> {
    const RATES: [i64; 13] = [
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025,
        8_000, 7_350,
    ];
    const OWNER: &[u8] = b"com.apple.streaming.transportStreamTimestamp\0";
    let mut rest = data;
    let mut begin = 0i64;
    while let Some(tag) = rest.get(..10).filter(|t| t.starts_with(b"ID3")) {
        let size = tag[6..]
            .iter()
            .fold(0usize, |n, b| n << 7 | usize::from(b & 0x7f))
            + 10;
        let body = rest.get(..size)?;
        if let Some(at) = body.windows(OWNER.len()).position(|w| w == OWNER) {
            let t = body.get(at + OWNER.len()..at + OWNER.len() + 8)?;
            begin = t.iter().fold(0i64, |n, b| n << 8 | i64::from(*b)) & (WRAP - 1);
        }
        rest = &rest[size..];
    }
    let mut out = Units {
        audio_format: Some(AudioFormat::Aac),
        ..Units::default()
    };
    let mut frames = 0i64;
    while let Some(h) = rest.get(..7) {
        if h[0] != 0xff || h[1] & 0xf6 != 0xf0 {
            break;
        }
        let rate = *RATES.get(usize::from(h[2] >> 2 & 0x0f))?;
        let n = usize::from(h[3] & 3) << 11 | usize::from(h[4]) << 3 | usize::from(h[5] >> 5);
        let Some(frame) = rest.get(..n).filter(|_| n >= 7) else {
            break;
        };
        let pts = begin + frames * 1024 * TICKS_PER_SECOND / rate;
        out.audio.push(Unit {
            pts,
            dts: pts,
            key: true,
            data: frame.to_vec(),
        });
        frames += 1;
        rest = &rest[n..];
    }
    (!out.audio.is_empty()).then_some(out)
}

/// The time nearest to `reference` that has the same 33 bits as `t`.
#[must_use]
pub fn near(t: i64, reference: i64) -> i64 {
    let d = (t - reference).rem_euclid(WRAP);
    reference + if d > WRAP / 2 { d - WRAP } else { d }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unit(pts: i64, dts: i64, key: bool, len: usize) -> Unit {
        let mut data = vec![0, 0, 0, 1, if key { 0x65 } else { 0x41 }];
        data.extend((0..len).map(|i| i.to_le_bytes()[0]));
        Unit {
            pts,
            dts,
            key,
            data,
        }
    }

    #[test]
    fn what_is_written_can_be_read_again() {
        let mut m = Muxer::new(Some(VideoFormat::H264), Some(AudioFormat::Eac3));
        let mut out = Vec::new();
        m.tables(&mut out);
        let mut video = Vec::new();
        let mut audio = Vec::new();
        // Lengths around every edge of the packet format.
        for (i, len) in (140..340).chain([0, 1, 5000, 70_000]).enumerate() {
            let t = i64::try_from(i).unwrap() * 3600 + WRAP - 100_000;
            let v = unit((t + 7200) % WRAP, t % WRAP, i % 10 == 0, len);
            let a = Unit {
                pts: t % WRAP,
                dts: t % WRAP,
                key: true,
                data: vec![0x0b; len + 1],
            };
            m.video(&v, &mut out);
            m.audio(&a, &mut out);
            assert_eq!(out.len() % PACKET, 0, "length {len}");
            video.push(v);
            audio.push(a);
        }
        let read = demux(&out);
        assert_eq!(read.video_format, Some(VideoFormat::H264));
        assert_eq!(read.audio_format, Some(AudioFormat::Eac3));
        assert_eq!(read.video.len(), video.len());
        for (r, w) in read.video.iter().zip(&video) {
            assert_eq!(
                (r.pts, r.dts.rem_euclid(WRAP), r.key),
                (w.pts, w.dts, w.key)
            );
            assert!(r.data == w.data, "{} bytes", w.data.len());
        }
        assert!(read.audio == audio);
        // Counters run on without a gap in every stream.
        for pid in [VIDEO_PID, AUDIO_PID] {
            let c: Vec<u8> = out
                .as_chunks::<PACKET>()
                .0
                .iter()
                .filter(|p| Packet(p.as_slice()).pid() == pid)
                .map(|p| p[3] & 0x0f)
                .collect();
            assert!(c.windows(2).all(|w| w[1] == (w[0] + 1) & 0x0f));
        }
    }

    #[test]
    fn tables_carry_the_right_checksum() {
        // A table followed by its own checksum has the checksum 0.
        let mut out = Vec::new();
        Muxer::new(None, Some(AudioFormat::Ac3)).tables(&mut out);
        for p in out.as_chunks::<PACKET>().0 {
            let n = usize::from(p[7]) + 3;
            assert_eq!(crc32(&p[5..5 + n]), 0);
        }
        assert_eq!(crc32(b"123456789"), 0x0376_e6e7);
    }

    #[test]
    fn packed_aac_begins_when_its_tag_says() {
        let mut data = b"ID3\x04\0\0\0\0\0\x3f".to_vec();
        data.extend(b"PRIV\0\0\0\x35\0\0com.apple.streaming.transportStreamTimestamp\0");
        data.extend(180_000u64.to_be_bytes());
        for n in [20u8, 9] {
            data.extend([0xff, 0xf1, 0x4c, 0x80, n >> 3, n << 5 | 0x1f, 0xfc]);
            data.extend(vec![n; usize::from(n) - 7]);
        }
        let u = packed_aac(&data).unwrap();
        let got: Vec<_> = u.audio.iter().map(|a| (a.pts, a.data.len())).collect();
        assert_eq!(got, [(180_000, 20), (181_920, 9)]);
        assert!(packed_aac(b"WEBVTT").is_none());
    }

    #[test]
    fn wrapped_times_are_put_next_to_each_other() {
        assert_eq!(near(5, WRAP * 3 + 10), WRAP * 3 + 5);
        assert_eq!(near(WRAP - 5, 10), -5);
        assert_eq!(near(700, 100), 700);
    }
}
