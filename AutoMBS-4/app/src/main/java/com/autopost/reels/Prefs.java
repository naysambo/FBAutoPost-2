package com.autopost.reels;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The user's choices and the app's small amount of saved state. */
public class Prefs {

    public static final String KEEP = "keep", MOVE = "move", DELETE = "delete";
    /** What to post. */
    public static final String REEL = "reel", IMAGE = "image", TEXT = "text";
    /** Text background: none, a random one, or Facebook's N-th background. */
    public static final String BG_OFF = "off", BG_RANDOM = "random", BG_NUMBER = "number";

    /** Everything the user sets on the one screen. */
    public static class Config {
        public String type = REEL;        // what to post: reel / image / text
        public String folder = "";        // the folder of the current type (SAF tree Uri, or a path in tests)
        public String folderReel = "", folderImage = "", folderText = ""; // each type keeps its own folder
        public String textBg = BG_RANDOM; // text posts: background off / random / number
        public int bgNumber = 1;          // …which one, when "number" (1 = Facebook's first background)
        public int every = 2;             // post every …
        public boolean everyHours = true; // … hours (true) or minutes (false)
        public int perDay = 5;            // reels per day
        public String startTime = "08:00";
        public boolean captionFromTxt = true; // false = use the video name
        public String afterPost = MOVE;
        public boolean running = false;   // the big Start/Stop
        public String appId = "";         // optional Facebook App ID (advanced)
        public boolean lockAfter = true;  // lock the phone again after a job the app woke it for

        /** Switches the content type, keeping each type's folder. */
        public void setType(String t) {
            storeFolder();
            type = t;
            folder = REEL.equals(t) ? folderReel : IMAGE.equals(t) ? folderImage : folderText;
        }

        void storeFolder() {
            if (REEL.equals(type)) folderReel = folder;
            else if (IMAGE.equals(type)) folderImage = folder;
            else folderText = folder;
        }

        public int everyMinutes() {
            return Math.max(1, every) * (everyHours ? 60 : 1);
        }
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("reels", Context.MODE_PRIVATE);
    }

    public static Config load(Context c) {
        SharedPreferences s = p(c);
        Config k = new Config();
        k.type = s.getString("type", REEL);
        k.folderReel = s.getString("folder", "");      // (the old single folder was the reels folder)
        k.folderImage = s.getString("folderImage", "");
        k.folderText = s.getString("folderText", "");
        k.folder = REEL.equals(k.type) ? k.folderReel : IMAGE.equals(k.type) ? k.folderImage : k.folderText;
        k.textBg = s.getString("textBg", k.textBg);
        k.bgNumber = s.getInt("bgNumber", k.bgNumber);
        k.every = s.getInt("every", k.every);
        k.everyHours = s.getBoolean("everyHours", k.everyHours);
        k.perDay = s.getInt("perDay", k.perDay);
        k.startTime = s.getString("startTime", k.startTime);
        k.captionFromTxt = s.getBoolean("captionTxt", k.captionFromTxt);
        k.afterPost = s.getString("afterPost", k.afterPost);
        k.running = s.getBoolean("running", k.running);
        k.appId = s.getString("appId", k.appId);
        k.lockAfter = s.getBoolean("lockAfter", k.lockAfter);
        return k;
    }

    public static void save(Context c, Config k) {
        p(c).edit()
                .putString("type", k.type)
                .putString("folder", stored(k, REEL))
                .putString("folderImage", stored(k, IMAGE))
                .putString("folderText", stored(k, TEXT))
                .putString("textBg", k.textBg)
                .putInt("bgNumber", k.bgNumber)
                .putInt("every", k.every)
                .putBoolean("everyHours", k.everyHours)
                .putInt("perDay", k.perDay)
                .putString("startTime", k.startTime)
                .putBoolean("captionTxt", k.captionFromTxt)
                .putString("afterPost", k.afterPost)
                .putBoolean("running", k.running)
                .putString("appId", k.appId)
                .putBoolean("lockAfter", k.lockAfter)
                .commit();
    }

    private static String stored(Config k, String t) {
        k.storeFolder();
        return REEL.equals(t) ? k.folderReel : IMAGE.equals(t) ? k.folderImage : k.folderText;
    }

    // ---------- daily schedule ----------

    /** "8:30" → 510. Returns -1 if invalid. */
    public static int parseTime(String t) {
        try {
            String[] hm = t.trim().split("[:.hH]");
            int h = Integer.parseInt(hm[0].trim());
            int m = hm.length > 1 && !hm[1].trim().isEmpty() ? Integer.parseInt(hm[1].trim()) : 0;
            return (h >= 0 && h < 24 && m >= 0 && m < 60) ? h * 60 + m : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * The posting times of one day, in minutes after midnight:
     * start, start+every, start+2·every … — at most perDay of them, and only until midnight.
     */
    public static List<Integer> slots(Config k) {
        List<Integer> out = new ArrayList<>();
        int start = parseTime(k.startTime);
        if (start < 0) return out;
        int step = k.everyMinutes();
        for (int i = 0; i < Math.max(0, k.perDay); i++) {
            int t = start + i * step;
            if (t >= 24 * 60) break;
            out.add(t);
        }
        return out;
    }

    public static String hhmm(int minutes) {
        return String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60);
    }

    // ---------- what has been posted ----------

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** All reels posted today (scheduled + Post now). */
    public static int postedToday(Context c) {
        SharedPreferences s = p(c);
        return today().equals(s.getString("countDay", "")) ? s.getInt("countToday", 0) : 0;
    }

    /** Scheduled reels posted today — only these count toward "Reels per day". */
    public static int scheduledToday(Context c) {
        SharedPreferences s = p(c);
        return today().equals(s.getString("countDay", "")) ? s.getInt("schedToday", 0) : 0;
    }

    public static Set<String> postedNames(Context c) {
        Set<String> set = new HashSet<>();
        try {
            JSONArray a = new JSONArray(p(c).getString("posted", "[]"));
            for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return set;
    }

    public static void setPostedNames(Context c, Set<String> names) {
        JSONArray a = new JSONArray();
        for (String n : names) a.put(n);
        p(c).edit().putString("posted", a.toString()).commit();
    }

    /** A reel was published: count it and remember its file name (so it isn't picked again). */
    public static synchronized void recordSuccess(Context c, String name, String note, boolean scheduled) {
        Set<String> s = postedNames(c);
        s.add(name);
        setPostedNames(c, s);
        int all = postedToday(c) + 1, sched = scheduledToday(c) + (scheduled ? 1 : 0);
        p(c).edit().putString("countDay", today()).putInt("countToday", all).putInt("schedToday", sched)
                .putInt("total", p(c).getInt("total", 0) + 1).commit();
        addRecent(c, true, name, (scheduled ? "scheduled" : "post now") + (note == null || note.isEmpty() ? "" : " · " + note));
    }

    /** Keeps a video out of the next random picks (used when it's unclear whether it was posted). */
    public static synchronized void markPicked(Context c, String name) {
        Set<String> s = postedNames(c);
        s.add(name);
        setPostedNames(c, s);
    }

    public static synchronized void unmarkPicked(Context c, String name) {
        Set<String> s = postedNames(c);
        if (s.remove(name)) setPostedNames(c, s);
    }

    /**
     * The scheduled time this moment belongs to, e.g. "2026-12-04 09:45": the latest of today's posting
     * times that has already come. "" if none has come yet today.
     */
    public static String currentSlotKey(Config k, java.util.Calendar now) {
        int m = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE);
        int best = -1;
        for (int t : slots(k)) if (t <= m) best = t;
        if (best < 0) return "";
        String day = String.format(Locale.US, "%04d-%02d-%02d", now.get(java.util.Calendar.YEAR),
                now.get(java.util.Calendar.MONTH) + 1, now.get(java.util.Calendar.DAY_OF_MONTH));
        return day + " " + hhmm(best);
    }

    public static String lastSlotDone(Context c) {
        return p(c).getString("slotDone", "");
    }

    public static void setLastSlotDone(Context c, String key) {
        p(c).edit().putString("slotDone", key).commit();
    }

    public static synchronized void recordFailure(Context c, String name, String why) {
        addRecent(c, false, name, why);
    }

    public static int total(Context c) {
        return p(c).getInt("total", 0);
    }

    private static void addRecent(Context c, boolean ok, String name, String note) {
        try {
            JSONArray old = new JSONArray(p(c).getString("recent", "[]"));
            JSONArray a = new JSONArray();
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("ok", ok);
            o.put("name", name);
            o.put("note", note == null ? "" : note);
            a.put(o);
            for (int i = 0; i < old.length() && i < 29; i++) a.put(old.get(i));
            p(c).edit().putString("recent", a.toString()).commit();
        } catch (Exception ignored) {
        }
    }

    /** Ways to hand a video to Facebook: 1 = "reel" share target, 0 = official Reels share, 2 = video share. */
    public static final int[] DEFAULT_SHARE_ORDER = {1, 0, 2};

    /** The way that worked last time first, then the others in the usual order. */
    public static int[] shareOrder(int good) {
        if (good < 0 || good > 2) return DEFAULT_SHARE_ORDER.clone();
        int[] o = new int[3];
        o[0] = good;
        int k = 1;
        for (int w : DEFAULT_SHARE_ORDER) if (w != good) o[k++] = w;
        return o;
    }

    /** Ways to clear Facebook's grey screen: 0 = switch away and back, 1 = tap the screen, 2 = Back.
     *  Default: tap first, then switch, then Back. */
    public static final int[] DEFAULT_CLEAR_ORDER = {1, 0, 2};

    /** The clearing way that worked last time first, then the others. */
    public static int[] clearOrder(int good) {
        if (good < 0 || good > 2) return DEFAULT_CLEAR_ORDER.clone();
        int[] o = new int[3];
        o[0] = good;
        int k = 1;
        for (int w : DEFAULT_CLEAR_ORDER) if (w != good) o[k++] = w;
        return o;
    }

    public static int goodClearWay(Context c) {
        return p(c).getInt("goodClear", -1);
    }

    public static void setGoodClearWay(Context c, int way) {
        p(c).edit().putInt("goodClear", way).commit();
    }

    // ---------- Facebook profiles / Pages ----------

    /** The profile or Page to post as ("" = whatever Facebook is using, no switching). */
    public static String page(Context c) {
        return p(c).getString("page", "");
    }

    public static void setPage(Context c, String name) {
        p(c).edit().putString("page", name == null ? "" : name).commit();
    }

    /** Profiles/Pages found by the last scan. */
    public static List<String> pages(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p(c).getString("pages", "[]"));
            for (int i = 0; i < a.length(); i++) if (Words.looksLikePageName(a.getString(i))) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void setPages(Context c, List<String> names) {
        JSONArray a = new JSONArray();
        for (String n : names) a.put(n);
        p(c).edit().putString("pages", a.toString()).putLong("pagesAt", System.currentTimeMillis()).commit();
    }

    public static long pagesScannedAt(Context c) {
        return p(c).getLong("pagesAt", 0);
    }

    /** The way of sharing (0, 1 or 2) that last posted successfully, or -1. */
    public static int goodShareWay(Context c) {
        return p(c).getInt("goodWay", -1);
    }

    public static void setGoodShareWay(Context c, int way) {
        p(c).edit().putInt("goodWay", way).commit();
    }

    public static JSONArray recent(Context c) {
        try {
            return new JSONArray(p(c).getString("recent", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Test helper: forget everything except the settings. */
    public static void clearState(Context c) {
        p(c).edit().remove("posted").remove("countDay").remove("countToday").remove("schedToday").remove("total")
                .remove("recent").remove("cleanup").remove("slotDone").commit();
    }

    // ---------- files waiting to be moved/deleted (when the upload couldn't be confirmed) ----------

    public static JSONArray pendingCleanup(Context c) {
        try {
            return new JSONArray(p(c).getString("cleanup", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public static void setPendingCleanup(Context c, JSONArray a) {
        p(c).edit().putString("cleanup", a.toString()).commit();
    }

    /** Your own Facebook account's name (not a Page), learned by Scan my pages. */
    static String account(Context c) {
        return c.getSharedPreferences("reels", Context.MODE_PRIVATE).getString("account", "");
    }

    static void setAccount(Context c, String name) {
        c.getSharedPreferences("reels", Context.MODE_PRIVATE).edit().putString("account", name).apply();
    }
}
