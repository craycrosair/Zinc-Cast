package com.zinccast.app.ui.screens

/** Notices for parts whose licences ask for one. Versions as in scripts/build-native.sh and rust/Cargo.lock. */
object Licences {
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
    )
}
