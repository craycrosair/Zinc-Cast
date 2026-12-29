package com.zinccast.sender;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/**
 * Another app with a video in it. Started with the extra "uri", it opens that the way chat apps and
 * file managers do. In Java: this package's own process has no Kotlin library.
 */
public class SenderActivity extends Activity {
    /** What to open in a new task once this screen can be seen: before that, Android 11 refuses it, and nobody can have tapped it. */
    private Intent waiting;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView v = new TextView(this);
        v.setText("Sender chat");
        v.setPadding(80, 300, 80, 80);
        setContentView(v);
        // Turning the screen back after a landscape video builds this one again: what waits must survive that.
        if (state == null) begin(getIntent()); else waiting = state.getParcelable("waiting");
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("waiting", waiting);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        begin(intent);
    }

    private void begin(Intent i) {
        Log.i("SenderActivity", "asked for " + i.getAction() + ", in front: " + hasWindowFocus());
        if (!hasWindowFocus() && i.getBooleanExtra("newtask", false)) waiting = i; else open(i);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        Log.i("SenderActivity", "in front: " + hasFocus + ", waiting: " + (waiting != null));
        if (!hasFocus || waiting == null) return;
        Intent i = waiting;
        waiting = null;
        open(i);
    }

    private void open(Intent i) {
        String uri = i.getStringExtra("uri");
        if (uri == null) return;
        Intent view = new Intent(Intent.ACTION_VIEW);
        // Without a type the receiver's Android asks the provider for it.
        if (i.hasExtra("type")) view.setDataAndType(Uri.parse(uri), i.getStringExtra("type"));
        else view.setData(Uri.parse(uri));
        if (i.hasExtra("title")) view.putExtra(Intent.EXTRA_TITLE, i.getStringExtra("title"));
        if (!i.getBooleanExtra("nogrant", false)) view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (i.getBooleanExtra("newtask", false)) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (i.hasExtra("to")) view.setPackage(i.getStringExtra("to"));
        startActivityForResult(view, 500);
    }
}
