# ADR-0004: Online subtitles

**Status:** accepted by the owner on 2026-12-29 ("All six"). No new library and no new permission.

## OpenSubtitles.com, with the person's own key
- **Why:** both compared apps find subtitles from inside the player; Zinc Cast needed a file on the phone.
- **What:** `OpenSubtitles` asks the service's REST API over https: one search, then one download of the chosen file.
  Zinc Cast has no key of its own: a key inside a public app is public, and its limit would be shared by everyone.
- **Guard:** the key goes only to `api.opensubtitles.com`, also when the service answers with a detour. A download link must
  be https on the service's own domain and gets no key. Answers are limited in size, and a file goes through `SubtitleImport`.
- **Privacy:** nothing is sent before Search is pressed. The field shows the words that are sent.
- **Not done:** signing in with a name and password (more downloads per day), search by the file's fingerprint.
