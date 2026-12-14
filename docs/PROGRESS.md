# Zinc Cast — Progress (overwrite in place; ≤ 60 lines; history lives in ~/ZincCast-Setup/)

**Updated:** 2026-12-05 · Claude Code (**Upgrade Batch 2 UX: implemented, tested, emulator-verified; Batch 3 next**)
**Handoff:** this file + `docs/evidence/2026-12-05-batch2/RECORD.md` (Batch 2 runs, review, LDPlayer results).

## Current state
- Authority: owner approval 2026-12-03 (alpha.3 build + LDPlayer visual verification + one correction batch), debug
  signing identity only. Production signing, publication, monetisation and casting to a real TV stay out of scope.
- WP-1 conditionally accepted (D-11). WP-2…11 closed. Batches A–D closed; Batch E host part done; UX batch implemented.
- Repo: `main` @ `7f77d97`, no commits. Uncommitted work preserved (porcelain ≈ 219 entries, incl. approved deletions).
- Writer lock: `~/ZincCast-Setup/bin/zc lock status`. Version ledger: `android/version-history.txt` (last 40019).
- Matrix: `docs/REQUIREMENTS_TRACEABILITY.md`; register: `docs/DEFECTS_AND_LIMITATIONS.md`.

## Gap summary
- **All six destinations implemented**, emulator-checked on LDPlayer R3 (Home, Browser, Videos, Live TV, Music, Photos).
- **Casting:** DLNA/UPnP + Chromecast implemented, host-tested; pickers verified on LDPlayer, **no cast to a TV performed**.
- **Native libraries:** P-2d (2026-12-01) packaged in every R3 APK, byte-identical (stripped) to the approved build; the
  app starts and runs on LDPlayer x86_64 (emulator evidence only, no physical device).
- **Open findings:** F-10 (DL-01), F-17 (partial), F-24 (DL-07); R3 residual DL-37; test gaps DL-38, DL-39.

## Stage A player (2026-12-05): implemented, host-tested, NOT device-verified — `docs/STAGE_A_PLAYER_REPORT.md`
- Roadmap `docs/ZINC_CAST_PLAYER_REMOTE_ROADMAP.md`. Runs A1–A5 + correction c3 (all scope PASS); android + security
  review findings fixed (ReDoS, hostile TTML, resume key race, dead sheets). Media3 1.9.4; no dep/permission/FFI change.
- Host 2026-12-05: `testDebugUnitTest` 654 tests, 0 failures, 2 skipped; `lintDebug` 0 errors. Next: OD-7 LDPlayer round.

## Upgrade Batch 2 UX (2026-12-05): implemented, unit-tested, LDPlayer-verified — `docs/evidence/2026-12-05-batch2/`
- Claude Code wrote it (Antigravity sign-in unavailable; owner: "all yourself"). 10 runs, all scope PASS; android-reviewer
  0 High / 2 Med / 5 Low, all fixed. R-01…R-12 + N-1 done (R-07 as ⋯ menu + a11y actions, no drag handle).
- LDPlayer found two band-mode layout bugs (centred child shifted off-screen; relative margins not re-resolved) → fixed,
  re-verified at 360 dp (narrow fallback) and 411 dp (band, both hands). Not checked: TalkBack, RTL, R-12 unknown length.
- Owner feedback: Browser bottom gap → page now runs to the bottom edge; trigger floats and tucks on scroll (build 40019).

## LDPlayer Round 3 (2026-12-03, EMULATOR) — `docs/LDPLAYER_R3_UX_VERIFICATION.md`
- Builds 40003…40010 gated; findings D1–D8 fixed or by design (DL-37). Evidence `docs/evidence/2026-12-03-ldplayer-r3/`.

## Last verified build (2026-12-05, build 40018 / 0.4.0-alpha.18, debug)
- `testDebugUnitTest`: exit 0, 81 suites, **669 tests, 0 failures, 2 skipped**. `lintDebug`: exit 0, **0 errors**,
  160 warnings (style, = baseline). Guarded Gradle, JDK 21. Rust not re-run (no Rust change in Batch 2).
- APK SHA-256 `e523fe0d…a8b714`, all release-debug gates PASS, installed on LDPlayer 192.168.1.34.

## Deferred limitations (NOT verified)
1. Physical-device behaviour (any device) and TV-side casting: never exercised (D-11 for devices; no TV authorised).
2. F-10 flicker open (diagnostics only). 3. WP-4b stale "Updated" row (DL-02, not reproduced).
4. TalkBack speech, Switch Access, hardware keyboard/D-pad (LIM-15, LIM-41).
5. D2D/backup exclusion on a real API 31+ device (WP-6).
6. Videos: API 34 partial media access (READ_MEDIA_VISUAL_USER_SELECTED) not supported.
7. Queues: no TV auto-advance; no MediaSession queue controls (LIM-18, 20–22).
8. Photos: TV-side end detection and in-flight stop need a TV (LIM-28).
9. Test gaps: pending-cast-action selection (DL-38) and the Clear History failure path (DL-39).

## Owner decisions (recorded in 13_PHASE1_DECISION_RECORD.md)
- **D-12 Option A:** Music = READ_MEDIA_AUDIO; Photos = Photo Picker only (no READ_MEDIA_IMAGES).
- **D-13:** Chromecast via the official Cast Sender SDK; AirPlay unsupported; Fire TV via DLNA receiver apps only.
- Debug identity: dedicated debug key (cert `0dd844b0…3cd467`) for LDPlayer rounds only.
- Still open: D-11 production keystore; D-9 legal inputs (final text only).

## Next planned action
Upgrade directive 2026-12-05, plan `docs/PLAYER_CAST_UX_UPGRADE_PLAN.md`: Batch 2 UX **done** →
**3 Stage A verify + Stage B (next)** → 4 Chromecast remote → 5 Rust DLNA eventing + subtitle delivery →
**owner binding regeneration** → 6 Kotlin wiring → 7 quality. TV testing stays gated (D-11).
