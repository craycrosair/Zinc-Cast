//! Downloads the parts of a stream before the TV asks for them, and keeps the last ones.
//!
//! The relay used to open a segment only when the one before it had been written to the TV. So every
//! slow moment of the source reached the TV, and a skip of ten seconds back downloaded again what
//! had just been sent. [`Ahead`] stands between the relay and the web: a part is downloaded by a task
//! of its own into memory, whoever wants it reads along, and what comes next is fetched while there
//! is room ([`ROOM`]). A TV that is paused fills the room once and then costs nothing more.

use super::{ByteRange, ChunkSource, Fetch, Made};
use crate::cast::BoxFuture;
use crate::error::{CoreError, Result};
use std::collections::HashMap;
use std::future::Future;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;
use tokio::sync::Notify;
use tokio_util::sync::{CancellationToken, DropGuard};
use url::Url;

/// Memory for parts on their way to the TV and for those it has just played.
const ROOM: usize = 32 * 1024 * 1024;
/// A part larger than this is not kept: its reader takes the rest from the source itself.
const LARGEST: usize = 20 * 1024 * 1024;
/// Parts this small (an init segment) are always kept, up to [`SMALL_PARTS`].
const SMALL: usize = 128 * 1024;
const SMALL_PARTS: usize = 32;
/// A source that sends nothing for this long is asked again for the rest.
const IDLE: Duration = Duration::from_secs(8);
const RESUMES: u32 = 3;
/// Answers this small are keys: asked for once.
const KEY_LIMIT: u64 = 1024;

type Name = (Url, Option<ByteRange>);

/// How a download ended.
#[derive(Clone)]
enum End {
    Whole,
    /// Too large to keep: the reader goes on by itself.
    Cut,
    Failed(CoreError),
}

#[derive(Default)]
struct Data {
    chunks: Vec<Arc<[u8]>>,
    len: usize,
    end: Option<End>,
}

struct Item {
    name: Name,
    data: Mutex<Data>,
    changed: Notify,
    readers: AtomicUsize,
    stop: CancellationToken,
}

impl Item {
    fn is_finished(&self) -> bool {
        lock(&self.data).end.is_some()
    }

    fn is_read(&self) -> bool {
        self.readers.load(Ordering::Acquire) > 0
    }

    /// Waits until `look` finds something in the data.
    async fn wait<T>(&self, mut look: impl FnMut(&Data) -> Option<T>) -> T {
        loop {
            let changed = self.changed.notified();
            tokio::pin!(changed);
            changed.as_mut().enable();
            if let Some(found) = look(&lock(&self.data)) {
                return found;
            }
            changed.await;
        }
    }
}

#[derive(Default)]
struct Shelf {
    /// Oldest use first.
    items: Vec<Arc<Item>>,
    /// What comes next, per lane (pictures, sound).
    wanted: HashMap<u8, Vec<Name>>,
}

struct Inner {
    web: Arc<dyn Fetch>,
    shelf: Mutex<Shelf>,
    /// Something was read, dropped or is wanted: there may be room or work.
    moved: Notify,
    keys: Mutex<HashMap<Url, (Vec<u8>, Url)>>,
    stop: CancellationToken,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// See the module docs. Every download ends when this is dropped.
pub(crate) struct Ahead {
    inner: Arc<Inner>,
    _stop: DropGuard,
}

impl Ahead {
    pub fn new(web: Arc<dyn Fetch>) -> Self {
        let stop = CancellationToken::new();
        Self {
            inner: Arc::new(Inner {
                web,
                shelf: Mutex::default(),
                moved: Notify::new(),
                keys: Mutex::default(),
                stop: stop.clone(),
            }),
            _stop: stop.drop_guard(),
        }
    }
}

impl Inner {
    /// The item called `name`, downloading or already here.
    fn item(self: &Arc<Self>, name: &Name) -> Arc<Item> {
        let mut shelf = lock(&self.shelf);
        if let Some(i) = shelf.items.iter().position(|i| i.name == *name) {
            let item = shelf.items.remove(i);
            // One that broke off is started afresh.
            if !matches!(lock(&item.data).end, Some(End::Failed(_))) {
                shelf.items.push(item.clone());
                return item;
            }
        }
        let item = Arc::new(Item {
            name: name.clone(),
            data: Mutex::default(),
            changed: Notify::new(),
            readers: AtomicUsize::new(0),
            stop: self.stop.child_token(),
        });
        shelf.items.push(item.clone());
        let (me, it) = (Arc::clone(self), item.clone());
        tokio::spawn(async move {
            let end = tokio::select! {
                () = it.stop.cancelled() => End::Failed(CoreError::OperationCancelled),
                end = me.download(&it) => end,
            };
            lock(&it.data).end = Some(end);
            it.changed.notify_waiters();
        });
        item
    }

    async fn download(&self, item: &Item) -> End {
        let (url, range) = &item.name;
        let mut failures = 0;
        loop {
            let have = lock(&item.data).len;
            match self.take(item, url, rest_of(*range, have)).await {
                Ok(end) => return end,
                Err(e) => {
                    failures += 1;
                    // One that never began is left to whoever asked for it.
                    if lock(&item.data).len == 0 || failures > RESUMES {
                        return End::Failed(e);
                    }
                    log::info!("[relay] asking for the rest of a segment: {e}");
                }
            }
        }
    }

    async fn take(&self, item: &Item, url: &Url, range: Option<ByteRange>) -> Result<End> {
        let mut src = self
            .web
            .open_stream(url, range, super::SEGMENT_DEADLINE)
            .await?;
        loop {
            let next = tokio::time::timeout(IDLE, src.next_chunk()).await;
            let chunk = next.map_err(|_| CoreError::Timeout {
                operation: "segment download".into(),
                after: IDLE,
            })??;
            let Some(chunk) = chunk else {
                return Ok(End::Whole);
            };
            let len = {
                let mut d = lock(&item.data);
                d.len += chunk.len();
                d.chunks.push(chunk.into());
                d.len
            };
            item.changed.notify_waiters();
            if len > LARGEST {
                return Ok(End::Cut);
            }
            self.make_room(item).await;
        }
    }

    /// Drops the oldest parts that nobody needs. A part that nobody reads yet waits for room.
    async fn make_room(&self, item: &Item) {
        loop {
            let moved = self.moved.notified();
            tokio::pin!(moved);
            moved.as_mut().enable();
            if self.tidy() || item.is_read() {
                return;
            }
            moved.await;
        }
    }

    /// Whether everything fits.
    fn tidy(&self) -> bool {
        let mut shelf = lock(&self.shelf);
        let sizes: Vec<usize> = shelf.items.iter().map(|i| lock(&i.data).len).collect();
        let mut all: usize = sizes.iter().sum();
        if all <= ROOM && sizes.len() <= SMALL_PARTS * 2 {
            return true;
        }
        let mut small = sizes.iter().filter(|s| **s <= SMALL).count();
        let mut n = 0;
        let wanted: Vec<Name> = shelf.wanted.values().flatten().cloned().collect();
        shelf.items.retain(|i| {
            let size = sizes[n];
            n += 1;
            let over = if size <= SMALL {
                small > SMALL_PARTS
            } else {
                all > ROOM
            };
            if !over || !i.is_finished() || i.is_read() || wanted.contains(&i.name) {
                return true;
            }
            all -= size;
            small -= usize::from(size <= SMALL);
            false
        });
        all <= ROOM
    }

    /// Fetches what is wanted on `lane`, one part after the other, until the list is replaced.
    async fn follow(self: Arc<Self>, lane: u8, list: Vec<Name>) {
        for name in &list {
            let still = || lock(&self.shelf).wanted.get(&lane) == Some(&list);
            if !still() {
                return;
            }
            let item = self.item(name);
            let done = item.wait(|d| d.end.is_some().then_some(()));
            tokio::pin!(done);
            loop {
                let moved = self.moved.notified();
                tokio::select! {
                    () = self.stop.cancelled() => return,
                    () = &mut done => break,
                    () = moved => {
                        if still() {
                            continue;
                        }
                        // Another place in the video: this part is no longer needed there.
                        let mut shelf = lock(&self.shelf);
                        let needed = shelf.wanted.values().flatten().any(|n| n == name);
                        if !needed && !item.is_read() && !item.is_finished() {
                            shelf.items.retain(|i| !Arc::ptr_eq(i, &item));
                            item.stop.cancel();
                        }
                        return;
                    }
                }
            }
        }
    }
}

/// What is left of `range` after `have` bytes.
fn rest_of(range: Option<ByteRange>, have: usize) -> Option<ByteRange> {
    let have = have as u64;
    match range {
        _ if have == 0 => range,
        Some(r) => Some(ByteRange {
            offset: r.offset + have,
            length: r.length.saturating_sub(have),
        }),
        // To the end, wherever that is.
        None => Some(ByteRange {
            offset: have,
            length: i64::MAX as u64 - have,
        }),
    }
}

/// Reads along with a download.
struct Reader {
    inner: Arc<Inner>,
    item: Arc<Item>,
    next: usize,
    taken: usize,
    rest: Option<Rest>,
}

/// What a part too large to keep goes on with.
type Rest = tokio::sync::mpsc::Receiver<Result<Vec<u8>>>;

impl Drop for Reader {
    fn drop(&mut self) {
        self.item.readers.fetch_sub(1, Ordering::Release);
        self.inner.moved.notify_waiters();
    }
}

impl Reader {
    fn new(inner: Arc<Inner>, item: Arc<Item>) -> Self {
        item.readers.fetch_add(1, Ordering::Acquire);
        // It may have been waiting for room.
        inner.moved.notify_waiters();
        Self {
            inner,
            item,
            next: 0,
            taken: 0,
            rest: None,
        }
    }

    /// Streams the rest of the part straight from the source.
    fn go_on(&self) -> Rest {
        let (tx, rx) = tokio::sync::mpsc::channel(4);
        let inner = self.inner.clone();
        let (url, range) = self.item.name.clone();
        let range = rest_of(range, self.taken);
        tokio::spawn(async move {
            let run = async {
                let mut src = inner
                    .web
                    .open_stream(&url, range, super::SEGMENT_DEADLINE)
                    .await?;
                while let Some(c) = src.next_chunk().await? {
                    if tx.send(Ok(c)).await.is_err() {
                        break;
                    }
                }
                Ok(())
            };
            tokio::select! {
                () = inner.stop.cancelled() => {}
                () = tx.closed() => {}
                r = run => if let Err(e) = r {
                    let _ = tx.send(Err(e)).await;
                },
            }
        });
        rx
    }
}

impl ChunkSource for Reader {
    fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>> {
        Box::pin(async move {
            if self.rest.is_none() {
                let n = self.next;
                let step = self
                    .item
                    .wait(|d| match (d.chunks.get(n), &d.end) {
                        (Some(c), _) => Some(Ok(c.clone())),
                        (None, Some(end)) => Some(Err(end.clone())),
                        (None, None) => None,
                    })
                    .await;
                match step {
                    Ok(c) => {
                        self.next += 1;
                        self.taken += c.len();
                        return Ok(Some(c.to_vec()));
                    }
                    Err(End::Whole) => return Ok(None),
                    Err(End::Failed(e)) => return Err(e),
                    Err(End::Cut) => self.rest = Some(self.go_on()),
                }
            }
            match &mut self.rest {
                Some(rest) => rest.recv().await.transpose(),
                None => Ok(None),
            }
        })
    }
}

impl Fetch for Ahead {
    fn fetch<'a>(
        &'a self,
        url: &'a Url,
        limit: u64,
        deadline: Duration,
    ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
        Box::pin(async move {
            if limit > KEY_LIMIT {
                return self.inner.web.fetch(url, limit, deadline).await;
            }
            if let Some(known) = lock(&self.inner.keys).get(url) {
                return Ok(known.clone());
            }
            let answer = self.inner.web.fetch(url, limit, deadline).await?;
            lock(&self.inner.keys).insert(url.clone(), answer.clone());
            Ok(answer)
        })
    }

    fn open_stream<'a>(
        &'a self,
        url: &'a Url,
        range: Option<ByteRange>,
        _deadline: Duration,
    ) -> BoxFuture<'a, Result<Box<dyn ChunkSource + 'a>>> {
        Box::pin(async move {
            let item = self.inner.item(&(url.clone(), range));
            let reader = Reader::new(self.inner.clone(), item.clone());
            // As with a plain download, a source that refuses says so here.
            item.wait(|d| match &d.end {
                _ if !d.chunks.is_empty() => Some(Ok(())),
                Some(End::Failed(e)) => Some(Err(e.clone())),
                Some(_) => Some(Ok(())),
                None => None,
            })
            .await?;
            Ok(Box::new(reader) as Box<dyn ChunkSource + 'a>)
        })
    }

    fn soon(&self, lane: u8, parts: Vec<Name>) {
        {
            let mut shelf = lock(&self.inner.shelf);
            if shelf.wanted.get(&lane) == Some(&parts) {
                return;
            }
            shelf.wanted.insert(lane, parts.clone());
        }
        self.inner.moved.notify_waiters();
        tokio::spawn(run(self.inner.clone().follow(lane, parts)));
    }

    fn made(&self) -> Option<&dyn Made> {
        self.inner.web.made()
    }
}

/// Keeps the type of the spawned future simple.
fn run(f: impl Future<Output = ()> + Send + 'static) -> impl Future<Output = ()> + Send + 'static {
    f
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    const MB: usize = 1024 * 1024;

    /// Answers `/<size in MB>/<anything>` with that much, in pieces.
    #[derive(Default)]
    struct Web {
        opened: Mutex<Vec<(String, u64)>>,
        /// Breaks off once after this many bytes.
        breaks: Mutex<Option<usize>>,
        sent: Arc<AtomicUsize>,
        wait: Duration,
    }

    struct Body {
        at: usize,
        end: usize,
        breaks: Option<usize>,
        sent: Arc<AtomicUsize>,
    }

    impl ChunkSource for Body {
        fn next_chunk(&mut self) -> BoxFuture<'_, Result<Option<Vec<u8>>>> {
            Box::pin(async move {
                tokio::task::yield_now().await;
                if self.breaks.is_some_and(|b| self.at >= b) {
                    return Err(CoreError::protocol("broken off"));
                }
                let n = (MB / 4).min(self.end - self.at);
                let c: Vec<u8> = (self.at..self.at + n).map(|i| (i / 1000) as u8).collect();
                self.at += n;
                self.sent.fetch_add(n, Ordering::SeqCst);
                Ok((n > 0).then_some(c))
            })
        }
    }

    impl Fetch for Web {
        fn fetch<'a>(
            &'a self,
            url: &'a Url,
            _: u64,
            _: Duration,
        ) -> BoxFuture<'a, Result<(Vec<u8>, Url)>> {
            lock(&self.opened).push((url.path().into(), 0));
            Box::pin(async move { Ok((vec![1; 16], url.clone())) })
        }

        fn open_stream<'a>(
            &'a self,
            url: &'a Url,
            range: Option<ByteRange>,
            _: Duration,
        ) -> BoxFuture<'a, Result<Box<dyn ChunkSource + 'a>>> {
            Box::pin(async move {
                let at = range.map_or(0, |r| r.offset);
                lock(&self.opened).push((url.path().into(), at));
                tokio::time::sleep(self.wait).await;
                let size: usize = url.path().split('/').nth(1).unwrap().parse().unwrap();
                Ok(Box::new(Body {
                    at: usize::try_from(at).unwrap(),
                    end: size * MB,
                    breaks: lock(&self.breaks).take(),
                    sent: self.sent.clone(),
                }) as Box<dyn ChunkSource + 'a>)
            })
        }
    }

    fn url(path: &str) -> Url {
        Url::parse(&format!("https://s.example{path}")).unwrap()
    }

    async fn read(a: &Ahead, path: &str) -> Vec<u8> {
        let u = url(path);
        let mut src = a.open_stream(&u, None, IDLE).await.unwrap();
        let mut out = Vec::new();
        while let Some(c) = src.next_chunk().await.unwrap() {
            out.extend(c);
        }
        out
    }

    fn whole(mb: usize) -> Vec<u8> {
        (0..mb * MB).map(|i| (i / 1000) as u8).collect()
    }

    fn opened(web: &Web) -> Vec<String> {
        lock(&web.opened).iter().map(|o| o.0.clone()).collect()
    }

    async fn until(what: impl Fn() -> bool) {
        let t = Instant::now();
        while !what() {
            assert!(t.elapsed() < Duration::from_secs(5), "timed out");
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    }

    #[tokio::test]
    async fn what_comes_next_is_there_before_it_is_asked_for_and_stays_for_a_skip_back() {
        let web = Arc::new(Web::default());
        let a = Ahead::new(web.clone());
        a.soon(0, vec![(url("/2/a"), None), (url("/2/b"), None)]);
        until(|| web.sent.load(Ordering::SeqCst) == 4 * MB).await;
        for p in ["/2/a", "/2/b", "/2/a"] {
            assert!(read(&a, p).await == whole(2));
        }
        assert_eq!(opened(&web), ["/2/a", "/2/b"]);
    }

    #[tokio::test]
    async fn memory_is_bounded_and_goes_on_filling_as_the_tv_reads() {
        let web = Arc::new(Web::default());
        let a = Ahead::new(web.clone());
        let list: Vec<Name> = (0..8).map(|i| (url(&format!("/8/{i}")), None)).collect();
        a.soon(0, list.clone());
        until(|| web.sent.load(Ordering::SeqCst) > ROOM - MB).await;
        tokio::time::sleep(Duration::from_millis(100)).await;
        let sent = web.sent.load(Ordering::SeqCst);
        assert!(sent <= ROOM + MB, "{sent}");
        for i in 0..8 {
            assert_eq!(read(&a, &format!("/8/{i}")).await.len(), 8 * MB);
            a.soon(0, list[(i + 1).min(7)..].to_vec());
        }
        assert_eq!(opened(&web).len(), 8, "nothing twice");
        assert!(a.inner.tidy());
    }

    #[tokio::test]
    async fn a_download_that_breaks_off_goes_on_where_it_was() {
        let web = Arc::new(Web {
            breaks: Mutex::new(Some(3 * MB)),
            ..Web::default()
        });
        let a = Ahead::new(web.clone());
        assert!(read(&a, "/5/x").await == whole(5));
        assert_eq!(lock(&web.opened)[1], ("/5/x".to_string(), 3 * MB as u64));
    }

    #[tokio::test]
    async fn a_huge_part_is_passed_through_without_being_kept() {
        let web = Arc::new(Web::default());
        let a = Ahead::new(web.clone());
        assert!(read(&a, "/40/x").await == whole(40));
    }

    #[tokio::test]
    async fn another_place_ends_what_was_loading_for_the_old_one() {
        let web = Arc::new(Web {
            wait: Duration::from_millis(100),
            ..Web::default()
        });
        let a = Ahead::new(web.clone());
        a.soon(0, vec![(url("/1/old"), None), (url("/1/older"), None)]);
        tokio::time::sleep(Duration::from_millis(30)).await;
        a.soon(0, vec![(url("/1/new"), None)]);
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert_eq!(opened(&web), ["/1/old", "/1/new"]);
        assert_eq!(web.sent.load(Ordering::SeqCst), MB);
    }

    #[tokio::test]
    async fn a_key_is_asked_for_once_and_everything_ends_with_the_share() {
        let web = Arc::new(Web::default());
        let a = Ahead::new(web.clone());
        for _ in 0..2 {
            a.fetch(&url("/key"), 1024, IDLE).await.unwrap();
        }
        assert_eq!(opened(&web), ["/key"]);
        let list = (0..9).map(|i| (url(&format!("/8/{i}")), None)).collect();
        a.soon(0, list);
        until(|| web.sent.load(Ordering::SeqCst) > ROOM - MB).await;
        drop(a);
        until(|| Arc::strong_count(&web) == 1).await;
    }
}
