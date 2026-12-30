# Zinc Cast — changelog

Versioning policy (approved 2026-11-30; DL-36 resolved 2026-12-01): SemVer in `android/version.properties`; versionCode =
MAJOR·1 000 000 + MINOR·10 000 + PATCH·100 + BUILD. BUILD by stage: a pre-release's BUILD is fixed by its name (alpha.N = N,
beta.N = 29+N, rc.N = 59+N), a final takes 90-99, so a final is always above its pre-releases. Every build that leaves this machine is recorded in `android/version-history.txt`;
codes there are unique and strictly increasing, and the build refuses a version that isn't above the last record. PATCH = fixes, MINOR = features,
MAJOR = first public release (1.0.0) and later breaking data/format changes. One entry per version.
Status words follow AGENTS.md: nothing here is device-verified unless it says so.

## Next (work branch, no app file yet)
- Upright films of the phone's camera on a DLNA TV (DL-42): the TV gets them with even picture times, never more than 40 ms from the
  real ones, and with one colour note instead of two that differ. An LG went black again and again without this. The file on the
  phone, its pictures and its sound stay as they are; wide films and Chromecasts get the file itself.

## 0.4.0-alpha.21 (build 40021, 2026-12-30, work branch; personal app file, emulators only)
Live channels that don't play no longer end the app:
- A channel that failed while the TV went on with something else had no place on the screen for its message, and the app closed
  (`reportCastFailure`). It is a short message now, the TV goes on with the channel it had, and the remote, "Last channel" and
  Next know which one that is (`TvChannels.failed`). A working channel is only ended once the new one is found to work.
- A Smooth Streaming link (`.ism`, `.isml`) closed the phone player: Media3 knows the kind, the app has no part that reads it.
  It says so and offers the next channel.
- The service that keeps a cast alive starts when the cast does, while the app is on screen. Before, a channel that took long to
  open was only given it afterwards; with the screen off by then, Android 12 and newer refuse that and the app closed.

## 0.4.0-alpha.20 (build 40020, 2026-12-30, work branch; personal app file, emulators only)
- Smaller app file with everything in it (`scripts/build-small.sh`; sizes and timings in the size report of 2026-12-29):
  native libraries are packed in the file, for 64-bit phones only unless both are asked for; the ad blocker's list of public
  suffixes is text instead of code, with the same answers; Rust is built small except where it works through a lot of data,
  FFmpeg's sound decoders are built small; pictures are lossless WebP; launcher pictures for Android 7 and older are gone;
  the table of resources has no gaps and no names; the whole file is packed again with Zopfli.
- New look, built on the existing one (round corner menu, near-black, ember orange, cards). The floating parts are glass: menu, TV bar,
  search, sheets. Three levels (`ZincGlass.Level`): a lens on Android 13+, frosted on Android 12, a plain surface on older phones, with
  "Reduce transparency", high contrast or little memory, and by itself after slow frames (`GlassBudget`). Nothing blurs a web page.
- Tap to play: a tap on a video plays it on the connected TV, else on the phone. Replacing what the TV plays offers Undo. A long press
  shows every option; Settings > "A tap plays at once" brings the sheet back.
- TV remote in a round shape: play in the middle, skips at the sides, volume or channels above and below. Turning the ring goes through a film. "More"
  holds the volume slider, mute, continue on the phone, other TV, sleep timer, language, quality and sound.
  A pause that came from the TV's own remote says so (`TvPress`), and the queue is in "More".
- TV bar: the video's picture, and previous/next while a channel plays. It stands on its own ground instead of on the list.
- Channels: previous, next, the last one and the list, from the remote (`TvChannels`). Quick presses are sent to the TV once, for the last one.
- Home: one search over the web, videos, songs and channels, "Continue watching" with pictures for phone and TV. The examples (Vimeo, Internet Archive,
  Dailymotion) are gone; the person's own shortcuts stay.
- Videos: the episodes of a series in one row. Live TV opens on favourites and channels watched lately, over all playlists.
- Subtitles and audio: up to 7 as a plain list; more of them as "Yours", then all, with a search for a language.
- Player: four named buttons (subtitles, audio, turn, more); speed, A-B and mute show while they are on. Brightness, volume, lock and picture size are behind "More".
- TV remote: Play, Pause and a skip show at once and are taken back if the TV refuses. A command never waits for a status question.
  Several quick skips become one, and a skip a TV refuses because it is loading is asked again until it can. While the app is in
  front the TV is asked once a second, so what its own remote does shows within about a second also without events.
- TV: website videos and channels are loaded ahead of the TV (32 MB at most), and what was just played is kept for a skip back. A
  proxied file goes on where the site hung up. A TV that is paused for up to 45 minutes keeps its connection to a film.
- TV in the background: the phone's processor and Wi-Fi stay awake while a TV plays from it, and may sleep after 15 minutes of
  pause. A TV that stops answering gets 15 minutes instead of one. After the app was swiped away, the buttons in the notification,
  the next video of a queue (its sound converted if needed) and the sleep timer go on (`TvAlone`, DLNA TVs). With battery use set
  to "Restricted", the app says once that Android will stop it, and opens the setting.
- A cast that a TV refuses at once no longer can end the app: Android does that when the service that keeps casting alive is stopped
  before it has begun.
- Android 13 and later: the TV's controls in the notifications and on the lock screen have a "Stop casting" button too.
- After a short Wi-Fi drop the phone answers the TV again at the same address (`net/door.rs`). Android had closed the app's listening
  socket with the connection; nothing reached the TV any more until the next cast, and one processor core ran at full load meanwhile.
- Preview while dragging: every picture is kept, so the nearest one shows at once and the exact one follows. Of a video on the phone,
  pictures from all over the film are fetched as soon as the controls or the TV remote are open.
- Background sound and music: a stop that Android's own media controls send by themselves while something plays is ignored.
- Background sound: a phone that is too busy to let go of the picture within 2 seconds of Home no longer ends the sound (DL-41). Media3
  stops the player then; it goes on at once from the same place, and on Android 15 asks for the sound until it may have it.
- The music bar at the bottom shows only while music plays or loads (`MusicBarRule`). After a pause it stays 8 seconds, so that a
  short interruption doesn't make it come and go. A paused song, or the one from last time, waits at the top of the Music screen.
- Player: a skip lands on a full picture up to 1.5 seconds away if there is one, because that shows at once; A-B repeat stays exact.
  A web video keeps the last 25 seconds, so a skip back loads nothing.
- The memory of a video says whether it was watched to the end (`ItemMemory.finished`), so "Continue watching" can tell it
  from one that was only opened. What was remembered before stays.
- Casting: a video no longer stops by itself on the TV a few seconds after it starts. Android's own media controls sent a
  "stop" that nobody had asked for (seen on Android 15); it is ignored now. Stop in the notification and the app works as before.
- Every video is remembered in one place (`PlaybackMemory`), whether it plays on the phone or on a TV: where it stopped, its sound and
  its subtitles with their timing. Saved every 5 seconds while it plays, for the last 1,000 videos. Opened again, a video that was left
  in the middle (30 seconds or more in) asks "Resume from 12:34" or "Start over". The next video of a folder or queue asks nothing: it goes on where it was
  left and says so. "Continue watching", going from phone to TV or back, and Undo go on without a question. A video seen to the end starts
  again with the same sound and subtitles. Live channels have no place. "Clear browsing data" forgets all of it.
- A file from another app is recognised by its name and size, a website's video by its link without the parts that expire.
- TV remote: "Subtitles" and "Audio" for what plays on the TV (ADR-0006). Subtitles: off, the ones inside an MKV or MP4 from this
  phone, added files, a file from the phone, the online search, and timing. Audio: the film's sounds by language and format, shown when there are two or more. A change
  goes on from the same place; a TV that refuses it gets back what it played. An LG TV is told to show the subtitles it was given.
- TV: a film goes out with the sound and subtitles last chosen for it on the phone, or in the language chosen last.
- TV: the subtitle file chosen for a video goes along to a DLNA TV, as SRT and named in the ways LG and Samsung TVs look for, with
  the person's timing. No TV says whether it shows it; some can't. A file that a TV refuses is left out and the video still plays.
- TV: before a phone film whose sound most TVs play as silence (DTS, DTS-HD, TrueHD) goes to a TV, the app asks. On a DLNA TV it can
  convert the sound to AAC stereo on the phone while the film plays; the picture is passed on as it is (ADR-0005). The answer is
  kept for that TV and can be changed from the remote. Chromecast: the warning only.
- TV: the language and picture quality of a website video on a DLNA TV can be chosen, on the page's video sheet and from the
  remote. The language chosen last is used for the next video that has it.
- Videos: a folder plays through from any of its videos, on the phone or the TV, in the order a person would read the names
  (episode 2 before episode 10). A queue that would be replaced is asked about first. A line on a video's picture shows how
  far it was watched, here or on a TV.
- Player: a finger held on the picture plays at twice the speed until it lifts. The volume goes above the phone's own full
  volume, up to twice as loud (6 dB, Android's loudness effect).
- Player: "Search online" in the subtitle menu looks on OpenSubtitles.com with the person's own key (Settings › Player). The words
  are taken from the file's name, can be changed, and leave the phone only with a press of Search (ADR-0004).
- "Open with": Android offers Zinc Cast when another app opens a video or a video stream (`OpenVideoActivity`). It plays at once
  in the phone player, in the other app's task, so Back returns there; the player has Cast. Files with a vague type are taken by
  their name. Opening never casts by itself (DL-20). A file that can't be read or isn't a video says so, without words about channels.
- Start: no empty dark screen before the loading animation. Android 12+ plays the animation's opening in its own start
  window and the loader goes on from the same frame; Android 8 to 11 show the finished mark, which then starts to move.
  In the Light appearance the start window was light before the dark loader; it has the loader's ground now.
- Speed: `scripts/build-app.sh` makes an optimized version for the owner's phone (`assemblePersonal`: shrunk, not
  debuggable, with a start-up profile, installs over a debug build). The engine and the animation load while the first
  screen is built, and the engine is compiled as one piece. Video thumbnails stop loading when they scroll away, the TV's
  clock runs only while something plays there, and long web pages are searched for videos with far less work.
- TV: a video from a website shows its full length on a DLNA TV and can be skipped (10 seconds, the time bar, any place),
  paused for as long as you like and resumed. The phone gives the TV a new stream from the chosen place, so each skip takes
  a moment. The remote's time runs with the picture between the TV's answers, and a skip shows at once.
- TV: more kinds of website stream go to a DLNA TV: fMP4/CMAF, sound in a separate track, byte ranges, and plain AES-128
  whose key the site hands out openly. Nothing is re-encoded. DRM, SAMPLE-AES, AV1 and VP9 stay refused.
- TV: a phone file is described by what its first bytes say it is, under the name the TV itself lists for that type.
- Preview picture while dragging the time bar, in the player and in the TV remote (a second, silent player on the phone).
- TV: the TV used last is connected again when the app finds it (nothing is cast by that); a TV that stops answering is
  asked again for ten minutes; the phone's volume buttons change the TV's volume while something plays there.
- TV: a queue goes on with its next item, the remote has Next and a sleep timer.
- Share menu: a link or a video, song or picture from another app opens in Zinc Cast. Nothing is cast without a tap.
- Browser: the video sheet judges a source by the connected device (Chromecast or DLNA TV), and offers the page's own
  subtitle files for this phone and for a Chromecast.
- Browser: Back steps through each tab's own history, then to the page that opened the tab, the start page and Home, also
  after a theme change, a restart, a crashed page or while a page loads. Stop shows from the moment a page is asked for.
- Player: double-tap seek interval (5, 10, 15, 30 or 60 seconds, default 10) in Settings and in the player's menu; works
  with the controls shown or hidden. One orange ring while the video buffers, no text over the picture; the slow-server
  explanation moved to Media info. Fixes for background sound, recovery of a paused video, A-B repeat and subtitle folders.
- Player: the picture reaches every edge. Fill, Stretch, 16:9, 4:3 and the zoom were cut off at the unscaled picture, which left
  black along the bottom; the controls had a second dark band there; before Android 15 the window stopped at a camera cutout and
  the bars were painted over the picture; Android's own strip behind three navigation buttons is off. The controls keep clear
  of bars and cutouts.
- Browser: Back right after asking for a page stays on the page on screen, without a loading sign that never ends. Back right
  after a page has failed to load goes to the page before it, not to the start page.
- Chromecast remote: the Chromecast's own volume and mute, standby, and commands that can't reach another session.
- DLNA: the remote shows the TV's own volume and mute and follows them, also when they change on the TV; a TV without a mute
  control has no mute button. The engine listens to TV events and polls only as often as the state needs.
- Subtitle files: the one chosen in the player goes to a Chromecast with a video stored on the phone, with its timing
  offset. A DLNA TV can't get one, and the app says so.
- Live TV: a refresh with no changes updates "Updated"; Resume on TV finds a channel's headers after a restart; files
  imported by an old version ask to be imported again when channels need it.
- Photos: the last row scrolls clear of the Dock in landscape; a slow cloud photo no longer holds up the others.
- Clear history: a failed clear brings the history back for good.
- Sound: Dolby Digital, Dolby Digital Plus, TrueHD, DTS, MP2 and ALAC play on phones without decoders for them (FFmpeg 8.1.4, sound
  only). Streams whose list names only the picture have their sound; broadcasts without clean restart pictures show their picture.
- http streams play in the built-in player; everything else in the app still refuses http. A channel's reason for not playing names
  copy protection, a country limit and a dead link apart.
- Browser: ads and trackers are blocked with Brave's engine and the EasyList and EasyPrivacy lists. Switch in Settings, one site at a
  time in the page's menu. Videos are never blocked or hidden from detection.
- Live TV: what is on now and next, for playlists with a TV guide or with a guide link you add.
- Settings: save and restore a backup of playlists, favourites, shortcuts, recent casts, positions and settings; licence notices.
- `scripts/build-app.sh` builds the debug app from nothing on Kali, Debian or Ubuntu.
- Tested on an emulator and on the host, not on a phone or a TV.

## 0.4.0-alpha.1 (versionCode 40001; first LDPlayer test build, debug only)
- Chromecast casting alongside DLNA/UPnP (Google Cast Sender SDK): remote links, Live TV, and files on this phone
  (Videos, Music, Photos, TV slideshow). Host-tested; not run on a Cast device.
- Casting reliability: a phone file's share ends only when the cast that created it is done; replay and Undo after a
  share ended re-share the file; a failed DLNA cast of a phone file ends its share.
- Security: only the in-app player can hand a cast to the main screen; browser video reports are bound to the frame
  that sent them and size-limited; HLS playlists capped at 8 MiB; Gradle repository content filters; merged-manifest
  permission check.
- Memory: caches give memory back under pressure; photo cast copies use the one-at-a-time decode gate and are
  deleted once the TV has them.
- Browser: clearing browsing data can no longer leave the browser locked; open tabs survive two quick rotations.
- Videos: files without a folder are labelled "No folder"; auto-refresh waits at most 3 s during bursts of changes.
- Debug builds are `com.zinccast.app.debug` with a `-debug` version suffix.
- Live TV channels that need request headers (User-Agent, Referer, Origin) play on the phone and on DLNA TVs (the phone
  passes them on); a Chromecast refuses them with a message. Phone files are handed to the engine without a descriptor leak.
- DLNA volume follows the TV's own volume range.
- Version ledger and stage ranges (DL-36); Rust toolchain pinned to 1.100.0; OpenSSL/native-tls banned in cargo-deny.
- Removed unused code and resources (old M3U parser, unused screen, 20 icons, 51 colour/size tokens).

## 0.3.0 (versionCode 2)
- State before the versioning policy (Phases 0–2, WP-1…WP-11, Batches A Music and B Photos).
