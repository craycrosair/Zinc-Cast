# Zinc Cast — Settings simplification

## Inventory (every setting and option found in the previous build)

| Setting / option | Where | Existing purpose | Decision | Reason | Change |
|---|---|---|---|---|---|
| Quarter-Donut V3 Navigation | Settings | Experimental switch to show the ring instead of the tab bar | **Remove** | Quarter-Donut is now the production navigation (owner decision) | Toggle and tab bar deleted |
| Left-Handed Corner Mode | Settings | Move the trigger to the left | **Keep** (renamed "Left-handed") | Ergonomics/accessibility; part of the V3 spec | Now persisted, applied immediately, mirroring fixed |
| Reduced Motion | Settings | — (only showed a toast) | **Keep, make real** | Accessibility requirement (`04-accessibility.md`) | `ZincMotion.reduced()` = system "Remove animations" OR this setting; used by boot loader, ring, reposition, crossfades, Dock pulse |
| — | — | — | **Add** "List navigation" | Non-radial alternative for switch access / motor needs; the brief requires an accessible equivalent that isn't a gesture | Trigger opens the Go-to list |
| Default Renderer | Settings | Always showed "None selected (Auto-discover)" | **Remove** | Fake value; duplicated the Dock, which is the one place to choose a TV | Deleted |
| SSDP Discovery Window (1/3/5 s) | Settings | Choice shown in a toast, then discarded | **Remove** | Dead and an internal engineering detail | Deleted; discovery runs 6 s on open / Search again / Wi-Fi change |
| Clear Search History & Cache | Settings | Created a throw-away WebView to clear the cache only | **Keep, combine** → "Clear browsing data" | Privacy control | Clears history, cast history, cookies, site storage, form data, cache; keeps shortcuts and playlist; one confirm dialog (destructive) |
| About (version, "Rust Core", "Bridge: UniFFI (libzinc_ffi.so)", "Security: …") | Settings | App info | **Keep, trim** | Useful info only | Real version from the package; DLNA-only note; engine version on one line; internal bridge/library details removed |
| Desktop site | Browser page menu | Toggle UA | **Keep** (not in Settings) | Contextual; now persisted (it reset on every menu open) | — |
| Add bookmark | Browser page menu | Toast only | **Combine** → "Add to shortcuts" | Bookmarks and Speed Dial were the same idea; one store | Real, persisted, shown on Home and New Tab |
| Guide (XMLTV) link | Live | Collected and discarded | **Remove** | No guide parser exists; a dead field | Documented as remaining work |
| Library "Downloads" / "Playlists" tabs | Library | Listed invented items | **Remove** | No download manager or playlist store exists | Documented as remaining work |
| Live "Guide" / "Playlists" tabs | Live | Re-rendered the same list / showed the add form | **Remove** | Duplicates | Group chips (All, Favourites, playlist groups) + search instead |
| Home "Explore sources" chips | Home | Opened YouTube / Library / Live | **Remove** | Duplicated destinations (ZC-UX-028, dedupe rule) | — |
| Stall dialog (Play on phone / Retry / Cancel) | Global | Modal on stall, duplicated by the Remote's own watchdog | **Combine** | Two competing stall UIs | One snackbar → Remote notice |

## Final Settings screen

```
Settings
  NAVIGATION AND ACCESSIBILITY
    Left-handed            [switch]
    List navigation        [switch]
    Reduce motion          [switch]
  PRIVACY
    Clear browsing data    → confirm
  ABOUT
    Zinc Cast 0.3.0 — DLNA / UPnP only note — engine version
```

Five rows. Each switch row is one 64 dp target announced as a Switch with its state; the confirm
dialog is the only dialog. Settings values persist in `SharedPreferences` (`ZincPrefs`); app
backup is disabled so browsing data is never silently copied to cloud backup.

Evidence: `evidence/2026-11-18/before/02_settings.png` → `after/s1_settings.png`.
