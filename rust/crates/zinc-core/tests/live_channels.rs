//! Cast-readiness of every channel in a shipped playlist, through the **production** path:
//! `Engine::fetch_playlist` (download + parse) and `source::check` (the same policy and HLS
//! probe the TV relay uses before casting). Nothing is mocked; results describe the upstream
//! streams on the day they are run, so this is opt-in evidence, not a pass/fail gate:
//!
//! `ZINC_PLAYLIST=https://iptv-org.github.io/iptv/languages/mal.m3u \
//!  cargo test -p zinc-core --test live_channels -- --ignored --nocapture`
//!
//! Output: one tab-separated line per channel (name, scheme, verdict, HTTP status, detail).
//! URLs are not printed (they can carry tokens).

use std::sync::Arc;
use zinc_core::net::{PublicHttpClient, PublicPolicy};
use zinc_core::source::{self, Verdict};
use zinc_core::{Engine, EngineConfig};

#[tokio::test(flavor = "multi_thread")]
#[ignore = "needs internet access; evidence run"]
async fn cast_readiness_of_playlist_channels() {
    let url = std::env::var("ZINC_PLAYLIST")
        .unwrap_or_else(|_| "https://iptv-org.github.io/iptv/languages/mal.m3u".into());
    let e = Engine::new(EngineConfig::default()).unwrap();
    let p = e.fetch_playlist(url).await.expect("playlist");
    let client = Arc::new(PublicHttpClient::new(PublicPolicy::streams()).unwrap());
    let mut set = tokio::task::JoinSet::new();
    for (i, c) in p.channels.iter().enumerate() {
        let client = client.clone();
        let (name, stream) = (c.name.clone(), c.stream_url.clone());
        set.spawn(async move {
            let parsed = url::Url::parse(&stream);
            let scheme = parsed
                .as_ref()
                .map(|u| u.scheme().to_string())
                .unwrap_or_default();
            let t = std::time::Instant::now();
            let line = match parsed {
                Ok(u) => {
                    let r = source::check(&client, &u).await;
                    format!(
                        "{:?}\t{}\t{}\t{}ms",
                        r.verdict,
                        r.http_status.map(|s| s.to_string()).unwrap_or_default(),
                        r.detail,
                        t.elapsed().as_millis()
                    )
                }
                Err(err) => format!("{:?}\t\tunparseable: {err}\t", Verdict::Unsupported),
            };
            (i, format!("{name}\t{scheme}\t{line}"))
        });
        if set.len() >= 8 {
            if let Some(Ok(r)) = set.join_next().await {
                println!("CAST\t{}\t{}", r.0, r.1);
            }
        }
    }
    while let Some(Ok(r)) = set.join_next().await {
        println!("CAST\t{}\t{}", r.0, r.1);
    }
}
