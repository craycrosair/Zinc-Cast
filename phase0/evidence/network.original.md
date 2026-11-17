# Zinc Cast Phase 0 — Network and Capture Specification (network.md)

Date: 2026-11-16  
Task Reference: P0-03 — Network and Capture Setup  
Implementation Environment: Kali GNU/Linux Rolling 2026.2 (AMD64)  
Target DLNA Renderer: LG 43NANO79TND (webOS)  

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
         | (Bridged / Virtual Wired) | (Virtual Wi-Fi Bridge)    | (Wi-Fi 5GHz / 802.11ac)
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
| **Operating System** | Kali GNU/Linux Rolling (Kernel 6.19.14) | Android 14 (API 34, x86_64) | webOS (Firmware 04.64.00) |
| **Network Interface** | `eth0` | `wlan0` (virtual Wi-Fi) | Wireless / Embedded NIC |
| **Physical / MAC Address**| `08:00:27:5a:87:bc` (VBox OUI) | `00:db:b0:1e:40:4a` (Bridged host: `4c:57:f3:d3:f4:3b`) | `f8:b9:5a:fc:29:9a` |
| **Hardware Vendor / OUI** | Cadence / Oracle VirtualBox | Host Bridged Adapter / Google | LG Innotek (`F8:B9:5A`) |
| **IPv4 Address** | `192.168.1.42` | `192.168.1.36` | `192.168.1.45` |
| **Subnet Mask / Prefix** | `255.255.255.0` (`/24`) | `255.255.255.0` (`/24`) | `255.255.255.0` (`/24`) |
| **Default Gateway** | `192.168.1.1` | `192.168.1.1` | `192.168.1.1` |
| **Primary DNS Server** | `192.168.1.1` (search: `bbrouter`) | `192.168.1.1` | Assigned by DHCP (`192.168.1.1`) |
| **IPv6 Global Address** | `2406:8800:9014:a9e7:b0a5:7506:34b6:530e/64` | `2406:8800:9014:a9e7:a743:8a6d:4f3a:bc1a/64` | Unassigned / Local |
| **IPv6 Link-Local** | `fe80::6d82:5ab9:2108:8413/64` | `fe80::1b18:f87e:6270:81c4/64` | `fe80::...` |
| **Connection Medium** | Wired (VirtualBox Bridged Adapter) | Virtual Wi-Fi Bridged to Host NIC | Wi-Fi (LG Innotek 802.11ac) |
| **SSID** | N/A (Bridged Virtual Ethernet) | `"ppp-usKTL"` | `"ppp-usKTL"` |
| **BSSID** | N/A | `9e:1f:1d:80:90:d5` | `9e:1f:1d:80:90:d5` |
| **Wi-Fi Band & Channel** | N/A | 5180 MHz (5 GHz Band, Ch 36) | 5 GHz Band (or 2.4 GHz) |
| **Reported Link Speed** | 1000 Mbps (Virtual Full Duplex) | 1200 Mbps (Virtual 802.11ac) | 802.11ac standard |
| **VPN Active?** | **No** (Direct connection) | **No** (Direct connection) | **No** (Direct connection) |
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

**Conclusion**: All three endpoints reside in the identical `/24` IPv4 broadcast domain and subnet (`192.168.1.0/24`). No Layer 3 routing or NAT traversing is required for direct unicast and multicast communication between them.

---

## 4. Routing Table and VPN Inspection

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
- **Inspection Command**: `ip -br link`, `systemctl list-units --type=service --state=running | grep -iE 'vpn|wireguard|tailscale|zerotier|openvpn'`, `ip link show type tun/tap/wireguard/ppp`
- **Interfaces Present**: `lo` (loopback), `eth0` (physical ethernet bridge), `docker0` (bridge, linkdown).
- **Result**: No VPN interfaces, tunnel devices, or encrypted overlays exist on the host. Traffic traverses the local gateway `192.168.1.1` and local subnet directly.

---

## 5. Client Reachability and Isolation Analysis

### Cross-Device ICMP Reachability Matrix

| Source | Destination | IP Address | Packets Sent/Received | Loss Rate | Average Latency (RTT) |
| :--- | :--- | :--- | :---: | :---: | :---: |
| **Kali Linux** | **LG Smart TV** | `192.168.1.45` | 10 / 10 | **0.0%** | **26.86 ms** |
| **Kali Linux** | **Android Device** | `192.168.1.36` | 5 / 5 | **0.0%** | **0.46 ms** |
| **Android Device** | **LG Smart TV** | `192.168.1.45` | 5 / 5 | **0.0%** | **3.60 ms** |
| **Android Device** | **Kali Linux** | `192.168.1.42` | 5 / 5 | **0.0%** | **0.44 ms** |

### Local ARP Resolution
- Kali ARP table actively caches LG TV MAC `f8:b9:5a:fc:29:9a` on `eth0` (state `REACHABLE`).
- Kali ARP table actively caches Android / Host bridge MAC `4c:57:f3:d3:f4:3b` on `eth0` (state `REACHABLE`).
- Android ARP table actively caches LG TV MAC `f8:b9:5a:fc:29:9a` on `wlan0` (state `REACHABLE`).
- Android ARP table actively caches Kali MAC `08:00:27:5a:87:bc` on `wlan0` (state `REACHABLE`).

### Local Checks vs Router Confirmation Differentiation
1. **Local Checks (Verified — PASS)**:
   - Unicast ICMP ping reachability across all three nodes succeeds with 0% packet loss.
   - Layer 2 ARP discovery succeeds bidirectionally between all endpoints.
   - Unicast client-to-client isolation is **not active** on the local subnet.
2. **Router Confirmation Required (Blocked / Unverified)**:
   - **AP / Client Isolation Flag**: Consumer router firmware often includes a toggle ("AP Isolation", "Station Isolation", or "Guest Network"). While unicast packets currently pass, router admin interface inspection is required to confirm whether this toggle is formally disabled.
   - **Multicast / IGMP Snooping Forwarding**: SSDP relies on UDP multicast (`239.255.255.250:1900`). Many Wi-Fi access points forward unicast ICMP while dropping, filtering, or rate-limiting multicast frames between wireless clients or between 2.4 GHz and 5 GHz bands. This policy can only be verified or modified in the router admin panel.
   - **Router Credentials**: Router administrative credentials are unavailable.

---

## 6. Router DHCP Reservation Instructions

Because router administrative access is not available to the development agent, DHCP reservations cannot be automated. If the user accesses the router management interface, the following manual configuration must be applied:

### Manual Reservation Steps
1. Navigate to the router web administrative console: `http://192.168.1.1` (domain: `bbrouter`).
2. Log in using the router administrator credentials.
3. Locate the **DHCP Server**, **LAN Setup**, or **Static Lease / Address Reservation** section.
4. Add the following static reservation entries:

| Device Name | Hardware MAC Address | Reserved IPv4 Address | Interface Type |
| :--- | :--- | :--- | :--- |
| **LG Smart TV** | `f8:b9:5a:fc:29:9a` | `192.168.1.45` | Wi-Fi (5 GHz / 2.4 GHz) |
| **Kali Linux Dev Host** | `08:00:27:5a:87:bc` | `192.168.1.42` | Bridged Ethernet |
| **Host PC / Android Bridge**| `4c:57:f3:d3:f4:3b` | `192.168.1.36` | Host Wi-Fi Adapter |

5. Under **Wireless Settings (2.4 GHz & 5 GHz)**:
   - Ensure **AP Isolation**, **Client Isolation**, or **Guest Mode** is **DISABLED**.
   - Ensure **IGMP Snooping** or **Multicast Enhancement** is **ENABLED**.
6. Save and apply settings.

---

## 7. Wireshark Capture Environment & Capabilities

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
- **Filter Buttons (`dfilter_buttons`)**:
  ```
  "TRUE","SSDP","udp.port == 1900","Filter SSDP traffic on UDP port 1900"
  "TRUE","SSDP TV","udp.port == 1900 and ip.addr == 192.168.1.45","Filter SSDP traffic to/from LG TV"
  ```
- **Default Profile Integration**: The standard SSDP filter `udp.port == 1900` has also been registered in `~/.config/wireshark/dfilters` and `~/.config/wireshark/cfilters`.

---

## 8. Host Firewall State and Scoped Rules Specification

### Current Firewall Architecture
- **Active Backend**: `nftables` with `iptables-nft` translation compatibility.
- **Tools Check**: `ufw` (not installed), `firewalld` (not installed), `nft` (installed), `iptables` (installed).
- **Default Policies**:
  - `INPUT`: **ACCEPT** (No restrictive filtering on `eth0`)
  - `OUTPUT`: **ACCEPT** (No restrictive egress filtering)
  - `FORWARD`: **DROP** (Exclusively filters Docker bridge `docker0`)
- **Modification Policy**: In compliance with Phase 0 constraints ("Do not enable a firewall or replace existing rules"), existing rules have been preserved intact without modification.

### Proposed Narrowly Scoped Rules (Standby)
If host ingress hardening is enabled in future project phases, the following narrowly scoped rules must be applied:

#### A. nftables Rules
```bash
# Allow inbound SSDP unicast and multicast responses from local subnet
nft add rule ip filter INPUT iifname "eth0" ip saddr 192.168.1.0/24 udp sport 1900 accept
nft add rule ip filter INPUT iifname "eth0" ip daddr 239.255.255.250 udp dport 1900 accept

# Allow inbound HTTP file-host/streaming relay connections from TV and Android
nft add rule ip filter INPUT iifname "eth0" ip saddr 192.168.1.0/24 tcp dport { 8080, 8000-8090 } ct state new,established accept
```

#### B. iptables Rules
```bash
iptables -A INPUT -i eth0 -s 192.168.1.0/24 -p udp --sport 1900 -j ACCEPT
iptables -A INPUT -i eth0 -d 239.255.255.250 -p udp --dport 1900 -j ACCEPT
iptables -A INPUT -i eth0 -s 192.168.1.0/24 -p tcp -m multiport --dports 8080,8000:8090 -m conntrack --ctstate NEW,ESTABLISHED -j ACCEPT
```

*Note: Application of any firewall modification requires explicit user approval.*

---

## 9. Primary Evidence Artifacts

Raw command execution outputs and timestamps are stored in `/home/kali/zc/phase0/evidence/P0-03/`:
- `kali_interface_ip_route.txt`: Raw interface properties, IP, routes, and DNS.
- `kali_vpn_status.txt`: Verification of inactive VPN and tunnel interfaces.
- `android_network_state.txt`: ADB device inventory, IP configuration, Wi-Fi dumpsys, and emulator constraints.
- `tv_reachability_ping.txt`: 10-packet ICMP ping to LG TV, ARP entry, and vendor OUI match.
- `client_to_client_isolation_tests.txt`: Cross-node ping tests and isolation analysis.
- `wireshark_inspection_and_permissions.txt`: Package status, capabilities, group permissions, and versions.
- `wireshark_profile_setup.txt`: Capture and display filter profile configuration and verification.
- `firewall_inspection.txt`: Kernel ruleset inspection and scoped firewall rules proposal.
- `user_confirmation.txt`: User input confirming TV IP address and router reservation status.

