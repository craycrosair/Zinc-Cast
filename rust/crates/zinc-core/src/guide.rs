//! XMLTV programme guides ("what is on now and next") for live channels.
//!
//! Guides are **untrusted** and often huge (hundreds of MB unpacked) while a playlist needs a few
//! hours of some of the channels. So the file is read as a stream, unpacked on the way if it is
//! gzip, and only programmes of wanted channels inside the wanted time are kept. Every text and
//! count is bounded; a damaged end keeps what was read before it.

use quick_xml::events::{BytesStart, Event};
use quick_xml::Reader;
use std::cell::Cell;
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read};
use std::rc::Rc;

use crate::dlna::xmltext::TextBuf;
use crate::error::{CoreError, Result};

/// Largest guide read, unpacked.
pub const MAX_UNPACKED: u64 = 1024 * 1024 * 1024;
/// Most programmes kept from one guide.
pub const MAX_PROGRAMMES: usize = 60_000;
const MAX_TITLE: usize = 200;
const MAX_DESCRIPTION: usize = 400;
/// Longest single piece of XML (a tag, a text, a comment) the reader may collect in memory.
const MAX_PIECE: usize = 4 * 1024 * 1024;

/// A channel of the playlist, as the guide may know it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WantedChannel {
    pub tvg_id: Option<String>,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Programme {
    /// Milliseconds since 1970, UTC.
    pub start_ms: i64,
    pub end_ms: i64,
    pub title: String,
    pub description: Option<String>,
}

/// The programmes of one guide channel, in time order without overlaps.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChannelGuide {
    /// Which of the wanted channels these are for (positions in the list given).
    pub channels: Vec<u32>,
    pub programmes: Vec<Programme>,
}

/// Reads a guide, keeping programmes that overlap `from_ms..to_ms`.
///
/// # Errors
/// [`CoreError::InvalidPlaylist`] if this isn't an XMLTV file.
pub fn read_guide(
    input: impl Read,
    wanted: &[WantedChannel],
    from_ms: i64,
    to_ms: i64,
) -> Result<Vec<ChannelGuide>> {
    let mut input = BufReader::new(input);
    let gzip = input
        .fill_buf()
        .map_err(|_| invalid("the download was cut off"))?
        .starts_with(&[0x1F, 0x8B]);
    let plain: Box<dyn Read> = if gzip {
        Box::new(flate2::bufread::MultiGzDecoder::new(input))
    } else {
        Box::new(input)
    };
    let piece = Rc::new(Cell::new(0));
    let bounded = PieceLimit {
        input: plain.take(MAX_UNPACKED),
        piece: piece.clone(),
    };
    parse(
        BufReader::with_capacity(64 * 1024, bounded),
        &piece,
        &Wanted::new(wanted),
        from_ms,
        to_ms,
    )
}

/// Ends the input when one piece of XML grows past [`MAX_PIECE`]: the XML reader collects a whole
/// piece before it returns it, so a file without tags would fill the memory.
struct PieceLimit<R> {
    input: R,
    /// Bytes read since the last finished piece; the parser sets it back.
    piece: Rc<Cell<usize>>,
}

impl<R: Read> Read for PieceLimit<R> {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.piece.get() > MAX_PIECE {
            return Err(std::io::ErrorKind::InvalidData.into());
        }
        let n = self.input.read(buf)?;
        self.piece.set(self.piece.get() + n);
        Ok(n)
    }
}

/// The wanted channels by guide id and by name.
struct Wanted {
    ids: HashMap<String, Vec<u32>>,
    names: HashMap<String, Vec<u32>>,
}

impl Wanted {
    fn new(channels: &[WantedChannel]) -> Self {
        let mut ids: HashMap<String, Vec<u32>> = HashMap::new();
        let mut names: HashMap<String, Vec<u32>> = HashMap::new();
        for (i, c) in channels.iter().enumerate() {
            let Ok(i) = u32::try_from(i) else { break };
            match c.tvg_id.as_deref().map(id_key).filter(|k| !k.is_empty()) {
                Some(id) => {
                    // "News.in@SD" is the guide's "News.in" when it has no entry of its own.
                    if let Some((base, _)) = id.split_once('@') {
                        ids.entry(base.to_string()).or_default().push(i);
                    }
                    ids.entry(id).or_default().push(i);
                }
                None => {
                    let name = name_key(&c.name);
                    if !name.is_empty() {
                        names.entry(name).or_default().push(i);
                    }
                }
            }
        }
        Self { ids, names }
    }
}

fn id_key(id: &str) -> String {
    id.trim().to_lowercase()
}

/// A name without its quality and remarks: "24 News (576p) [Not 24/7]" is "24 news".
fn name_key(name: &str) -> String {
    let mut out = String::new();
    let mut depth = 0u32;
    for c in name.chars() {
        match c {
            '(' | '[' => depth += 1,
            ')' | ']' => depth = depth.saturating_sub(1),
            _ if depth > 0 => {}
            c if c.is_alphanumeric() => out.extend(c.to_lowercase()),
            _ => {
                if !out.is_empty() && !out.ends_with(' ') {
                    out.push(' ');
                }
            }
        }
    }
    out.trim_end().to_string()
}

#[derive(Clone, Copy, PartialEq)]
enum Field {
    None,
    Title,
    Description,
    DisplayName,
}

fn parse(
    input: impl BufRead,
    piece: &Cell<usize>,
    wanted: &Wanted,
    from_ms: i64,
    to_ms: i64,
) -> Result<Vec<ChannelGuide>> {
    let mut reader = Reader::from_reader(input);
    reader.config_mut().check_end_names = false;
    let mut buf = Vec::new();
    let mut root = false;
    // Guide ids found through a channel's display name.
    let mut by_name: HashMap<String, Vec<u32>> = HashMap::new();
    let mut found: HashMap<String, Vec<Programme>> = HashMap::new();
    let mut kept = 0usize;

    let mut channel: Option<String> = None;
    let mut programme: Option<(String, Programme)> = None;
    let mut field = Field::None;
    let mut text = TextBuf::default();
    loop {
        buf.clear();
        let event = match reader.read_event_into(&mut buf) {
            Ok(Event::Eof) => break,
            Ok(e) => e,
            // Keep what came before the damage.
            Err(_) if root => break,
            Err(_) => return Err(invalid("it isn't a TV guide (XMLTV) file")),
        };
        piece.set(0);
        match event {
            Event::Start(e) => {
                field = Field::None;
                match e.local_name().as_ref() {
                    b"tv" => root = true,
                    _ if !root => return Err(invalid("it isn't a TV guide (XMLTV) file")),
                    b"channel" => channel = attribute(&e, b"id").map(|id| id_key(&id)),
                    b"programme" => {
                        programme = start_programme(&e, wanted, &by_name, from_ms, to_ms);
                    }
                    b"title" if programme.as_ref().is_some_and(|p| p.1.title.is_empty()) => {
                        field = Field::Title;
                    }
                    b"desc"
                        if programme
                            .as_ref()
                            .is_some_and(|p| p.1.description.is_none()) =>
                    {
                        field = Field::Description;
                    }
                    b"display-name" if channel.is_some() => field = Field::DisplayName,
                    _ => {}
                }
                text = TextBuf::default();
            }
            Event::Text(t) if field != Field::None => {
                let _ = text.push_text(&t);
            }
            Event::CData(t) if field != Field::None => {
                let _ = text.push_cdata(&t);
            }
            Event::GeneralRef(r) if field != Field::None => {
                let _ = text.push_ref(&r);
            }
            Event::End(e) => {
                let value = std::mem::take(&mut text).take();
                match (field, value) {
                    (Field::Title, Some(v)) => {
                        if let Some((_, p)) = programme.as_mut() {
                            p.title = clean(&v, MAX_TITLE);
                        }
                    }
                    (Field::Description, Some(v)) => {
                        if let Some((_, p)) = programme.as_mut() {
                            p.description = Some(clean(&v, MAX_DESCRIPTION));
                        }
                    }
                    (Field::DisplayName, Some(v)) => {
                        if let (Some(id), Some(list)) =
                            (channel.as_ref(), wanted.names.get(&name_key(&v)))
                        {
                            let slot = by_name.entry(id.clone()).or_default();
                            for i in list {
                                if !slot.contains(i) {
                                    slot.push(*i);
                                }
                            }
                        }
                    }
                    _ => {}
                }
                field = Field::None;
                match e.local_name().as_ref() {
                    b"channel" => channel = None,
                    b"programme" => {
                        if let Some((id, p)) = programme.take().filter(|p| !p.1.title.is_empty()) {
                            found.entry(id).or_default().push(p);
                            kept += 1;
                            if kept >= MAX_PROGRAMMES {
                                break;
                            }
                        }
                    }
                    _ => {}
                }
            }
            _ => {}
        }
    }
    if !root {
        return Err(invalid("it isn't a TV guide (XMLTV) file"));
    }
    Ok(assemble(found, wanted, &by_name))
}

fn start_programme(
    e: &BytesStart<'_>,
    wanted: &Wanted,
    by_name: &HashMap<String, Vec<u32>>,
    from_ms: i64,
    to_ms: i64,
) -> Option<(String, Programme)> {
    let id = id_key(&attribute(e, b"channel")?);
    if !wanted.ids.contains_key(&id) && !by_name.contains_key(&id) {
        return None;
    }
    let start_ms = time_ms(&attribute(e, b"start")?)?;
    // Without an end the next programme's start is used later.
    let end_ms = attribute(e, b"stop")
        .and_then(|v| time_ms(&v))
        .unwrap_or(i64::MAX);
    if end_ms <= start_ms || start_ms >= to_ms || end_ms <= from_ms {
        return None;
    }
    let programme = Programme {
        start_ms,
        end_ms,
        title: String::new(),
        description: None,
    };
    Some((id, programme))
}

/// Orders the programmes, closes open ends and removes overlaps.
fn assemble(
    found: HashMap<String, Vec<Programme>>,
    wanted: &Wanted,
    by_name: &HashMap<String, Vec<u32>>,
) -> Vec<ChannelGuide> {
    let mut out: Vec<ChannelGuide> = found
        .into_iter()
        .map(|(id, mut programmes)| {
            programmes.sort_by_key(|p| p.start_ms);
            programmes.dedup_by_key(|p| p.start_ms);
            for i in 0..programmes.len() {
                let next = programmes.get(i + 1).map(|p| p.start_ms);
                let p = &mut programmes[i];
                p.end_ms = match next {
                    Some(n) => p.end_ms.min(n),
                    // An open end of the last one: two hours is a guess no longer than most films.
                    None if p.end_ms == i64::MAX => p.start_ms + 2 * 3_600_000,
                    None => p.end_ms,
                };
            }
            let mut channels: Vec<u32> = [wanted.ids.get(&id), by_name.get(&id)]
                .into_iter()
                .flatten()
                .flatten()
                .copied()
                .collect();
            channels.sort_unstable();
            channels.dedup();
            ChannelGuide {
                channels,
                programmes,
            }
        })
        .collect();
    out.sort_by(|a, b| a.channels.cmp(&b.channels));
    out
}

fn attribute(e: &BytesStart<'_>, name: &[u8]) -> Option<String> {
    let value = e.try_get_attribute(name).ok()??;
    let raw = std::str::from_utf8(&value.value).ok()?;
    let text = quick_xml::escape::unescape(raw).ok()?;
    (!text.trim().is_empty() && text.len() <= 500).then(|| text.trim().to_string())
}

/// One line of at most `max` characters.
fn clean(text: &str, max: usize) -> String {
    let mut out = String::new();
    for word in text.split(|c: char| c.is_whitespace() || c.is_control()) {
        if word.is_empty() {
            continue;
        }
        if !out.is_empty() {
            out.push(' ');
        }
        out.push_str(word);
    }
    match out.char_indices().nth(max) {
        Some((at, _)) => format!("{}…", out[..at].trim_end()),
        None => out,
    }
}

/// XMLTV time, `YYYYMMDDhhmmss +hhmm`, in ms since 1970. Missing seconds, minutes or zone are 0.
fn time_ms(text: &str) -> Option<i64> {
    let (digits, zone) = match text.find(|c: char| !c.is_ascii_digit()) {
        Some(at) => (&text[..at], text[at..].trim()),
        None => (text, ""),
    };
    if !matches!(digits.len(), 8 | 10 | 12 | 14) {
        return None;
    }
    let part = |a: usize, b: usize| -> Option<i64> {
        digits.get(a..b).map_or(Some(0), |d| d.parse().ok())
    };
    let (year, month, day) = (part(0, 4)?, part(4, 6)?, part(6, 8)?);
    let (hour, minute, second) = (part(8, 10)?, part(10, 12)?, part(12, 14)?);
    if !(1970..=2200).contains(&year)
        || !(1..=12).contains(&month)
        || !(1..=31).contains(&day)
        || hour > 24
        || minute > 59
        || second > 60
    {
        return None;
    }
    let offset = match zone.as_bytes() {
        [sign @ (b'+' | b'-'), rest @ ..] if rest.len() >= 4 => {
            let z = std::str::from_utf8(rest).ok()?.replace(':', "");
            let hm: i64 = z.get(..4)?.parse().ok()?;
            let minutes = hm / 100 * 60 + hm % 100;
            if *sign == b'-' {
                -minutes
            } else {
                minutes
            }
        }
        _ => 0,
    };
    // Days since 1970 of a Gregorian date.
    let y = if month <= 2 { year - 1 } else { year };
    let era = y / 400;
    let yoe = y - era * 400;
    let doy = (153 * (month + if month > 2 { -3 } else { 9 }) + 2) / 5 + day - 1;
    let days = era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468;
    Some((days * 86_400 + hour * 3_600 + minute * 60 + second - offset * 60) * 1_000)
}

fn invalid(detail: &str) -> CoreError {
    CoreError::InvalidPlaylist {
        detail: detail.to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    const HOUR: i64 = 3_600_000;
    /// 2026-12-23 06:00 UTC.
    const SIX: i64 = 1_798_005_600_000;

    fn want(id: Option<&str>, name: &str) -> WantedChannel {
        WantedChannel {
            tvg_id: id.map(str::to_string),
            name: name.to_string(),
        }
    }

    const GUIDE: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv generator-info-name="x">
<channel id="News.in"><display-name>News</display-name></channel>
<channel id="77"><display-name lang="en">Kids &amp; Co HD</display-name><icon src="x"/></channel>
<programme start="20261223053000 +0530" stop="20261223113000 +0530" channel="News.in"><title>Too early</title></programme>
<programme start="20261223113000 +0530" stop="20261223123000 +0530" channel="News.in"><title lang="en">Morning &lt;live&gt; &#38; more</title><desc>Long
  text</desc><category>News</category></programme>
<programme start="20261223070000" channel="News.in"><title>Open end</title></programme>
<programme start="202612230600 +0000" stop="202612230700 +0000" channel="77"><title><![CDATA[Cartoons]]></title></programme>
<programme start="20261223060000 +0000" stop="20261223070000 +0000" channel="other"><title>Not wanted</title></programme>
<programme start="bad" stop="20261223070000 +0000" channel="77"><title>Bad time</title></programme>
</tv>"#;

    fn channels() -> Vec<WantedChannel> {
        vec![
            want(Some("news.in@SD"), "News (576p)"),
            want(None, "Kids & Co HD (1080p) [Not 24/7]"),
            want(Some("missing"), "Missing"),
        ]
    }

    #[test]
    fn keeps_wanted_channels_in_the_wanted_time() {
        let g = read_guide(GUIDE.as_bytes(), &channels(), SIX, SIX + 12 * HOUR).unwrap();
        assert_eq!(g.len(), 2);
        assert_eq!(g[0].channels, [0]);
        let p = &g[0].programmes;
        assert_eq!(p.len(), 2, "{p:?}");
        assert_eq!(p[0].title, "Morning <live> & more");
        assert_eq!(p[0].description.as_deref(), Some("Long text"));
        assert_eq!((p[0].start_ms, p[0].end_ms), (SIX, SIX + HOUR));
        assert_eq!((p[1].start_ms, p[1].end_ms), (SIX + HOUR, SIX + 3 * HOUR));
        assert_eq!(g[1].channels, [1]);
        assert_eq!(g[1].programmes[0].title, "Cartoons");
    }

    #[test]
    fn reads_gzip_and_keeps_what_came_before_a_cut() {
        let mut z = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        z.write_all(GUIDE.as_bytes()).unwrap();
        let z = z.finish().unwrap();
        let whole = read_guide(&z[..], &channels(), SIX, SIX + 12 * HOUR).unwrap();
        assert_eq!(whole.len(), 2);

        let cut = GUIDE.find("<programme start=\"202612230600").unwrap() + 40;
        let part = read_guide(&GUIDE.as_bytes()[..cut], &channels(), SIX, SIX + 12 * HOUR).unwrap();
        assert_eq!(part.len(), 1);
        assert!(read_guide(&z[..z.len() / 2], &channels(), SIX, SIX + HOUR).is_ok());
    }

    #[test]
    fn overlaps_are_cut_at_the_next_start() {
        let xml = r#"<tv><programme start="20261223060000" stop="20261223090000" channel="a"><title>A</title></programme><programme start="20261223070000" stop="20261223080000" channel="a"><title>B</title></programme></tv>"#;
        let g = read_guide(xml.as_bytes(), &[want(Some("a"), "")], SIX, SIX + 9 * HOUR).unwrap();
        assert_eq!(g[0].programmes[0].end_ms, SIX + HOUR);
    }

    #[test]
    fn other_files_are_refused_without_a_panic() {
        for bad in [
            &b"<html><body>login</body></html>"[..],
            b"#EXTM3U",
            b"",
            b"\x1f\x8b\x08 broken",
            b"<rss></rss>",
        ] {
            assert!(read_guide(bad, &channels(), 0, i64::MAX).is_err());
        }
        // A piece without an end is given up on, not collected.
        let endless = std::io::Cursor::new(b"<tv><!--").chain(std::io::repeat(b'<'));
        assert!(read_guide(endless, &channels(), 0, i64::MAX)
            .unwrap()
            .is_empty());
        // Damage anywhere never panics.
        let bytes = GUIDE.as_bytes();
        for i in (0..bytes.len()).step_by(7) {
            let mut b = bytes.to_vec();
            b[i] = b[i].wrapping_add(101);
            let _ = read_guide(&b[..], &channels(), SIX, SIX + HOUR);
        }
    }

    #[test]
    fn times_and_names() {
        assert_eq!(time_ms("20261223060000 +0000"), Some(SIX));
        assert_eq!(time_ms("20261223113000 +0530"), Some(SIX));
        assert_eq!(time_ms("20261223010000 -0500"), Some(SIX));
        assert_eq!(time_ms("20240229000000"), Some(1_709_164_800_000));
        assert_eq!(time_ms("19700101"), Some(0));
        for bad in ["", "2026", "20261323000000", "x", "20261223060000 +9"] {
            assert_ne!(time_ms(bad), Some(SIX + 1), "{bad}");
        }
        assert_eq!(time_ms("20261323000000"), None);
        assert_eq!(name_key("24 News (576p) [Not 24/7]"), "24 news");
        assert_eq!(clean("a  b\u{7}c", 3), "a b…");
    }
}
