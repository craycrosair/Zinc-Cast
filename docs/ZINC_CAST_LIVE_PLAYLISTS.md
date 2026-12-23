# Zinc Cast — Live TV: user-managed playlists

Status (2026-11-23, WP-2):
- Implemented, built and JVM-tested (279 tests, 0 failures).
- Lint: 0 errors.
- **Not verified on a device or TV** (no install or ADB until the keystore decision, D-11).

Live is user-managed only: M3U/M3U8 links and imported files. **Zinc Cast ships no channel sources.** The seven bundled playlists (4 iptv-org, 3 FAST lists) were removed by decision D-1.

Design record: `~/ZincCast-Setup/tasks/phase2-wp2-live-byo/brief.md` (rev 4, with execution corrections) and `live-ui-spec.md` (rev 4). Execution log: `…/execution-log.md`.

## 1. What the user sees
- **Live, no playlists:** "Add your own playlist", the disclaimer *"Zinc Cast doesn't provide TV channels. Add a playlist you have the right to use."*, **Add playlist link** and **Import a downloaded file**.
- **Live, with playlists:** "My playlists", newest first. Row meta:
  - link: "N channels · host · Updated …";
  - file: "N channels · file name · Imported …";
  - legacy: "N channels · Moved from your previous playlist".

  A ⋯ menu offers Rename, Refresh now / Import again, Copy playlist link (links only) and Remove (with confirmation). One-time notices appear above the list (§5).
- **Add playlist page:** link + optional name (≤ 60), inline validation (empty, `http://`, not https, duplicate, 20-playlist limit), **Import a downloaded file (M3U/M3U8)** with an explanation that the file is copied, a Cancel button while adding, and the disclaimer.
- **Channel page:**
  - status line (count, updated/imported, saved copy, skipped wording below);
  - search;
  - chips: All · ★ Favourites · top 12 groups · Uncategorised (only when channels are mixed grouped and ungrouped; `;` multi-groups are kept);
  - a star per channel (optimistic; reverts with a message if the save fails);
  - the Favourites view states "None of your saved favourites can play in Zinc Cast", "N saved favourites aren't in the current playlist", and an **Unavailable** section for migrated legacy favourites whose links Zinc Cast can't play (Open in another app / Copy link / Remove, with Undo).
- **Skipped wording:**
  - fewer than 50,000 channels → "N entries skipped (no playable stream)";
  - exactly 50,000 and skipped > 0 → "N entries weren't added: unplayable, or beyond the 50,000-channel limit";
  - 50,000 and 0 skipped → nothing.

  The Rust parser has no truncation flag; over-cap entries are counted in `skipped`.
- **Back:** Root ← Add, Root ← Channels. Back pops one page; at Root the app policy applies. Back from the Add page while adding cancels the add. Predictive back (WP-1) is unchanged.
- **Navigation:** unchanged four destinations (Home, Browser, Library, Live).

## 2. Sources and import paths
| Path | Network | Parser | Limits |
|---|---|---|---|
| **Add by link** | `engine.fetchPlaylist(url)`: Rust strict policy (https only, public IPs at connect and on the peer, URL ≤ 2,048, port 443 or ≥ 1024). **WP-4a:** ≤ 5 redirects, each hop re-validated (target URL, DNS through the public resolver, peer IP; never https→http); gzip negotiated (playlist downloads only); connect 10 s, no-data 20 s (headers and each chunk), 180 s overall | Rust `playlist.rs` | **16 MiB decoded** body (counted while streaming, so a gzip bomb stops at the cap), ≤ 50,000 channels |
| **Import a downloaded file** | none: Storage Access Framework `OpenDocument`, read once, **no persistable permission, URI not stored** | Rust `parsePlaylist(text)` on `Dispatchers.Default` | 8 MiB (SIZE pre-check and a byte counter while reading) |
| **Refresh** (links only) | same as Add | same | 6 h SWR + manual refresh |

**Removed:** `PlaylistFetcher` (`HttpURLConnection`; followed redirects, no public-IP check). It never accepted `http://` (form check plus NSC cleartext block), but it did reach LAN-over-https addresses and follow https redirects. Those links are now refused (Q2), and the error suggests importing the file instead.

**Streams are unchanged:** stream URLs are requested only after the user picks Watch on TV / this phone (or "Open in another app" for an unavailable legacy favourite). LAN and http **streams** keep working (handed to the TV directly, or played in the built-in player; before 2026-12-23 opened in another app). Logos and EPG are never fetched.

## 3. Architecture
```
LiveScreen (Root / Add / Channels) ── ChannelsPage (PlaylistIndex + ChannelFilterRunner on Default)
      │ callbacks                              ▲ StateFlow<PlaylistState>
      ▼                                        │
MainActivity (liveIo → app.liveWriter = Dispatchers.IO.limitedParallelism(1))
      │                                        │
PlaylistStore (records, tombstones, notices) ── PlaylistLoader(remote = kind == URL)
      │                                        │
FilePlaylistFs / AndroidDirSync         FilePlaylistCache v2 (filesDir/live_playlists/<id>.bin)
      │                                        │
LegacyMigrator (boot, after engine init)   ZincEngine.fetchPlaylist / parsePlaylist (UniFFI → Rust)
```
- **One writer:** every store, cache and migration operation runs on `app.liveWriter`; none on the main thread.
- **Filtering and indexing** (up to 200,000 channels) run on `Dispatchers.Default` with cooperative cancellation every 1,024 items. Strings are matched with `regionMatches(ignoreCase)` (no lower-case copies).
- **Playback** reuses `castMedia`/`playOnPhone` and `LiveChannelSheet`, unchanged (see §3a).

### 3a. Live playback (unchanged since 2026-11-19)
- **TV:** HLS from a lexically public host is relayed by the phone as MPEG-TS (`relay.rs`, `PublicPolicy::streams`, ≤ 5 re-validated redirects). Public https files go through the phone proxy; anything else (LAN IP literal, http non-HLS) is handed to the TV directly. Verified 2026-11-19 on an LG webOS TV.
- **Phone:** https and http go to the built-in Media3 1.9.4 player (http since 2026-12-23, ADR-0003); a channel's own User-Agent, Referer and Origin go along. Other schemes are not played.
- **Existing limitation:** an HLS URL with a LAN *hostname* takes the relay route and is refused at connect time.
- Details: [ZINC_CAST_PLAYBACK_RELIABILITY.md](ZINC_CAST_PLAYBACK_RELIABILITY.md).

## 4. Parsing (`rust/crates/zinc-core/src/playlist.rs`, unchanged)
- **Untrusted input; never panics** (fuzz test).
- `#EXTM3U` header optional if `#EXTINF` lines are present; quote-aware attributes; name fallback title → `tvg-name` → `tvg-id` → host; group `group-title` → `#EXTGRP`; `tvg-logo` kept (http(s) only, never fetched); header/DRM hints → `needs_headers` ("may not play").
- **Stream URLs:** `ValidatedMediaUrl` (http/https with a host). **The stored URL is the trimmed playlist line, byte-for-byte**: `as_str()` returns the raw input; nothing is normalized. Lines over 4,096 bytes are rejected, never shortened.
- **Skipped and counted:** URL-less `#EXTINF`, non-http schemes, host-less/relative URLs, URLs > 4 KB, entries beyond 50,000.
- Text cleaned and capped at 200 characters. UTF-8/UTF-16 with BOM, any line endings. HTML, NUL bytes or no M3U structure → `InvalidPlaylist`.
- `core/M3u.kt` (the old Kotlin parser) is **no longer used** and is kept only until WP-9 cleanup.

## 5. Storage (`core/UserPlaylists.kt`, `core/PlaylistRepository.kt`)
All files live in `filesDir/live_playlists/` (app-private). File names are built only from ids matching `^u-(legacy|<uuid v4>)$`.

| File | Content |
|---|---|
| `<id>.bin` | cache v2: header (id, kind, source key, file name, title, addedAt, fetchedAt, skipped, count) and channels (incl. `tvgId`); tmp + fsync + rename. A read error **keeps** the file; only a foreign format or source deletes it |
| `<id>.rec`, `<id>.rec2` | playlist record (two copies, seq, crc32): kind, url/fileName, title, addedAt, favourites as 16-byte SHA-256 prefixes of the exact stream URL. ≤ 1 MiB (≤ 50,000 favourites); legacy ≤ 4 MiB (≤ 200,000) |
| `u-legacy.unav`, `.unav2` | unavailable legacy favourites with the exact original URL (≤ 48 MiB + 64 B, proven ≤ 1.5 × the legacy file) |
| `<id>.removed` | tombstone |
| `legacy.migrated` | marker plus cache fingerprint |
| `legacy.deferred` | deferral marker |
| `notices.bin` | pending one-time notices (not user data) |

**Commit rule:**
- A change is saved **iff `.rec` reads back equal to the intended bytes.** The check runs even after an exception or a failed rename.
- The UI keeps a saved change and reverts an unsaved one with a message.
- `.rec2` is then copied. If that fails, the id is "degraded" and repaired after 5 s, at the next change or at boot.
- Seqs never repeat. Equal seq with different bytes → `.rec` wins (deterministic).

**Recovery:**
- **L0/L1:** at least one valid copy; no loss.
- **L2:** both copies invalid → rebuilt from the cache header; favourites are lost and the notice names the playlist.
- **L3:** unreadable → `.bad` kept, notice.
- A read **error** (as opposed to invalid bytes) skips the id for that boot without renaming anything.
- An orphan `.bin` without any record is an add that never committed, and is deleted.

**Removal:**
- The tombstone is written and confirmed first; that is the acknowledgement.
- The data files are then deleted. The tombstone is removed only after every file is gone **and** a directory sync succeeded.
- Ids are never reused, so a removed playlist cannot reappear (qualified in §7).

## 6. Legacy "My playlist" migration (boot, `LegacyMigrator`)
| Step | What happens |
|---|---|
| M0 | delete the 7 old bundled caches by exact name |
| M1 | store load: janitor, reconciliation, recovery |
| M2 | no `playlist.json` → done |
| M3 | already migrated or removed → only verify or repair the cache (fail closed), then M8 |
| M4 | streaming pass over `playlist.json` (≤ 32 MiB, own bounded JSON reader). More than **200,000** playable channels or favourites → **deferred**: the file is kept, `legacy.deferred` is written, notice. Unreadable → renamed `.bad`, notice |
| M5 | classify each URL: unsupported scheme / > 4,096 B / malformed (CR, LF, NUL, `#`), then Rust acceptance in 50,000-entry chunks. Stored URL = Rust output = the legacy URL byte-for-byte. Write the cache and verify it |
| M6 | favourites: playable → record hashes; others → `.unav` entries with the exact URL. Both pairs must be **non-degraded** and verified by a read-only decode from disk |
| M7 | notice (if anything was not carried over), then the marker with the fingerprint, read back |
| M8 | only if the directory sync **succeeds** → delete `playlist.json`; otherwise keep it and retry next boot |

**Invariants I1–I9 are tested with fault injection at every step:** the legacy file is deleted only after everything is verified, there is one `u-legacy`, re-runs converge, there is no resurrection, no favourite is lost, and no URL is truncated.

Measured on the host JVM: migration of 200,000 channels in 773 ms.

Non-http(s) legacy channels (rtmp/rtsp/udp/rtp…) are not carried over and are counted in the notice; their favourites stay as Unavailable entries.

## 7. Security
- **Playlists:** the only download path is `engine.fetchPlaylist` (above). SAF files never touch the network.
- **Playlist fetch (WP-4a, 2026-11-24):** redirects are followed by Zinc Cast's own loop (`net/public.rs` `get_with_idle` + `next_hop`), not by reqwest. That way the peer address of **every** hop is checked, not only the last one. Only 301/302/303/307/308 are followed. A missing or malformed `Location`, a 6th redirect, an https→http downgrade, credentials, bad ports and non-public IP literals are refused before any connection. The LAN client and the stream/media-proxy client send no `Accept-Encoding` (identity bytes, byte ranges unchanged). Brotli was not added (owner decision).
- **Streams:** fetched only after a user tap. "Open in another app" allows only rtmp(s)/rtsp(s)/udp/rtp/http(s)/mms(h), with **no** URI read grant; other schemes are refused.
- **Untrusted text:** titles, groups, file names and URLs are shown as plain text only; no HTML, links or WebView.
- **Logs:** ids, counts and exception class names only; never URLs or tokens.
- **URLs in text and logs (WP-4a closure, 2026-11-24):** `core/UrlRedaction.kt` is the only way a URL reaches a user-visible text or a log line.
  - **Host only:** `playlistLabel` (host, or "playlist link") and `scrub` (every `scheme://…` becomes `scheme://host`; encoded `%3A%2F%2F`, including double-encoded, becomes `[link]`).
  - **What is removed:** userinfo, Xtream-style path credentials, query tokens and fragments.
  - **Why:** `Zui.displayHost` is no longer used on playlist, channel or cast paths, because it falls back to the complete URL when `java.net.URI` rejects it. This covers:
    - MainActivity;
    - the Live screen;
    - the Live channel sheet, source rows, the pasted-media sheet and saved-link titles (`ActionSheets`);
    - the remote sheet (`RemoteSheet`, including its last-error notice);
    - Home's resume row and featured card (`Zui.sourceLabel`; cast history stores channel URLs);
    - fallback titles from `Input.mediaTitle` (the notification, the lock screen and Home).
    - Both functions return the host only and never the URL.
  - **Hardening:** `scrub` also handles:
    - the core's raw excerpt of an unparseable URL, which may contain spaces;
    - `scheme:\\` and `_scheme://` forms;
    - scheme-relative `//user@host`;
    - an encoded `@` in userinfo, so the user name is never shown as the host;
    - input capped at 4,096 characters.
  - **Not covered:** Browser views (`BrowserScreen`, `BrowserSheets`, the page menu) still use `displayHost` for the user's own browsing address. They are outside this playlist-privacy scope.
  - **Saved titles:** titles saved that way by older builds are shown through `safeTitle`.
  - **Throwables:** logged by class name (plus the scrubbed message at boot), never with a stack trace.
  - **"Copy link":** still copies the full URL, because the user asked for it; the clip is marked sensitive.
  - **Tests:** `UrlRedactionTest` and `PlaylistPrivacySourceTest`.
- **Limits in texts:** links up to 16 MiB after decompression and ≤ 5 checked redirects; imported files up to 8 MiB.
- **Clipboard:** copied playlist and stream links are marked sensitive (`EXTRA_IS_SENSITIVE`, API 33+; IPTV links can contain credentials).
- **Bounds:** every file size or count is checked **before** reading or allocating (records, `.unav`, notices, legacy JSON depth/characters/channels).
- **Manifest:** unchanged (no new permission or component). "Clear browsing data" does not remove playlists.
- **Directory durability (qualified):** directory fsync uses `android.system.Os.open(dir, O_RDONLY[|O_CLOEXEC on API 27+])` + `Os.fsync`.
  - It is **not verified on a device**; JVM tests use a fake.
  - Against an app crash or kill, all guarantees hold.
  - Against power loss, they hold only if the directory sync succeeded. Otherwise an acknowledged removal, or the last saved change, can revert after power loss.
  - Legacy-file deletion and tombstone deletion **fail closed** either way.
- **Independent reviews (WP-2):** security-reviewer found no high or medium issues; the 3 lows and the relevant info item were fixed. android-reviewer findings were all fixed.

## 8. Tests (JVM, `android/app/src/test`)
| File | Covers |
|---|---|
| `LivePlaylistsTest.kt` | cache v2 (round trip, readVerified, path safety, no truncation, v1/foreign deletion, a read error keeps the file); FavoriteHash KAT; chips/Uncategorised; filter (case-insensitive, cancellation); **filter runner thread identity, debounce, cancellation ≤ 50 ms**; favourites view states, revert and unavailable search; import/status texts; **LegacyScaleTest G1–G6 at 200,000 channels** (G1 write 169 ms / read 206 ms; G2 p95 69 ms; G3 p95 ≤ 33 ms; G5 heap 78 MiB vs 71 MiB legacy; G6 no OOM at 512 MiB); LiveNav; loader incl. FILE mode |
| `UserPlaylistsTest.kt` | worst-case record sizes (20 × 1,000 and 20 × 50,000); two-copy commit × fault × fail/crash (UI outcome = reboot state); equal-seq conflict stable over 10 boots; recovery matrix; removal/recovery fault injection; directory-sync ordering; notices; legacy JSON reader; URL classification; Rust-parser exact-URL fidelity and refresh stability; legacy favourites 0…200,001; migration fault matrix (every fault proven to fire); 200k migration time; review regressions |
| `PlacementAndTlsConfigTest.kt` | static checks: no bundled sources, no `HttpURLConnection`/`PlaylistFetcher`, the filter runner on `Dispatchers.Default` with no `.filter` in the page, no image or network calls in Live UI, Stores never touches `playlist.json`, SAF without a persistable grant |
| `PlaylistBridgeTest.kt` | real Rust download and parse through the bindings (unchanged) |

Rust tests are unchanged (no Rust change in WP-2).

## Conditional refresh, progress and cancel (WP-4b)

Status (WP-4b): implemented and unit/JVM-tested; **not verified on a device** (D-11).

- **Conditional refresh:** Refresh sends saved `ETag` / `Last-Modified` validators only when the saved validators match the exact saved copy by fingerprint (channel count + SHA-256 of the serialised channels); otherwise it performs a full download. An HTTP 304 keeps the saved `<id>.bin` copy byte-for-byte, updates only `checkedAt`, and displays "Up to date" on the channel page. An HTTP 304 received without validators having been sent is treated as an error.
- **Redirects:** Saved validators are sent on every redirect hop, including cross-origin hops (security review note: they are opaque cache tokens, not credentials).
- **Progress stages:** `Connecting…`, `Downloading … MB` (including total size when known), `Reading N channels`, and `Finishing…` (never containing a URL). Progress is polled roughly every 250 ms from a lock-free in-memory snapshot and announced for accessibility only when the stage kind changes.
- **Cancel:** Cancelling on either the channel page or the add page stops the running download; the saved copy and its validators are kept and nothing is written. A cancel that arrives while the cache write is already running cannot interrupt that save. If nothing is saved and the download is stopped, the channel page shows "Playlist not loaded" ("The download was stopped.") with "Try again" (or "Import again").
- **Staleness:** A saved copy counts as fresh for 6 h from its download (`fetchedAt`) or last successful check (`checkedAt`); if the system clock moved back before those timestamps, it counts as stale.
- **Sidecar `<id>.val` files:** Stored per playlist alongside `<id>.bin` (with `.val.tmp` staging), removed when the playlist or cache is deleted; orphan `.val` files without a matching `.bin` are cleaned up by the store janitor.

## TV guide (2026-12-23)
- **Source:** the XMLTV links in the playlist's `#EXTM3U` line (`url-tvg`, `x-tvg-url`, `tvg-url`; at most two are used), or one link
  per playlist that the person adds under Playlist options › TV guide. No guide is bundled or suggested. Without a link nothing is fetched.
- **Fetch:** `engine.fetchGuide`, same network rules as a playlist (https, public addresses), plain or gzip, read as a stream; only the
  playlist's own channels from 6 hours back to 36 hours ahead are kept (`rust/crates/zinc-core/src/guide.rs`). Matched by `tvg-id`, or by
  name when the playlist gives no id.
- **Kept:** `files/live_guides/<id>.guide`, refreshed after 12 hours, or sooner when it runs out.
- **Shown:** one line in the channel's row (now, and next with its time) and both in the channel's sheet.
- A playlist saved before this version is downloaded once in full so that its guide link is seen.

## Known limitations
- **No device verification:** SAF with real providers, visuals, TalkBack, predictive-back animation, migration on a real upgrade, and `AndroidDirSync` (D-11).
- **Channel availability is not checked** (offline or geo-blocked streams; "may not play" for header/DRM hints).
- **LAN/https playlist links** are refused (public addresses only, at every redirect hop). Use Import a downloaded file.
- **Rust error texts keep URL paths** (`redact_url`; Rust unchanged). Kotlin therefore never shows or logs a core error message without `UrlRedaction.scrub` (see §7).
- **Logos** are not shown.
- **Timing gate G4** (cancellation ≤ 50 ms) failed once under full-suite GC load (it passed 2 of 3; recorded).
- **Rename and cache header:** after a rename, a cache written by an already-open loader keeps the old title in its header until the loader is recreated. This only matters for L2 recovery, where the name may revert (documented).
- **Page stack** is not restored after recreation (Live returns to its root).
- **`core/M3u.kt`** is unused and kept until WP-9.
