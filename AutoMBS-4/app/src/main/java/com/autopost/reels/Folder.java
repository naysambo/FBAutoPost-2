package com.autopost.reels;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The video folder: lists videos, picks one at random, reads captions, and moves/deletes posted files.
 * Works with a folder chosen by the user (Android's folder picker) or, for tests, a plain path.
 */
public class Folder {

    public static final String POSTED = "Posted";
    public static final long CLEANUP_DELAY_MS = 15 * 60 * 1000L;
    private static final Random RANDOM = new Random();

    public static class Video {
        public String name;      // "clip01.mp4"
        public String baseName;  // "clip01"
        public String uri;       // document Uri, or absolute path
        public String txtUri;    // same-name .txt, or ""
        public transient String captionSource = ""; // for the Log: where the caption came from
    }

    private static boolean isPath(String folder) {
        return folder.startsWith("/");
    }

    private static boolean isVideo(String name, String mime) {
        if (mime != null && mime.startsWith("video/")) return true;
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov|m4v|3gp|webm|mkv)$");
    }

    private static boolean isImage(String name, String mime) {
        if (mime != null && mime.startsWith("image/")) return true;
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|png|webp|gif|heic)$");
    }

    private static boolean isTxt(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".txt");
    }

    /** Is this file a post of the given type? (Text posts: each .txt file is one post.) */
    private static boolean isItem(String type, String name, String mime) {
        if (Prefs.TEXT.equals(type)) return isTxt(name);
        if (Prefs.IMAGE.equals(type)) return isImage(name, mime);
        return isVideo(name, mime);
    }

    public static String base(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * The key that pairs a file with its caption .txt: case, extra spaces and invisible characters don't matter,
     * and "clip01.mp4.txt" pairs with "clip01.mp4" just like "clip01.txt" does.
     */
    static String pairKey(String base) {
        String k = Words.norm(base).replaceAll("\\s+", " ").trim();
        String low = k.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".mp4", ".mov", ".m4v", ".3gp", ".webm", ".mkv", ".jpg", ".jpeg", ".png",
                ".webp", ".gif", ".heic"}) {
            if (low.endsWith(ext)) return low.substring(0, low.length() - ext.length()).trim();
        }
        return low;
    }

    /** All reels (videos) in the folder. */
    public static List<Video> scan(Context c, String folder) {
        return scan(c, folder, Prefs.REEL);
    }

    public static List<Video> scan(Context c, Prefs.Config k) {
        return scan(c, k.folder, k.type);
    }

    /** All posts of this type in the folder (not in sub-folders such as "Posted"), with their .txt captions. */
    public static List<Video> scan(Context c, String folder, String type) {
        boolean textPosts = Prefs.TEXT.equals(type);
        List<Video> vids = new ArrayList<>();
        Map<String, String> txts = new HashMap<>();
        if (folder == null || folder.isEmpty()) return vids;
        try {
            if (isPath(folder)) {
                File[] files = new File(folder).listFiles();
                if (files == null) return vids;
                for (File f : files) {
                    if (!f.isFile()) continue;
                    String n = f.getName();
                    if (isItem(type, n, null)) {
                        vids.add(video(n, f.getAbsolutePath()));
                    } else if (!textPosts && isTxt(n)) {
                        txts.put(pairKey(base(n)), f.getAbsolutePath());
                    }
                }
            } else {
                Uri tree = Uri.parse(folder);
                Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                try (Cursor cur = c.getContentResolver().query(kids, new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
                    while (cur != null && cur.moveToNext()) {
                        String n = cur.getString(1);
                        if (n == null) continue;
                        String doc = DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0)).toString();
                        if (isItem(type, n, cur.getString(2))) {
                            vids.add(video(n, doc));
                        } else if (!textPosts && isTxt(n)) {
                            txts.put(pairKey(base(n)), doc);
                        }
                    }
                }
            }
        } catch (Exception e) {
            return vids;
        }
        for (Video v : vids) {
            String t = txts.get(pairKey(v.baseName));
            v.txtUri = t == null ? "" : t;
        }
        Collections.sort(vids, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return vids;
    }

    private static Video video(String name, String uri) {
        Video v = new Video();
        v.name = name;
        v.baseName = base(name);
        v.uri = uri;
        v.txtUri = "";
        return v;
    }

    /** Videos not posted yet. */
    public static List<Video> waiting(Context c, List<Video> all) {
        Set<String> done = Prefs.postedNames(c);
        List<Video> out = new ArrayList<>();
        for (Video v : all) if (!done.contains(v.name)) out.add(v);
        return out;
    }

    /**
     * A random video that hasn't been posted. When every video has been posted (Keep mode),
     * the list starts over so posting never stops.
     */
    public static Video pickRandom(Context c, Prefs.Config k) {
        List<Video> all = scan(c, k);
        if (all.isEmpty()) return null;
        List<Video> left = waiting(c, all);
        if (left.isEmpty()) {
            Prefs.setPostedNames(c, new java.util.HashSet<>());
            left = all;
            Poster.logLine("All videos were posted: starting over");
        }
        return left.get(RANDOM.nextInt(left.size()));
    }

    /** Caption: the .txt with the same name (if chosen and not empty), otherwise the video name. */
    public static String caption(Context c, Prefs.Config k, Video v) {
        if (Prefs.TEXT.equals(k.type)) {
            // A text post IS its .txt file.
            String t = readText(c, v.uri);
            return t.isEmpty() ? "" : Words.cleanCaption(t);
        }
        if (k.captionFromTxt && !v.txtUri.isEmpty()) {
            String t = readText(c, v.txtUri);
            if (!t.isEmpty()) {
                v.captionSource = "from " + v.baseName + ".txt";
                return Words.cleanCaption(t);
            }
            v.captionSource = "the .txt is empty — using the file name";
        } else {
            v.captionSource = k.captionFromTxt ? "no .txt found — using the file name" : "from the file name";
        }
        return Words.cleanCaption(v.baseName);
    }

    static String readText(Context c, String uri) {
        try (InputStream in = isPath(uri) ? new FileInputStream(uri) : c.getContentResolver().openInputStream(Uri.parse(uri));
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            String s = sb.toString().trim();
            if (s.startsWith("﻿")) s = s.substring(1).trim();
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- after posting ----------

    /** True if the app may move/delete files in the chosen folder. */
    public static boolean canChange(Context c, String folder) {
        if (folder.isEmpty()) return false;
        if (isPath(folder)) return new File(folder).canWrite();
        for (android.content.UriPermission up : c.getContentResolver().getPersistedUriPermissions()) {
            if (up.getUri().toString().equals(folder) && up.isWritePermission()) return true;
        }
        return false;
    }

    /** Moves or deletes the video and its .txt, as chosen. Returns true on success. */
    public static boolean afterPost(Context c, Prefs.Config k, Video v) {
        if (Prefs.KEEP.equals(k.afterPost)) return true;
        boolean ok = handle(c, k, v.uri, v.name);
        if (ok && !v.txtUri.isEmpty()) handle(c, k, v.txtUri, base(v.name) + ".txt");
        if (ok) {
            // Gone from the folder: forget the name, so a new file with the same name can be posted later.
            Set<String> s = Prefs.postedNames(c);
            s.remove(v.name);
            Prefs.setPostedNames(c, s);
            Poster.logLine(Prefs.DELETE.equals(k.afterPost) ? "🗑 Deleted " + v.name : "📦 Moved to Posted: " + v.name);
        } else {
            Poster.logLine("⚠️ Couldn't " + k.afterPost + " " + v.name
                    + (canChange(c, k.folder) ? "" : " — choose the folder again to allow changes"));
        }
        return ok;
    }

    private static boolean handle(Context c, Prefs.Config k, String uri, String name) {
        try {
            if (isPath(uri)) {
                File f = new File(uri);
                if (Prefs.DELETE.equals(k.afterPost)) return f.delete();
                File dir = new File(k.folder, POSTED);
                dir.mkdirs();
                File to = new File(dir, f.getName());
                for (int i = 1; to.exists(); i++) to = new File(dir, base(f.getName()) + " (" + i + ")" + f.getName().substring(base(f.getName()).length()));
                return f.renameTo(to);
            }
            ContentResolver cr = c.getContentResolver();
            Uri doc = Uri.parse(uri);
            if (Prefs.DELETE.equals(k.afterPost)) return DocumentsContract.deleteDocument(cr, doc);
            Uri tree = Uri.parse(k.folder);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            Uri posted = postedDir(c, tree, parent);
            if (posted == null) return false;
            try {
                if (DocumentsContract.moveDocument(cr, doc, parent, posted) != null) return true;
            } catch (Exception ignored) {
                // Some storage can't move: copy, then delete.
            }
            Uri out = DocumentsContract.createDocument(cr, posted, "application/octet-stream", name);
            if (out == null) return false;
            try (InputStream in = cr.openInputStream(doc); OutputStream os = cr.openOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            return DocumentsContract.deleteDocument(cr, doc);
        } catch (Exception e) {
            return false;
        }
    }

    private static Uri postedDir(Context c, Uri tree, Uri parent) throws Exception {
        ContentResolver cr = c.getContentResolver();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor cur = cr.query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                if (POSTED.equals(cur.getString(1)) && DocumentsContract.Document.MIME_TYPE_DIR.equals(cur.getString(2))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0));
                }
            }
        }
        return DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, POSTED);
    }

    // ---------- delayed move/delete (upload not confirmed by a notification) ----------

    public static void queueCleanup(Context c, Video v) {
        try {
            JSONArray a = Prefs.pendingCleanup(c);
            JSONObject o = new JSONObject();
            o.put("name", v.name);
            o.put("uri", v.uri);
            o.put("txt", v.txtUri);
            o.put("at", System.currentTimeMillis() + CLEANUP_DELAY_MS);
            a.put(o);
            Prefs.setPendingCleanup(c, a);
        } catch (Exception ignored) {
        }
    }

    /** Runs move/delete for files whose 15-minute wait is over. Safe to call often. */
    public static synchronized void runPendingCleanup(Context c) {
        JSONArray a = Prefs.pendingCleanup(c);
        if (a.length() == 0) return;
        Prefs.Config k = Prefs.load(c);
        JSONArray keep = new JSONArray();
        long now = System.currentTimeMillis();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (o.optLong("at") > now) {
                keep.put(o);
                continue;
            }
            Video v = video(o.optString("name"), o.optString("uri"));
            v.txtUri = o.optString("txt");
            afterPost(c, k, v);
        }
        Prefs.setPendingCleanup(c, keep);
    }

    /** Copies a video/photo into the phone's gallery (Movies or Pictures / DR Auto MBS) as its newest item. */
    static Uri copyToGallery(Context c, Video v, boolean isVideo) throws Exception {
        android.content.ContentValues cv = new android.content.ContentValues();
        cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "drmbs_" + System.currentTimeMillis() + "_" + v.name);
        String low = v.name.toLowerCase(Locale.ROOT);
        String mime = isVideo ? (low.endsWith(".mov") ? "video/quicktime" : low.endsWith(".webm") ? "video/webm"
                : low.endsWith(".3gp") ? "video/3gpp" : low.endsWith(".mkv") ? "video/x-matroska" : "video/mp4")
                : (low.endsWith(".png") ? "image/png" : low.endsWith(".webp") ? "image/webp" : low.endsWith(".gif")
                ? "image/gif" : low.endsWith(".heic") ? "image/heic" : "image/jpeg");
        cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
        long nowSec = System.currentTimeMillis() / 1000;
        cv.put(android.provider.MediaStore.MediaColumns.DATE_ADDED, nowSec);
        cv.put(android.provider.MediaStore.MediaColumns.DATE_MODIFIED, nowSec);
        Uri coll;
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, (isVideo ? "Movies" : "Pictures") + "/DR Auto MBS");
            cv.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
            coll = isVideo ? android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
        } else {
            coll = isVideo ? android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        }
        Uri out = c.getContentResolver().insert(coll, cv);
        if (out == null) throw new Exception("the gallery refused the file");
        try (InputStream in = isPath(v.uri) ? new FileInputStream(v.uri) : c.getContentResolver().openInputStream(Uri.parse(v.uri));
             java.io.OutputStream os = c.getContentResolver().openOutputStream(out)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.content.ContentValues done = new android.content.ContentValues();
            done.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
            c.getContentResolver().update(out, done, null, null);
        }
        return out;
    }
}
