//! M3U / M3U8 (extended M3U) playlist parsing.
//!
//! Input is **untrusted**: playlist files come from third-party servers. The parser never
//! panics on any input, bounds every string it keeps, and only keeps stream URLs that the
//! casting engine itself would accept ([`ValidatedMediaUrl`]: `http`/`https` with a host).
//!
//! Supported structure:
//!
//! * `#EXTM3U` header (optional when `#EXTINF` lines are present). Its TV guide links
//!   (`url-tvg`, `x-tvg-url`, `tvg-url`; several separated by commas) are kept.
//! * `#EXTINF:<duration> key="value" key='value' key=value,<title>`: attributes are parsed
//!   quote-aware, so commas inside quoted values (`group-title="News, Weather"`) do not end
//!   the attribute list. The title is everything after the first comma outside quotes and may
//!   itself contain commas. Recognised keys: `tvg-name`, `tvg-id`, `tvg-logo`, `group-title`,
//!   `http-user-agent`, `http-referrer`.
//! * `#EXTGRP:<group>`: group for the next entry when it has no `group-title`.
//! * `#EXTVLCOPT:http-…` / `#KODIPROP:` lines: mark the next entry as needing request headers
//!   or DRM properties that neither a TV nor an external player will send.
//! * `<url>|User-Agent=…&Referer=…`: request headers behind the link (Kodi style) become the
//!   entry's headers; the link itself ends before the `|`.
//! * Any other `#` line is a comment.
//! * A non-comment line is a stream URL. It closes the pending entry. A URL without a
//!   preceding `#EXTINF` is accepted (simple M3U) and named after its host.
//!
//! Encoding: UTF-8 (BOM stripped; invalid sequences replaced) or UTF-16 with a BOM. Line
//! endings: `\n`, `\r\n` or `\r`.
//!
//! Malformed entries are **skipped and counted**, never invented: an `#EXTINF` without a URL,
//! a URL that is not `http(s)` (`rtmp`, `srt`, `udp`, …), a URL that does not parse.

use crate::error::{CoreError, Result};
use crate::media::ValidatedMediaUrl;
use crate::stream_headers::StreamHeaders;

/// Longest kept channel name / group / id (characters).
const MAX_TEXT: usize = 200;
/// Longest kept stream or logo URL (bytes).
const MAX_URL: usize = 4096;
/// TV guide links kept from the header.
const MAX_GUIDE_URLS: usize = 8;
/// Upper bound on channels kept from one playlist.
pub const MAX_CHANNELS: usize = 50_000;

/// One playable channel.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlaylistEntry {
    pub name: String,
    /// The stream URL exactly as listed (query strings preserved; they may carry tokens).
    pub stream_url: String,
    pub group: Option<String>,
    pub logo_url: Option<String>,
    pub tvg_id: Option<String>,
    /// The playlist asks for custom request headers (`User-Agent`, `Referer`) or DRM
    /// properties. TVs and external players will not send them, so playback may fail.
    pub needs_headers: bool,
    /// The valid `User-Agent` / `Referer` / `Origin` values the entry asked for (DL-06);
    /// empty when none were given or all were invalid (then only `needs_headers` says so).
    pub headers: StreamHeaders,
}

/// A parsed playlist.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ParsedPlaylist {
    pub channels: Vec<PlaylistEntry>,
    /// Entries that were present but not usable (no URL, unsupported scheme, malformed URL,
    /// over the channel cap).
    pub skipped: u32,
    /// TV guide (XMLTV) links from the playlist's header, `http(s)` only, in order.
    pub guide_urls: Vec<String>,
}

#[derive(Default, Debug)]
struct Pending {
    seen_extinf: bool,
    title: Option<String>,
    tvg_name: Option<String>,
    tvg_id: Option<String>,
    logo: Option<String>,
    group: Option<String>,
    extgrp: Option<String>,
    needs_headers: bool,
    /// Raw header hints (validated when the entry is made).
    user_agent: Option<String>,
    referer: Option<String>,
    origin: Option<String>,
}

impl Pending {
    /// Records a header hint by its VLC option name; returns false for other names.
    fn header_hint(&mut self, name: &str, value: &str) -> bool {
        let slot = match name.trim().to_ascii_lowercase().as_str() {
            "http-user-agent" => &mut self.user_agent,
            "http-referrer" | "http-referer" => &mut self.referer,
            "http-origin" => &mut self.origin,
            _ => return false,
        };
        let v = value.trim();
        if !v.is_empty() {
            self.needs_headers = true;
            // Over-long values are invalid anyway; don't keep them.
            *slot = (v.len() <= crate::stream_headers::MAX_HEADER_VALUE).then(|| v.to_string());
        }
        true
    }
}

/// Parses playlist bytes.
///
/// A body that is empty or whitespace-only, or a valid header with no usable entries, yields
/// an empty playlist (`Ok` with no channels): the source currently lists nothing.
///
/// # Errors
/// [`CoreError::InvalidPlaylist`] if the bytes are not an M3U playlist (HTML page, binary
/// data, or text without `#EXTM3U`/`#EXTINF` structure).
pub fn parse_m3u(bytes: &[u8]) -> Result<ParsedPlaylist> {
    let text = decode(bytes)?;
    parse_text(&text)
}

/// Parses playlist text (see [`parse_m3u`]).
///
/// # Errors
/// See [`parse_m3u`].
pub fn parse_text(text: &str) -> Result<ParsedPlaylist> {
    let text = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    if text.contains('\0') {
        return Err(invalid("the file contains binary data"));
    }
    let mut lines = text
        .split(['\n', '\r'])
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .peekable();
    let Some(first) = lines.peek().copied() else {
        return Ok(ParsedPlaylist::default());
    };
    let has_header = starts_with_ci(first, "#EXTM3U");
    if !has_header {
        if first.starts_with('<') {
            return Err(invalid("the link returned a web page, not a playlist"));
        }
        if !text
            .split(['\n', '\r'])
            .any(|l| starts_with_ci(l.trim(), "#EXTINF"))
        {
            return Err(invalid("no #EXTM3U header or #EXTINF entries"));
        }
    }

    let mut out = ParsedPlaylist::default();
    let mut p = Pending::default();
    for line in lines {
        feed_line(&mut out, &mut p, line);
    }
    if p.seen_extinf {
        out.skipped += 1;
    }
    Ok(out)
}

fn feed_line(out: &mut ParsedPlaylist, p: &mut Pending, line: &str) {
    if starts_with_ci(line, "#EXTM3U") {
        // The attributes read like an #EXTINF's behind its duration.
        attributes(line[7..].trim_start_matches(':'), |key, value| {
            if matches!(key, "url-tvg" | "x-tvg-url" | "tvg-url") {
                for url in value.split(',').filter_map(clean_url) {
                    if out.guide_urls.len() < MAX_GUIDE_URLS && !out.guide_urls.contains(&url) {
                        out.guide_urls.push(url);
                    }
                }
            }
        });
        return;
    }
    if starts_with_ci(line, "#EXTINF") {
        if p.seen_extinf {
            // The previous #EXTINF never got a URL.
            out.skipped += 1;
        }
        // Options and #EXTGRP written before an #EXTINF belong to it; those after a
        // URL-less #EXTINF belonged to the abandoned entry.
        let carry = if p.seen_extinf {
            Pending::default()
        } else {
            std::mem::take(p)
        };
        *p = parse_extinf(line, carry);
        return;
    }
    if let Some(g) = strip_prefix_ci(line, "#EXTGRP:") {
        p.extgrp = clean_text(g);
        return;
    }
    if let Some(opt) = strip_prefix_ci(line, "#EXTVLCOPT:") {
        if starts_with_ci(opt, "http-") {
            p.needs_headers = true;
            if let Some((k, v)) = opt.split_once('=') {
                p.header_hint(k, v);
            }
        }
        return;
    }
    if starts_with_ci(line, "#KODIPROP:") {
        // DRM / player properties: flagged only (DRM is never supported, LIM-06).
        p.needs_headers = true;
        return;
    }
    if line.starts_with('#') {
        return;
    }
    // A stream URL closes the pending entry.
    let entry = std::mem::take(p);
    match make_entry(line, entry) {
        Some(e) if out.channels.len() < MAX_CHANNELS => out.channels.push(e),
        _ => out.skipped += 1,
    }
}

/// Incremental [`parse_m3u`]: push body bytes as they arrive, then [`StreamParser::finish`]. The result is
/// identical to `parse_m3u` on the concatenated bytes. UTF-8 (with or without BOM) is parsed line by line as it
/// arrives; UTF-16 (BOM) bodies are buffered and parsed whole at `finish` (rare, and identical by construction).
#[derive(Debug)]
pub struct StreamParser {
    state: State,
}

#[derive(Debug)]
enum State {
    Detecting(Vec<u8>),
    Utf16(Vec<u8>),
    Utf8(Box<Utf8Parser>),
}

impl StreamParser {
    pub fn new() -> Self {
        Self {
            state: State::Detecting(Vec::new()),
        }
    }

    /// Feeds the next bytes of the body.
    pub fn push(&mut self, bytes: &[u8]) {
        let transition = match &mut self.state {
            State::Utf8(parser) => {
                parser.push_bytes(bytes);
                return;
            }
            State::Utf16(buffer) => {
                buffer.extend_from_slice(bytes);
                return;
            }
            State::Detecting(header) => {
                header.extend_from_slice(bytes);
                if header.len() >= 2
                    && (header.starts_with(&[0xFF, 0xFE]) || header.starts_with(&[0xFE, 0xFF]))
                {
                    Some(true)
                } else if header.len() >= 3 {
                    Some(false)
                } else {
                    None
                }
            }
        };

        if let Some(is_utf16) = transition {
            if let State::Detecting(header) =
                std::mem::replace(&mut self.state, State::Detecting(Vec::new()))
            {
                if is_utf16 {
                    self.state = State::Utf16(header);
                } else {
                    let mut parser = Box::<Utf8Parser>::default();
                    if header.starts_with(&[0xEF, 0xBB, 0xBF]) {
                        parser.push_bytes(&header[3..]);
                    } else {
                        parser.push_bytes(&header);
                    }
                    self.state = State::Utf8(parser);
                }
            }
        }
    }

    /// Channels accepted so far (for progress).
    pub fn channels(&self) -> usize {
        match &self.state {
            State::Utf8(parser) => parser.channels(),
            _ => 0,
        }
    }

    /// Ends the body and returns the result (see [`parse_m3u`]).
    pub fn finish(self) -> Result<ParsedPlaylist> {
        match self.state {
            State::Detecting(header) => {
                if header.len() >= 2
                    && (header.starts_with(&[0xFF, 0xFE]) || header.starts_with(&[0xFE, 0xFF]))
                {
                    parse_m3u(&header)
                } else {
                    let mut parser = Utf8Parser::default();
                    if header.starts_with(&[0xEF, 0xBB, 0xBF]) {
                        parser.push_bytes(&header[3..]);
                    } else {
                        parser.push_bytes(&header);
                    }
                    parser.finish()
                }
            }
            State::Utf16(buffer) => parse_m3u(&buffer),
            State::Utf8(parser) => parser.finish(),
        }
    }

    #[cfg(test)]
    pub fn pending_len(&self) -> usize {
        match &self.state {
            State::Detecting(header) => header.len(),
            State::Utf16(buffer) => buffer.len(),
            State::Utf8(parser) => parser.pending_len(),
        }
    }
}

impl Default for StreamParser {
    fn default() -> Self {
        Self::new()
    }
}

#[derive(Default, Debug)]
struct Utf8Parser {
    out: ParsedPlaylist,
    pending: Pending,
    tail_bytes: Vec<u8>,
    pending_line: String,
    bom_stripped: bool,
    has_binary: bool,
    seen_any_line: bool,
    has_header: bool,
    first_line_is_web_page: bool,
    seen_extinf_anywhere: bool,
}

impl Utf8Parser {
    fn channels(&self) -> usize {
        self.out.channels.len()
    }

    #[cfg(test)]
    fn pending_len(&self) -> usize {
        self.pending_line.len()
    }

    /// Lossy UTF-8 decoding identical to `String::from_utf8_lossy` on the whole body, whatever the
    /// chunk boundaries: an incomplete sequence at the end of a chunk (at most 3 bytes) is carried
    /// and re-joined with the next chunk; each invalid sequence (`error_len`, the same maximal-subpart
    /// rule `from_utf8_lossy` uses) becomes one U+FFFD.
    fn push_bytes(&mut self, bytes: &[u8]) {
        let joined: Vec<u8>;
        let mut cur: &[u8] = if self.tail_bytes.is_empty() {
            bytes
        } else {
            let mut j = std::mem::take(&mut self.tail_bytes);
            j.extend_from_slice(bytes);
            joined = j;
            &joined
        };
        while !cur.is_empty() {
            match std::str::from_utf8(cur) {
                Ok(s) => {
                    self.feed_text(s);
                    break;
                }
                Err(e) => {
                    let (valid, rest) = cur.split_at(e.valid_up_to());
                    if let Ok(s) = std::str::from_utf8(valid) {
                        self.feed_text(s);
                    }
                    match e.error_len() {
                        Some(len) => {
                            self.feed_text("\u{FFFD}");
                            cur = &rest[len..];
                        }
                        None => {
                            self.tail_bytes.extend_from_slice(rest);
                            break;
                        }
                    }
                }
            }
        }
    }

    /// Processes the carried partial line (now complete) and clears it.
    fn flush_pending_line(&mut self) {
        let line = std::mem::take(&mut self.pending_line);
        let trimmed = line.trim();
        if !trimmed.is_empty() {
            self.process_line(trimmed);
        }
    }

    fn feed_text(&mut self, text: &str) {
        if text.is_empty() {
            return;
        }
        let text = if !self.bom_stripped {
            self.bom_stripped = true;
            text.strip_prefix('\u{FEFF}').unwrap_or(text)
        } else {
            text
        };
        if text.as_bytes().contains(&0) {
            self.has_binary = true;
        }

        let bytes = text.as_bytes();
        let mut start = 0;
        for (idx, &b) in bytes.iter().enumerate() {
            if b == b'\n' || b == b'\r' {
                let piece = &text[start..idx];
                start = idx + 1;
                if self.pending_line.is_empty() {
                    let trimmed = piece.trim();
                    if !trimmed.is_empty() {
                        self.process_line(trimmed);
                    }
                } else {
                    self.pending_line.push_str(piece);
                    self.flush_pending_line();
                }
            }
        }
        if start < text.len() {
            self.pending_line.push_str(&text[start..]);
        }
    }

    fn process_line(&mut self, line: &str) {
        if !self.seen_any_line {
            self.seen_any_line = true;
            if starts_with_ci(line, "#EXTM3U") {
                self.has_header = true;
            } else if line.starts_with('<') {
                self.first_line_is_web_page = true;
            }
        }
        if starts_with_ci(line, "#EXTINF") {
            self.seen_extinf_anywhere = true;
        }
        feed_line(&mut self.out, &mut self.pending, line);
    }

    fn finish(mut self) -> Result<ParsedPlaylist> {
        if !self.tail_bytes.is_empty() {
            self.feed_text("\u{FFFD}");
            self.tail_bytes.clear();
        }
        if !self.pending_line.is_empty() {
            self.flush_pending_line();
        }

        if self.has_binary {
            return Err(invalid("the file contains binary data"));
        }
        if !self.seen_any_line {
            return Ok(ParsedPlaylist::default());
        }
        if !self.has_header {
            if self.first_line_is_web_page {
                return Err(invalid("the link returned a web page, not a playlist"));
            }
            if !self.seen_extinf_anywhere {
                return Err(invalid("no #EXTM3U header or #EXTINF entries"));
            }
        }
        if self.pending.seen_extinf {
            self.out.skipped += 1;
        }
        Ok(self.out)
    }
}

fn invalid(detail: &str) -> CoreError {
    CoreError::InvalidPlaylist {
        detail: detail.to_string(),
    }
}

fn decode(bytes: &[u8]) -> Result<String> {
    match bytes {
        [0xFF, 0xFE, rest @ ..] => Ok(decode_utf16(rest, u16::from_le_bytes)),
        [0xFE, 0xFF, rest @ ..] => Ok(decode_utf16(rest, u16::from_be_bytes)),
        [0xEF, 0xBB, 0xBF, rest @ ..] => Ok(String::from_utf8_lossy(rest).into_owned()),
        _ => Ok(String::from_utf8_lossy(bytes).into_owned()),
    }
}

fn decode_utf16(b: &[u8], f: fn([u8; 2]) -> u16) -> String {
    let units = b.as_chunks::<2>().0.iter().map(|c| f(*c));
    char::decode_utf16(units)
        .map(|r| r.unwrap_or(char::REPLACEMENT_CHARACTER))
        .collect()
}

fn starts_with_ci(s: &str, prefix: &str) -> bool {
    s.len() >= prefix.len()
        && s.is_char_boundary(prefix.len())
        && s[..prefix.len()].eq_ignore_ascii_case(prefix)
}

fn strip_prefix_ci<'a>(s: &'a str, prefix: &str) -> Option<&'a str> {
    starts_with_ci(s, prefix).then(|| &s[prefix.len()..])
}

/// Trims, removes control characters, collapses whitespace and bounds the length. `None` if
/// nothing is left.
fn clean_text(s: &str) -> Option<String> {
    let mut out = String::with_capacity(s.len().min(MAX_TEXT));
    let mut space = false;
    for ch in s.chars() {
        if ch.is_whitespace() {
            space = !out.is_empty();
            continue;
        }
        if ch.is_control() {
            continue;
        }
        if space {
            out.push(' ');
            space = false;
        }
        out.push(ch);
        if out.chars().count() >= MAX_TEXT {
            break;
        }
    }
    (!out.is_empty()).then_some(out)
}

/// Parses `#EXTINF:<duration> attrs…,<title>`. Quote-aware; tolerant of missing pieces.
fn parse_extinf(line: &str, carry: Pending) -> Pending {
    let mut p = Pending {
        seen_extinf: true,
        needs_headers: carry.needs_headers,
        extgrp: carry.extgrp,
        user_agent: carry.user_agent,
        referer: carry.referer,
        origin: carry.origin,
        ..Pending::default()
    };
    let rest = line.split_once(':').map_or("", |(_, r)| r);
    // Duration token (e.g. "-1", "0", "123.4"); ends at whitespace or a comma.
    let end = rest
        .find(|c: char| c.is_whitespace() || c == ',')
        .unwrap_or(rest.len());
    let title = attributes(&rest[end..], |key, value| match key {
        "tvg-name" => p.tvg_name = clean_text(value),
        "tvg-id" => p.tvg_id = clean_text(value),
        "tvg-logo" => p.logo = clean_url(value),
        "group-title" => p.group = clean_group(value),
        "http-user-agent" | "http-referrer" | "http-referer" | "http-origin" => {
            p.header_hint(key, value);
        }
        _ => {}
    });
    p.title = title.and_then(|t| clean_text(&t));
    p
}

/// Reads `key="value" key='value' key=value` pairs (keys in lower case) and returns what follows
/// the first comma outside quotes, if there is one.
fn attributes(text: &str, mut found: impl FnMut(&str, &str)) -> Option<String> {
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    loop {
        while i < chars.len() && chars[i].is_whitespace() {
            i += 1;
        }
        if i >= chars.len() {
            return None; // no comma: no title
        }
        if chars[i] == ',' {
            return Some(chars[i + 1..].iter().collect());
        }
        // key
        let start = i;
        while i < chars.len() && chars[i] != '=' && chars[i] != ',' && !chars[i].is_whitespace() {
            i += 1;
        }
        let key: String = chars[start..i]
            .iter()
            .collect::<String>()
            .to_ascii_lowercase();
        if i >= chars.len() || chars[i] != '=' {
            continue; // bare token without a value: ignore
        }
        i += 1; // '='
        let value: String = if i < chars.len() && (chars[i] == '"' || chars[i] == '\'') {
            let q = chars[i];
            i += 1;
            let vs = i;
            while i < chars.len() && chars[i] != q {
                i += 1;
            }
            let v: String = chars[vs..i].iter().collect();
            if i < chars.len() {
                i += 1; // closing quote
            }
            v
        } else {
            let vs = i;
            while i < chars.len() && chars[i] != ',' && !chars[i].is_whitespace() {
                i += 1;
            }
            chars[vs..i].iter().collect()
        };
        found(&key, &value);
    }
}

/// iptv-org lists several categories as `A;B;C`; shown as `A, B, C`.
fn clean_group(v: &str) -> Option<String> {
    let parts: Vec<String> = v.split(';').filter_map(clean_text).collect();
    if parts.is_empty() {
        None
    } else {
        clean_text(&parts.join(", "))
    }
}

fn clean_url(v: &str) -> Option<String> {
    let v = v.trim();
    if v.is_empty() || v.len() > MAX_URL {
        return None;
    }
    ValidatedMediaUrl::parse(v)
        .ok()
        .map(|u| u.as_str().to_string())
}

fn make_entry(line: &str, mut p: Pending) -> Option<PlaylistEntry> {
    if line.len() > MAX_URL {
        return None;
    }
    let line = match line.split_once('|') {
        // Only a list of headers is cut off; any other `|` stays part of the link.
        Some((link, options)) if options.contains('=') => {
            // '+' means itself in a header, unlike in a form.
            let options = options.replace('+', "%2B");
            for (key, value) in url::form_urlencoded::parse(options.as_bytes()) {
                let name = match key.trim().to_ascii_lowercase().as_str() {
                    "user-agent" => "http-user-agent",
                    "referer" | "referrer" => "http-referrer",
                    "origin" => "http-origin",
                    _ => {
                        // Something only another player understands (cookies, DRM keys).
                        p.needs_headers = true;
                        continue;
                    }
                };
                p.header_hint(name, &value);
            }
            link.trim_end()
        }
        _ => line,
    };
    let url = ValidatedMediaUrl::parse(line).ok()?;
    let name = p
        .title
        .or(p.tvg_name)
        .or_else(|| p.tvg_id.clone())
        .or_else(|| url.url().host_str().and_then(clean_text))?;
    Some(PlaylistEntry {
        name,
        stream_url: url.as_str().to_string(),
        group: p.group.or(p.extgrp),
        logo_url: p.logo,
        tvg_id: p.tvg_id,
        needs_headers: p.needs_headers,
        headers: StreamHeaders::from_hints(
            p.user_agent.as_deref(),
            p.referer.as_deref(),
            p.origin.as_deref(),
        ),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn names(p: &ParsedPlaylist) -> Vec<&str> {
        p.channels.iter().map(|c| c.name.as_str()).collect()
    }

    #[test]
    fn parses_iptv_org_style_entries() {
        let p = parse_text(
            "#EXTM3U\r\n#EXTINF:-1 tvg-id=\"24News.in@SD\" tvg-logo=\"https://l.example/24.png\" group-title=\"News\",24 News (576p)\r\nhttps://s.example/24/index.m3u8\r\n",
        )
        .unwrap();
        assert_eq!(p.skipped, 0);
        let c = &p.channels[0];
        assert_eq!(c.name, "24 News (576p)");
        assert_eq!(c.stream_url, "https://s.example/24/index.m3u8");
        assert_eq!(c.group.as_deref(), Some("News"));
        assert_eq!(c.logo_url.as_deref(), Some("https://l.example/24.png"));
        assert_eq!(c.tvg_id.as_deref(), Some("24News.in@SD"));
        assert!(!c.needs_headers);
    }

    #[test]
    fn keeps_the_guide_links_of_the_header() {
        let p = parse_text(
            "#EXTM3U x-tvg-url=\"https://e.example/a.xml.gz, http://e.example/b.xml\" url-tvg=\"https://e.example/a.xml.gz\" m3u-autoload=1\n#EXTINF:-1,A\nhttps://s.example/a\n",
        )
        .unwrap();
        assert_eq!(
            p.guide_urls,
            ["https://e.example/a.xml.gz", "http://e.example/b.xml"]
        );
        let p = parse_text(
            "#EXTM3U:url-tvg=\"ftp://e.example/a\"\n#EXTINF:-1,A\nhttps://s.example/a\n",
        )
        .unwrap();
        assert!(p.guide_urls.is_empty());
    }

    #[test]
    fn headers_behind_the_link_become_request_headers() {
        let p = parse_text(
            "#EXTM3U\n#EXTINF:-1,A\nhttp://s.example/a.m3u8|User-Agent=Mozilla%2F5.0 (X11)+a&Referer=https%3A%2F%2Fr.example%2F\n#EXTINF:-1,B\nhttps://s.example/b|c.m3u8\n#EXTINF:-1,C\nhttps://s.example/c.m3u8|Cookie=x\n",
        )
        .unwrap();
        let a = &p.channels[0];
        assert_eq!(a.stream_url, "http://s.example/a.m3u8");
        assert_eq!(a.headers.user_agent(), Some("Mozilla/5.0 (X11)+a"));
        assert_eq!(a.headers.referer(), Some("https://r.example/"));
        assert!(a.needs_headers);
        assert_eq!(p.channels[1].stream_url, "https://s.example/b|c.m3u8");
        assert!(!p.channels[1].needs_headers);
        assert_eq!(p.channels[2].stream_url, "https://s.example/c.m3u8");
        assert!(p.channels[2].needs_headers && p.channels[2].headers.is_empty());
    }

    #[test]
    fn parses_fast_provider_style_entries_and_keeps_query_tokens() {
        let p = parse_text(
            "#EXTM3U url-tvg=\"https://e.example/all.xml.gz\"\n#EXTINF:-1 channel-id=\"a-us\" tvg-id=\"a\" tvg-chno=\"\" tvg-name=\"123GO!\" tvg-logo=\"https://l.example/a.png\" group-title=\"United States\",123GO!\nhttps://epg.example/parts/a/?X-Plex-Token=abc\n",
        )
        .unwrap();
        assert_eq!(names(&p), ["123GO!"]);
        assert_eq!(
            p.channels[0].stream_url,
            "https://epg.example/parts/a/?X-Plex-Token=abc"
        );
        assert_eq!(p.channels[0].group.as_deref(), Some("United States"));
    }

    #[test]
    fn commas_inside_quotes_and_title() {
        let p = parse_text(
            "#EXTM3U\n#EXTINF:-1 group-title=\"News, Weather\" tvg-name='Alt',Hello, World\nhttps://a.example/1.m3u8\n",
        )
        .unwrap();
        assert_eq!(p.channels[0].name, "Hello, World");
        assert_eq!(p.channels[0].group.as_deref(), Some("News, Weather"));
    }

    #[test]
    fn missing_and_malformed_extinf_metadata() {
        let p = parse_text(concat!(
            "#EXTM3U\n",
            "#EXTINF:-1 tvg-name=\"From Attr\" group-title=\"G\"\n", // no comma, no title
            "https://a.example/1.m3u8\n",
            "#EXTINF:-1 tvg-logo=\"javascript:alert(1)\" group-title=\"unterminated,Broken\n", // unclosed quote
            "https://a.example/2.m3u8\n",
            "#EXTINF\n", // nothing at all
            "https://host.example/3.m3u8\n",
            "#EXTINF:-1,\n", // empty title
            "https://empty.example/4.m3u8\n",
            "#EXTINF:abc garbage=,  Spaced   Name  \n",
            "https://a.example/5.m3u8\n",
        ))
        .unwrap();
        assert_eq!(
            names(&p),
            [
                "From Attr",
                "a.example",
                "host.example",
                "empty.example",
                "Spaced Name"
            ]
        );
        assert_eq!(p.channels[0].group.as_deref(), Some("G"));
        assert_eq!(p.channels[1].logo_url, None, "non-http logo dropped");
        assert_eq!(p.skipped, 0);
    }

    #[test]
    fn invalid_stream_entries_are_skipped_and_counted() {
        let p = parse_text(concat!(
            "#EXTM3U\n",
            "#EXTINF:-1,No URL\n",
            "#EXTINF:-1,SRT\n",
            "srt://102.89.119.176:4001\n",
            "#EXTINF:-1,RTMP\n",
            "rtmp://a.example/live\n",
            "#EXTINF:-1,Relative\n",
            "/path/only.m3u8\n",
            "#EXTINF:-1,No host\n",
            "http:///x.m3u8\n",
            "#EXTINF:-1,Good\n",
            "http://a.example/ok.m3u8\n",
            "#EXTINF:-1,Dangling\n",
        ))
        .unwrap();
        assert_eq!(names(&p), ["Good"]);
        assert_eq!(p.skipped, 6);
    }

    #[test]
    fn group_fallbacks_and_header_hints() {
        let p = parse_text(concat!(
            "#EXTM3U\n",
            "#EXTINF:-1 group-title=\"Entertainment;Family;General\",A\n",
            "https://a.example/a.m3u8\n",
            "#EXTGRP:Sports\n",
            "#EXTINF:-1,B\n",
            "#EXTVLCOPT:http-user-agent=Mozilla/5.0\n",
            "https://a.example/b.m3u8\n",
            "#EXTINF:-1 http-referrer=\"https://r.example/\",C\n",
            "https://a.example/c.m3u8\n",
            "#EXTINF:-1,D\n",
            "https://a.example/d.m3u8\n",
        ))
        .unwrap();
        assert_eq!(
            p.channels[0].group.as_deref(),
            Some("Entertainment, Family, General")
        );
        assert_eq!(p.channels[1].group.as_deref(), Some("Sports"));
        assert!(p.channels[1].needs_headers);
        assert!(p.channels[2].needs_headers);
        assert!(!p.channels[3].needs_headers, "hints do not leak forward");
        assert_eq!(p.channels[3].group, None, "EXTGRP does not leak forward");
    }

    /// DL-06: header hints are kept (validated), per entry, in both parsers.
    #[test]
    fn header_hints_are_captured_validated_and_not_carried_forward() {
        let text = concat!(
            "#EXTM3U\n",
            "#EXTINF:-1,A\n",
            "#EXTVLCOPT:http-user-agent=Agent/1.0 (X11)\n",
            "#EXTVLCOPT:http-referrer=https://site.example/watch\n",
            "#EXTVLCOPT:http-origin=https://site.example\n",
            "https://a.example/a.m3u8\n",
            "#EXTINF:-1 http-user-agent=\"Inline/2\" http-referer=\"https://r.example/\",B\n",
            "https://a.example/b.m3u8\n",
            "#EXTINF:-1,C\n",
            "#EXTVLCOPT:http-referrer=javascript:alert(1)\n",
            "#EXTVLCOPT:http-user-agent=bad\u{7}agent\n",
            "https://a.example/c.m3u8\n",
            "#EXTINF:-1,D\n",
            "https://a.example/d.m3u8\n",
            "#EXTINF:-1,E\n",
            "#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha\n",
            "https://a.example/e.m3u8\n",
        );
        let whole = parse_text(text).unwrap();
        let mut sp = StreamParser::new();
        for chunk in text.as_bytes().chunks(7) {
            sp.push(chunk);
        }
        let streamed = sp.finish().unwrap();
        assert_eq!(whole, streamed, "both parsers agree");
        let c = &whole.channels;
        assert_eq!(c[0].headers.user_agent(), Some("Agent/1.0 (X11)"));
        assert_eq!(c[0].headers.referer(), Some("https://site.example/watch"));
        assert_eq!(c[0].headers.origin(), Some("https://site.example"));
        assert_eq!(c[1].headers.user_agent(), Some("Inline/2"));
        assert_eq!(c[1].headers.referer(), Some("https://r.example/"));
        // Invalid values are dropped; the entry stays flagged.
        assert!(c[2].needs_headers);
        assert!(c[2].headers.is_empty());
        assert!(!c[3].needs_headers, "hints do not leak forward");
        assert!(c[3].headers.is_empty(), "headers do not leak forward");
        assert!(c[4].needs_headers, "DRM properties stay flag-only");
        assert!(c[4].headers.is_empty());
    }

    #[test]
    fn empty_playlists() {
        assert_eq!(parse_text("").unwrap(), ParsedPlaylist::default());
        assert_eq!(parse_text(" \r\n\t\n").unwrap(), ParsedPlaylist::default());
        assert_eq!(parse_text("#EXTM3U\n").unwrap(), ParsedPlaylist::default());
        let p = parse_text("#EXTM3U\n#EXTINF:-1,Only metadata\n").unwrap();
        assert!(p.channels.is_empty());
        assert_eq!(p.skipped, 1);
    }

    #[test]
    fn not_a_playlist() {
        for bad in [
            "<!DOCTYPE html><html><body>404</body></html>",
            "<?xml version=\"1.0\"?><tv></tv>",
            "{\"error\":\"not found\"}",
            "just some text\nhttps://a.example/x",
        ] {
            assert!(
                matches!(parse_text(bad), Err(CoreError::InvalidPlaylist { .. })),
                "{bad}"
            );
        }
        assert!(matches!(
            parse_m3u(b"#EXTM3U\n\0\0\x01binary"),
            Err(CoreError::InvalidPlaylist { .. })
        ));
    }

    #[test]
    fn headerless_extended_playlist_is_accepted() {
        let p = parse_text("#EXTINF:-1,A\nhttps://a.example/a.m3u8").unwrap();
        assert_eq!(names(&p), ["A"]);
    }

    #[test]
    fn utf8_and_line_ending_variants() {
        let body = "#EXTM3U\n#EXTINF:-1 group-title=\"വാർത്ത\",മനോരമ ന്യൂസ്\nhttps://a.example/m.m3u8\n#EXTINF:-1,Ünïcödé 📺\nhttps://a.example/u.m3u8\n";
        let expected = ["മനോരമ ന്യൂസ്", "Ünïcödé 📺"];
        for variant in [
            body.to_string(),
            body.replace('\n', "\r\n"),
            body.replace('\n', "\r"),
            format!("\u{FEFF}{body}"),
        ] {
            let p = parse_m3u(variant.as_bytes()).unwrap();
            assert_eq!(names(&p), expected, "{variant:?}");
            assert_eq!(p.channels[0].group.as_deref(), Some("വാർത്ത"));
        }
        // UTF-16 LE and BE with BOM.
        let mut le = vec![0xFF, 0xFE];
        le.extend(body.encode_utf16().flat_map(u16::to_le_bytes));
        assert_eq!(names(&parse_m3u(&le).unwrap()), expected);
        let mut be = vec![0xFE, 0xFF];
        be.extend(body.encode_utf16().flat_map(u16::to_be_bytes));
        assert_eq!(names(&parse_m3u(&be).unwrap()), expected);
        // Invalid UTF-8 is replaced, not fatal.
        let mut bad = b"#EXTM3U\n#EXTINF:-1,Bad \xFF\xFE name\n".to_vec();
        bad.extend_from_slice(b"https://a.example/b.m3u8\n");
        assert_eq!(
            parse_m3u(&bad).unwrap().channels[0].name,
            "Bad \u{FFFD}\u{FFFD} name"
        );
    }

    #[test]
    fn strings_are_bounded_and_control_chars_removed() {
        let long = "x".repeat(10_000);
        let p = parse_text(&format!(
            "#EXTM3U\n#EXTINF:-1 group-title=\"{long}\",A\u{7}B\u{1b}[31m\nhttps://a.example/a.m3u8\n"
        ))
        .unwrap();
        assert_eq!(p.channels[0].name, "AB[31m");
        assert_eq!(
            p.channels[0].group.as_ref().unwrap().chars().count(),
            MAX_TEXT
        );
        let huge_url = format!("https://a.example/{}", "a".repeat(MAX_URL));
        let p = parse_text(&format!("#EXTM3U\n#EXTINF:-1,A\n{huge_url}\n")).unwrap();
        assert!(p.channels.is_empty());
        assert_eq!(p.skipped, 1);
    }

    #[test]
    fn arbitrary_bytes_never_panic() {
        // Deterministic pseudo-random fuzz over structural characters.
        let alphabet: &[u8] = b"#EXTINF:M3U,=\"' \r\n-1abchttps://\xFF\xC3\xA9;";
        let mut seed: u64 = 0x2545_F491_4F6C_DD1D;
        for _ in 0..2_000 {
            let len = (seed % 300) as usize;
            let mut buf = Vec::with_capacity(len);
            for _ in 0..len {
                seed ^= seed << 13;
                seed ^= seed >> 7;
                seed ^= seed << 17;
                buf.push(alphabet[(seed % alphabet.len() as u64) as usize]);
            }
            let _ = parse_m3u(&buf);
        }
    }

    use std::fmt::Write as _;

    struct XorShift64(u64);

    impl XorShift64 {
        fn new(seed: u64) -> Self {
            Self(if seed == 0 {
                0x5EED_5EED_CAFE_BABE
            } else {
                seed
            })
        }

        fn next_u64(&mut self) -> u64 {
            let mut x = self.0;
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            self.0 = x;
            x
        }

        fn next_in_range(&mut self, min: usize, max: usize) -> usize {
            let span = max - min + 1;
            min + (self.next_u64() as usize % span)
        }
    }

    fn stream(bytes: &[u8], sizes: &mut dyn FnMut() -> usize) -> Result<ParsedPlaylist> {
        let mut parser = StreamParser::new();
        let mut offset = 0;
        while offset < bytes.len() {
            let size = sizes().max(1);
            let end = (offset + size).min(bytes.len());
            parser.push(&bytes[offset..end]);
            offset = end;
        }
        parser.finish()
    }

    fn assert_same(bytes: &[u8]) {
        let expected = parse_m3u(bytes);
        let check = |actual: Result<ParsedPlaylist>, desc: &str| match (&expected, &actual) {
            (Ok(exp), Ok(act)) => {
                assert_eq!(exp, act, "mismatch in {desc}");
            }
            (Err(exp), Err(act)) => {
                assert_eq!(exp.to_string(), act.to_string(), "error mismatch in {desc}");
            }
            (exp, act) => {
                panic!("mismatch in {desc}: expected {exp:?}, got {act:?}");
            }
        };

        // all-at-once
        {
            let mut parser = StreamParser::new();
            parser.push(bytes);
            check(parser.finish(), "all-at-once");
        }

        // Fixed chunk sizes: 1, 2, 3, 7, 13, 64, 4096
        for &chunk_size in &[1, 2, 3, 7, 13, 64, 4096] {
            let sz = chunk_size;
            let res = stream(bytes, &mut || sz);
            check(res, &format!("chunk size {chunk_size}"));
        }

        // 20 random chunkings (sizes 1..=97) with different seeds
        for seed in 1..=20u64 {
            let mut rng = XorShift64::new(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15));
            let res = stream(bytes, &mut || rng.next_in_range(1, 97));
            check(res, &format!("random seed {seed}"));
        }
    }

    fn make_playlist(n: usize) -> Vec<u8> {
        let mut out = String::with_capacity(n * 35);
        out.push_str("#EXTM3U\n");
        for i in 0..n {
            let _ = writeln!(out, "#EXTINF:-1,Ch{i}\nhttps://a.example/{i}.m3u8");
        }
        out.into_bytes()
    }

    #[test]
    fn stream_matches_existing_tests_corpus() {
        let corpus: &[&[u8]] = &[
            b"#EXTM3U\r\n#EXTINF:-1 tvg-id=\"24News.in@SD\" tvg-logo=\"https://l.example/24.png\" group-title=\"News\",24 News (576p)\r\nhttps://s.example/24/index.m3u8\r\n",
            b"#EXTM3U url-tvg=\"https://e.example/all.xml.gz\"\n#EXTINF:-1 channel-id=\"a-us\" tvg-id=\"a\" tvg-chno=\"\" tvg-name=\"123GO!\" tvg-logo=\"https://l.example/a.png\" group-title=\"United States\",123GO!\nhttps://epg.example/parts/a/?X-Plex-Token=abc\n",
            b"#EXTM3U\n#EXTINF:-1 group-title=\"News, Weather\" tvg-name='Alt',Hello, World\nhttps://a.example/1.m3u8\n",
            concat!(
                "#EXTM3U\n",
                "#EXTINF:-1 tvg-name=\"From Attr\" group-title=\"G\"\n",
                "https://a.example/1.m3u8\n",
                "#EXTINF:-1 tvg-logo=\"javascript:alert(1)\" group-title=\"unterminated,Broken\n",
                "https://a.example/2.m3u8\n",
                "#EXTINF\n",
                "https://host.example/3.m3u8\n",
                "#EXTINF:-1,\n",
                "https://empty.example/4.m3u8\n",
                "#EXTINF:abc garbage=,  Spaced   Name  \n",
                "https://a.example/5.m3u8\n",
            ).as_bytes(),
            concat!(
                "#EXTM3U\n",
                "#EXTINF:-1,No URL\n",
                "#EXTINF:-1,SRT\n",
                "srt://102.89.119.176:4001\n",
                "#EXTINF:-1,RTMP\n",
                "rtmp://a.example/live\n",
                "#EXTINF:-1,Relative\n",
                "/path/only.m3u8\n",
                "#EXTINF:-1,No host\n",
                "http:///x.m3u8\n",
                "#EXTINF:-1,Good\n",
                "http://a.example/ok.m3u8\n",
                "#EXTINF:-1,Dangling\n",
            ).as_bytes(),
            concat!(
                "#EXTM3U\n",
                "#EXTINF:-1 group-title=\"Entertainment;Family;General\",A\n",
                "https://a.example/a.m3u8\n",
                "#EXTGRP:Sports\n",
                "#EXTINF:-1,B\n",
                "#EXTVLCOPT:http-user-agent=Mozilla/5.0\n",
                "https://a.example/b.m3u8\n",
                "#EXTINF:-1 http-referrer=\"https://r.example/\",C\n",
                "https://a.example/c.m3u8\n",
                "#EXTINF:-1,D\n",
                "https://a.example/d.m3u8\n",
            ).as_bytes(),
            b"",
            b" \r\n\t\n",
            b"#EXTM3U\n",
            b"#EXTM3U\n#EXTINF:-1,Only metadata\n",
            b"<!DOCTYPE html><html><body>404</body></html>",
            b"<?xml version=\"1.0\"?><tv></tv>",
            b"{\"error\":\"not found\"}",
            b"just some text\nhttps://a.example/x",
            b"#EXTM3U\n\0\0\x01binary",
            b"#EXTINF:-1,A\nhttps://a.example/a.m3u8",
            "#EXTM3U\n#EXTINF:-1 group-title=\"വാർത്ത\",മനോരമ ന്യൂസ്\nhttps://a.example/m.m3u8\n#EXTINF:-1,Ünïcödé 📺\nhttps://a.example/u.m3u8\n".as_bytes(),
        ];
        for entry in corpus {
            assert_same(entry);
        }
    }

    #[test]
    fn stream_bounded_strings_and_huge_url() {
        let long = "x".repeat(10_000);
        let s = format!("#EXTM3U\n#EXTINF:-1 group-title=\"{long}\",A\u{7}B\u{1b}[31m\nhttps://a.example/a.m3u8\n");
        assert_same(s.as_bytes());

        let huge_url = format!("https://a.example/{}", "a".repeat(MAX_URL));
        let s2 = format!("#EXTM3U\n#EXTINF:-1,A\n{huge_url}\n");
        assert_same(s2.as_bytes());
    }

    #[test]
    fn stream_large_playlists_50k_and_60k() {
        let list50k = make_playlist(50_000);
        assert_same(&list50k);

        let list60k = make_playlist(60_000);
        assert_same(&list60k);
    }

    #[test]
    fn stream_utf16_and_surrogates() {
        // UTF-8 with BOM
        let utf8_bom = b"\xEF\xBB\xBF#EXTM3U\n#EXTINF:-1,Ch1\nhttps://a.example/1\n";
        assert_same(utf8_bom);

        // UTF-16LE and UTF-16BE with non-BMP char (😀 surrogate pair)
        let body = "#EXTM3U\n#EXTINF:-1,Channel 😀\nhttps://a.example/1.m3u8\n";
        let mut le = vec![0xFF, 0xFE];
        le.extend(body.encode_utf16().flat_map(u16::to_le_bytes));
        assert_same(&le);

        let mut be = vec![0xFE, 0xFF];
        be.extend(body.encode_utf16().flat_map(u16::to_be_bytes));
        assert_same(&be);

        // Odd trailing byte
        let mut le_odd = le.clone();
        le_odd.push(0x55);
        assert_same(&le_odd);

        let mut be_odd = be.clone();
        be_odd.push(0xAA);
        assert_same(&be_odd);

        // Lone surrogate
        let mut le_lone = vec![0xFF, 0xFE];
        le_lone.extend(
            "#EXTM3U\n#EXTINF:-1,Lone "
                .encode_utf16()
                .flat_map(u16::to_le_bytes),
        );
        le_lone.extend(u16::to_le_bytes(0xD800));
        le_lone.extend(
            "\nhttps://a.example/lone.m3u8\n"
                .encode_utf16()
                .flat_map(u16::to_le_bytes),
        );
        assert_same(&le_lone);

        let mut be_lone = vec![0xFE, 0xFF];
        be_lone.extend(
            "#EXTM3U\n#EXTINF:-1,Lone "
                .encode_utf16()
                .flat_map(u16::to_be_bytes),
        );
        be_lone.extend(u16::to_be_bytes(0xD800));
        be_lone.extend(
            "\nhttps://a.example/lone.m3u8\n"
                .encode_utf16()
                .flat_map(u16::to_be_bytes),
        );
        assert_same(&be_lone);
    }

    #[test]
    fn stream_invalid_utf8() {
        // 0xFF alone
        assert_same(b"\xFF");
        assert_same(b"#EXTM3U\n\xFF\n");

        // truncated 3-byte sequence at very end
        let trunc = b"#EXTM3U\n#EXTINF:-1,Euro\nhttps://a.example/1\n#EXTINF:-1,Trunc \xE2\x82";
        assert_same(trunc);

        // 4-byte sequence split by chunking (📺 is \xF0\x9F\x93\xBA)
        let emoji = b"#EXTM3U\n#EXTINF:-1,TV \xF0\x9F\x93\xBA\nhttps://a.example/tv.m3u8\n";
        assert_same(emoji);

        // 0xC0 0x80 (overlong null)
        let overlong = b"#EXTM3U\n#EXTINF:-1,Over\xC0\x80Long\nhttps://a.example/over.m3u8\n";
        assert_same(overlong);

        // mixed with valid lines
        let mixed = b"#EXTM3U\n#EXTINF:-1,Good 1\nhttps://a.example/1.m3u8\n#EXTINF:-1,Bad \xFF\xFE\nhttps://a.example/2.m3u8\n#EXTINF:-1,Good 2\nhttps://a.example/3.m3u8\n";
        assert_same(mixed);
    }

    #[test]
    fn stream_line_endings() {
        let base = "#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/1.m3u8\n#EXTINF:-1,B\nhttps://a.example/2.m3u8\n";
        assert_same(base.as_bytes());

        let crlf = base.replace('\n', "\r\n");
        assert_same(crlf.as_bytes());

        let cr = base.replace('\n', "\r");
        assert_same(cr.as_bytes());

        let mixed = "#EXTM3U\r#EXTINF:-1,A\r\nhttps://a.example/1.m3u8\n#EXTINF:-1,B\rhttps://a.example/2.m3u8\r\n";
        assert_same(mixed.as_bytes());

        let no_end = "#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/1.m3u8";
        assert_same(no_end.as_bytes());
    }

    #[test]
    fn stream_header_and_error_priorities() {
        // \0 in the middle
        let binary = b"#EXTM3U\n#EXTINF:-1,Valid\nhttps://a.example/1.m3u8\n\0\n#EXTINF:-1,After\nhttps://a.example/2.m3u8\n";
        assert_same(binary);

        // first line <html>
        let html1 = b"<!DOCTYPE html><html><body>Error</body></html>";
        assert_same(html1);
        let html2 = b"<html>\n#EXTINF:-1,A\nhttps://a.example/1.m3u8\n";
        assert_same(html2);

        // no header with #EXTINF later
        let no_header_with_extinf =
            b"Some initial comment\n#EXTINF:-1,A\nhttps://a.example/1.m3u8\n";
        assert_same(no_header_with_extinf);

        // no header without #EXTINF
        let urls_only = b"https://a.example/1.m3u8\nhttps://a.example/2.m3u8\n";
        assert_same(urls_only);

        // empty, whitespace, header only
        assert_same(b"");
        assert_same(b"   \r\n\t\r\n   ");
        assert_same(b"#EXTM3U\n");
        assert_same(b"#EXTM3U\r\n");
        assert_same(b"#EXTM3U");
    }

    #[test]
    fn stream_directives_and_carry_rules() {
        // EXTVLCOPT
        let vlc = b"#EXTM3U\n#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=CustomAgent\nhttps://a.example/1.m3u8\n";
        assert_same(vlc);

        // KODIPROP
        let kodi = b"#EXTM3U\n#EXTINF:-1,A\n#KODIPROP:inputstream.adaptive.manifest_type=hls\nhttps://a.example/1.m3u8\n";
        assert_same(kodi);

        // EXTGRP
        let grp = b"#EXTM3U\n#EXTGRP:Sports\n#EXTINF:-1,A\nhttps://a.example/1.m3u8\n";
        assert_same(grp);

        // EXTINF without URL (carry rules)
        let carry = b"#EXTM3U\n#EXTGRP:Sports\n#EXTINF:-1,Abandoned\n#EXTINF:-1,Actual\nhttps://a.example/1.m3u8\n";
        assert_same(carry);

        // double EXTINF
        let double = b"#EXTM3U\n#EXTINF:-1,First\n#EXTINF:-1,Second\nhttps://a.example/1.m3u8\n";
        assert_same(double);
    }

    #[test]
    fn stream_parser_reports_channels_progressively() {
        let mut parser = StreamParser::new();
        assert_eq!(parser.channels(), 0);
        parser.push(b"#EXTM3U\n");
        assert_eq!(parser.channels(), 0);
        parser.push(b"#EXTINF:-1,Channel 1\n");
        assert_eq!(parser.channels(), 0);
        parser.push(b"https://a.example/1.m3u8\n");
        assert_eq!(parser.channels(), 1);
        parser.push(b"#EXTINF:-1,Channel 2\n");
        assert_eq!(parser.channels(), 1);
        parser.push(b"https://a.example/2.m3u8\n");
        assert_eq!(parser.channels(), 2);
        let p = parser.finish().unwrap();
        assert_eq!(p.channels.len(), 2);
    }

    #[test]
    fn stream_parser_bounded_memory_for_utf8() {
        let mut list = String::from("#EXTM3U\n");
        for i in 0..50_000 {
            let _ = writeln!(list, "#EXTINF:-1,Channel {i}\nhttps://a.example/{i}.m3u8");
        }
        let bytes = list.as_bytes();
        let mut parser = StreamParser::new();
        let chunk_size = 4096;
        for chunk in bytes.chunks(chunk_size) {
            parser.push(chunk);
            assert!(
                parser.pending_len() < 64 * 1024,
                "pending_len {} exceeded 64 KiB",
                parser.pending_len()
            );
        }
        let p = parser.finish().unwrap();
        assert_eq!(p.channels.len(), 50_000);
    }
}
