# ADR-0003: Own sound decoders, http streams in the player, ad blocking

**Status:** accepted by the owner on 2026-12-23 ("Add all three"). **Scope:** exactly the three parts below. FFmpeg's video
decoders, http anywhere else, and any further library, permission or bindings change are new questions.

## 1. FFmpeg for sound
- **Why:** phones often have no decoder for Dolby Digital (AC-3, E-AC-3), TrueHD, DTS, MP2 or ALAC, so films played silently.
- **What:** FFmpeg 8.1.4, from ffmpeg.org, pinned by SHA-256 (its GPG signature was checked with the FFmpeg release key on
  2026-12-23). `scripts/build-native.sh` builds nine sound decoders, libavutil and libswresample into one separate library,
  `libzinc_audio.so`, for all four ABIs. No demuxers, no network, no video, no `--enable-gpl`, no `--enable-nonfree`.
- **How:** `SoftSoundRenderer` stands behind the phone's own decoders and gets only what they don't take; if the phone's decoder
  fails to start, `PlaybackController` hands the format over before it gives the sound up. The JNI side is `cpp/zinc_audio.c`.
- **Cost:** FFmpeg parses untrusted data in the app's process and needs updates: raise the version and the SHA-256 together.
- **Licence:** LGPL 2.1 or later. Notice in Settings › About › Licences.
- **Not covered:** MPEG-2, 10-bit H.264, Sorenson and WMV/RealVideo pictures still depend on the phone.

## 2. Unencrypted http streams, in the phone player only
- **Why:** many live channels exist only as http. The network security config refuses unencrypted traffic, and it stays as it is.
- **What:** `PlainHttp`, a small GET-only client on a plain socket. `StreamHttpDataSource` sends http there and https through the
  platform as before, and follows redirects between the two. A unit test keeps the class inside `player/`.
- **Guard:** a public stream can't lead the player to a device in the home network (`PickedStream`); only a link the person
  picked themselves may be local.
- **Risk accepted:** others on the network can see or change such a stream. Media info says "Not encrypted (http)".

## 3. Ad blocking in the Browser
- **What:** Brave's `adblock` 0.14.0 (MPL-2.0) in the Rust core, with EasyList and EasyPrivacy downloaded from easylist.to at run
  time under the network rules of playlists, looked at again every four days. On by default; switch in Settings › Privacy, one
  site at a time in the page's menu.
- **Order:** a request that may be a video is reported to video detection first and never refused, unless it comes from an ad host
  that detection itself ignores. An element that is or holds a video is never hidden. The page itself is never blocked.
- **Less than Brave does:** WebView doesn't tell what kind of thing is asked for (inferred from the Accept header and the name) and
  shows no bodies or web sockets; scriptlets, replacement files, procedural filters and CNAME checks aren't used. Until the lists
  have been downloaded once, ads show.
- **Bindings:** regenerated once for this, commit `4bb8037`, only additions.
