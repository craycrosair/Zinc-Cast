# Zinc Cast Phase 0 — LG 43NANO79TND DLNA Quirks Table

**Renderer**: LG 43NANO79TND
**webOS Version**: 5.6.2-21 — **historical; previously recorded in P0-01; recheck required**
**Firmware**: 04.64.00 — **historical; previously recorded in P0-01; recheck required**
**Last Updated**: 2026-11-16, written 22:34–22:50 IST (Revision 2.1 — after the second independent audit; Revision 2.0 written 22:01 IST)

> [!NOTE]
> **Revision 2.0 changes**: Q02's evidence path was broken and is corrected; Q05's causal description claimed
> more than the evidence supports and is rewritten. No quirk was added or removed.

> [!NOTE]
> **Revision 2.1 changes**: **Q03 is downgraded to PROVISIONAL** — one uncontrolled HTTPS sample, cause
> unresolved. **Q04** is limited to what was shown: the HEAD requirement stands; "DLNA headers not required
> for seek" is withdrawn because seeking was not demonstrated. **Q05**: every "succeeded" for a `Seek` means
> "returned HTTP 200" — the effect on playback position was never verified for any seek in this workspace.

> [!WARNING]
> Every quirk below is derived from **SOAP/HTTP protocol behaviour**. **No quirk is corroborated by on-screen
> observation** — OBS-01 is open for the entire Phase 0 evidence base. A renderer reporting `PLAYING` is not a
> renderer showing a picture.

---

## Quirk Catalog

| Quirk ID | Subsystem | Symptom / Behavior | Workaround / Mitigation Required | Evidence Reference | Date Discovered |
| :--- | :--- | :--- | :--- | :--- | :--- |
| Q01 | AVTransport | `SetAVTransportURI` with empty metadata (`CurrentURIMetaData=""`) fails with HTTP 500, UPnP Error 714 (`Illegal MIME-type`). | Always supply full XML-escaped DIDL-Lite metadata with valid `<res protocolInfo="...">` matching the advertised sink format. | `fixtures/lg-43nano79tnd/soap/SetAVTransportURI-empty-response.xml`, `evidence/P0-09/play_acceptance.log` | 2026-11-16 |
| Q02 | ConnectionManager / AVTransport | HLS (`application/vnd.apple.mpegurl`) is NOT advertised in the TV's 71 `GetProtocolInfo` Sink entries, yet `SetAVTransportURI` and `Play` are accepted for both the media playlist (M5) and the master playlist (M6), and the renderer reports `PLAYING` with advancing `RelTime`. | Do not restrict DLNA casting offers strictly to advertised `GetProtocolInfo` Sink tokens. HLS may be offered to webOS renderers using `http-get:*:application/vnd.apple.mpegurl:*`. **Caveat**: acceptance is SOAP-level only; HLS *rendering* on the panel is unconfirmed (OBS-01), and the M5/M6 fixtures are single-segment synthetic playlists that never exercise segment rollover. | `fixtures/lg-43nano79tnd/protocol-info.txt`, `evidence/P0-08/protocol-info.txt`, `evidence/P0-08/sink_mapping_analysis.json`, `evidence/P0-10/format_matrix.log` | 2026-11-16 |
| Q03 (**PROVISIONAL**) | AVTransport | **One** third-party public `https://` URL passed to `SetAVTransportURI` returned HTTP 500, UPnP Error 716 (`Resource not found`). **Cause unresolved**: no plain-HTTP public-URL control (D06) was run, the URL's certificate and availability were not checked on record, and nothing shows whether the TV attempted the fetch. | Design default only: have the relay terminate TLS and re-serve plain HTTP on the LAN. Do **not** treat "webOS rejects HTTPS" as established until D06 and an HTTPS test against a project-controlled server are run. | `evidence/P0-11/p11_execution.log`, `evidence/P0-11/p11_summary.json` | 2026-11-16 |
| Q04 | HTTP Relay / AVTransport | The LG TV issues an HTTP `HEAD` probe during `SetAVTransportURI`. If the relay rejects `HEAD` with HTTP 405, `SetAVTransportURI` fails with HTTP 500, UPnP Error 716. With `HEAD` allowed, `SetAVTransportURI` and `Play` were accepted and `PLAYING` was reported whether or not the proprietary DLNA headers (`transferMode.dlna.org`, `contentFeatures.dlna.org`) were sent. **Whether they matter for seeking is unknown — seeking was not demonstrated.** | The Dart Range Relay MUST handle `HEAD` with HTTP 200 and accurate `Content-Length`, `Content-Type` and `Accept-Ranges: bytes`. DLNA headers may remain optional for webOS (keep them for other renderers). **Caveat**: observed over a ~3-second playback window per configuration, not the 60 seconds the plan specifies, with no relay request log (P0-13 is PARTIAL). | `evidence/P0-13/p13_execution.log`, `evidence/P0-13/p13_results.json` | 2026-11-16 |
| Q05 | AVTransport | **UPnP `Seek` behaviour is inconsistent and the cause is NOT established.** Observed: (a) a seek to `00:00:08` of a 10-second asset — 2 s from EOF — **succeeded** with HTTP 200 in two independent relay configurations (P0-13, CFG_1 and CFG_3), with post-seek `RelTime` 00:00:09; (b) a seek to `00:00:10` of a 30-second asset **succeeded** with HTTP 200 (P0-14, T=45 s); (c) a seek to `00:00:20` of the same 30-second asset **failed** with HTTP 500, after which the renderer entered `LG_TRANSITIONING` and stayed there, transferring no further bytes, for approximately the final 90 seconds of the run; (d) a subsequent seek to `00:00:05` **failed** with HTTP 500 — this one issued **while the renderer was already latched in `LG_TRANSITIONING`**, so it is a consequence of the latched state, not independent evidence about seeking. | Treat `Seek` as unreliable until the cause is identified. Before dispatching `Seek`: verify the transport state is strictly `PLAYING` or `PAUSED_PLAYBACK` (never `TRANSITIONING`/`LG_TRANSITIONING`); handle HTTP 500 without assuming the renderer is still usable; detect and recover from a latched `LG_TRANSITIONING` state (e.g. `Stop` then re-`SetAVTransportURI`). | `evidence/P0-14/b2_pc_benchmark.log`, `evidence/P0-14/ERRATUM.md`, `evidence/P0-13/p13_execution.log`, `evidence/P0-13/p13_results.json` | 2026-11-16 |

---

## Q05 — what was previously claimed, and why it is withdrawn

Revision 1.0 stated: *"Issuing a UPnP `Seek` near EOF or during buffering transitions returns HTTP 500 and can
latch the TV into `LG_TRANSITIONING`"*, and prescribed *"guard seek actions against EOF proximity"*.

**EOF proximity is not established as the cause.** The evidence contradicts it:

| Observation | Asset | Seek target | Distance from EOF | Result |
| :--- | :--- | :--- | :--- | :--- |
| P0-13 CFG_1 | M1, 10.0 s | `00:00:08` | **2 s** | **HTTP 200** |
| P0-13 CFG_3 | M1, 10.0 s | `00:00:08` | **2 s** | **HTTP 200** |
| P0-14, T=45 s | M8, 30.0 s | `00:00:10` | 20 s | **HTTP 200** |
| P0-14, T≈75–90 s | M8, 30.0 s | `00:00:20` | 10 s | **HTTP 500** → renderer latched |
| P0-14, T=135 s | M8, 30.0 s | `00:00:05` | 25 s | **HTTP 500** (issued while already latched) |

The two closest-to-EOF seeks in the whole evidence base **succeeded**. The failing seek was 10 s from EOF,
further out than both successes. A proximity-to-EOF rule does not fit these five data points.

**What is actually supported**:
1. Some `Seek` invocations return HTTP 500 on this renderer.
2. After such a failure the renderer can enter `LG_TRANSITIONING` and remain there indefinitely, serving no
   further data — a **latched** state, which is the operationally important part.
3. A `Seek` issued while already in `LG_TRANSITIONING` also fails, which is unsurprising and tells us nothing
   new about seeking.

**Plausible but untested hypotheses** (recorded so they are not mistaken for findings): the asset had been
restarted by the harness shortly before the failing seek and the renderer's media session may not have been
settled; the failing seek targeted a position in a *re-opened* stream rather than the original one; the
renderer may reject `Seek` during an internal buffering transition regardless of position. **None of these
is tested.** Isolating the cause requires a dedicated D13 experiment (seek `REL_TIME`, near-end, and during
`TRANSITIONING`) on a long-form asset, which has **not** been run.
