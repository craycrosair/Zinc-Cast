package com.zinccast.app.core

/** Notices for parts whose licences ask for one. Versions as in scripts/build-native.sh and rust/Cargo.lock. */
object Licences {
    /** [parts]: what the licence covers. */
    class Entry(val parts: String, val licence: String, val text: String)

    /** Made by scripts/store_licences.py for the store version: entries of "parts", "licence" and the text, split by form feeds. */
    const val FILE = "licences.txt"

    fun parse(file: String): List<Entry> = file.split("\u000C\n").filter { it.isNotBlank() }.map { e ->
        val (parts, licence, text) = e.split("\n", limit = 3)
        Entry(parts, licence, text.trim())
    }

    val NOTICES = listOf(
        "FFmpeg 8.1.4" to
            "Sound decoding uses libavcodec, libavutil and libswresample from the FFmpeg project (ffmpeg.org), licensed under the GNU Lesser " +
            "General Public License, version 2.1 or later. They are built without the parts under the GPL or non-free licences.\n" +
            "Source: ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz. How it is built and linked: scripts/build-native.sh and " +
            "android/app/src/main/cpp in this app's source. Licence: gnu.org/licenses/old-licenses/lgpl-2.1.html",
        "adblock 0.14.0" to
            "Ad blocking uses Brave's adblock-rust, licensed under the Mozilla Public License 2.0, unchanged.\n" +
            "Source: github.com/brave/adblock-rust. Licence: mozilla.org/MPL/2.0",
        "EasyList and EasyPrivacy" to
            "The lists of what to block are by the EasyList authors (easylist.to). They are downloaded to this phone and used unchanged, " +
            "under the Creative Commons Attribution-ShareAlike 3.0 licence or later, or the GNU General Public License 3 or later.\n" +
            "Licences: creativecommons.org/licenses/by-sa/3.0 and gnu.org/licenses/gpl-3.0.html",
        "Google Cast" to "Google Cast is a trademark of Google LLC.",
    ).map { (parts, text) -> Entry(parts, "", text) }
}

/** The privacy policy of the store version. */
object PrivacyPolicy {
    const val FILE = "privacy-policy.html"

    /** The page's own part, filled in as scripts/build-release.sh does for the web page. */
    fun body(page: String, app: String, publisher: String, email: String): String {
        fun safe(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        return page.substringAfter("<body>").substringBefore("</body>")
            .replace("{{APP}}", safe(app))
            .replace("{{PUBLISHER}}", safe(publisher.ifEmpty { "[your developer name]" }))
            .replace("{{EMAIL}}", safe(email.ifEmpty { "[your support email]" }))
    }
}
