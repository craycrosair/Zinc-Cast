# Zinc Cast: Playback and Live TV reliability

Date: 2026-11-19 · Base: `7f77d97` (plus the uncommitted Live playlists / phone player work in
the tree) · Scope: the phone player (`android/.../player/`), Live TV playback on the phone, and
cast-readiness of live channels.

All evidence is in `docs/evidence/playback-reliability/`. Every playback result in this document
comes from real media played through real decoders on the test device. Nothing was simulated.

---

## 1. Summary

**Verdict:** the real playback defects that the evidence supports are fixed and verified on the
device. Some limitations remain (§12). The main one is that the only test device is an **x86
LDPlayer emulator**, so decoder results will differ on ARM phones.

| Area | Before (measured) | After (measured) |
|---|---|---|
| MKV without `Cues` (live recordings, some muxers) | not seekable: no skip buttons, dead timeline | seekable; ±10 s, seek bar and paused seek/resume verified; chapters exposed |
| Skip increments | 5 s back / 15 s forward | 10 s / 10 s, labelled for TalkBack |
| Extension-less HLS links (7 of 7 such https entries in the Indian playlist) | all failed: "container unsupported" (misrouted to the progressive extractor) | all 7 play |
| Channel with MP2 audio the phone can't decode (4TV News) | whole channel failed | video plays; "No sound: … MPEG audio Layer II (MP2) couldn't start" |
| DD Malayalam (malformed `CODECS=",mp4a.40.2"`) | sound only, black screen, no explanation; Media3 never exposed the video track | manifest repaired, so the MPEG-2 video track is exposed; the test device has no MPEG-2 decoder, so it says "Sound only: no decoder for MPEG-2 video" |
| MPEG-2 file / stream with no decoder | 20 s of nothing, then ENDED, black | immediate "This phone has no decoder for this stream (MPEG-2 video)" |
| TLS failures (3 Malayalam channels) | "Can't reach this video. Check this phone's internet connection" | "secure connection failed verification…" (TLS still verified, nothing bypassed) |
| HTTP 404 (3 Malayalam channels) | "may be offline or blocked in your region" | "server says this stream doesn't exist (HTTP 404). The playlist entry is probably out of date" |
| Segment 404 in the middle of a live stream | n/a (found during this work, see RC-9) | retried, bounded; Magnavision TV played 90 s through 4 segment 404s |
| Network outage of 75 s | old code showed an error and stopped | "Offline. Waiting for a connection…", then resumed by itself 10.5 s after the network returned |
| Endless spinner | possible: no stall detection | stall watchdog (30 s without network bytes), then bounded retries, then a clear error |
| Brightness / volume | none in the player | window-only brightness (system setting never written, verified), media-volume panel, hardware keys, player-level mute, drag gestures and visible buttons |
| Channel up/down in the player | none | previous / next channel from the list the channel was opened from; "Next channel" on errors |
| Fullscreen button | n/a | added; a recursion bug in the first version was caught by the UI test and fixed |

What did **not** change, and why:
* **Malayalam playback count is the same (49 of 63 play) before and after on this device.** The
  original player already decoded every reachable https channel except DD Malayalam. Malayalam
  failures are upstream or policy failures:
  * 3 × HTTP 404;
  * 3 × invalid TLS certificates;
  * 5 dead `http` hosts;
  * 2 live `http` streams that the built-in player refuses by policy.

  The fixes for Malayalam are accurate failure reporting, the DD Malayalam manifest repair, and
  recovery behaviour. This report does not claim more.
* **Buffer sizes were not changed.** Every rebuffer measured (§8) is caused upstream: the
  source takes most of a segment's duration to deliver it. A bigger buffer only delays the
  stall. Instead, the player now measures this and tells the viewer.
* **No new codec library was added.** See the evaluation in §10.

---

## 2. Test setup and method

**Device.** `G82U8` over adb, Android 14 (SDK 34), x86_64.

The codec logs show that this is the **LDPlayer emulator**:
`LDDec createSoftOMXComponent OMX.qcom.video.decoder.avc`. Its "hardware" `OMX.qcom` AVC/HEVC
decoders are therefore emulated.

The decoders available at runtime are listed in the first line of every `device/*.jsonl` file.
The device has no MPEG-2 decoder, and the `OMX.google.*` entries it advertises are listed but do
not work.

**Network.** Home Wi-Fi (the device is on the same LAN as the host).

**Harness.** `android/app/src/androidTest/.../PlaybackMatrixTest.kt` (instrumented, runs in the app
process):
* plays each case onto a real `Surface` and records the stage reached, time to first rendered
  frame, decoders initialised, tracks and their support, seekability, segment timings,
  rebuffers, live offset and the error chain;
* `mode=baseline` rebuilds the player **exactly** as `PlayerActivity` built it at `7f77d97`;
* `mode=production` uses the shipping `PlaybackController`, so what is measured is what ships;
* a case passes only if a frame was rendered (or, for audio-only media, the position advanced);
* `http` links are recorded as "sent to another app" in both modes, because that is what the app
  does with them.

**Playlists** are downloaded and parsed on the device by the production Rust engine
(`engine.fetchPlaylist`), so playlist download, M3U parsing and URL extraction are part of every
Live TV run.

**Host-side stage probe** (`tools/probe.py`, Python stdlib, TLS verified). Per channel it follows
redirects and records TLS, manifest, multivariant/variant, encryption, fMP4, segment fetch and
the transport-stream PMT (codec types).

**Cast readiness** (`rust/crates/zinc-core/tests/live_channels.rs`, opt-in) runs the production
`source::check`, the same policy and HLS probe the TV relay runs before casting. No TV was used
in this audit (§9).

**Samples.**
* The IETF Matroska test suite `test1`–`test8`. `test4` is a live recording; `test6` has no
  `Cues`.
* `test2_chapters.mkv` and `test6_chapters.mkv`: real media with a real `Chapters` element
  appended (`tools/add_chapters.py`; only the Segment size changes).
* test-videos.co.uk Big Buck Bunny in H.264, H.265, AV1, VP8 and VP9.
* filesamples.com AVI, MOV, MPG, TS, FLV, 3GP, MKV and WebM.
* Public HLS/DASH test streams (Apple, Akamai, DASH-IF).

**A harness bug found during the audit, and discarded results.** The first full run reported many
`DECODER_INIT_FAILED` errors. Logcat showed `nativeWindowConnect returned an error: No such
device (-19)`: the harness had not kept its `SurfaceTexture` referenced, so garbage collection
abandoned the output surface. The results of that run are kept in
`device/invalid-run-surface-gc/` for transparency and are **not** used anywhere in this report.
All runs below come from the fixed harness.

---

## 3. Root causes

| ID | Defect | Root cause (evidence) |
|---|---|---|
| RC-1 | MKV has no working skip controls or seek bar | Media3 `MatroskaExtractor` emits `SeekMap.Unseekable` when it can't reach `Cues` (bytecode of 1.9.4; `files-baseline`: `test4`/`test6` `seekable=false`). `PlayerView` then hides ±skip and disables the timeline. Media3 has no Matroska chapter support |
| RC-2 | Extension-less live links fail | `DefaultMediaSourceFactory` infers the type from the URL only; `https://jmp2.uk/stvp-…` (redirects to HLS) went to the progressive extractor → `UnrecognizedInputFormatException` (`iptv-org-in-noext-baseline`: 7/7 FAIL) |
| RC-3 | DD Malayalam: black screen with sound, no message | Multivariant playlist declares `CODECS=",mp4a.40.2"` (empty video entry): Media3 treats the variant as audio-only and never creates the video track (`iptv-org-mal-baseline` tracks: AAC only). The video itself is MPEG-2 (PMT stream type 0x02), and this device has no decoder for it |
| RC-4 | Unsupported tracks fail silently | Media3 skips tracks without a decoder: MPEG-2 TS reached ENDED after 20 s with no frame; MKV with unrecognised video played sound only; no error raised |
| RC-5 | A channel with undecodable audio fails entirely | A renderer error is fatal for the whole player: 4TV News' MP2 audio decoder fails to initialise although its H.264 video decodes |
| RC-6 | Wrong failure explanations | The old `describe()` mapped every `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED` to "check this phone's internet". The real causes were `SSLPeerUnverifiedException` (hostname mismatch) or `CertificateExpiredException`. Every 404 was "may be blocked in your region" |
| RC-7 | Slow, wrong-looking failures | Media3's default policy retries TLS failures and 403/404 several times with up to 5 s delays before reporting, so a spinner showed for a dead link |
| RC-8 | Possible endless spinner | No stall detection: a source that keeps a connection open but delivers nothing is never reported |
| RC-9 | (Introduced, then fixed during this work) mid-stream segment 404 ended live playback | The first version of the new retry policy treated every 404 as permanent; on live HLS the newest segment is sometimes listed before the CDN serves it (Magnavision TV) |
| RC-10 | No recovery from network loss | The old player only recovered from `BEHIND_LIVE_WINDOW`; any other network error stopped playback |
| RC-11 | No brightness / volume / channel controls | Not implemented |
| RC-12 | `http` channels never play in the app | The network security config refuses cleartext for Java traffic, and the built-in player uses it. Changed on 2026-12-23 with the owner's yes: §4.9 |
| RC-13 | Channels and films play without sound although the phone could play them | Some HLS lists name only the picture in `CODECS`. Media3 then prepares without looking into the stream and never finds the sound. The same happens the other way round |
| RC-14 | Broadcast streams stay black with sound | They have no clean restart picture (IDR), only recovery points; Media3 waits for one that never comes |
| RC-15 | Copy-protected video blamed on the phone | Protected tracks were reported as "no decoder" |

Root causes that were tested and **ruled out** on this device:
* **User-Agent requirements.** The 5 Malayalam entries that declare a browser User-Agent
  (`fta.ektv.in`) all play with `User-Agent: ZincCast`. The "may not play" hint stays, because it
  is a hint about what the playlist declares.
* **Segment fetch or redirect failures** on reachable https channels.
* **HEVC Main10** (Sun Surya HD plays).
* **AES-128 HLS** (Sony Yay! plays).
* **DASH** on the phone (meWATCH plays).

---

## 4. Implemented fixes

All playback logic is in `android/app/src/main/java/com/zinccast/app/player/`. The Rust core,
the UniFFI interface, the TLS verification, the network security config, the cast-session
architecture and the engine lifecycle are unchanged. No WebView and no second network stack or
media engine were added: the player is still Media3 over the platform's `HttpURLConnection`.

| File | What |
|---|---|
| `ZincPlayers.kt` | The single player configuration, used by the app and by the harness. Covers decoder init fallback (Media3), mid-stream decoder exclusion (`DecoderExclusions`), `ZincLoadErrorPolicy`, the stream-type sniff (`StreamType`), the HLS manifest repair (`HlsManifestFix` + `ZincMediaSourceFactory`), the MKV index hook, per-item request headers, a transfer clock for stall detection, and 10 s skips |
| `MatroskaIndex.kt` | Header-only Matroska scanner. Reads `Cues` presence, cluster positions and times, duration and chapters. Handles unknown sizes, resyncs over junk, is bounded, and never throws on malformed input |
| `MatroskaSeeking.kt` | Wraps Media3's `MatroskaExtractor` and replaces `Unseekable` with an `IndexSeekMap` for registered local files. Media3's own seek path is unchanged |
| `PlaybackFailure.kt` | Stage-accurate classification from the exception chain (TLS, DNS, connect, timeout, HTTP status, cleartext, manifest, container, codec, decoder, DRM). Also names the codec ("MPEG-2 video", "MP2"), decides whether a load error is transient, and turns unsupported tracks into a verdict |
| `PlaybackSession.kt` | Pure state: `PlaybackStats` (diagnostics), `RecoveryPolicy`, `StallDetector`, `ChannelQueue`, `Levels` |
| `PlaybackController.kt` | Owns the ExoPlayer and exposes a `StateFlow<UiState>`. Handles sessions, cancellation of stale work, recovery, waiting for the network, stall detection, the track-type fallback and structured logs |
| `PlayerActivity.kt` | Renders the state. Adds brightness and volume, gestures, chapters, channel up/down, Cast, fullscreen, the status chip, notices and the error scrim |
| `MainActivity.kt`, `LiveScreen.kt`, `LivePlaylistPages.kt` | Pass the tapped channel's list to the player. "Cast" from the player goes through the existing `castMedia` flow (renderer pick, replace confirmation) |

### 4.1 Brightness (RC-11)
* `window.attributes.screenBrightness` only: the system setting and auto-brightness are never
  written. Verified: `Settings.System.SCREEN_BRIGHTNESS` was 102 before and after the test.
* The override is kept across rotation and saved instance state. **Use system** returns to
  `BRIGHTNESS_OVERRIDE_NONE`. Leaving the player ends the override, because it belongs to this
  window.
* Controls: the top-bar **Brightness** button opens a panel with −, a slider, + and the level
  in %; a vertical drag on the left half does the same and shows an on-screen level.

### 4.2 Volume (RC-11)
* `volumeControlStream = STREAM_MUSIC`, so hardware keys control media volume even while paused
  (verified with a real `KEYCODE_VOLUME_DOWN`).
* The panel and the right-half drag set the same stream, and the slider follows changes made by
  the keys (content observer).
* **Mute** is the player's own volume, so the phone's volume is untouched. It survives rotation
  and player re-creation (verified).
* Audio focus and "becoming noisy" are handled by Media3, as before.

### 4.3 Gestures without conflicts
* Only clearly vertical drags (more than 2 × touch slop, |dy| > 2|dx|) are taken, and only if
  they start below the top bar, above the bottom controls and away from the screen edges
  (system gesture zones).
* Taps, horizontal moves and the timeline behave as before. No double-tap gestures are used.
  Every gesture has a visible button.

### 4.4 MKV seeking and chapters (RC-1)
* Before preparing a `content://` or `file://` item, `ZincPlayers.prepareItem` scans it if it
  starts with the EBML magic number (bounded to 4 s).
* If the SeekHead points at a real `Cues` element, Media3 seeks by itself and the scan stops at
  the first cluster (only chapters are read).
* Otherwise the cluster index is handed to Media3. Seeking lands on cluster boundaries, and
  Media3 then decodes forward to the exact position.
* Chapters (default edition; hidden and disabled atoms skipped; control and bidi characters
  stripped) appear as a **Chapters** list in the top bar. The previous/next buttons become
  previous/next chapter.
* Remote MKV without `Cues` stays unseekable (§12).

### 4.5 Format handling (RC-2, RC-3, RC-4, RC-5)
* **Stream type:** taken from the URL (`.m3u8`, `.mpd`, ignoring query strings) or the MIME
  type. Otherwise one 2 KiB `GET` reads the `Content-Type` and the first bytes
  (`#EXTM3U` / `<MPD`).
* **`HlsManifestFix`:** a `CODECS` list with an empty entry is dropped; well-formed manifests
  pass through byte for byte.
* **Track verdict:**
  * nothing decodable → immediate error naming the codec;
  * one track type undecodable → playback continues with a notice ("Sound only…" or "No
    sound…").
* **Decoder failures:**
  * an *init* failure goes to Media3's decoder fallback;
  * a *mid-stream* decode failure excludes that decoder for the session if another one exists;
  * if one track type's decoder can't start while the other type is present, that type is
    disabled and the other keeps playing.

### 4.6 Retries, recovery, stalls and offline (RC-6 to RC-10)
* **Loads (`ZincLoadErrorPolicy`):**
  * no retry for TLS errors, refused cleartext, parse errors, a missing file, manifest 4xx, or
    segment 401/403;
  * backoff 0.5 → 1 → 2 → 4 s for network errors, 408/429/5xx and segment 404/410;
  * at least 3 attempts for manifests and 4 for segments.
* **Player errors (`RecoveryPolicy`):**
  * at most 3 automatic attempts (1 s, 3 s, 6 s), and only for errors that can clear up;
  * a 404 counts as a hiccup only if the live session has already played;
  * after 30 s of healthy playback the attempt budget resets;
  * "behind live window" rejoins the live edge without spending an attempt;
  * offline: no attempts at all; the player waits for `ConnectivityManager` to report a
    network, then resumes.
* **Stall:** if the player is buffering and no network bytes arrive for 30 s, the stall is
  treated as a timeout and goes through the same bounded recovery. The chip shows
  "Connecting · N s" or "Buffering · N s" so a spinner is never unexplained.

### 4.7 Channel switching (§7 of the brief)
* One player per screen. A switch calls `PlaybackController.open`, which:
  * starts a new session number;
  * cancels pending preparation and retry jobs of the old session;
  * resets the track-type overrides and replaces the media item (Media3 releases the old
    source and cancels its loads).
* Loading feedback ("Opening…") is published before any I/O.
* The queue holds only channels the built-in player can open (https). It wraps around and
  remembers the last channel.

### 4.8 Player UI (§9 of the brief)
* **Hierarchy:**
  * top bar: Back, title, Chapters (when present), Brightness, Volume, Cast (http(s) links) and
    Open in another app;
  * centre: previous/next (chapter or channel; hidden otherwise), −10 s, play/pause, +10 s;
  * bottom: timeline (only when seekable), position and duration, subtitles, settings (audio
    and subtitle tracks, speed) and fullscreen;
  * a status chip and notices under the top bar.
* **Errors:** a full-screen scrim with the message and three stacked 48 dp actions (Try again,
  Next channel, Open in another app). The video controls are switched off while it shows.
* **Accessibility:**
  * every control has a label ("Back 10 seconds", "Next channel", "Return brightness to the
    system setting");
  * the status and notices are polite live regions, and each failure is announced once;
  * the controls don't time out while TalkBack is on;
  * the slider state is described ("53 percent");
  * text sizes are in sp.
* **Reduced motion:** controller animations are off when animator duration scale = 0.
* **Orientation:** the activity keeps `configChanges` (no restart on rotation). Fullscreen locks
  sensor-landscape; leaving fullscreen returns orientation control to the user.

Screenshots: `evidence/playback-reliability/screenshots/` (brightness and volume panels, a
cue-less MKV with chapters in portrait and landscape, the channel error with actions, the next
channel playing, non-fullscreen).

### 4.9 Own sound decoders, http streams and clearer reasons (RC-12 to RC-15, 2026-12-23)

Decided in `docs/decisions/ADR-0003-own-sound-decoders-http-streams-and-ad-blocking.md`.

* **Sound:** AC-3, E-AC-3, TrueHD, DTS (core), MP2, MP1 and ALAC play through FFmpeg's sound decoders when the phone has none or its own
  fails (`SoftSound.kt`, `cpp/zinc_audio.c`). DTS:X, DTS-HD extensions and Atmos objects play as their core.
* **http:** plays in the built-in player (`PlainHttp.kt`, `StreamHttp.kt`). The network security config is unchanged; everything else
  in the app still refuses http.
* **HLS lists** that name only the picture (without an `AUDIO` group) or only the sound (with a `RESOLUTION`) lose their `CODECS`
  (`HlsManifestFix.saysTooLittle`), so Media3 looks into the stream itself.
* **Transport streams** may start at a recovery point (`STREAM_FLAGS`).
* **Skipping:** .ts files with a sparse clock and constant-bitrate sound files without an index can be skipped through.
* **Reasons:** copy protection, "not allowed in your country" (HTTP 451) and a stream that leads into the home network have words of
  their own.
* **Tests:** `StreamHttpTest` (host), `FormatsTest` (emulator: one tone per format, and its pitch is measured at the decoder's output).

---

## 5. Format compatibility matrix

Measured on the test device unless marked *casting* (cast-readiness check, no TV). The decoders
are those Media3 initialised (`device/files-*.jsonl`, `device/remote-*.jsonl`).

| Container / format | Video codec | Audio codec | Local playback (before → after) | Casting (relay / TV) | Seeking (after) | Result |
|---|---|---|---|---|---|---|
| MP4 (local, https) | H.264 | — / AAC | plays → plays | progressive: handed to TV as-is | yes, accurate | ✅ |
| MP4 | HEVC | — | plays → plays | TV-dependent | yes | ✅ |
| MP4 | AV1 | — | plays → plays (c2.android.av1) | TV-dependent | yes | ✅ |
| MOV | H.264 | — | plays → plays | TV-dependent | yes | ✅ |
| 3GP | H.264 | — | plays → plays | TV-dependent | yes | ✅ |
| MKV with Cues (test2/3/5/7/8, local and https) | H.264 | AAC / MP3 | plays → plays | TV-dependent | yes | ✅ |
| **MKV without Cues** (test6, local) | VfW FourCC (not recognised by Media3) | MP3 | sound only, **unseekable** → sound only + notice, **seekable** | — | **yes** (after) | ⚠️ video codec unsupported by Media3 |
| **MKV live recording** (test4, unknown sizes, local) | not recognised | Vorbis | sound only, **unseekable** → notice, **seekable**, duration 78.1 s from the index | — | **yes** (after) | ⚠️ as above |
| MKV without Cues over https | — | — | unseekable → unseekable | — | no | ❌ limitation (§12) |
| MKV with chapters (test6_chapters) | — | — | chapters ignored → Chapters list, next/previous chapter | — | yes | ✅ |
| WebM | VP8 / VP9 | — | plays → plays (c2.android.vp8/vp9) | TV-dependent | yes | ✅ |
| AVI | MPEG-4 Part 2 (FMP4) | — | plays → plays (c2.android.mpeg4) | TV-dependent | yes | ✅ |
| MPEG-TS (file) | MPEG-2 | — | 20 s no frame, then ENDED → "no decoder for MPEG-2 video" at once | relay (TS): yes, TV decodes | — | ❌ device has no MPEG-2 decoder |
| MPEG-1/2 elementary stream (.mpg) | MPEG-2 | — | container unsupported → same, now named | — | — | ❌ no Media3 extractor for raw ES; no decoder |
| FLV | Sorenson H.263 | — | container unsupported → same, now named | — | — | ❌ Media3 FLV reads H.264/AAC only |
| HLS TS, multivariant (Apple bipbop) | H.264 | AAC (AC-3/E-AC-3 renditions not decodable, skipped) | plays → plays (TTFF 2.0 → 1.1 s) | relay: TS + muxed audio yes | yes (VOD) | ✅ |
| HLS fMP4 / CMAF | H.264, HEVC | AAC | plays → plays | relay: refused → remuxed to MPEG-TS (2026-12-23, host-tested) | yes | ✅ phone / TV-pending |
| HLS AES-128 (Sony Yay!) | H.264 | AAC | plays → plays | relay: refused → decrypted with the open key (2026-12-23, host-tested) | live | ✅ phone / TV-pending |
| HLS with separate audio rendition (17 Malayalam channels) | H.264 | AAC | plays → plays | relay: refused → both tracks joined (2026-12-23, host-tested) | live | ✅ phone / TV-pending |
| HLS without `.m3u8` in the URL | H.264 | AAC | **container unsupported → plays** (7/7) | relay probes by content | live | ✅ (fixed) |
| HLS with malformed `CODECS` | MPEG-2 | AAC | video track hidden → exposed (no decoder on this device) | relay refused (separate audio) | live | ⚠️ |
| HLS with MP2 audio (4TV News) | H.264 | MPEG-1 Layer II | **fails → plays video, "No sound"** | relay: TS, TV decodes | live | ⚠️ |
| DASH (Akamai bbb) | H.264 | AAC | plays → plays | **not castable** (DLNA) | yes | ✅ phone |
| DASH referencing `http://` segments (DASH-IF TC1) | — | — | fails (cleartext) → fails, named "insecure (http)" | — | — | ❌ policy |
| DASH (BBC, English list) | HEVC | AAC | 1 plays; 6 × HTTP 403 (entries labelled `[Geo-blocked]` upstream), 1 × 404 | — | live | upstream |
| Any `http://` stream | — | — | sent to another app (both) | relay fetches http: yes | — | policy (§12) |

Subtitles: MKV `S_TEXT/UTF8` (test5) is offered in the subtitle menu (Media3). HLS/DASH subtitle
renditions are offered by Media3 as before. No subtitle-specific defects were found or changed.

---

## 6. Malayalam channel results

Source: `https://iptv-org.github.io/iptv/languages/mal.m3u`. Downloaded and parsed on the device
by the Rust engine (63 channels, 0 skipped, about 1.7–2.0 s). Each channel was played on its own
player for up to 30 s to the first frame, then observed for 12 s. Query strings are redacted
(`?…`). "Before" is the baseline replica of the player at `7f77d97`; "After" is the production
controller. "Cast" is the relay's pre-cast check; no TV was used.

**Totals (both runs):**
* 49 play;
* 1 plays sound only (DD Malayalam: MPEG-2, no decoder on this device);
* 3 HTTP 404, an upstream problem;
* 3 TLS failures (Shalom America and Shekinah TV: certificate not valid for the host; Garshom
  TV: certificate **expired**);
* 7 `http` entries that the app hands to another app:
  * 4 refuse the connection (Cartoon Network HD+, Discovery HD, Nickelodeon, Pogo);
  * 1 times out (Sonic);
  * 2 are live (Kalika TV, Vision (India)) and castable through the relay.

**What changed for Malayalam:**
* the 3 TLS failures were previously reported as "check this phone's internet";
* the 3 HTTP 404s were previously reported as "may be blocked in your region";
* the DD Malayalam video track is now exposed and explained;
* mid-stream segment 404s and network loss are now recovered;
* channel up/down works from the list.

**Unverified:**
* sound on UTV Palakkad (decoder `c2.android.mp3` started for stream type 0x04; audio output
  was not measured) and on KCL TV (MPEG audio 0x03);
* DD Malayalam on a phone that has an MPEG-2 decoder;
* all channels on an ARM phone;
* playback on a TV.

| # | Channel | Source (redacted) | Reachable | Format | Codecs (device) | Before | After | Cast (relay check) | Failure stage / reason |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 24 News (576p) | `https://mumt07.tangotv.in/zHjX9OFlTWENTYFOURNEWS/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 962 ms) | plays (first frame 943 ms) | Ready | — |
| 2 | Amrita TV (720p) | `https://ddash74r36xqp.cloudfront.net/master.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 732 ms) | plays (first frame 780 ms) | Ready | — |
| 3 | Anand TV (United Kingdom) (720p) [Not 24/7] | `https://live-anandtv.anandmedia.net/anandtvapp/anandtv/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 776 ms) | plays (first frame 378 ms) | Ready | — |
| 4 | Asianet HD (1080p) | `https://da86m1sqpm3o0.cloudfront.net/28072023/smil:starasianet.smil…` | yes | HLS / TS | H.264, AAC | plays (first frame 824 ms) | plays (first frame 739 ms) | Ready | — |
| 5 | Asianet Middle East (576p) | `https://fta.ektv.in/live/697/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 791 ms) | plays (first frame 734 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 6 | Asianet Movies (396p) | `https://da86m1sqpm3o0.cloudfront.net/28072023/smil:asianetmovies.sm…` | yes | HLS / TS | H.264, AAC | plays (first frame 451 ms) | plays (first frame 374 ms) | Ready | — |
| 7 | Asianet News (1080p) | `https://amg13737-amg13737c1-amgplt0016.playout.now3.amagi.tv/playli…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1234 ms) | plays (first frame 1183 ms) | Ready | — |
| 8 | Big TV 24x7 (1080p) | `https://stream.ottlive.co.in/bigtvmalayalam/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 920 ms) | plays (first frame 1147 ms) | Ready | — |
| 9 | C Malayalam TV (1080p) | `https://2-fss-2.streamhoster.com/pl_120/206508-3261972-1/playlist.m…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1319 ms) | plays (first frame 1259 ms) | Ready | — |
| 10 | Cartoon Network HD+ (1080p) | `http://103.135.253.32:8080/CN-NETWORK/index.m3u8` | no (connection refused) | HLS | – | not opened (http → other app) | not opened (http → other app) | Unavailable (the video isn't available right now) | upstream unavailable over http (connection refused); also cleartext |
| 11 | CCV (480p) | `https://5a1178b42cc03.streamlock.net/8212/8212/playlist.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1909 ms) | plays (first frame 1830 ms) | Ready | — |
| 12 | Darshana TV (576p) | `https://cdn.pishow.tv/ott/live/1453/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 412 ms) | plays (first frame 493 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 13 | DD Malayalam (576p) | `https://fta.ektv.in/live/680/master.m3u8` | yes | HLS multivariant / TS / separate audio | MPEG-2 (no decoder), AAC | sound only | sound only | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | manifest declares CODECS=",mp4a.40.2" (malformed) → video hidden; video is MPEG-2, no decoder on test device |
| 14 | Discovery Channel (India) HD (1080p) | `http://103.135.253.32:8080/DISCOVERY/index.m3u8` | no (connection refused) | HLS | – | not opened (http → other app) | not opened (http → other app) | Unavailable (the video isn't available right now) | upstream unavailable over http (connection refused); also cleartext |
| 15 | Flowers TV USA (396p) | `https://yuppmedtaorire.akamaized.net/v1/master/a0d007312bfd99c47f76…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 838 ms) | plays (first frame 814 ms) | Ready | — |
| 16 | Garshom TV (360p) [Not 24/7] | `https://og2qd3aal7an-hls-live.5centscdn.com/garshomtv/d0dbe915091d4…` | no (TLS: unable to get local issuer certificate) | HLS | – | fails: IO_NETWORK_CONNECTION_FAILED | fails: TLS | Unsupported (this link can't be opened safely) | TLS failure: expired certificate (not bypassed) |
| 17 | Goodness TV (576p) | `https://fta.ektv.in/live/704/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 281 ms) | plays (first frame 311 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 18 | Harvest TV (1080p) | `https://mumbai-edge.smartplaytv.in/HarvestTV/index.m3u8` | no (HTTP 404) | HLS | – | fails: IO_BAD_HTTP_STATUS | fails: HTTP_NOT_FOUND | Unavailable (the video isn't available right now) | upstream: playlist entry out of date (HTTP 404) |
| 19 | Harvest TV Keralam (720p) | `https://7mbd4ogkr3gx-hls-live.wmncdn.net/harvestenglish/d1796a22d24…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 2557 ms) | plays (first frame 2554 ms) | Ready | — |
| 20 | Jaihind TV (576p) | `https://fta.ektv.in/live/700/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 326 ms) | plays (first frame 311 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 21 | Janam TV (576p) | `https://mumt03.tangotv.in/Dsly5z3HJANAMTV/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 678 ms) | plays (first frame 633 ms) | Ready | — |
| 22 | Jeevan TV (576p) | `https://raw.githubusercontent.com/amazeyourself/adaptive-streams/re…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1456 ms) | plays (first frame 1074 ms) | Ready | — |
| 23 | Kairali Arabia (576p) | `https://mumt03.tangotv.in/Dsly5z3HKAIRALIARABIA/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 620 ms) | plays (first frame 559 ms) | Ready | — |
| 24 | Kairali News (720p) | `https://cdn.pishow.tv/ott/live/1469/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 566 ms) | plays (first frame 375 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 25 | Kairali TV (576p) | `https://mumt01.tangotv.in/O5aw8Zn3KAIRALI/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 704 ms) | plays (first frame 662 ms) | Ready | — |
| 26 | Kairali We (576p) | `https://mumt01.tangotv.in/O5aw8Zn3WETV/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 420 ms) | plays (first frame 383 ms) | Ready | — |
| 27 | Kalika TV (576p) | `http://server.applelive.in/kalikatv/kalikatv.m3u8` | yes | HLS / TS | H.264, AAC (ADTS) | not opened (http → other app) | not opened (http → other app) | Ready | http stream is live, but the app's built-in player refuses cleartext; plays via another app / TV relay |
| 28 | Kappa TV (576p) | `https://d1msejlow1t3l4.cloudfront.net/fta/kappatv/playlist.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 510 ms) | plays (first frame 480 ms) | Ready | — |
| 29 | KCL TV (720p) | `https://kcltv.livebox.co.in/kclhls/live.m3u8` | yes | HLS / TS | H.264, MPEG audio | plays (first frame 3035 ms) | plays (first frame 2625 ms) | Ready | — |
| 30 | Kerala Vision (576p) | `https://cdn.pishow.tv/ott/live/243/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 343 ms) | plays (first frame 361 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 31 | Kite Victers (720p) [Not 24/7] | `https://932y4x26ljv8-hls-live.5centscdn.com/victers/tv.stream/playl…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1475 ms) | plays (first frame 1342 ms) | Ready | — |
| 32 | Magnavision TV (720p) | `https://manatv.akamaized.net/120723/smil:magnavision.smil/playlist.…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 4403 ms) | plays (first frame 3147 ms) | Ready | — |
| 33 | Manorama News (1080p) | `https://mmtvlive3.akamaized.net/v1/master/673630b269b766886555eebfd…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 642 ms) | plays (first frame 583 ms) | Ready | — |
| 34 | Mathrubhumi News (720p) | `https://dn5yap910rvbg.cloudfront.net/live/mbnews/master.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1041 ms) | plays (first frame 959 ms) | Ready | — |
| 35 | Mazhavil Manorama (576p) | `https://cdn.pishow.tv/ott/live/1479/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 290 ms) | plays (first frame 307 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 36 | Mazhavil Manorama HD (1080p) | `https://fta.ektv.in/live/245/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 629 ms) | plays (first frame 653 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 37 | Media One (720p) | `https://cdn.pishow.tv/ott/live/1481/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 203 ms) | plays (first frame 231 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 38 | meWATCH LIVE 1 (1080p) | `https://tglmp04.akamaized.net/out/v1/898b1cbac7c747e3b1f3deb460e9b6…` | no (not an HLS playlist (unknown)) | DASH | H.264, AAC | plays (first frame 831 ms) | plays (first frame 759 ms) | Unsupported (DASH streams can't be sent to DLNA TVs) | — |
| 39 | MTA7 Asia (1080p) | `https://livemtaasia.akamaized.net/hls/live/2039224/mtaasia2/playlis…` | master yes, variant no (HTTP 404) | HLS multivariant / separate audio | – | fails: IO_BAD_HTTP_STATUS | fails: HTTP_NOT_FOUND | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | upstream: playlist entry out of date (HTTP 404) |
| 40 | News Malayalam 24x7 (1080p) | `https://vglivessai.akamaized.net/ptnr-lg/title-News_Malayalam_LGInd…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1187 ms) | plays (first frame 1098 ms) | Ready | — |
| 41 | News18 Kerala (1080p) | `https://n18syndication.akamaized.net/bpk-tv/News18_Kerala_NW18_MOB/…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 470 ms) | plays (first frame 386 ms) | Ready | — |
| 42 | Nickelodeon (India) (576p) | `http://103.135.253.32:8080/NICK/index.m3u8` | no (connection refused) | HLS | – | not opened (http → other app) | not opened (http → other app) | Unavailable (the video isn't available right now) | upstream unavailable over http (connection refused); also cleartext |
| 43 | Pogo (576p) | `http://103.135.253.32:8080/POGO/index.m3u8` | no (connection refused) | HLS | – | not opened (http → other app) | not opened (http → other app) | Unavailable (the video isn't available right now) | upstream unavailable over http (connection refused); also cleartext |
| 44 | Potta-Divine TV USA (480p) | `https://playout7multirtmp.tulix.tv/live21/Stream1/playlist.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 2798 ms) | plays (first frame 2662 ms) | Ready | — |
| 45 | Powervision TV (720p) | `https://mumbai-edge.smartplaytv.in/PowerVision/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 554 ms) | plays (first frame 469 ms) | Ready | — |
| 46 | Pravasi Channel (1080p) | `https://m6gdavepdn93-hls-live.5centscdn.com/pravasi/d0dbe915091d400…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 960 ms) | plays (first frame 954 ms) | Ready | — |
| 47 | Pulari TV (576p) | `https://mumbai-edge.smartplaytv.in/PulariTV/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 417 ms) | plays (first frame 286 ms) | Ready | — |
| 48 | Raj Musix Malayalam (576p) | `https://cdn.pishow.tv/ott/live/1073/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 365 ms) | plays (first frame 401 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 49 | Raj News Malayalam (576p) | `https://mumt04.tangotv.in/m18aqlK4RAJNEWSMALAYALAM/index.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 728 ms) | plays (first frame 667 ms) | Ready | — |
| 50 | Real News Kerala (1080p) [Not 24/7] | `https://bk7l298nyx53-hls-live.5centscdn.com/realnews/e7dee419f91aa9…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 1844 ms) | plays (first frame 2643 ms) | Ready | — |
| 51 | Reporter TV (576p) | `https://cdn.pishow.tv/ott/live/1510/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 194 ms) | plays (first frame 201 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 52 | Safari TV (576p) | `https://fta.ektv.in/live/410/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 501 ms) | plays (first frame 750 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 53 | Shalom (1080p) | `https://d2c4zqo2rb5uf1.cloudfront.net/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 802 ms) | plays (first frame 880 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 54 | Shalom America (720p) [Not 24/7] | `https://livestreamcdn.net:444/ShalomTV/ShalomTV/playlist.m3u8` | no (TLS: Hostname mismatch, certificate is not valid for 'livestreamcdn.net'.) | HLS | – | fails: IO_NETWORK_CONNECTION_FAILED | fails: TLS | Unsupported (this link can't be opened safely) | TLS failure: certificate not valid for host (not bypassed) |
| 55 | Shalom Global (1080p) | `https://d28xtgmk9tfk6b.cloudfront.net/master.m3u8` | yes | HLS multivariant / TS / separate audio | H.264, AAC | plays (first frame 914 ms) | plays (first frame 890 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 56 | Shekinah TV (1080p) | `https://livetv.timeiptv.in/ShekinahNewsIndia/955ad3298db330b5ee880c…` | no (TLS: Hostname mismatch, certificate is not valid for 'livetv.timeiptv.in'.) | HLS | – | fails: IO_NETWORK_CONNECTION_FAILED | fails: TLS | Unsupported (this link can't be opened safely) | TLS failure: certificate not valid for host (not bypassed) |
| 57 | Sonic (576p) | `http://103.185.24.134:3001/SONIC/index.m3u8` | no (timeout) | HLS | – | not opened (http → other app) | not opened (http → other app) | Unavailable (the video didn't respond in time) | upstream unavailable over http (timeout); also cleartext |
| 58 | Sony Yay! (1080p) | `https://r2.amml.in/sony-yay/live.m3u8` | manifest yes, segment no (segment is not media (unknown)) | HLS / AES-128 | H.264, AAC | plays (first frame 1652 ms) | plays (first frame 1539 ms) | Unsupported (this stream is encrypted, so it can't be sent to the TV) | — |
| 59 | Starnet (480p) | `https://5a1178b42cc03.streamlock.net/8220/8220/playlist.m3u8` | no (HTTP 404) | HLS | – | fails: IO_BAD_HTTP_STATUS | fails: HTTP_NOT_FOUND | Unavailable (the video isn't available right now) | upstream: playlist entry out of date (HTTP 404) |
| 60 | Sun Surya HD (1080p) | `https://d3dt6rg724ecr3.cloudfront.net/SuryaTv/SuryaTV-HDR10-IN-inde…` | yes | HLS multivariant / fMP4 / separate audio | HEVC (no decoder), AAC | plays (first frame 619 ms) | plays (first frame 669 ms) | Unsupported (this stream's sound is a separate track, which the TV relay can't carry) | — |
| 61 | UTV Palakkad (1080p) | `https://em4qj6nedyvg-hls-live.wmncdn.net/liveunit/89b1e919eed04e593…` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 2146 ms) | plays (first frame 2402 ms) | Ready | — |
| 62 | VCV (720p) [Not 24/7] | `https://5a1178b42cc03.streamlock.net/8210/8210/playlist.m3u8` | yes | HLS multivariant / TS | H.264, AAC | plays (first frame 2049 ms) | plays (first frame 1795 ms) | Ready | — |
| 63 | Vision (India) (576p) | `http://103.85.204.205:1935/VISIONMEDIA/live/playlist.m3u8` | yes | HLS multivariant / TS | ID3 metadata, H.264, AAC (ADTS) | not opened (http → other app) | not opened (http → other app) | Ready | http stream is live, but the app's built-in player refuses cleartext; plays via another app / TV relay |

The host-side stage probe (`host/malayalam-stage-probe.json`) agrees with the device on every
channel's reachability. It adds per-channel details: redirect hops (none), TLS errors,
multivariant/variant structure, `CODECS`, encryption, fMP4, target duration, and the codec types
in the first segment's PMT.

---

## 7. Live TV reliability (other categories)

All production mode on the device (`device/*.jsonl`).

| Run | Channels | Plays | Failures (classified) | Notes |
|---|---:|---:|---|---|
| Indian, first 40 entries | 40 | 37 + 4TV News after the MP2 fix | 1 × HTTP 403 (9XM), 1 × http → other app | median TTFF 0.70 s |
| Indian, all https entries without an extension | 7 | **7** (baseline: **0**) | — | RC-2 |
| English, DASH entries (first 8) | 8 | 1 (BBC News Africa, HEVC DASH) | 6 × HTTP 403 (entries labelled `[Geo-blocked]` by iptv-org), 1 × 404 | reported as "refused … may be limited to certain regions", not as an outage |
| Pluto TV (first 12) | 12 | 12 | — | median TTFF 6.3 s: manifest 0.7–1.8 s through the `jmp2.uk` redirector and the ad stitcher, then 1.5–2 s per segment, all upstream |
| Public HLS/DASH test streams | 5 | 4 | 1 × cleartext (DASH-IF TC1 uses http segment URLs) | `remote-production.jsonl` |

**Channel switching (`switch-*.jsonl`).** One player zaps through Asianet News → 24 News →
Harvest TV (404) → Mathrubhumi News → back to Asianet News, waiting 6 s per step.

| | Asianet News | 24 News | Harvest TV | Mathrubhumi | Asianet News again | Loads to a previous channel's host after a switch |
|---|---|---|---|---|---|---|
| Baseline | frame 1381 ms | 854 ms | error | 946 ms | 930 ms | 0 |
| Production | 1769 ms | 1742 ms | error (HTTP_NOT_FOUND, no retries) | 885 ms | 1003 ms | 0 |

In both runs the failed channel did not break the player, returning to a previous channel
worked, and no overlapping loads were seen.

In production, each switch logs a closed `session_end` record (`sessions` in the file). The
first two switches are about 0.4–0.9 s slower than the baseline. That is within this network's
variance: the same channels' TTFF in the full Malayalam runs is 1183 vs 1234 ms and 943 vs
962 ms (production vs baseline).

**UI-level switching (`PlayerUiTest.failingChannelThenNextChannel`):** a dead channel shows the
404 message with Try again / Next channel / Open in another app. "Next channel" plays Asianet
News on the same screen.

---

### 7.1 The owner's playlist (iptv-org `index.m3u`, as published on 2026-12-23)

Counted from the file with the app's own parser; the streams themselves were not opened.

| | Entries |
|---|---|
| In the file | 11,487 |
| Read by the app | 11,473 (14 left out: `rtmp`, `srt`) |
| `http`: closed in the app before §4.9, now open | 2,333 (20 %) |
| Ask for a User-Agent or Referer; the app sends it | 699 |
| Marked "Geo-blocked" by the list's authors | 605 |
| Marked "Not 24/7" | 1,257 |
| TV guide named by the list | 1 (channels in the USA) |

**A random sample of 1,500 opened on 2026-12-23** with ffprobe from a server in the USA (GitHub Actions run 51277349434). From India the
country limits fall differently, and channels come and go by the hour.

| | Channels | Share |
|---|---|---|
| Answered with a stream | 1,149 | 77 % |
| Gone (404) | 100 | 7 % |
| No answer or no connection | 113 | 8 % |
| Refused (401, 403, 451 and other 4xx) | 71 | 5 % |
| Server error, server name gone, not a stream, certificate, other | 67 | 4 % |

`https`: 939 of 1,199 up. `http`: 210 of 301 up. Marked "Geo-blocked": 37 of 75 up.

Of the 1,149 that are up: pictures are H.264 in 1,120, HEVC in 14 and MPEG-2 in 13 (1.1 %); no 10-bit H.264 was seen. Sound is AAC in 1,100,
MP2 in 33 (2.9 %), MP3 in 10, Dolby in 4. So FFmpeg's sound decoders matter for about 3 % of the channels, and its MPEG-2 picture decoder
would for about 1 %, on phones without one of their own.

**The app itself opened 431 of them** (three samples, every 80th of the list, `PlaybackMatrixTest` with `every` and `offset`, Android 15 emulator, USA, runs
51277349434 and 51279296151). 339 played (79 %), about the share that is on air at all, so few of the failures are the player's own:

| | Channels |
|---|---|
| Played: picture | 337 |
| Played: sound only, MPEG-2 picture without a decoder on this device; the app says so | 2 |
| Gone (404) | 27 |
| Refused (401, 403) | 17 |
| Certificate not valid for the address (the app doesn't connect; no way round it by design) | 8 |
| Server name gone | 5 |
| Playlist damaged or not a playlist | 5 |
| Server error, connection broken | 3 |
| No picture within the test's 30 s | 27 |

`http`: 55 of 84 played; every one was closed to the app before. 12 channels had sound only through the app's own decoders (11 MP2, 1 AC-3)
on this emulator. All 65 failures the player reported came with a reason in plain words.

## 8. Buffering measurements

**Malayalam, 12 s windows, 49 playing channels (production):**

| Measure | Value |
|---|---|
| Time to first frame | min 201 ms, median 739 ms, p90 2554 ms, max 3147 ms (baseline: median 776 ms, p90 2146 ms, max 4403 ms) |
| Manifest load | min 40 ms, median 273 ms, p90 1119 ms, max 1699 ms |
| Segment download (median per channel) | min 83 ms, median 282 ms, p90 1443 ms, max 6714 ms |
| Rebuffers | 0 in both runs |
| Live-edge offset (22 channels reported it) | 9.6–44 s, median 23 s |

**Long windows (90 s) on the slowest sources:**

| Channel | Run | TTFF | Segment download (median) | Download time ÷ media time | Rebuffers | Notes |
|---|---|---:|---:|---:|---|---|
| Potta-Divine TV USA | production #1 | 3044 ms | 3722 ms | — | **2 (4.5 s)** | 19 s target duration |
| Potta-Divine TV USA | baseline / production #2 | 3188 / 3103 ms | 4400 / 4210 ms | 43 % | 0 / 0 | |
| CCV | baseline / production | 1840 / 2122 ms | 6152 / 6625 ms | 66 % | 0 / 0 | 2.8 Mbit/s source |
| VCV | baseline / production | 1882 / 1948 ms | 6193 / 6562 ms | 65 % | 0 / 0 | |
| Magnavision TV | production #1 (first retry rule) | 3464 ms | 335 ms | — | 0 | **failed** on a mid-stream segment 404 (RC-9) |
| Magnavision TV | baseline / production #2 | 1000 / 793 ms | 104 / 229 ms | 5 % | 0 / 0 | production absorbed 4 segment load errors |
| KCL TV | production | 2804 ms | 1408 ms | — | 0 | single variant, MPEG audio |

**Interpretation.**
* On this network, buffering on these channels depends on upstream delivery time, not on the
  player's buffer settings. The same channel varied between runs: Potta-Divine went from 2
  rebuffers to 0.
* When the source delivers at close to real time, a larger buffer only postpones the stall. So
  the Media3 defaults (minimum and maximum buffer 50 s, playback starts after 1 s, and after a
  rebuffer it resumes at 2 s) were **kept**.
* What changed is that the player now measures download time against the media duration of each
  segment. After a rebuffer, if the median is at least 80 %, the notice says the channel's
  server is slow and gives the measured percentage. The stall watchdog prevents an indefinite
  spinner.

**Adaptive bitrate.** Media3's adaptive selection is active for multivariant streams: Mathrubhumi
News and Big TV select from 3–5 renditions. Single-variant sources (Asianet HD, KCL TV) can't
adapt.

**Network interruption (`interrupt-*.jsonl`, airplane mode switched by the test on the device):**

| Outage | What happened |
|---|---|
| 20 s | Fully absorbed by the live buffer; playback never paused (`rebuffers: 0`) |
| 75 s | Buffer ran out at 67.6 s → **WAITING_FOR_NETWORK** "Offline. Waiting for a connection…" (no retries while offline) → network back at 87.2 s → **playing again at 97.7 s** without user action, then one 191 ms rebuffer |

Conditions not tested: shaped or throttled bandwidth and lossy networks. The emulator offers no
bandwidth shaping and the host does not route the device's traffic.

---

## 9. Casting

No TV was connected during this audit. Casting results are from the relay's own pre-cast check,
`source::check`, which uses the same policy and the same HLS probe that `Engine::cast` runs. The
LG webOS results from 2026-11-19 are in `ZINC_CAST_LIVE_PLAYLISTS.md`.

**Malayalam cast readiness (`host/malayalam-cast-readiness.tsv`):**

| Result | Count | Detail |
|---|---:|---|
| Ready | 34 | includes the live http channels Kalika TV and Vision (India) |
| Refused: "this stream's sound is a separate track" | 17 | TS video with an `EXT-X-MEDIA` audio rendition; the relay carries one muxed TS only |
| Refused: encrypted | 1 | Sony Yay! (AES-128) |
| Refused: DASH | 1 | meWATCH |
| Refused: TLS ("can't be opened safely") | 3 | same three as on the phone |
| Unavailable | 7 | 2 × HTTP 404, 4 × http connection refused, 1 × http 10 s timeout |

**What casting covers:**
* **Session lifecycle and cancellation** are unchanged and covered by the existing Rust tests
  (`cargo test --workspace`, 136 tests passing, including relay feed, probe, cancellation and
  shutdown).
* **Cast from the player:** the Cast button hands the current link and position to
  `MainActivity.castMedia` (renderer selection, replace confirmation, history). This was built and
  is reachable from the UI, but it was **not exercised against a TV** in this audit.
* **Codec support on the TV:** the relay doesn't transcode, so the TV must decode the TS codecs
  itself (MPEG-2, MP2 and AC-3 are typically supported by TVs). This was not verified in this
  audit.

---

## 10. Codec library evaluation (FFmpeg)

These codecs are missing on the test device: MPEG-2 video (DD Malayalam and the TS sample), MPEG
audio Layer II (4TV News), AC-3/E-AC-3 (Apple bipbop's alternative renditions), and VfW FourCCs
in MKV. The candidate is Media3's FFmpeg decoder extension (`media3-decoder-ffmpeg`).

| Criterion | Assessment |
|---|---|
| Availability | Not published as a binary artifact; it must be built from source with the NDK against an FFmpeg checkout, for every ABI |
| Scope | The supported, documented path is **audio** (`FfmpegAudioRenderer`). It would cover MP2, AC-3, E-AC-3, DTS and TrueHD. It is **not** a fix for MPEG-2 *video*, which still depends on the device's MediaCodec |
| Licensing | FFmpeg is LGPL 2.1+ only if built without GPL or non-free components. Requires dynamic linking, shipping notices and offering the source of the FFmpeg build. Patents: MPEG-2, MP2 and AC-3 patents have expired; E-AC-3 and DTS need legal review |
| ABIs | arm64-v8a, armeabi-v7a, x86_64 and x86 (the app ships all four) |
| APK size | An audio-only build with a handful of decoders is commonly about 1–3 MB per ABI (not measured here) |
| Performance and memory | Audio decoding in software is light on modern phones |
| Security | FFmpeg would parse untrusted network input inside the app process. It has a long history of memory-safety CVEs and would need prompt updates. This runs against the memory-safe, Rust-first direction of the core |
| Architecture | Fits as a Media3 renderer and doesn't touch the Rust core, but it adds a second native toolchain to `build.sh` |

**Decided differently on 2026-12-23: sound decoders added, see ADR-0003 and §4.9.** The decision before that:

**Not added in this change.**
* The concrete user impact found is one Indian channel's sound (MP2). It is now handled by playing
  the video with a "No sound" notice.
* DD Malayalam's MPEG-2 *video* would not be fixed by the extension.
* It is recommended only as a separately reviewed follow-up: an audio-only LGPL build (MP2,
  AC-3, E-AC-3), measured on an ARM phone first.

---

## 11. Diagnostics

`PlaybackController` writes one JSON line per event to logcat with the tag `ZincPlayback`.
Events: `first_frame`, `failed`, `session_end`, plus short `error`, `reprepare`,
`decoder fallback` and `track fallback` lines. Example (`session_end`, Asianet News):

```json
{"session":1,"source":"amg13737-amg13737c1-amgplt0016.playout.now3.amagi.tv#573da4d6","protocol":"hls",
 "container":"application/x-mpegURL","video":"avc1.4D401F","audio":"mp4a.40.2",
 "videoDecoder":"OMX.qcom.video.decoder.avc","audioDecoder":"c2.android.aac.decoder","ttffMs":1666,
 "manifestMs":544,"segments":15,"segmentMsMedian":413,"throughputKbpsMedian":36721,"bitrateKbps":6767,
 "downloadVsRealTimePct":6,"rebuffers":1,"rebufferMs":191,"recoveries":0,"liveOffsetMs":-1,
 "error":"OFFLINE","errorDetail":"ERROR_CODE_IO_NETWORK_CONNECTION_FAILED","event":"session_end"}
```

* **`source`** is the host plus the first 8 hex digits of the SHA-256 of the URL. Paths, query
  strings and tokens are never logged. Error details are error-code names and HTTP status codes,
  not messages that could contain URLs.
* **Not logged:** user identifiers, playlist names or channel names.

---

## 11a. Media queues (WP-11, 2026-11-26; host-verified only)

- Three independent queues (Music, Videos, Photos), `core/queue/`: immutable `MediaQueue` + `QueueOps`; one
  `QueueStore` per queue in `filesDir/queues/<kind>/queue.bin` (binary, CRC32, kind-checked, ≤ 2 000 items,
  `content://` URIs only, no file paths), written temp → fsync → rename → directory fsync on a per-queue single writer.
- Recovery: a complete newer temp file wins; a corrupt or oversized file is quarantined (`queue.bin.corrupt`) and the
  queue starts empty with a notice; a read error leaves the file untouched and refuses changes until "Try again".
- Videos: "Add to Videos queue" / "Play next" in the video sheet, a queue sheet (reorder, remove, clear with confirm,
  repeat Off/All, play on phone, cast current item). The phone player opens the current item at its saved position,
  advances on end, stops at the end with repeat Off (position reset), skips failed items with Next, and never applies
  a position to a different item.
- Evidence: unit tests (MediaQueue 14, QueueCodec 14, QueueStore 17 incl. fault injection, QueuePlayback 7); suite
  479 / 0 failed; lint 0; independent Android + security reviews closed. Not run on any device (D-11).

## 12. Remaining limitations

1. **Test device.** All on-device results come from an x86_64 LDPlayer emulator with emulated
   "hardware" decoders. Decoder availability and behaviour on real ARM phones were not measured.
   That includes MPEG-2, which many real phones decode in hardware.
2. **What no setting here can play:** copy-protected (DRM) streams, channels whose server is gone or answers only in some countries
   or to its own app, `rtmp`/`rtsp`/`udp` links (skipped at import), and pictures the phone can't decode (item 5). The player says
   which of these it is.
3. **Remote MKV without `Cues`** stays unseekable. Indexing it would need many range requests
   over the network. Local files are fixed.
4. **TV relay:** HLS with a separate audio rendition (17 of 63 Malayalam channels), fMP4/CMAF,
   AES-128 and DASH can't be cast. Each is refused before casting with a clear reason.
5. **No MPEG-2 video decoder** on the test device (DD Malayalam, MPEG-2 TS files). FLV with
   Sorenson H.263 and raw MPEG elementary streams have no Media3 extractor support.
6. **Not verified:**
   * audio output (sound is inferred from decoder initialisation and position advance, not
     measured);
   * TalkBack speech (labels, live regions and focusable controls were checked in code and
     screenshots only);
   * bandwidth-shaped networks;
   * casting to a TV in this round.
7. **Channel queue** covers Library › Live TV category playlists only. The separate Live screen
   (imported playlist) opens single channels as before.

---

## 13. Tests performed

| Kind | What | Result |
|---|---|---|
| JVM unit (`PlaybackReliabilityTest.kt`) | `MatroskaIndex`: cue-less, reachable Cues, Cues pointer past the end, unknown sizes, junk resync, chapters (default edition, hidden atom, control and bidi characters), truncation, non-Matroska, backwards clusters, 3,000-case fuzz, real samples via `ZINC_SAMPLES`. `StreamType` URL/MIME/sniff. `HlsManifestFix`. `PlaybackFailure` (TLS vs network, HTTP statuses, codecs, track verdicts, transient rules incl. segment 404). `RecoveryPolicy` (bounded backoff, permanent failures, offline, behind-live, mid-stream 404, budget reset). `StallDetector`. `ChannelQueue`. `Levels`. `PlaybackStats` (slow-source detection, rebuffer accounting). `sourceId` privacy | **125/125** JVM tests pass (whole suite) |
| Rust | `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test --workspace` | pass; Rust code is unchanged apart from the new opt-in evidence test |
| Rust evidence | `ZINC_PLAYLIST=… cargo test -p zinc-core --test live_channels -- --ignored --nocapture` | 63 channels classified |
| On-device matrix | `files` (24 real files) × baseline and production; `iptv-org-mal` (63) × both; `remote` (9) × both; `switch` × both; extension-less Indian (7) × both; slow channels 90 s × both; Indian sample (40); English DASH (8); Pluto (12); MP2 channel; interruption 20 s and 75 s | §5–§8 |
| On-device UI (`PlayerUiTest.kt`, the real `PlayerActivity`) | brightness is window-only and the system setting is unchanged; rotation; "Use system"; volume buttons; hardware volume key while paused; mute survives rotation; cue-less MKV ±10 s, paused seek and resume, next chapter, Chapters button, rotation keeps the position; fullscreen toggle; failing channel → error text → Next channel plays | **5/5 pass** (after fixing the fullscreen recursion the test found) |
| Host probe | `tools/probe.py` stage-by-stage over 63 Malayalam channels | `host/malayalam-stage-probe.*` |

**How to reproduce:**

```bash
# Samples into the app (debuggable build)
adb push <samples>/. /data/local/tmp/zs/
adb shell 'run-as com.zinccast.app mkdir -p files/samples; for f in /data/local/tmp/zs/*; do run-as com.zinccast.app cp $f files/samples/; done'
# Build and install
cd android && gradle assembleDebug assembleDebugAndroidTest && adb install -r -t app/build/outputs/apk/debug/app-debug.apk \
  && adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Matrix (mode: baseline|production; suite: files|remote|switch|interrupt|<catalogue id>|<playlist URL>)
adb shell am instrument -w -e class com.zinccast.app.PlaybackMatrixTest -e mode production -e suite iptv-org-mal \
  com.zinccast.app.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/com.zinccast.app/files/matrix/
# UI tests
adb shell am instrument -w -e class com.zinccast.app.PlayerUiTest com.zinccast.app.test/androidx.test.runner.AndroidJUnitRunner
# The interruption suite toggles airplane mode; over adb-on-Wi-Fi run it detached (nohup … &) and reconnect.
```

Optional matrix arguments:
* `-e only <name regex>`, `-e urlonly <url regex>`: filter channels;
* `-e limit N`: play at most N channels;
* `-e observeMs N`: how long to observe after the first frame;
* `-e pauseMs N`: wait between channels;
* `-e tag X`: suffix for the output file name;
* `-e names "A|B"` (switch / interrupt).
