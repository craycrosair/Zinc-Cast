# Zinc Cast Phase 0 — Network and Capture Specification (network.md)

**Date**: 2026-11-16 (Corrected Version)  
**Task Reference**: P0-03 — Network and Capture Setup  
**Implementation Environment**: Kali GNU/Linux Rolling 2026.2 (AMD64)  
**Target DLNA Renderer**: LG 43NANO79TND (webOS)  
**Revision**: 3.1 (corrections after the second independent audit, 2026-11-16, written 22:34–22:50 IST; 3.0 = audit remediation; original preserved at `network.original.md`)
**Gate status**: P0-03 is **CONDITIONAL** — corrections are documented but **not** independently cleared.

---

## 1. Network Topology Overview

Zinc Cast relies on local area network discovery via Simple Service Discovery Protocol (SSDP over UDP multicast `239.255.255.250:1900`) and point-to-point media delivery via HTTP over TCP. The testing environment consists of three primary network nodes residing on a single IPv4 local area network:

```
                      +-----------------------------+
                      |       Default Gateway       |
                      |   192.168.1.1 (bbrouter)    |
                      |   MAC: b4:3d:08:38:a5:f0    |
                      +--------------+--------------+
                                     |
         +---------------------------+---------------------------+
         | (Bridged Virtual Ethernet)| (Virtual Android Bridged) | (Embedded Wi-Fi 802.11)
         |                           |                           |
+--------v--------+         +--------v--------+         +--------v--------+
|  Kali Linux VM  |         | Android Device  |         |  LG Smart TV    |
| (Dev & Capture) |         | (LDPlayer Sim)  |         | (DLNA Renderer) |
|  192.168.1.42   |         |  192.168.1.36   |         |  192.168.1.45   |
|  eth0 (/24)     |         |  wlan0 (/24)    |         |  wlan (/24)     |
+-----------------+         +-----------------+         +-----------------+
```

---

## 2. Device Network Inventory

| Parameter | Kali Linux Dev / Capture Host | Android Test Environment | Target Smart TV |
| :--- | :--- | :--- | :--- |
| **Device Model / Type** | Kali Linux Rolling VM (VirtualBox) | LDPlayer Emulator (`G82U8`) | LG 43NANO79TND |
| **Operating System** | Kali GNU/Linux Rolling (Kernel 6.19.14) | Android 14 (API 34, x86_64) | webOS (Firmware 04.64.00, recheck required) |
| **Network Interface** | `eth0` | `wlan0` (virtual Wi-Fi) | Wireless / Embedded NIC |
| **Physical / MAC Address**| `08:00:27:5a:87:bc` | `00:db:b0:1e:40:4a` (Host wire: `4c:57:f3:d3:f4:3b`) | `f8:b9:5a:fc:29:9a` |
| **Hardware Vendor / OUI** | PCS Systemtechnik GmbH (VirtualBox) | Virtual/Host Bridge (`00:db:b0` unreg.) | LG Innotek (`F8:B9:5A`) |
| **IPv4 Address** | `192.168.1.42` | `192.168.1.36` | `192.168.1.45` |
| **Subnet Mask / Prefix** | `255.255.255.0` (`/24`) | `255.255.255.0` (`/24`) | `255.255.255.0` (`/24`) |
| **Default Gateway** | `192.168.1.1` | `192.168.1.1` | `192.168.1.1` |
| **Primary DNS Server** | `192.168.1.1` (domain: `bbrouter`) | `192.168.1.1` | Not measured (no TV shell access) |
| **IPv6 Global Address** | `2406:8800:9014:a9e7:b0a5:7506:34b6:530e/64` | `2406:8800:9014:a9e7:a743:8a6d:4f3a:bc1a/64` | Unassigned / Local |
| **IPv6 Link-Local** | `fe80::6d82:5ab9:2108:8413/64` | `fe80::1b18:f87e:6270:81c4/64` | `fe80::...` |
| **Connection Medium** | Virtual Ethernet NIC inside the VM, VirtualBox bridged. **Host physical medium (Wi-Fi or Ethernet) NOT EVIDENCED** | Virtual `wlan0` in the emulator; host medium not evidenced | **Not evidenced** (previously stated as Wi-Fi) |
| **SSID** | N/A (Bridged Virtual Ethernet) | `"ppp-usKTL"` (Emulator virtual) | Not measured (no TV admin/shell access) |
| **BSSID** | N/A | `9e:1f:1d:80:90:d5` (Emulator synth) | Not measured (no TV admin/shell access) |
| **Wi-Fi Band & Channel** | N/A | 5180 MHz (Emulator reported) | Not measured (no TV admin/shell access) |
| **Reported Link Speed** | Not evidenced (the earlier "1000 Mbps … sysfs verified" has no supporting output) | 1200 Mbps (emulator-reported, synthetic) | Not measured (no TV admin/shell access) |
| **VPN Active?** | **No** (Direct local route verified) | **No** (Direct local route verified) | Not measured (no TV admin/shell access) |
| **Real Device Status** | Real VM Host on Bridged NIC | **EMULATOR (LDPlayer)** | **REAL PHYSICAL TV** |

> [!WARNING]
> **Android Emulator Substitution Constraint**:
> LDPlayer is an x86_64 Android 14 emulator running on the host system. Per Phase 0 task requirements, **an emulator must NOT be treated as a valid substitute for real-device SSDP, multicast, Wi-Fi Direct, or physical network radio testing**. The emulator is used strictly for development build compilation and initial local socket checks. Final protocol validation requires physical Android hardware.

---

## 3. Subnet Calculation and Verification

### Bitwise Subnet Calculation
- **Network Prefix**: `/24`
- **Subnet Mask**: `255.255.255.0` (`11111111.11111111.11111111.00000000`)
- **Network Base Address**: `192.168.1.0`
- **Broadcast Address**: `192.168.1.255`
- **Usable Host Range**: `192.168.1.1` through `192.168.1.254`

### Device IPv4 Address Matching
1. **Kali Linux**: `192.168.1.42` & `255.255.255.0` = `192.168.1.0` (Host: 42) -> **MATCH**
2. **Android Environment**: `192.168.1.36` & `255.255.255.0` = `192.168.1.0` (Host: 36) -> **MATCH**
3. **LG TV**: `192.168.1.45` & `255.255.255.0` = `192.168.1.0` (Host: 45) -> **MATCH**

**Conclusion**: All three endpoints reside in the identical `/24` IPv4 broadcast domain and subnet (`192.168.1.0/24`). No Layer 3 routing or NAT traversing is required for direct unicast communication between them.

> [!IMPORTANT]
> **Multicast Readiness**: **UNVERIFIED**. While unicast IP routing is confirmed, multicast forwarding and IGMP snooping have not been demonstrated. Multicast readiness is unverified until P0-06 captures real UDP 1900 traffic.

---

## 4. Routing Table, VPN, and VirtualBox Bridging Caveat

### Kali Linux Routing Table
```
default via 192.168.1.1 dev eth0 proto dhcp src 192.168.1.42 metric 100 
172.17.0.0/16 dev docker0 proto kernel scope link src 172.17.0.1 linkdown 
192.168.1.0/24 dev eth0 proto kernel scope link src 192.168.1.42 metric 100 
```

### Android Device Routing Table
```
default via 192.168.1.1 dev wlan0 table wlan0 proto static 
192.168.1.0/24 dev wlan0 proto kernel scope link src 192.168.1.36 
```

### VPN State Verification
- **Host VPN Status**: Inactive. Zero VPN interfaces or tunnel adapters present; direct local routing to `192.168.1.1`.
- **TV VPN Status**: Unverified (no TV administrative access).

### VirtualBox Bridged Adapter Multicast Risk
> [!WARNING]
> Kali Linux runs inside Oracle VirtualBox with a bridged network adapter (`eth0`) bound to a Windows host adapter. **Whether that adapter is Wi-Fi or Ethernet is not evidenced** *(corrected after the second independent audit; this previously asserted Wi-Fi)*. The remainder of this warning applies if it is wireless. In 802.11 client modes, consumer access points drop or translate frames with arbitrary MACs. VirtualBox bridged networking over wireless adapters can fail to deliver incoming IGMP membership reports or UDP multicast datagrams (`239.255.255.250:1900`) to the guest VM. In P0-06, if SSDP multicast discovery fails or proves intermittent from Kali, it must be reported as a VM/network capture limitation (`INCONCLUSIVE` or `BLOCKED`), not fabricated as a TV failure.

---

## 5. Client Reachability and Isolation Analysis

### Cross-Device ICMP Reachability Matrix

| Source | Destination | IP Address | Packets Sent/Received | Loss Rate | RTT (ms) | Notes |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| **Kali Linux** | **LG Smart TV** | `192.168.1.45` | 10 / 10 | **0.0%** | **12.54 ms avg** (Live: 3.03 min / 88.47 max) | Real station-to-station unicast link |
| **Kali Linux** | **Android Device** | `192.168.1.36` | 5 / 5 | **0.0%** | **0.46 ms avg** | Intra-host virtual path (VBox <-> LDPlayer) |
| **Android Device** | **LG Smart TV** | `192.168.1.45` | 5 / 5 | **0.0%** | **3.60 ms avg** | Originates from host NIC to TV |
| **Android Device** | **Kali Linux** | `192.168.1.42` | 5 / 5 | **0.0%** | **0.44 ms avg** | Intra-host virtual path |

*Note on Ping Measurements*: Two single observations exist, and neither is a latency budget:
`rtt min/avg/max/mdev = 19.071/26.856/35.252/**4.472** ms` (historical, 19:33:38 IST,
`evidence/P0-03/tv_reachability_ping.original.txt`) and `3.025/12.541/88.466/25.334 ms`
(re-measured 20:14:10 IST, `evidence/P0-03/tv_reachability_ping.txt`). The second run's mean and its large
mdev are dominated by one 88.5 ms outlier. Both are observations of LAN performance (physical medium not evidenced) under variable
conditions, not engineering latency budgets.

### Local Verifiable vs Router-Exclusive Isolation Findings
1. **Host-to-TV Unicast Reachability**: **PASS** (Direct unicast communication between the development host and the physical TV is confirmed).
2. **Physical Wi-Fi Station-to-Station AP Isolation**: **BLOCKED / UNVERIFIED** (Intra-host pinging between Kali and LDPlayer carries no isolation data across the Wi-Fi AP. Physical Android-to-TV isolation cannot be tested without a physical Android smartphone on Wi-Fi).
3. **Multicast / IGMP Snooping**: **BLOCKED / UNVERIFIED** (Requires router admin access or live multicast packet captures).

---

## 6. Router DHCP Reservation Instructions

Because router administrative access is not available to the development agent, DHCP reservations cannot be automated. When the workspace owner accesses the router management interface, the following static configuration should be applied:

### Manual Reservation Steps
1. Navigate to router web console: `http://192.168.1.1`.
2. Log in using administrator credentials.
3. Locate **DHCP Server**, **LAN Setup**, or **Address Reservation**.
4. Add the following static reservation entries:

| Device Name | Hardware MAC Address | Reserved IPv4 Address | Interface Type | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **LG Smart TV** | `f8:b9:5a:fc:29:9a` | `192.168.1.45` | TV network interface (medium not evidenced) | Primary DLNA renderer target |
| **Kali Linux Dev Host** | `08:00:27:5a:87:bc` | `192.168.1.42` | VirtualBox Bridged Adapter | Development & capture node |

> [!CAUTION]
> **DO NOT Reserve MAC `4c:57:f3:d3:f4:3b` for the Android Emulator**:
> MAC `4c:57:f3:d3:f4:3b` is **inferred** to be a Windows host adapter: Kali's neighbour table shows it for `192.168.1.36` and the emulator's table shows it for `192.168.1.41` (`P0-03/client_to_client_isolation_tests.txt:44,52`). Creating a reservation for `.36` with this MAC would reassign or disrupt the host's own primary network lease. The LDPlayer emulator cannot be DHCP-pinned.

5. Under **Wireless Settings (2.4 GHz & 5 GHz)**:
   - Ensure **AP Isolation** / **Station Isolation** is **DISABLED**.
   - Ensure **IGMP Snooping** / **Multicast Enhancement** is **ENABLED**.
6. Save and apply settings.

---

## 7. MAC Address Reconciliation Table

| MAC Address | Vendor / OUI Attribution | Source Context / Evidence File | Node Assignment | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `08:00:27:5a:87:bc` | PCS Systemtechnik GmbH (VirtualBox OUI) — `evidence/P0-03/oui_lookup_2026-11-16.txt` | `P0-03/kali_interface_ip_route.txt:7,11,60` | Kali Linux VM virtual NIC (`eth0`) | Confirmed local interface |
| `f8:b9:5a:fc:29:9a` | LG Innotek (`F8:B9:5A`) | `tv_reachability_ping.txt`, `ip neigh show` | LG 43NANO79TND Smart TV (medium not evidenced) | Confirmed physical TV hardware |
| `b4:3d:08:38:a5:f0` | GX International BV (`B4:3D:08`) — `evidence/P0-03/oui_lookup_2026-11-16.txt` | `P0-03/client_to_client_isolation_tests.txt:45-46,50,53` (`ip neigh show` on Kali and on the emulator). *(Corrected: `kali_interface_ip_route.txt` holds no neighbour data.)* | Default Gateway (`192.168.1.1`) | Confirmed as the MAC answering for the gateway IP; "physical router" is inferred from role |
| `4c:57:f3:d3:f4:3b` | No entry in local OUI database (`evidence/P0-03/oui_lookup_2026-11-16.txt`) | `P0-03/client_to_client_isolation_tests.txt:44` (Kali: `.36`), `:52` (emulator: `.41`) | **INFERRED**: Windows host network adapter | Confirmed: seen by Kali for `.36` and by the emulator for `.41`. Host-NIC attribution is an inference; no host-side evidence exists |
| `00:db:b0:1e:40:4a` | No entry in local OUI database; **not** locally administered (`0x00 & 0x02 = 0`) | `P0-03/android_network_state.txt:21` (`ip addr show wlan0`) *(corrected from line 28)* | LDPlayer guest `wlan0` | Confirmed as guest-reported MAC; "not seen on wire" is inferred from Kali's neighbour entry for `.36`, not from a capture |
| `d6:47:9a:6c:fa:12` | Locally Administered (Bit 1 set) | `android_network_state.txt:61` (`dumpsys wifi`) | LDPlayer synthetic MAC | Software generated inside LDPlayer |
| `9e:1f:1d:80:90:d5` | Locally Administered (Bit 1 set) | `android_network_state.txt:61` (`dumpsys wifi` BSSID) | LDPlayer synthetic BSSID | Software generated; not physical AP BSSID |

---

## 8. Wireshark Capture Environment & Capabilities

### Package & Binary Inventory
- **Wireshark GUI**: 4.6.6 (`/usr/bin/wireshark`)
- **TShark CLI**: 4.6.6 (`/usr/bin/tshark`)
- **Dumpcap**: `/usr/bin/dumpcap`

### Capture Permissions & Safety Compliance
- **Root Execution Prohibited**: Neither Wireshark nor TShark is run as root.
- **Binary Permissions**: `-rwxr-xr-- 1 root wireshark 277184 May 20 22:14 /usr/bin/dumpcap`
- **Linux File Capabilities**: `/usr/bin/dumpcap cap_net_admin,cap_net_raw=eip`
- **User Group**: User `kali` is a member of the `wireshark` group (`gid 118`).
- **Debconf Status**: `wireshark-common/install-setuid: true`.
- **Non-Root Interface Enumeration**: `dumpcap -D` successfully lists all local capture interfaces (`eth0`, `any`, `lo`, etc.) without privilege escalation.

### Wireshark Profile Configuration: `Zinc-Cast-SSDP`
A dedicated Wireshark profile has been provisioned at `/home/kali/.config/wireshark/profiles/Zinc-Cast-SSDP/`:
- **Display Filters (`dfilters`)**:
  ```
  "SSDP" udp.port == 1900
  "SSDP LG TV" udp.port == 1900 and ip.addr == 192.168.1.45
  "SSDP Android" udp.port == 1900 and ip.addr == 192.168.1.36
  "SSDP Multicast" udp.port == 1900 and ip.dst == 239.255.255.250
  ```
- **Capture Filters (`cfilters`)**:
  ```
  "SSDP" udp port 1900
  "SSDP LG TV" udp port 1900 and host 192.168.1.45
  "SSDP Android" udp port 1900 and host 192.168.1.36
  "SSDP Multicast" udp port 1900 and host 239.255.255.250
  ```

---

## 9. Host Firewall State

### Current Firewall Architecture
- **Active Backend**: `nftables` (kernel) with `iptables-nft` translation layer.
- **Tools Check**: `ufw` not installed; `firewalld` not installed; `iptables` and `nft` installed.
- **Current Policies on eth0**:
  - `INPUT`: **ACCEPT** (No restrictive rules on `eth0`; incoming packets are accepted by default).
  - `OUTPUT`: **ACCEPT** (No restrictive egress filtering).
  - `FORWARD`: **DROP** (Exclusively filters Docker container bridge `docker0`).
- **UDP Port 1900 Status**: Not blocked by host firewall.
- **Modification Policy**: In compliance with Phase 0 constraints ("Do not enable a firewall or replace
  existing rules"), existing rules are preserved intact without modification. **No firewall rule was changed.**
- **Speculative rules — withdrawn by erratum, not deleted** *(corrected 2026-11-16, audit remediation)*: the
  proposed commands targeting the non-existent `INPUT` chain in `table ip filter` are still present in the
  preserved raw evidence `evidence/P0-03/firewall_inspection.txt` §6, as raw evidence must be. They are
  **invalid and must not be executed**; see **`evidence/P0-03/firewall_inspection.ERRATUM.md`**. An earlier
  revision of this file said they had been "revoked", which wrongly implied removal.

---

## 10. Primary Evidence Artifacts

Raw command execution outputs and timestamps are stored in `/home/kali/zc/phase0/evidence/P0-03/`:
- `kali_interface_ip_route.txt`: Raw interface properties, IP, routes, and DNS.
- `kali_vpn_status.txt`: Verification of inactive VPN and tunnel interfaces.
- `android_network_state.txt`: ADB device inventory, IP configuration, and emulator constraints.
- `tv_reachability_ping.txt`: Verbatim re-measurement of TV ping and ARP resolution.
- `client_to_client_isolation_tests.txt`: Cross-node ping tests and isolation analysis.
- `wireshark_inspection_and_permissions.txt`: Verbatim package status, capabilities, group membership.
- `wireshark_profile_setup.txt`: Capture and display filter profile configuration and verification.
- `firewall_inspection.txt`: Kernel ruleset inspection showing active Docker and filter tables.
- `corrections.md`: Comprehensive audit corrections, reconciliation table, and audit trail.
- `user_confirmation.txt`: User input confirming TV IP address and router reservation status.
