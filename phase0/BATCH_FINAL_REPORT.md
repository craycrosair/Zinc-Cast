# Zinc Cast — Phase 0 Batch Execution Final Report

**Project**: Zinc Cast
**Phase**: Phase 0 (Technical Spikes, Benchmarks & Architectural Decisions)
**Execution Environment**: Kali GNU/Linux Rolling 2026.2 (VirtualBox VM, AMD64)
**Target Hardware**: LG 43NANO79TND Smart TV (`192.168.1.45:1073`; webOS **5.6.2-21** and firmware **04.64.00** are **historical values recorded in P0-01 and never freshly verified — recheck required**, OBS-03)
**Host Environment**: `192.168.1.42` (MAC `08:00:27:5a:87:bc`, virtual `eth0`; physical link medium of the Windows host **not evidenced**)
**Android Emulator**: LDPlayer `192.168.1.36:5555`, **Android 14 / API 34** (UI checks only, Restriction 5)
**Pinned Toolchain**: Flutter 3.50.0 (Dart 3.14.0, commit `ab2912035e`)
**Report date**: 2026-11-16, written 22:34–22:50 IST — **Revision 2.1 (documentation corrections after the second independent audit, which returned REJECT)**. Revision 2.0 (audit remediation) was written 21:47–22:05 IST.
**Execution-environment deviation**: the Execution Plan assumes a Windows 11 development machine; Phase 0 ran in a Kali VM on a Windows host. The owner states this was approved; no approval artefact exists in the workspace (`decisions/P0-01.md`, `decisions/P0-02.md`).

> [!CAUTION]
> **Revision 2.0 supersedes Revision 1.0.** Revision 1.0 declared Phase 0 "COMPLETE", claimed
> **13.38 Mbps sustained throughput (5.87x above threshold)** from P0-14, and recorded P0-24 as
> "PASS (Option A Confirmed)". The throughput figure was an **active-transfer** mean over 13 non-zero
> sampling windows, not sustained throughput. The corrected window average is **≈1.013 Mbps**, which is
> **below** the 2.28 Mbps threshold, and **P0-14's verdict is now FAIL**. All derived claims are withdrawn.
> See `decisions/P0-14.md` and `evidence/P0-14/ERRATUM.md`.

> [!IMPORTANT]
> **Phase 0 is NOT signed off and this report does not sign it off.** The second independent audit returned
> **REJECT**: reporting largely accurate, mandatory criteria unmet (LG acceptance P0-09, B2 method P0-14,
> Trigger 2 unmeasured, spikes P0-18/19/20 incomplete). See `FINAL_CORRECTION_REPORT.md` for the Revision 2.1
> changes and the sign-off conditions. See
> `REMEDIATION_REPORT.md` for the file-by-file change report.

---

## 1. Executive Summary

Tasks P0-01 through P0-24 were executed. The honest outcome is **mixed**:

- **Evidenced at SOAP/HTTP level**: device description and SCPD fetch, sink protocol info, the format matrix's
  protocol cells, the Dart range server's HTTP/Range correctness, the GENA eventing path, and the relay's
  HEAD requirement. SSDP discovery is evidenced at application level only (the packet capture holds no TV
  responses, for a reason that is not established).
- **Weaker than Revision 2.0 said** *(corrected in Revision 2.1)*: relay **seeking** is not demonstrated
  (HTTP 200 plus natural position advancement proves nothing — P0-13 is PARTIAL); the HTTPS rejection (V6)
  is a single uncontrolled sample whose cause is unresolved; the format matrix (P0-10) is PARTIAL because
  its required on-screen column is empty.
- **Not solid**: the one benchmark that was supposed to validate the throughput measurement method
  **failed**; the player spike ran **no builds at all**; the WebView spike tested **one** of two versions and, of 8
  required capability checks, demonstrated **2**, partially demonstrated **2** and left **4** untested; the EPG benchmark used a **synthetic** fixture and a **line counter**
  rather than a parser; dependency metadata was published as verified when three of six required fields had
  never been queried.
- **Entirely unobserved**: **no human has ever looked at the TV panel.** Every "playback" result in this
  workspace is a SOAP state variable. OBS-01 is open across the whole evidence base.

### Architecture position (Blueprint §5 rule)

| Trigger | State | Basis |
| :---: | :--- | :--- |
| **1** — existing in-house Rust DLNA engine | **DID NOT FIRE** | No in-house reusable Rust DLNA engine identified (`decisions/P0-21.md`) |
| **2** — physical Android handset B2 fails | **UNMEASURED** | No physical handset (BLK-01). An emulator is not a substitute. Neither passed nor failed. |
| **3** — HLS→TS remuxing in product scope | **Has not fired** | Not approved as a product feature; a product-roadmap decision, not a Phase 0 measurement |

> **Option A (pure Dart DLNA engine and Dart range relay) remains the blueprint's default because neither
> Trigger 1 nor Trigger 2 has produced evidence requiring a change. This is NOT proof that the Dart relay is
> sufficient on physical Android hardware. Relay throughput remains an open risk.**

Option A is **provisional** under the original trigger rule. **No Rust architecture decision is finalised**;
Option B is held in reserve exactly as §5 provides. **No throughput figure from this workspace supports the
architecture choice, and none is cited in support of it.**

---

## 2. P0-03 Correction Gate — status

P0-03's audit conditions were addressed in writing by the implementer. **The gate is CONDITIONAL, not
cleared**: the party that produced the corrections cannot clear its own gate, and no independent reviewer has
accepted them. Tasks P0-04 onward proceeded under a self-declared clearance; that sequencing is recorded as a
deviation in `decisions/P0-03.md` §10.

Corrections made (see `evidence/P0-03/corrections.md`): unsupported TV Wi-Fi fields removed; the emulator MAC
DHCP-reservation recommendation revoked; client-isolation downgraded to BLOCKED/UNVERIFIED; multicast
readiness marked UNVERIFIED with VirtualBox bridged caveats; a **seven-row** MAC reconciliation table
established (three rows corrected again in Revision 2.1 to separate confirmed facts from inference); ping re-measured (0% loss, avg 12.541 ms, mdev 25.334) with the historical run correctly quoted
(avg 26.856 ms, **mdev 4.472**); OUI attribution corrected; credential-rotation notice raised as ACC-01.

**Firewall — corrected in Revision 2.0**: Revision 1.0 said the invalid proposed nftables rule had been
*"removed"*. **It was not, and must not be** — raw evidence is preserved intact. The invalid commands remain
in `evidence/P0-03/firewall_inspection.txt` §6 and are withdrawn by
**`evidence/P0-03/firewall_inspection.ERRATUM.md`**, which records that three of them target a non-existent
`INPUT` chain in `table ip filter`, that one uses an overlapping port set, and that **none may be executed**.
No firewall rule was changed on the host.

**Still not evidenced (Revision 2.1)**: the physical link medium (Wi-Fi or Ethernet), SSID and band of the
Windows host and of the TV. Earlier text asserting a host Wi-Fi NIC and a "wired, 1000 Mbps" Kali link is
withdrawn; the plan says B2 results are meaningless without this information.

---

## 3. Task Execution & Status Matrix (corrected verdicts)

| Task | Description | Status | Verdict | Authoritative Evidence |
| :---: | :--- | :---: | :---: | :--- |
| **P0-01** | Environment Baseline | COMPLETE | **PASS WITH DEVIATIONS** (inventory is prose only — `evidence/P0-01/` is empty; run on Kali, not the plan's Windows 11) | `decisions/P0-01.md` (`evidence/P0-01/` is empty) |
| **P0-02** | Pin the Toolchain | COMPLETE | PASS (pins validated on Kali/Linux only; debug build; environment deviation recorded) | `decisions/P0-02.md`, `evidence/P0-02/` |
| **P0-03** | Network & Capture Setup | Corrected | **CONDITIONAL** | `decisions/P0-03.md`, `evidence/P0-03/` |
| **P0-04** | Test Media & LAN Host | COMPLETE | **PASS** (limitations recorded) | `decisions/P0-04.md`, `media/checksums.corrected.sha256` |
| **P0-05** | Dependency Verification | Corrected | **PARTIAL** | `decisions/P0-05.md`, `evidence/P0-05/` |
| **P0-06** | SSDP Discovery Benchmark | COMPLETE | **PASS WITH DEVIATIONS** (application-level only; pcap holds no TV responses, **cause unexplained**; standby-wake searches not run) | `decisions/P0-06.md`, `evidence/P0-06/` |
| **P0-07** | Description & SCPD Fetch | COMPLETE | PASS | `decisions/P0-07.md`, `fixtures/lg-43nano79tnd/` |
| **P0-08** | Sink Protocol Info (D3) | COMPLETE | PASS | `decisions/P0-08.md`, `evidence/P0-08/` |
| **P0-09** | SetAVTransportURI & Play | Corrected | **PARTIAL** | `decisions/P0-09.md`, `evidence/P0-09/` |
| **P0-10** | Format Matrix (D7–D11) | INCOMPLETE | **PARTIAL** (8/8 protocol rows evidenced; required on-screen column 0/8 — OBS-01) | `decisions/P0-10.md`, `results/dlna-matrix.csv` |
| **P0-11** | HTTPS & GENA Stretch | COMPLETE | PASS on "result recorded" only (D20: one HTTPS URL returned UPnP 716, **cause unresolved**, V6 open; V8 GENA operational) | `decisions/P0-11.md`, `evidence/P0-11/` |
| **P0-12** | Dart Range Server Prototype | COMPLETE | PASS | `decisions/P0-12.md`, `evidence/P0-12/` |
| **P0-13** | Relay Media to LG TV | INCOMPLETE | **PARTIAL** (HEAD requirement evidenced; **seek not demonstrated**; ~3 s not 60 s; no relay request log) | `decisions/P0-13.md`, `evidence/P0-13/` |
| **P0-14** | PC Relay Benchmark B2 | Corrected | **FAIL** | `decisions/P0-14.md`, `evidence/P0-14/ERRATUM.md` |
| **P0-15** | Android Relay Benchmark B2 | BLOCKED | **BLOCKED** (BLK-01) | `decisions/P0-15.md` |
| **P0-16** | Android SSDP & MulticastLock | BLOCKED | **BLOCKED** (BLK-01) | `decisions/P0-16.md` |
| **P0-17** | Android 17 Permission | BLOCKED | **BLOCKED** (BLK-02) | `decisions/P0-17.md` |
| **P0-18** | WebView Plugin Spike | Corrected | **PARTIAL** (6.2.0-beta.3 debug build only; 6.1.5 never built; of 8 capability checks: 2 demonstrated, 2 partial, 4 not tested) | `decisions/P0-18.md`, `evidence/P0-18/` |
| **P0-19** | Player Spike | HALTED | **PARTIAL — nothing performed** (zero of three release APKs built; no playback; no licence inspection; no player selected) | `decisions/P0-19.md` |
| **P0-20** | XMLTV Benchmark B3 | Corrected | **PARTIAL** | `decisions/P0-20.md`, `evidence/P0-20/` |
| **P0-21** | Rust Engine Audit | COMPLETE | **NOT APPLICABLE** (Trigger 1 did not fire; workspace-only search, output not saved) | `decisions/P0-21.md` |
| **P0-22** | Apple Multicast Entitlement | BLOCKED | **BLOCKED** (BLK-03) | `decisions/P0-22.md`, `evidence/P0-22/` |
| **P0-23** | Android TV Renderer Check | BLOCKED | **BLOCKED / SKIPPED** (BLK-05) | `decisions/P0-23.md` |
| **P0-24** | Consolidated Sign-Off | Corrected | **NOT SIGNED OFF** | `decisions/P0-24.md` |

---

## 4. Key Technical Findings

Findings 1, 2 and 6 rest on captured SOAP/HTTP evidence. Findings 3, 4 and 5 are narrowed in Revision 2.1.
Findings 7–8 were corrected in Revision 2.0 (7 re-counted in 2.1).

1. **Strict DIDL-Lite metadata requirement (Q01)** — `SetAVTransportURI` with empty metadata fails with
   HTTP 500 / UPnP 714 (`Illegal MIME-type`). Always synthesise full XML-escaped DIDL-Lite with a valid
   `<res protocolInfo="...">`.
2. **HLS plays although unadvertised (Q02)** — HLS is absent from the TV's 71 `GetProtocolInfo` Sink
   entries, yet both media and master playlists are accepted and report `PLAYING`. Don't restrict cast
   offers to advertised sink strings. *(SOAP-level only; single-segment synthetic playlists.)*
3. **One public HTTPS URL failed; cause unresolved (V6, Q03) — PROVISIONAL** — `SetAVTransportURI` with a single
   third-party `https://` URL returned HTTP 500 / UPnP 716. There was no control: the plain-HTTP public-URL
   case (D06) was never run and the URL's certificate/availability was not checked on record, so "the TV
   rejects HTTPS" is not established. Terminating TLS in the relay is a reasonable design default, not a
   proven requirement. *(Corrected in Revision 2.1.)*
4. **Relay minimal working configuration (V7, Q04)** — the TV sends an HTTP `HEAD` probe during
   `SetAVTransportURI`; returning 405 aborts casting with UPnP 716. Proprietary DLNA headers were not
   needed for `SetAVTransportURI`/`Play` to be accepted. **Seeking through the relay is NOT demonstrated**: the
   two `Seek` calls returned HTTP 200, but the positions read afterwards are what natural playback alone would
   give, and no relay request log was saved. *(~3 s of playback per configuration, not 60 s. P0-13 is PARTIAL.)*
5. **Seek is unreliable and the cause is NOT established (Q05)** — some `Seek` calls return HTTP 500 and
   latch the renderer into `LG_TRANSITIONING` indefinitely. **Proximity to EOF is not established as the explanation**:
   the two closest-to-EOF seeks on record (2 s from EOF) both **returned HTTP 200** (their effect on position is
   unproven), while a seek 10 s from EOF returned HTTP 500.
   See `results/quirks.md`.
6. **GENA eventing works (V8)** — SUBSCRIBE, 10 NOTIFY events across state transitions, renewal and
   UNSUBSCRIBE all succeeded on webOS.
7. **WebView (V11) — corrected** — `flutter_inappwebview 6.2.0-beta.3` **debug**-builds on the pinned
   toolchain with no overrides. On an **Android 14 / API 34** emulator, of the plan's 8 capability checks it
   demonstrates **2** (3 platform-view tabs; `shouldInterceptRequest`), partially demonstrates **2** (an inline
   `<video>` from a bare `.mp4` URL, no fullscreen; an incognito setting without isolation), and leaves **4**
   untested. **6.1.5 was never built**; the claim that it
   fails under AGP/R8 rests on a pub-cache source difference, not a build, and neither arm was built in
   **release** configuration where R8 actually runs. File upload, download, document-start
   injection and the 5-tab memory run are **untested**; fullscreen and incognito isolation likewise.
8. **EPG ingestion (B3) — corrected** — a **synthetic** 52 MB fixture was processed in 418 ms with peak RSS
   10.62 MB. The implementation is a **line counter** (`LineSplitter` + `startsWith('<channel ')`), not an
   XML parser; it does not use `package:xml` and does **not** run in an isolate. This shows streaming **I/O**
   is memory-bounded; it does not establish parser correctness or performance on real guide files.

---

## 5. Blockers & Deferred Human Verification (all OPEN)

| ID | Category | Description | Impacted | Resolution path |
| :---: | :--- | :--- | :---: | :--- |
| **BLK-01** | Hardware | No physical Android handset on local Wi-Fi | P0-15, P0-16, P0-18 (re-test), P0-19, P0-03 crit. 4 | Provision a physical handset; run B2, MulticastLock and player playback. **Blueprint §5 Trigger 2 stays UNMEASURED until then.** |
| **BLK-02** | Platform | No Android 17 (API 37) device or preview image | P0-17 | Re-evaluate when Google publishes official Android 17 system images. |
| **BLK-03** | Account | No Apple Developer Program membership, no Mac/iPhone | P0-22, iOS halves of V11/V13, iOS discovery | Owner submits the drafted justification (`evidence/P0-22/apple_multicast_entitlement_request.md`). |
| **BLK-04** | Hardware | **No Samsung Tizen TV on the network** | V5 Samsung half, P0-09, Phase 0 acceptance | **Samsung Tizen DLNA acceptance is OPEN.** Phase 0 acceptance covers LG webOS only. *(Present in `BATCH_BLOCKERS.md` but missing from Revision 1.0 of this report — added in Revision 2.0.)* |
| **BLK-05** | Hardware | No Android TV / Google TV / Apple TV on the subnet | P0-23 | UPnP/DLNA for LG/Samsung remains the Phase 1 primary; Google Cast / AirPlay scoped later. |
| **BLK-06** | Hardware | No router administrative access | P0-03 | DHCP reservation and AP-isolation checks remain unverified. |
| **OBS-01** | Observation | **No human has observed the TV panel at any point in Phase 0** | P0-09, P0-10, P0-11, P0-13, P0-14, every matrix row | A human must confirm on-screen picture and audio sync. **P0-09's acceptance criterion cannot close without this.** |
| **OBS-02** | Observation | Standby-wake SSDP/DIAL behaviour | P0-06 | A human must power the TV down by remote and re-test discovery. |
| **OBS-03** | Observation | **TV firmware / webOS versions are historical and unverified** | All TV-facing tasks, quirks, matrix | Re-check firmware and webOS before relying on any version-bound finding. |
| **ACC-01** | Security | Host account password rotation | P0-03 finding S8 | Owner action. Outstanding. |
| **ENV-01** | Environment | **Free disk 7.7 GiB, below the 10.0 GiB floor** | P0-14, P0-18, P0-19, P0-20, P0-04 | Owner restores headroom. No automatic deletion of caches, installers, user files or evidence. |
| **SEC-01** | Security | Relay prototype uses **hardcoded test tokens** | P0-12, P0-13, P0-14 | Phase 1 must use cryptographically secure random tokens with bounded lifetime and revocation. |
| **DOC-01** | Provenance | The batch "Restrictions" document cited throughout (emulator rule, 10 GiB disk floor, etc.) is **not in the workspace**; there is **no version control**, so no harness commit hash exists for any experiment | All tasks | Owner adds the governing instructions to `reference/` and puts the workspace under version control before any re-run. *(Added in Revision 2.1.)* |
| **ENV-02** | Environment | Executed on a **Kali VM**, not the plan's Windows 11 machine | All tasks | Deviation recorded in `decisions/P0-01.md` / `P0-02.md`. Owner states it was approved; no approval artefact is in the workspace. *(Added in Revision 2.1.)* |
| **NET-01** | Network | Link medium, SSID and band of the Windows host and the TV are **not evidenced** | P0-03, P0-14, P0-15 | Owner reads them from the host adapter and the TV's network settings. *(Added in Revision 2.1.)* |

---

## 6. Restrictions Compliance

1. **Phase 0 scope only** — all code is disposable CLI spikes, benchmarks and fixtures in `harness/`,
   `spikes/` and `media/`. No production application code was started.
2. **Environment** — all operations ran inside Kali Linux (AMD64).
3. **Emulator** — the LDPlayer emulator (Android 14 / API 34) was used **only** for P0-18 UI checks, and
   every result from it is labelled as emulator output. It was never substituted for SSDP, TV discovery or
   throughput acceptance.
4. **Evidence integrity** — no packet capture, benchmark figure or TV response was fabricated. **Revision
   1.0's defect was misinterpretation and over-claiming, not fabrication of raw data**; all raw logs are
   preserved unmodified and the corrections are recorded as errata beside them.
5. **Disk safety (Restriction 14)** — P0-19's release builds were halted at **7.7 GiB** free, below the
   10.0 GiB floor. **Free space is still 7.7 GiB.** No builds, benchmarks, media generation or large
   downloads were run during remediation. **No files were deleted to free space.**
6. **Security hygiene** — no password was piped to `sudo`, printed, scripted or stored. No credential appears
   anywhere in this workspace.
7. **No mutations** — no firewall rule, network setting, permission or installed package was changed; no
   background service was started and no process was left running.

---

## 7. For the independent reviewer

Start here:
0. `FINAL_CORRECTION_REPORT.md` — Revision 2.1 changes after the second audit, remaining tests, blockers and
   sign-off conditions. **Read this first.**
1. `REMEDIATION_REPORT.md` — file-by-file change report, validation results, and everything still requiring
   hardware or further testing.
2. `evidence/CORRECTION_LOG.md` — every corrected claim, what the evidence actually says, and where it is
   superseded.
3. `evidence/INDEX.md` — evidence index, including which files are **originals**, which are **superseding
   records**, and where the errata live.
4. `decisions/P0-01.md` … `P0-24.md` — each now carries original acceptance criteria, actual result, verdict,
   evidence paths, deviations and unresolved limitations.
5. `BATCH_STATUS.md`, `BATCH_BLOCKERS.md` — corrected status and the full blocker catalogue.
6. `results/dlna-matrix.csv` + `results/dlna-matrix.NOTES.md`, `results/quirks.md`.
7. `fixtures/lg-43nano79tnd/` — verbatim UPnP XML, SCPDs, protocol-info tokens, SOAP envelopes.
8. `evidence/` — raw command output, pcapng traces, curl Range matrix, JSON telemetry.

Preserved originals that must not be treated as current: `decisions/P0-03.original.md`,
`evidence/network.original.md`, `evidence/P0-03/tv_reachability_ping.original.txt`,
`evidence/P0-03/wireshark_inspection_and_permissions.original.txt`, `media/checksums.sha256`,
and every file under `evidence/` that an erratum points at.
