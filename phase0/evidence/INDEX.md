# Zinc Cast Phase 0 — Evidence Index

**Issued**: 2026-11-16 (audit remediation; file actually created 22:08 IST — the "21:47" previously shown here was the nominal remediation time, not this file's write time). **Revised 2026-11-16, written 22:34–22:50 IST — Revision 2.1, after the second independent audit.**
**Purpose**: state, for every evidence artefact, whether it is an **ORIGINAL** (never edited), a
**SUPERSEDING RECORD** (a corrected replacement, with the original preserved alongside), an **ERRATUM**
(a correction that sits beside an untouched original), or an **ADDITIVE CAPTURE** (new data gathered during
remediation).

> **Rule**: originals are never rewritten. Where an original contains a wrong number or a wrong verdict, the
> correction lives in an erratum or a superseding document, and the original stays exactly as produced.

---

## Root documents

| File | Kind | Note |
| :--- | :--- | :--- |
| `BATCH_FINAL_REPORT.md` | Revised (Rev 2.0) | Interpretive report; corrected verdicts, 13.38 Mbps claim removed |
| `BATCH_STATUS.md` | Revised (Rev 2.0) | Corrected verdicts, real disk figure (7.7 GiB) |
| `BATCH_BLOCKERS.md` | Revised (Rev 2.0) | BLK-04 cross-referenced; OBS-03, ENV-01, SEC-01 added |
| `REMEDIATION_REPORT.md` | **Added** | File-by-file change report and validation results |
| `evidence/CORRECTION_LOG.md` | **Added** | Claim-level supersession log (C-01 … C-50) |
| `evidence/INDEX.md` | **Added** (Rev 2.1 revised) | This file |
| `FINAL_CORRECTION_REPORT.md` | **Added in Rev 2.1** | Change report for the corrections after the second independent audit; remaining tests, blockers, sign-off conditions |

## Preserved originals — do NOT treat as current

| File | Superseded by |
| :--- | :--- |
| `decisions/P0-03.original.md` | `decisions/P0-03.md` (Rev 3.0) |
| `evidence/network.original.md` | `evidence/network.md` (Rev 3.0) |
| `evidence/P0-03/tv_reachability_ping.original.txt` | `evidence/P0-03/tv_reachability_ping.txt` |
| `evidence/P0-03/wireshark_inspection_and_permissions.original.txt` | `evidence/P0-03/wireshark_inspection_and_permissions.txt` |
| `media/checksums.sha256` (+ copy in `evidence/P0-04/`) | `media/checksums.corrected.sha256` (+ copy in `evidence/P0-04/`) |

## Errata — corrections beside untouched originals

| Erratum | Applies to | Subject |
| :--- | :--- | :--- |
| `evidence/P0-14/ERRATUM.md` | `evidence/P0-14/b2_pc_benchmark.log`, `b2_pc_metrics.json` | Throughput arithmetic, verdict, telemetry defect, asset unsuitability |
| `evidence/P0-03/firewall_inspection.ERRATUM.md` | `evidence/P0-03/firewall_inspection.txt` §6 | Invalid nftables rules — **do not execute** |
| `evidence/P0-06/pcap_provenance.md` | `evidence/P0-06/ssdp_discovery.pcapng`, `test.pcapng` | Capture contains no TV responses; stray file provenance; empty directories |
| `evidence/P0-18/spike_capability_assessment.md` | `evidence/P0-18/emulator_screenshot.png`, `spikes/webview_*` | What the spike does and does not demonstrate |
| `results/dlna-matrix.NOTES.md` | `results/dlna-matrix.csv` | D06/D12 handling, `NOT_OBSERVED` semantics |

## Additive captures — new data gathered during remediation

| File | What it is |
| :--- | :--- |
| `evidence/P0-05/registry_recapture_2026-11-16.json` | **Processed capture, not raw API responses**: selected and renamed fields (publisher ID, score tags, crate licence / rust-version, plus version, date and SDK bounds) extracted from pub.dev and crates.io responses on 2026-11-16 21:42 IST. **The raw responses and the extraction script were not saved**, so it cannot be reproduced or independently verified from the workspace. Agrees with the original captures wherever they overlap. |
| `evidence/P0-03/oui_lookup_2026-11-16.txt` | **Added in Rev 2.1 (22:34 IST)**: verbatim output of a local Wireshark manufacturer-database lookup for the five non-synthetic MAC prefixes in the P0-03 reconciliation table. Local read only; no network activity. |
| `media/checksums.corrected.sha256`, `evidence/P0-04/checksums.corrected.sha256` | 17-entry checksum inventory with correct relative paths, HLS segments and XMLTV fixtures; all verify OK |

---

## Per-task evidence

| Task | Directory | Contents | Status |
| :---: | :--- | :--- | :--- |
| P0-01 | `evidence/P0-01/` | **empty** — no raw output was ever saved; the baseline exists only as prose in `decisions/P0-01.md` *(corrected in Rev 2.1: previously listed as "Environment baseline — ORIGINAL")* | — |
| P0-02 | `evidence/P0-02/` | Toolchain pin, Flutter build log | ORIGINAL |
| P0-03 | `evidence/P0-03/` | Interface/route, VPN, Android state, ping (orig + superseding), isolation tests, Wireshark (orig + superseding), profile setup, firewall (+ **ERRATUM**), corrections.md, user confirmation, **oui_lookup_2026-11-16.txt** (additive, Rev 2.1) | Mixed — see above |
| P0-04 | `evidence/P0-04/` | inventory.json, checksums (orig + **corrected**), 10 ffprobe JSONs, range test results, LAN host log | ORIGINAL + additive |
| P0-05 | `evidence/P0-05/` | dependency_verification.json, pub_detailed.json, **registry_recapture_2026-11-16.json** | ORIGINAL + additive (**processed** recapture) |
| P0-06 | `evidence/P0-06/` | ssdp_harness.log, ssdp_discovery.pcapng (**no TV responses**), test.pcapng (**0 packets**), **pcap_provenance.md** | ORIGINAL + erratum |
| P0-07 | `evidence/P0-07/` + `fixtures/lg-43nano79tnd/` | description_summary.json, device description, SCPDs | ORIGINAL |
| P0-08 | `evidence/P0-08/` | protocol-info.txt, sink_mapping_analysis.json | ORIGINAL |
| P0-09 | `evidence/P0-09/` | play_acceptance.log, tv_http_requests.log; SOAP fixtures under `fixtures/lg-43nano79tnd/soap/` | ORIGINAL |
| P0-10 | `evidence/P0-10/` | format_matrix.log, format_matrix_results.json | ORIGINAL |
| P0-11 | `evidence/P0-11/` | p11_execution.log, p11_summary.json (10 GENA NOTIFY bodies) | ORIGINAL |
| P0-12 | `evidence/P0-12/` | curl_range_matrix.log, range_matrix_results.json | ORIGINAL |
| P0-13 | `evidence/P0-13/` | p13_execution.log, p13_results.json | ORIGINAL |
| P0-14 | `evidence/P0-14/` | b2_pc_benchmark.log, b2_pc_metrics.json, **ERRATUM.md** | ORIGINAL + erratum |
| P0-15 | `evidence/P0-15/` | **empty** — BLOCKED (BLK-01) | — |
| P0-16 | `evidence/P0-16/` | **empty** — BLOCKED (BLK-01) | — |
| P0-17 | `evidence/P0-17/` | **empty** — BLOCKED (BLK-02) | — |
| P0-18 | `evidence/P0-18/` | emulator_screenshot.png, **spike_capability_assessment.md** | ORIGINAL + erratum |
| P0-19 | `evidence/P0-19/` | **empty** — no experiment was run (disk floor + BLK-01) | — |
| P0-20 | `evidence/P0-20/` | b3_xmltv_benchmark.log, b3_xmltv_results.json (**synthetic fixture**) | ORIGINAL |
| P0-21 | `evidence/P0-21/` | **empty** — search output was never captured to a file | — |
| P0-22 | `evidence/P0-22/` | apple_multicast_entitlement_request.md (**draft, not submitted**) | **REVISED during remediation** (created 20:48, edited 22:10 IST to add the DRAFT–NOT-SUBMITTED banner); it is an authored draft, not raw evidence *(corrected in Rev 2.1: previously labelled ORIGINAL)* |
| P0-23 | `evidence/P0-23/` | **empty** — BLOCKED (BLK-05) | — |
| network | `evidence/network/` | **empty** — artefacts went to `evidence/P0-03/` and `evidence/network.md` | — |

**Eight** evidence directories are empty: `P0-01`, `P0-15`, `P0-16`, `P0-17`, `P0-19`, `P0-21`, `P0-23` and
`network`. *(Corrected in Rev 2.1: earlier documents said seven and omitted `P0-01`.)* They are preserved
deliberately: an empty task directory is the honest statement that nothing was saved. See
`evidence/P0-06/pcap_provenance.md` §3.

---

## Evidence that does NOT exist (so it is never cited)

- Any **6.1.5 build log** or failed-build artefact.
- Any **`dumpsys meminfo`** output, or any per-tab memory figure.
- Any **release APK** for any spike, or any **APK size measurement**.
- Any **`media_kit` native-library licence** inspection.
- Any **photograph, video or human note of the LG TV panel** (OBS-01).
- Any **full-subnet ARP scan** output.
- Any **real XMLTV guide file**.
- Any **packet capture containing inbound SSDP responses from the TV** — and any record of the **source port**
  of those responses, or any tested explanation of why the capture lacks them.
- Any **relay request log** for P0-13 (method / `Range` / status of the TV's requests to port 8095).
- Any saved check of the P0-11 HTTPS URL (TLS version, certificate, HTTP status).
- Any **host-side network output** (Windows adapter list, link medium, SSID, band).
- Any saved output of the P0-21 search, or saved owner answers to the P0-01 inventory questions.
- The batch **"Restrictions"** document cited by many records; any **version-control history** or harness
  commit hash; any approval artefact for the Kali execution environment.
- The raw registry responses and the extraction script behind the P0-05 recapture.
- `evidence/P0-08/protocol_info.json` (the path cited by the old Q02 row — the real file is
  `protocol-info.txt`).

---

## File counts and timestamps (corrected in Rev 2.1)

**Audit-remediation pass** — files written between 21:43 and 22:14 IST on 2026-11-16 (the report's stated
window "21:30–22:12" is slightly too narrow; `decisions/P0-22.md` was last written at 22:14, after
`REMEDIATION_REPORT.md` at 22:13):

| | Count | Note |
| :--- | :-: | :--- |
| Files **added** | **11** | `REMEDIATION_REPORT.md` said 9 in one place and 10 in another. Its table has 10 rows; one row covers two files (`media/checksums.corrected.sha256` and the copy in `evidence/P0-04/`). |
| Files **revised** | **33** | 24 decision records + 9 others. The report's heading said "(8)" for a table of 9 rows, and its summary said 32. |

Documents from that pass that carry "Last Updated … 21:47 IST" were in fact written between 21:48 and
22:14. 21:47 was a nominal label. Each such document touched in Rev 2.1 now states its real write time.

**Rev 2.1 pass** (22:34–22:50 IST, after the second independent audit): see `FINAL_CORRECTION_REPORT.md` §1
for the file-by-file list. Two files were added (`FINAL_CORRECTION_REPORT.md`,
`evidence/P0-03/oui_lookup_2026-11-16.txt`). No raw log, capture, fixture, media file or harness source was
modified.

**Harness and spike sources**: twelve files under `harness/` and `spikes/webview_620b3/lib/` have
modification times of 21:05 or 21:14 — after the experiments they produced and before the remediation pass.
They are labelled "Original" in several records. Only `spikes/webview_620b3/lib/main.dart` has been checked
(byte-identical to the source embedded in the 21:00 debug APK). The others cannot be verified because the
workspace is not under version control (DOC-01).
