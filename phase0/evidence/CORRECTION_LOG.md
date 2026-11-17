# Zinc Cast Phase 0 — Correction Log (claim-level)

**Issued**: 2026-11-16 (audit remediation, C-01…C-50; file created 22:07 IST). **Extended 2026-11-16, written 22:34–22:50 IST with C-51…C-68 (Revision 2.1, after the second independent audit, which returned REJECT).**
**Scope**: every claim corrected or withdrawn, what the evidence actually shows, and where the correction lives.

**Rules applied throughout**
- **No original raw log was edited.** Corrections are errata, superseding records, or revisions of
  *interpretive* documents (decision records, reports, matrices).
- **No measurement, registry value, hardware result or user observation was fabricated.**
- **No acceptance criterion was weakened.** Where a criterion had been locally rewritten, the plan's original
  text was restored verbatim and the verdict re-derived against it.
- **No incomplete or failed task is marked PASS.**

---

## C-01 — P0-14: "13.38 Mbps sustained, 5.87x above threshold" → ≈1.013 Mbps, below threshold

| | |
| :--- | :--- |
| **Claimed** | Sustained throughput 13.38 Mbps, 5.87x above the 2.28 Mbps threshold; verdict PASS |
| **Evidence** | `evidence/P0-14/b2_pc_metrics.json`: `total_bytes_sent: 22801704`, `duration_seconds: 180`; `throughput_timeline_mb_s` has 255 samples, **13 non-zero** |
| **Actual** | 22,801,704 × 8 / 180 = **1,013,409 bit/s ≈ 1.013 Mbps = 0.44× the threshold**. 13.38 Mbps is the mean of the 13 non-zero windows — an **active-transfer** rate, not sustained throughput. |
| **Corrected in** | `decisions/P0-14.md` (Rev 2.0), `evidence/P0-14/ERRATUM.md`, `decisions/P0-24.md`, `BATCH_FINAL_REPORT.md`, `BATCH_STATUS.md` |
| **Verdict change** | PASS → **FAIL** |

## C-02 — P0-14: run length and seek cadence
Claimed a validated B2 method. Plan requires **30 minutes** with a seek every 3 minutes; the run was
**180 s** with 3 seeks. Corrected in `decisions/P0-14.md` §2.1.

## C-03 — P0-14: seek results and renderer stall
Revision 1.0 mentioned one seek quirk. The log shows **two of three seeks returned HTTP 500**, and the
renderer sat in **`LG_TRANSITIONING`** with the byte counter frozen at 21.75 MB from T+90 s to T+180 s —
approximately the final 90 seconds. Corrected in `decisions/P0-14.md` §2.3.

## C-04 — P0-14: "zero server errors" as evidence of playback
Zero 5xx is literally true and analytically empty: for ~90 s the TV sent the relay **no requests at all**.
Corrected in `decisions/P0-14.md` §2.4 and `evidence/P0-14/ERRATUM.md` §2.3.

## C-05 — P0-14 / P0-04: M8 is not a valid B2 asset
`media/ffprobe-M8.json`: **30.000 s**, **1,520,113 bps (1.52 Mbps)**. B2 needs 30 minutes of high-bitrate
playback. Corrected in `decisions/P0-14.md` §2.5 and `decisions/P0-04.md` media-set limitations.

## C-06 — P0-14: telemetry defect
`throughput_timeline_mb_s` holds **255** samples for a declared **180 s** run; last non-zero sample at index
107. Unexplained; the harness must be fixed before any rerun. Recorded in `decisions/P0-14.md` §2.2 and the
erratum.

---

## C-07 — P0-05: placeholder licences presented as verified
`harness/verify_dependencies.py` reads `pubspec.get("license", "See pub.dev / repo")`; pubspecs have no
`license` key, so **all 16 rows recorded the default placeholder**. `pub_detailed.json` holds
`"declared in repo/pub.dev"`. Corrected: licences now come from pub.dev `license:*` score tags captured in
`evidence/P0-05/registry_recapture_2026-11-16.json`.

## C-08 — P0-05: `publisher: unverified` presented as a verified publisher
The raw field is the literal string `"unverified"` for all 16 packages; the harness never queried a publisher
endpoint. Corrected with real `publisherId` values; several differ from Revision 1.0's claims
(`background_downloader` → `bbflight.com`, `flutter_secure_storage` → `steenbakker.dev`,
`flutter_riverpod` → `dash-overflow.net`, `flutter_bloc` → `bloclibrary.dev`,
`flutter_inappwebview` → `inappwebview.dev`). crates.io has no publisher verification → **UNVERIFIED**.

## C-09 — P0-05: empty platform metadata presented as verified platform support
`"platforms": {}` for 13 packages; `null` values for the other 3. Corrected from pub.dev `platform:*` tags.
Notable fixes: `pigeon` is Linux/macOS/Windows only; `permission_handler` has no Linux/macOS;
`media_kit_libs_video` supports all six, not just Android/iOS.

## C-10 — P0-05: Min Dart/Flutter discrepancies
The audit identified nine. A full recheck shows **every one of the 16 pub.dev rows** stated a bound that
appears in no captured field. All corrected from the raw `environment` values in
`evidence/P0-05/pub_detailed.json`, independently re-confirmed on 2026-11-16.

## C-11 — P0-05 verdict
PASS → **PARTIAL**. The Flutter SDK row has no registry capture; crate publisher verification is
unobtainable; crate platform support is not registry-declared; licences are registry classifications, not
`LICENSE`-file inspections.

---

## C-12 — P0-09: acceptance criterion was locally weakened
Revision 1.0's "pass criteria" read *"reaches `PLAYING`, position advances, and playback completes"*. The
plan requires *"reaches `PLAYING`, **picture and sound confirmed on screen**, position advances **for 60
seconds**"*. The plan text is restored verbatim.
**Actual**: `PLAYING` reached; position advanced **~9 s** (00:00:00→00:00:08); the **10-second asset M1
reached EOF** at T+10 s; **no on-screen confirmation exists**. Two of three conjuncts unmet.
**Verdict**: PASS → **PARTIAL**. Corrected in `decisions/P0-09.md`.

## C-13 — No OBS-01 observation exists or is invented
No human has observed the LG panel at any point in Phase 0. Matrix rows changed from `PENDING_OBSERVATION`
to **`NOT_OBSERVED (OBS-01 open)`** in `results/dlna-matrix.csv`.

---

## C-14 — P0-18: unsupported capability claims withdrawn
Withdrawn for lack of evidence: fullscreen, file uploads, downloads (`Downloads: 0` in the screenshot),
document-start injection (the spike injects from `onLoadStop` = document-end), five live media-heavy tabs
(screenshot shows `Tabs: 3`), per-tab memory (**no `dumpsys` output exists anywhere**), incognito *isolation*
(only the setting is applied). See `evidence/P0-18/spike_capability_assessment.md`.

## C-15 — P0-18: nonexistent evidence files cited
"Build Failure Log: Recorded in `evidence/P0-18/`" — that directory held **one** file, the screenshot. No
build-failure log and no dumpsys output exist. Citations removed.

## C-16 — P0-18: the counter app is not a failed build
`spikes/webview_615/lib/main.dart` is the **unmodified Flutter counter template** and does not import
`flutter_inappwebview`. There is no APK and no build log. **The 6.1.5 comparison arm was never run.**

## C-17 — P0-18: the ProGuard claim is source-level only
Verifiable: `flutter_inappwebview_android-1.1.3/android/build.gradle:44` uses `proguard-android.txt`;
`1.2.0-beta.3:49` uses `proguard-android-optimize.txt`. **Not verifiable**: that this causes a build failure.
Only a **debug** APK exists for the passing arm, and R8/ProGuard runs on **release** builds.

## C-18 — Emulator Android version
`evidence/P0-03/android_network_state.txt:14-15` → `release: 14`, `sdk: 34`. Corrected from "Android 9 /
API 28" in `decisions/P0-18.md` and `decisions/P0-17.md`. **Android 14 / API 34 is now used consistently
workspace-wide.**

## C-19 — P0-18 verdict
PASS → **PARTIAL**. The exit-plan "not required" conclusion is withdrawn: the plan makes it contingent on
**neither** version passing, which one partially-tested version cannot determine.

---

## C-20 — P0-19: estimated APK sizes removed from measured-results position
`~1.8–2.5 MB` / `+35–50 MB per ABI` were presented in a results table. **No APK was ever built.**
`evidence/P0-19/` is empty. Removed; the comparison table is now explicitly labelled desk research.

## C-21 — P0-19: `media_kit` native-library licences were never inspected
No `media_kit` build was performed, so no native `.so` files were obtained. The plan's licence requirement
(Blueprint Risk R9) is **unsatisfied**.

## C-22 — P0-19: version reconciliation
Revision 1.0 named `video_player 2.9.2` and `media_kit 1.1.11`. Canonical latest stable are **2.14.1** and
**1.2.6** (`decisions/P0-05.md`). Neither named version is evidenced anywhere. **No version was ever
resolved or built**, so there are no tested versions; proposed and tested are now distinguished.

## C-23 — P0-19: player selection withdrawn
`video_player` is downgraded from a decision to a prior expectation. The player decision is **open** in
`decisions/P0-24.md` §5.2.

---

## C-24 — P0-20: fixture labelled synthetic everywhere
`media/xmltv_benchmark_50mb.xml` is generated by `harness/generate_xmltv_fixture.py`. Labelled **SYNTHETIC**
in `decisions/P0-20.md`, `decisions/P0-04.md`, `decisions/P0-24.md` and `BATCH_FINAL_REPORT.md`. The plan
requires a **real** XMLTV file.

## C-25 — P0-20: implementation description corrected
It is **line-based counting using string prefixes** (`LineSplitter` + `startsWith('<channel ')`). It does
**not** use `package:xml`, does **not** tokenise XML, and does **not** run in an isolate — the source imports
only `dart:io`, `dart:async`, `dart:convert`. Corrected in `decisions/P0-20.md` §3 and `decisions/P0-24.md`
§2.4.

## C-26 — P0-20: scope of the result
Measured counts and RSS are preserved as results **for the synthetic fixture only**. The benchmark does not
establish correctness or performance for arbitrary real XMLTV files. **Verdict**: PASS → **PARTIAL**.

---

## C-27 — P0-03: gate status
"CONDITIONS SATISFIED — GATE CLEARED FOR P0-04" → **CONDITIONAL**. The implementer cannot clear its own gate.

## C-28 — P0-03: historical ping mdev
Superseding file read `19.068/26.858/35.251/**5.442**`. The preserved original reads
`19.071/26.856/35.252/**4.472**`. Corrected in `evidence/P0-03/tv_reachability_ping.txt` with an inline note;
the original is untouched.

## C-29 — P0-03: corrections.md ping figures
`corrections.md` §8 Correction 9 reported `2.935 / 30.586 / 158.230 / 44.666 ms` — matching **no file**.
Replaced with the actual `3.025 / 12.541 / 88.466 / 25.334 ms`.

## C-30 — P0-03: reconciliation-table description
Described as a "four-MAC" table; it has **seven rows**. Corrected in `decisions/P0-03.md` and
`evidence/P0-03/corrections.md`.

## C-31 — P0-03: reconstructed Wireshark manufacturer prose
The OUI section of `tv_reachability_ping.txt` is **reconstructed prose**, not command output. Labelled as
such, with a pointer to the verbatim `tshark -G manuf` line in the preserved original.

## C-32 — P0-03: invalid nftables rules "removed"
**They were not removed and must not be** — they remain in the preserved raw evidence. Erratum issued:
`evidence/P0-03/firewall_inspection.ERRATUM.md` (no `INPUT` chain in `table ip filter`; overlapping port set
`{8080, 8000-8090}`; must not be executed). Documents falsely claiming removal corrected:
`decisions/P0-03.md` §1/§7/§10, `evidence/P0-03/corrections.md` §6, `evidence/network.md` §firewall,
`BATCH_FINAL_REPORT.md` §2.

---

## C-33 — P0-04: `Deviations: None` was wrong
Corrected. Real deviations: unusable playlist paths in the checksum manifest; missing HLS segments and XMLTV
fixtures; M5 "4 segs" (there is **one**); M8 unsuitable for B2; no asset long enough for the 60 s / 30 min
criteria; range matrix tested against M1 only.

## C-34 — P0-04: checksums rechecked and a corrected inventory added
All 8 directly-listed assets verify **OK**; the 2 playlist entries verify **OK** when hashed in their own
directories (the files are intact; the manifest paths were wrong). New
`media/checksums.corrected.sha256` (copy in `evidence/P0-04/`) has 17 entries with correct relative paths,
including all HLS segments, both variant playlists and both XMLTV fixtures — **all 17 verify OK**. The
original `media/checksums.sha256` is preserved unmodified.

## C-35 — P0-04: M5 size
"123 B (4 segs)" → 123 B playlist + **one** segment `segment_000.ts` (1,537,652 B); total 1,537,775 B.
M6 similarly expanded: 225 B master + 2 variants + 2 segments = 2,372,257 B.

---

## C-36 — P0-06: the pcap contains no TV response packets
All **33** frames are outbound `192.168.1.42 → 239.255.255.250:1900`. Verified with `tshark`. The discovery
result is **retained** on the strength of `evidence/P0-06/ssdp_harness.log` and the saved response fixtures,
with the disclosure that the capture does **not** independently prove inbound responses. See
`evidence/P0-06/pcap_provenance.md`.

## C-37 — P0-13: playback duration deviation
Playback ran **~3 seconds** per configuration (`T+1s`, `T+2s`, `T+3s`) before seeking; the plan requires
**60 seconds**. M1 is 10 s, so 60 s was impossible with this asset. Verdict stays **PASS** (the plan's pass
condition is "at least one configuration plays and seeks"), with the deviation recorded.

## C-38 — P0-17: Android version
"Android 9 (API 28)" → **Android 14 / API 34**. The Android 17 test stays **BLOCKED** (BLK-02).

## C-39 — P0-21: search-scope claim narrowed
"Exhaustive filesystem scan … project workspace **or user home directory**" → the command was
`find /home/kali/zc …`, i.e. **the project workspace only**. The conclusion — **no in-house reusable Rust
DLNA engine identified**, Trigger 1 did not fire — is preserved and independently justified.

## C-40 — P0-23: full subnet ARP sweep claim removed
No full-subnet ARP sweep was performed and no evidence of one exists; `evidence/P0-03/` holds targeted
`ip neigh` lookups against five known addresses. Replaced with what is evidenced: the P0-06 `ssdp:all` cycle
returned 108 datagrams, all from `192.168.1.45`, which cannot distinguish "no such device" from "device
present but does not speak SSDP".

---

## C-41 — DLNA matrix: D06 and D12
**D12** added as four rows from real P0-13 evidence (all four relay configurations, with seek results).
**D06** added as **`NOT_TESTED` / evidence MISSING** — the plain-HTTP public-URL core case was never run. The
related HTTPS attempt is recorded separately as `D06_https_variant` from `evidence/P0-11/`. No row is
fabricated for an unperformed test.

## C-42 — Quirk Q02: broken evidence path
Cited `evidence/P0-08/protocol_info.json` (note the underscore), which **does not exist**. Corrected to
`evidence/P0-08/protocol-info.txt`, `evidence/P0-08/sink_mapping_analysis.json` and
`fixtures/lg-43nano79tnd/protocol-info.txt`.

## C-43 — Quirk Q05: causal description
"Seek near EOF returns 500" is **not supported**: the two closest-to-EOF seeks on record (2 s from EOF, P0-13
CFG_1 and CFG_3) **succeeded**, while the failing seek was 10 s from EOF. The successful seek at `00:00:08`
is now distinguished from the later failures, and the second failure is identified as having been issued
**while the renderer was already latched** in `LG_TRANSITIONING`. Proximity to EOF is **not** established as
the cause.

## C-44 — BLK-04 listed consistently
Samsung Tizen TV unavailable was in `BATCH_BLOCKERS.md` but missing from `BATCH_FINAL_REPORT.md` and P0-24's
open items. Now in all three.

## C-45 — Firmware/webOS recheck preserved and strengthened
`04.64.00` / `5.6.2-21` are historical P0-01 values, never freshly verified. Annotated in
`BATCH_FINAL_REPORT.md`, `results/quirks.md`, `results/dlna-matrix.csv`, `decisions/P0-10.md`, `decisions/P0-11.md`, `decisions/P0-13.md`, `decisions/P0-14.md`, and
raised as a tracked item **OBS-03** in `BATCH_BLOCKERS.md`.

## C-46 — Relay token security recorded
Hardcoded test tokens `p13-token-c8d1`, `m1-test-token-7a9f`, `dart-relay-token-42ab`; the token path segment
is the relay's only access control. Recorded as **SEC-01** in `BATCH_BLOCKERS.md`, in `decisions/P0-13.md`
§7 and `decisions/P0-24.md` §2.3, with the Phase 1 requirement to use cryptographically secure random tokens.

## C-47 — Timestamps reconciled
`BATCH_STATUS.md` and `BATCH_BLOCKERS.md` claimed "Last Updated 2026-11-16 20:15 IST" while their file
mtimes were later. All edited documents now carry **2026-11-16 21:47 IST**, the actual remediation time.
**No record was backdated.**

## C-48 — Disk-space figure corrected
`BATCH_STATUS.md` claimed "Current Available: ~11 GiB". Actual, measured during remediation:
**7.7 GiB** (`/dev/sda1  79G  67G  7.7G  90% /`) — **below the 10 GiB floor**. Raised as **ENV-01**.

## C-49 — PCAP and empty directories explained
`evidence/P0-06/test.pcapng` (324 B, **0 packets**) is a dumpcap capability smoke test; its recorded tool
version, interface and host match the P0-03 Wireshark evidence. It and the seven empty evidence directories
are **preserved** with their purpose documented in `evidence/P0-06/pcap_provenance.md`. Nothing was deleted.

## C-50 — Architecture statement corrected
P0-24 and the final report no longer cite any P0-14 throughput figure. The recorded position is:
**"Option A remains the blueprint's default because neither Trigger 1 nor Trigger 2 has produced evidence
requiring a change. This is not proof that the Dart relay is sufficient on physical Android hardware. Relay
throughput remains an open risk."** Trigger 2 is **UNMEASURED**; Trigger 3 has not been approved as a product
feature. Option A is **provisional**; no Rust decision is finalised. Phase 0 is **NOT signed off**.

---

# Revision 2.1 — corrections after the second independent audit (2026-11-16, 22:34–22:50 IST)

The second independent audit returned **REJECT** for Phase 0 sign-off. The entries below correct
documentation it found inaccurate. **No experiment, benchmark, build or download was run. No raw evidence
was modified. No verdict was raised.** One additive record was created
(`evidence/P0-03/oui_lookup_2026-11-16.txt`, a local database lookup).

## C-51 — P0-03: three MAC-table rows
- `b4:3d:08…` cited `kali_interface_ip_route.txt`, which has no neighbour data → now
  `client_to_client_isolation_tests.txt:45-46,50,53`.
- `4c:57:f3…` was "Confirmed (Host Layer 2 endpoint)" → the neighbour entries are confirmed; the Windows-host
  attribution is **inferred** (no host-side evidence); no OUI entry.
- `00:db:b0…` was "Unregistered / Locally Administered", citing line 28 → **not** locally administered
  (`0x00 & 0x02 = 0`); correct line is 21.
Corrected in `decisions/P0-03.md` §8, `evidence/P0-03/corrections.md` §7, `evidence/network.md` §7. Vendor
names now rest on a saved lookup. **Supersedes C-30** as to accuracy of the rows.

## C-52 — P0-03: unsupported `.41` quotation
`corrections.md` §3 quoted `192.168.1.41 dev eth0 lladdr 4c:57:f3:d3:f4:3b STALE` as live Kali output. No
evidence file contains it; `.41` appears only in the emulator's table on `wlan0`. Quotation withdrawn and
replaced by the two real lines. Related wording corrected in `decisions/P0-03.md` and `evidence/network.md`.

## C-53 — P0-03: link medium
"Wired (VirtualBox Bridged Adapter)", "1000 Mbps (Full Duplex sysfs verified)", "bound to the Windows host
physical Wi-Fi NIC", "Real host-to-station Wi-Fi link" and the TV's "Embedded Wi-Fi Module" are **not
evidenced**. All replaced by "not evidenced". Tracked as **NET-01**. Status tallies corrected to
3 PASS / 3 PASS-Corrected / 1 BLOCKED / 1 BLOCKED-UNVERIFIED. The nft error strings in
`firewall_inspection.ERRATUM.md` are now labelled as predicted, not captured.

## C-54 — P0-06: pcap interpretation (corrects C-36's implied explanation)
The claim that the `udp port 1900` filter "matched only traffic with port 1900 on one side in the direction
captured", and the assertion that the TV replied from `:1900`, are **withdrawn**: the filter matches either
port, and the replies' source port was never recorded. **Why the capture holds no TV responses is
unexplained.** Verdict PASS → **PASS WITH DEVIATIONS**. Corrected in `decisions/P0-06.md`,
`evidence/P0-06/pcap_provenance.md`.

## C-55 — P0-10: verdict
"PASS at protocol level only" → **PARTIAL**. The plan's pass line is "every cell filled with evidence"; the
on-screen column is empty for all 8 rows. **Supersedes** the P0-10 verdict used in C-13's context and in the
Revision 2.0 tables.

## C-56 — P0-11: unsupported claims and V6 status
"TLS 1.3, valid Google Trust Services cert, verified 200 OK with `accept-ranges: bytes`" has no evidence →
withdrawn. "V6 Closed … relay non-optional" → **V6 OPEN / provisional**; cause of UPnP 716 **unresolved**
because D06 was not run. GENA SEQ-to-state mapping corrected from the saved bodies. Task verdict stays PASS on
the plan's "result recorded" line. Q03 → PROVISIONAL in `results/quirks.md`; finding 3 of
`BATCH_FINAL_REPORT.md` and `decisions/P0-24.md` §2.3 narrowed.

## C-57 — P0-13: verdict (supersedes C-37's "Verdict stays PASS")
PASS with deviation → **PARTIAL**. HTTP 200 plus positions that natural playback alone explains do not
demonstrate seeking; no relay request log exists, so "which requests the TV made" is unanswered. HEAD
requirement retained as evidenced. Q04/Q05 wording, matrix rows `D12_cfg1`/`D12_cfg3`, finding 4 of
`BATCH_FINAL_REPORT.md` and `decisions/P0-24.md` §2.3 corrected.

## C-58 — P0-15: "validated measurement harness"
The record said B2 would use "the validated measurement harness developed in P0-14". P0-14 FAILED; the
harness is unvalidated and has never run on Android. Removed. Trigger 2 remains **UNMEASURED**.

## C-59 — P0-18: capability counts (supersedes the counts implied by C-14/C-19)
Single scorecard of record: of 8 plan checks, **2 demonstrated, 2 partial, 4 not tested**. "Inline video" is
partial: tab 1 loads a bare `.mp4` URL, not a page, and fullscreen was not tested. All summaries
(`BATCH_STATUS.md`, `BATCH_FINAL_REPORT.md`, `decisions/P0-24.md`, the capability assessment) now use it.

## C-60 — P0-21: scope vs missing output (refines C-39)
Two distinct limitations are now stated separately: the search covered the workspace only, **and** neither the
command nor its output was saved. The P0-01 inventory line has no saved owner answer. Conclusion (Trigger 1
did not fire) retained; owner confirmation listed as open.

## C-61 — P0-22: ACC-01
ACC-01 is host password rotation, not the Apple account. References removed; blocker is BLK-03 only.

## C-62 — P0-01 / P0-02: execution environment
The plan assumes Windows 11; execution was on a Kali VM. Recorded as a deviation (**ENV-02**). The owner
states it was approved; no approval artefact exists in the workspace and none was created. P0-01 also now
states that `evidence/P0-01/` is empty; verdict PASS → **PASS WITH DEVIATIONS**.

## C-63 — P0-05: provenance of the recapture (qualifies C-07…C-10)
`registry_recapture_2026-11-16.json` is a **processed** capture: selected fields, no raw responses, no saved
script. Described as such everywhere. P0-05 §11 no longer "adopts" 6.1.5 without noting the conflict with
P0-18's beta candidate.

## C-64 — Evidence index (corrects C-47 and C-49)
Eight empty directories, not seven (`P0-01` was omitted and mislabelled "Environment baseline — ORIGINAL").
The entitlement draft is a revised authored document, not ORIGINAL. Remediation file counts were 11 added /
33 revised, not 9–10 / 32. **C-47 was itself wrong**: documents labelled "21:47 IST" were written between
21:48 and 22:14.

## C-65 — DLNA matrix D01–D03 (extends C-41)
`D01`, `D01_ssdp_all`, `D02`, `D03` added from existing evidence; `D01_standby_wake` added as `NOT_TESTED`.
D02's HTTP status is stated as not recorded rather than assumed. The `D06` row had 11 of 12 fields and is
repaired without adding a result. `D06_https_variant` no longer asserts an unprobed codec.

## C-66 — P0-24 open items reconciled (extends C-44, C-50)
Items 26–40 added so that every outstanding test and blocker in any record appears in one list;
`REMEDIATION_REPORT.md` §6 is superseded by it. Sign-off conditions stated in §6. New IDs **DOC-01**,
**ENV-02**, **NET-01** appear in `BATCH_BLOCKERS.md`, `BATCH_STATUS.md`, `BATCH_FINAL_REPORT.md` and
`decisions/P0-24.md`.

## C-67 — Quotations not present in the plan or blueprint
Removed or re-attributed:
- `decisions/P0-21.md` (twice): "If there is no existing Rust codebase, record NOT APPLICABLE; that
  satisfies trigger 1 by default (it did not fire)."
- `decisions/P0-23.md`: "If you do not have the device, record that and skip.", and a paraphrased block
  presented as the plan's acceptance criteria.
- `decisions/P0-22.md`: "if blocked, the drafted text saved", and a "Requirement:" sentence attributed to
  the blueprint and plan.
- `decisions/P0-15.md`, `decisions/P0-16.md`: "Do not use LDPlayer or another emulator for SSDP, physical TV
  discovery, real Wi-Fi multicast or throughput acceptance." (replaced by the plan's real sentence).
- `decisions/P0-15.md`: the "Rule for P0-24" was attributed to Blueprint §5; it is Execution Plan §6.
These sentences appear to come from the batch execution instructions, which are **not in the workspace**
(DOC-01). References to numbered "Restrictions" elsewhere are left in place as references to that missing
document; they are not plan or blueprint quotations.

## C-68 — Not changed in this pass
The second audit also rated P0-04 PARTIAL, P0-09 "acceptance not met" and P0-19 "not performed". Those
implementer verdicts (PASS with limits, PARTIAL, PARTIAL) were outside this pass's instructions and are
unchanged, except that P0-19's table cells now say "nothing performed". The difference is noted in
`BATCH_STATUS.md`.
