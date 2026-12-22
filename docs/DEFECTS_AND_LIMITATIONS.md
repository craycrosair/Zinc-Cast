# Zinc Cast — known defects and limitations register

> Living register (created 2026-11-26, WP-9). One row per open item. Close a row by moving it to "Closed" with the WP and
> evidence. Severity: S1 blocks a core journey · S2 major · S3 minor. "Device" = needs D-11 (device/emulator authorisation).

## Open defects
| ID | Sev | Area | Description | Evidence | Planned |
|---|---|---|---|---|---|
| DL-07 | S3 | Player | F-24 retry tuning not aligned with research (5× at 1/2/4/8 s; 15 s watchdog) | report 12 | Measure on LDPlayer Round 1 (research: "tune only from measurements", T-9); current values trace to measured failures (ZINC_CAST_PLAYBACK_RELIABILITY); no blind change |
| DL-08 | S3 | Server | F-22 share lifetime 12 h hard backstop; bind address = route towards the TV (a VPN capturing LAN routes makes the TV unreachable, no extra exposure). **Accepted (Batch D audit 2026-11-30):** tokens are peer-bound (wrong peer = 404) and LocalCastService revokes 60 s after playback ends | report 12; Batch D audit | accepted, no change |
| DL-16 | S3 | Queues | Add / play-next operations queued while a load is in progress are dropped if that load fails (callers are told; nothing is written) | WP-11 review C1 | by design, documented |
| DL-21 | S3 | Music | Artwork for a cancelled row may finish decoding if the platform ignores the CancellationSignal. Reviewed again 2026-12-22: no permit or lock is held, at most 4 loads run, the finished picture goes into the byte-capped cache and is not decoded twice. No code change needed | Batch A review; static review 2026-12-22 | monitor (device) |
| DL-26 | S3 | Tests | The cancel of an in-flight photo cast is tested since 2026-12-22 (`PhotoCastRun`, CastWiringTest). Still review-only: detecting on the MainActivity side that the TV stopped a photo by itself | Batch B C5 re-review R1 | Needs a TV (LIM-28) |
| DL-32 | S3 | Tests | Share rules (PhoneSharesTest), the receiver's verdict (`ChromecastMedia.servedState`) and stop-against-a-queued-start (`LatestStart`) are tested (CastWiringTest). Still review-only: that MainActivity calls them at the right moments, and Android's own `stopSelfResult` | Batch C C2b; 2026-12-22 | A real Chromecast |
| DL-35 | S3 | FFI | Deprecated fd-based `share_local_media` / `share_local_media_to(fd: i32)` exports remain beside `OwnedFile`; a future caller could double-close a reused descriptor. `OwnedFile.adopt` precondition (caller no longer owns the fd) is undocumented in the FFI docs | security review 2026-12-01 (S-L3) | Remove + document at the next approved binding regeneration (doc changes alter UniFFI checksums). Not part of the regeneration of 2026-12-22: the owner had not decided it |

## Missing features (approved, not built)
Chromecast (D-13): **implemented, host-tested** (Batch C, 2026-11-27…30); never run on a device or Chromecast (D-11);
the P-2d native rebuild (2026-12-01) is installed and matches the current bindings (LIM-02); no APK has been built yet. Legal/About screens (F-07): structure in WP-16; final text needs D-9.
All six destinations are now implemented (host-verified only): navigation + Videos (WP-10, six-destination reconcile),
three persistent queues (WP-11), Music + phone audio service (Batch A, 2026-11-26), Photos (Batch B, closed 2026-11-27).

## Limitations (by design or external)
| ID | Limitation | Reason |
|---|---|---|
| LIM-01 | No Android runtime verification since WP-1 (all WP-2…WP-6 behaviour host-tested only) | D-11 |
| LIM-02 | Packaged native libraries = **P-2d (2026-12-01)**, rebuilt from the current Rust (Batch D4: StreamHeaders/cast_with_headers, OwnedFile, DLNA volume range) to match the G3 regenerated bindings; validated on host only (61/61: ELF/ABI, 16 KB on 64-bit, 155 FFI exports, 47/47 UniFFI checksums), security-reviewed SAFE TO RUN, installed by the owner; never loaded on an Android device or emulator | D-11 / LDPlayer Round 1 |
| LIM-03 | AirPlay unsupported on Android; never claimed | D-13 |
| LIM-04 | Fire TV only via compatible DLNA receiver apps | D-13 |
| LIM-05 | DLNA: no per-vendor profiles, LG quirk only. A DLNA TV gets no subtitle files: there is no common way to offer them, so the app says "This TV can't show subtitle files from Zinc Cast." for every one (F-17) | needs TV testing |
| LIM-06 | Restricted platforms (YouTube, Netflix, …) and DRM content are never detected or cast | D-5/D-6, by design |
| LIM-07 | Browser detection limits: shadow-DOM media, Web Audio, frames without the reporter, timer throttling | WP-3 report |
| LIM-08 | D2D/backup exclusion unverified on device; OEM transfer tools may ignore platform rules | WP-6, device |
| LIM-09 | Native debug symbols stripped (F-19) | release phase, deferred |
| LIM-10 | Release (R8) build: compiles unsigned in CI since 2026-12-22 (4 ABIs); it was never installed or run, so the keep rules are unverified at run time | signing (D-11) |
| LIM-11 | Real WebView behaviours (pop-ups, renderer loss, data deletion) unverified | WP-5, device |
| LIM-12 | Off-machine archive: latest **P-1c 2026-11-27** (after Batch A + Batch B C1–C5, before P-2b; local verify 19/19 incl. restore simulation; uploaded by the owner; download-back verification waived, so the Drive copy is unverified; local copy `out/preserve-20261127c` kept). Earlier P-1/P-1b likewise | P-1 |
| LIM-13 | WP-10 navigation (two-tier ring, dial bead, stagger, 7-item rail, Go-to list) not rendered on any device or emulator | D-11 |
| LIM-14 | Landscape/short windows: the rail scrolls when 6 × 48 dp items do not fit (owner decision 2026-11-26; typical phone landscape now fits); rail labels hidden below 56 dp items. Behaviour on real landscape phones and in multi-window unverified | owner decision; D-11 |
| LIM-15 | Accessibility of WP-10 (TalkBack "n of 7", Switch Access, hardware keyboard/D-pad on ring, rail and Videos search focus) reviewed in code only, not exercised | D-11 |
| LIM-16 | Videos: Android 14 partial media access ("selected photos and videos") unsupported; needs READ_MEDIA_VISUAL_USER_SELECTED (manifest change, not approved) | WP-10 scope |
| LIM-17 | Videos: scan, ContentObserver auto-refresh and thumbnails unverified against a real MediaStore | D-11 |
| LIM-18 | Queues: persistence across real process death/restart, fsync/rename durability on device storage, and the queue sheet/player UI are host-tested only (JVM fakes) | D-11 |
| LIM-20 | Queue playback is phone-only: casting plays the selected item; no automatic advance on the TV (needs engine end-of-media events) | WP-11 scope |
| LIM-21 | Queue next/previous are on the player screen only; no MediaSession/notification/Bluetooth next-previous for queues | WP-11 scope; audio service WP |
| LIM-22 | A queued video deleted from the phone shows a playback error with Next; the queue is not pruned automatically | WP-11 scope |
| LIM-23 | Music (library, permission flows, background service, notification/lock-screen/Bluetooth controls, audio focus, process-death resume) is host-verified only; FGS behaviour on Android 12+ background starts reasoned from code, not run | D-11 |
| LIM-24 | Music notification is visible on the lock screen (title/artist/artwork), media-player convention; owner may request a private variant | owner choice |
| LIM-25 | Casting a song: DLNA (musicTrack) or Chromecast (Batch C2, phone file served to the Chromecast); no automatic advance on the TV (LIM-20) | scope |
| LIM-26 | Music library = MediaStore IS_MUSIC only (ringtones/recordings excluded); no lyrics, playlists files, equaliser or gapless tuning | scope |
| LIM-27 | Photos (Photo Picker, persisted grants across restart, unavailable-photo handling, EXIF decoding, viewer, slideshow incl. screen-on/background pause, TalkBack, DLNA photo cast + TV slideshow) is host-verified only; the photo cast also needs the P-2b native libraries on a device | D-11 |
| LIM-28 | TV slideshow ends automatically on a TV-side stop only after the renderer reported PLAYING/PAUSED for the cast; renderers that never report PLAYING for images never auto-end it. Stopping while a photo is mid-handoff cancels the app side, but a request already sent may still show that photo (no engine stop) | needs TV testing |
| LIM-29 | Photos grant reconcile releases every single-file read grant that is not in the Photos queue. Folder grants (the player's subtitle folders) are kept since 2026-12-22; any future feature that keeps single-file grants must be excluded | design (documented in code) |
| LIM-30 | Photos: max 500 photos (120 on API 26–29: persisted-grant budget); picker limits depend on the platform/Play services; the TV sees a generic "Photo n" title (queue position); wide-gamut colour in cast JPEGs not checked | scope |
| LIM-31 | Chromecast needs Google Play services (absent → Chromecast hidden, DLNA unaffected) and uses Google's Default Media Receiver (no custom receiver); receivers without a private/link-local IPv4 address can't get phone files (message shown) | D-13 / design |
| LIM-32 | One active target: a Cast session started from Android's output switcher is ended; the DLNA engine keeps polling the previously selected DLNA TV while suppressed (no deselect API) | design (Batch C C1) |
| LIM-33 | Chromecast fetches remote links itself: Live TV and Browser links work only if the source allows the Default Media Receiver (https/CORS for HLS/DASH); sources that need request headers are not proxied to a Chromecast (planned C2 item not built) | external / scope |
| LIM-34 | Chromecast runtime behaviour is host-only: receiver fetch of LAN http media, status/end detection for photos and audio, URL comparison in `receiverState`, session resume after Wi-Fi drops, background foreground-service start (Android 12+) all need a phone + Chromecast | D-11 |
| LIM-35 | Phone files to a TV (DLNA or Chromecast) travel as plain HTTP on the LAN; the title reaches the receiver and, for Chromecast, Google's receiver; Cast SDK usage logging goes to Google — see `docs/PRIVACY_AND_DATA_SAFETY_NOTES.md` | design / external |
| LIM-36 | A Chromecast share ends 60 s after the receiver stops playing the file or no session exists (fail-closed), so Undo/Play again after that re-shares; a session the Cast framework is resuming keeps its share | design (Batch C C2b/C2c) |
| LIM-37 | Cancelling a DLNA cast of a phone file (Cancel, a newer cast, the Activity closing) ends that file's share: if the TV had already received the play command it then gets 404 (same rule as Chromecast's unloaded share; fail-closed) | design (Batch D1) |
| LIM-38 | Browser detection: a sandboxed (opaque-origin) iframe's report can't be origin-checked; it is used only while no verified frame of the origin it claims has reported, never as the main frame, and is evicted first | design (Batch D1, F-23) |
| LIM-39 | DLNA volume range (DL-05): a transient SCPD fetch failure keeps the 0–100 default for the rest of the session; a device-declared range is trusted as device data | design (Batch D4) |
| LIM-40 | Playlist request headers (DL-06) are also sent to public redirect targets and segment hosts of that stream (as VLC does); reqwest strips only Authorization/Cookie on cross-host redirects | design (ADR-0002) |
| LIM-41 | LDPlayer cannot verify TalkBack speech (TalkBack not installed; installing needs an unapproved download) or Wi-Fi loss via `svc wifi disable` (network agent stays up; use airplane mode). `CompactHeader` gesture handling is emulator-verified only (JVM tests cover `decide`/`isCompact`/`useRail`) | emulator (LDPlayer R3, 2026-12-03) |
| LIM-42 | Browser history after a restart: all tabs share 300 KB of saved history (Android's limit for saved state is about 1 MB for the whole app). A tab that doesn't fit comes back with its current page only. Forward from the start page is lost on a restart | design (2026-12-22) |
| LIM-43 | Double-tap seek: the interval applies to double-taps only; the ±10 s buttons (screen, picture-in-picture, notification, TV remote) stay at 10 s. After a double-tap each further tap adds a step. A single tap shows the controls after 300 ms | design (2026-12-22) |
| LIM-44 | Chromecast remote (volume, mute, standby, stale-command rules) is tested against fakes only | needs a Chromecast |
| LIM-45 | DLNA eventing (GENA), volume and mute in the remote, and adaptive polling are tested against a scripted TV on the host only. A change made with the TV's own remote shows within about 5 s on a TV that sends no events | needs a real DLNA TV |
| LIM-46 | Subtitle files on a Chromecast: only beside a video stored on the phone, one file (the one last chosen in the player, with its timing offset), SRT, ASS/SSA or WebVTT but not TTML. Positions, colours, fonts, karaoke and drawings are dropped. A new offset takes effect with the next cast. No real Chromecast has shown one yet | scope, needs a Chromecast |
| LIM-47 | A photo from a cloud provider is copied to the cache before a full-size decode (up to 256 MB, deleted at once afterwards); a larger one is read in place and can still delay the next photo | design (DL-25) |
## Closed
| ID | Closed by | Evidence |
|---|---|---|
| Browser Back left for Home while pages were still in the history (owner report, P1) | 2026-12-22 | Link-opened tabs had no opener, restored tabs and tabs whose renderer ended lost their history, a page was unknown until it arrived, no start-page step. `core/BrowserBack.kt`, BrowserScreen. BrowserBackPolicyTest; BrowserBackTest on an Android 15 emulator (12 of 18 fail on 6f1c68e, all pass after). Real phone pending |
| DL-01 / F-10 ring blur blanks the web page | 2026-12-22 | The gate from Batch 2 asked which destination is current; while the page faded out that was already Home. It now asks whether a WebView is on screen (`BrowserScreen.isWebViewShown`). BrowserBackTest.theNavigationRingLeavesThePageAlone (emulator). Owner device check pending |
| DL-02 stale "Updated" row | 2026-12-22 | Root cause: a refresh answered "not modified" (HTTP 304) stores only a new check time, and the row read the download time and was not redrawn. `FilePlaylistCache.info`; SavedPlaylistInfoTest |
| DL-25 slow cloud photo delays other full-size photos | 2026-12-22 | `PhotoSource` fetches it before the one decode turn is taken; swiping away closes the stream. PhotoSourceTest (incl. a stuck stream). A real cloud photo is device-pending |
| DL-33 channel headers lost after process death | 2026-12-22 | The cast record keeps only "needs headers"; the values are looked up in the saved playlist (`ChannelHeaders`), or the user is told to add the playlist again. Never logged or copied. SavedPlaylistInfoTest |
| DL-34 old file imports without headers | 2026-12-22 | Detected per playlist, only when a channel needs them; the row says "Import again to play all". Nothing is deleted or migrated. SavedPlaylistInfoTest |
| DL-37 Photos under the Dock in landscape | 2026-12-22 | What doesn't fit as list padding follows the last row (`CompactHeader.applyBottomPadding`). ScreensTest (emulator, 3 to 41 photos) |
| DL-38 pending cast selection untested | 2026-12-22 | `PendingCasts` holds one ask of any kind; CastWiringTest |
| DL-39 Clear History failure path | 2026-12-22 | `HistoryClear`; also fixed: the restored history was only in memory and the next save dropped it from the disk, and leaving the screen midway skipped the restore. HistoryClearTest, ScreensTest (emulator) |
| Banner margins changed in place (Batch 2 note) | 2026-12-22 | `MainActivity.placeBanner` assigns new layout params, so start/end are resolved again. Static-reviewed |
| `cancellationLatencyWithRealThreads` flaky | 2026-12-22 | Test synchronisation defect: the first filter could finish before the second submit. It now waits midway for it; bounds unchanged, real threads kept. Added `theLatestSubmitAlwaysWinsWhateverTheTiming` (300 rounds, random timing). What remains: the CPU-time bound (50 ms) depends on the JVM's thread clock |
| Player audit, Stage B2: subtitle folder access released by Photos; background sound service on a quick leave and return; recovery resumed a paused video; A-B repeat missed short loops and the end | 2026-12-22 | PhotoLibraryTest, PlayerStageBTest, PlayerUxTest (emulator) |
| DL-36 versionCode identical for pre-release and final with the same BUILD | Batch E1 (owner delegated 2026-12-01) | BUILD ranges by stage (alpha 1-29, beta 30-59, rc 60-89, final 90-99) + ledger `android/version-history.txt` (unique, strictly increasing, stage order per version, current above the last record), enforced in `app/build.gradle.kts` and VersionPolicyTest |
| DL-03 No watchdog between beginClearing() and deletion (browser could stay locked) | Batch D2 | boot wait 20 s, failures caught, pending marker resumes next start; `CLEAR_UNFINISHED` / `CLEAR_UNFINISHED_PARTIAL` (batchD-fix1); MemoryTrimTest, BrowserUiTest; android review 2026-12-01 verified |
| DL-04 Saved tabs dropped by a double rotation during the IO hop | Batch D2 | pending tab restore kept across a second rotation; android review 2026-12-01 verified |
| DL-05 F-16 DLNA volume assumed 0–100 | Batch D4 | RenderingControl SCPD `Volume` allowedValueRange read (LAN-only, 256 KiB / 5 s), 0–100 mapped onto it, fallbacks to 0–100 (`dlna/actions.rs` VolumeRange, `session.rs`); Rust tests; security review 2026-12-01. TV unverified; residual LIM-39 |
| DL-06 F-18 per-entry playlist headers discarded | Batch D4 + D4 Kotlin | ADR-0002: validated StreamHeaders (UA/Referer/Origin) captured by both parsers, phone player (Media3 UA split), DLNA via relay/proxy (`cast_with_headers`), Chromecast refused with a message; Rust + JVM tests; Referer-on-redirect fix (batchD-fix1). Device/TV unverified; residuals DL-33, DL-34, LIM-40 |
| DL-11 `core/M3u.kt` unused | Batch D cleanup (owner-approved deletion) | deleted with LogicTest.M3uTest; copy in `backups/batchD-cleanup-20261130` |
| DL-12 No `onTrimMemory` handling | Batch D2 | `core/MemoryTrim` registry + `ZincApplication.onTrimMemory` (artwork ×4, PhotoLoader ×2, Videos thumbs); MemoryTrimTest |
| DL-13 Videos auto-refresh had no maximum wait | Batch D3 | `VideoLibrary.rescanDelay` 3 s maximum; VideoLibraryTest |
| DL-14 Two "Other" chips (real folder + no folder) | Batch D3 | videos without a folder show "No folder"; test |
| DL-15 QueueSheet LOAD_FAILED inline message unreachable | Batch D3 (accepted) | the `when` branch is required for exhaustiveness; no behaviour; the Failed state shows its own message + Try again |
| DL-17 `ic_zinc_radio.xml` unused | Batch D cleanup (owner-approved deletion) | deleted; copy in `backups/batchD-cleanup-20261130` |
| DL-18 No test for restoring an old "RADIO" screen name | Batch D3 | `Screen.restorable` + NavigationModelTest |
| DL-19 Live TV timing test flaky under memory pressure | Batch D2 | cause: max of 20 samples used as p95; nearest-rank p95 over 40 `nanoTime` samples, limits unchanged; full suite green in 5 runs 2026-12-01 |
| DL-22 Cast-copy decode outside the full-decode gate | Batch D2 | `PhotoMedia.writeCastCopy` under the shared one-at-a-time gate |
| DL-23 Detached fd could leak if the cast was cancelled before the Rust future ran | Batch D4 + D4 Kotlin | `OwnedFile.adopt` immediately after `detachFd`, `shareFile/shareFileTo` take it once, `discard()` in finally (ADR-0002); Rust tests + ZincBridgeTest (cancel-before-share, refused-after-take, no double close); android + security reviews 2026-12-01: no leak/double-close path. Residual DL-35 |
| DL-24 Cast-copy JPEG kept for the whole cast | Batch D2 | copy deleted after the cast attempt; retries re-copy; android review verified |
| DL-27 Privacy test checked the source manifest only | Batch D5 + batchD-fix1 | `verify<Variant>MergedManifestPermissions` allowlist before unit tests, `check`, `assemble*`, `bundle*`; ran 2026-12-01 (report `build/reports/manifest/debug-permissions.txt`) |
| DL-28 `UnavailableScreen.kt` unused | Batch D cleanup (owner-approved deletion) | deleted; copy in `backups/batchD-cleanup-20261130` |
| DL-29 Filter cancellation latency test flaky | Batch D2 | bound on worker CPU time between the last passing check and the throw (wall printed); suite green 2026-12-01. Note: no longer measures submit→stop wall latency (accepted, android review A-L7) |
| DL-09 / F-23 WebMessageListener origin `*` accepted any frame's claims | Batch D1 | `FrameReports.accept/key/ordered` (claimed frame URL must match WebView's sourceOrigin; opaque reports never override or outrank verified ones; item/length caps); FrameReportsTest 7; security re-review PASS |
| DL-20 Exported MainActivity cast any URL from any app (`ACTION_CAST`) | Batch D1 | `core/CastIntents.kt` per-process nonce from PlayerActivity, constant-time check, extra removed; CastIntentsTest 3; security re-review PASS |
| DL-30 Replay after revoke cast a dead served URL (404) | Batch D1 | app-scoped `PhoneShares` (16-entry served→phone URI history, survives recreation); replay always re-shares the phone file; PhoneSharesTest |
| DL-31 Idle timer revoked whatever was shared | Batch D1 | `PhoneShares.revokeIfCurrent` + cast tokens/deferred revokes, `ShareIdleWatch` generation per start, `stopSelfResult`; PhoneSharesTest (incl. the old-timer race); android + security re-reviews resolved |
| DL-10 About line said Chromecast "isn't supported yet" | Batch C docs | `SettingsScreen.kt` About text (DLNA + Chromecast, Play services, AirPlay unsupported) |
| Batch C review findings (C1: 2 High, 4 Medium, lows; C2: share outliving the cast, DLNA event revoking a Chromecast share, provider MIME types, refused link revoking a playing share, cancel leaving the share, misleading messages, MIME header injection, stale refusal text, suspended-session revocation) | Batch C C1b, C2b, C2c | `~/ZincCast-Setup/tasks/batchC-cast/BATCH_PLAN.md`; residuals DL-29…DL-32, LIM-31…LIM-36 |
| F-14 dataExtractionRules | WP-6 | `tasks/phase2-wp6-privacy/WP6_REPORT.md` |
| F-12 docs drift | WP-9 | `tasks/phase2-wp9-docs/WP9_REPORT.md` |
| WP-11 review findings (failed load could overwrite queue; end-of-queue resume; long MIME reset; truthful add messages; sheet leak; wrong-item position) | WP-11 C1/C2 | `tasks/phase2-wp11-*`, re-review 2026-11-26 |
| Batch A review findings (FGS demote/re-promote crash risk, STOP promotion, ENDED handling, double open, rescans on resume, command loss during start, cast pause timing, permanent-denial detection, artwork efficiency, error counter, toggle during call) | Batch A C1/C2 | `tasks/batchA-music/BATCH_A_REPORT.md` |
| Cast log printed local video titles (pre-existing, from local casting) | WP-10 C1 | `MainActivity.castMedia` logs "local video" for content:// and file:// |
| LIM-19 Music/Photos queues without UI | Batch A (Music queue UI), Batch B (Photos workspace = Photos queue) | `BATCH_A_REPORT.md`, `tasks/batchB-photos/BATCH_B_REPORT.md` |
| Batch B review findings (extreme-aspect memory, grant budget/tri-state, lint RepeatOnLifecycle, slideshow lifetime/Activity leak, picker crash API 30–32, single cast path, TV-end stop, cast-copy cleanup + deletion race, fd leak on getType, stop not cancelling in-flight cast, grant reconcile vs add race, no-TV error message, "too large" message, concurrent full decodes, test fixture) | Batch B C1–C5 | `tasks/batchB-photos/BATCH_B_REPORT.md`; residuals DL-22…DL-28, LIM-27…LIM-30 |
