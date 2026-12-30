# Zinc Cast on iPhone: every Android feature, and what Apple allows

30 December 2026, against Android 0.4.0-alpha.20. This replaces section 4 of `IOS_DEVELOPMENT_PLAN.md`, which is older than most features.
**Same** = the person sees no difference. **Close** = it works, with the difference named. **No** = Apple gives apps no way.
"Shown" in the last column means that it ran in a simulator (see `IOS_PROGRESS.md`); nothing here was tried on an iPhone or a real TV.

## Casting to the TV

| Android feature | iPhone | How, and what differs | Source |
|---|---|---|---|
| Find DLNA TVs by itself | Close | The usual search is multicast, which needs an entitlement that Apple grants on request [1][2]. The app asks each address of the Wi-Fi one by one instead (unicast, allowed without it [1]), and first the TVs that announce themselves by Bonjour. A TV that ignores such a question has to be added by its address. | 1, 2 |
| Add a TV by address | Same | The core's `add_renderer` | |
| Remember the TV, connect again | Same | | |
| Phone video, song or photo to the TV | Same | The core's own server on the phone. The first time, iOS asks for access to the local network [1]. | 1 |
| Go on with another app in front or the screen locked | Close | iOS suspends an app shortly after it leaves the screen [3]. An app that plays sound isn't suspended, and its network works on [4]. So the app plays silence while the TV plays from the phone. Swiping the app away ends it: iOS ends the app at once [3]. Apple's review rules forbid this use in the App Store; for a copy of one's own no review takes place. | 3, 4 |
| After the app is swiped away, the film goes on | No | iOS ends the app and everything it serves [3]. A website video that the TV loads by itself goes on. | 3 |
| Website videos and channels to the TV | Same | The core's relay, with the same limits | |
| Round remote, volume, mute, skip, turn to seek | Same | | |
| Phone's volume buttons change the TV's volume | Close | iOS has no call for the buttons. The app can see the phone's volume change and pass it on while it is open or playing its silence. | |
| Controls on the lock screen | Same | Now Playing and remote commands | |
| Subtitles and sound chosen from the remote, timing | Same | Core and the same reading of MKV and MP4 | |
| Converted sound for DTS and TrueHD | Close | Needs FFmpeg's sound decoders, as on Android | |
| Next item, sleep timer, channels, Undo | Same | | |
| Chromecast | Close | Google's Cast library for iPhone (iOS 16+) [5], or the open protocol written by us. Finding them by Bonjour needs no entitlement. | 5 |
| (New) AirPlay | More than Android | AirPlay is part of the iPhone's player. A spec site lists AirPlay 2 for the owner's TV series (43NANO79TND) [6]; not confirmed on the TV. It goes on with the screen locked. | 6 |

## Player on the phone

| Android feature | iPhone | How, and what differs | Source |
|---|---|---|---|
| MP4, MOV, M4V, HLS | Same | AVPlayer | |
| MKV | Close | AVPlayer can't open it. The app repacks the film into pieces AVPlayer takes, while it plays; the picture isn't re-encoded. | 7 |
| WebM, AVI, MPEG-DASH | Close to no | WebM isn't opened by AVPlayer [7]; VP9 and AV1 have a decoder only on some iPhones. AVI and DASH: on the TV only, at first. | 7 |
| Dolby Digital, Dolby Digital Plus | Same | Apple's own decoder | |
| DTS, TrueHD | Close | Only with FFmpeg's decoders | |
| http streams | Same | An exception for the player alone; the Browser stays https only [8] | 8 |
| Channels sent as a bare transport stream | Close | AVPlayer plays them only inside HLS; the app has to wrap them | |
| Gestures, speed, hold for 2x, A-B, picture size, zoom, lock | Same | | |
| Brightness and volume by finger | Same | | |
| Louder than full | Close | Files only, not channels | |
| Subtitles: files, inside MKV and MP4, page's own, online | Same | Our own reading and drawing | |
| Picture subtitles (PGS, VobSub) | No at first | | |
| Preview while dragging | Same | Files; slower for websites | |
| Picture in picture, sound in the background | Same | | |
| Resume or start over, one memory for phone and TV | Same | | |

## Browser

| Android feature | iPhone | How, and what differs | Source |
|---|---|---|---|
| Pages, tabs, history, desktop site, shortcuts | Same | WKWebView | |
| Finding videos in a page | Close | Android sees every request a page makes. WebKit shows an app none of them [9]. The app looks from inside the page (players, fetch and XHR). Videos inside some protected frames can be missed. | 9 |
| Ad blocking with EasyList and EasyPrivacy, per site, on and off | Close | WebKit blocks by itself from a prepared list of rules [10]. Brave's library, which the core has already, can write that list. A few rule types have no counterpart. | 10 |

## Everything else

| Android feature | iPhone | How, and what differs | Source |
|---|---|---|---|
| Videos on the phone, by folder | Close | iOS has no permission for videos alone: it asks for the photo library. The app reads only videos. Folders are albums. Films in Files are chosen once, or put in the app's own folder. | |
| Music on the phone | Close | Songs as files, from a folder that is chosen once. Songs in Apple Music are protected and can't be cast. | |
| Photos and slideshow on the TV | Same | Apple's picker, no permission | |
| Live TV: playlists, groups, search, favourites, guide | Same | Core | |
| "Open with" and share from other apps | Close | "Open in Zinc Cast" for files in the share sheet. Links need a small second part of the app (a share extension). | |
| Settings, backup and restore | Same | The Android file is read too | |
| Liquid glass, round menu, loading animation | Same | Apple's own glass from iOS 26, plain blur before | |

## Installing it

| Way | Cost | What it means |
|---|---|---|
| Apple Account without membership | Free | Installed from a computer. Runs for 7 days, then it has to be installed again; at most 3 apps on the phone [11]. |
| Apple Developer Program | About $99 a year | A year without installing again, or by link through TestFlight (90 days a build). Can ask for the multicast entitlement. |

Neither lets an iPhone open a downloaded app file as Android does.

## Sources

1. https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy (tables "Local network operations" and "Multicast operations")
2. https://developer.apple.com/news/?id=0oi77447 (the request form; the simulator needs no entitlement). No Apple page read says whether a free Personal Team can have it; the design doesn't need it.
3. https://developer.apple.com/forums/thread/685525 (Apple's support: suspension, force quit)
4. https://developer.apple.com/forums/thread/729442 (Apple's support: network with an active audio session)
5. https://developers.google.com/cast/docs/release-notes
6. https://fullspecs.net/smart-tv/lg/43nano79tnd-specifications/ (not LG's own page)
7. https://developer.apple.com/forums/thread/775937 (a developer's answer, not Apple's)
8. https://developer.apple.com/documentation/bundleresources/information-property-list/nsapptransportsecurity
9. https://developer.apple.com/forums/thread/110312 and WKURLSchemeHandler, which refuses http and https
10. https://developer.apple.com/documentation/webkit/wkcontentrulelist
11. https://developer.apple.com/help/account/basics/about-your-developer-account
Rows without a number come from Apple's public frameworks as known, and are checked as each part is built.
