package com.zinccast.app.core

import com.zinccast.app.BuildConfig

/**
 * Which of the two apps this is: the owner's own (debug and personal builds) or the one on Google Play
 * (the release build, `android/store.properties`). Play's rules ask for the differences; each place
 * that differs asks [store]. The native libraries differ too: scripts/build-native.sh --store.
 */
object Edition {
    val store: Boolean get() = BuildConfig.STORE

    /** The app's name in every text. */
    const val NAME = BuildConfig.APP_NAME

    /** Who publishes the app, for the privacy policy. Empty in a practice build. */
    val publisher: String get() = BuildConfig.PUBLISHER
    val publisherEmail: String get() = BuildConfig.PUBLISHER_EMAIL
    val privacyPolicyUrl: String get() = BuildConfig.PRIVACY_POLICY_URL
}
