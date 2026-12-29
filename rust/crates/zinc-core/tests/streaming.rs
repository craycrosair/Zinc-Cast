//! How well a TV is fed: waiting times of a scripted TV that buffers twelve seconds, behind sources
//! that answer slowly or unevenly. Time runs twenty times as fast. Run by hand, like `latency`:
//! `cargo test -p zinc-core --release --test streaming -- --ignored --nocapture --test-threads 1`

use std::fs::File;
use std::io::Write as _;
use std::net::Ipv4Addr;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio_util::sync::CancellationToken;
use url::Url;
use zinc_core::cast::BoxFuture;
use zinc_core::relay::{ByteRange, ChunkSource, Fetch};
use zinc_core::serve::MediaServer;
use zinc_core::Result;

/// One second of the video takes this long here.
const SECOND: Duration = Duration::from_millis(50);
/// Bytes in a second of the video: 8 Mbit/s.
const RATE: usize = 1_000_000;
const SEGMENT: usize = 6;
const SEGMENTS: usize = 40;

fn media(d: Duration) -> f64 {
    d.as_secs_f64() / SECOND.as_secs_f64()
}

fn real(seconds: f64) -> Duration {
    SECOND.mul_f64(seconds)
}

/// A web server on a home connection.
struct Net {
    began: Instant,
    /// Seconds until it answers.
    wait: f64,
    /// Speed at a time, as a multiple of the video's own rate.
    speed: fn(f64) -> f64,
    requests: AtomicUsize,
}

impl Net {
    fn new(wait: f64, speed: fn(f64) -> f64) -> Arc<Self> {
        Arc::new(Self {
            began: Instant::now(),
            wait,
            speed,
            requests: AtomicUsize::new(0),
        })
    }
}

struct Body {
    left: usize,
    began: Instant,
    speed: fn(f64) -> f64,
}

impl ChunkSource for Body {
    fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>> {
        Box::pin(async move {
            if self.left == 0 {
                return Ok(None);
            }
            let n = self.left.min(188 * 2_500);
            let speed = (self.speed)(media(self.began.elapsed()));
            tokio::time::sleep(real(n as f64 / RATE as f64 / speed)).await;
            self.left -= n;
            Ok(Some(vec![0x47; n]))
        })
    }
}

impl Fetch for Net {
    fn fetch<'a>(
        &'a self,
        url: &'a Url,
        _: u64,
        _: Duration,
    ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
        Box::pin(async move {
            let mut l = format!("#EXTM3U\n#EXT-X-TARGETDURATION:{SEGMENT}\n");
            for i in 0..SEGMENTS {
                l += &format!("#EXTINF:{SEGMENT},\n{i}.ts\n");
            }
            l += "#EXT-X-ENDLIST\n";
            Ok((l.into_bytes(), url.clone()))
        })
    }

    fn open_stream<'a>(
        &'a self,
        _: &'a Url,
        range: Option<ByteRange>,
        _: Duration,
    ) -> BoxFuture<'a, Result<Box<dyn ChunkSource + 'a>>> {
        Box::pin(async move {
            self.requests.fetch_add(1, Ordering::SeqCst);
            tokio::time::sleep(real(self.wait)).await;
            let skip = range.map_or(0, |r| r.offset as usize);
            Ok(Box::new(Body {
                left: SEGMENT * RATE - skip,
                began: self.began,
                speed: self.speed,
            }) as Box<dyn ChunkSource + 'a>)
        })
    }
}

async fn get(url: &str) -> TcpStream {
    let u = Url::parse(url).unwrap();
    let mut s = TcpStream::connect(("127.0.0.1", u.port().unwrap()))
        .await
        .unwrap();
    s.write_all(format!("GET {} HTTP/1.1\r\nHost: x\r\n\r\n", u.path()).as_bytes())
        .await
        .unwrap();
    let (mut head, mut b) = (vec![], [0u8; 1]);
    while !head.ends_with(b"\r\n\r\n") {
        s.read_exact(&mut b).await.unwrap();
        head.push(b[0]);
    }
    s
}

/// Plays `seconds` of the video. Returns the wait for the first picture, how often it stopped to
/// load, and for how long; all in seconds of the video.
async fn watch(url: &str, seconds: f64) -> (f64, usize, f64) {
    const BUFFER: f64 = 12.0;
    let asked = Instant::now();
    let mut s = get(url).await;
    let mut chunk = vec![0u8; 256 * 1024];
    let (mut got, mut played, mut last) = (0.0f64, 0.0f64, Instant::now());
    let (mut playing, mut first, mut stops, mut waited) = (false, None, 0, 0.0);
    while played < seconds {
        let room = got - played < BUFFER;
        let tick = tokio::time::sleep(Duration::from_millis(2));
        tokio::select! {
            r = s.read(&mut chunk), if room => match r {
                Ok(n) if n > 0 => got += n as f64 / RATE as f64,
                _ => break,
            },
            () = tick => {}
        }
        let run = media(last.elapsed());
        last = Instant::now();
        if playing {
            played += run;
            if played >= got {
                played = got;
                playing = false;
                stops += 1;
            }
        } else {
            if first.is_some() {
                waited += run;
            }
            if got - played >= 2.0 {
                playing = true;
                first.get_or_insert_with(|| media(asked.elapsed()));
            }
        }
    }
    (first.unwrap_or(f64::NAN), stops, waited)
}

async fn share(net: &Arc<Net>) -> (MediaServer, String) {
    let server = MediaServer::new(CancellationToken::new(), true);
    let source = Url::parse("https://s.example/v/index.m3u8").unwrap();
    let found = zinc_core::relay::resolve(&**net, &source, &Default::default())
        .await
        .unwrap();
    let lo = Ipv4Addr::LOCALHOST;
    let url = server
        .share_live(
            &tokio::runtime::Handle::current(),
            source,
            net.clone(),
            Some(Arc::new(found)),
            Default::default(),
            Duration::ZERO,
            lo,
            lo,
        )
        .await
        .unwrap();
    (server, url)
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn website_videos() {
    let uneven: fn(f64) -> f64 = |t| if t % 50.0 < 25.0 { 3.0 } else { 0.2 };
    for (what, wait, speed) in [
        (
            "even connection, server answers in 0.3 s",
            0.3,
            (|_| 3.0) as fn(f64) -> f64,
        ),
        (
            "uneven connection (25 s fast, 25 s almost nothing)",
            0.3,
            uneven,
        ),
    ] {
        let net = Net::new(wait, speed);
        let (_server, url) = share(&net).await;
        let (first, stops, waited) = watch(&url, 200.0).await;
        println!("| {what}: first picture after, s | {first:.1} |");
        println!("| {what}: stops to load in 200 s, and their length, s | {stops}, {waited:.0} |");
    }
    let net = Net::new(1.0, |_| 2.0);
    let (server, url) = share(&net).await;
    watch(&url, 20.0).await;
    let there = |to: u64| {
        let url = server.reposition(Duration::from_secs(to)).unwrap();
        async move { watch(&url, 1.0).await.0 }
    };
    println!(
        "| skip back 12 s, server answers in 1 s: until enough is there, s | {:.1} |",
        there(12).await
    );
    println!(
        "| skip far ahead: until enough is there, s | {:.1} |",
        there(180).await
    );
}

/// Everything between two marks on one connection or several, with 4 ms each way.
#[tokio::test(flavor = "multi_thread")]
#[ignore = "a measurement"]
async fn phone_files() {
    let path = std::env::temp_dir().join(format!("zinc-stream-{}", std::process::id()));
    File::create(&path)
        .unwrap()
        .write_all(&vec![7u8; 400_000_000])
        .unwrap();
    let server = MediaServer::new(CancellationToken::new(), true);
    let lo = Ipv4Addr::LOCALHOST;
    let rt = tokio::runtime::Handle::current();
    let file = File::open(&path).unwrap();
    let url = server
        .share(&rt, file, "video/x-matroska", "a.mkv", lo, lo)
        .await
        .unwrap();
    std::fs::remove_file(&path).unwrap();
    let u = Url::parse(&url).unwrap();
    let addr = ("127.0.0.1", u.port().unwrap());

    let cpu = cpu_ms();
    let t = Instant::now();
    let mut s = get(&url).await;
    let mut buf = vec![0u8; 1 << 20];
    let mut all = 0;
    while let Ok(n) = s.read(&mut buf).await {
        if n == 0 {
            break;
        }
        all += n;
        if all >= 400_000_000 {
            break;
        }
    }
    println!(
        "| 400 MB of a phone file: Mbit/s, processor ms | {:.0}, {} |",
        all as f64 * 8e-6 / t.elapsed().as_secs_f64(),
        cpu_ms() - cpu
    );

    // A player looks around in the file before it plays: twenty small pieces.
    let t = Instant::now();
    let mut line: Option<TcpStream> = None;
    let mut connects = 0;
    for i in 0..20u64 {
        let mut s = match line.take() {
            Some(s) => s,
            None => {
                connects += 1;
                tokio::time::sleep(Duration::from_millis(8)).await; // the connection's own round trip
                TcpStream::connect(addr).await.unwrap()
            }
        };
        let from = i * 15_000_000;
        s.write_all(
            format!(
                "GET {} HTTP/1.1\r\nHost: x\r\nRange: bytes={from}-{}\r\n\r\n",
                u.path(),
                from + 19_999
            )
            .as_bytes(),
        )
        .await
        .unwrap();
        tokio::time::sleep(Duration::from_millis(8)).await; // question and answer
        let (mut got, mut head) = (0, vec![]);
        let closing = loop {
            let n = s.read(&mut buf).await.unwrap();
            assert!(n > 0);
            head.extend_from_slice(&buf[..n]);
            got += n;
            if let Some(i) = head.windows(4).position(|w| w == b"\r\n\r\n") {
                if got >= i + 4 + 20_000 {
                    break String::from_utf8_lossy(&head[..i])
                        .to_lowercase()
                        .contains("connection: close");
                }
            }
        };
        if !closing {
            line = Some(s)
        }
    }
    println!(
        "| 20 small reads on Wi-Fi with 8 ms round trips: ms, connections | {}, {connects} |",
        t.elapsed().as_millis()
    );
}

fn cpu_ms() -> u64 {
    let s = std::fs::read_to_string("/proc/self/stat").unwrap();
    let f: Vec<_> = s.rsplit_once(')').unwrap().1.split_whitespace().collect();
    (f[11].parse::<u64>().unwrap() + f[12].parse::<u64>().unwrap()) * 10
}
