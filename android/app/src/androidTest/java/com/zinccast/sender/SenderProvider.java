package com.zinccast.sender;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The other app's files: content://com.zinccast.sender.files/KIND/any/folder/NAME. KIND says how it
 * behaves: video (a two-minute video with its type), vague (the same without a useful type), pipe
 * (can't be skipped in), text (not a video), gone (no such file).
 */
public class SenderProvider extends ContentProvider {
    private static String kind(Uri uri) { return uri.getPathSegments().get(0); }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        return kind(uri).equals("vague") ? "application/octet-stream" : "video/mp4";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        MatrixCursor c = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        c.addRow(new Object[] {uri.getLastPathSegment()});
        return c;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String kind = kind(uri);
        if (kind.equals("gone")) throw new FileNotFoundException("gone");
        if (kind.equals("pipe")) {
            return openPipeHelper(uri, "video/mp4", null, null, (output, u, type, opts, args) -> {
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(output)) { copy(out); }
                catch (IOException ignored) { /* the reader has gone */ }
            });
        }
        return ParcelFileDescriptor.open(file(kind.equals("text")), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private synchronized File file(boolean text) throws FileNotFoundException {
        File file = new File(getContext().getCacheDir(), text ? "text" : "video");
        if (file.length() > 0) return file;
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (text) for (int i = 0; i < 2000; i++) out.write("This is not a video.\n".getBytes());
            else copy(out);
        } catch (IOException e) {
            throw new FileNotFoundException(e.toString());
        }
        return file;
    }

    private void copy(OutputStream out) throws IOException {
        try (InputStream in = getContext().getAssets().open("steps.mp4")) {
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
