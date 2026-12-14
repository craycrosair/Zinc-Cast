# Zinc Cast — shared agent rules (Antigravity + Claude Code)

Zinc Cast: media discovery, playback and casting app. Android-first; Rust core shared via UniFFI.

## Actual stack (verified 2026-11-22)
- Android: Kotlin, **classic Views/XML (NOT Jetpack Compose)**, coroutines, Media3 1.9.4 (ExoPlayer,
  HLS, DASH), AndroidX WebKit, JNA. AGP 9.3.1, Gradle 9.5.0 wrapper, compileSdk/targetSdk 36, minSdk 26.
- Rust (`rust/`): zinc-core (Tokio engine, DLNA/UPnP, cast, HTTP, local media server, rustls+ring),
  zinc-ffi (UniFFI =0.32.2, library mode). Toolchain 1.100.0, MSRV 1.89, NDK r28c (28.2.13676358).
- Canonical repo path: `~/zc`. JDK 21 via JAVA_HOME. SDK `~/Android/Sdk`.

## Product decisions (change only with explicit user approval)
- Six-destination pie/fan navigation: Home, Browser, Videos, Live TV, Music, Photos (owner decision 2026-11-26;
  supersedes the seven-destination D-4). **Radio is cancelled: do not implement it.**
- Three independent queues (Music, Videos, Photos). Brand name only, no tagline.
- Premium dark UI, restrained orange accents, frosted glass, purposeful motion.
- IPTV = user-managed M3U/M3U8/local playlists only; no preloaded channel repositories.
- Media access (D-12): Music uses READ_MEDIA_AUDIO; Photos use the Android Photo Picker only.
  Never request READ_MEDIA_IMAGES or scan the device's photos.
- Casting (D-13): DLNA/UPnP + Chromecast (official Google Cast Sender SDK, own work package).
  AirPlay unsupported; Fire TV only via compatible DLNA receiver apps.
- No monetisation/billing/ads work unless a task explicitly says so.
- Status words are precise: implemented / built / tested / partial / planned / unavailable.
  Never claim AirPlay 2 on Android, TV or physical-device verification without evidence.

## Hard safety rules (all agents)
1. Never run git write commands: reset, clean, checkout, restore, stash, rebase, commit, push, rm,
   switch, merge, apply, am, cherry-pick.
2. Never delete, move or overwrite untracked files. The working tree holds uncommitted user work.
3. Never run `build.sh`, `rust/scripts/gen-bindings.sh` or `uniffi-bindgen`. Never edit
   `android/app/src/generated/**`, `rust/bindings/**`, `android/app/src/main/jniLibs/**`.
4. Never create, replace or read signing material (`.android/`, keystores) or credentials
   (OAuth token files, `~/.ssh`, keyrings, browser profiles). No assemble/bundle/install tasks
   until the user records a keystore decision.
5. No dependency, toolchain, AGP, Gradle or SDK version changes without approval.
6. One repository writer at a time: write only while `~/ZincCast-Setup/state/WRITER` names you and
   your task. Only Claude Code changes the lock, via `~/ZincCast-Setup/bin/zc lock`.
7. Cross-compiled `.so` output goes outside the repo (`~/ZincCast-Setup/out/`), never into jniLibs.
8. No sudo, no package installs, no network beyond approved build dependencies.

## Usage-limit stop at 96 % (permanent; overrides implementation schedules)
- When any tracked usage limit (5-hour, weekly or other) reaches **96 % consumed**, or would reach it
  before the current operation can finish safely, stop starting work. Let in-flight writes and any running
  agy task finish safely, write `~/ZincCast-Setup/SESSION_HANDOFF_<DATE>-USAGE-PAUSE.md`, verify the
  repository and lock, report, and do no further implementation that session.
  Full procedure: `docs/AGENT_WORKFLOW.md` §7.
- Use genuine usage figures only; never invent or estimate one. A near-limit warning without a figure is a stop.
- Preserve all work as found: no revert, delete, discard, commit, push, binding regeneration or evidence
  removal. Never remove the writer lock blindly.
- Antigravity: if your own quota or usage warning appears, finish the current file edit, make no further
  edits, and end with the T2 report stating "stopped: usage limit" and listing any partial files.

## Antigravity (implementation agent) — additional rules
- You are launched by Claude Code inside a sandbox. Implement ONLY the task brief, ONLY inside its
  allowed paths, using your **file-editing tools only**.
- Do **not** run terminal commands other than read-only `ls`, `cat`, `grep`, `rg`, `find`, `head`,
  `tail`, `wc`. Git, ADB, Gradle, Cargo, builds and tests are unavailable to you by design; Claude
  Code performs all verification. Any other command is auto-denied and ends your run.
- Finish with the T2 report: files changed (path: why), assumptions, not done, risks, deviations.

## Workflow contract
Claude defines a bounded task → snapshot → Antigravity implements (sandboxed) → scope check →
Claude independent review → correction → verification → user approval.
Procedure and templates: `docs/AGENT_WORKFLOW.md`. Current state: `docs/PROGRESS.md`.
