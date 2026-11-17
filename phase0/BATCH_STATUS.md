# Zinc Cast Phase 0 — Batch Execution Status

**Last Updated**: 2026-11-16, written 22:34–22:50 IST (Revision 2.1 — documentation corrections after the second independent audit, which returned **REJECT**; Revision 2.0 = audit remediation, written 21:47–22:11 IST)
**Environment**: Kali GNU/Linux Rolling 2026.2 (VirtualBox VM, AMD64)
**Disk Floor Threshold**: 10.0 GiB — **CURRENTLY BREACHED. Actual available: 7.7 GiB** (`df -h /` → `/dev/sda1  79G  67G  7.7G  90% /`, measured 2026-11-16 21:47 IST)

> [!CAUTION]
> Revision 1.0 of this file stated *"Current Available: ~11 GiB"* and a Last-Updated time of 20:15 IST that
> did not match the file's own modification time. The real figure has been **7.7 GiB since the P0-18 build**,
> which is exactly why P0-19 was halted. No builds, benchmarks, media generation or large downloads may be
> started while free space is below 10.0 GiB, and none were started during remediation.

> [!IMPORTANT]
> **Phase 0 is NOT signed off.** The second independent audit (2026-11-16) returned **REJECT**: the reporting
> was found largely accurate, but mandatory Phase 0 criteria are unmet. Verdicts below carry no independent
> approval. P0-03's gate is **CONDITIONAL**. Sign-off conditions are listed in `FINAL_CORRECTION_REPORT.md` §5.

---

## 1. Task Execution Matrix

| Task ID | Task Name | Dependencies | Execution Status | Verdict | Decision Record | Evidence Path |
| :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| **P0-01** | Environment Baseline | None | COMPLETE | **PASS WITH DEVIATIONS** (inventory is prose only — `evidence/P0-01/` is empty; run on Kali, not the plan's Windows 11) | `decisions/P0-01.md` | `evidence/P0-01/` (**empty**) |
| **P0-02** | Pin the Toolchain | P0-01 | COMPLETE | PASS (pins validated on Kali/Linux only; debug build; environment deviation recorded) | `decisions/P0-02.md` | `evidence/P0-02/` |
| **P0-03** | Network & Capture Setup | P0-01 | Corrected | **CONDITIONAL** (not independently cleared) | `decisions/P0-03.md` | `evidence/P0-03/` |
| **P0-04** | Test Media & LAN Host | P0-03 (gate CONDITIONAL) | COMPLETE | **PASS** (media-set limitations recorded; M8 unsuitable for B2) | `decisions/P0-04.md` | `evidence/P0-04/` |
| **P0-05** | Dependency Verification | P0-02 | Corrected | **PARTIAL** | `decisions/P0-05.md` | `evidence/P0-05/` |
| **P0-06** | SSDP Discovery | P0-02, P0-03 | COMPLETE | **PASS WITH DEVIATIONS** (application-level only; pcap holds no TV responses, **cause unexplained**; standby-wake searches not run) | `decisions/P0-06.md` | `evidence/P0-06/` |
| **P0-07** | Description & SCPD Fetch | P0-06 | COMPLETE | PASS | `decisions/P0-07.md` | `fixtures/lg-43nano79tnd/` |
| **P0-08** | GetProtocolInfo (Sink List) | P0-07 | COMPLETE | PASS | `decisions/P0-08.md` | `evidence/P0-08/` |
| **P0-09** | SetAVTransportURI & Play | P0-04, P0-08 | Corrected | **PARTIAL** (60 s requirement unmet; no on-screen confirmation) | `decisions/P0-09.md` | `evidence/P0-09/` |
| **P0-10** | Format Matrix | P0-09 | INCOMPLETE | **PARTIAL** (8/8 protocol rows evidenced; required on-screen column 0/8 — OBS-01) | `decisions/P0-10.md` | `results/dlna-matrix.csv` |
| **P0-11** | HTTPS & GENA Stretch | P0-09 | COMPLETE | PASS on "result recorded" only (D20: one HTTPS URL returned UPnP 716, **cause unresolved**, V6 open; V8 GENA operational) | `decisions/P0-11.md` | `evidence/P0-11/` |
| **P0-12** | Dart Range Server | P0-02 | COMPLETE | PASS | `decisions/P0-12.md` | `evidence/P0-12/` |
| **P0-13** | Relay Media to LG TV | P0-09, P0-12 | INCOMPLETE | **PARTIAL** (HEAD requirement evidenced; **seek not demonstrated**; ~3 s not 60 s; no relay request log) | `decisions/P0-13.md` | `evidence/P0-13/` |
| **P0-14** | PC Relay Benchmark B2 | P0-13 | Corrected | **FAIL** (180 s not 30 min; ≈1.013 Mbps < 2.28 Mbps; renderer stalled ~90 s) | `decisions/P0-14.md` | `evidence/P0-14/` + `ERRATUM.md` |
| **P0-15** | Android Relay Benchmark B2 | P0-14 | BLOCKED | **BLOCKED** (BLK-01) — Blueprint §5 Trigger 2 **UNMEASURED** | `decisions/P0-15.md` | `evidence/P0-15/` (empty) |
| **P0-16** | Android SSDP & MulticastLock | P0-06 | BLOCKED | **BLOCKED** (BLK-01) | `decisions/P0-16.md` | `evidence/P0-16/` (empty) |
| **P0-17** | Android 17 Permission | P0-16 | BLOCKED | **BLOCKED** (BLK-02) | `decisions/P0-17.md` | `evidence/P0-17/` (empty) |
| **P0-18** | WebView Plugin Spike | P0-02, P0-05 | Corrected | **PARTIAL** (6.2.0-beta.3 debug build only; 6.1.5 never built; of 8 capability checks: 2 demonstrated, 2 partial, 4 not tested) | `decisions/P0-18.md` | `evidence/P0-18/`, `spikes/webview_620b3/` |
| **P0-19** | Player Spike | P0-04, P0-05 | HALTED | **PARTIAL — nothing performed** (zero of three release APKs built; no playback; no licence inspection; no player selected) | `decisions/P0-19.md` | `evidence/P0-19/` (empty) |
| **P0-20** | XMLTV Benchmark B3 | P0-02 | Corrected | **PARTIAL** (synthetic fixture; line counter, not an XML parser; no isolate) | `decisions/P0-20.md` | `evidence/P0-20/` |
| **P0-21** | Rust Engine Audit | P0-01, P0-09 | COMPLETE | **NOT APPLICABLE** (Trigger 1 did not fire; workspace-only search, output not saved) | `decisions/P0-21.md` | `evidence/P0-21/` (empty) |
| **P0-22** | Apple Multicast Entitlement | P0-01 | BLOCKED | **BLOCKED** (BLK-03, draft text saved, not submitted) | `decisions/P0-22.md` | `evidence/P0-22/` |
| **P0-23** | Android TV Renderer Check | P0-06 | BLOCKED | **BLOCKED / SKIPPED** (BLK-05) | `decisions/P0-23.md` | `evidence/P0-23/` (empty) |
| **P0-24** | Consolidated Decision Record | All preceding | Corrected | **NOT SIGNED OFF** (Option A provisional under the trigger rule) | `decisions/P0-24.md` | `BATCH_FINAL_REPORT.md` |

### Verdict tally
- **PASS**: 6 (P0-02, P0-04, P0-07, P0-08, P0-11, P0-12)
- **PASS WITH DEVIATIONS**: 2 (P0-01, P0-06)
- **PARTIAL**: 7 (P0-05, P0-09, P0-10, P0-13, P0-18, P0-19, P0-20)
- **FAIL**: 1 (P0-14)
- **CONDITIONAL**: 1 (P0-03)
- **BLOCKED**: 5 (P0-15, P0-16, P0-17, P0-22, P0-23)
- **NOT APPLICABLE**: 1 (P0-21)
- **NOT SIGNED OFF**: 1 (P0-24)

*(Revision 2.1: P0-10 and P0-13 moved from "PASS with deviation" to PARTIAL; P0-01 and P0-06 moved from PASS
to PASS WITH DEVIATIONS. No verdict was raised.)*

> The second independent audit additionally rated **P0-04 as PARTIAL** (media set unfit for the 60 s and
> 30 min criteria), **P0-09 as acceptance NOT MET** and **P0-19 as NOT PERFORMED**. Those are the auditor's
> ratings; the implementer verdicts above are unchanged for those three tasks in this pass and the difference
> is recorded here so it is not lost.

---

## 2. Architecture position

**Option A remains the blueprint's default because neither Trigger 1 nor Trigger 2 has produced evidence
requiring a change. This is not proof that the Dart relay is sufficient on physical Android hardware. Relay
throughput remains an open risk.** Trigger 2 is **UNMEASURED**, not passed. See `decisions/P0-24.md` §1.

---

## 3. Open blockers (all OPEN — full detail in `BATCH_BLOCKERS.md`)

| ID | Summary | Blocks |
| :---: | :--- | :--- |
| **BLK-01** | No physical Android handset | P0-15, P0-16, P0-19, P0-18 re-test, P0-03 crit. 4 — **Trigger 2 UNMEASURED** |
| **BLK-02** | No Android 17 / API 37 device or image | P0-17 |
| **BLK-03** | No Apple Developer membership, no Mac/iPhone | P0-22, all iOS work |
| **BLK-04** | **No Samsung Tizen TV** | Samsung half of V5; Phase 0 acceptance is LG-only |
| **BLK-05** | No Android TV / Google TV / Apple TV | P0-23 |
| **BLK-06** | No router admin access | P0-03 DHCP reservation, AP isolation |
| **OBS-01** | **No human has observed the TV panel at any point** | P0-09 acceptance, P0-10, P0-11, P0-13, P0-14, every matrix row |
| **OBS-02** | Standby-wake SSDP/DIAL not tested | P0-06 |
| **OBS-03** | TV firmware / webOS versions historical, unverified | All TV-facing results |
| **ACC-01** | Host password rotation (owner action) | P0-03 finding S8 |
| **ENV-01** | **Free disk 7.7 GiB, below the 10 GiB floor** | P0-14 rerun, P0-18 release builds, P0-19 builds, P0-20 real guide, P0-04 asset |
| **SEC-01** | Relay prototype uses hardcoded test tokens | Phase 1 must use CSPRNG tokens |
| **DOC-01** | Batch "Restrictions" document not in the workspace; no version control, so no harness commit hashes | Provenance of every experiment |
| **ENV-02** | Executed on a Kali VM, not the plan's Windows 11; approval stated by the owner, no artefact in the workspace | All tasks (deviation) |
| **NET-01** | Link medium / SSID / band of the Windows host and the TV not evidenced | P0-03, B2 (P0-14, P0-15) |

---

## 4. Remediation record

This workspace underwent an audit-remediation pass on 2026-11-16. See:
- `REMEDIATION_REPORT.md` — file-by-file change report and validation results
- `evidence/CORRECTION_LOG.md` — claim-level supersession log
- `evidence/INDEX.md` — evidence index with errata pointers
- `FINAL_CORRECTION_REPORT.md` — documentation corrections after the second independent audit (Revision 2.1), remaining tests, blockers and sign-off conditions
