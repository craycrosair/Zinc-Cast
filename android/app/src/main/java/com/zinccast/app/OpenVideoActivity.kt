package com.zinccast.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.zinccast.app.core.OpenedVideo
import com.zinccast.app.player.PlayerActivity

/**
 * Zinc Cast in Android's "Open with", for videos and streams that another app opens. Has no screen:
 * it starts the phone player inside the other app's task, so that Back returns to where the video
 * was opened. Unlike a share ([ShareActivity]) an open plays at once, but on this phone only: a cast
 * still takes a tap on Cast (DL-20). PlayerActivity itself stays closed to other apps.
 */
class OpenVideoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent?.data?.toString()
        val refusal = OpenedVideo.refusal(url, intent?.data?.authority, packageName)
        if (refusal != null) {
            Toast.makeText(applicationContext, refusal, Toast.LENGTH_LONG).show()
        } else {
            // What the other app put beside the link may not even be readable.
            val title = runCatching { intent.getStringExtra(Intent.EXTRA_TITLE) ?: intent.getStringExtra("title") }.getOrNull()
            PlayerActivity.startFromOtherApp(this, url!!, OpenedVideo.title(url, title), OpenedVideo.type(url, intent.type))
        }
        finish()
    }
}
