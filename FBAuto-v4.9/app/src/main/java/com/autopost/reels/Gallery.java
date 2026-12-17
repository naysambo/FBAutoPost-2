package com.autopost.reels;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * The composer route (the fallback when sharing a file into Facebook lands on an unusable screen) posts the item
 * picked from Facebook's own gallery ("What's on your mind?" → Photo/video). So before that route, the item is copied into the phone's gallery (Pictures/ or Movies/"FB Auto") as the
 * NEWEST item — it is then the first one in Facebook's gallery. The copy is removed again later.
 * Needs Android 10 or newer (no storage permission is needed there for the app's own gallery items).
 */
final class Gallery {
    private Gallery() {
    }

    static final String FOLDER = "FB Auto";
    private static final long KEEP_MS = 30 * 60_000L;   // Facebook may still be uploading from the copy

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    static boolean isVideo(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov|m4v|3gp|webm|mkv)$");
    }

    private static String mime(String name, boolean video) {
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return m != null ? m : video ? "video/mp4" : "image/jpeg";
    }

    /** Copies the item into the gallery. Returns the new gallery Uri, or throws with a short reason. */
    static Uri publish(Context c, Folder.Video v) throws Exception {
        if (!supported()) throw new Exception("needs Android 10 or newer");
        boolean video = isVideo(v.name);
        ContentResolver cr = c.getContentResolver();
        Uri collection = video ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        long now = System.currentTimeMillis();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fbla_" + now + "_" + v.name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime(v.name, video));
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? "Movies/" : "Pictures/") + FOLDER);
        cv.put(MediaStore.MediaColumns.DATE_TAKEN, now);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri out = cr.insert(collection, cv);
        if (out == null) throw new Exception("the gallery refused the file");
        try (InputStream in = open(c, v); OutputStream os = cr.openOutputStream(out)) {
            if (in == null || os == null) throw new Exception("couldn't read " + v.name);
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (Exception e) {
            cr.delete(out, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(out, done, null, null);
        remember(c, out, now);
        return out;
    }

    private static InputStream open(Context c, Folder.Video v) throws Exception {
        if (v.uri.startsWith("/")) return new FileInputStream(v.uri);
        return c.getContentResolver().openInputStream(Uri.parse(v.uri));
    }

    // ---------- removing the copies later ----------

    private static synchronized void remember(Context c, Uri u, long at) {
        try {
            JSONArray a = new JSONArray(c.getSharedPreferences("gallery", Context.MODE_PRIVATE).getString("copies", "[]"));
            a.put(new JSONObject().put("u", u.toString()).put("t", at));
            c.getSharedPreferences("gallery", Context.MODE_PRIVATE).edit().putString("copies", a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Removes gallery copies older than 30 minutes (or all of them with {@code all}). Returns how many. */
    static synchronized int cleanup(Context c, boolean all) {
        int removed = 0;
        try {
            JSONArray a = new JSONArray(c.getSharedPreferences("gallery", Context.MODE_PRIVATE).getString("copies", "[]"));
            JSONArray keep = new JSONArray();
            long now = System.currentTimeMillis();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (all || now - o.getLong("t") > KEEP_MS) {
                    try {
                        c.getContentResolver().delete(Uri.parse(o.getString("u")), null, null);
                        removed++;
                    } catch (Exception ignored) {
                    }
                } else {
                    keep.put(o);
                }
            }
            c.getSharedPreferences("gallery", Context.MODE_PRIVATE).edit().putString("copies", keep.toString()).apply();
        } catch (Exception ignored) {
        }
        return removed;
    }

    /** Removes one copy now (the item never reached Facebook). */
    static synchronized void removeNow(Context c, Uri u) {
        if (u == null) return;
        try {
            c.getContentResolver().delete(u, null, null);
        } catch (Exception ignored) {
        }
        try {
            JSONArray a = new JSONArray(c.getSharedPreferences("gallery", Context.MODE_PRIVATE).getString("copies", "[]"));
            JSONArray keep = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!u.toString().equals(a.getJSONObject(i).getString("u"))) keep.put(a.get(i));
            c.getSharedPreferences("gallery", Context.MODE_PRIVATE).edit().putString("copies", keep.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}
