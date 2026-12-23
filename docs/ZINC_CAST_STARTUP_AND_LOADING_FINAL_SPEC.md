# Zinc Cast — Startup and loading: final spec

## 1. Why there were two loading screens

Android 12+ always draws a system splash before the first app frame. The theme set no
`windowSplashScreen*` attributes, so the system drew the launcher icon — whose adaptive foreground
was a placeholder **white square** (`drawable/ic_launcher_foreground.xml`). About 1.2 s later the
in-app Lottie boot loader started on top: two consecutive, visually different loading screens
(`evidence/2026-11-18/before/startup-sequence.png`).

## 2. The single startup experience

```
tap ─► Android's start window
        Android 12+:  the loader's intro itself, frames 4–48 (drawable/splash_loader.xml)
        Android 8–11: the finished mark, still, frame 48 (drawable/loader_mark.xml)
    └► MainActivity's first frame: BootLoaderView on the same ink, at the frame the start window has reached
         ├─ boot done ─► outro 168–198 ─► 280 ms fade ─► Home
         └─ not done ─► loop 48–168 … boot done ─► finish loop at 3× ─► outro ─► fade
```

- No empty dark screen comes first (owner's request, 2026-12-23; replaces the blank start window of K1).
  Android always draws a start window, so the loading animation is what that window shows.
- The start window's pictures are made from the approved Lottie by `branding/tools/loader_to_splash.py`
  (CI fails if they differ). The intro starts at frame 4 because the mark is invisible at frame 0.
- MainActivity's first frame waits for the Lottie file, so the start window never gives way to an empty view.
- Settings › Reduce motion shows the still mark in the start window from the next start on; Android's own
  "Remove animations" does so by itself.
- **Critical path** (`ZincApplication.boot()`, off the main thread): native library load + TLS
  platform init, `ZincEngine()` construction (Tokio runtime), first read of the local stores.
  Previously all of this ran synchronously on the main thread in `Application.onCreate`, and the
  loader waited on two in-memory getters.
- Home's data is bound as soon as the engine is ready, *before* the outro, so the fade reveals a
  complete screen.
- Discovery (SSDP) starts right after the critical path, unawaited; a slow router never holds
  the loader.
- Coachmark and the "Zinc Cast, Home" announcement wait until the loader has gone.

| Case | Behaviour |
|---|---|
| Fast boot (< 0.8 s) | intro → outro. No loop. The intro runs while the app is still being loaded. |
| Slow boot | loop until ready; rest of the current loop at 3×; outro; fade |
| Boot throws | stops on calm frame 48; "Zinc Cast couldn't start. Your library is safe." + Try again (assertive live region). Retry re-runs the critical path. |
| Reduced motion (system "Remove animations" or Settings › Reduce motion) | the still mark, frame 48, from the start window on (≥ 600 ms), then 220 ms opacity fade |
| Broken/missing Lottie asset | failure listener skips straight to Home |
| Warm start / activity recreation (font scale, rotation) | loader is never shown (engine already ready); a start window Android draws fades into Home |
| Back during boot | finishes the activity (no navigation behind the loader) |

The loader is `GONE` after the fade, consumes no input afterwards, and cancels its animations and
callbacks on detach. Completion is guarded so the finished callback runs once.

## 3. In-app loading (contextual, kept and bound to real state)

| Operation | Indicator | Source of truth |
|---|---|---|
| Looking for TVs | Dock chip "Looking for TVs…" with a 2 s icon pulse (static under reduced motion); sheet spinner + "Searching… N found" | `scanJob` active, `RendererDiscovered` events |
| Connecting to a TV | Row spinner in Choose a TV; Dock "Connecting…" + Cancel | `selectRenderer` in flight |
| Casting starts | Dock "Connecting…" + Cancel until `cast()` returns | `castJob` |
| Buffering on TV | Featured eyebrow "/ Buffering on <TV>", Dock "Buffering on <TV>…" + spinner in place of play, Remote spinner in the play button | `PlaybackState.LOADING` (incl. LG_TRANSITIONING) |
| Long stall | Snackbar + Remote notice with Try again / Play on this phone | engine `PlaybackStalled` event (one UI; the old duplicate 15 s watchdog dialog is gone) |
| Page load | 2 dp accent line under the address field | WebView progress |
| Library scan | spinner + "Finding videos…" | MediaStore query |
| Playlist import | indeterminate bar + "Importing playlist…" + host | download + parse |

Rules honoured: no fake percentages, no success shown before the engine confirms (the Dock shows
the TV as connected only after `selectRenderer` returns; casting UI only from engine playback
state), loaders end on success, failure or cancel.

Not implemented: the 300 ms show-delay / 500 ms minimum-display rule for in-app loaders (K7 is a
proposal); the separate connecting "sweep" animation (the words and pulse carry the state).

## 4. Verified on LDPlayer (2026-11-18, before the start window showed the animation)

- Cold start, 15 consecutive screenshots: ink → Lottie → Home, no icon splash, no second screen
  (`evidence/2026-11-18/after/startup-sequence.png`).
- Reduced motion cold start: ink → static mark → Home (`startup-reduced-motion.png`).
- Font-scale change while running: Home redrawn without the loader.
- No crash or ANR in logcat during startup.
