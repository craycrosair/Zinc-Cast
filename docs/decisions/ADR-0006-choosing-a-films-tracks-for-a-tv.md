# ADR-0006: Choosing a film's sound and subtitles for a TV

**Status:** built on 2026-12-29 at the owner's request (subtitles and audio on the remote). No new library, permission or bindings.

## Problem
DLNA has no command for "the second sound" or "the Spanish subtitles". The owner's TV (LG 43NANO79TND) lists its commands in
`phase0/fixtures/lg-43nano79tnd/scpd-rc.xml`: `X_SetSubtitle` with ON and OFF, and nothing for sound. Which sound an LG plays by
itself follows no clear rule in owners' reports (lgwebos.com threads 1569 and 1496, 2014 to 2020).

## Decision
- **The phone decides, by handing on the same file with a few bytes changed** (`FilmTracks`, `PatchedFile`): every other sound becomes a
  kind of track that players pass over. Same length, same places, so skipping works as before; nothing is converted or stored, and
  surround sound stays. Matroska: the track type becomes "control" and the format name one nobody knows (players on Media3 only look at that). MP4: the track's box becomes free space.
- **Subtitles inside the film go along as an SRT file**, the way an added file does, because that is what TVs are known to look for. The
  chosen ones also stay in the film as a second way, unless their timing was changed.
- **An LG is told `X_SetSubtitle ON`** once the video plays, if it was given subtitles.
- **Untouched as long as nobody chose.** The choices are the ones the phone's player remembers, so both agree.
- **A change starts the video anew from the same place.** A TV that refuses it, or stops, gets back what it played.

## Alternatives not taken
- Removing a Matroska track's entry: the film's data then names a track that doesn't exist, and FFmpeg drops the rest of the block
  group there (tried on 2026-12-29: 10 of 480 pictures were left).
- Changing the bytes in the Rust server: cleaner, but it needs new bindings. `ProxyFileDescriptor` (Android 8 and up) does it in Kotlin.
- Writing a copy with one sound: minutes and gigabytes.
- `X_SetSubtitle OFF` instead of a reload: needs new bindings; offered to the owner as a later step.
