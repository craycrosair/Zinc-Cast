# Zinc Cast Phase 0 — Audit Remediation Report

> [!IMPORTANT]
> **Addendum, 2026-11-16, written 22:34–22:50 IST.** A second independent audit reviewed this report and returned
> **REJECT** for Phase 0 sign-off. This report is kept as the record of the first remediation pass. Its file
> counts are corrected in place below (11 added, 33 revised). Its §6 list of outstanding work is
> **superseded** by `decisions/P0-24.md` §5 (items 1–40), and several of its statements are corrected by
> `evidence/CORRECTION_LOG.md` C-51…C-68 — notably P0-10 and P0-13 are now **PARTIAL**, the P0-06 pcap
> explanation is withdrawn, and there are **eight** empty evidence directories, not seven. See
> `FINAL_CORRECTION_REPORT.md`.

**Performed**: 2026-11-16, 21:30–22:12 IST
**Scope**: correct the Phase 0 evidence package against the independent audit's REJECT findings.
**Phase 1**: **NOT STARTED.** No Phase 1 work was performed or begun.
**Sign-off**: **NOT CLAIMED.** This workspace is ready for a fresh independent audit; it is not approved.

---

## 1. Constraints honoured

| Rule | How it was honoured |
| :--- | :--- |
| Preserve all original raw evidence; never rewrite historical logs | **No original raw log was edited.** Every raw log, metrics JSON, pcap and fixture retains its pre-remediation mtime (19:32–20:53). Corrections are errata beside the originals, or revisions of *interpretive* documents only. |
| Do not fabricate measurements, registry metadata, hardware tests or user observations | No value was invented. The one new capture (P0-05 registry recapture) was taken live from pub.dev and crates.io and re-confirms every original version/date/SDK field. No OBS-01 observation was invented. |
| Never weaken acceptance criteria | The Execution Plan's criteria were restored **verbatim** in P0-05, P0-09, P0-10, P0-11, P0-12, P0-13, P0-14, P0-15, P0-16, P0-17, P0-18, P0-19, P0-20, P0-22, P0-23 and verdicts re-derived against them. |
| Never mark an incomplete or failed task PASS | P0-14 → **FAIL**; P0-05/P0-09/P0-18/P0-19/P0-20 → **PARTIAL**; P0-03 → **CONDITIONAL**; P0-22 → **BLOCKED** (was "Pass Condition Satisfied"); P0-24 → **NOT SIGNED OFF**. |
| LDPlayer is not a substitute for physical Android testing | No emulator result was promoted. P0-15/P0-16 stay BLOCKED; Trigger 2 stays **UNMEASURED**. |
| No credentials; no `sudo -S` | No `sudo` was used at all. A credential sweep of the workspace found nothing (§5.5). |
| Do not delete caches, installers, user files or evidence to free disk | **Nothing was deleted.** The stray `test.pcapng` and all seven empty evidence directories were **preserved** with their provenance documented. |
| No builds, large downloads, media generation or benchmarks (7.7 GiB free, below the 10 GiB floor) | **None were run.** Only small JSON API responses (~100 KB total) were fetched, for the P0-05 recapture. Free space is unchanged at **7.7 GiB**. |
| Do not change firewall rules, network config, permissions or packages | **No mutation of any kind.** The invalid nftables commands were flagged by erratum, never executed. |
| Do not start background services or leave processes running | **No process was started.** Three pre-existing daemons are still running from the original Phase 0 execution (§5.7); they were not started by this pass and were left alone rather than killed without approval. |
| Do not change the architecture decision on assumptions | The trigger rule was applied unchanged. Option A remains the default, now stated **without** citing any throughput figure, and explicitly **provisional**. |
| Do not claim independent approval | Stated throughout: this is the implementer's corrected self-assessment, pending a fresh independent audit. |

---

## 2. File-by-file change report

### 2.1 Files ADDED (11 files in 10 rows — corrected; previously "(9)")

| File | Purpose |
| :--- | :--- |
| `REMEDIATION_REPORT.md` | This report |
| `evidence/CORRECTION_LOG.md` | Claim-level supersession log, C-01 … C-50 |
| `evidence/INDEX.md` | Evidence index: originals vs superseding records vs errata vs additive captures; plus an explicit list of evidence that **does not exist** |
| `evidence/P0-14/ERRATUM.md` | B2 arithmetic (≈1.013 Mbps), verdict correction, telemetry defect (255 samples/180 s), asset unsuitability |
| `evidence/P0-03/firewall_inspection.ERRATUM.md` | Invalid nftables rules — no `INPUT` chain in `table ip filter`, overlapping port set, **must not be executed** |
| `evidence/P0-06/pcap_provenance.md` | The capture holds 33 outbound frames and **zero TV responses**; `test.pcapng` is a 0-packet dumpcap smoke test; the seven empty evidence directories explained |
| `evidence/P0-18/spike_capability_assessment.md` | Line-by-line record of what the WebView spike does and does not demonstrate |
| `evidence/P0-05/registry_recapture_2026-11-16.json` | **New live capture**: publisher IDs, licence/platform score tags, crate licences and rust-versions — the three fields the original harness never requested |
| `media/checksums.corrected.sha256` (+ copy at `evidence/P0-04/checksums.corrected.sha256`) | 17-entry inventory with correct relative paths, HLS segments, variant playlists and both XMLTV fixtures. **All 17 verify OK.** |
| `results/dlna-matrix.NOTES.md` | D06/D12 handling, `NOT_OBSERVED` semantics, rows deliberately not added |

### 2.2 Files REVISED — decision records (24 of 24 now carry criteria / result / verdict / evidence / deviations / limitations)

| File | Change | Verdict before → after |
| :--- | :--- | :--- |
| `decisions/P0-01.md` | Completeness block; stale 22 GB disk figure flagged; firmware recheck raised as OBS-03 | PASS → PASS |
| `decisions/P0-02.md` | Completeness block; debug-only build recorded as a deviation (why the R8 claim is untestable) | PASS → PASS |
| `decisions/P0-03.md` | Gate downgraded; "four-MAC" → seven-row; historical ping mdev 4.472; firewall "removed" → erratum; self-clearance withdrawn | GATE CLEARED → **CONDITIONAL** |
| `decisions/P0-04.md` | Media-set limitations table (M8 unsuitable for B2, M5 one segment not four, nothing ≥60 s); `Deviations: None` → six real deviations; corrected checksum inventory | PASS → PASS (limits recorded) |
| `decisions/P0-05.md` | Rewritten: placeholder licence/publisher/platform exposed; all 16 Dart/Flutter bounds corrected from raw captures; verified publishers and licences added | PASS → **PARTIAL** |
| `decisions/P0-06.md` | Pcap-contains-no-TV-responses warning; result retained on application-level evidence with the limitation disclosed; top-level verdict added | PASS → PASS (caveated) |
| `decisions/P0-07.md` | `Deviations: None` → missing packet capture; limitations section | PASS → PASS |
| `decisions/P0-08.md` | `Deviations: None` → missing packet capture; limitations; sink list is firmware-bound and not predictive (Q02) | PASS → PASS |
| `decisions/P0-09.md` | Plan's criterion restored verbatim (60 s + on-screen picture **and sound**); ~9 s advance and 10 s EOF recorded; no OBS-01 invented | PASS → **PARTIAL** |
| `decisions/P0-10.md` | On-screen column declared unfillable; HLS single-segment caveat; completeness block | PASS → **PASS, protocol level only** |
| `decisions/P0-11.md` | Completeness block; D20 "FAIL to fetch" vs task "result recorded" distinguished; firmware caveat | PASS → PASS |
| `decisions/P0-12.md` | Completeness block; **SEC-01** hardcoded-token limitation | PASS → PASS |
| `decisions/P0-13.md` | ~3 s playback vs required 60 s recorded as a deviation; SEC-01; seek-at-00:00:08 success highlighted | PASS → **PASS with deviation** |
| `decisions/P0-14.md` | **Rewritten.** 13.38 Mbps → ≈1.013 Mbps window average; 180 s vs 30 min; 2 of 3 seeks HTTP 500; ~90 s stall; "zero errors" rebutted; M8 unsuitable | PASS → **FAIL** |
| `decisions/P0-15.md` | Completeness block; Trigger 2 **UNMEASURED** stated plainly; harness itself unvalidated | BLOCKED → BLOCKED |
| `decisions/P0-16.md` | Completeness block; 0 of 40 runs; §3 marked a design default, not a measurement | BLOCKED → BLOCKED |
| `decisions/P0-17.md` | **Android 9 / API 28 → Android 14 / API 34**; completeness block; Android 17 stays blocked | BLOCKED → BLOCKED |
| `decisions/P0-18.md` | **Rewritten.** Demonstrated vs untested split; fullscreen/upload/download/document-start/5-tab/memory claims withdrawn; nonexistent evidence citations removed; counter-app is not a failed build; 6.1.5 arm never run; emulator = API 34 | PASS → **PARTIAL** |
| `decisions/P0-19.md` | **Rewritten.** Zero of three APKs built; estimates removed from the measured table; `media_kit` native licences never inspected; versions reconciled with P0-05; selection withdrawn; disk halt retained | PARTIAL → PARTIAL (content corrected) |
| `decisions/P0-20.md` | **Rewritten.** Fixture labelled SYNTHETIC; parser described accurately (line counting, no `package:xml`, no isolate); measurements preserved for the fixture only | PASS → **PARTIAL** |
| `decisions/P0-21.md` | Search scope narrowed to what was run; conclusion (no in-house Rust engine; Trigger 1 did not fire) preserved and separately justified | N/A → N/A |
| `decisions/P0-22.md` | "Pass Condition Satisfied" removed; **nothing was filed**; completeness block | (implied pass) → **BLOCKED** |
| `decisions/P0-23.md` | Full-subnet-ARP-sweep claim withdrawn; §3 relabelled desk research; completeness block | BLOCKED → BLOCKED |
| `decisions/P0-24.md` | **Rewritten.** Trigger table; corrected architecture statement with **no throughput citation**; subsystem positions made provisional; 25-item open-decisions list + blocker roll-call; sign-off withheld | PASS → **NOT SIGNED OFF** |

### 2.3 Files REVISED — reports, results, superseding evidence (9 — corrected; previously "(8)")

| File | Change |
| :--- | :--- |
| `BATCH_FINAL_REPORT.md` | Rewritten: 13.38 Mbps/5.87x removed, corrected verdict matrix, corrected findings 7–8, **BLK-04 added**, firmware caveat, honest compliance section, reviewer guide |
| `BATCH_STATUS.md` | Rewritten: corrected verdicts + tally, **real disk figure 7.7 GiB** (was "~11 GiB"), timestamp reconciled, blocker roll-call added |
| `BATCH_BLOCKERS.md` | BLK-01/04/05 expanded; **OBS-03** (firmware recheck), **ENV-01** (disk floor), **SEC-01** (relay tokens) added; timestamp reconciled |
| `results/dlna-matrix.csv` | `PENDING_OBSERVATION` → `NOT_OBSERVED (OBS-01 open)`; D05 EOF clarified; firmware annotated; **D12 × 4 rows added** from P0-13 evidence; **D06 added as NOT_TESTED/MISSING** plus a separate `D06_https_variant` from P0-11 |
| `results/quirks.md` | Q02 broken path fixed; **Q05 rewritten** — successful 00:00:08 seek separated from later failures, second failure identified as post-latch, EOF-proximity causation withdrawn; firmware caveat |
| `evidence/network.md` | Firewall "revoked" → erratum pointer; ping figures corrected with mdev; revision/gate status |
| `evidence/P0-03/corrections.md` | §6 "deleted" → erratum; §8 Correction 9 ping figures (2.935/30.586/158.230/44.666 — matched no file) replaced with the real ones; seven-row table; gate not cleared |
| `evidence/P0-03/tv_reachability_ping.txt` | Historical line corrected to `19.071/26.856/35.252/**4.472**` from the preserved original; OUI section labelled **RECONSTRUCTED PROSE** with a pointer to the verbatim `tshark` output |
| `evidence/P0-22/apple_multicast_entitlement_request.md` | DRAFT–NOT-SUBMITTED banner; forward-looking file reference marked as not-yet-existing |

### 2.4 Files NOT touched (originals — verified by mtime)

`decisions/P0-03.original.md` (20:12), `evidence/network.original.md` (20:12),
`evidence/P0-03/tv_reachability_ping.original.txt` (20:12),
`evidence/P0-03/wireshark_inspection_and_permissions.original.txt` (20:12),
`evidence/P0-03/firewall_inspection.txt` (19:34), `media/checksums.sha256` (20:25),
`evidence/P0-04/checksums.sha256` (20:25), `evidence/P0-05/dependency_verification.json` (20:22),
`evidence/P0-05/pub_detailed.json` (20:26), `evidence/P0-06/ssdp_discovery.pcapng` (20:28),
`evidence/P0-06/test.pcapng` (20:26), `evidence/P0-09/play_acceptance.log` (20:32),
`evidence/P0-13/p13_execution.log` / `p13_results.json` (20:45),
`evidence/P0-14/b2_pc_benchmark.log` / `b2_pc_metrics.json` (20:51),
`evidence/P0-20/b3_xmltv_benchmark.log` / `b3_xmltv_results.json` (20:53),
and every file under `harness/`, `spikes/`, `fixtures/`, `media/M*`, `reference/`.

All remediation edits occurred after 21:30; every file above predates that window.

---

## 3. The corrected central numbers

| Claim | Was | Is |
| :--- | :--- | :--- |
| P0-14 sustained throughput | 13.38 Mbps, 5.87× threshold | **≈1.013 Mbps, 0.44× threshold** (22,801,704 B ÷ 180 s × 8) |
| P0-14 run length | (implied valid) | **180 s**, required **1,800 s** |
| P0-14 seeks | 3 issued, 1 quirk | **3 issued, 2 returned HTTP 500** |
| P0-14 renderer state | "sustained playback" | **`LG_TRANSITIONING`, frozen for ≈ the final 90 s** |
| P0-14 verdict | PASS | **FAIL** |
| Historical TV ping mdev | 5.442 ms | **4.472 ms** |
| Emulator OS | Android 9 / API 28 | **Android 14 / API 34** |
| MAC reconciliation table | "four-MAC" | **seven rows** |
| Free disk | "~11 GiB" | **7.7 GiB** (below the 10 GiB floor) |
| M5 | "123 B (4 segs)" | 123 B playlist + **1** segment; 1,537,775 B total |
| P0-05 licence/publisher/platform | VERIFIED | placeholders — now captured for real, or **UNVERIFIED** |

---

## 4. Architecture statement (final wording)

> **Option A remains the blueprint's default because neither Trigger 1 nor Trigger 2 has produced evidence
> requiring a change. This is NOT proof that the Dart relay is sufficient on physical Android hardware.
> Relay throughput remains an open risk.**

Trigger 1 did not fire (no in-house reusable Rust DLNA engine identified). Trigger 2 is **UNMEASURED** — not
passed, not failed. Trigger 3 (HLS→TS remuxing) has **not been approved as a product feature**. Option A is
**provisional** under the original trigger rule; **no Rust architecture decision is finalised**. No P0-14
figure is cited anywhere in support of the choice.

---

## 5. Final validation results

| # | Check | Result |
| :-: | :--- | :--- |
| 1 | Every changed claim cross-checked against its evidence | Done. Each correction in `evidence/CORRECTION_LOG.md` names the file and field it rests on. |
| 2 | Workspace searched for the incorrect 13.38 Mbps sustained claim | **No document asserts it.** Remaining occurrences are (a) the two unmodified raw files, and (b) explicit withdrawal statements in `decisions/P0-14.md`, `decisions/P0-24.md`, `BATCH_FINAL_REPORT.md`, `evidence/P0-14/ERRATUM.md`, `evidence/CORRECTION_LOG.md`, `evidence/INDEX.md`. The 5.87× claim appears only as "void". |
| 3 | Searched for unsupported PASS statuses | All 24 decision records carry an explicit verdict. Tally: 8 PASS, 2 PASS-with-deviation, 5 PARTIAL, 1 FAIL, 1 CONDITIONAL, 5 BLOCKED, 1 NOT APPLICABLE, 1 NOT SIGNED OFF. No task with missing or failed work is marked PASS. |
| 4 | Open blockers listed consistently | All **12** IDs (BLK-01…06, OBS-01…03, ACC-01, ENV-01, SEC-01) now appear in `BATCH_BLOCKERS.md`, `BATCH_FINAL_REPORT.md`, `BATCH_STATUS.md` **and** `decisions/P0-24.md`. BLK-04 was previously missing from two of the four. |
| 5 | No credentials present | Swept `*.md`, `*.txt`, `*.json`, `*.csv`, `*.dart`, `*.py`, `*.sha256` for passwords, keys, bearer/basic auth, private-key headers and `sudo -S`: **no matches**. The only tokens present are the three relay **test** tokens, documented as insecure under SEC-01. |
| 6 | Original evidence preserved | Verified by mtime (§2.4): every raw log, metrics file, pcap and original-suffixed document predates the remediation window. Nothing was deleted, including the 324-byte `test.pcapng` and seven empty directories. |
| 7 | No builds or large experiments started | No build, benchmark, APK, media generation or large download was run. The only network activity was ~100 KB of JSON registry API calls for the P0-05 recapture. The four APKs on disk are the pre-existing debug builds (18:53 and 21:00, both before remediation). |
| 8 | Actual available disk space | **7.7 GiB** (`/dev/sda1  79G  67G  7.7G  90% /`), measured at 22:12 IST. **This is below both the claimed 10 GiB floor and the ~11 GiB previously reported in `BATCH_STATUS.md`.** It is unchanged by remediation. |
| 9 | File-by-file change report | §2 above: **11 files added, 33 revised (24 decision records + 9 others), originals untouched.** *(Corrected; previously "10 … 32".)* |
| 10 | Tasks still needing hardware or further testing | §6 below. |

### 5.7 Processes

Three daemons from the **original** Phase 0 execution are still running and were **not** started by this
pass: `adb` server (PID 11394, started 18:05), a Gradle daemon (PID 37350, 18:43) and a Kotlin compile
daemon (PID 120314, 20:57). All predate the 21:30 remediation window. They were left running rather than
killed, because terminating them is a state change outside this task's mandate; the owner may stop them at
any time. **This pass started no process and left none running.**

---

## 6. Everything still requiring hardware or further testing

### Needs a physical Android handset (BLK-01)
1. **Benchmark B2 on the phone (P0-15)** — the Trigger 2 measurement. **The single largest open risk.**
2. **Android SSDP + MulticastLock (P0-16, V3)** — 20 runs with the lock, 20 without, plus 5 min passive NOTIFY; two or three brands for a non-provisional result.
3. **Player playback (P0-19)** — M1–M4 and M7 from storage, M4 and M5 over HTTP, in three APK configurations.
4. **WebView re-test on real hardware (P0-18)** — all emulator results are emulator results.
5. **Physical Wi-Fi station-to-station isolation (P0-03 criterion 4)**.

### Needs an Android 17 / API 37 device or image (BLK-02)
6. **Local Network Access permission behaviour (P0-17, V4)** — granted / denied / revoked-mid-session; zero of three error signatures recorded.

### Needs an Apple Developer membership and Mac/iPhone (BLK-03)
7. **File the multicast entitlement request (P0-22)** — drafted, **not filed**; owner action.
8. **iOS discovery and manual pairing.**
9. **iOS WebView validation (V11 iOS half).**
10. **iOS player validation (V13 iOS half).**

### Needs other TV hardware
11. **Samsung Tizen DLNA acceptance (BLK-04)** — Phase 0 acceptance is LG-only.
12. **Android TV / Google TV renderer check (P0-23, BLK-05)**; Apple TV likewise.

### Needs a human at the TV
13. **Visual playback and audio-sync observation (OBS-01)** — open for **every** row of evidence; P0-09's acceptance criterion cannot close without it.
14. **TV standby-wake discovery (OBS-02)** — 5 searches within one minute of waking the TV.
15. **TV firmware / webOS re-check (OBS-03)**.

### Needs router access (BLK-06)
16. **DHCP reservations and AP-isolation / IGMP-snooping confirmation.**

### Needs disk headroom above 10 GiB + owner approval (ENV-01)
17. **Re-run Benchmark B2 on the PC** — 30 minutes, seek every 3 minutes, a representative long-form high-bitrate asset, fixed telemetry (the 255-samples-for-180 s defect).
18. **Produce a valid B2 asset** — M8 (30 s, 1.52 Mbps) is unsuitable.
19. **Release/R8 builds of `flutter_inappwebview` 6.1.5 and 6.2.0-beta.3** — the 6.1.5 comparison arm has never been built.
20. **Three release APKs for the player spike**, with size deltas per ABI and the **`media_kit` native-library licence inspection** (Blueprint Risk R9).
21. **Benchmark B3 against a real XMLTV guide**, re-implemented with a real streaming parser inside a Dart isolate.

### Needs no hardware — protocol work simply not done
22. **D06** — the plain-HTTP public-URL core case was never tested.
23. **D13** — seek semantics; the Q05 HTTP 500 / `LG_TRANSITIONING` latch is unexplained.
24. **D14, D15, D16, D18, D19** — pause/resume/stop, volume/mute, position-reporting accuracy, interruptions, query-string/long-token URLs.
25. **HLS beyond single-segment synthetic playlists** — rollover, live playlists, discontinuity.
26. **Packet captures** for P0-07, P0-08, P0-09, P0-10, P0-11 and P0-13 sessions, and a corrected SSDP capture filter that records inbound responses.
27. **Phase 1 relay token hardening (SEC-01)** — replace hardcoded test tokens with CSPRNG tokens.

### Process
28. **A fresh independent audit of this workspace.** P0-03's gate is CONDITIONAL and Phase 0 is not signed off.
29. **ACC-01** — host account password rotation (owner action).

---

## 7. Items that could not be corrected, and why

| Finding | Status | Why |
| :--- | :--- | :--- |
| P0-14 B2 result | **Left FAILED, not re-run** | A valid run needs 30 minutes and a representative high-bitrate asset. Disk is 7.7 GiB, below the floor; the task forbids running benchmarks; and a rerun needs owner approval. Recorded as an unresolved requirement. |
| P0-18 release builds / 6.1.5 arm | **Left untested** | Builds are prohibited under the disk floor. The claim is marked as source-level only. |
| P0-19 three APK builds | **Left unbuilt** | Same. |
| P0-20 real XMLTV guide | **Left synthetic** | Large downloads are prohibited under the disk floor. |
| OBS-01 visual confirmation | **Left open** | Requires a human at the panel. **No observation was invented.** |
| OBS-02 standby wake | **Left open** | Requires physical remote-control access. |
| OBS-03 firmware re-check | **Left open** | No TV admin or shell access exists. |
| P0-05 Flutter SDK row; crate publisher verification | **Left UNVERIFIED** | No canonical registry endpoint provides them; crates.io has no publisher-verification concept. Labelled `UNVERIFIED` rather than guessed. |
| `media_kit` native-library licences | **Left uninspected** | Depends on a build that cannot be run. |
| P0-21 search output | **Left uncaptured** | The original `find` output was never written to a file. The scope claim was narrowed to what the command actually covered rather than re-running and back-dating a capture. |
| D06 plain-HTTP public URL | **Left NOT_TESTED** | Casting a public URL was not re-attempted; the row records the gap instead of inventing a result. |
| Q05 root cause | **Left unexplained** | Isolating it needs a dedicated D13 experiment on a long-form asset. Only the hypotheses are recorded, explicitly as untested. |
| P0-03 gate | **Left CONDITIONAL** | Only a fresh independent audit can clear it. |
| Pre-existing daemons | **Left running** | Not started by this pass; stopping them is a state change outside this mandate. |
