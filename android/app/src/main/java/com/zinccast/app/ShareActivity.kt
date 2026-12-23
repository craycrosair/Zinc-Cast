package com.zinccast.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import com.zinccast.app.core.CastIntents
import com.zinccast.app.core.SharedItem

/**
 * Zinc Cast in Android's Share menu, for links and videos. Has no screen: it hands the item to the
 * one [MainActivity] in Zinc Cast's own task. Started directly, a second main screen would live
 * inside the sharing app's task.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_SEND) startActivity(handOver(intent))
        finish()
    }

    private fun handOver(shared: Intent): Intent {
        val out = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SHARED)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(CastIntents.EXTRA_NONCE, CastIntents.nonce())
        val file = IntentCompat.getParcelableExtra(shared, Intent.EXTRA_STREAM, Uri::class.java)
            ?.takeIf { SharedItem.acceptsFile(it.scheme, it.authority, packageName) }
        if (file != null) {
            // The permission to read the file goes along, for as long as the main screen lives.
            out.clipData = ClipData.newRawUri(null, file)
            out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            out.putExtra(MainActivity.EXTRA_SHARED_FILE, file.toString())
            out.putExtra(MainActivity.EXTRA_SHARED_MIME, shared.type)
        } else {
            out.putExtra(MainActivity.EXTRA_SHARED_LINK, SharedItem.link(shared.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()))
        }
        return out
    }
}
