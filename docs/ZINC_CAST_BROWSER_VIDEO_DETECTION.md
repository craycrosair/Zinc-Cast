# Zinc Cast — Browser video detection and cast hand-off

Status: implemented 2026-11-19. Regression page:
`https://luciferdonghua.in/oriental-martial-academy-episode-19-lucifer-donghua/`
(Oriental Martial Academy Episode 19 English Sub).

## 1. Root cause

| Defect | Cause |
|---|---|
| Wrong video offered | `BrowserScreen` added **every** request in **any** frame whose path looked like media, plus top-frame `<video>` elements, in arrival order. No frame, visibility, size or ad check. On the regression page the sheet listed 4 "videos": 3 native-ad MP4s from `runative-syndicate.com` (the first row was an ad) and the Dailymotion stream. |
| Cast "failed" | The tapped row was handed to the TV unchecked. Ad rows cast the wrong video; the real Dailymotion stream is served only to Dailymotion's own player (an outside request got **403**, and the player's `dmxleo` manifest answered with a web page instead of a playlist), so no TV could load it. The title was the URL's last path segment (`k43J4l6xtVpZWIMRWhE`). |
| Iframe players invisible | `evaluateJavascript` runs in the main frame only, so cross-origin players (Rumble, OK.ru, VidHide) were seen only as anonymous network requests. |
| https files on the TV | The LG webOS TV can't fetch https at all (UPnP 716), so even a good direct MP4 link failed. |

## 2. Page under test

| Server (`/v/N/`) | Player | Result on the test emulator (LDPlayer, Android 14) |
|---|---|---|
| default / 1 | Dailymotion (script-injected iframe) | Player and stream identified; **can't be cast**: Dailymotion answers outside its player with a web page, not the stream. Shown as such; Cast disabled. |
| 2 | Rumble iframe | Player and HLS stream identified; core check **Ready**; the stream played in Zinc Cast's phone player (episode intro shown, not an ad); Cast hand-off received the stream and the episode title. |
| 3 | VidHide (`yurn.online`) iframe | Player identified; its player showed "Unable to play media." in this WebView, so no stream to verify. |
| 4 | OK.ru iframe | Player identified; same "Unable to play media." in this WebView. |
| all | Site's own Download link (archive.org MP4) | Listed separately as "Download link · Internet Archive", **Ready · 1.1 GB**. |

Excluded on every server: the 728×115 `opacity:0` iframe to an unrelated article, the
300×250 `t.co` ad overlay and the runative native-ad videos ("12 ads or hidden players were
left out").

## 3. Design

* **Reporter** (`assets/zinc_video_reporter.js`): injected at document start into every frame
  with AndroidX WebKit `addDocumentStartJavaScript`; posts a JSON report through
  `addWebMessageListener` (`zincVideo`). Read-only: element sizes and visibility (including
  opacity on ancestors), the element's own media URL (never `blob:`/`data:`), and in the top
  frame the title, media download links and the page's server switcher. Reports are
  untrusted data: they only nominate URLs. Without those WebView features, the main frame is
  scanned after load.
* **Network hits**: media requests from `shouldInterceptRequest`, attributed to a frame by
  their `Referer` origin.
* **Ranking** (`core/VideoDetection.kt`, pure, `VideoDetectionTest`): candidates are visible
  top-frame iframes and `<video>` elements, at least 200×112 CSS px, not an IAB banner size,
  not an ad/tracker host or ad path. Score = area + evidence of media in its frame subtree
  (nested frames followed up to 4 levels) + `allowfullscreen` + video aspect. The winner's
  stream is the playing element's own file, else its frames' newest manifest, else its newest
  file. A source is never taken from another player, so switching servers can't keep the
  previous provider's stream. Nothing is chosen for being first.
* **Readiness** (Rust `source.rs`, `ZincEngine.checkMedia`, typed `MediaCheck`): fetches exactly
  what the TV path would (one byte with `Range: bytes=0-0`, or the HLS playlist chain) under
  the public-stream policy, with no cookies and no forged headers. Verdicts: Ready,
  Restricted (401/403/451: "only its own player"), Unavailable, Unsupported (web page,
  DASH, DRM, a codec TVs don't take from a relay), LocalNetwork (not fetched). Checks are cancelled when the sheet
  closes.
* **Hand-off**: `castMedia(url, pageTitle)` → `Engine::cast`. HLS goes through the live relay;
  public **https files go through a new byte-range proxy** on the phone
  (`MediaServer::share_proxy`, same token / single-peer / lifetime rules), so TVs that can't
  fetch https can still play them, seekable when the origin supports ranges. "Playing" is
  reported only when the TV reports it (unchanged engine behaviour).

## 4. UI

* Cast button: one badge when the selected player's stream is known; its label names the
  provider ("Video found in the Rumble player", or "Dailymotion player found. Start the video
  to cast it").
* One "Video found · <provider>" snackbar with a Cast action per source per page.
* Sheet: episode title, "Player: … · Server: …", the selected player with its check result
  and Cast / phone actions (disabled with the reason when not possible, plus "You can keep
  watching it here in the Browser"), then "Other sources on this page", then the number of
  ads/hidden players left out.
* No screen mirroring is offered: Zinc Cast doesn't implement it.

## 5. TV verification and fixes (2026-11-19, LG webOS TV NANO79TND)

User report "I can't cast to TV" (Rumble episode from the Browser). Log showed the relay GET
from the TV, then "live feed … ended after 0 bytes" 4 s later and a 20 s stall.

| Cause | Fix |
|---|---|
| Rumble VOD HLS uses 4–11 MB segments (6.4 Mbit/s). The relay downloaded a whole segment before sending; the LG drops a connection that stays silent for ~4 s. | Segments are streamed chunk by chunk (`relay::Fetch::open_stream`); regression test `segments_stream_to_the_tv_while_they_download` (first byte < 1.5 s from a slow segment). |
| After that, the app showed "loading" forever. | A relay that delivered 0 bytes is reported as a failed cast (`CastFailed`, "stopped loading the video before it started"). |
| Every later cast failed with UPnP 701 "Transition not available": the TV stayed in `LG_TRANSITIONING` on the dead relay URL and accepted only Stop. | On 701 the session sends Stop, waits (≤ 8 s) until the TV leaves TRANSITIONING, and retries once; test `a_renderer_stuck_on_dead_media_is_stopped_before_the_next_cast`. |

Verified on the TV: the Rumble episode played (confirmed on screen by the user; ~5–6 Mbit/s
relayed); the archive.org MP4 played through the proxy (`PLAYING`, duration 16:11, position
advancing, byte-range requests answered 206).

## 5a. Ad blocking and detection (2026-12-23)
The ad blocker (ADR-0003) runs behind detection: `shouldInterceptRequest` reports a media request first, then asks the lists, and the
lists are never asked to refuse a media request except from a host in `VideoDetection.AD_HOSTS`. Elements that are or hold a `video` or a
full-screen frame get `data-zinc-show`, which every hiding rule leaves alone. Proven on the emulator by `BrowserAdsTest`.

## 6. Not done / limits

* Provider restrictions are respected, not bypassed: Dailymotion (and similar) stay
  watch-in-Browser only.
* DASH: detected and playable on the phone; DLNA TVs can't take it.
* `http` sources: cast to the TV directly; on the phone they play in the built-in player since
  2026-12-23. The app itself fetches nothing else over http.
* A relayed HLS video (e.g. Rumble) has its full length and can be skipped since 2026-12-23: the
  phone starts a new stream at the key frame before the chosen place and loads it on the TV
  (`engine/vod.rs`, `relay.rs`). Limits: every skip is a short wait; the TV's own remote can't skip
  in a relayed stream, and the TV's own time display counts from the place skipped to. Host-tested
  with a scripted TV; TV-pending. Direct files (proxy) are seekable by the TV itself.
* Subtitles (2026-12-23): the reporter also names `<track>` files (subtitles and captions), and
  `.vtt`, `.srt` and `.ass` files that the page fetches are noted (`VideoDetection.subtitles`). They
  are offered in the video sheet; a tap fetches one (https only, no cookies, no page address),
  checks it like a picked file and chooses it for the video. The phone player shows it. A
  Chromecast gets it from the phone; if the site doesn't let other players read the video together
  with a subtitle file, the video is sent again without it. A DLNA TV can't show it. Subtitles cut
  into pieces (HLS segments) are not offered as files; the phone player and a Chromecast read those
  from the stream itself.

## 7. Restricted platforms, DRM and audio (WP-3, 2026-11-24)

Status: implemented, built, JVM-tested and reviewed. **Not device-verified** (D-11): audio stop
in cross-origin frames, `visibilitychange`, and official-app resolution are unconfirmed on a device.

**Browsing is never blocked.** YouTube and DRM services open and play inside the Browser as before.
What is switched off is detection, casting and every hand-off of their streams.

| Area | Behaviour |
|---|---|
| Restricted list (`core/RestrictedSites.kt`) | YouTube (youtube.com, youtu.be, youtube-nocookie.com, googlevideo.com, youtubekids.com), Netflix (netflix.com, nflxvideo.net), JioHotstar (hotstar.com, jiohotstar.com), Prime Video (primevideo.com, aiv-cdn.net), Disney+ (disneyplus.com, dssott.com), plus their subdomains. Host-only suffix match on a label boundary. The host is extracted like the WHATWG URL parser the Rust engine uses (tab/newline stripping, `\` as `/`, percent-decoding, IDNA), so encoded or fullwidth hosts can't slip past. Known gap: Prime Video under `amazon.com/gp/video` (covered by the DRM signal below). |
| Restricted page | No detection, no Cast pill, no "video found" announcement. The page menu offers "Open in <Provider> app". The "On TV" control still shows while casting something else. |
| Restricted embeds on other pages | Excluded from players and sources. The sheet says "N players can't be cast: the service doesn't allow it or the video is protected (DRM)." |
| Hand-off guard (`MainActivity.refuseRestricted`) | First statement of `castMedia`, `executeCast`, `playOnPhone`, the pasted-media branch of `handleInput`, and the Live "unavailable → open" action. The Live channel queue drops restricted entries, so channel up/down can't reach them. Restricted URLs are refused with a snackbar ("Open app" when an official-app URL exists). A pasted restricted media URL is **not** opened in the Browser (owner decision Q2). http(s) links whose host can't be determined are refused ("This link can't be opened."). |
| Open in official app (`core/Platform.kt` `OfficialApp`) | https app hosts only; requires `java.net.URI` and the WHATWG-style parser to agree on the host. `ACTION_VIEW` + `CATEGORY_BROWSABLE`, no extras or grants. API 30+: `FLAG_ACTIVITY_REQUIRE_NON_BROWSER`. API 26–29: a chooser that excludes browsers and Zinc Cast. If no app is installed: "The <Provider> app isn't installed. You can keep watching here in the Browser." |
| DRM, page | The reporter reads `video.mediaKeys` and listens for the `encrypted` event (read-only, no EME hooks). A protected player is excluded and counted as blocked. |
| DRM, Rust | `relay::parse` refuses `EXT-X-KEY` **and** `EXT-X-SESSION-KEY` other than `NONE` (a key with no METHOD is refused too). SAMPLE-AES variants, ISO-23001-7 and non-identity KEYFORMATs are reported as "DRM-protected (encrypted)"; Plain AES-128 whose key the site serves openly (`identity` key format) is relayed since 2026-12-23; a key that can't be fetched keeps "encrypted". All public DASH stays refused (test fixtures with `ContentProtection`). |
| Audio | Leaving Browser (view hidden) or backgrounding the app pauses media in **every frame** of every tab: a main-frame script plus a `"zinc:pause"` message through each frame's `JavaScriptReplyProxy`. Proxies are kept per frame by object identity (`FrameChannels`, 64 max, least recently seen evicted; cleared on page start, tab close and destroy). Each frame also pauses itself on `visibilitychange` → hidden. Nothing auto-resumes. **Frame limit (closure fix, 2026-11-24):** a frame that plays steadily sends no reports, so its channel could be evicted at the limit or cleared at page start and then miss the pause. The reporter now sends a bare `"zinc:alive"` heartbeat on `play`/`playing` and every 3 s while any of its `video`/`audio` plays (at most one a second, on the monotonic clock, so a page that restarts playback after each pause can't cause a message storm). While a tab is *suspended* (a background tab, Browser hidden, or the app paused), every message from one of its frames is answered with `"zinc:pause"` on that frame's own proxy. A frame missed by the broadcast is therefore paused at its next heartbeat (≈3 s; longer if WebView throttles timers). This applies whatever its URL and even if WebView hands out a new proxy object. A proxy that throws on send is dropped and counted (`FrameChannels.failed`). Only string messages are read as reports: a frame posting an ArrayBuffer used to crash the app, because `WebMessageCompat.getData()` throws for non-strings. The old-WebView fallback ignores the heartbeat. |
| Provider names | The file-host display names (Streamtape, DoodStream, MixDrop, Filemoon, VOE, StreamWish, VidHide) were removed; those hosts now show as their bare host name (detection itself is unchanged for them). YouTube is no longer a default Home/New Tab shortcut; saved shortcut lists are not rewritten. |

Residual limits: a progressive CENC-encrypted MP4 is not sniffed; LAN sources are not checked;
shadow-DOM media is not covered by the reporter; old WebViews without `WEB_MESSAGE_LISTENER` get
the main-frame pause only. Pause coverage relies on the reporter running in the frame: frames
without it (if WebView does not inject into opaque-origin frames), shadow-DOM media and Web Audio
are not paused by Zinc Cast. A hostile page can defeat its own pause. Accepted residual: by posting to `zincVideo` a page can learn whether
its tab is suspended (including "app paused while still visible", e.g. multi-window focus loss); no other
data leaks, and closing it would mean answering only once per suspension, which weakens pause coverage. Proxy stability per frame
document and the heartbeat/latch timing are unconfirmed on a device (D-11).
