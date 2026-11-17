# Notes on `results/dlna-matrix.csv`

**Revised**: 2026-11-16 (Phase 0 audit remediation); **2026-11-16, written 22:34–22:50 IST — Revision 2.1, after the second independent audit**

## Changes made in this revision

1. **`on_screen_result` corrected throughout.** Rows previously read `PENDING_OBSERVATION`, which reads like a
   scheduled step. The honest value is **`NOT_OBSERVED (OBS-01 open)`**: no human has looked at the panel for
   any row in this table, and no observation is scheduled. Nothing in this matrix carries visual or
   audio-sync confirmation.
2. **D05 final state clarified.** `STOPPED` is the end state because M1 is a 10-second asset that reached
   EOF; position advanced for approximately nine seconds. See `decisions/P0-09.md`.
3. **D12 added — 4 rows (`D12_cfg1`…`D12_cfg4`).** These are supported by real evidence:
   `evidence/P0-13/p13_execution.log` and `evidence/P0-13/p13_results.json` record all four relay
   configurations with SOAP results, seek results and post-seek `RelTime` values.
   **Caveat**: each configuration played for approximately **three seconds** before seeking, not the 60
   seconds the Execution Plan's P0-13 procedure specifies.
4. **D06 added as `NOT_TESTED` — evidence MISSING.** Blueprint D6 is *"MP4 H.264 / AAC, 1080p, direct public
   URL — core case"*. **No plain-HTTP public-URL cast was ever performed.** The row is present so the gap is
   visible; it is not a result and no values are invented for it.
   - `D06_https_variant` is included because a related test *was* run: P0-11 / D20 cast a public **HTTPS**
     URL and the TV rejected it with HTTP 500 / UPnP 716 (`evidence/P0-11/p11_execution.log`). That is
     evidence about HTTPS, not about the plain-HTTP public-URL core case, so the two are kept as separate
     rows.
5. **Firmware column annotated** `(historical; recheck required)`. The TV firmware `04.64.00` and webOS
   `5.6.2-21` were recorded in P0-01 as previously-observed values and have **not** been freshly verified.

## Rows deliberately NOT added

- *(Superseded in Revision 2.1: D01–D03 **are now in the matrix** — see below. The blueprint's Phase 0
  deliverable is "DLNA matrix results for D1 to D12", so leaving them out was a gap.)*
- **D13–D19** — seek semantics, pause/resume, volume, position reporting, GENA, interruptions, signed-token
  URLs. D13 and D17 have partial coverage in P0-14 and P0-11 respectively, but not in the structured form
  this matrix uses. **No rows are fabricated for tests that were not run in this form.**

## What this matrix does and does not establish

**Establishes**: that the LG renderer accepts `SetAVTransportURI` + `Play` for each listed container/codec
with correct DIDL-Lite, reports `PLAYING`, advances position, and fetches bytes over HTTP Range. For the Dart relay rows (D12) only
acceptance and `PLAYING` are evidenced, in two of four header/HEAD configurations; no relay request log exists.

**Does not establish**: that a picture or sound ever reached the panel, for **any** row. `PLAYING` is a SOAP
state variable. OBS-01 is open for every row in this file.

## Revision 2.1 changes (after the second independent audit)

1. **D01, D02, D03 added.** The matrix's columns were designed for playback tests, so cells that do not
   apply to discovery/description/protocol-info rows read `N/A`, with the result summarised in the
   `final_transport_state` column.
   - **D01** — from `evidence/P0-06/ssdp_harness.log`: 10 of 10 `MediaRenderer:1` searches answered,
     **application-level evidence only**. The packet capture contains no TV responses and the reason is
     **unexplained** (`decisions/P0-06.md`).
   - **D01_ssdp_all** — the single `ssdp:all` cycle, 108 logged responses.
   - **D01_standby_wake** — **`NOT_TESTED`**. The plan's five post-wake searches were never run (OBS-02). No
     values are invented.
   - **D02** — from the saved fixtures and `evidence/P0-07/description_summary.json`. **The HTTP status of
     the fetches was not recorded in any evidence file**, so the row says so instead of asserting 200.
   - **D03** — from the saved `GetProtocolInfo` response envelope and sink string. The HTTP status line was
     not saved; "200" is `decisions/P0-08.md`'s statement and is labelled as such.
2. **`D06_https_variant` narrowed.** It previously described the remote file as "MP4 H.264+AAC"; the file
   was never probed, so the codec claim is removed. The UPnP 716 result stands; its **cause is unresolved**
   because D06 (plain HTTP, public URL) was not run as a control.
3. **`D12_cfg1` / `D12_cfg3` seek wording corrected.** The rows record what was observed (HTTP 200 and the
   `RelTime` read 2 s later) and now state that the **seek's effect is not demonstrated**: the positions are
   what natural playback alone would give, and no relay request log exists (`decisions/P0-13.md` §2a).
4. **`D06` row repaired.** It had 11 fields against a 12-column header (the `on_screen_result` cell was
   missing, shifting the last two cells left). A `NOT_TESTED` cell was added; no result was added.
5. **Still absent, deliberately**: D13–D19 and D21. D17 (GENA) has real evidence in `evidence/P0-11/` but is
   outside the D1–D12 Phase 0 deliverable and is documented in `decisions/P0-11.md`.
