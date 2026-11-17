# Zinc Cast Phase 0 — Hardware, Human Observation, and Account Blockers

**Last Updated**: 2026-11-16, written 22:34–22:50 IST (Revision 2.1 — corrections after the second independent audit; Revision 2.0 written 21:47–22:04 IST)  
**Document Purpose**: Formally record missing physical hardware, router privileges, account credentials, and
human observations per non-negotiable restrictions 6, 7, and 15.

> [!IMPORTANT]
> **All blockers below are OPEN.** None was resolved during remediation. BLK-04 (Samsung Tizen TV) was
> present here but missing from `BATCH_FINAL_REPORT.md` and from P0-24's open-items list; it is now listed
> consistently in all three. Every blocker here appears in `decisions/P0-24.md` §5.

---

## 1. Hardware and Infrastructure Blockers

| Item ID | Description | Impacted Tasks | Reason / Missing Dependency | Permitted Fallback / Plan Policy |
| :--- | :--- | :--- | :--- | :--- |
| **BLK-01** | **Physical Android Smartphone** | P0-15, P0-16, P0-19, P0-18 (physical re-test), P0-03 criterion 4 | No physical Android phone available on local Wi-Fi. The LDPlayer x86_64 emulator (Android 14 / API 34) cannot be used for multicast or radio throughput benchmarks (Restriction 5, Blueprint §13). | Mark P0-15 and P0-16 **BLOCKED**. P0-19 is **PARTIAL with zero builds** (also halted by the disk floor); playback **BLOCKED**. **Blueprint §5 Trigger 2 is UNMEASURED — neither passed nor failed.** Physical Wi-Fi station-to-station isolation (P0-03 criterion 4) stays UNVERIFIED. |
| **BLK-02** | **Android 17 Device (API 37)** | P0-17 | No Android 17 physical hardware or preview device available. | Mark P0-17 **BLOCKED**. Leave Android 17 local-network permission UX open. |
| **BLK-03** | **Apple Developer Program Membership & Mac/iPhone** | P0-22, V1, V2, V11/V13 iOS | No Apple Developer Account or macOS/iOS hardware. | Mark P0-22 **BLOCKED**. Prepare draft justification text only. Do not submit. |
| **BLK-04** | **Samsung Tizen TV** | V5 (Samsung half), P0-09, Phase 0 acceptance | No Samsung Tizen TV on the local network. | Phase 0 acceptance is restricted to the LG webOS TV only. **Samsung Tizen DLNA acceptance is OPEN.** Listed in `BATCH_FINAL_REPORT.md` §5 and `decisions/P0-24.md` §5.4 item 12. |
| **BLK-05** | **Android TV / Google TV / Apple TV Renderer** | P0-23 (V15) | No physical Android TV, Google TV or Apple TV device available on the LAN. (The LG webOS TV cannot be substituted.) **Note**: the absence of such a device is not independently evidenced — no full-subnet scan was performed; the P0-06 `ssdp:all` cycle simply saw no non-LG responder, and these device classes do not answer SSDP anyway. | Mark P0-23 **BLOCKED / SKIPPED**. Leave Android TV and Apple TV discovery open. |
| **BLK-06** | **Router Administrative Access** | P0-03, AP Isolation / Multicast confirmation | No router admin credentials available. | Static DHCP reservations and router-level isolation checks marked **BLOCKED**. |

---

## 2. Human Observation and Physical Verification Blockers

| Item ID | Description | Impacted Tasks | Missing Action | Handling Policy |
| :--- | :--- | :--- | :--- | :--- |
| **OBS-01** | **LG TV Screen & Audio Visual Observation** | P0-09, P0-10, P0-11, P0-13, P0-14, and every row of `results/dlna-matrix.csv` | Physical human observation of the TV panel (confirming video rendering and audio sync). **No such observation has been performed at any point in Phase 0, and none is scheduled.** | Never infer picture/sound from SOAP `PLAYING` status alone. Evidence records the value **`NOT_OBSERVED (OBS-01 open)`**, not "pending". **P0-09's Phase 0 LG acceptance criterion cannot be closed without this.** |
| **OBS-02** | **TV Standby Wake Verification** | P0-06 (D1) | Physical standby wake of the LG TV via remote control. | Active searches with the TV on were performed (10/10). The standby-wake subset is **NOT TESTED / BLOCKED**. |
| **OBS-03** | **TV firmware / webOS version re-check** | P0-01, P0-06 to P0-14, `results/quirks.md`, `results/dlna-matrix.csv` | The TV firmware `04.64.00` and webOS `5.6.2-21` are **historical values recorded in P0-01** and have never been freshly verified. No TV admin or shell access exists. | **Do not treat these versions as freshly verified.** Every quirk and acceptance result is version-bound to an unverified firmware. Re-check before any finding is relied on as version-specific. *(Added in Revision 2.0.)* |

---

## 3. Account and Credential Blockers

| Item ID | Description | Impacted Tasks | Required Action |
| :--- | :--- | :--- | :--- |
| **ACC-01** | **Host Password Rotation** | P0-03 audit finding S8 | Owner action: rotate the host account password. A plaintext password appeared in shell history during pre-Phase-0 environment work. The password is not reproduced anywhere in this workspace, and shell history is not modified by any agent. **OPEN.** |

---

## 4. Environment Blockers

| Item ID | Description | Impacted Tasks | Required Action |
| :--- | :--- | :--- | :--- |
| **ENV-01** | **Disk space below the safety floor** | P0-14 (B2 rerun), P0-18 (release builds), P0-19 (three release APKs), P0-20 (real XMLTV guide), P0-04 (long-form benchmark asset) | Free space is **7.7 GiB**; the non-negotiable floor is **10.0 GiB** (Restriction 14). No build, benchmark, media generation or large download may start until headroom is restored **by the owner** — never by automatic deletion of caches, installers, user files or evidence. Every blocked experiment additionally needs explicit owner approval. *(Added in Revision 2.0.)* |

---

## 5. Prototype Security Items (carried to Phase 1)

| Item ID | Description | Impacted Tasks | Required Action |
| :--- | :--- | :--- | :--- |
| **SEC-01** | **Hardcoded relay tokens** | P0-12, P0-13, P0-14 | The Dart range-relay prototype registers assets under hardcoded test tokens — `p13-token-c8d1` (`harness/p13_relay_acceptance.dart:83`), `m1-test-token-7a9f` (`harness/dart_range_server.dart:311`), `dart-relay-token-42ab` (`harness/test_dart_range_server.dart:26`) — and the token path segment is the relay's only access control (`harness/dart_range_server.dart:84-97`). **These are test fixtures and are NOT production-secure.** Phase 1 **must** generate per-asset tokens from a cryptographically secure source (`Random.secure()` or equivalent) with adequate entropy, a bounded lifetime and revocation at session end. *(Added in Revision 2.0.)* |

---

## 6. Provenance and Documentation Items (added in Revision 2.1)

| Item ID | Description | Impacted Tasks | Required Action |
| :--- | :--- | :--- | :--- |
| **DOC-01** | **Governing instructions and version control missing from the workspace** | All | (a) Records cite numbered "Restrictions" (emulator rule, 10 GiB disk floor, no firewall changes, …). That document is **not in `reference/`**; several sentences from it had been quoted as if they were Execution Plan text and have been removed. The emulator rule is cited as "Restriction 4" in `decisions/P0-15.md`/`P0-16.md` and "Restriction 5" elsewhere; which is right cannot be checked. (b) The workspace is **not under version control**, so the plan's per-experiment "harness commit hash" does not exist. Twelve harness/spike sources carry modification times (21:05, 21:14) later than the experiments they produced; the one that could be checked (`spikes/webview_620b3/lib/main.dart`) is byte-identical to the source embedded in the 21:00 APK, the others cannot be verified. **Owner action**: add the instruction document to `reference/`; initialise version control before any re-run. |
| **ENV-02** | **Execution environment differs from the plan** | All | The plan assumes Windows 11; execution was on a Kali VM (VirtualBox) on a Windows host. The owner states this was approved; no approval artefact is in the workspace. Recorded as a deviation in `decisions/P0-01.md` and `decisions/P0-02.md`. **Owner action**: place a written approval in the workspace if one is wanted on record. |
| **NET-01** | **Link medium not evidenced** | P0-03, P0-14, P0-15 | Whether the Windows host and the TV are on Wi-Fi or Ethernet, and the SSID/band, are not recorded anywhere. The plan requires them for B2. **Owner action**: read them from the host adapter and the TV's network settings. |
