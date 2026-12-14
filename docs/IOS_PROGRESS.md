# Zinc Cast iOS — Progress (overwrite in place; ≤ 60 lines; Android state lives in docs/PROGRESS.md)

**Updated:** 2026-12-06 · Claude Code · **IOS-1 checkpoint 1: pure-Swift core done (host-tested); app UI layer next**
**Plan:** `docs/IOS_DEVELOPMENT_PLAN.md` · **Writer:** Claude Code (owner authorisation 2026-12-06, IOS-1 only;
Antigravity still signed out, not used) · Android Batch 3 runs in parallel in another session (lock handed over by message).

## Toolchain (approved 2026-12-06)
- Official image `docker.io/library/swift:6.4.3-bookworm`, digest `sha256:92d8f5e313f768e936e0944ceca3c31bd93ff5be9d7453b4838098b49db8b38b`
  (image id `ff67b300…`, amd64, Swift 6.4.3-RELEASE). Download 1.39 GB compressed, 4.37 GB stored. First pull failed on a
  DNS timeout (no image left), retry succeeded.
- Runner `~/ZincCast-Setup/ios-tools/swift-container.sh <pkg> test`: `--pull never --network none --cap-drop ALL
  --security-opt no-new-privileges --read-only`, non-root, package mounted read-only, output in `~/ZincCast-Setup/out/swift/`.

## IOS-1 runs (all written by Claude Code; scope check after each)
| Run | Files | Scope |
|---|---|---|
| 1a.w | Package.swift, Models, MediaQueue | PASS |
| 1b | ModelsTests, MediaQueueTests | PASS |
| 1c | PlayerState, SubtitleParser, SubtitleTrackState | PASS |
| 1d | PlayerState/SubtitleParser/SubtitleTrackState tests | PASS |
| 1e | RemoteSessionState, ReceiverAddress (manual DLNA entry), PhotoCastOptions | PASS |
| 1f | their tests | **FAIL (1)**: a fix to 1e's RemoteSessionState.swift was made under the 1f lock. Content intended; superseded by c1 |
| 1g | LiveTVModels, ServicePorts (ports), PersistenceStore | PASS |
| 1h | LiveTVModels/PersistenceStore/ServicePorts tests | PASS |
| 1.c1 | review corrections: 6 sources + 5 test files, docs | see below |

## Independent review (general-purpose reviewer, read-only): 0 High, 5 Medium, 4 Low — all accepted and fixed in 1.c1
1 stale report could drop the latest queued intent (my own 1f fix) → queued intents are never skipped; 2 no protocol
acknowledgement + poll/timeout race → `commandAcknowledged`, 1 s polling while confirming; 3 interrupted AVPlayer seek
cleared a newer seek → `.seekCompleted(targetMs:positionMs:finished:)`; 4 finished item kept its old resume point →
`resumePointToRecord`; 5 parser memory ~30–50× input → streaming blocks, line/block caps; 6 `next`/`previous` offered
when they do nothing; 7 decode repair could shift the current item; 8 cancellation docs overstated → bounded by core
timeouts (3/5/7/20 s), discard late results; 9 redaction gaps (`dump`, playlist origin URL) → `CustomReflectable`.

## Evidence (labels per plan §11)
- **Host tested (Kali, Linux container):** `swift test -Xswiftc -warnings-as-errors`, ZincCastKit: clean from-scratch build, **119 tests, 0 failures, 0 warnings** (2026-12-06, after 1.c1); before review 108/108
- **Static reviewed:** the 11 sources above (independent review + corrections).
- **Apple build pending / Simulator pending / iPhone pending:** everything; no SwiftUI/AVFoundation/WebKit code exists yet.
- **External integration pending:** all casting (fakes only; no receiver contacted).

## Next (IOS-1 continued)
App target sources (`ios/ZincCastApp/`): tokens, components, navigation fan, six screens, Xcode project — compile
is **Apple build pending** (no SDK on Kali). Then IOS-2.

## Open approvals
iPhone model + iOS version (deployment target, default iOS 17). Later: Mac route, Apple Account in Xcode, bundle ID,
Cast SDK, Info.plist keys, Rust Apple build. Not authorised: Mac purchase/rental, paid membership, entitlement request.

## Key findings
- UniFFI 0.32.2 Swift async does not cancel Rust futures: explicit cancel/stop/end everywhere (ports enforce it).
- DLNA automatic discovery needs the multicast entitlement; Personal Team eligibility **unverified**. Manual pairing
  with a full description URL works with today's API; IP-only entry needs a Rust addition (plan §6.3).
