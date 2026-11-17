# ⛔ ERRATUM — `evidence/P0-03/firewall_inspection.txt` §6 "Proposed Narrowly Scoped Firewall Rules"

**Issued**: 2026-11-16 (Phase 0 audit remediation)
**Applies to**: `evidence/P0-03/firewall_inspection.txt`, section 6, lines 207–217
**Status of that file**: **UNMODIFIED ORIGINAL.** Raw evidence is never rewritten. This erratum sits beside it.

---

## ⛔ DO NOT EXECUTE THE COMMANDS IN SECTION 6

Three of the proposed `nft` commands are **invalid and will fail**. All of them — `nft` and `iptables` forms
alike — would **modify the host firewall**, which Phase 0 forbids outright.

---

## 1. The commands in question (quoted from the preserved evidence)

```
A. nftables format:
   nft add rule ip filter INPUT iifname 'eth0' ip saddr 192.168.1.0/24 udp sport 1900 accept
   nft add rule ip filter INPUT iifname 'eth0' ip daddr 239.255.255.250 udp dport 1900 accept
   nft add rule ip filter INPUT iifname 'eth0' ip saddr 192.168.1.0/24 tcp dport { 8080, 8000-8090 } ct state new,established accept

B. iptables format:
   iptables -A INPUT -i eth0 -s 192.168.1.0/24 -p udp --sport 1900 -j ACCEPT
   iptables -A INPUT -i eth0 -d 239.255.255.250 -p udp --dport 1900 -j ACCEPT
   iptables -A INPUT -i eth0 -s 192.168.1.0/24 -p tcp -m multiport --dports 8080,8000:8090 -m conntrack --ctstate NEW,ESTABLISHED -j ACCEPT
```

## 2. Defect 1 — `ip filter INPUT` does not exist

> *(Added after the second independent audit.)* The two `Error: …` strings quoted in §2 and §3 are the
> **expected** nft messages. **Neither command was run, so neither message was captured.** They are
> predictions, not evidence. What is evidenced is the absence of an `INPUT` chain in the captured ruleset.

The live ruleset captured in §2 of the same file (`nft list ruleset`) shows `table ip filter` containing
**only** these chains:

```
table ip filter {
    chain DOCKER { … }
    chain DOCKER-FORWARD { … }
    chain DOCKER-BRIDGE { … }
    chain DOCKER-CT { … }
    chain DOCKER-ISOLATION-STAGE-1 { … }
    chain DOCKER-ISOLATION-STAGE-2 { … }
    chain FORWARD { type filter hook forward priority filter; policy drop; … }
    chain DOCKER-USER { … }
}
```

There is **no `INPUT` chain in `table ip filter`**. All three `nft add rule ip filter INPUT …` commands
therefore fail with:

```
Error: No such file or directory; did you mean chain ‘FORWARD’ in table ‘filter’?
```

(The `INPUT` chain visible in the same file's `iptables -L -n -v` output belongs to the `iptables-nft`
compatibility layer's own tables, which `nft add rule ip filter INPUT` does not address.)

## 3. Defect 2 — the port set contains an overlapping interval

```
tcp dport { 8080, 8000-8090 }
```

`8080` lies inside `8000-8090`. nftables rejects overlapping elements in an anonymous set
(`Error: interval overlaps with previous value`). The element is redundant as well as invalid; the range
alone expresses the intent.

## 4. Defect 3 — all six commands mutate the firewall, which Phase 0 forbids

The `iptables` forms in block B are syntactically well-formed and **would succeed**, which makes them more
dangerous than the broken `nft` forms. Phase 0's non-negotiable restrictions prohibit enabling a firewall,
changing firewall rules, or replacing existing rules. The same file's §5 records the correct position:

> *Per Phase 0 constraints: 'Do not enable a firewall or replace existing rules.'
> No firewall modifications are required or applied to the running host.*

**None of these commands was executed, and none may be executed without explicit owner approval.**

## 5. What is actually true about the host firewall

Taken from §5 of the preserved evidence, unchanged:

- Framework: `nftables` (kernel) with an `iptables-nft` compatibility layer.
- `INPUT`: **ACCEPT** — unfiltered ingress on `eth0`.
- `OUTPUT`: **ACCEPT**.
- `FORWARD`: **DROP**, applied exclusively to the Docker bridge `docker0`.
- **UDP 1900 (SSDP) is NOT blocked** by the host. No rule is needed for Phase 0 to proceed.

## 6. Correction to other documents

Several documents stated that the invalid rule had been **"removed"**, **"deleted"** or **"revoked"**. It was
not — it is still in the preserved raw evidence, as it must be. Those statements are corrected in:

- `decisions/P0-03.md` §1 item 5, §7, §10 (Revision 3.0)
- `evidence/P0-03/corrections.md` §6 (Correction 5)
- `BATCH_FINAL_REPORT.md` §2 item 6

## 7. If host firewalling is ever hardened (reference only — requires owner approval)

Should the host ever move to a default-DROP policy, the rules would have to be written against a chain that
actually exists, e.g. a new base chain:

```
# REFERENCE ONLY — NOT AUTHORISED FOR EXECUTION IN PHASE 0
nft add chain ip filter input '{ type filter hook input priority filter; policy accept; }'
nft add rule  ip filter input iifname "eth0" ip saddr 192.168.1.0/24 udp sport 1900 accept
nft add rule  ip filter input iifname "eth0" ip daddr 239.255.255.250 udp dport 1900 accept
nft add rule  ip filter input iifname "eth0" ip saddr 192.168.1.0/24 tcp dport 8000-8090 ct state new,established accept
```

This block has **not been executed or validated against a live ruleset**. It is recorded as a corrected
sketch so no reader copies the broken version, and it must not be run without owner approval.
