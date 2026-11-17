# Zinc Cast Phase 0 — Final Documentation Correction Report (Revision 2.1)

**Written**: 2026-11-16, between 22:34 and 22:50 IST
**Trigger**: the second independent Phase 0 audit returned **REJECT**.
**Scope**: a narrow documentation and evidence-index correction pass against that audit's findings.
**Phase 0 sign-off**: **NOT CLAIMED.** **Phase 1**: **NOT STARTED.**

> [!IMPORTANT]
> This pass corrected documents. It ran **no** experiment, benchmark, build or download, changed **no**
> network or system configuration, freed **no** disk space (still 7.7 GiB) and stopped **no** process.
> **No raw log, capture, fixture, media file or harness source was modified**, no acceptance criterion was
> changed, and **no verdict was raised** — four were lowered. Option A remains **provisional**; Trigger 2
> remains **UNMEASURED**.
>
> **Independence note.** These corrections were written by the same reviewer that performed the second
> audit, at the owner's request. That reviewer is therefore no longer independent of this revision; any
> further audit of Revision 2.1 should take that into account.

---

## 1. File-by-file change report

### 1.1 Files added (2)

| File | Purpose |
| :--- | :--- |
| `FINAL_CORRECTION_REPORT.md` | This report |
| `evidence/P0-03/oui_lookup_2026-11-16.txt` | Verbatim output of a local Wireshark manufacturer-database lookup for the MAC prefixes in the P0-03 table. Local read; no network activity. Additive — it replaces nothing. |

### 1.2 Decision records revised (15)

| File | Finding | Change | Verdict before → after |
| :--- | :-: | :--- | :--- |
| `decisions/P0-01.md` | 10 | Kali-instead-of-Windows-11 deviation recorded (owner states it was approved; **no approval artefact exists in the workspace and none was created**); states that `evidence/P0-01/` is empty and was wrongly cited as evidence; phone details, TV-settings reading and owner answers recorded as missing | PASS → **PASS WITH DEVIATIONS** |
| `decisions/P0-02.md` | 10 | Same environment deviation; pins are validated on Linux only | PASS → PASS (deviation added) |
| `decisions/P0-03.md` | 1 | Three MAC rows corrected, confirmed vs inferred separated; `.41` wording corrected; link medium, link speed and TV interface marked **not evidenced**; status tally corrected | CONDITIONAL → CONDITIONAL |
| `decisions/P0-05.md` | 11 | Recapture described as a **processed** capture (no raw responses, no saved script); table heading and wording no longer claim raw-response traceability; §11 notes the 6.1.5 / 6.2.0-beta.3 conflict | PARTIAL → PARTIAL |
| `decisions/P0-06.md` | 2 | Wrong filter explanation withdrawn; absence of TV responses recorded as **unexplained**; source port never recorded | PASS → **PASS WITH DEVIATIONS** |
| `decisions/P0-10.md` | 3 | Pass line is "every cell filled"; on-screen column is 0 of 8 | "PASS, protocol level only" → **PARTIAL** |
| `decisions/P0-11.md` | 4 | TLS 1.3 / valid-certificate / verified-200 claims withdrawn (no evidence); cause of UPnP 716 **unresolved** (no D06 control); V6 "Closed" → **open / provisional**; GENA sequence mapping corrected from the saved bodies | PASS → PASS on "result recorded" only |
| `decisions/P0-13.md` | 5 | Seek not demonstrated (HTTP 200 + natural position advance); relay request evidence recorded as missing; re-run specification added | "PASS with deviation" → **PARTIAL** |
| `decisions/P0-15.md` | 6, 15 | "Validated measurement harness" claim removed; Trigger 2 UNMEASURED; rule re-attributed to Execution Plan §6; non-plan quotation replaced by the plan's real sentence | BLOCKED → BLOCKED |
| `decisions/P0-16.md` | 15 | Same non-plan quotation replaced | BLOCKED → BLOCKED |
| `decisions/P0-18.md` | 7 | Single capability scorecard: of 8 checks, **2 demonstrated, 2 partial, 4 not tested**; "inline video" downgraded to partial (bare `.mp4` URL, no fullscreen); all internal counts aligned | PARTIAL → PARTIAL |
| `decisions/P0-21.md` | 8, 15 | Search **scope** and **missing saved output** stated as separate limitations; P0-01 basis noted as unevidenced; non-plan quotation removed (two places); conclusion preserved | N/A → N/A |
| `decisions/P0-22.md` | 9, 15 | ACC-01 references removed (BLK-03 only); non-plan "fallback" quotation and "Requirement" sentence removed or re-attributed | BLOCKED → BLOCKED |
| `decisions/P0-23.md` | 15 | Non-plan quotation and paraphrased "acceptance criteria" replaced by the plan's actual text; address count corrected | BLOCKED → BLOCKED |
| `decisions/P0-24.md` | 14 | §2.1/§2.3/§3 narrowed to match the above; verdict table updated; **items 26–40 added** to the open list; roll-call extended; §6 now lists sign-off conditions | NOT SIGNED OFF → NOT SIGNED OFF |

### 1.3 Reports, results and index revised (15)

| File | Finding | Change |
| :--- | :-: | :--- |
| `BATCH_STATUS.md` | 3, 5, 7, 14 | Verdict matrix and tally (6 PASS, 2 PASS WITH DEVIATIONS, 7 PARTIAL, 1 FAIL, 1 CONDITIONAL, 5 BLOCKED, 1 N/A, 1 NOT SIGNED OFF); auditor's differing ratings for P0-04/09/19 noted; DOC-01, ENV-02, NET-01 added |
| `BATCH_FINAL_REPORT.md` | 2–7, 10, 14 | Executive summary, findings 3–5 and 7, verdict matrix, P0-03 section and blocker table corrected; environment deviation stated in the header |
| `BATCH_BLOCKERS.md` | 10, 14, 15 | DOC-01 (missing "Restrictions" document; no version control), ENV-02 (Kali environment), NET-01 (link medium) added |
| `results/dlna-matrix.csv` | 13 | `D01`, `D01_ssdp_all`, `D02`, `D03` added from existing evidence; `D01_standby_wake` added as `NOT_TESTED`; malformed `D06` row repaired (11 → 12 fields, no result added); unprobed codec claim removed from `D06_https_variant`; D12 seek wording corrected |
| `results/dlna-matrix.NOTES.md` | 13 | Documents the above |
| `results/quirks.md` | 4, 5 | Q03 → PROVISIONAL; Q04 limited to the HEAD requirement; Q05 "succeeded" clarified as "returned HTTP 200" |
| `evidence/INDEX.md` | 12 | Eight empty directories (P0-01 added); entitlement draft relabelled as revised; recapture relabelled as processed; corrected file counts and timestamps; list of non-existent evidence extended |
| `evidence/CORRECTION_LOG.md` | all | Entries C-51 … C-68 |
| `REMEDIATION_REPORT.md` | 12 | Addendum; counts corrected in place (11 added, 33 revised); §6 marked superseded |
| `evidence/network.md` | 1 | MAC rows, `.41` wording, link medium and speed |
| `evidence/P0-03/corrections.md` | 1 | Unsupported `.41` quotation withdrawn; MAC rows; "host Wi-Fi NIC" withdrawn; tally |
| `evidence/P0-03/firewall_inspection.ERRATUM.md` | 1 | Quoted nft error strings labelled as predicted, not captured |
| `evidence/P0-06/pcap_provenance.md` | 2, 12 | "Sent from `192.168.1.45:1900`" withdrawn; cause unexplained; P0-01 added to the empty-directory table |
| `evidence/P0-18/spike_capability_assessment.md` | 7 | Scorecard of record added; inline-video row corrected |
| `evidence/P0-22/apple_multicast_entitlement_request.md` | 9 | ACC-01 removed from the status line |

### 1.4 Not touched

Every raw log, metrics JSON, pcap, fixture, media file, checksum manifest, `*.original.*` file, harness source,
spike source and reference document. Decision records P0-04, P0-07, P0-08, P0-09, P0-12, P0-14, P0-17, P0-19,
P0-20 were not edited.

### 1.5 Known differences left in place

The second audit rated **P0-04 PARTIAL**, **P0-09 acceptance not met** and **P0-19 not performed**. The
instructions for this pass did not include those three; their records are unchanged (PASS with recorded
limits, PARTIAL, PARTIAL). The difference is noted in `BATCH_STATUS.md` and `CORRECTION_LOG.md` C-68.

---

## 2. Remaining technical tests (no new hardware required)

These need disk headroom above the floor (ENV-01), owner approval, and in two cases a person at the TV.
Numbers in brackets are `decisions/P0-24.md` §5 items.

1. Produce a ≥60 s asset and a long, genuinely high-bitrate B2 asset [28].
2. Re-run **P0-09** — 60 s of advancing position, picture and sound confirmed on screen [26, 16].
3. Re-run **P0-13** — 60 s playback, discriminating seek targets, relay request log [27].
4. Re-run **P0-14** — 30 minutes, seek every 3 minutes, fixed telemetry [2].
5. Fill the on-screen column for all 8 **P0-10** rows [29].
6. **D06** — plain-HTTP public URL; then HTTPS against a project-controlled server [17, 32].
7. **P0-06** — recapture SSDP unfiltered with response source ports logged [30]; standby-wake searches [14].
8. Packet captures for P0-07 to P0-11 and P0-13 [31].
9. **P0-18** — build 6.1.5 and 6.2.0-beta.3 in release; implement and run all 8 capability checks; 5-tab memory [7].
10. **P0-19** — three release APKs, per-ABI sizes, `media_kit` native-licence inspection [8] (playback needs a phone).
11. **P0-20** — real XMLTV guide, real streaming parser, in an isolate [33].
12. **P0-05** — reproducible registry capture; Flutter SDK row; licence files [34].
13. D13–D16, D18, D19 protocol tests and multi-segment / live HLS [18, 19] — blueprint Phase 2 scope, listed for completeness.

## 3. Hardware- and owner-dependent blockers

| ID | Blocker | Blocks |
| :-: | :--- | :--- |
| BLK-01 | No physical Android phone | P0-15 (**Trigger 2**), P0-16, P0-19 playback, WebView re-test, P0-03 station isolation |
| BLK-02 | No Android 17 / API 37 device | P0-17 |
| BLK-03 | No Apple Developer membership, Mac or iPhone | P0-22, all iOS work |
| BLK-04 | No Samsung Tizen TV | Samsung half of acceptance |
| BLK-05 | No Android TV / Google TV | P0-23 |
| BLK-06 | No router admin access | DHCP reservation, AP isolation, IGMP snooping |
| OBS-01 | Nobody has observed the TV | P0-09 acceptance, P0-10, every matrix row |
| OBS-02 | TV standby-wake not exercised | P0-06 |
| OBS-03 | TV firmware / webOS not re-read | all TV findings |
| ENV-01 | 7.7 GiB free, below the 10 GiB floor | every build, benchmark and large asset |
| ENV-02 | Kali VM instead of Windows 11; no approval artefact in the workspace | deviation on record |
| NET-01 | Link medium / SSID / band of host and TV not evidenced | B2 validity |
| DOC-01 | "Restrictions" document absent; no version control or commit hashes | provenance of all experiments |
| ACC-01 | Host password rotation | owner action |
| SEC-01 | Hardcoded relay test tokens | Phase 1 requirement |

**Mapping of `REMEDIATION_REPORT.md` §6 (29 items) to `decisions/P0-24.md` §5**: 1→1 · 2→5 · 3→8 · 4→40 ·
5→38 · 6→6 · 7→9 · 8→10 · 9,10→11 · 11→12 · 12→13 · 13→16 · 14→14 · 15→15 · 16→38 · 17→2 · 18→28 · 19→7 ·
20→8 · 21→33 · 22→17 · 23,24→18 · 25→19 · 26→30,31 · 27→20 · 28→23 · 29→24. Items in P0-24 with no
counterpart in that report: 3, 4, 21, 22, 25, 26, 27, 29, 32, 34, 35, 36, 37, 39.

## 4. What is still unexplained or unverifiable

- Why the P0-06 capture contains no TV responses.
- Why one HTTPS URL returned UPnP 716 (P0-11).
- Why `Seek` returned HTTP 500 and latched the renderer in P0-14 (Q05); whether any seek has ever taken effect.
- Whether the twelve harness/spike sources modified at 21:05 and 21:14 are the code that produced the evidence (one of twelve checked).
- The P0-05 recapture cannot be reproduced from the workspace.

## 5. Remaining Phase 0 sign-off conditions

Phase 0 can be signed off only when the plan's own precondition holds: every task **done or explicitly
blocked**. Blocks the plan allows: BLK-02, BLK-03, BLK-04, BLK-05 and the P0-11 stretch items. Everything
else must be done:

1. **P0-09** passes as written (PLAYING, picture and sound on screen, 60 s).
2. **P0-14** passes with a valid 30-minute run.
3. **P0-15** is run on a physical phone so **Trigger 2 is measured** — or the owner records an explicit
   decision to carry it into Phase 1 as an accepted, unmeasured risk.
4. **P0-13** shows a configuration that plays **and seeks**, with request evidence.
5. **P0-10** has every cell filled.
6. **P0-16**, **P0-18**, **P0-19** and **P0-20** are completed as specified.
7. **P0-05** residual rows are closed or explicitly accepted.
8. The **P0-03** gate is accepted by a reviewer other than the author of its corrections.
9. The owner supplies: confirmation that no Rust DLNA engine exists; the link medium / SSID / band; the
   approval record for the Kali environment if one is wanted on file; and the plugin-version and player
   decisions, taken from completed tables.

**Architecture**: Option A remains the blueprint's **provisional** default. Trigger 1 did not fire.
Trigger 2 is **UNMEASURED**. Trigger 3 is not approved. No throughput figure supports the choice.

No further audit has been requested by this pass.
