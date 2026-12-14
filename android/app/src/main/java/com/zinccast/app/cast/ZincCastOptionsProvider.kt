package com.zinccast.app.cast

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/**
 * Google Cast configuration (D-13). Uses Google's Default Media Receiver, so no custom receiver
 * app or Cast developer registration is involved. The framework's own media notification and
 * media session are off: the app's cast notification (MediaNotificationManager) and its
 * MediaSession already drive DLNA and Chromecast alike, and two notifications would conflict.
 * Referenced from the manifest (`OPTIONS_PROVIDER_CLASS_NAME`); kept by R8 through the Cast AAR consumer rule
 * (`-keep public class * implements ...OptionsProvider`).
 */
class ZincCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val mediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(null)
            .setMediaSessionEnabled(false)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(mediaOptions)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setResumeSavedSession(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
