# Playback reliability evidence (2026-11-19)

See `docs/ZINC_CAST_PLAYBACK_RELIABILITY.md` §2 for the method.

* `device/*.jsonl`: `PlaybackMatrixTest` output. The first line is the device and its runtime
  decoders; then there is one JSON object per case or scenario. `*-baseline` is the player as it
  was at `7f77d97`; `*-production` is the shipped `PlaybackController`. Sources are redacted
  (`?…`).
* `device/invalid-run-surface-gc/`: the first run, **invalid** because the harness let its
  `SurfaceTexture` be garbage-collected. It is kept for transparency and not used in the report.
* `device/ui-test-*.txt`: `PlayerUiTest` run output and logged measurements.
* `host/`: the stage-by-stage probe (`tools/probe.py`) and the relay cast-readiness check
  (`rust/crates/zinc-core/tests/live_channels.rs`) for the Malayalam playlist.
* `screenshots/`: taken by `PlayerUiTest` on the device.
* `tools/`: the probe, the EBML inspector, the chapter writer used for `*_chapters.mkv`, and
  the summary and table generators.
