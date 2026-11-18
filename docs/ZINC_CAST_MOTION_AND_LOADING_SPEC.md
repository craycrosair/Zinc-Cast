# Zinc Cast — Motion & Loading System Specification

**Document Version:** 1.0.0  
**Date:** November 18, 2026  
**Status:** Approved Engineering Specification  
**Target Codebase:** `~/zc/android/app/`  

---

## 1. Principles of Zinc Cast Motion

1. **State-Bound Honesty:** Motion is an informational surface, never a decorative placeholder. Loading animations trigger only upon real engine events and terminate precisely when operations conclude or fail. Fake progress bars and synthetic success states are prohibited.
2. **Predictable Timing:** Animations use consistent duration and easing curves across the application to establish spatial continuity.
3. **Ergonomic Respect & Low Power:** Continuous loops are restricted to active, bounded operations (such as SSDP network scanning or media buffering). Animations halt when screens enter the background, and respect `ANIMATOR_DURATION_SCALE` and user reduced-motion settings.

---

## 2. Animation State Registry (14 Core States)

| # | Animation State | Trigger Event | Engine / UI State | Start Condition | Stop Condition | Duration & Easing | Reduced-Motion Alternative | Cancellation & Failure Handling |
|---|---|---|---|---|---|---|---|---|
| **1** | **Application Startup & Boot** | App launch / process creation | Native splash hand-off to Lottie boot loader | `ZincPlatform.init()` called | Critical path boot complete (Rust FFI + SQLite + Session) | Intro 800ms (spring), Loop 2000ms, Outro 500ms (burst) | Static vector logo with 150ms calm opacity fade | If boot fails, animation stops on neutral frame and displays error banner + Retry button. |
| **2** | **Device Discovery** | User taps "Scan" or opens "Choose a TV" | `engine.scan()` or `engine.start_discovery()` | `DiscoveryStateChanged(active=true)` | `DiscoveryStateChanged(active=false)` or scan timeout | 2000ms rhythmic dual-pulse ripple (`Ripple A` & `B`) | Static amber "Scanning for TVs..." chip with dot pulse | Releasing MulticastLock or navigating away aborts scan and halts pulse immediately. |
| **3** | **Device Connecting** | User selects a renderer from list | `engine.select_renderer(id)` | User tap on target device row | AVTransport validated and status received | 320ms sweep spinner around TV icon; Dock displays connecting bar | Static connecting spinner replaced by text "Connecting..." | Explicit **Cancel** button on Dock immediately drops selection coroutine. |
| **4** | **Connection Success** | Renderer accepted by engine | `EngineEvent.RendererSelected` | AVTransport responds OK to initial query | Mini-player / connected badge displays | 220ms ember burst & checkmark scale settle | Instant text switch to "Connected" with solid ember accent | N/A (terminal success state). |
| **5** | **Connection Failure** | Network timeout, SSRF rejection, or unreachable TV | `ZincException` (`RendererUnavailable`, `Timeout`) | Engine returns error during selection | Error sheet / banner presented to user | 200ms quick shake (4px amplitude) + status danger tint | Instant switch to red badge (`#FF8A80`) with warning icon | Present clear explanation and "Retry" / "Troubleshoot" action. |
| **6** | **Media Loading** | User taps Cast on a video URL | `engine.cast(url, title)` | `PlaybackState.LOADING` emitted | TV confirms `SetAVTransportURI` success | Indeterminate horizontal sweep along seek bar (1200ms cycle) | Solid track highlight with "Loading media on TV..." | Tapping Cancel drops cast coroutine and restores idle playback state. |
| **7** | **Media Buffering** | TV reports buffering or network stall | `PlaybackStatus.raw_transport_state == "BUFFERING"` | Renderer buffering video data | Playback advances or `PlaybackStalled` emitted | Subtle amber pulse on mini-player artwork and timeline | Static "Buffering..." badge | 15s timeout: if buffering exceeds 15s, trigger prompt: "TV couldn't play this media" with phone playback fallback. |
| **8** | **Playback Starting** | TV begins decoding frames | `PlaybackState.PLAYING` | Position moves > 0 or transport state is PLAYING | Smooth progress seek bar starts tracking | Play icon morphs to Pause (120ms standard ease) | Instant icon swap | If playback fails immediately, transition to state 5. |
| **9** | **Casting Active** | Normal streaming to TV | `PlaybackState.PLAYING` | Active casting session | Pause, Stop, or disconnect | Progress bar advances smoothly; in-field cast button shows warm ember seam | Progress advances without glowing seam | Disconnecting TV shows prompt before teardown. |
| **10** | **Disconnection / Session End** | User taps Stop or renderer disappears | `engine.stop()` or `RendererLost` | AVTransport STOP action sent or socket drop | Dock collapses to idle chip | Mini-player collapses downward (220ms `ease-move`) | Instant collapse without downward translation | Provide 5-second Undo toast with session restore. |
| **11** | **Browser Page Loading** | User enters URL or taps link | Android WebView `onPageStarted` | Page load initiated | `onPageFinished` or `onReceivedError` | Thin 2dp accent progress bar across bottom of address bar | Static progress indicator | Address bar shows 'X' button to immediately stop page loading. |
| **12** | **Search Activity** | User types in Smart Search | Text query entered in search field | Query length ≥ 1 | Results returned or field cleared | 150ms fade-in of suggestion panel | Instant visibility toggle | Back button or tap outside closes suggestion panel. |
| **13** | **Empty-State Transitions** | Screen content filter has 0 items | Data collection yields empty set | Previous list unmounts | Empty state card displayed | 200ms crossfade between content container and empty container | Instant view visibility toggle | Tapping "Add Sources" or "Clear Filter" reloads content. |
| **14** | **Error-State Transitions** | Unhandled exception or network loss | `ZincException` or `NetworkChanged(false)` | Error condition detected | User dismisses or recovers | Banner slides down from top (200ms) with warning icon | Banner appears instantly without translation | Recovering network auto-dismisses banner. |

---

## 3. Lottie Boot Loader Timing & Markers

The Lottie vector asset (`zinc-cast-loader.json`) is structured into three continuous frame segments at 60 fps (total 198 frames):

```
0            48                         168            198
[--- intro ---][--------- loop ----------][--- outro ---]
 0.8s spring    2.0s rhythmic breathing     0.5s burst
```

- **Marker `intro` (frames 0–48):** Glow blooms; blades slide in along the cut with a spring settle; cut flashes; gold creases ignite.
- **Marker `loop` (frames 48–168):** Seamless repeating loop. Signal pulse travels the gap; two discovery ripples emit; glow breathes.
- **Marker `outro` (frames 168–198):** Connection flash, anticipation squash, mark bursts out, glow expands and fades into Home screen.
- **Fast Launch Optimization:** If critical path initialization finishes in <0.8s, the player skips the loop and transitions directly to `outro`, achieving a total boot time of 1.3s.

---

## 4. Reduced-Motion Implementation Guidelines

When `Settings.Global.ANIMATOR_DURATION_SCALE == 0` or system accessibility reduced-motion is enabled:
- All spatial translations (slides, drags, scale transforms) are eliminated.
- Rotational animations and pulsing halos are disabled.
- Transitions use simple opacity crossfades (`dur-rm` = 150ms) or direct visibility toggling (`View.VISIBLE` / `View.GONE`).
- Loading states use static text labels with high-contrast icon badges rather than continuous spinners.

---
*Motion Specification Complete. Connected to Zinc Cast Engine Events.*
