//! Times the parts of the Rust core whose speed is felt. Best of several runs each, in ms.
use std::io::{Read, Write};
use std::time::{Duration, Instant};
use zinc_core::{ads, aes, guide, mux, playlist, serve, subtitles, ts};

fn best<T>(name: &str, runs: u32, mut f: impl FnMut() -> T) -> T {
    let mut out = f();
    let mut b = Duration::MAX;
    for _ in 0..runs {
        let t = Instant::now();
        out = std::hint::black_box(f());
        b = b.min(t.elapsed());
    }
    println!("{name}\t{:.2}", b.as_secs_f64() * 1e3);
    out
}

fn main() {
    let dir = std::path::PathBuf::from(std::env::args().nth(1).unwrap());
    let read = |n: &str| std::fs::read(dir.join(n)).unwrap();
    let list = String::from_utf8(read("list.txt")).unwrap();
    let filter = best("ad lists built", 3, || ads::AdFilter::from_lists(&[list.clone()]).unwrap());
    let saved = filter.save();
    best("ad filter loaded at start", 10, || ads::AdFilter::from_saved(&saved).unwrap());
    let urls = String::from_utf8(read("urls.txt")).unwrap();
    let urls: Vec<(&str, &str)> = urls.lines().map(|l| l.split_once('\t').unwrap()).collect();
    let n = best("4000 page requests checked", 10, || {
        urls.iter().filter(|(u, p)| filter.should_block(u, p, ads::RequestKind::Script)).count()
    });
    best("rules for 500 pages", 5, || urls.iter().take(500).map(|(_, p)| filter.page_rules(p).hide.len()).sum::<usize>());
    let m3u = read("list.m3u");
    let c = best("playlist of 40,000 channels", 8, || playlist::parse_m3u(&m3u).unwrap());
    let xml = read("g.xml.gz");
    let wanted: Vec<_> = (0..300).map(|i| guide::WantedChannel { tvg_id: Some(format!("c{i}")), name: format!("Channel {i}") }).collect();
    let g = best("TV guide, packed", 5, || guide::read_guide(&xml[..], &wanted, 0, i64::MAX).unwrap());
    let srt = read("s.srt");
    best("20,000 subtitles to a TV's format", 8, || subtitles::Subtitles::parse(&srt, 0).unwrap().to_srt(0).len());
    let v = read("v.ts");
    best("AES of 28 MB", 5, || {
        let mut d = aes::CbcDecryptor::new(&[7; 16], [1; 16]);
        v.chunks(65536).map(|c| d.push(c).len()).sum::<usize>()
    });
    best("28 MB cut at a skip", 8, || {
        let mut t = ts::Trimmer::new(Duration::from_secs(9));
        v.chunks(65536).map(|c| t.push(c).len()).sum::<usize>()
    });
    let units = best("28 MB taken apart", 5, || mux::demux(&v));
    best("28 MB put together", 5, || {
        let mut m = mux::Muxer::new(units.video_format.clone(), units.audio_format.clone());
        let mut out = Vec::with_capacity(30 << 20);
        m.tables(&mut out);
        for u in &units.video { m.video(u, &mut out); }
        for u in &units.audio { m.audio(u, &mut out); }
        out.len()
    });
    let rt = tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build().unwrap();
    let lo = std::net::Ipv4Addr::LOCALHOST;
    let big = std::env::temp_dir().join("big.bin");
    std::fs::write(&big, vec![5u8; 256 << 20]).unwrap();
    let server = serve::MediaServer::new(tokio_util::sync::CancellationToken::new(), true);
    let url = rt.block_on(server.share(rt.handle(), std::fs::File::open(&big).unwrap(), "video/mp4", "a.mp4", lo, lo)).unwrap();
    let u = url::Url::parse(&url).unwrap();
    let get = |range: &str| {
        let mut s = std::net::TcpStream::connect((lo, u.port().unwrap())).unwrap();
        write!(s, "GET {} HTTP/1.1\r\nHost: x\r\nRange: bytes={range}\r\nConnection: close\r\n\r\n", u.path()).unwrap();
        let mut buf = vec![0u8; 1 << 18];
        let mut n = 0;
        loop { match s.read(&mut buf) { Ok(0) | Err(_) => break n, Ok(k) => n += k } }
    };
    best("256 MB file sent to a TV", 6, || get("0-"));
    best("300 small reads by a TV", 6, || (0..300).map(|i| get(&format!("{}-{}", i * 1000, i * 1000 + 99))).sum::<usize>());
    tls(&rt);
    eprintln!("# {n} blocked, {} channels, {} guides, {} units", c.channels.len(), g.len(), units.video.len());
}

fn tls(rt: &tokio::runtime::Runtime) {
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let _ = rustls::crypto::ring::default_provider().install_default();
    let ck = rcgen::generate_simple_self_signed(vec!["localhost".to_string()]).unwrap();
    let key = rustls::pki_types::PrivateKeyDer::try_from(ck.signing_key.serialize_der()).unwrap();
    let cert = ck.cert.der().clone();
    let sc = rustls::ServerConfig::builder().with_no_client_auth().with_single_cert(vec![cert.clone()], key).unwrap();
    let mut roots = rustls::RootCertStore::empty();
    roots.add(cert).unwrap();
    let cc = rustls::ClientConfig::builder().with_root_certificates(roots).with_no_client_auth();
    let (acc, con) = (tokio_rustls::TlsAcceptor::from(Arc::new(sc)), tokio_rustls::TlsConnector::from(Arc::new(cc)));
    let run = |mb: usize| {
        let (acc, con) = (acc.clone(), con.clone());
        rt.block_on(async move {
            let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let at = l.local_addr().unwrap();
            let s = tokio::spawn(async move {
                let (c, _) = l.accept().await.unwrap();
                let mut t = acc.accept(c).await.unwrap();
                let b = vec![1u8; 1 << 16];
                for _ in 0..mb * 16 { t.write_all(&b).await.unwrap(); }
                t.shutdown().await.ok();
            });
            let c = tokio::net::TcpStream::connect(at).await.unwrap();
            c.set_nodelay(true).unwrap();
            let mut t = con.connect("localhost".try_into().unwrap(), c).await.unwrap();
            let mut b = vec![0u8; 1 << 16];
            let mut n = 0;
            while let Ok(k) = t.read(&mut b).await { if k == 0 { break } n += k; }
            s.await.unwrap();
            n
        })
    };
    best("256 MB over HTTPS", 5, || run(256));
    best("100 new HTTPS connections", 5, || (0..100).map(|_| run(0)).sum::<usize>());
}
