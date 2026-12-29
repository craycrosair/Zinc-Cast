# Zinc Cast — privacy and data-safety notes (engineering input, not legal text)

**Status:** draft input for the privacy policy and the Play Console data-safety form (final text needs D-9).
**Updated:** 2026-11-30 · Batch C (Chromecast). Sources: Batch C security reviews (C1, C2, C2b), code as cited.
Everything here is host-verified or read from code; nothing was observed on a device or TV (D-11).

## What Zinc Cast itself collects
- Zinc Cast has no account, no analytics SDK and no server of its own. It sends no user data off the local network
  except what the user's chosen sources and receivers fetch (links the user opens, playlists the user adds).
- Local data (queues, cast history, settings) stays on the phone; backup/device-transfer exclusions: WP-6.
- Backup file (2026-12-23): written only when the person asks, to the place they pick. It holds playlist links as they are, which can
  carry a password; the screen says so. No browsing history and no cookies.
- Ad lists (2026-12-23): downloaded from easylist.to, which sees the phone's address and nothing else. Pages are checked on the phone.
- TV guide (2026-12-23): fetched from the link in the playlist or the person's own; that server sees the phone's address.
- OpenSubtitles (2026-12-29): only after the person adds a key of their own and presses Search. The service gets the words in the
  field, the languages, the key, the app's name and version, and the phone's address. The key is in the app's own storage, is not
  part of a backup file and is never logged. A downloaded file passes the same checks as a picked one.
- http streams (2026-12-23): others on the network can see and change them; only the phone player opens them.

## Google Cast (Chromecast, D-13)
- **SDK:** `com.google.android.gms:play-services-cast-framework` 22.3.1 (+ `androidx.mediarouter` 1.8.1). It needs
  Google Play services. It brings Google `datatransport`, which sends **Cast SDK usage logging to Google**. This is
  Google's processing under Google's terms, and is not configurable by the app. Declare it in the data-safety form
  as the SDK's own collection (to be confirmed against Google's SDK data-disclosure guidance when the form is filled).
- **Receiver:** Google's **Default Media Receiver** (`CC1AD845`), Google-hosted receiver code that runs on the TV.
  There is no custom receiver and no Cast developer account.
- **What the receiver gets:** the media URL, content type and **title**. The title has control characters removed
  and is at most 200 characters (`ChromecastMedia.cleanTitle`). Google can technically see the title and the URL,
  including a private LAN address for phone files. Whether Google logs them is **not verified**.
- **Who else sees the title:** other devices on the same network may see it in Cast media controls and in
  Google Home "now playing".

## Phone files sent to a Chromecast (Batch C2)
- **The file itself never leaves the local network.** The phone's media server (Rust core) serves the file over
  **plain HTTP**, and the TV fetches it directly from the phone. Nothing is uploaded to Google.
- **Visible on the Wi-Fi:** the file content and part of its name can be seen by anyone who can watch the Wi-Fi
  traffic (an open network, or anyone with the password). The URL is
  `http://<phone>/media/<128-bit random token>/<name>`, where `<name>` is at most 60 safe ASCII characters derived
  from the title.
- **Who can fetch it:** only the Chromecast's IPv4 address (peer allowlist). Every other request gets the same 404.
  The token is not secret on the LAN: it appears in the Cast status and in the plain-HTTP request. Someone on the
  same network who can impersonate that IP address could fetch the file. DLNA has the same exposure.
- **Allowed receivers:** private or link-local IPv4 only. Public, loopback, multicast and IPv6 receivers are refused
  (`net/policy.rs check_peer_ip`).
- **How long the link works:** until one of these happens:
  - playback of that file ends, plus about 60 s;
  - the user stops;
  - the Cast session ends;
  - the user switches to a DLNA TV;
  - another cast replaces it;
  - 12 hours pass (hard cap).

  A Wi-Fi drop that the Cast framework is resuming does not end the link.
- **Photos:** the phone sends a sanitized JPEG copy (≤ 1920 px, metadata removed) with a generic "Photo n" title.

## DLNA (for comparison)
- Same media server, token, peer allowlist and lifetime rules, also for a subtitle file that goes along with a video and for a film
  whose sound is converted (2026-12-29). Discovery is SSDP on the LAN. A DLNA TV receives the
  title in DIDL-Lite metadata over unauthenticated UPnP SOAP.

## Permissions relevant to the form
- No location, contacts, camera or microphone. Music: `READ_MEDIA_AUDIO`. Photos: Photo Picker only (D-12; never
  `READ_MEDIA_IMAGES`).
- The Cast SDK adds `ACCESS_NETWORK_STATE` and `FOREGROUND_SERVICE`, plus two non-exported components
  (`MediaIntentReceiver`, `ReconnectionService`). No dangerous permission is added.
