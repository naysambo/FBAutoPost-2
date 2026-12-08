package com.facebook.katana;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * Test-only: content://com.facebook.katana.fakerecords returns one row:
 * posts (JSON array), upload status, retry count. Delete clears everything.
 */
public class RecordProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{"posts", "upload", "retries", "overlayTaps", "feedShareTaps"});
        c.addRow(new Object[]{
                FakeFb.prefs(getContext()).getString("posts", "[]"),
                FakeFb.prefs(getContext()).getString("upload", ""),
                FakeFb.prefs(getContext()).getInt("retries", 0),
                FakeFb.prefs(getContext()).getInt("overlayTaps", 0),
                FakeFb.prefs(getContext()).getInt("feedShareTaps", 0)});
        return c;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        String dash = FakeFb.prefs(getContext()).getString("dashName", null);
        FakeFb.prefs(getContext()).edit().clear().commit();
        if (dash != null) FakeFb.prefs(getContext()).edit().putString("dashName", dash).commit();
        return 1;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        return null;
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        // Test switch: what the menu calls the dashboard ("Creator Dashboard" or "Professional dashboard").
        if (v != null && v.containsKey("dashName")) {
            FakeFb.prefs(getContext()).edit().putString("dashName", v.getAsString("dashName")).commit();
            return 1;
        }
        // Test switch: sharing a file into Facebook opens a dead-end screen (caption box only, no Post/Next).
        if (v != null && v.containsKey("deadEndShare")) {
            FakeFb.prefs(getContext()).edit().putBoolean("deadEndShare", v.getAsBoolean("deadEndShare")).commit();
            return 1;
        }
        // Test switch: start with Facebook acting as one of your Pages.
        if (v != null && v.containsKey("profile")) {
            FakeFb.prefs(getContext()).edit().putString("profile", v.getAsString("profile")).commit();
            return 1;
        }
        return 0;
    }
}
