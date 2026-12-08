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

    public static final String[] TYPES = {REEL, IMAGE, TEXT};

    /** One type's own settings: its folder, whether it's on the schedule, when, caption, after posting. */
    public static class TypeCfg {
        public String folder = "";
        public boolean enabled = true;     // "Post this type on the schedule"
        public int every = 2;
        public boolean everyHours = true;
        public int perDay = 5;
        public String startTime = "08:00";
        public boolean captionFromTxt = true;
        public String afterPost = MOVE;

        TypeCfg copy() {
            TypeCfg t = new TypeCfg();
            t.folder = folder; t.enabled = enabled; t.every = every; t.everyHours = everyHours; t.perDay = perDay;
            t.startTime = startTime; t.captionFromTxt = captionFromTxt; t.afterPost = afterPost;
            return t;
        }
    }

    /**
     * Everything the user sets. Reels, Photos and Text each have their own settings ({@link #types}); the
     * plain fields below (folder, every, perDay, …) are the settings of the type shown/used right now
     * ({@link #type}) — switch with {@link #setType}, or get another type's view with {@link #ofType}.
     */
    public static class Config {
        public String type = REEL;        // the type shown (and posted by Post now): reel / image / text
        public String folder = "";        // the folder of this type (SAF tree Uri, or a path in tests)
        public boolean enabled = true;    // this type is posted by the schedule
        public String textBg = BG_RANDOM; // text posts: background off / random / number
        public int bgNumber = 1;          // …which one, when "number" (1 = Facebook's first background)
        public int every = 2;             // post every …
        public boolean everyHours = true; // … hours (true) or minutes (false)
        public int perDay = 5;            // posts per day (of this type)
        public String startTime = "08:00";
        public boolean captionFromTxt = true; // false = use the file name
        public String afterPost = MOVE;
        public boolean running = false;   // the big Start/Stop (all types)
        public String appId = "";         // optional Facebook App ID (advanced)
        public boolean lockAfter = true;  // lock the phone again after a job the app woke it for
        public final java.util.Map<String, TypeCfg> types = new java.util.HashMap<>();

        public Config() {
            for (String t : TYPES) types.put(t, new TypeCfg());
        }

        /** Shows/uses another type, keeping each type's own settings. */
        public void setType(String t) {
            store();
            type = t;
            pull();
        }

        /** The plain fields → this type's own settings. */
        void store() {
            TypeCfg t = types.get(type);
            t.folder = folder; t.enabled = enabled; t.every = every; t.everyHours = everyHours; t.perDay = perDay;
            t.startTime = startTime; t.captionFromTxt = captionFromTxt; t.afterPost = afterPost;
        }

        /** This type's own settings → the plain fields. */
        void pull() {
            TypeCfg t = types.get(type);
            folder = t.folder; enabled = t.enabled; every = t.every; everyHours = t.everyHours; perDay = t.perDay;
            startTime = t.startTime; captionFromTxt = t.captionFromTxt; afterPost = t.afterPost;
        }

        /** A copy that shows/uses type {@code t} (this one is not changed). */
        public Config ofType(String t) {
            store();
            Config k = new Config();
            for (String x : TYPES) k.types.put(x, types.get(x).copy());
            k.textBg = textBg; k.bgNumber = bgNumber; k.running = running; k.appId = appId; k.lockAfter = lockAfter;
            k.type = t;
            k.pull();
            return k;
        }

        /** Types the schedule posts: switched on and with a folder. */
        public List<String> scheduledTypes() {
            store();
            List<String> out = new ArrayList<>();
            for (String t : TYPES) if (types.get(t).enabled && !types.get(t).folder.isEmpty()) out.add(t);
            return out;
        }

        public int everyMinutes() {
            return Math.max(1, every) * (everyHours ? 60 : 1);
        }
    }

    public static String typeName(String t) {
        return IMAGE.equals(t) ? "Photos" : TEXT.equals(t) ? "Text" : "Reels";
    }

    public static String typeEmoji(String t) {
        return IMAGE.equals(t) ? "🖼" : TEXT.equals(t) ? "📝" : "🎬";
    }

    /** Posts of one type made today (scheduled + Post now). */
    public static int postedToday(Context c, String type) {
        SharedPreferences s = p(c);
        return today().equals(s.getString("countDay", "")) ? s.getInt("today." + type, 0) : 0;
    }

    /** Posts of one type in total (counted per type since v4.8). */
    public static int total(Context c, String type) {
        return p(c).getInt("total." + type, 0);
    }

    /** "🎬 1 · 🖼 2 · 📝 0" — today's posts (or totals) of each type. */
    public static String perType(Context c, boolean totals) {
        StringBuilder b = new StringBuilder();
        for (String t : TYPES) {
            if (b.length() > 0) b.append("  ·  ");
            b.append(typeEmoji(t)).append(' ').append(totals ? total(c, t) : postedToday(c, t));
        }
        return b.toString();
    }

    /** The profile/Page Facebook is posting as (read from ☰ Menu's name card), "" if not read yet. */
    public static String pageName(Context c) {
        // Names saved before v4.3 may be the account instead of the active Page (v4.1 bug): ignore them.
        if (p(c).getInt("pageNameBy", 0) < 43) return "";
        return p(c).getString("pageName", "");
    }

    /** What to do about the profile/Page name when the app opens: "ask" (default), "always" or "never". */
    /** The posting time that already got its one extra try after the screen didn't unlock. */
    public static String wakeRetried(Context c, String type) {
        return p(c).getString("wakeRetried." + type, "");
    }

    public static void setWakeRetried(Context c, String type, String slot) {
        p(c).edit().putString("wakeRetried." + type, slot).apply();
    }

    public static String nameOnOpen(Context c) {
        return p(c).getString("nameOnOpen", "ask");
    }

    public static void setNameOnOpen(Context c, String mode) {
        p(c).edit().putString("nameOnOpen", mode).apply();
    }

    public static long pageNameAt(Context c) {
        return p(c).getLong("pageNameAt", 0);
    }

    public static void setPageName(Context c, String name) {
        p(c).edit().putString("pageName", name).putLong("pageNameAt", System.currentTimeMillis())
                .putInt("pageNameBy", 45).apply();
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("reels", Context.MODE_PRIVATE);
    }

    private static String folderKey(String t) {
        return IMAGE.equals(t) ? "folderImage" : TEXT.equals(t) ? "folderText" : "folder";  // "folder" = old reels key
    }

    public static Config load(Context c) {
        SharedPreferences s = p(c);
        Config k = new Config();
        k.type = s.getString("type", REEL);
        // Before v2.3 there was one schedule/caption/after-posting for all types: it is the default for each.
        int every = s.getInt("every", 2), perDay = s.getInt("perDay", 5);
        boolean hours = s.getBoolean("everyHours", true), txt = s.getBoolean("captionTxt", true);
        String start = s.getString("startTime", "08:00"), after = s.getString("afterPost", MOVE);
        for (String t : TYPES) {
            TypeCfg x = k.types.get(t);
            x.folder = s.getString(folderKey(t), "");
            x.enabled = s.getBoolean(t + ".enabled", true);
            x.every = s.getInt(t + ".every", every);
            x.everyHours = s.getBoolean(t + ".everyHours", hours);
            x.perDay = s.getInt(t + ".perDay", perDay);
            x.startTime = s.getString(t + ".startTime", start);
            x.captionFromTxt = s.getBoolean(t + ".captionTxt", txt);
            x.afterPost = s.getString(t + ".afterPost", after);
        }
        k.pull();
        k.textBg = s.getString("textBg", k.textBg);
        k.bgNumber = s.getInt("bgNumber", k.bgNumber);
        k.running = s.getBoolean("running", k.running);
        k.appId = s.getString("appId", k.appId);
        k.lockAfter = s.getBoolean("lockAfter", k.lockAfter);
        return k;
    }

    public static void save(Context c, Config k) {
        k.store();
        // A type whose When-to-post changed starts today's scheduled count again, so every time shown under
        // "Every day at" really posts (posts made under the old plan don't use up the new plan's posts).
        SharedPreferences old = p(c);
        List<String> changed = new ArrayList<>();
        for (String t : TYPES) {
            TypeCfg x = k.types.get(t);
            if (!old.contains(t + ".every")) continue;                       // first save: nothing to compare
            boolean same = old.getInt(t + ".every", x.every) == x.every
                    && old.getBoolean(t + ".everyHours", x.everyHours) == x.everyHours
                    && old.getInt(t + ".perDay", x.perDay) == x.perDay
                    && String.valueOf(old.getString(t + ".startTime", x.startTime)).equals(x.startTime);
            if (!same && scheduledToday(c, t) > 0) changed.add(t);
        }
        SharedPreferences.Editor e = p(c).edit()
                .putString("type", k.type)
                .putString("textBg", k.textBg)
                .putInt("bgNumber", k.bgNumber)
                .putBoolean("running", k.running)
                .putString("appId", k.appId)
                .putBoolean("lockAfter", k.lockAfter);
        for (String t : TYPES) {
            TypeCfg x = k.types.get(t);
            e.putString(folderKey(t), x.folder)
                    .putBoolean(t + ".enabled", x.enabled)
                    .putInt(t + ".every", x.every)
                    .putBoolean(t + ".everyHours", x.everyHours)
                    .putInt(t + ".perDay", x.perDay)
                    .putString(t + ".startTime", x.startTime)
                    .putBoolean(t + ".captionTxt", x.captionFromTxt)
                    .putString(t + ".afterPost", x.afterPost);
        }
        for (String t : changed) e.putInt("schedToday." + t, 0);
        e.commit();
        for (String t : changed) {
            StringBuilder times = new StringBuilder();
            for (int m : slots(k.ofType(t))) {
                if (times.length() > 0) times.append(", ");
                times.append(String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60));
            }
            Poster.logLine("📅 New schedule for " + typeName(t) + " (" + times
                    + ") — today's scheduled count starts again from 0");
        }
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

    /** Scheduled posts today, all types together. */
    public static int scheduledToday(Context c) {
        int n = 0;
        for (String t : TYPES) n += scheduledToday(c, t);
        return n;
    }

    /** Scheduled posts of one type today — only these count toward that type's "Posts per day". */
    public static int scheduledToday(Context c, String type) {
        SharedPreferences s = p(c);
        return today().equals(s.getString("countDay", "")) ? s.getInt("schedToday." + type, 0) : 0;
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
    public static synchronized void recordSuccess(Context c, String name, String note, boolean scheduled, String type) {
        Set<String> s = postedNames(c);
        s.add(name);
        setPostedNames(c, s);
        boolean newDay = !today().equals(p(c).getString("countDay", ""));
        SharedPreferences.Editor e = p(c).edit();
        if (newDay) for (String t : TYPES) e.putInt("schedToday." + t, 0).putInt("today." + t, 0);
        int all = postedToday(c) + 1, sched = scheduledToday(c, type) + (scheduled ? 1 : 0);
        int mine = postedToday(c, type) + 1;
        e.putString("countDay", today()).putInt("countToday", all).putInt("schedToday." + type, sched)
                .putInt("today." + type, mine).putInt("total." + type, total(c, type) + 1)
                .putInt("total", p(c).getInt("total", 0) + 1).commit();
        addRecent(c, true, typeEmoji(type) + " " + name, (scheduled ? "scheduled" : "post now") + (note == null || note.isEmpty() ? "" : " · " + note));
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

    /** The last posting time of this type that was taken care of (so it is never posted twice). */
    public static String lastSlotDone(Context c, String type) {
        return p(c).getString("slotDone." + type, "");
    }

    public static void setLastSlotDone(Context c, String type, String key) {
        p(c).edit().putString("slotDone." + type, key).commit();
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

    /**
     * The ways to post one item, tried in this order until one reaches Post/Share (never after it):
     * videos: the share ways (the one that worked last time first, then 1, 0, 2), then the composer route (5);
     * images: photo share (3), then the composer route (5); text: Facebook home → What's on your mind? (4).
     * The composer route needs Android 10+ (gallery copy).
     */
    public static int[] routeOrder(String type, int goodShareWay, boolean composerOk) {
        if (TEXT.equals(type)) return new int[]{4};
        int[] first = REEL.equals(type) ? shareOrder(goodShareWay) : new int[]{3};
        if (!composerOk) return first;
        int[] o = java.util.Arrays.copyOf(first, first.length + 1);
        o[first.length] = 5;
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
        SharedPreferences.Editor e = p(c).edit().remove("posted").remove("countDay").remove("countToday")
                .remove("total").remove("recent").remove("cleanup");
        for (String t : TYPES) e.remove("schedToday." + t).remove("slotDone." + t).remove("today." + t).remove("total." + t);
        e.commit();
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
}
