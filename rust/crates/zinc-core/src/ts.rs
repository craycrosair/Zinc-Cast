//! Just enough MPEG-TS (ISO 13818-1) to begin a stream somewhere inside a segment.
//!
//! A skip lands inside a segment that may be ten seconds long. A TV can start decoding only at a
//! key frame, so [`Trimmer`] drops what comes before the last key frame at or before the wanted
//! time and puts the program tables in front. It works on the stream as it downloads and never
//! waits for the whole segment, because a TV gives up on a silent connection.

use std::time::Duration;

/// Bytes in a transport stream packet.
pub const PACKET: usize = 188;
pub(crate) const SYNC: u8 = 0x47;
/// PES time stamps tick at 90 kHz and wrap at 33 bits.
const TICKS_PER_SECOND: u64 = 90_000;
const PTS_WRAP: u64 = 1 << 33;
/// Most data held back while looking for the place to begin; beyond it everything held is sent.
const MAX_HELD: usize = 24 * 1024 * 1024;

/// One transport stream packet, read in place.
pub(crate) struct Packet<'a>(pub(crate) &'a [u8]);

impl<'a> Packet<'a> {
    pub(crate) fn pid(&self) -> u16 {
        u16::from(self.0[1] & 0x1f) << 8 | u16::from(self.0[2])
    }

    /// A PES packet or a table begins in this packet.
    pub(crate) fn starts_unit(&self) -> bool {
        self.0[1] & 0x40 != 0
    }

    /// The `random_access_indicator` of the adaptation field.
    pub(crate) fn random_access(&self) -> bool {
        self.0[3] & 0x20 != 0 && self.0[4] > 0 && self.0[5] & 0x40 != 0
    }

    pub(crate) fn payload(&self) -> &'a [u8] {
        if self.0[3] & 0x10 == 0 {
            return &[];
        }
        let from = if self.0[3] & 0x20 != 0 {
            5 + usize::from(self.0[4])
        } else {
            4
        };
        self.0.get(from..).unwrap_or_default()
    }
}

/// The presentation time stamp of the PES packet that begins in `payload`, and what follows its
/// header.
fn pes_start(payload: &[u8]) -> Option<(u64, &[u8])> {
    let p = payload;
    if p.len() < 14 || p[..3] != [0, 0, 1] || p[7] & 0x80 == 0 {
        return None;
    }
    let pts = u64::from(p[9] >> 1 & 0x07) << 30
        | u64::from(p[10]) << 22
        | u64::from(p[11] >> 1) << 15
        | u64::from(p[12]) << 7
        | u64::from(p[13] >> 1);
    Some((pts, p.get(9 + usize::from(p[8])..).unwrap_or_default()))
}

/// The section that begins in a table packet's `payload`, after the pointer field.
pub(crate) fn section(payload: &[u8]) -> Option<&[u8]> {
    payload.get(1 + usize::from(*payload.first()?)..)
}

/// The program map PID of the first program in a program association section.
pub(crate) fn pmt_pid(section: &[u8]) -> Option<u16> {
    if *section.first()? != 0 {
        return None;
    }
    let length = usize::from(section.get(1)? & 0x0f) << 8 | usize::from(*section.get(2)?);
    let end = (3 + length).checked_sub(4)?;
    section
        .get(8..end.min(section.len()))?
        .as_chunks::<4>()
        .0
        .iter()
        .find(|e| e[0] != 0 || e[1] != 0) // program 0 is the network table
        .map(|e| u16::from(e[2] & 0x1f) << 8 | u16::from(e[3]))
}

/// The streams of a program: PID and stream type of each.
pub(crate) fn streams(section: &[u8]) -> Vec<(u16, u8)> {
    let read = || {
        if *section.first()? != 2 {
            return None;
        }
        let length = usize::from(section.get(1)? & 0x0f) << 8 | usize::from(*section.get(2)?);
        let end = (3 + length).checked_sub(4)?.min(section.len());
        let mut at =
            12 + (usize::from(section.get(10)? & 0x0f) << 8 | usize::from(*section.get(11)?));
        let mut found = Vec::new();
        while at + 5 <= end {
            let pid = u16::from(section[at + 1] & 0x1f) << 8 | u16::from(section[at + 2]);
            found.push((pid, section[at]));
            at += 5 + (usize::from(section[at + 3] & 0x0f) << 8 | usize::from(section[at + 4]));
        }
        Some(found)
    };
    read().unwrap_or_default()
}

/// The video of a program: its PID and stream type.
fn video_stream(section: &[u8]) -> Option<(u16, u8)> {
    streams(section)
        .into_iter()
        .find(|s| matches!(s.1, 0x01 | 0x02 | 0x10 | 0x1b | 0x24))
}

/// Whether the video data that begins a PES packet begins with a key frame. Encoders should also
/// set the random access flag, but not all do. H.264 and HEVC put the parameter sets in front.
pub(crate) fn begins_with_key_frame(kind: u8, es: &[u8]) -> bool {
    let mut i = 0;
    while i + 3 < es.len() {
        if es[i..i + 3] != [0, 0, 1] {
            i += 1;
            continue;
        }
        let header = es[i + 3];
        match kind {
            0x1b => match header & 0x1f {
                5 | 7 => return true,
                1 => return false,
                _ => {}
            },
            0x24 => match header >> 1 & 0x3f {
                16..=21 | 32..=34 => return true,
                0..=9 => return false,
                _ => {}
            },
            _ => return header == 0xb3, // MPEG-2 sequence header
        }
        i += 3;
    }
    false
}

/// Cuts the beginning off a transport stream segment. See the module docs.
#[derive(Debug)]
pub struct Trimmer {
    /// Wanted distance from the segment's first picture.
    want: u64,
    /// Bytes of an incomplete packet.
    rest: Vec<u8>,
    /// What to send if the place to begin turns out to be the newest key frame seen.
    held: Vec<u8>,
    /// The newest program tables, sent in front of `held` once something was dropped.
    pat: Vec<u8>,
    pmt: Vec<u8>,
    pmt_pid: Option<u16>,
    video: Option<(u16, u8)>,
    first_pts: Option<u64>,
    /// Time of the first picture in `held`, from the segment's first picture.
    cut: u64,
    done: bool,
}

impl Trimmer {
    /// Begins `offset` into the segment, or a little before it.
    #[must_use]
    pub fn new(offset: Duration) -> Self {
        Self {
            want: u64::try_from(offset.as_millis())
                .unwrap_or(u64::MAX)
                .saturating_mul(TICKS_PER_SECOND / 1000),
            rest: Vec::new(),
            held: Vec::new(),
            pat: Vec::new(),
            pmt: Vec::new(),
            pmt_pid: None,
            video: None,
            first_pts: None,
            cut: 0,
            done: false,
        }
    }

    /// How much was cut off.
    #[must_use]
    pub fn cut(&self) -> Duration {
        Duration::from_millis(self.cut / (TICKS_PER_SECOND / 1000))
    }

    /// Takes the next bytes of the segment and returns what the TV should get now.
    pub fn push(&mut self, bytes: &[u8]) -> Vec<u8> {
        if self.done {
            return bytes.to_vec();
        }
        self.rest.extend_from_slice(bytes);
        let mut at = 0;
        while !self.done && self.rest.len() - at >= PACKET {
            if self.rest[at] != SYNC {
                self.done = true; // not what it should be: pass everything on as it is
                break;
            }
            let packet: [u8; PACKET] = self.rest[at..at + PACKET].try_into().unwrap_or([0; PACKET]);
            self.packet(&packet);
            at += PACKET;
        }
        self.rest.drain(..at);
        if self.held.len() > MAX_HELD {
            self.done = true;
        }
        if self.done {
            self.release()
        } else {
            Vec::new()
        }
    }

    /// The segment is over: whatever is still held back.
    pub fn finish(&mut self) -> Vec<u8> {
        self.done = true;
        self.release()
    }

    fn release(&mut self) -> Vec<u8> {
        let mut out = Vec::with_capacity(self.held.len() + self.rest.len() + 2 * PACKET);
        if self.cut > 0 {
            out.extend_from_slice(&self.pat);
            out.extend_from_slice(&self.pmt);
        }
        out.append(&mut self.held);
        out.append(&mut self.rest);
        out
    }

    fn packet(&mut self, bytes: &[u8; PACKET]) {
        let p = Packet(bytes);
        let pid = p.pid();
        if pid == 0 && p.starts_unit() {
            if let Some(found) = section(p.payload()).and_then(pmt_pid) {
                self.pmt_pid = Some(found);
                self.pat = bytes.to_vec();
            }
        } else if Some(pid) == self.pmt_pid && p.starts_unit() {
            // A table longer than one packet is rare; without it the segment is sent whole.
            if let Some(found) = section(p.payload()).and_then(video_stream) {
                self.video = Some(found);
                self.pmt = bytes.to_vec();
            }
        } else if let Some((_, kind)) = self.video.filter(|v| v.0 == pid && p.starts_unit()) {
            if let Some((pts, es)) = pes_start(p.payload()) {
                let first = *self.first_pts.get_or_insert(pts);
                let at = pts.wrapping_sub(first) % PTS_WRAP;
                // B-frames shown before the first picture wrap around to a huge distance.
                let at = if at > PTS_WRAP / 2 { 0 } else { at };
                if at > 0
                    && at <= self.want
                    && (p.random_access() || begins_with_key_frame(kind, es))
                {
                    self.held.clear();
                    self.cut = at;
                }
                // Pictures are stored a little out of order: half a second past the wanted time
                // no key frame before it can follow.
                self.done = at > self.want.saturating_add(TICKS_PER_SECOND / 2);
            }
        }
        self.held.extend_from_slice(bytes);
    }
}

#[cfg(test)]
pub(crate) mod fixtures {
    use super::*;

    pub const PMT_PID: u16 = 0x100;
    pub const VIDEO_PID: u16 = 0x101;
    pub const AUDIO_PID: u16 = 0x102;

    fn packet(pid: u16, start: bool, random_access: bool, payload: &[u8]) -> Vec<u8> {
        let mut p = vec![
            SYNC,
            u8::try_from(pid >> 8).unwrap() | if start { 0x40 } else { 0 },
            u8::try_from(pid & 0xff).unwrap(),
            0x30,
        ];
        let stuffing = PACKET - 4 - 2 - payload.len();
        p.push(u8::try_from(stuffing + 1).unwrap());
        p.push(if random_access { 0x40 } else { 0 });
        p.extend(vec![0xff; stuffing]);
        p.extend_from_slice(payload);
        assert_eq!(p.len(), PACKET);
        p
    }

    pub fn pat() -> Vec<u8> {
        let mut s = vec![0, 0x00, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1];
        s.extend([0xe0 | 0x01, 0x00, 0, 0, 0, 0]);
        packet(0, true, false, &s)
    }

    pub fn pmt() -> Vec<u8> {
        let s = [
            0, 0x02, 0xb0, 23, 0, 1, 0xc1, 0, 0, 0xe1, 0x01, 0xf0, 0, // header
            0x1b, 0xe1, 0x01, 0xf0, 0, // H.264
            0x0f, 0xe1, 0x02, 0xf0, 0, // AAC
            0, 0, 0, 0,
        ];
        packet(PMT_PID, true, false, &s)
    }

    pub fn pes(pid: u16, pts: u64, random_access: bool, es: &[u8]) -> Vec<u8> {
        let b = |v: u64| u8::try_from(v & 0xff).unwrap();
        let mut p = vec![0, 0, 1, 0xe0, 0, 0, 0x80, 0x80, 5];
        p.push(0x21 | b(pts >> 30 << 1 & 0x0e));
        p.push(b(pts >> 22));
        p.push(b(pts >> 15 << 1) | 1);
        p.push(b(pts >> 7));
        p.push(b(pts << 1) | 1);
        p.extend_from_slice(es);
        packet(pid, true, random_access, &p)
    }

    /// `seconds` of video, one picture a second, a key frame every `gop` seconds, beginning at
    /// `base` ticks. Each picture's data ends with its number.
    pub fn segment(base: u64, seconds: u8, gop: u8, flagged: bool) -> Vec<u8> {
        let mut s = pat();
        s.extend(pmt());
        for i in 0..seconds {
            let key = i % gop == 0;
            let nal = if key { 0x65 } else { 0x41 };
            let pts = (base + u64::from(i) * TICKS_PER_SECOND) % PTS_WRAP;
            s.extend(pes(VIDEO_PID, pts, key && flagged, &[0, 0, 0, 1, nal, i]));
            s.extend(pes(AUDIO_PID, pts, false, &[0xff, 0xf1, i]));
        }
        s
    }

    /// The numbers of the pictures in a stream made by [`segment`].
    pub fn pictures(stream: &[u8]) -> Vec<u8> {
        stream
            .as_chunks::<PACKET>()
            .0
            .iter()
            .filter(|p| Packet(p.as_slice()).pid() == VIDEO_PID)
            .map(|p| p[PACKET - 1])
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::fixtures::*;
    use super::*;

    fn trim(segment: &[u8], offset: Duration, chunk: usize) -> (Vec<u8>, Duration) {
        let mut t = Trimmer::new(offset);
        let mut out = Vec::new();
        for c in segment.chunks(chunk) {
            out.extend(t.push(c));
        }
        out.extend(t.finish());
        (out, t.cut())
    }

    #[test]
    fn begins_at_the_key_frame_before_the_wanted_time() {
        for flagged in [true, false] {
            let s = segment(900_000, 10, 2, flagged);
            for chunk in [1, 100, PACKET, 1000, s.len()] {
                let (out, cut) = trim(&s, Duration::from_millis(5500), chunk);
                assert_eq!(
                    cut,
                    Duration::from_secs(4),
                    "flagged {flagged} chunk {chunk}"
                );
                assert_eq!(pictures(&out), vec![4, 5, 6, 7, 8, 9]);
                assert_eq!(out.len() % PACKET, 0);
                assert_eq!(out[..PACKET], pat()[..]);
                assert_eq!(out[PACKET..2 * PACKET], pmt()[..]);
            }
        }
    }

    #[test]
    fn sends_from_the_right_place_before_the_segment_is_over() {
        let s = segment(0, 10, 1, true);
        let mut t = Trimmer::new(Duration::from_secs(3));
        let half = t.push(&s[..s.len() / 2 + PACKET]);
        assert_eq!(pictures(&half).first(), Some(&3));
    }

    #[test]
    fn a_segment_with_one_key_frame_is_sent_whole() {
        let s = segment(0, 6, 6, true);
        let (out, cut) = trim(&s, Duration::from_secs(4), 500);
        assert_eq!((out, cut), (s, Duration::ZERO));
    }

    #[test]
    fn time_stamps_may_wrap() {
        let s = segment(PTS_WRAP - 3 * TICKS_PER_SECOND, 8, 1, true);
        let (out, cut) = trim(&s, Duration::from_secs(5), 188);
        assert_eq!(cut, Duration::from_secs(5));
        assert_eq!(pictures(&out), vec![5, 6, 7]);
    }

    #[test]
    fn anything_else_passes_unchanged() {
        for data in [
            vec![0x47u8; 10],
            b"not a transport stream".repeat(30),
            [segment(0, 3, 1, true), vec![1, 2, 3]].concat()[..PACKET].to_vec(),
            vec![0x47u8; PACKET * 5],
        ] {
            let (out, cut) = trim(&data, Duration::from_secs(2), 77);
            assert_eq!((out, cut), (data, Duration::ZERO));
        }
    }

    #[test]
    fn broken_tables_do_not_panic() {
        for kind in [0u8, 2] {
            for len in 0..40usize {
                let mut s = vec![kind];
                s.extend(vec![0xffu8; len]);
                let _ = pmt_pid(&s);
                let _ = video_stream(&s);
                let _ = section(&s);
                let _ = pes_start(&s);
            }
        }
    }
}
