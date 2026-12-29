//! Converts SubRip (SRT), SubStation Alpha (ASS/SSA) and WebVTT subtitles into clean WebVTT for
//! a Chromecast, or clean SRT for a DLNA TV ([`Subtitles`]), with the viewer's timing offset
//! already in the cue times.
//!
//! The input is untrusted (a file from anywhere), and the output is served to a device that may
//! render it as HTML-like markup. So the output is rebuilt from parsed cues, never copied:
//! * the only markup written is a balanced `<b>`, `<i>` or `<u>`; every other tag is removed and
//!   every remaining `&`, `<` and `>` is escaped;
//! * input size, cue count, cue length and output size are capped;
//! * a cue with an unreadable, empty or reversed time is dropped and counted, never guessed.
//!
//! **What is not preserved:** positions, colours, fonts, karaoke and animation (ASS), drawings,
//! voice and class spans, cue settings, regions and style blocks (WebVTT). Overlapping cues are
//! kept; the TV decides how to stack them.

use std::fmt::Write as _;

/// Largest accepted file.
pub const MAX_INPUT_BYTES: usize = 4 * 1024 * 1024;
/// Most cues in one file (a three-hour film has about 3,000).
pub const MAX_CUES: usize = 20_000;
/// Longest text of one cue, in characters; the rest of it is cut.
pub const MAX_CUE_CHARS: usize = 2_000;
/// Largest WebVTT document produced.
pub const MAX_OUTPUT_BYTES: usize = 8 * 1024 * 1024;
/// Times beyond this are errors in the file, not subtitles.
const MAX_TIME_MS: i64 = 100 * 3_600_000;
/// Longest tag looked for; a `<` without a `>` this close is text.
const MAX_TAG_CHARS: usize = 256;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SubtitleFormat {
    Srt,
    Ass,
    Vtt,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SubtitleError {
    /// Larger than [`MAX_INPUT_BYTES`].
    InputTooLarge,
    /// More than [`MAX_CUES`].
    TooManyCues,
    /// Would be larger than [`MAX_OUTPUT_BYTES`].
    OutputTooLarge,
    /// Nothing in the file could be read as a subtitle.
    NoCues,
}

impl std::fmt::Display for SubtitleError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::InputTooLarge => "the subtitle file is too large",
            Self::TooManyCues => "the subtitle file has too many entries",
            Self::OutputTooLarge => "the converted subtitles are too large",
            Self::NoCues => "no subtitles were found in the file",
        })
    }
}

impl std::error::Error for SubtitleError {}

/// A finished conversion.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WebVtt {
    pub text: String,
    /// Cues written.
    pub cues: usize,
    /// Cues left out: unreadable or reversed times, no text, or entirely before the start after
    /// the offset.
    pub dropped: usize,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Cue {
    start: i64,
    end: i64,
    /// Already sanitized WebVTT cue text.
    text: String,
}

#[derive(Default)]
struct Cues {
    kept: Vec<Cue>,
    dropped: usize,
}

impl Cues {
    fn add(&mut self, times: Option<(i64, i64)>, raw: &str) -> Result<(), SubtitleError> {
        if self.kept.len() + self.dropped >= MAX_CUES {
            return Err(SubtitleError::TooManyCues);
        }
        let text = sanitize(raw);
        match times {
            Some((start, end)) if end > start && !text.is_empty() => {
                self.kept.push(Cue { start, end, text });
            }
            _ => self.dropped += 1,
        }
        Ok(())
    }
}

/// Converts `input` (its format is recognised when `format` is `None`) and shifts every cue by
/// `offset_ms` (positive = later).
///
/// # Errors
/// See [`SubtitleError`]. A file with some bad cues still converts; [`WebVtt::dropped`] counts them.
pub fn to_webvtt(
    input: &[u8],
    format: Option<SubtitleFormat>,
    offset_ms: i64,
) -> Result<WebVtt, SubtitleError> {
    let mut cues = read(input, format)?;
    let mut out = String::from("WEBVTT\n");
    let mut written = 0;
    for c in &cues.kept {
        let (Some(start), Some(end)) =
            (c.start.checked_add(offset_ms), c.end.checked_add(offset_ms))
        else {
            cues.dropped += 1;
            continue;
        };
        if end <= 0 || start >= MAX_TIME_MS {
            cues.dropped += 1;
            continue;
        }
        out.push('\n');
        write_time(&mut out, start.max(0));
        out.push_str(" --> ");
        write_time(&mut out, end.min(MAX_TIME_MS));
        out.push('\n');
        out.push_str(&c.text);
        out.push('\n');
        if out.len() > MAX_OUTPUT_BYTES {
            return Err(SubtitleError::OutputTooLarge);
        }
        written += 1;
    }
    if cues.kept.is_empty() {
        return Err(SubtitleError::NoCues);
    }
    Ok(WebVtt {
        text: out,
        cues: written,
        dropped: cues.dropped,
    })
}

/// The cues of a file in the order of their start; equal starts keep the file's order.
fn read(input: &[u8], format: Option<SubtitleFormat>) -> Result<Cues, SubtitleError> {
    if input.len() > MAX_INPUT_BYTES {
        return Err(SubtitleError::InputTooLarge);
    }
    let text = decode(input).replace("\r\n", "\n").replace('\r', "\n");
    let mut cues = match format.unwrap_or_else(|| detect(&text)) {
        SubtitleFormat::Srt => parse_timed_blocks(&text, false)?,
        SubtitleFormat::Vtt => parse_timed_blocks(&text, true)?,
        SubtitleFormat::Ass => parse_ass(&text)?,
    };
    cues.kept.sort_by_key(|c| c.start);
    Ok(cues)
}

/// The subtitles of a video for a DLNA TV, which reads SRT. They stay parsed because a relayed
/// video begins anew after every skip, and then the TV counts from there.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Subtitles {
    cues: Vec<Cue>,
    offset_ms: i64,
}

impl Subtitles {
    /// Reads `input` (SRT, ASS/SSA or WebVTT). `offset_ms` moves every cue (positive = later).
    ///
    /// # Errors
    /// See [`SubtitleError`].
    pub fn parse(input: &[u8], offset_ms: i64) -> Result<Self, SubtitleError> {
        let cues = read(input, None)?.kept;
        if cues.is_empty() {
            return Err(SubtitleError::NoCues);
        }
        Ok(Self { cues, offset_ms })
    }

    /// The subtitles as SRT for a TV whose clock is at 0 where the video is at `begins_ms`. What
    /// is over by then is left out. Begins with a byte order mark: without one, older TVs take
    /// the text for the code page of their menu language.
    #[must_use]
    pub fn to_srt(&self, begins_ms: i64) -> String {
        let mut out = String::from("\u{feff}");
        let mut number = 0;
        for c in &self.cues {
            let move_by = self.offset_ms.saturating_sub(begins_ms);
            let (start, end) = (
                c.start.saturating_add(move_by),
                c.end.saturating_add(move_by),
            );
            if end <= 0 || start >= MAX_TIME_MS {
                continue;
            }
            number += 1;
            let _ = write!(
                out,
                "{number}\r\n{} --> {}\r\n",
                srt_time(start),
                srt_time(end)
            );
            for line in srt_text(&c.text).lines() {
                out.push_str(line);
                out.push_str("\r\n");
            }
            out.push_str("\r\n");
            if out.len() > MAX_OUTPUT_BYTES {
                break;
            }
        }
        out
    }
}

fn srt_time(ms: i64) -> String {
    let mut t = String::new();
    write_time(&mut t, ms.clamp(0, MAX_TIME_MS));
    t.replace('.', ",")
}

/// SRT knows no escapes, so `<` and `>` that are text become look-alikes that no TV takes for a
/// tag. The balanced `<b>`, `<i>` and `<u>` stay.
fn srt_text(cue: &str) -> String {
    cue.replace("&lt;", "\u{2039}")
        .replace("&gt;", "\u{203a}")
        .replace("&amp;", "&")
}

/// UTF-8, or UTF-16 with a byte order mark, or (as old SRT files are) Latin-1.
fn decode(input: &[u8]) -> String {
    let utf16 = |bytes: &[u8], unit: fn([u8; 2]) -> u16| {
        let units: Vec<u16> = bytes.as_chunks::<2>().0.iter().map(|p| unit(*p)).collect();
        String::from_utf16_lossy(&units)
    };
    match input {
        [0xEF, 0xBB, 0xBF, rest @ ..] => String::from_utf8_lossy(rest).into_owned(),
        [0xFF, 0xFE, rest @ ..] => utf16(rest, u16::from_le_bytes),
        [0xFE, 0xFF, rest @ ..] => utf16(rest, u16::from_be_bytes),
        _ => std::str::from_utf8(input).map_or_else(
            |_| input.iter().map(|b| char::from(*b)).collect(),
            ToString::to_string,
        ),
    }
}

fn detect(text: &str) -> SubtitleFormat {
    let head = text.trim_start();
    if head.starts_with("WEBVTT") {
        return SubtitleFormat::Vtt;
    }
    let ass = head.lines().take(200).any(|l| {
        let l = l.trim();
        l.eq_ignore_ascii_case("[Script Info]") || l.eq_ignore_ascii_case("[Events]")
    });
    if ass {
        SubtitleFormat::Ass
    } else {
        SubtitleFormat::Srt
    }
}

/// SRT and WebVTT share a shape: a line with `-->`, then text up to a blank line. Everything else
/// (numbers, names, `NOTE`, `STYLE` and `REGION` blocks) is not a cue.
fn parse_timed_blocks(text: &str, vtt: bool) -> Result<Cues, SubtitleError> {
    let mut cues = Cues::default();
    let lines: Vec<&str> = text.lines().collect();
    let mut i = 0;
    while i < lines.len() {
        let line = lines[i];
        if vtt
            && ["NOTE", "STYLE", "REGION"]
                .iter()
                .any(|k| starts_block(line, k))
        {
            while i < lines.len() && !lines[i].trim().is_empty() {
                i += 1;
            }
            continue;
        }
        let Some((from, to)) = line.split_once("-->") else {
            i += 1;
            continue;
        };
        // WebVTT cue settings, and the coordinates some SRT files carry, follow the end time.
        let end = to.split_whitespace().next().unwrap_or("");
        let times = parse_time(from.trim()).zip(parse_time(end));
        i += 1;
        let mut body = String::new();
        while i < lines.len() && !lines[i].trim().is_empty() {
            // A missing blank line: the next cue's number or its time ends this one.
            let next_is_time = lines.get(i + 1).is_some_and(|n| is_time_line(n));
            if is_time_line(lines[i]) || (next_is_time && is_number(lines[i])) {
                break;
            }
            push_line(&mut body, lines[i]);
            i += 1;
        }
        let body = if vtt { decode_entities(&body) } else { body };
        cues.add(times, &body)?;
    }
    Ok(cues)
}

fn starts_block(line: &str, keyword: &str) -> bool {
    line.strip_prefix(keyword)
        .is_some_and(|r| r.is_empty() || r.starts_with(char::is_whitespace))
}

fn is_number(line: &str) -> bool {
    let l = line.trim();
    !l.is_empty() && l.bytes().all(|b| b.is_ascii_digit())
}

fn is_time_line(line: &str) -> bool {
    line.split_once("-->")
        .is_some_and(|(from, _)| parse_time(from.trim()).is_some())
}

/// Adds a line within a generous multiple of the cue cap, so a huge cue costs no memory.
fn push_line(body: &mut String, line: &str) {
    if body.len() < MAX_CUE_CHARS * 16 {
        if !body.is_empty() {
            body.push('\n');
        }
        body.push_str(line);
    }
}

/// `[Events]` lines, read by the columns its `Format:` line names.
fn parse_ass(text: &str) -> Result<Cues, SubtitleError> {
    let mut cues = Cues::default();
    let mut in_events = false;
    // The usual order, for files without a Format line.
    let (mut start_at, mut end_at, mut text_at) = (1, 2, 9);
    for line in text.lines() {
        let line = line.trim_start();
        if line.starts_with('[') {
            in_events = line.trim_end().eq_ignore_ascii_case("[Events]");
            continue;
        }
        if !in_events {
            continue;
        }
        if let Some(format) = strip_key(line, "Format") {
            let at = |name: &str| {
                format
                    .split(',')
                    .position(|c| c.trim().eq_ignore_ascii_case(name))
            };
            if let (Some(s), Some(e), Some(t)) = (at("Start"), at("End"), at("Text")) {
                (start_at, end_at, text_at) = (s, e, t);
            }
            continue;
        }
        let Some(fields) = strip_key(line, "Dialogue") else {
            continue;
        };
        // Text is the last column and may itself hold commas.
        let columns: Vec<&str> = fields.splitn(text_at + 1, ',').collect();
        let column = |i: usize| columns.get(i).map_or("", |c| c.trim());
        let times = parse_time(column(start_at)).zip(parse_time(column(end_at)));
        cues.add(
            times,
            &ass_text(columns.get(text_at).copied().unwrap_or("")),
        )?;
    }
    Ok(cues)
}

fn strip_key<'a>(line: &'a str, key: &str) -> Option<&'a str> {
    let (k, v) = line.split_once(':')?;
    k.trim().eq_ignore_ascii_case(key).then_some(v)
}

/// The words of an ASS text field: line breaks kept, `{…}` override blocks and drawings removed.
fn ass_text(raw: &str) -> String {
    let mut out = String::new();
    let mut drawing = false;
    let mut rest = raw;
    while let Some(c) = rest.chars().next() {
        if c == '{' {
            if let Some(end) = rest.find('}') {
                drawing = drawing_after(&rest[1..end], drawing);
                rest = &rest[end + 1..];
                continue;
            }
        }
        let (add, used) = match rest.as_bytes() {
            [b'\\', b'N' | b'n', ..] => ('\n', 2),
            [b'\\', b'h', ..] => (' ', 2),
            _ => (c, c.len_utf8()),
        };
        if !drawing {
            out.push(add);
        }
        rest = &rest[used..];
    }
    out
}

/// `\p1` and up switch to drawing commands, `\p0` back to words (`\pos`, `\pbo` are others).
fn drawing_after(block: &str, before: bool) -> bool {
    let mut now = before;
    for tag in block.split('\\').skip(1) {
        if let Some(level) = tag.trim().strip_prefix('p') {
            if let Ok(n) = level.parse::<u32>() {
                now = n > 0;
            }
        }
    }
    now
}

/// `H:MM:SS,mmm`, `MM:SS.mmm` and `H:MM:SS.cc` in milliseconds.
fn parse_time(s: &str) -> Option<i64> {
    let (clock, fraction) = s.split_once([',', '.']).unwrap_or((s, ""));
    let digits = |p: &str, max: usize| -> Option<i64> {
        (!p.is_empty() && p.len() <= max && p.bytes().all(|b| b.is_ascii_digit()))
            .then(|| p.parse().ok())
            .flatten()
    };
    let parts: Vec<&str> = clock.split(':').collect();
    let (h, m, sec) = match parts[..] {
        [h, m, s] => (digits(h, 4)?, digits(m, 2)?, digits(s, 2)?),
        [m, s] => (0, digits(m, 2)?, digits(s, 2)?),
        _ => return None,
    };
    if m > 59 || sec > 59 {
        return None;
    }
    let ms = if fraction.is_empty() {
        0
    } else {
        let n = digits(fraction, 3)?;
        n * [100, 10, 1][fraction.len() - 1]
    };
    let total = ((h * 60 + m) * 60 + sec) * 1000 + ms;
    (total <= MAX_TIME_MS).then_some(total)
}

fn write_time(out: &mut String, ms: i64) {
    let s = ms / 1000;
    let _ = write!(
        out,
        "{:02}:{:02}:{:02}.{:03}",
        s / 3600,
        s / 60 % 60,
        s % 60,
        ms % 1000
    );
}

/// The entities WebVTT itself defines, so that escaping them again shows what the author wrote.
fn decode_entities(s: &str) -> String {
    s.replace("&lt;", "<\u{0}")
        .replace("&gt;", ">")
        .replace("&nbsp;", "\u{a0}")
        .replace("&lrm;", "\u{200e}")
        .replace("&rlm;", "\u{200f}")
        .replace("&amp;", "&")
}

/// Rebuilds cue text: balanced `<b>`, `<i>`, `<u>`, everything else as plain escaped text, no
/// blank lines (they would end the cue) and at most [`MAX_CUE_CHARS`] characters.
fn sanitize(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut open: Vec<char> = Vec::new();
    let mut chars = 0;
    let mut line_has_text = false;
    let mut rest = raw;
    while let Some(c) = rest.chars().next() {
        if chars >= MAX_CUE_CHARS {
            break;
        }
        if c == '<' {
            if let Some((name, closing, used)) = read_tag(rest) {
                if let Some(t) = name {
                    if !closing {
                        if !open.contains(&t) {
                            open.push(t);
                            let _ = write!(out, "<{t}>");
                        }
                    } else if open.contains(&t) {
                        // Close what was opened inside it first, so tags stay nested.
                        while let Some(top) = open.pop() {
                            let _ = write!(out, "</{top}>");
                            if top == t {
                                break;
                            }
                        }
                    }
                }
                rest = &rest[used..];
                continue;
            }
        }
        // ASS-style overrides also turn up inside SRT files.
        if c == '{' && rest.starts_with("{\\") {
            if let Some(end) = rest.find('}') {
                rest = &rest[end + 1..];
                continue;
            }
        }
        rest = &rest[c.len_utf8()..];
        match c {
            '\n' => {
                if line_has_text {
                    out.push('\n');
                    line_has_text = false;
                    chars += 1;
                }
                continue;
            }
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '\t' => out.push(' '),
            c if c.is_control() => continue,
            c => out.push(c),
        }
        chars += 1;
        line_has_text |= !c.is_whitespace();
    }
    while let Some(t) = open.pop() {
        let _ = write!(out, "</{t}>");
    }
    if plain_is_empty(&out) {
        return String::new();
    }
    // A last break with only closing tags after it.
    out.trim_matches(['\n', ' ']).to_string()
}

fn plain_is_empty(sanitized: &str) -> bool {
    let mut in_tag = false;
    !sanitized.chars().any(|c| match c {
        '<' => {
            in_tag = true;
            false
        }
        '>' if in_tag => {
            in_tag = false;
            false
        }
        c => !in_tag && !c.is_whitespace(),
    })
}

/// A tag at the start of `s`: the kept name (or `None` for one to remove), whether it closes, and
/// its length in bytes. `None` when the `<` is only a character, like in `1 < 2`.
fn read_tag(s: &str) -> Option<(Option<char>, bool, usize)> {
    let inner = &s[1..];
    let closing = inner.starts_with('/');
    let name = inner.trim_start_matches('/');
    // WebVTT also has timestamps (`<00:01.000>`); `<\0` marks a `<` that was written `&lt;`.
    if !name.starts_with(|c: char| c.is_ascii_alphanumeric() || c == '!' || c == '?')
        && !name.starts_with('>')
    {
        return None;
    }
    let end = s
        .char_indices()
        .take(MAX_TAG_CHARS)
        .find(|(_, c)| *c == '>')?
        .0;
    let word: String = name
        .chars()
        .take_while(char::is_ascii_alphanumeric)
        .collect::<String>()
        .to_ascii_lowercase();
    let kept = match word.as_str() {
        "b" => Some('b'),
        "i" => Some('i'),
        "u" => Some('u'),
        _ => None,
    };
    Some((kept, closing, end + 1))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vtt(input: &str) -> String {
        to_webvtt(input.as_bytes(), None, 0).unwrap().text
    }

    #[test]
    fn srt_for_a_tv() {
        let s = Subtitles::parse(SRT.as_bytes(), 0).unwrap();
        assert_eq!(
            s.to_srt(0),
            "\u{feff}1\r\n00:00:01,000 --> 00:00:02,500\r\nHello\r\nthere\r\n\r\n\
             2\r\n00:01:00,000 --> 00:01:01,000\r\nBye\r\n\r\n"
        );
        // The video begins at 0:59.5 for the TV: the first cue is over, the second comes soon.
        assert_eq!(
            s.to_srt(59_500),
            "\u{feff}1\r\n00:00:00,500 --> 00:00:01,500\r\nBye\r\n\r\n"
        );
        // A cue that is showing at that moment begins at once; the offset counts too.
        let late = Subtitles::parse(SRT.as_bytes(), 1_000).unwrap();
        assert!(late
            .to_srt(61_500)
            .contains("00:00:00,000 --> 00:00:00,500\r\nBye"));
    }

    #[test]
    fn srt_has_no_foreign_markup() {
        let input = "WEBVTT\n\n00:01.000 --> 00:02.000\n<c.x><i>1 &lt; 2 &amp; <script>x</script></i></c>\n";
        let srt = Subtitles::parse(input.as_bytes(), 0).unwrap().to_srt(0);
        assert!(srt.contains("<i>1 \u{2039} 2 & x</i>"), "{srt}");
        assert!(Subtitles::parse(b"nothing here", 0).is_err());
    }

    const SRT: &str =
        "1\n00:00:01,000 --> 00:00:02,500\nHello\nthere\n\n2\n00:01:00,000 --> 00:01:01,000\nBye\n";

    #[test]
    fn srt_becomes_webvtt() {
        assert_eq!(
            vtt(SRT),
            "WEBVTT\n\n00:00:01.000 --> 00:00:02.500\nHello\nthere\n\n00:01:00.000 --> 00:01:01.000\nBye\n"
        );
        // Windows line ends, a byte order mark and no last line break change nothing.
        let dos = format!("\u{feff}{}", SRT.trim_end().replace('\n', "\r\n"));
        assert_eq!(vtt(&dos), vtt(SRT));
    }

    #[test]
    fn srt_without_blank_lines_or_numbers_still_splits() {
        let out = vtt("1\n00:00:01,000 --> 00:00:02,000\nOne\n2\n00:00:03,000 --> 00:00:04,000\nTwo\n00:00:05,000 --> 00:00:06,000\n1984\n");
        assert!(out.contains("02.000\nOne\n\n"), "{out}");
        assert!(out.contains("04.000\nTwo\n\n"), "{out}");
        assert!(out.ends_with("06.000\n1984\n"), "{out}");
    }

    #[test]
    fn vtt_drops_styles_notes_settings_and_ids() {
        let out = vtt("WEBVTT - title\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0\n\nSTYLE\n::cue { background: url(http://evil/) }\n\nNOTE\n00:00:09.000 --> 00:00:10.000\nnot a cue\n\nid-1\n01:02.000 --> 01:03.000 line:0 position:20%\n<v Ann><c.big>Hi</c></v> &amp; &lt;b&gt; <00:01:02.500>you\n");
        assert_eq!(
            out,
            "WEBVTT\n\n00:01:02.000 --> 00:01:03.000\nHi &amp; &lt;b&gt; you\n"
        );
    }

    #[test]
    fn ass_keeps_words_and_drops_overrides_and_drawings() {
        let out = vtt("[Script Info]\nTitle: x\n[V4+ Styles]\nFormat: Name\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nComment: 0,0:00:00.00,0:00:01.00,,,,,,,hidden\nDialogue: 0,0:00:01.50,0:00:02.00,Default,,0,0,0,,{\\an8\\pos(1,2)}Hello, {\\i1}you{\\i0}\\Nnext\\hline\nDialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,{\\p1}m 0 0 l 10 10{\\p0}\nDialogue: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,{\\p2}m 1 1{\\p0}word\n[Fonts]\nDialogue: 0,0:00:07.00,0:00:08.00,Default,,0,0,0,,not an event\n");
        assert_eq!(
            out,
            "WEBVTT\n\n00:00:01.500 --> 00:00:02.000\nHello, you\nnext line\n\n00:00:05.000 --> 00:00:06.000\nword\n"
        );
    }

    #[test]
    fn ass_columns_follow_the_format_line() {
        let out = vtt("[Events]\nFormat: Start, End, Text\nDialogue: 0:00:01.00,0:00:02.00,a, b\n");
        assert!(out.ends_with("\na, b\n"), "{out}");
    }

    #[test]
    fn unsafe_markup_never_survives() {
        for (raw, clean) in [
            ("<script>alert(1)</script>", "alert(1)"),
            ("<img src=x onerror=alert(1)>x", "x"),
            ("<i onclick=\"x()\">a</i>", "<i>a</i>"),
            ("<b><i>a</b>b</i>", "<b><i>a</i></b>b"),
            ("<b>open", "<b>open</b>"),
            ("</i>stray", "stray"),
            ("1 < 2 > 1 & 3", "1 &lt; 2 &gt; 1 &amp; 3"),
            ("a --> b", "a --&gt; b"),
            ("<<b>script>x", "&lt;<b>script&gt;x</b>"),
            ("<!-- c -->t", "t"),
            ("&lt;script&gt;", "&amp;lt;script&amp;gt;"),
            ("nul\u{0}\u{1b}[0m", "nul[0m"),
            ("<font color=red>red</font>", "red"),
            ("<b", "&lt;b"),
        ] {
            assert_eq!(sanitize(raw), clean, "{raw}");
        }
        // Written as an entity in WebVTT, a tag is text and stays text.
        assert_eq!(
            sanitize(&decode_entities("&lt;script&gt;x")),
            "&lt;script&gt;x"
        );
        assert_eq!(
            sanitize(&decode_entities("&amp;lt;b&amp;gt;")),
            "&amp;lt;b&amp;gt;"
        );
    }

    #[test]
    fn output_markup_is_only_balanced_b_i_u() {
        let pieces = [
            "<b>", "</b>", "<i>", "</i>", "<u>", "</u>", "<x>", "<", ">", "a", "&", "\n", "{\\b1}",
        ];
        // Every sequence of four pieces.
        for n in 0..pieces.len().pow(4) {
            let mut k = n;
            let mut raw = String::new();
            for _ in 0..4 {
                raw.push_str(pieces[k % pieces.len()]);
                k /= pieces.len();
            }
            let out = sanitize(&raw);
            let mut stack = Vec::new();
            let mut rest = out.as_str();
            while let Some(at) = rest.find('<') {
                let tag = &rest[at..=at + rest[at..].find('>').unwrap()];
                match tag {
                    "<b>" | "<i>" | "<u>" => stack.push(tag.as_bytes()[1]),
                    "</b>" | "</i>" | "</u>" => {
                        assert_eq!(stack.pop(), Some(tag.as_bytes()[2]), "{raw:?}")
                    }
                    _ => panic!("{raw:?} gave {out:?}"),
                }
                rest = &rest[at + tag.len()..];
            }
            assert!(stack.is_empty(), "{raw:?} gave {out:?}");
            assert!(!out.contains("\n\n"), "{raw:?} gave {out:?}");
        }
    }

    #[test]
    fn offset_moves_clamps_and_drops() {
        let at = |ms| to_webvtt(SRT.as_bytes(), None, ms).unwrap();
        assert!(at(1_500).text.contains("00:00:02.500 --> 00:00:04.000"));
        let early = at(-2_000);
        assert!(early.text.contains("00:00:00.000 --> 00:00:00.500\nHello"));
        assert_eq!((early.cues, early.dropped), (2, 0));
        let gone = at(-10_000);
        assert_eq!((gone.cues, gone.dropped), (1, 1));
        for extreme in [i64::MAX, i64::MIN] {
            let r = at(extreme);
            assert_eq!((r.cues, r.dropped), (0, 2));
        }
    }

    #[test]
    fn bad_times_are_dropped_and_counted() {
        let r = to_webvtt(
            b"00:00:05,000 --> 00:00:04,000\nreversed\n\n00:00:01,000 --> 00:00:01,000\nempty span\n\n00:99:00,000 --> 01:00:00,000\nminutes\n\nx --> y\nwords\n\n-1:00:00,000 --> 00:00:01,000\nminus\n\n99999999999999999999:00:00,000 --> 00:00:01,000\nhuge\n\n00:00:01,000 --> 00:00:02,000\n\n\n00:00:01,000 --> 00:00:02,000\nok\n",
            None,
            0,
        )
        .unwrap();
        assert_eq!((r.cues, r.dropped), (1, 7));
        assert_eq!(r.text, "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nok\n");
    }

    #[test]
    fn overlaps_stay_and_order_is_by_start() {
        let out = vtt("00:00:05,000 --> 00:00:09,000\nlate\n\n00:00:01,000 --> 00:00:08,000\nfirst\n\n00:00:01,000 --> 00:00:02,000\nsecond\n");
        let at = |w: &str| out.find(w).unwrap();
        assert!(at("first") < at("second") && at("second") < at("late"));
    }

    #[test]
    fn limits_are_enforced() {
        assert_eq!(
            to_webvtt(&vec![b'a'; MAX_INPUT_BYTES + 1], None, 0),
            Err(SubtitleError::InputTooLarge)
        );
        let one = "00:00:01,000 --> 00:00:02,000\nx\n\n";
        assert_eq!(
            to_webvtt(one.repeat(MAX_CUES + 1).as_bytes(), None, 0),
            Err(SubtitleError::TooManyCues)
        );
        assert_eq!(
            to_webvtt(one.repeat(MAX_CUES).as_bytes(), None, 0)
                .unwrap()
                .cues,
            MAX_CUES
        );
        let long = format!(
            "00:00:01,000 --> 00:00:02,000\n<i>{}</i>\n",
            "é".repeat(MAX_CUE_CHARS * 3)
        );
        let out = to_webvtt(long.as_bytes(), None, 0).unwrap().text;
        assert_eq!(out.matches('é').count(), MAX_CUE_CHARS);
        assert!(out.ends_with("</i>\n"));
        // Escaping grows the text: 1,900 ampersands in each of 2,100 cues.
        let wide =
            format!("00:00:01,000 --> 00:00:02,000\n{}\n\n", "&".repeat(1_900)).repeat(2_100);
        assert_eq!(
            to_webvtt(wide.as_bytes(), None, 0),
            Err(SubtitleError::OutputTooLarge)
        );
    }

    #[test]
    fn nothing_usable_is_an_error() {
        for s in [
            "",
            "WEBVTT\n",
            "hello\nworld",
            "[Events]\nFormat: Start, End, Text\n",
            "\u{0}\u{1}",
        ] {
            assert_eq!(
                to_webvtt(s.as_bytes(), None, 0),
                Err(SubtitleError::NoCues),
                "{s:?}"
            );
        }
    }

    #[test]
    fn other_encodings_are_read() {
        let text = "00:00:01,000 --> 00:00:02,000\nCafé\n";
        let latin1: Vec<u8> = text
            .chars()
            .map(|c| u8::try_from(u32::from(c)).unwrap())
            .collect();
        let le: Vec<u8> = [0xFF, 0xFE]
            .into_iter()
            .chain(text.encode_utf16().flat_map(u16::to_le_bytes))
            .collect();
        let be: Vec<u8> = [0xFE, 0xFF]
            .into_iter()
            .chain(text.encode_utf16().flat_map(u16::to_be_bytes))
            .collect();
        for bytes in [latin1, le, be] {
            assert_eq!(to_webvtt(&bytes, None, 0).unwrap().text, vtt(text));
        }
    }

    #[test]
    fn any_bytes_are_handled() {
        // A small deterministic generator: no input may panic, and what comes out is well formed.
        let mut seed = 0x9E37_79B9_u32;
        let alphabet = b"0123456789:,.->< \n\r\\{}/biupNhWEBVTT[Events]Dialogue&;\xC3\xA9\x00";
        for _ in 0..3_000 {
            let mut raw = b"00:00:01,000 --> 00:00:02,000\n".to_vec();
            for _ in 0..60 {
                seed ^= seed << 13;
                seed ^= seed >> 17;
                seed ^= seed << 5;
                raw.push(alphabet[seed as usize % alphabet.len()]);
            }
            for f in [
                None,
                Some(SubtitleFormat::Srt),
                Some(SubtitleFormat::Ass),
                Some(SubtitleFormat::Vtt),
            ] {
                if let Ok(r) = to_webvtt(&raw, f, 0) {
                    assert!(r.text.starts_with("WEBVTT\n"));
                    assert_eq!(r.text.matches(" --> ").count(), r.cues);
                }
            }
        }
    }
}
