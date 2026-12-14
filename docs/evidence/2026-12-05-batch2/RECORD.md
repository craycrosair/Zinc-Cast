# Batch 2 — UX corrections: record (2026-12-05, Claude Code as sole writer per owner "all yourself")

Antigravity could not authenticate (agy-run exit 7, credential not in its file store); owner directed Claude Code to
write the batch. Every run kept snapshot → writer lock → scope check → release. All scope checks PASS.

## Runs
| Task | Content | Scope |
|---|---|---|
| ux2a-claude | R-01 blur gate (QuarterDonutNavView.blurAllowed), MiniPlayer TV button + shown callback | PASS |
| ux2b | R-02 BottomBandPolicy (+6 tests), band anchor/reserve/insets in MainActivity, R-11 Browser trigger band | PASS |
| ux2c | Photos: `+` header button, Phone slideshow removed (screen + viewer), PhotoCastOptionsSheet, shuffle (+3 tests), prefs | PASS |
| ux2d | R-03 MediaTitles (+4 tests) + hero card, R-04 logo removed, R-08 sheet copy, PhotoSheet slideshow removed, R-12 time row | PASS |
| ux2e | R-06/R-07 QueueSheet, R-09 Live TV rows, R-10 Settings + About sheet, N-1 song counts | PASS |
| ux2-fix | Review corrections M1 RTL reserve, M2 queue entry-id moves + menu dismissal, L3 viewer run nav, L4 header gear, L5 `+` disabled while loading, L6 +2 tests, L7 Home pane title, 7 lint warnings | PASS |
| ux2-fix2 | LDPlayer: portrait stack child gravity START (centred child shifted off-screen by the reserve) | PASS |
| ux2-fix3 | Re-plan bottom band when the mini player callback is wired | PASS |
| ux2-fix4 | Reserve margins re-set via `layoutParams =` (relative margins were not re-resolved) | PASS |
| ux2-fix5 | Video action sheet footer removed (R-08 consistency) | PASS |

## Verification (final source = build 40018)
- `testDebugUnitTest` (guarded, JDK 21): exit 0, 81 suites, **669 tests, 0 failures, 2 skipped** (baseline 654).
- `lintDebug`: exit 0, **0 errors, 160 warnings + 1 hint** (= baseline; 7 new UseKtx warnings fixed in ux2-fix).
- Porcelain 230 → 234 (new untracked: MediaTitles.kt, BottomBandPolicy.kt, PhotoCastOptionsSheet.kt, test/core/).
- Independent android-reviewer: 0 High, 2 Medium, 5 Low → all fixed in ux2-fix.
- Builds 40014–40018 via `release-debug.sh` (all gates PASS: identity, 4 ABIs, debug cert 0dd844b0…3cd467, zipalign,
  native ×4, no READ_MEDIA_IMAGES, LDPlayer identity). 40018 APK sha256 e523fe0d…a8b714, installed on 192.168.1.34.

## LDPlayer (EMULATOR, x86_64 + ARM translation) — evidence/ in this folder
| Check | Result | Shot |
|---|---|---|
| 360 dp Home: no logo, search+gear row, idle Dock folded into mini player TV button, trigger above (narrow) | pass | 01 |
| 411 dp (`wm density 280`, reset after) band: trigger shares the mini player row, reserve applied | **failed on 40014** (off-screen shift), **failed on 40015/16** (reserve ignored until config change), **pass on 40017** | 02, 04, 05, 06 |
| Ring opened in band mode | pass | 07 |
| Photos: `+` header, single Cast slideshow primary, no phone slideshow | pass | 08 |
| Cast options sheet: 3/5/10/20 s, Repeat, Shuffle, TV note, Start; Shuffle remembered across reopen | pass | 09 |
| R-01 Browser page (archive.org) stays visible under the open ring | pass | 10, 11 |
| R-11 WebView ends above the trigger band | pass | 10 |
| R-09 Live TV row "zc-test / 4 channels" (details in TalkBack description) | pass | 12 |
| R-10 Settings one-line subtitles | pass | 13 |
| Left-handed band mirrors (trigger 35–133 px, mini player 154–699 px) | pass | 14 |
| R-06/R-07 Music queue: one ⋯ per row; Move down / Move up reorder correctly | pass | 15, 16 |
| R-12 player opening: "00:00 · 00:05" (known length) — unknown-length case **not reproduced** | inconclusive | 17 |
| No FATAL exceptions in logcat for the session | pass | — |

## Not verified
TalkBack speech, RTL locale, landscape/rail on device, large font, physical device, any TV. R-12 unknown-duration path
and R-03 long release name on the hero card were not exercised on the emulator (R-03 logic is unit-tested).
Pre-existing: `placeBanner()` sets relative margins in place (same latent issue as ux2-fix4; changes only on
configuration changes, where margins re-resolve). R-07 delivered as ⋯ menu + accessibility actions, no drag handle.

## Follow-up (owner feedback, 2026-12-05): Browser bottom gap
The R-11 trigger strip left an empty black band under every page. Run `ux2-gap` (scope PASS) removed it: the WebView
runs to the system bar; the trigger floats over the page and tucks away when the page scrolls down (existing
behaviour), which keeps the page's own bottom controls reachable. Build 40019 (gates PASS) verified on LDPlayer:
`22-browser-gap-before-after.png` (before / after at rest / after scrolling).
