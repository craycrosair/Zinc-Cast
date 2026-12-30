//! A TV for the emulator, run from its shell: it fetches and "plays" what it is given in real time
//! and writes down every moment it had nothing to play. Standard library only:
//! `rustc -O --target x86_64-unknown-linux-musl pretend_tv.rs`
//!
//! `pretend_tv IP PORT SECONDS,SECONDS... BYTES_PER_SECOND`: the lengths of the videos it will be given,
//! where they aren't told with them, and the rate of a relayed stream, which has no size. With a fifth
//! word it also writes down every command and question, every request for the video, and a sum over
//! the bytes of a video that was loaded in one go.
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};
use std::thread::sleep;
use std::time::{Duration, Instant};

/// What a TV keeps ready.
const AHEAD: f64 = 12.0;
const UDN: &str = "uuid:7a1e0000-0000-4000-8000-000000000001";

#[derive(Default)]
struct Tv {
    url: String,
    state: &'static str,
    /// Seconds into the video.
    at: f64,
    length: f64,
    /// Seconds loaded up to.
    loaded: f64,
    /// Everything up to the end is there.
    all: bool,
    /// Counts up whenever loading has to begin somewhere else.
    turn: u64,
    started: bool,
    stalls: u32,
    stalled: f64,
    bytes: u64,
    connections: u32,
    broken: u32,
    films: u32,
    volume: u8,
    /// Writes down what it is told and what it asks for.
    talks: bool,
}

/// FNV-1a: tells whether a file arrived as it is.
const SUM: u64 = 0xcbf2_9ce4_8422_2325;
fn sum(so_far: u64, bytes: &[u8]) -> u64 {
    bytes.iter().fold(so_far, |h, b| (h ^ u64::from(*b)).wrapping_mul(0x0000_0100_0000_01b3))
}

fn between<'a>(s: &'a str, a: &str, b: &str) -> Option<&'a str> {
    let i = s.find(a)? + a.len();
    Some(&s[i..i + s[i..].find(b)?])
}

fn seconds(hms: &str) -> f64 {
    hms.split(':').fold(0.0, |t, p| t * 60.0 + p.parse::<f64>().unwrap_or(0.0))
}

fn hms(t: f64) -> String {
    let t = t as u64;
    format!("{}:{:02}:{:02}", t / 3600, t / 60 % 60, t % 60)
}

fn text(s: &str) -> String {
    s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}

type Shared = Arc<Mutex<Tv>>;

/// Loads the video from where it is needed, as a TV does: no more than [`AHEAD`] at a time.
fn load(tv: &Shared, rate: f64) {
    loop {
        let (url, turn, from) = {
            let t = tv.lock().unwrap();
            if t.url.is_empty() || t.all || t.state == "STOPPED" {
                drop(t);
                sleep(Duration::from_millis(20));
                continue;
            }
            (t.url.clone(), t.turn, t.loaded)
        };
        tv.lock().unwrap().connections += 1;
        if let Err(e) = fetch(tv, &url, turn, from, rate) {
            let mut t = tv.lock().unwrap();
            if t.turn == turn {
                t.broken += 1;
                println!("connection broken at {:.1} s: {e}", t.loaded);
                drop(t);
                sleep(Duration::from_millis(500));
            }
        }
    }
}

fn fetch(tv: &Shared, url: &str, turn: u64, from: f64, rate: f64) -> std::io::Result<()> {
    let bad = |m: &str| std::io::Error::new(std::io::ErrorKind::Other, m.to_string());
    let rest = url.strip_prefix("http://").ok_or_else(|| bad("not http"))?;
    let (host, path) = rest.split_once('/').unwrap_or((rest, ""));
    let ask = |method: &str, first: u64| -> std::io::Result<(BufReader<TcpStream>, u16, Option<u64>)> {
        let s = TcpStream::connect(host)?;
        s.set_read_timeout(Some(Duration::from_secs(30)))?;
        let mut w = s.try_clone()?;
        write!(w, "{method} /{path} HTTP/1.1\r\nHost: {host}\r\nRange: bytes={first}-\r\nConnection: close\r\n\r\n")?;
        let mut r = BufReader::with_capacity(256 * 1024, s);
        let mut line = String::new();
        r.read_line(&mut line)?;
        let status = line.split(' ').nth(1).and_then(|x| x.parse().ok()).unwrap_or(0);
        let mut size = None;
        loop {
            line.clear();
            r.read_line(&mut line)?;
            let l = line.trim().to_ascii_lowercase();
            if l.is_empty() {
                break;
            }
            if let Some(v) = l.strip_prefix("content-range:") {
                size = v.rsplit('/').next().and_then(|x| x.trim().parse().ok());
            } else if let (Some(v), None) = (l.strip_prefix("content-length:"), size) {
                size = v.trim().parse().ok();
            }
        }
        Ok((r, status, size))
    };
    let length = tv.lock().unwrap().length;
    let mut first = 0;
    if from > 0.0 {
        if let (_, 200 | 206, Some(size)) = ask("HEAD", 0)? {
            first = (size as f64 * from / length) as u64;
        }
    }
    let (mut r, status, size) = ask("GET", first)?;
    if status != 200 && status != 206 {
        return Err(bad(&format!("status {status}")));
    }
    let per_second = size.map_or(rate, |s| s as f64 / length);
    let mut buf = vec![0; 64 * 1024];
    let mut got = 0u64;
    let talks = tv.lock().unwrap().talks;
    let mut total = SUM;
    // What arrived, to look at afterwards.
    let mut kept = (talks && first == 0).then(|| std::fs::File::create(format!("/data/local/tmp/got_{}.mp4", tv.lock().unwrap().films)).ok()).flatten();
    if talks {
        println!("asks for bytes from {first}: status {status}, size {size:?}");
    }
    loop {
        {
            let t = tv.lock().unwrap();
            if t.turn != turn {
                return Ok(());
            }
            if t.loaded - t.at > AHEAD {
                drop(t);
                sleep(Duration::from_millis(20));
                continue;
            }
        }
        let n = r.read(&mut buf)?;
        if talks {
            total = sum(total, &buf[..n]);
            if let Some(f) = &mut kept {
                f.write_all(&buf[..n])?;
            }
        }
        let mut t = tv.lock().unwrap();
        if t.turn != turn {
            return Ok(());
        }
        if n == 0 {
            if size.is_some_and(|s| first + got < s) {
                return Err(bad("ended too early"));
            }
            t.all = true;
            println!("loaded to the end, {:.1} s", t.loaded);
            if talks && first == 0 {
                println!("sum of video {} is {total:016x}", t.films);
            }
            return Ok(());
        }
        got += n as u64;
        t.bytes += n as u64;
        t.loaded = (first + got) as f64 / per_second;
    }
}

fn play(tv: &Shared) {
    let mut last = Instant::now();
    loop {
        sleep(Duration::from_millis(50));
        let step = last.elapsed().as_secs_f64();
        last = Instant::now();
        let mut t = tv.lock().unwrap();
        if t.state != "PLAYING" && t.state != "TRANSITIONING" {
            continue;
        }
        let ready = t.loaded - t.at;
        if !t.started {
            if ready >= 1.0 || t.all {
                t.started = true;
                t.state = "PLAYING";
            }
        } else if ready > 0.0 {
            t.at += step.min(ready);
        } else if t.all {
            println!("finished at {:.1} s", t.at);
            t.state = "STOPPED";
        } else {
            if t.state == "PLAYING" {
                t.stalls += 1;
                println!("nothing to play at {:.1} s", t.at);
                t.started = false;
                t.state = "TRANSITIONING";
            }
            continue;
        }
        if t.state == "TRANSITIONING" {
            t.stalled += step;
        }
    }
}

fn answer(mut s: TcpStream, tv: &Shared, lengths: &[f64]) -> std::io::Result<()> {
    let mut r = BufReader::new(s.try_clone()?);
    let mut first = String::new();
    r.read_line(&mut first)?;
    let (mut len, mut action) = (0usize, String::new());
    loop {
        let mut l = String::new();
        r.read_line(&mut l)?;
        let low = l.to_ascii_lowercase();
        if l.trim().is_empty() {
            break;
        }
        if let Some(v) = low.strip_prefix("content-length:") {
            len = v.trim().parse().unwrap_or(0);
        }
        if low.starts_with("soapaction:") {
            action = l.trim().trim_end_matches('"').rsplit('#').next().unwrap_or("").to_string();
        }
    }
    let mut body = vec![0; len];
    r.read_exact(&mut body)?;
    let body = String::from_utf8_lossy(&body).to_string();
    let mut send = |status: &str, b: &str| write!(s, "HTTP/1.1 {status}\r\nContent-Type: text/xml\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{b}", b.len());
    if first.starts_with("GET /desc.xml") {
        let services: String = [("AVTransport", "avt"), ("RenderingControl", "rc"), ("ConnectionManager", "cm")].iter().map(|(n, p)| format!(
            "<service><serviceType>urn:schemas-upnp-org:service:{n}:1</serviceType><serviceId>urn:upnp-org:serviceId:{n}</serviceId><SCPDURL>/{p}.xml</SCPDURL><controlURL>/{p}</controlURL><eventSubURL>/{p}/events</eventSubURL></service>")).collect();
        return send("200 OK", &format!("<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Pretend TV</friendlyName><manufacturer>LG Electronics</manufacturer><modelName>Pretend</modelName><UDN>{UDN}</UDN><serviceList>{services}</serviceList></device></root>"));
    }
    if !first.starts_with("POST") {
        return send("404 Not Found", "");
    }
    sleep(Duration::from_millis(20));
    let mut t = tv.lock().unwrap();
    if t.talks && action.starts_with("Get") {
        let since = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap();
        println!("asked {action} on {:.3}", since.as_secs_f64());
    }
    if t.talks && !action.starts_with("Get") {
        println!("told {action} at {:.1} s of video {}, {}", t.at, t.films, t.state);
        if action == "SetAVTransportURI" {
            println!("details {}", text(between(&body, "<CurrentURIMetaData>", "</CurrentURIMetaData>").unwrap_or("")));
        }
    }
    let inner = match action.as_str() {
        "SetAVTransportURI" => {
            let meta = text(between(&body, "<CurrentURIMetaData>", "</CurrentURIMetaData>").unwrap_or(""));
            t.url = text(between(&body, "<CurrentURI>", "</CurrentURI>").unwrap_or(""));
            t.turn += 1;
            t.films += 1;
            let known = lengths[(t.films as usize - 1).min(lengths.len() - 1)];
            t.length = between(&meta, "duration=\"", "\"").map_or(known, seconds);
            (t.at, t.loaded, t.all, t.started, t.state) = (0.0, 0.0, false, false, "STOPPED");
            println!("given video {} of {:.0} s", t.films, t.length);
            String::new()
        }
        "Play" => {
            t.state = if t.started { "PLAYING" } else { "TRANSITIONING" };
            String::new()
        }
        "Pause" => { t.state = "PAUSED_PLAYBACK"; String::new() }
        "Stop" => { t.state = "STOPPED"; t.turn += 1; t.url.clear(); println!("stopped"); String::new() }
        "Seek" => {
            t.at = seconds(between(&body, "<Target>", "</Target>").unwrap_or("0"));
            (t.loaded, t.all, t.started) = (t.at, false, false);
            t.state = "TRANSITIONING";
            t.turn += 1;
            println!("skipped to {:.0} s", t.at);
            String::new()
        }
        "GetTransportInfo" => format!("<CurrentTransportState>{}</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>", t.state),
        "GetPositionInfo" => format!("<Track>1</Track><TrackDuration>{}</TrackDuration><RelTime>{}</RelTime>", hms(t.length), hms(t.at)),
        "GetVolume" => format!("<CurrentVolume>{}</CurrentVolume>", t.volume),
        "SetVolume" => { t.volume = between(&body, "<DesiredVolume>", "<").and_then(|v| v.parse().ok()).unwrap_or(0); String::new() }
        "GetMute" => "<CurrentMute>0</CurrentMute>".into(),
        "GetProtocolInfo" => "<Source></Source><Sink>http-get:*:video/mp4:*,http-get:*:video/mpeg:*,http-get:*:video/x-matroska:*</Sink>".into(),
        _ => { drop(t); return send("500 Internal Server Error", ""); }
    };
    drop(t);
    send("200 OK", &format!("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:{action}Response xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">{inner}</u:{action}Response></s:Body></s:Envelope>"))
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let lengths: Vec<f64> = a[3].split(',').map(|x| x.parse().unwrap()).collect();
    let rate: f64 = a[4].parse().unwrap();
    let tv: Shared = Arc::new(Mutex::new(Tv { state: "STOPPED", volume: 20, length: 1.0, talks: a.len() > 5, ..Tv::default() }));
    let listener = TcpListener::bind(format!("{}:{}", a[1], a[2])).expect("address");
    println!("ready");
    let t = tv.clone();
    std::thread::spawn(move || load(&t, rate));
    let t = tv.clone();
    std::thread::spawn(move || play(&t));
    let t = tv.clone();
    std::thread::spawn(move || {
        let start = Instant::now();
        loop {
            sleep(Duration::from_secs(1));
            let t = t.lock().unwrap();
            println!("status time={} film={} state={} at={:.1} ready={:.1} stalls={} stalled={:.1} connections={} broken={} megabytes={}",
                start.elapsed().as_secs(), t.films, t.state, t.at, t.loaded - t.at, t.stalls, t.stalled, t.connections, t.broken, t.bytes >> 20);
        }
    });
    for s in listener.incoming().flatten() {
        let (t, l) = (tv.clone(), lengths.clone());
        std::thread::spawn(move || { let _ = answer(s, &t, &l); });
    }
}
