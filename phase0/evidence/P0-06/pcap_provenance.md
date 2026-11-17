# Packet-capture provenance — `evidence/P0-06/`

**Issued**: 2026-11-16 (Phase 0 audit remediation)
**Purpose**: explain what each capture file in this directory is, why the stray one exists, and why both are
preserved. Neither file is modified by this note.

---

## 1. `ssdp_discovery.pcapng` — the P0-06 discovery capture

| Property | Value |
| :--- | :--- |
| Size | 8,136 bytes |
| Packets | **33** |
| Capture tool | Dumpcap (Wireshark) 4.6.6, non-root via `cap_net_admin,cap_net_raw` on `/usr/bin/dumpcap` |
| Interface | `eth0` |
| Capture filter | `udp port 1900` |
| Contents | **33 outbound M-SEARCH datagrams**, every one `192.168.1.42 → 239.255.255.250:1900` |
| Source ports observed | 34768, 56949, 56535, 38572, 37094, 51930, 57501, 53937, 39096, 51589, 48507 — 11 ephemeral ports x 3 re-sends = 33 |

Verified during remediation with:

```
tshark -r evidence/P0-06/ssdp_discovery.pcapng \
  -T fields -e frame.number -e ip.src -e ip.dst -e udp.srcport -e udp.dstport
```

Every row reads `192.168.1.42  239.255.255.250  <ephemeral>  1900`.

### ⚠ The capture contains ZERO inbound TV response packets

> **Corrected after the second independent audit (2026-11-16, written 22:34–22:50 IST).** This section previously asserted
> that the TV's replies were "sent from `192.168.1.45:1900`". **Nothing in the workspace records the source
> port of the replies**, and if they had come from port 1900 the capture filter `udp port 1900` (stored in
> the file's interface block) would have matched them. The assertion is withdrawn. **Why the capture holds
> no TV responses is NOT ESTABLISHED**; no explanation is offered here because none has been tested.

Responses were, according to the harness log, received and parsed by `harness/p06_ssdp_harness.dart` — the harness log
records 6 responses per search cycle with stable USNs — but they are **not in this file**.

**Consequence**: this capture proves the host transmitted searches. It does **not** independently corroborate
that the TV responded. The P0-06 discovery result rests on `evidence/P0-06/ssdp_harness.log` and the saved
response bodies in `fixtures/lg-43nano79tnd/ssdp-responses.txt`, which are application-level evidence.
This limitation is disclosed in `decisions/P0-06.md`.

**For any re-run**: capture unfiltered on `eth0` (or `host 192.168.1.45`), filter at display time, and have the
harness log each response's source address and port.

---

## 2. `test.pcapng` — the stray file

| Property | Value |
| :--- | :--- |
| Size | 324 bytes |
| Packets | **0** |
| Capture tool | Dumpcap (Wireshark) 4.6.6 |
| Interface | `eth0` |
| Capture hardware / OS recorded in the file | `AMD Ryzen 7 7435HS (with SSE4.2)`, `Linux 6.19.14+kali-amd64` |
| SHA-256 | `8e85ffabc932a974fd11e8580dad244c4650e66fd00376300d7557702a54b27f` |

**What it is**: a **dumpcap smoke test**. 324 bytes is a pcapng file containing only the Section Header Block
and one Interface Description Block for `eth0` — the headers Dumpcap writes on start-up — and no packets. It
is the artefact of confirming that **non-root capture on `eth0` works** before the real P0-06 capture was
started, which is criterion 5 of P0-03 ("Wireshark capture readiness"). Its recorded tool version, interface
and host match `evidence/P0-03/wireshark_inspection_and_permissions.txt` exactly.

**Why it is empty**: no traffic matched during the brief test window (and/or no filter traffic was generated),
which is the expected outcome of a capability check rather than a data capture.

**Status**: **PRESERVED.** It is a genuine artefact of the capture-readiness check and costs 324 bytes. It is
not deleted: Phase 0 preserves evidence, and removing it would require an explicitly documented and approved
reason. It must not be cited as discovery evidence.

---

## 3. Empty evidence directories

These directories exist but contain no files, because the corresponding tasks were blocked or produced no
file artefacts. They are **preserved** as a visible record that the task slot exists and is empty — an empty
directory is itself the honest statement that no experiment was run:

| Directory | Why empty |
| :--- | :--- |
| `evidence/P0-01/` | Environment baseline — **no raw command output was ever saved here**; the inventory exists only as prose in `decisions/P0-01.md`. *(Row added after the second audit: this directory was omitted, so the count is **eight** empty directories, not seven.)* |
| `evidence/P0-15/` | Android B2 benchmark — **BLOCKED**, no physical handset (BLK-01) |
| `evidence/P0-16/` | Android SSDP / MulticastLock — **BLOCKED** (BLK-01) |
| `evidence/P0-17/` | Android 17 permission — **BLOCKED**, no API 37 device or image (BLK-02) |
| `evidence/P0-19/` | Player spike — **HALTED** before any build (disk floor) and **BLOCKED** (BLK-01) |
| `evidence/P0-21/` | Rust engine audit — the `find` produced no output and none was captured to a file |
| `evidence/P0-23/` | Android TV / Apple TV renderer check — **BLOCKED**, no device (BLK-05) |
| `evidence/network/` | Created for P0-03 network artefacts; the artefacts were written to `evidence/P0-03/` and `evidence/network.md` instead. Empty and harmless. |

None of these were deleted. Deleting them would remove the signal that the task exists and was not performed.
