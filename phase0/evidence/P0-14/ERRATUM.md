# ERRATUM — P0-14 Benchmark B2 (PC arm)

**Issued**: 2026-11-16 (Phase 0 audit remediation)
**Applies to**: `evidence/P0-14/b2_pc_benchmark.log`, `evidence/P0-14/b2_pc_metrics.json`
**Status of those files**: **UNMODIFIED ORIGINALS.** This erratum does not change them. It records that two
numbers they report are mislabelled, and that the verdict line they print is wrong.

---

## 1. What the raw files say

```
Mean Active Throughput:      1.673 MB/s (13.38 Mbps)
Throughput Criterion:        PASS (13.38 Mbps >= 2.28 Mbps)
Zero Server Errors:          PASS
Final Method Verdict:        PASS
```
```json
"mean_throughput_mbps": 13.381784292367788,
"throughput_criterion_met": true,
"verdict": "PASS"
```

## 2. What is wrong

### 2.1 `mean_throughput_mbps` is an active-transfer rate, not sustained throughput

`throughput_timeline_mb_s` holds **255** one-second samples, of which only **13 are non-zero**. The harness
averaged the 13 non-zero samples and labelled the result "Mean Active Throughput", then compared it to the
B2 sustained-throughput threshold. Those are different quantities.

The correct sustained (window) average over the declared run:

```
total_bytes_sent = 22,801,704 B
duration_seconds = 180
22,801,704 B / 180 s          = 126,676.13 B/s
126,676.13 B/s × 8            = 1,013,409 bit/s
                              ≈ 1.013 Mbps   (0.1208 MB/s)
```

**Window average ≈ 1.013 Mbps**, against a threshold of **2.28 Mbps**. Ratio: **0.44×**.
The throughput criterion was **NOT met**. The "5.87x above threshold" claim derived from 13.38 Mbps is void.

### 2.2 `verdict: PASS` is wrong

The run was 180 s, not the 1,800 s (30 minutes) the Execution Plan requires; it issued 3 seeks, not one every
3 minutes; two of those three seeks returned HTTP 500; and the renderer sat in `LG_TRANSITIONING` with the
byte counter frozen at 21.75 MB from T+90 s to T+180 s — approximately the final 90 seconds of the run.

### 2.3 `Zero Server Errors: PASS` is true but not evidence of playback

For roughly the last 90 seconds the TV issued no requests to the relay at all (byte counter frozen,
`Conn: open=7, comp=7, abort=0` unchanged). A relay that receives no requests cannot return 5xx. This counter
does **not** show that playback succeeded throughout the test.

### 2.4 Telemetry defect: 255 samples for a 180-second run

`throughput_timeline_mb_s` has 255 entries while `duration_seconds` is 180, and the last non-zero entry is at
index 107. The sample-to-wall-clock mapping is therefore not 1:1 and is unexplained. The harness
(`harness/p14_benchmark_b2.dart`) must be corrected before any rerun, and per-sample timestamps recorded.

### 2.5 The asset is unsuitable for B2

`media/ffprobe-M8.json`: duration **30.000 s**, bit_rate **1,520,113** (1.52 Mbps). B2 calls for 30 minutes of
continuous high-bitrate playback. M8 is 1/60th of the required duration and is not high-bitrate; the harness
looped it, producing the EOF/`STOPPED` gaps visible at T+30 s and T+60 s. A representative long-form
high-bitrate asset is required for any valid B2 run.

---

## 3. Corrected figures of record

| Quantity | Value | Source |
| :--- | :--- | :--- |
| Run duration | 180 s (required: 1,800 s) | log / JSON |
| Total bytes sent | 22,801,704 B (21.75 MB) | JSON |
| **Sustained (window) average throughput** | **≈1.013 Mbps (0.1208 MB/s)** | computed from the two rows above |
| Threshold (1.5 × 1.52 Mbps) | 2.28 Mbps (0.272 MB/s) | plan + `ffprobe-M8.json` |
| Threshold met? | **NO** (0.44×) | — |
| Active-transfer mean (13 non-zero windows) | 1.673 MB/s (13.38 Mbps) — **not comparable to the threshold** | JSON |
| Peak single-window burst | 3.250 MB/s (26.00 Mbps) — **not sustained** | JSON |
| Seeks issued / HTTP 500 | 3 / 2 | log |
| Renderer stalled in `LG_TRANSITIONING` | ≈ final 90 s (T+90 → T+180) | log |
| Relay 5xx | 0 (while idle; see §2.3) | log |
| **Task verdict** | **FAIL** | `decisions/P0-14.md` Revision 2.0 |

No rerun was performed during remediation: free disk space is 7.7 GiB, below the 10 GiB safety floor.
