package com.autopost.reels;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.Locale;

/**
 * Hands one video to the Facebook app (only to apps given a one-time read grant).
 * content://com.autopost.reels.media/v/<encoded source>/<file name>
 */
public class MediaProvider extends ContentProvider {

    public static final String AUTHORITY = "com.autopost.reels.media";

    public static Uri uriFor(Folder.Video v) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("v").appendPath(v.uri).appendPath(v.name).build();
    }

    private static String source(Uri uri) throws FileNotFoundException {
        List<String> seg = uri.getPathSegments();
        if (seg.size() != 3 || !"v".equals(seg.get(0))) throw new FileNotFoundException(uri.toString());
        return seg.get(1);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String src = source(uri);
        if (src.startsWith("/")) {
            return ParcelFileDescriptor.open(new File(src), ParcelFileDescriptor.MODE_READ_ONLY);
        }
        long id = Binder.clearCallingIdentity(); // open with this app's own folder permission
        try {
            return getContext().getContentResolver().openFileDescriptor(Uri.parse(src), "r");
        } finally {
            Binder.restoreCallingIdentity(id);
        }
    }

    @Override
    public String getType(Uri uri) {
        String n = uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment().toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".heic")) return "image/heic";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        return "video/mp4";
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        long size = 0;
        try {
            String src = source(uri);
            if (src.startsWith("/")) size = new File(src).length();
        } catch (Exception ignored) {
        }
        c.addRow(new Object[]{uri.getLastPathSegment(), size > 0 ? size : null});
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
