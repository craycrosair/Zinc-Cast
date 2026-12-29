//! Reads fragmented MP4 (CMAF) segments: the init segment's tracks and the samples of a fragment.
//!
//! Only what HLS needs: H.264, HEVC, AAC, AC-3, E-AC-3 and MP3 tracks. Samples come out the way an
//! MPEG transport stream carries them ([`crate::mux`]): video with start codes and its parameter
//! sets in front of key frames, AAC frames with ADTS headers, times in 90 kHz ticks.
//!
//! All input is untrusted: every read is bounds-checked and sizes are taken from the data at hand.

use crate::error::{CoreError, Result};
use crate::mux::{AudioFormat, Unit, Units, VideoFormat};

const MAX_SAMPLES: usize = 200_000;

fn unsupported(detail: impl Into<String>) -> CoreError {
    CoreError::UnsupportedMedia {
        detail: detail.into(),
    }
}

fn broken() -> CoreError {
    unsupported("this stream's fMP4 segments can't be read")
}

/// Reads big-endian fields from the front of a slice.
#[derive(Clone, Copy)]
struct Reader<'a>(&'a [u8]);

impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let (a, b) = self.0.split_at_checked(n)?;
        self.0 = b;
        Some(a)
    }

    fn skip(&mut self, n: usize) -> Option<()> {
        self.take(n).map(drop)
    }

    fn u8(&mut self) -> Option<u8> {
        self.take(1).map(|b| b[0])
    }

    fn u16(&mut self) -> Option<u16> {
        self.take(2).map(|b| u16::from_be_bytes([b[0], b[1]]))
    }

    fn u32(&mut self) -> Option<u32> {
        self.take(4)
            .map(|b| u32::from_be_bytes([b[0], b[1], b[2], b[3]]))
    }

    fn u64(&mut self) -> Option<u64> {
        Some(u64::from(self.u32()?) << 32 | u64::from(self.u32()?))
    }
}

/// One box: its type, its payload, and where the box begins in the data it was found in.
struct Mp4Box<'a> {
    kind: [u8; 4],
    body: &'a [u8],
    at: usize,
}

/// The boxes in `data`; stops at the first one that doesn't fit.
fn boxes(data: &[u8]) -> impl Iterator<Item = Mp4Box<'_>> {
    let mut at = 0;
    std::iter::from_fn(move || {
        let mut r = Reader(data.get(at..)?);
        let size = r.u32()?;
        let kind: [u8; 4] = r.take(4)?.try_into().ok()?;
        let (header, size) = match size {
            0 => (8, data.len() - at),
            1 => (16, usize::try_from(r.u64()?).ok()?),
            n => (8, usize::try_from(n).ok()?),
        };
        let body = data.get(at + header..at.checked_add(size)?)?;
        let b = Mp4Box { kind, body, at };
        at += size;
        Some(b)
    })
}

fn child<'a>(data: &'a [u8], kind: &[u8; 4]) -> Option<&'a [u8]> {
    boxes(data).find(|b| &b.kind == kind).map(|b| b.body)
}

fn path<'a>(data: &'a [u8], kinds: &[&[u8; 4]]) -> Option<&'a [u8]> {
    kinds.iter().try_fold(data, |d, k| child(d, k))
}

/// How a track's samples are turned into transport stream units.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Kind {
    /// Bytes of a NAL unit's length, and the parameter sets with start codes.
    Video {
        format: VideoFormat,
        length_size: usize,
        parameter_sets: Vec<u8>,
    },
    /// The first bytes of an ADTS header, for AAC.
    Audio {
        format: AudioFormat,
        adts: Option<[u8; 7]>,
    },
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
struct Defaults {
    duration: u32,
    size: u32,
    flags: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Track {
    id: u32,
    timescale: u32,
    /// Added to every time: the edit list says when the track begins to play, and with what.
    /// Pictures and sound would be apart by a few hundredths of a second without it.
    delay: i64,
    kind: Kind,
    defaults: Defaults,
}

/// What an init segment (`EXT-X-MAP`) describes: at most one video and one audio track.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Init {
    tracks: Vec<Track>,
}

impl Init {
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] for protected tracks, for codecs a transport stream can't
    /// carry and for data that isn't an init segment.
    pub fn parse(data: &[u8]) -> Result<Self> {
        let moov = child(data, b"moov").ok_or_else(broken)?;
        let movie_scale = child(moov, b"mvhd").and_then(timescale);
        let mut tracks: Vec<Track> = Vec::new();
        for trak in boxes(moov).filter(|b| &b.kind == b"trak") {
            let Some(mut t) = track(trak.body, movie_scale)? else {
                continue;
            };
            let video = matches!(t.kind, Kind::Video { .. });
            if tracks
                .iter()
                .any(|o| matches!(o.kind, Kind::Video { .. }) == video)
            {
                continue; // the first of each is the main one
            }
            t.defaults = child(moov, b"mvex")
                .and_then(|m| {
                    boxes(m)
                        .filter(|b| &b.kind == b"trex")
                        .find_map(|b| trex(b.body, t.id))
                })
                .unwrap_or_default();
            tracks.push(t);
        }
        if tracks.is_empty() {
            return Err(broken());
        }
        Ok(Self { tracks })
    }

    #[must_use]
    pub fn video(&self) -> Option<VideoFormat> {
        self.tracks.iter().find_map(|t| match t.kind {
            Kind::Video { format, .. } => Some(format),
            Kind::Audio { .. } => None,
        })
    }

    #[must_use]
    pub fn audio(&self) -> Option<AudioFormat> {
        self.tracks.iter().find_map(|t| match t.kind {
            Kind::Audio { format, .. } => Some(format),
            Kind::Video { .. } => None,
        })
    }

    /// The samples of a media segment, in decoding order per track. `origin` is where `data`
    /// begins in its file (for a byte-range segment).
    ///
    /// # Errors
    /// [`CoreError::UnsupportedMedia`] if `data` holds no readable fragment.
    pub fn units(&self, data: &[u8], origin: u64) -> Result<Units> {
        let mut out = Units {
            video_format: self.video(),
            audio_format: self.audio(),
            ..Units::default()
        };
        let mut found = false;
        for moof in boxes(data).filter(|b| &b.kind == b"moof") {
            for traf in boxes(moof.body).filter(|b| &b.kind == b"traf") {
                self.fragment(data, moof.at, origin, traf.body, &mut out)
                    .ok_or_else(broken)?;
                found = true;
            }
        }
        if found {
            Ok(out)
        } else {
            Err(broken())
        }
    }

    fn fragment(
        &self,
        data: &[u8],
        moof_at: usize,
        origin: u64,
        traf: &[u8],
        out: &mut Units,
    ) -> Option<()> {
        let mut h = Reader(child(traf, b"tfhd")?);
        let flags = h.u32()? & 0x00ff_ffff;
        let id = h.u32()?;
        let Some(track) = self.tracks.iter().find(|t| t.id == id) else {
            return Some(()); // a track that isn't sent (subtitles, a second language)
        };
        let mut base = moof_at;
        if flags & 0x01 != 0 {
            base = usize::try_from(h.u64()?.checked_sub(origin)?).ok()?;
        }
        if flags & 0x02 != 0 {
            h.skip(4)?;
        }
        let mut d = track.defaults.clone();
        if flags & 0x08 != 0 {
            d.duration = h.u32()?;
        }
        if flags & 0x10 != 0 {
            d.size = h.u32()?;
        }
        if flags & 0x20 != 0 {
            d.flags = h.u32()?;
        }
        let mut time = match child(traf, b"tfdt") {
            Some(t) => {
                let mut t = Reader(t);
                if t.u32()? >> 24 == 1 {
                    t.u64()?
                } else {
                    u64::from(t.u32()?)
                }
            }
            None => 0,
        };
        let mut at = base;
        for run in boxes(traf).filter(|b| &b.kind == b"trun") {
            let mut r = Reader(run.body);
            let head = r.u32()?;
            let flags = head & 0x00ff_ffff;
            let signed = head >> 24 != 0;
            let count = usize::try_from(r.u32()?).ok()?;
            if count > MAX_SAMPLES {
                return None;
            }
            if flags & 0x01 != 0 {
                let offset = isize::try_from(r.u32()?.cast_signed()).ok()?;
                at = base.checked_add_signed(offset)?;
            }
            let first_flags = if flags & 0x04 != 0 {
                Some(r.u32()?)
            } else {
                None
            };
            for i in 0..count {
                let duration = if flags & 0x100 != 0 {
                    r.u32()?
                } else {
                    d.duration
                };
                let size = if flags & 0x200 != 0 { r.u32()? } else { d.size };
                let own = if flags & 0x400 != 0 {
                    r.u32()?
                } else {
                    d.flags
                };
                let shift = if flags & 0x800 != 0 { r.u32()? } else { 0 };
                let shift = if signed {
                    i64::from(shift.cast_signed())
                } else {
                    i64::from(shift)
                };
                let end = at.checked_add(usize::try_from(size).ok()?)?;
                let sample = data.get(at..end)?;
                at = end;
                let own = first_flags.filter(|_| i == 0).unwrap_or(own);
                let decode = i64::try_from(time).ok()?.saturating_add(track.delay);
                track.unit(
                    sample,
                    decode,
                    decode.saturating_add(shift),
                    own & 0x0001_0000 == 0,
                    out,
                )?;
                time = time.checked_add(u64::from(duration))?;
            }
        }
        Some(())
    }
}

impl Track {
    fn ticks(&self, time: i64) -> i64 {
        let t = i128::from(time) * 90_000 / i128::from(self.timescale);
        i64::try_from(t).unwrap_or(0)
    }

    fn unit(&self, sample: &[u8], dts: i64, pts: i64, key: bool, out: &mut Units) -> Option<()> {
        let (pts, dts) = (self.ticks(pts), self.ticks(dts));
        match &self.kind {
            Kind::Video {
                format,
                length_size,
                parameter_sets,
            } => {
                let mut data = Vec::with_capacity(sample.len() + parameter_sets.len() + 16);
                data.extend_from_slice(format.delimiter());
                if key {
                    data.extend_from_slice(parameter_sets);
                }
                let mut r = Reader(sample);
                while !r.0.is_empty() {
                    let length = r
                        .take(*length_size)?
                        .iter()
                        .fold(0usize, |n, b| n << 8 | usize::from(*b));
                    let nal = r.take(length)?;
                    if !nal.is_empty() && !format.is_delimiter(nal) {
                        data.extend_from_slice(&[0, 0, 0, 1]);
                        data.extend_from_slice(nal);
                    }
                }
                out.video.push(Unit {
                    pts,
                    dts,
                    key,
                    data,
                });
            }
            Kind::Audio { adts, .. } => {
                let mut data = Vec::with_capacity(sample.len() + 7);
                if let Some(header) = adts {
                    data.extend_from_slice(&adts_header(*header, sample.len())?);
                }
                data.extend_from_slice(sample);
                out.audio.push(Unit {
                    pts,
                    dts,
                    key: true,
                    data,
                });
            }
        }
        Some(())
    }
}

/// Puts a frame's length into an ADTS header.
pub(crate) fn adts_header(mut h: [u8; 7], frame: usize) -> Option<[u8; 7]> {
    let n = u16::try_from(frame + 7).ok().filter(|n| *n < 1 << 13)?;
    let [high, low] = (n << 3).to_be_bytes();
    h[3] |= high >> 6 & 0x03;
    h[4] = u8::try_from(n >> 3 & 0xff).ok()?;
    h[5] = low << 2 & 0xe0 | 0x1f;
    Some(h)
}

fn trex(body: &[u8], id: u32) -> Option<Defaults> {
    let mut r = Reader(body);
    r.skip(4)?;
    if r.u32()? != id {
        return None;
    }
    r.skip(4)?;
    Some(Defaults {
        duration: r.u32()?,
        size: r.u32()?,
        flags: r.u32()?,
    })
}

/// `None` for a track that is neither video nor audio.
fn track(trak: &[u8], movie_scale: Option<u32>) -> Result<Option<Track>> {
    let handler = path(trak, &[b"mdia", b"hdlr"]).and_then(|h| h.get(8..12));
    if !matches!(handler, Some(b"vide" | b"soun")) {
        return Ok(None);
    }
    let id = child(trak, b"tkhd")
        .and_then(|b| {
            let mut r = Reader(b);
            let v1 = r.u32()? >> 24 == 1;
            r.skip(if v1 { 16 } else { 8 })?;
            r.u32()
        })
        .ok_or_else(broken)?;
    let timescale = path(trak, &[b"mdia", b"mdhd"])
        .and_then(timescale)
        .ok_or_else(broken)?;
    let stsd = path(trak, &[b"mdia", b"minf", b"stbl", b"stsd"]).ok_or_else(broken)?;
    let entry = stsd
        .get(8..)
        .and_then(|e| boxes(e).next())
        .ok_or_else(broken)?;
    Ok(Some(Track {
        id,
        timescale,
        delay: path(trak, &[b"edts", b"elst"])
            .and_then(|e| delay(e, movie_scale?, timescale))
            .unwrap_or(0),
        kind: kind(&entry)?,
        defaults: Defaults::default(),
    }))
}

/// The time scale in an `mvhd` or `mdhd` box.
fn timescale(body: &[u8]) -> Option<u32> {
    let mut r = Reader(body);
    let v1 = r.u32()? >> 24 == 1;
    r.skip(if v1 { 16 } else { 8 })?;
    r.u32().filter(|t| *t > 0)
}

/// What an edit list adds to a track's times: empty edits delay it, and the media time of the one
/// real edit is where it begins. Lists that really edit something are ignored.
fn delay(elst: &[u8], movie_scale: u32, scale: u32) -> Option<i64> {
    let mut r = Reader(elst);
    let v1 = r.u32()? >> 24 == 1;
    let entries = r.u32()?;
    let mut empty = 0i64;
    for i in 0..entries {
        let (length, start) = if v1 {
            (r.u64()?, r.u64()?.cast_signed())
        } else {
            (u64::from(r.u32()?), i64::from(r.u32()?.cast_signed()))
        };
        r.skip(4)?;
        if start < 0 {
            empty = empty.checked_add(i64::try_from(length).ok()?)?;
        } else {
            let wait = i128::from(empty) * i128::from(scale) / i128::from(movie_scale);
            return (i + 1 == entries).then_some(i64::try_from(wait).ok()? - start);
        }
    }
    None
}

fn kind(entry: &Mp4Box<'_>) -> Result<Kind> {
    const VIDEO_FIELDS: usize = 78;
    match &entry.kind {
        b"avc1" | b"avc3" => entry
            .body
            .get(VIDEO_FIELDS..)
            .and_then(|b| child(b, b"avcC"))
            .and_then(avc)
            .ok_or_else(broken),
        b"hvc1" | b"hev1" => entry
            .body
            .get(VIDEO_FIELDS..)
            .and_then(|b| child(b, b"hvcC"))
            .and_then(hevc)
            .ok_or_else(broken),
        b"mp4a" => audio_children(entry.body)
            .and_then(|b| child(b, b"esds"))
            .and_then(esds)
            .ok_or_else(|| unsupported("this stream's sound format can't be sent to the TV")),
        b"ac-3" => Ok(Kind::Audio {
            format: AudioFormat::Ac3,
            adts: None,
        }),
        b"ec-3" => Ok(Kind::Audio {
            format: AudioFormat::Eac3,
            adts: None,
        }),
        b"encv" | b"enca" => Err(unsupported(
            "this stream is DRM-protected (encrypted), so it can't be cast",
        )),
        other => Err(unsupported(format!(
            "this stream uses the format '{}', which can't be sent to the TV",
            String::from_utf8_lossy(other).escape_default()
        ))),
    }
}

/// The boxes inside an audio sample entry; QuickTime versions 1 and 2 have more fields first.
fn audio_children(body: &[u8]) -> Option<&[u8]> {
    let mut r = Reader(body);
    r.skip(8)?;
    let version = r.u16()?;
    r.skip(18)?;
    match version {
        1 => r.skip(16)?,
        2 => r.skip(36)?,
        _ => {}
    }
    Some(r.0)
}

fn push_nal(out: &mut Vec<u8>, nal: &[u8]) {
    out.extend_from_slice(&[0, 0, 0, 1]);
    out.extend_from_slice(nal);
}

fn avc(body: &[u8]) -> Option<Kind> {
    let mut r = Reader(body);
    r.skip(4)?;
    let length_size = usize::from(r.u8()? & 0x03) + 1;
    let mut parameter_sets = Vec::new();
    let sps = r.u8()? & 0x1f;
    for _ in 0..sps {
        let n = r.u16()?;
        push_nal(&mut parameter_sets, r.take(usize::from(n))?);
    }
    let pps = r.u8()?;
    for _ in 0..pps {
        let n = r.u16()?;
        push_nal(&mut parameter_sets, r.take(usize::from(n))?);
    }
    Some(Kind::Video {
        format: VideoFormat::H264,
        length_size,
        parameter_sets,
    })
}

fn hevc(body: &[u8]) -> Option<Kind> {
    let mut r = Reader(body);
    r.skip(21)?;
    let length_size = usize::from(r.u8()? & 0x03) + 1;
    let mut parameter_sets = Vec::new();
    let arrays = r.u8()?;
    for _ in 0..arrays {
        r.skip(1)?;
        let nals = r.u16()?;
        for _ in 0..nals {
            let n = r.u16()?;
            push_nal(&mut parameter_sets, r.take(usize::from(n))?);
        }
    }
    Some(Kind::Video {
        format: VideoFormat::Hevc,
        length_size,
        parameter_sets,
    })
}

/// One descriptor of an `esds` box: its tag and payload; `r` moves behind it.
fn descriptor<'a>(r: &mut Reader<'a>) -> Option<(u8, &'a [u8])> {
    let tag = r.u8()?;
    let mut n = 0usize;
    for _ in 0..4 {
        let b = r.u8()?;
        n = n << 7 | usize::from(b & 0x7f);
        if b & 0x80 == 0 {
            break;
        }
    }
    Some((tag, r.take(n.min(r.0.len()))?))
}

fn esds(body: &[u8]) -> Option<Kind> {
    let mut r = Reader(body.get(4..)?);
    let (3, es) = descriptor(&mut r)? else {
        return None;
    };
    let mut r = Reader(es);
    r.skip(2)?;
    let flags = r.u8()?;
    if flags & 0x80 != 0 {
        r.skip(2)?;
    }
    if flags & 0x40 != 0 {
        let n = r.u8()?;
        r.skip(usize::from(n))?;
    }
    if flags & 0x20 != 0 {
        r.skip(2)?;
    }
    let (4, config) = descriptor(&mut r)? else {
        return None;
    };
    let mut r = Reader(config);
    let object_type = r.u8()?;
    r.skip(12)?;
    match object_type {
        0x40 | 0x66..=0x68 => {
            let (5, asc) = descriptor(&mut r)? else {
                return None;
            };
            Some(Kind::Audio {
                format: AudioFormat::Aac,
                adts: Some(adts(asc)?),
            })
        }
        0x69 | 0x6b => Some(Kind::Audio {
            format: AudioFormat::Mp3,
            adts: None,
        }),
        0xa5 => Some(Kind::Audio {
            format: AudioFormat::Ac3,
            adts: None,
        }),
        0xa6 => Some(Kind::Audio {
            format: AudioFormat::Eac3,
            adts: None,
        }),
        _ => None,
    }
}

/// The ADTS header for frames described by an `AudioSpecificConfig`. HE-AAC is sent as the plain
/// AAC it is built on; decoders find the extension in the frames themselves.
pub(crate) fn adts(asc: &[u8]) -> Option<[u8; 7]> {
    let bits = asc
        .iter()
        .chain(std::iter::repeat(&0))
        .take(8)
        .fold(0u64, |n, b| n << 8 | u64::from(*b));
    let read =
        |from: u32, len: u32| u8::try_from(bits >> (64 - from - len) & ((1 << len) - 1)).ok();
    let mut object = read(0, 5)?;
    let rate = read(5, 4)?;
    let channels = read(9, 4)?;
    if matches!(object, 5 | 29) {
        object = 2;
    }
    // ADTS knows object types 1 to 4, and neither free sampling rates nor custom channel layouts.
    if !(1..=4).contains(&object) || rate > 12 || !(1..=7).contains(&channels) {
        return None;
    }
    Some([
        0xff,
        0xf1,
        (object - 1) << 6 | rate << 2 | channels >> 2,
        (channels & 0x03) << 6,
        0,
        0x1f,
        0xfc,
    ])
}

#[cfg(test)]
pub(crate) mod fixtures {
    pub fn mp4_box(kind: &[u8; 4], parts: &[&[u8]]) -> Vec<u8> {
        let body = parts.concat();
        let mut b = u32::try_from(body.len() + 8)
            .unwrap()
            .to_be_bytes()
            .to_vec();
        b.extend_from_slice(kind);
        b.extend(body);
        b
    }

    fn be(v: u32) -> [u8; 4] {
        v.to_be_bytes()
    }

    fn trak(id: u32, timescale: u32, handler: &[u8; 4], entry: &[u8]) -> Vec<u8> {
        let tkhd = mp4_box(b"tkhd", &[&[0; 12], &be(id), &[0; 60]]);
        let mdhd = mp4_box(b"mdhd", &[&[0; 12], &be(timescale), &[0; 8]]);
        let hdlr = mp4_box(b"hdlr", &[&[0; 8], handler, &[0; 13]]);
        let stsd = mp4_box(b"stsd", &[&be(0), &be(1), entry]);
        let stbl = mp4_box(b"stbl", &[&stsd]);
        let minf = mp4_box(b"minf", &[&stbl]);
        let mdia = mp4_box(b"mdia", &[&mdhd, &hdlr, &minf]);
        mp4_box(b"trak", &[&tkhd, &mdia])
    }

    fn trex(id: u32) -> Vec<u8> {
        mp4_box(b"trex", &[&be(0), &be(id), &be(1), &be(0), &be(0), &be(0)])
    }

    /// Track 1, H.264 in 1/1000 s.
    pub fn video_init(protected: bool) -> Vec<u8> {
        let avcc = mp4_box(
            b"avcC",
            &[&[
                1, 0x64, 0, 0x1f, 0xff, 0xe1, 0, 3, 0x67, 1, 2, 1, 0, 2, 0x68, 9,
            ]],
        );
        let entry = mp4_box(
            if protected { b"encv" } else { b"avc1" },
            &[&[0; 78], &avcc],
        );
        let trak = trak(1, 1000, b"vide", &entry);
        let mvex = mp4_box(b"mvex", &[&trex(1)]);
        let moov = mp4_box(b"moov", &[&trak, &mvex]);
        [mp4_box(b"ftyp", &[b"iso6"]), moov].concat()
    }

    /// Track 2, AAC-LC, 48 kHz stereo.
    pub fn audio_init() -> Vec<u8> {
        let esds = mp4_box(
            b"esds",
            &[
                &be(0),
                &[3, 25, 0, 2, 0],
                &[4, 17, 0x40, 0x15],
                &[0; 11],
                &[5, 2, 0x11, 0x90],
                &[6, 1, 2],
            ],
        );
        let entry = mp4_box(b"mp4a", &[&[0; 28], &esds]);
        let trak = trak(2, 48_000, b"soun", &entry);
        let mvex = mp4_box(b"mvex", &[&trex(2)]);
        mp4_box(b"moov", &[&trak, &mvex])
    }

    /// A fragment of `track` that begins at `time`; samples of equal `duration`, each with its
    /// bytes and whether it is a key frame.
    pub fn fragment(track: u32, time: u64, duration: u32, samples: &[(Vec<u8>, bool)]) -> Vec<u8> {
        let build = |offset: u32| {
            let tfhd = mp4_box(b"tfhd", &[&be(0x02_0008), &be(track), &be(duration)]);
            let tfdt = mp4_box(b"tfdt", &[&be(1 << 24), &time.to_be_bytes()]);
            let mut run = [
                be(0x0601),
                be(u32::try_from(samples.len()).unwrap()),
                be(offset),
            ]
            .concat();
            for (data, key) in samples {
                run.extend(be(u32::try_from(data.len()).unwrap()));
                run.extend(be(if *key { 0x0200_0000 } else { 0x0101_0000 }));
            }
            let trun = mp4_box(b"trun", &[&run]);
            let traf = mp4_box(b"traf", &[&tfhd, &tfdt, &trun]);
            mp4_box(b"moof", &[&mp4_box(b"mfhd", &[&[0; 8]]), &traf])
        };
        let moof = build(0);
        let moof = build(u32::try_from(moof.len()).unwrap() + 8);
        let data: Vec<u8> = samples.iter().flat_map(|s| s.0.clone()).collect();
        [moof, mp4_box(b"mdat", &[&data])].concat()
    }

    /// One picture as an MP4 sample; its number is the last byte.
    pub fn picture(number: u8, key: bool) -> (Vec<u8>, bool) {
        let nal = if key { 0x65 } else { 0x41 };
        (vec![0, 0, 0, 3, nal, 0x88, number], key)
    }
}

#[cfg(test)]
mod tests {
    use super::fixtures::*;
    use super::*;

    #[test]
    fn reads_video_with_parameter_sets_in_front_of_key_frames() {
        let init = Init::parse(&video_init(false)).unwrap();
        assert_eq!(init.video(), Some(VideoFormat::H264));
        assert_eq!(init.audio(), None);
        let seg = fragment(1, 2000, 40, &[picture(7, true), picture(8, false)]);
        let u = init.units(&seg, 0).unwrap();
        assert_eq!(u.video.len(), 2);
        assert!(u.video[0].key && !u.video[1].key);
        assert_eq!(u.video[0].pts, 180_000);
        assert_eq!(u.video[1].dts, 180_000 + 3600);
        let start = [0, 0, 0, 1];
        let expected = [
            &start[..],
            &[9, 0xf0],
            &start,
            &[0x67, 1, 2],
            &start,
            &[0x68, 9],
            &start,
            &[0x65, 0x88, 7],
        ]
        .concat();
        assert_eq!(u.video[0].data, expected);
        assert_eq!(
            u.video[1].data,
            [&start[..], &[9, 0xf0], &start, &[0x41, 0x88, 8]].concat()
        );
    }

    #[test]
    fn reads_aac_with_adts_headers() {
        let init = Init::parse(&audio_init()).unwrap();
        assert_eq!(init.audio(), Some(AudioFormat::Aac));
        let seg = fragment(
            2,
            48_000,
            1024,
            &[(vec![0xaa; 300], true), (vec![0xbb; 2], true)],
        );
        let u = init.units(&seg, 0).unwrap();
        assert_eq!(u.audio.len(), 2);
        assert_eq!(u.audio[0].pts, 90_000);
        assert_eq!(u.audio[1].pts, 90_000 + 1920);
        let h = &u.audio[0].data[..7];
        // Sync word, MPEG-4 without CRC, LC, 48 kHz (3), 2 channels, length 307.
        assert_eq!(h, [0xff, 0xf1, 0x4c, 0x80, 0x26, 0x7f, 0xfc]);
        assert_eq!(u.audio[0].data.len(), 307);
    }

    #[test]
    fn protected_and_unknown_formats_are_named() {
        let e = Init::parse(&video_init(true)).unwrap_err().to_string();
        assert!(e.contains("DRM"), "{e}");
        assert!(Init::parse(b"not a box at all").is_err());
        let init = Init::parse(&video_init(false)).unwrap();
        assert!(init.units(&mp4_box(b"mdat", &[&[0; 9]]), 0).is_err());
    }

    #[test]
    fn cut_off_or_changed_data_never_panics() {
        let init_bytes = video_init(false);
        let init = Init::parse(&init_bytes).unwrap();
        let seg = fragment(1, 0, 40, &[picture(1, true), picture(2, false)]);
        for n in 0..init_bytes.len() {
            let _ = Init::parse(&init_bytes[..n]);
            let mut b = init_bytes.clone();
            b[n] ^= 0xff;
            let _ = Init::parse(&b);
        }
        for n in 0..seg.len() {
            let _ = init.units(&seg[..n], 0);
            for v in [0, 0xff] {
                let mut b = seg.clone();
                b[n] = v;
                let _ = init.units(&b, 0);
            }
        }
    }

    /// The NAL units of a picture. The zeros between them may differ, and ffmpeg puts the
    /// parameter sets behind the additional information and not in front of it.
    fn nals(data: &[u8]) -> Vec<Vec<u8>> {
        let mut out = vec![Vec::new()];
        for b in data {
            let last = out.last_mut().unwrap();
            last.push(*b);
            if last.ends_with(&[0, 0, 1]) {
                last.truncate(last.len() - 3);
                while last.last() == Some(&0) {
                    last.pop();
                }
                out.push(Vec::new());
            }
        }
        out.sort();
        out
    }

    /// The same second of video in fMP4 and in a transport stream, both written by `ffmpeg`:
    /// H.264 with B frames, and AAC. Whatever is read from the two must agree.
    #[test]
    fn agrees_with_ffmpeg() {
        let init = Init::parse(include_bytes!("../tests/fixtures/av_init.mp4")).unwrap();
        let mine = init
            .units(include_bytes!("../tests/fixtures/av0.m4s"), 0)
            .unwrap();
        let theirs = crate::mux::demux(include_bytes!("../tests/fixtures/av0.ts"));
        assert_eq!(mine.video_format, theirs.video_format);
        assert_eq!(mine.audio_format, theirs.audio_format);
        // ffmpeg's transport streams begin later by a fixed time.
        let later = theirs.video[0].pts - mine.video[0].pts;
        assert_eq!(mine.video.len(), 25);
        assert_eq!(theirs.video.len(), 25);
        for (m, t) in mine.video.iter().zip(&theirs.video) {
            assert_eq!((m.pts + later, m.dts + later, m.key), (t.pts, t.dts, t.key));
            assert!(nals(&m.data) == nals(&t.data), "the picture at {}", m.pts);
        }
        // ffmpeg puts several frames of sound into one packet.
        let sound = |u: &Units| {
            u.audio
                .iter()
                .flat_map(|a| a.data.clone())
                .collect::<Vec<_>>()
        };
        let (m, t) = (sound(&mine), sound(&theirs));
        let n = m.len().min(t.len());
        assert!(n > 2000 && m[..n] == t[..n]);
        let apart = theirs.audio[0].pts - later - mine.audio[0].pts;
        assert!(apart.abs() <= 90, "sound is {apart} ticks off");
    }
}
