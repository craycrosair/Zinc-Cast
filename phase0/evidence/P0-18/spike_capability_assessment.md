# P0-18 — WebView Spike Capability Assessment (remediation)

**Issued**: 2026-11-16 (Phase 0 audit remediation)
**Purpose**: record, line by line, what the P0-18 artefacts actually prove. Nothing here is inferred from a
transcript; every row cites a file that exists in this workspace or in the local pub cache.

---

## 1. Artefact inventory (what exists)

| Path | What it is | Size / note |
| :--- | :--- | :--- |
| `evidence/P0-18/emulator_screenshot.png` | The **only** file in `evidence/P0-18/` prior to remediation | 395,964 B |
| `spikes/webview_620b3/lib/main.dart` | The spike app source | implements 3 tabs, interception, JS sniffer |
| `spikes/webview_620b3/pubspec.yaml` | `flutter_inappwebview: 6.2.0-beta.3`, **no `dependency_overrides`** | |
| `spikes/webview_620b3/build/app/outputs/flutter-apk/app-debug.apk` | **Debug** APK — the build artefact | no release APK exists |
| `spikes/webview_615/lib/main.dart` | **Unmodified Flutter counter template**; does not import `flutter_inappwebview` | |
| `spikes/webview_615/android/build/reports/problems/problems-report.html` | Gradle configuration-phase problems report | 131,291 B — **not** a build-failure log |
| `spikes/webview_615/` APK outputs | **None** | no `build/app/outputs` directory exists |

**Files that do not exist and must not be cited**: a 6.1.5 build-failure log; any `dumpsys meminfo` output;
any release-build log; any 5-tab memory capture.

---

## 2. What the screenshot shows

- Android status bar 9:01; a red **DEBUG** ribbon (Flutter debug build).
- App bar: `Tab 1: HTML5 Video`, with a `+` action.
- Three tab chips: **HTML5 Video** (selected), **Download Test**, **Incognito**.
- An HTML5 `<video>` element rendered **inline** inside the platform view, with native controls,
  showing `0:05 / 0:05` (playback reached the end of the clip).
- Status panel: `Tabs: 3 | Intercepted URLs: 4 | Videos: 1 | Downloads: 0`
- `Last Intercept: https://interactive-…`, `Last Video: https://interactive-…`, `Last Download: none`.

Therefore observed: a clean debug run, 3 platform-view tabs, a `<video>` element rendering inline (from a bare
`.mp4` URL — `main.dart:46` — not from a web page with an embedded video), `shouldInterceptRequest` firing
(4 URLs), document-end JS video detection firing (1 source).

**Scorecard of record** *(added after the second independent audit; identical to `decisions/P0-18.md` §2.0)*:
of the plan's 8 capability checks — **2 DEMONSTRATED** (three platform-view tabs; `shouldInterceptRequest`),
**2 PARTIAL** (inline video: no fullscreen, bare media URL; incognito: setting only), **4 NOT TESTED** (file
upload; download; document-start user script; 5 live media tabs with memory).
Therefore **not** demonstrated: any download (`Downloads: 0`), fullscreen (button present, not activated),
5 tabs, or any memory figure.

---

## 3. Source-level reading of `spikes/webview_620b3/lib/main.dart`

| Plan capability | Present in source? | Evidence in source |
| :--- | :---: | :--- |
| 3 tabs as platform views | **Yes** | `List<TabItem> _tabs = [ …3 entries… ]`, `IndexedStack`, `useHybridComposition: true` |
| Inline video (half of plan check 2) | **Partially** — tab 1 URL is a bare `.mp4`, not a page | `allowsInlineMediaPlayback: true`, `mediaPlaybackRequiresUserGesture: false` |
| Enter full screen | **No** | no `onEnterFullscreen` / `onExitFullscreen` / fullscreen setting anywhere |
| File-upload form | **No** | no upload page loaded, no upload handler |
| Download link | **Partially** | `onDownloadStartRequest` handler exists, but no URL in `_tabs` triggers a download (counter stayed 0) |
| Document-start user script | **No** | injection happens in `onLoadStop` via `evaluateJavascript` — that is document-**end**. No `UserScript(injectionTime: UserScriptInjectionTime.AT_DOCUMENT_START)` |
| `shouldInterceptRequest` logging | **Yes** | `useShouldInterceptRequest: true` and a `shouldInterceptRequest:` callback appending to `_interceptedUrls` |
| Incognito tab | **Setting only** | `InAppWebViewSettings(incognito: tab.isIncognito)`; no isolation assertion |
| 5 live media-heavy tabs | **No** | `+` can append up to 5 tabs, but no run with 5 is evidenced |
| Per-tab memory | **No** | nothing in the app or the workspace captures memory |

---

## 4. The 6.1.5 ProGuard claim — what is and is not supported

**Supported (source inspection of the local pub cache):**

```
~/.pub-cache/hosted/pub.dev/flutter_inappwebview_android-1.1.3/android/build.gradle
  44:   proguardFiles getDefaultProguardFile('proguard-android.txt'), 'proguard-rules.pro'
  48:   proguardFiles getDefaultProguardFile('proguard-android.txt'), 'proguard-rules.pro'

~/.pub-cache/hosted/pub.dev/flutter_inappwebview_android-1.2.0-beta.3/android/build.gradle
  49:   proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
  53:   proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
```

So the two plugin versions **do** differ exactly as described, and `1.1.3` **does** reference
`proguard-android.txt`.

**Not supported:** that this *causes a build failure* on this toolchain. No build of 6.1.5 was run. The claim
is a prediction from source, not an observation, and it is recorded as such. It is also untestable from the
evidence that exists for the passing arm, because that arm produced only a **debug** APK and ProGuard/R8 runs
on **release** builds.

---

## 5. Emulator version correction

`evidence/P0-03/android_network_state.txt`:

```
14: ro.build.version.release: 14
15: ro.build.version.sdk: 34
```

The LDPlayer emulator at `192.168.1.36:5555` is **Android 14 / API 34**, not Android 9 / API 28. Corrected in
`decisions/P0-18.md` and `decisions/P0-17.md`.
