# ADR-0005: Converted sound for DLNA TVs

**Status:** accepted by the owner on 2026-12-29 ("All six"). No new library and no new permission.

## Problem
TVs have no licence for DTS or TrueHD, so such a film plays with a picture and no sound, and the TV reports no error.

## Decision
- **Ask first:** the app looks at a phone film's first sound before it goes to a TV and says what will happen.
- **Convert only the sound, while the film plays:** the app's own decoders (ADR-0003) and Android's AAC encoder work on the phone;
  the H.264 or HEVC picture is copied. The Rust core packs both into MPEG-TS and serves it like a relayed web video, so length,
  skipping and resuming work the same way.
- **The core pulls:** `ConvertedFilm.next_request()` tells the app which two seconds the TV needs next, `deliver()` answers. Rust never
  calls into the JVM (ADR-0001). At most four pieces are kept, and it all ends when the share ends.
- **Stereo AAC, 192 kbit/s:** every DLNA TV plays it. Surround sound is mixed down to it; speech in the centre goes to both sides.

## Alternatives not taken
- Converting the whole file first: minutes of waiting and gigabytes of storage.
- AC-3 output, which would keep 5.1: Android has no encoder for it, and FFmpeg's is outside the owner's yes.

## Bindings
Regenerated on 2026-12-29 for subtitles, language, quality and this. The first run's result did not build (`ConvertedFilm.close()`
clashed with the `close()` that UniFFI gives every object); the owner agreed to a second one.
