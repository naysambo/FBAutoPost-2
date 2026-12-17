package com.autopost.reels;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reports by Telegram and email: sends messages from FB Auto to YOUR Telegram bot and YOUR Gmail (through your own
 * Google Apps Script). No other servers are used.
 *
 * Every message goes through the outbox (up to 50): if sending fails it is tried again after 1, 2, 4 … minutes (at
 * most every 60 minutes) for 2 days, then dropped and logged. "Send a test" and "Send the full report now" skip
 * the outbox so the result is shown right away.
 */
public final class Reports {
    private Reports() {}

    private static final String P = "reports";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int OUTBOX_MAX = 50;
    private static final long MIN = 60_000L, HOUR = 60 * MIN;

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(P, Context.MODE_PRIVATE);
    }

    // ======================================================================================
    // Settings
    // ======================================================================================

    public static final class Settings {
        public boolean tgOn, mailOn;
        public String tgToken = "", tgChat = "", tgChatName = "", tgBot = "";
        public String mailTo = "", mailUrl = "", mailSecret = "";
        public boolean alertPost = true, alertFail = true, lowOn = true, problemsOn = true, earningsFirst = true;
        public int lowReel = 5, lowPhoto = 5, lowText = 5;
        public boolean dailyOn = false;
        public String dailyTime = "11:50";
        public boolean noticesOn = true;
        public int noticesEvery = 60;
        public Set<String> noticeTypes = new HashSet<>(java.util.Arrays.asList(Notices.TYPES));
        public String ownWords = "";

        public static Settings load(Context c) {
            SharedPreferences s = sp(c);
            Settings k = new Settings();
            k.tgOn = s.getBoolean("tgOn", false);
            k.tgToken = s.getString("tgToken", "");
            k.tgChat = s.getString("tgChat", "");
            k.tgChatName = s.getString("tgChatName", "");
            k.tgBot = s.getString("tgBot", "");
            k.mailOn = s.getBoolean("mailOn", false);
            k.mailTo = s.getString("mailTo", "");
            k.mailUrl = s.getString("mailUrl", "");
            k.mailSecret = s.getString("mailSecret", "");
            if (k.mailSecret.isEmpty()) {
                k.mailSecret = ReportText.newSecret();
                s.edit().putString("mailSecret", k.mailSecret).apply();
            }
            k.alertPost = s.getBoolean("alertPost", true);
            k.alertFail = s.getBoolean("alertFail", true);
            k.lowOn = s.getBoolean("lowOn", true);
            k.problemsOn = s.getBoolean("problemsOn", true);
            k.earningsFirst = s.getBoolean("earningsFirst", true);
            k.lowReel = s.getInt("lowReel", 5);
            k.lowPhoto = s.getInt("lowPhoto", 5);
            k.lowText = s.getInt("lowText", 5);
            k.dailyOn = s.getBoolean("dailyOn", false);
            k.dailyTime = s.getString("dailyTime", "11:50");
            k.noticesOn = s.getBoolean("noticesOn", true);
            k.noticesEvery = s.getInt("noticesEvery", 60);
            String nt = s.getString("noticeTypes", null);
            if (nt != null) {
                k.noticeTypes.clear();
                for (String t : nt.split(",")) if (!t.isEmpty()) k.noticeTypes.add(t);
            }
            k.ownWords = s.getString("ownWords", "");
            return k;
        }

        public void save(Context c) {
            Settings old = load(c);
            SharedPreferences.Editor e = sp(c).edit()
                    .putBoolean("tgOn", tgOn).putString("tgToken", tgToken.trim()).putString("tgChat", tgChat.trim())
                    .putString("tgChatName", tgChatName).putString("tgBot", tgBot)
                    .putBoolean("mailOn", mailOn).putString("mailTo", mailTo.trim()).putString("mailUrl", mailUrl.trim())
                    .putString("mailSecret", mailSecret)
                    .putBoolean("alertPost", alertPost).putBoolean("alertFail", alertFail).putBoolean("lowOn", lowOn)
                    .putBoolean("problemsOn", problemsOn).putBoolean("earningsFirst", earningsFirst)
                    .putInt("lowReel", lowReel).putInt("lowPhoto", lowPhoto).putInt("lowText", lowText)
                    .putBoolean("dailyOn", dailyOn).putString("dailyTime", dailyTime)
                    .putBoolean("noticesOn", noticesOn).putInt("noticesEvery", noticesEvery)
                    .putString("noticeTypes", String.join(",", noticeTypes)).putString("ownWords", ownWords);
            // Time rule: turning the daily report on, or picking a time that has already passed today, sends the
            // first report tomorrow (not right away).
            boolean dailyChanged = dailyOn && (!old.dailyOn || !old.dailyTime.equals(dailyTime));
            if (dailyChanged && System.currentTimeMillis() >= dailyAt(dailyTime, 0)) e.putString("lastDaily", today());
            e.apply();
            arm(c);
        }

        public boolean anyChannel() { return (tgOn && !tgToken.isEmpty() && !tgChat.isEmpty()) || (mailOn && !mailUrl.isEmpty()); }

        public int lowLevel(String type) {
            return Prefs.IMAGE.equals(type) ? lowPhoto : Prefs.TEXT.equals(type) ? lowText : lowReel;
        }

        /** Problems with the settings, in plain words (empty = all fine). Warnings start with ⚠️. */
        public List<String> check() {
            List<String> out = new ArrayList<>();
            if (tgOn) {
                if (!ReportText.tokenOk(tgToken)) out.add("Telegram: the bot token should look like 123456789:AAH… (copy it from @BotFather)");
                if (!ReportText.chatOk(tgChat)) out.add("Telegram: no chat chosen — press Start in your bot, then Find my chat ID");
            }
            if (mailOn) {
                if (!ReportText.emailOk(mailTo)) out.add("Email: the address isn't valid");
                if (!ReportText.scriptUrlOk(mailUrl)) out.add("Email: the Web app URL must be a script.google.com address ending in /exec");
            }
            if (!tgOn && !mailOn) out.add("⚠️ Neither Telegram nor email is ticked: nothing will be sent");
            if (noticesOn && noticeTypes.isEmpty()) out.add("⚠️ Facebook notices are on, but no notice type is ticked");
            return out;
        }
    }

    // ======================================================================================
    // Small helpers
    // ======================================================================================

    static String today() { return day(System.currentTimeMillis()); }

    static String day(long t) { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t)); }

    static String hm(long t) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(t)); }

    static String dayHm(long t) { return new SimpleDateFormat("EEE d MMM, HH:mm", Locale.US).format(new Date(t)); }

    static String ago(long t) {
        if (t <= 0) return "never";
        long d = System.currentTimeMillis() - t;
        if (d < MIN) return "just now";
        if (d < HOUR) return (d / MIN) + " min ago";
        if (d < 48 * HOUR) return (d / HOUR) + " h " + ((d % HOUR) / MIN) + " min ago";
        return (d / (24 * HOUR)) + " days ago";
    }

    static String duration(long ms) {
        long s = Math.max(0, ms / 1000);
        return s < 60 ? s + " s" : (s / 60) + " min " + (s % 60) + " s";
    }

    /** "11:50" → that time today (+ dayOffset days), in ms. */
    static long dailyAt(String hhmm, int dayOffset) {
        int m = Prefs.parseTime(hhmm);
        if (m < 0) m = 11 * 60 + 50;
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, dayOffset);
        c.set(Calendar.HOUR_OF_DAY, m / 60);
        c.set(Calendar.MINUTE, m % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static String folderName(String folder) {
        if (folder == null || folder.isEmpty()) return "(no folder)";
        String s = Uri.decode(folder);
        int i = s.lastIndexOf(':');
        if (i >= 0) s = s.substring(i + 1);
        if (s.isEmpty()) s = "phone storage";
        return s;
    }

    static String typeWord(String type) {
        return Prefs.IMAGE.equals(type) ? "photo" : Prefs.TEXT.equals(type) ? "text post" : "reel";
    }

    static String typeLabel(String type) { return Prefs.typeEmoji(type) + " " + Prefs.typeName(type); }

    static String shorten(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    static String money(double v) { return String.format(Locale.US, "$%,.2f", v); }

    static String signed(double v) { return (v >= 0 ? "+" : "−") + money(Math.abs(v)); }

    private static String appVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    private static String footer(Context c) {
        return "Sent by FB Auto v" + appVersion(c) + " on your phone · " + dayHm(System.currentTimeMillis());
    }

    private static JSONArray arr(Context c, String key) {
        try { return new JSONArray(sp(c).getString(key, "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private static JSONObject obj(Context c, String key) {
        try { return new JSONObject(sp(c).getString(key, "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    private static void log(String s) { Poster.logLine("📣 " + s); }

    // ======================================================================================
    // Daily history (for "Activity: last 7 days")
    // ======================================================================================

    /** Counts one post (type) or one failure (type = "fail") for today. Keeps 62 days. */
    static synchronized void countDay(Context c, String type) {
        JSONObject h = obj(c, "hist");
        try {
            String d = today();
            JSONObject o = h.optJSONObject(d);
            if (o == null) o = new JSONObject();
            o.put(type, o.optInt(type, 0) + 1);
            h.put(d, o);
            if (h.length() > 62) {
                List<String> keys = new ArrayList<>();
                for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) keys.add(it.next());
                java.util.Collections.sort(keys);
                for (int i = 0; i < keys.size() - 62; i++) h.remove(keys.get(i));
            }
            sp(c).edit().putString("hist", h.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static JSONObject histDay(Context c, String day) {
        JSONObject o = obj(c, "hist").optJSONObject(day);
        return o == null ? new JSONObject() : o;
    }

    // ======================================================================================
    // Outbox and sending
    // ======================================================================================

    /** Puts a message in the outbox and sends it as soon as possible. */
    public static void queueMessage(Context c, ReportText.Msg m) {
        final Context app = c.getApplicationContext();
        Settings k = Settings.load(app);
        if (!k.anyChannel()) return;
        m.withPage(Prefs.pageName(app));
        IO.execute(() -> {
            try {
                JSONObject o = new JSONObject();
                o.put("id", System.currentTimeMillis() + "-" + (int) (Math.random() * 1000));
                o.put("t", System.currentTimeMillis());
                o.put("kind", m.kind);
                o.put("subject", m.subject);
                o.put("text", ReportText.plainText(m));
                o.put("html", ReportText.html(m));
                JSONArray pieces = new JSONArray();
                for (String p : ReportText.telegramPieces(m, ReportText.TELEGRAM_PIECE)) pieces.put(p);
                o.put("tg", pieces);
                o.put("tgSent", 0);
                o.put("tgOn", k.tgOn && !k.tgToken.isEmpty() && !k.tgChat.isEmpty());
                o.put("mailOn", k.mailOn && !k.mailUrl.isEmpty());
                o.put("mailDone", false);
                o.put("tries", 0);
                o.put("next", 0);
                synchronized (Reports.class) {
                    JSONArray box = arr(app, "outbox");
                    box.put(o);
                    while (box.length() > OUTBOX_MAX) {
                        JSONObject drop = box.getJSONObject(0);
                        box.remove(0);
                        log("Outbox full — dropped the oldest message: " + drop.optString("subject"));
                    }
                    sp(app).edit().putString("outbox", box.toString()).commit();
                }
            } catch (Exception ignored) {
            }
            flushNow(app);
        });
    }

    public static int waiting(Context c) { return arr(c, "outbox").length(); }

    /** Sends what's due in the outbox (on the background thread). */
    public static void flushOutbox(Context c, Runnable done) {
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            flushNow(app);
            if (done != null) MAIN.post(done);
        });
    }

    /** Clears the outbox (the "Clear waiting messages" button). */
    public static void clearOutbox(Context c) {
        synchronized (Reports.class) {
            sp(c).edit().putString("outbox", "[]").apply();
        }
    }

    private static synchronized void flushNow(Context app) {
        Settings k = Settings.load(app);
        JSONArray box = arr(app, "outbox"), keep = new JSONArray();
        long now = System.currentTimeMillis(), nextRetry = Long.MAX_VALUE;
        for (int i = 0; i < box.length(); i++) {
            JSONObject o = box.optJSONObject(i);
            if (o == null) continue;
            try {
                if (o.optLong("next", 0) > now) {
                    keep.put(o);
                    nextRetry = Math.min(nextRetry, o.optLong("next"));
                    continue;
                }
                String err = null;
                // Telegram, piece by piece (a piece that went out is never sent again)
                if (o.optBoolean("tgOn") && k.tgOn) {
                    JSONArray pieces = o.getJSONArray("tg");
                    int sent = o.optInt("tgSent", 0);
                    while (sent < pieces.length()) {
                        String e = telegramSend(k, pieces.getString(sent));
                        if (e != null) { err = "Telegram: " + e; break; }
                        sent++;
                        o.put("tgSent", sent);
                    }
                    status(app, "tg", err == null, err == null ? "sent \"" + shorten(o.optString("subject"), 60) + "\"" : err);
                }
                if (o.optBoolean("mailOn") && k.mailOn && !o.optBoolean("mailDone")) {
                    String e = emailSend(k, o.optString("subject"), o.optString("text"), o.optString("html"), false);
                    if (e == null) o.put("mailDone", true);
                    else err = (err == null ? "" : err + " · ") + "Email: " + e;
                    status(app, "mail", e == null, e == null ? "sent \"" + shorten(o.optString("subject"), 60) + "\"" : e);
                }
                boolean tgDone = !o.optBoolean("tgOn") || !k.tgOn || o.optInt("tgSent") >= o.getJSONArray("tg").length();
                boolean mailDone = !o.optBoolean("mailOn") || !k.mailOn || o.optBoolean("mailDone");
                if (tgDone && mailDone) continue;                              // sent: leave the outbox
                if (now - o.optLong("t") > ReportText.GIVE_UP_MS) {
                    log("Gave up after 2 days: \"" + o.optString("subject") + "\" (" + err + ")");
                    continue;
                }
                int tries = o.optInt("tries", 0) + 1;
                o.put("tries", tries);
                o.put("err", err == null ? "" : err);
                long next = now + ReportText.retryDelayMs(tries);
                o.put("next", next);
                nextRetry = Math.min(nextRetry, next);
                if (tries == 1) log("Couldn't send \"" + shorten(o.optString("subject"), 50) + "\" — " + err + ". Will try again.");
                keep.put(o);
            } catch (Exception e) {
                keep.put(o);
            }
        }
        sp(app).edit().putString("outbox", keep.toString()).commit();
        if (nextRetry != Long.MAX_VALUE) setAlarm(app, ACTION_RETRY, nextRetry, 11);
        MAIN.post(Reports::changed);
    }

    /** Last result per channel, shown under the buttons. */
    static void status(Context c, String channel, boolean ok, String text) {
        sp(c).edit().putBoolean(channel + ".ok", ok).putString(channel + ".text", text)
                .putLong(channel + ".at", System.currentTimeMillis()).apply();
    }

    public static String statusLine(Context c, String channel) {
        SharedPreferences s = sp(c);
        long at = s.getLong(channel + ".at", 0);
        if (at == 0) return "nothing sent yet";
        return (s.getBoolean(channel + ".ok", false) ? "✅ " : "❌ ") + s.getString(channel + ".text", "") + " · " + ago(at);
    }

    public static boolean lastOk(Context c, String channel) {
        return sp(c).getLong(channel + ".at", 0) == 0 || sp(c).getBoolean(channel + ".ok", false);
    }

    /** The settings screen listens to this to refresh its status lines. */
    public interface Listener { void onReportsChanged(); }

    private static volatile Listener listener;

    public static void setListener(Listener l) { listener = l; }

    private static void changed() {
        Listener l = listener;
        if (l != null) l.onReportsChanged();
    }

    // ---------------- Telegram ----------------

    /** Result of an internet call: HTTP code (−1 = no connection) and the body. */
    static final class Http {
        int code;
        String body = "";
        String location;
    }

    static Http http(String method, String url, String contentType, byte[] data, boolean follow) {
        Http r = new Http();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(20_000);
            con.setReadTimeout(30_000);
            con.setInstanceFollowRedirects(follow);
            con.setRequestMethod(method);
            con.setRequestProperty("User-Agent", "FB-Auto-Reports");
            if (data != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", contentType);
                try (OutputStream os = con.getOutputStream()) { os.write(data); }
            }
            r.code = con.getResponseCode();
            r.location = con.getHeaderField("Location");
            InputStream in = r.code >= 400 ? con.getErrorStream() : con.getInputStream();
            if (in != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 2_000_000) bo.write(buf, 0, n);
                in.close();
                r.body = bo.toString("UTF-8");
            }
        } catch (Exception e) {
            r.code = -1;
            r.body = String.valueOf(e.getMessage());
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    private static String form(String... kv) {
        StringBuilder b = new StringBuilder();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                if (b.length() > 0) b.append('&');
                b.append(kv[i]).append('=').append(URLEncoder.encode(kv[i + 1], "UTF-8"));
            }
        } catch (Exception ignored) {
        }
        return b.toString();
    }

    static Http telegram(String token, String method, String formBody) {
        return http("POST", "https://api.telegram.org/bot" + token.trim() + "/" + method,
                "application/x-www-form-urlencoded", formBody.getBytes(StandardCharsets.UTF_8), true);
    }

    /** Sends one Telegram piece. Returns null when it went out, else the reason in plain words. */
    static String telegramSend(Settings k, String html) {
        Http r = telegram(k.tgToken, "sendMessage", form("chat_id", k.tgChat.trim(), "text", html,
                "parse_mode", "HTML", "disable_web_page_preview", "true"));
        try {
            JSONObject j = new JSONObject(r.body);
            if (j.optBoolean("ok")) return null;
            String d = j.optString("description");
            // A group that became a supergroup gets a new chat ID: follow it once.
            JSONObject p = j.optJSONObject("parameters");
            if (p != null && p.has("migrate_to_chat_id")) return "This group got a new chat ID — press Find my chat ID again";
            if (d.toLowerCase(Locale.ROOT).contains("can't parse entities")) {
                // Should never happen (everything is escaped), but don't lose the message: send it as plain text.
                Http r2 = telegram(k.tgToken, "sendMessage", form("chat_id", k.tgChat.trim(),
                        "text", html.replaceAll("<[^>]+>", ""), "disable_web_page_preview", "true"));
                if (new JSONObject(r2.body).optBoolean("ok")) return null;
            }
            return ReportText.telegramError(r.code, d);
        } catch (Exception e) {
            return ReportText.telegramError(r.code, r.code < 0 ? "" : shorten(r.body, 80));
        }
    }

    /** Checks the bot token. Returns {ok, botUsername or reason}. */
    public static String[] checkToken(String token) {
        Http r = telegram(token, "getMe", "");
        try {
            JSONObject j = new JSONObject(r.body);
            if (j.optBoolean("ok")) {
                JSONObject u = j.getJSONObject("result");
                return new String[]{"1", u.optString("username"), u.optString("first_name")};
            }
            return new String[]{"0", ReportText.telegramError(r.code, j.optString("description"))};
        } catch (Exception e) {
            return new String[]{"0", ReportText.telegramError(r.code, "")};
        }
    }

    /** A chat that recently messaged the bot: {id, name, kind}. */
    public static final class Chat {
        public String id, name, kind;
        @Override public String toString() { return name + "  (" + kind + ", " + id + ")"; }
    }

    /**
     * The chats that recently wrote to the bot (Telegram's getUpdates): your private chat after pressing Start,
     * a group the bot was added to, or a channel it is an admin of. Returns null + reason in {@code err[0]}.
     */
    public static List<Chat> findTelegramChats(String token, String[] err) {
        Http r = telegram(token, "getUpdates", form("allowed_updates", "[\"message\",\"channel_post\",\"my_chat_member\",\"chat_member\"]"));
        try {
            JSONObject j = new JSONObject(r.body);
            if (!j.optBoolean("ok")) {
                err[0] = ReportText.telegramError(r.code, j.optString("description"));
                return null;
            }
            Map<String, Chat> found = new LinkedHashMap<>();
            JSONArray a = j.getJSONArray("result");
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject u = a.getJSONObject(i);
                for (String f : new String[]{"message", "channel_post", "my_chat_member", "chat_member", "edited_message"}) {
                    JSONObject m = u.optJSONObject(f);
                    if (m == null || m.optJSONObject("chat") == null) continue;
                    JSONObject ch = m.getJSONObject("chat");
                    Chat c = new Chat();
                    c.id = String.valueOf(ch.optLong("id"));
                    c.kind = ch.optString("type", "chat");
                    String title = ch.optString("title", "");
                    if (title.isEmpty()) title = (ch.optString("first_name", "") + " " + ch.optString("last_name", "")).trim();
                    if (title.isEmpty()) title = ch.optString("username", c.id);
                    c.name = title;
                    if ("private".equals(c.kind)) c.kind = "you";
                    if (!found.containsKey(c.id)) found.put(c.id, c);
                }
            }
            if (found.isEmpty()) err[0] = "No chats yet. Open your bot in Telegram and press Start (or send it \"hi\"), "
                    + "then press Find my chat ID again.";
            return new ArrayList<>(found.values());
        } catch (Exception e) {
            err[0] = ReportText.telegramError(r.code, "");
            return null;
        }
    }

    // ---------------- Email (your Google Apps Script) ----------------

    /** Sends one email through the script. Returns null when it went out, else the reason in plain words. */
    static String emailSend(Settings k, String subject, String text, String html, boolean ping) {
        try {
            JSONObject body = new JSONObject();
            body.put("secret", k.mailSecret);
            if (ping) body.put("ping", true);
            body.put("subject", subject);
            body.put("text", text);
            body.put("html", html);
            Http r = http("POST", k.mailUrl.trim(), "application/json", body.toString().getBytes(StandardCharsets.UTF_8), false);
            // Apps Script runs the POST, then redirects to the answer: fetch it.
            if ((r.code == 301 || r.code == 302 || r.code == 303 || r.code == 307) && r.location != null) {
                r = http("GET", r.location, null, null, true);
            }
            if (r.code < 0) return ReportText.emailError(-1, "");
            String b = r.body == null ? "" : r.body.trim();
            if (b.startsWith("{")) {
                JSONObject j = new JSONObject(b);
                if (j.optBoolean("ok")) return null;
                return ReportText.emailError(r.code, j.optString("error"));
            }
            return ReportText.emailError(r.code, b);
        } catch (Exception e) {
            return ReportText.emailError(-1, "");
        }
    }

    // ---------------- send now (tests, full report) ----------------

    public interface Done { void result(String text, boolean allOk); }

    /** Sends at once, skipping the outbox, and reports the result to {@code done} on the main thread. */
    public static void sendNow(Context c, ReportText.Msg m, Done done) {
        final Context app = c.getApplicationContext();
        m.withPage(Prefs.pageName(app));
        IO.execute(() -> {
            Settings k = Settings.load(app);
            StringBuilder res = new StringBuilder();
            boolean all = true;
            if (!k.tgOn && !k.mailOn) { res.append("Tick Send to Telegram and/or Send by email first."); all = false; }
            if (k.tgOn) {
                String e = null;
                if (!ReportText.tokenOk(k.tgToken)) e = "the bot token isn't filled in correctly";
                else if (k.tgChat.isEmpty()) e = "no chat chosen — press Find my chat ID";
                else for (String p : ReportText.telegramPieces(m, ReportText.TELEGRAM_PIECE)) {
                    e = telegramSend(k, p);
                    if (e != null) break;
                }
                status(app, "tg", e == null, e == null ? "sent \"" + shorten(m.subject, 60) + "\"" : e);
                res.append("Telegram: ").append(e == null ? "✅ sent" : "❌ " + e).append('\n');
                all &= e == null;
            }
            if (k.mailOn) {
                String e = !ReportText.scriptUrlOk(k.mailUrl) ? "the Web app URL isn't filled in correctly"
                        : emailSend(k, m.subject, ReportText.plainText(m), ReportText.html(m), false);
                status(app, "mail", e == null, e == null ? "sent \"" + shorten(m.subject, 60) + "\"" : e);
                res.append("Email: ").append(e == null ? "✅ sent to " + k.mailTo : "❌ " + e).append('\n');
                all &= e == null;
            }
            final String text = res.toString().trim();
            final boolean ok = all;
            log((ok ? "Sent now: " : "Send now had a problem: ") + m.subject + (ok ? "" : " — " + text.replace('\n', ' ')));
            MAIN.post(() -> { if (done != null) done.result(text, ok); changed(); });
        });
    }

    /** ✅ Test message. */
    public static ReportText.Msg testMessage(Context c) {
        Settings k = Settings.load(c);
        ReportText.Msg m = new ReportText.Msg("test", "✅ Test message from FB Auto");
        m.intro("If you can read this, reports work. 🎉");
        ReportText.Section s = m.section("📣 What you'll get");
        if (k.alertPost) s.line("✅ A message after every post");
        if (k.alertFail) s.line("❌ A message when a post fails");
        if (k.dailyOn) s.line("📊 A full report every day at " + k.dailyTime);
        if (k.lowOn) s.line("⚠️ A warning when a folder is running low");
        if (k.noticesOn) s.line("🔔 Facebook's own important notices");
        if (k.problemsOn) s.line("🛠️ Problems that need you");
        m.section("📱 Phone").row("App", "FB Auto v" + appVersion(c)).row("Posting as", Prefs.pageName(c).isEmpty() ? "(not read yet)" : Prefs.pageName(c));
        return m.footer(footer(c));
    }

    // ======================================================================================
    // Alerts
    // ======================================================================================

    /** What a post was, for the ✅ Posted alert. Filled by Poster. */
    public static final class PostInfo {
        public String type = Prefs.REEL, name = "", caption = "", folder = "", route = "", file = "";
        public long startedAt, endedAt;
        public int attempts = 1;
        public boolean scheduled;
    }

    /** True when the earnings should be read before a post alert (at most every 30 minutes). */
    public static boolean wantsEarningsFirst(Context c) {
        Settings k = Settings.load(c);
        return k.anyChannel() && k.alertPost && k.earningsFirst
                && System.currentTimeMillis() - Earnings.lastEarningCheck(c) > 30 * MIN;
    }

    /** ✅ Posted — after every successful post (and its file step and earnings check). */
    public static void alertPostSuccess(Context c, PostInfo p) {
        final Context app = c.getApplicationContext();
        countDay(app, p.type);
        Settings k = Settings.load(app);
        if (!k.anyChannel() || !k.alertPost) {
            IO.execute(() -> checkLowStock(app, p.type));
            return;
        }
        ReportText.Msg m = new ReportText.Msg("posted", "✅ Posted " + typeLabel(p.type) + ": " + shorten(p.name, 60));
        m.subject("✅ Posted " + Prefs.typeEmoji(p.type) + " " + shorten(p.name, 80));
        String page = Prefs.pageName(app);
        m.intro("A " + typeWord(p.type) + " was posted" + (page.isEmpty() ? "" : " to " + page) + ".");
        m.section("📝 Post")
                .row("Type", typeLabel(p.type) + (p.scheduled ? " · scheduled" : " · Post now"))
                .row("Where", (page.isEmpty() ? "the profile/Page open in Facebook" : page) + (p.route.isEmpty() ? "" : " (" + p.route + ")"))
                .row(Prefs.TEXT.equals(p.type) ? "Text" : "Caption", shorten(p.caption, 400))
                .row("Folder", folderName(p.folder))
                .row("File", p.name);
        m.section("⏱ Timing")
                .row("Posted at", hm(p.endedAt))
                .row("Took", duration(p.endedAt - p.startedAt))
                .row("Attempts", String.valueOf(p.attempts));
        Prefs.Config cfg = Prefs.load(app);
        Prefs.Config kt = cfg.ofType(p.type);
        String[] nt = new String[1];
        Calendar n = cfg.running ? Scheduler.nextAny(app, cfg, nt) : null;
        m.section("📦 After posting")
                .row("File", p.file.isEmpty() ? "—" : p.file)
                .row("Today", Prefs.typeEmoji(p.type) + " " + Prefs.scheduledToday(app, p.type) + " of " + kt.perDay
                        + " scheduled · all posts today: " + Prefs.perType(app, false))
                .row("Next post", n == null ? (cfg.running ? "—" : "schedule is off") : (nt[0] == null ? "" : typeLabel(nt[0]) + " at ")
                        + Prefs.hhmm(n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE))
                        + (n.get(Calendar.DAY_OF_YEAR) != Calendar.getInstance().get(Calendar.DAY_OF_YEAR) ? " tomorrow" : ""));
        earningsSection(app, m, "lastPostEarn", "since the last post");
        m.footer(footer(app));
        queueMessage(app, m);
        IO.execute(() -> checkLowStock(app, p.type));    // after the ✅ message, so it arrives second
    }

    /** 💰 rows: the latest amount, the change since {@code key} was saved, per post, when it was read. */
    private static void earningsSection(Context c, ReportText.Msg m, String key, String sinceWhat) {
        Earnings.Earning e = Earnings.lastEarning(c);
        ReportText.Section s = m.section("💰 Earnings");
        if (e == null) {
            s.line("Not read yet — open Creator Dashboard once in Facebook, or tap Refresh earnings in FB Auto.");
            return;
        }
        s.row(e.label.isEmpty() ? "Latest" : e.label, e.text);
        SharedPreferences sp = sp(c);
        if (sp.contains(key)) {
            double before = Double.longBitsToDouble(sp.getLong(key, 0));
            s.row("Change " + sinceWhat, signed(e.value - before));
        }
        List<Earnings.Earning> all = Earnings.earnings(c);
        if (all.size() >= 2) {
            Earnings.Earning week = null;
            for (Earnings.Earning x : all) if (System.currentTimeMillis() - x.time >= 6.5 * 24 * HOUR) week = x;
            if (week != null) s.row("Change in 7 days", signed(e.value - week.value));
        }
        int total = Prefs.total(c);
        if (total > 0 && e.value > 0) s.row("Per post (rough: amount ÷ all posts)", money(e.value / total));
        s.row("Read from Facebook", ago(Earnings.lastEarningCheck(c)));
        sp.edit().putLong(key, Double.doubleToLongBits(e.value)).apply();
    }

    /** ❌ Post failed / ⚠️ Check Facebook (may be live) / 🔐 Not logged in. */
    public static void alertPostProblem(Context c, String type, String name, String folder, String why, boolean afterShare) {
        final Context app = c.getApplicationContext();
        countDay(app, "fail");
        recordProblem(app, (afterShare ? "Check Facebook: " : "Post failed: ") + why);
        Settings k = Settings.load(app);
        if (!k.anyChannel() || !k.alertFail) return;
        boolean login = why.toLowerCase(Locale.ROOT).contains("logged out") || why.toLowerCase(Locale.ROOT).contains("log in");
        if (login && !rateOk(app, "login", 3 * HOUR)) return;
        String title = login ? "🔐 Facebook is not logged in" : afterShare ? "⚠️ Check Facebook — the post may be live" : "❌ Post failed";
        ReportText.Msg m = new ReportText.Msg(login ? "login" : afterShare ? "check" : "failed", title);
        m.subject(title + ": " + Prefs.typeEmoji(type) + " " + shorten(name, 60));
        m.intro(login ? "FB Auto can't post until Facebook is logged in again on the phone."
                : afterShare ? "Share was tapped, but Facebook didn't confirm. Look at the Page to see whether it went out."
                : "This " + typeWord(type) + " was not posted.");
        m.section("📝 Post").row("Type", typeLabel(type)).row("File", name).row("Folder", folderName(folder));
        m.section("❓ Why").line(why);
        m.section("👉 What happens now").line(login ? "Open Facebook on the phone and log in. Scheduled posts continue after that."
                : afterShare ? "It won't be posted again automatically (so it can't appear twice)."
                : "The file stays in the folder and can be posted later.");
        m.footer(footer(app));
        queueMessage(app, m);
    }

    /** 📁 Posted, but the file step failed (moving or deleting the original). */
    public static void alertFileProblem(Context c, String type, String name, String folder, String action) {
        final Context app = c.getApplicationContext();
        recordProblem(app, "File step failed: couldn't " + action + " " + name);
        Settings k = Settings.load(app);
        if (!k.anyChannel()) return;
        ReportText.Msg m = new ReportText.Msg("file", "📁 Posted, but the file step failed");
        m.subject("📁 File step failed: " + shorten(name, 60));
        m.intro("The post went out, but FB Auto couldn't " + action + " the original file.");
        m.section("📝 File").row("Type", typeLabel(type)).row("File", name).row("Folder", folderName(folder))
                .row("Wanted", "move".equals(action) ? "move it to the Posted folder" : action);
        m.section("👉 Fix").line("In FB Auto, tap Choose folder for " + Prefs.typeName(type)
                + " and pick the same folder again (this allows changes). It won't be picked again in the meantime.");
        m.footer(footer(app));
        queueMessage(app, m);
    }

    /** ⚠️ Running low / 🚫 Folder empty. Once a day per type when low, once when empty. */
    static void checkLowStock(Context c, String onlyType) {
        Settings k = Settings.load(c);
        if (!k.anyChannel() || !k.lowOn) return;
        Prefs.Config cfg = Prefs.load(c);
        for (String t : Prefs.TYPES) {
            if (onlyType != null && !onlyType.equals(t)) continue;
            Prefs.Config kt = cfg.ofType(t);
            int level = k.lowLevel(t);
            if (level <= 0 || kt.folder.isEmpty() || !cfg.types.get(t).enabled) continue;
            int left;
            try { left = Folder.waiting(c, Folder.scan(c, kt.folder, t)).size(); } catch (Exception e) { continue; }
            SharedPreferences s = sp(c);
            if (left > 0) s.edit().putBoolean("emptySent." + t, false).apply();
            boolean empty = left == 0, low = left < level;
            if (empty && s.getBoolean("emptySent." + t, false)) continue;
            if (!empty && (!low || today().equals(s.getString("lowSent." + t, "")))) continue;
            ReportText.Msg m = new ReportText.Msg("stock", (empty ? "🚫 Folder empty: " : "⚠️ Running low: ") + typeLabel(t));
            m.intro(empty ? "There is nothing left to post in the " + Prefs.typeName(t) + " folder."
                    : "Only " + left + " left to post in the " + Prefs.typeName(t) + " folder.");
            m.section("📂 Folder").row("Folder", folderName(kt.folder)).row("Left to post", String.valueOf(left))
                    .row("Posts per day", String.valueOf(kt.perDay))
                    .row("Days left", kt.perDay <= 0 ? "—" : String.format(Locale.US, "about %.1f", left / (double) kt.perDay))
                    .row("Warn below", String.valueOf(level));
            m.section("👉 What to do").line(empty
                    ? (Prefs.KEEP.equals(kt.afterPost) ? "After posting is \"keep\", so it will start over from the beginning."
                    : "Add new files to the folder, or posting of " + Prefs.typeName(t) + " stops.")
                    : "Add new files to the folder soon.");
            m.footer(footer(c));
            queueMessage(c, m);
            if (empty) s.edit().putBoolean("emptySent." + t, true).apply();
            else s.edit().putString("lowSent." + t, today()).apply();
        }
    }

    // ---------------- problems ----------------

    private static synchronized void recordProblem(Context c, String text) {
        try {
            JSONArray a = arr(c, "problems");
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("m", shorten(text, 300));
            a.put(o);
            while (a.length() > 150) a.remove(0);
            sp(c).edit().putString("problems", a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** True at most once per {@code every} for {@code key} (and remembers it). */
    private static synchronized boolean rateOk(Context c, String key, long every) {
        JSONObject r = obj(c, "rate");
        long last = r.optLong(key, 0), now = System.currentTimeMillis();
        if (now - last < every) return false;
        try {
            r.put(key, now);
            if (r.length() > 200) r = new JSONObject();
            sp(c).edit().putString("rate", r.toString()).apply();
        } catch (Exception ignored) {
        }
        return true;
    }

    /**
     * 🛠️ Problem: any other warning in the Log (it starts with ⚠️), e.g. a folder that needs access again,
     * Accessibility being off when a post was due. The same problem is sent at most every 6 hours.
     */
    public static void problem(Context c, String logLine) {
        if (c == null || logLine == null) return;
        final Context app = c.getApplicationContext();
        String msg = logLine.replaceFirst("^⚠️\\s*", "").trim();
        String low = msg.toLowerCase(Locale.ROOT);
        // these have their own alerts
        if (low.startsWith("couldn't move") || low.startsWith("couldn't delete") || low.startsWith("facebook says the upload failed")) return;
        recordProblem(app, msg);
        Settings k = Settings.load(app);
        if (!k.anyChannel() || !k.problemsOn) return;
        String key = "problem|" + Words.norm(msg).replaceAll("[0-9]+", "#");
        if (!rateOk(app, key.length() > 120 ? key.substring(0, 120) : key, 6 * HOUR)) return;
        ReportText.Msg m = new ReportText.Msg("problem", "🛠️ Problem: " + shorten(msg, 80));
        m.intro("FB Auto noticed something that needs you.");
        m.section("❓ What happened").line(msg);
        String fix = fixFor(low);
        if (!fix.isEmpty()) m.section("👉 How to fix it").line(fix);
        m.footer(footer(app) + " · The same problem is sent at most every 6 hours.");
        queueMessage(app, m);
    }

    static String fixFor(String low) {
        if (low.contains("accessibility")) return "Phone Settings → Accessibility → FB Auto → switch it OFF and ON.";
        if (low.contains("notification")) return "In FB Auto tap 🔔 Notification access and switch FB Auto ON (OFF and ON if it already is).";
        if (low.contains("choose the folder") || low.contains("folder")) return "In FB Auto tap Choose folder and pick the folder again.";
        if (low.contains("unlock") || low.contains("lock screen")) return "Use no screen lock or a swipe lock, so FB Auto can open the phone.";
        if (low.contains("upload")) return "Open Facebook and check the post; keep the phone online while it uploads.";
        return "";
    }

    // ======================================================================================
    // Facebook notices (from Facebook's own phone notifications)
    // ======================================================================================

    /** Called by the notification watcher for every Facebook notification that isn't an upload. */
    public static void onFacebookNotice(Context c, String title, String text) {
        final Context app = c.getApplicationContext();
        Settings k = Settings.load(app);
        if (!k.noticesOn) return;
        IO.execute(() -> {
            if (take(app, k, title, text) && importantPending(app)) flushNotices(app, true);
        });
    }

    /** Sorts, de-duplicates and keeps one notice. Returns true if it was new. */
    private static synchronized boolean take(Context c, Settings k, String title, String text) {
        String n = Notices.clean(title, text);
        String type = Notices.classify(n, k.ownWords);
        if (type == null || !k.noticeTypes.contains(type)) return false;
        String key = Notices.key(type, n);
        JSONArray seen = arr(c, "noticeSeen");
        for (int i = 0; i < seen.length(); i++) if (key.equals(seen.optString(i))) return false;
        try {
            seen.put(key);
            while (seen.length() > 400) seen.remove(0);
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("type", type);
            o.put("m", shorten(n, 500));
            JSONArray buf = arr(c, "noticeBuf");
            buf.put(o);
            JSONArray hist = arr(c, "noticeHist");
            hist.put(o);
            while (hist.length() > 200) hist.remove(0);
            sp(c).edit().putString("noticeSeen", seen.toString()).putString("noticeBuf", buf.toString())
                    .putString("noticeHist", hist.toString()).apply();
            log("Facebook notice kept: " + Notices.label(type) + " — " + shorten(n, 80));
        } catch (Exception ignored) {
        }
        return true;
    }

    private static boolean importantPending(Context c) {
        JSONArray buf = arr(c, "noticeBuf");
        for (int i = 0; i < buf.length(); i++) {
            JSONObject o = buf.optJSONObject(i);
            if (o != null && Notices.important(o.optString("type"))) return true;
        }
        return false;
    }

    /** Sends the collected notices: at once when forced (or when one is important), else every N minutes. */
    static synchronized int flushNotices(Context c, boolean force) {
        Settings k = Settings.load(c);
        JSONArray buf = arr(c, "noticeBuf");
        if (buf.length() == 0) return 0;
        long last = sp(c).getLong("noticeLastSent", 0);
        if (!force && System.currentTimeMillis() - last < k.noticesEvery * MIN) return 0;
        boolean imp = importantPending(c);
        ReportText.Msg m = new ReportText.Msg("notices", (imp ? "‼️ " : "🔔 ") + "Facebook notices (" + buf.length() + ")");
        m.intro(imp ? "Facebook sent something important." : "New notices from Facebook.");
        noticeSections(m, buf);
        m.footer(footer(c));
        queueMessage(c, m);
        sp(c).edit().putString("noticeBuf", "[]").putLong("noticeLastSent", System.currentTimeMillis()).apply();
        return buf.length();
    }

    private static void noticeSections(ReportText.Msg m, JSONArray list) {
        for (String type : Notices.TYPES) {
            ReportText.Section s = null;
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null || !type.equals(o.optString("type"))) continue;
                if (s == null) s = m.section((Notices.important(type) ? "‼️ " : "") + Notices.label(type));
                s.line(hm(o.optLong("t")) + "  " + o.optString("m"));
            }
        }
    }

    /**
     * When notices are first turned on (or the watcher starts the first time): 👀 Now watching, listing what is
     * already in Facebook's notifications (up to 10). Later, each new notice is sent once.
     */
    public static void onWatcherConnected(Context c) {
        final Context app = c.getApplicationContext();
        Settings k = Settings.load(app);
        if (!k.noticesOn || !k.anyChannel() || sp(app).getBoolean("watching", false)) return;
        IO.execute(() -> {
            List<String[]> now = Uploads.facebookNotifications();
            List<String> lines = new ArrayList<>();
            for (String[] n : now) {
                String txt = Notices.clean(n[0], n[1]);
                String type = Notices.classify(txt, k.ownWords);
                if (type == null || !k.noticeTypes.contains(type)) continue;
                markSeen(app, Notices.key(type, txt));
                if (lines.size() < 10) lines.add(Notices.label(type) + " — " + shorten(txt, 200));
            }
            ReportText.Msg m = new ReportText.Msg("watching", "👀 Now watching Facebook notices");
            m.intro("From now on, FB Auto forwards Facebook's important notices: "
                    + labels(k.noticeTypes) + ". Likes, comments, friends and birthdays are left out.");
            ReportText.Section s = m.section("📋 Already in Facebook's notifications");
            if (lines.isEmpty()) s.line("Nothing important right now.");
            for (String l : lines) s.line(l);
            m.footer(footer(app));
            queueMessage(app, m);
            sp(app).edit().putBoolean("watching", true).apply();
        });
    }

    private static synchronized void markSeen(Context c, String key) {
        JSONArray seen = arr(c, "noticeSeen");
        for (int i = 0; i < seen.length(); i++) if (key.equals(seen.optString(i))) return;
        seen.put(key);
        while (seen.length() > 400) seen.remove(0);
        sp(c).edit().putString("noticeSeen", seen.toString()).apply();
    }

    private static String labels(Set<String> types) {
        List<String> l = new ArrayList<>();
        for (String t : Notices.TYPES) if (types.contains(t)) l.add(Notices.label(t));
        return l.isEmpty() ? "(none ticked)" : String.join(", ", l);
    }

    /** 🔎 Check Facebook now: reads Facebook's notifications on the phone and sends anything new at once. */
    public static void checkNoticesNow(Context c, Done done) {
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            Settings k = Settings.load(app);
            String result;
            if (!Uploads.isConnected()) {
                result = "Notification access is off — tap 🔔 Notification access in FB Auto first.";
            } else {
                int fresh = 0, shown = 0;
                for (String[] n : Uploads.facebookNotifications()) {
                    shown++;
                    if (take(app, k, n[0], n[1])) fresh++;
                }
                int sent = flushNotices(app, true);
                result = shown == 0 ? "Facebook has no notifications on the phone right now."
                        : fresh == 0 ? "Checked " + shown + " Facebook notifications: nothing new to report."
                        : sent + " new notice" + (sent == 1 ? "" : "s") + " sent.";
            }
            final String r = result;
            MAIN.post(() -> { if (done != null) done.result(r, true); changed(); });
        });
    }

    // ======================================================================================
    // 📊 Full daily report
    // ======================================================================================

    public static String nextDailyText(Context c) {
        Settings k = Settings.load(c);
        if (!k.dailyOn) return "The daily report is off";
        long at = dailyAt(k.dailyTime, today().equals(sp(c).getString("lastDaily", "")) ? 1 : 0);
        if (at < System.currentTimeMillis()) return "Next report: as soon as possible (it's past " + k.dailyTime + ")";
        return "Next report: " + dayHm(at);
    }

    /** Due (or overdue) and not sent today: read the earnings first if allowed, then send. */
    static void checkDaily(Context c) {
        Settings k = Settings.load(c);
        if (!k.dailyOn || !k.anyChannel()) return;
        if (System.currentTimeMillis() < dailyAt(k.dailyTime, 0)) return;
        if (today().equals(sp(c).getString("lastDaily", ""))) return;
        Poster p = Poster.get();
        boolean stale = System.currentTimeMillis() - Earnings.lastEarningCheck(c) > 30 * MIN;
        if (k.earningsFirst && stale && p != null && !sp(c).getBoolean("dailyEarnTried." + today(), false)) {
            if (p.isBusy()) {                              // a post is running: try again in 3 minutes
                setAlarm(c, ACTION_DAILY, System.currentTimeMillis() + 3 * MIN, 12);
                return;
            }
            sp(c).edit().putBoolean("dailyEarnTried." + today(), true).apply();
            log("Daily report: reading the latest earnings first…");
            MAIN.post(() -> {
                boolean started = p.refreshEarningsThen(() -> sendDaily(c));
                if (!started) sendDaily(c);
            });
            setAlarm(c, ACTION_DAILY, System.currentTimeMillis() + 4 * MIN, 12);   // safety: send anyway
            return;
        }
        sendDaily(c);
    }

    private static void sendDaily(Context c) {
        final Context app = c.getApplicationContext();
        synchronized (Reports.class) {
            if (today().equals(sp(app).getString("lastDaily", ""))) return;
            sp(app).edit().putString("lastDaily", today()).apply();
        }
        IO.execute(() -> {
            ReportText.Msg m = buildDailyReport(app);
            sp(app).edit().putLong("lastDailyAt", System.currentTimeMillis()).apply();
            queueMessage(app, m);
            log("Daily report queued");
        });
        arm(app);
    }

    /** "Send the full report now" (doesn't change when the next daily report is due). */
    public static void sendFullReportNow(Context c, Done done) {
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            ReportText.Msg m = buildDailyReport(app);
            sendNow(app, m, done);
        });
    }

    /** 📊 The full report. Runs on the background thread (it reads the folders). */
    static ReportText.Msg buildDailyReport(Context c) {
        Settings k = Settings.load(c);
        Prefs.Config cfg = Prefs.load(c);
        long since = sp(c).getLong("lastDailyAt", 0);
        long now = System.currentTimeMillis();
        String page = Prefs.pageName(c);
        ReportText.Msg m = new ReportText.Msg("daily", "📊 Daily report · " + new SimpleDateFormat("EEE d MMM yyyy", Locale.US).format(new Date()));
        m.intro((page.isEmpty() ? "" : "Page: " + page + "\n") + (since == 0 ? "First report." : "Since the last report (" + dayHm(since) + ")."));

        // ---- today's posts and failures, from Recent ----
        JSONArray recent = Prefs.recent(c);
        List<JSONObject> okToday = new ArrayList<>(), badToday = new ArrayList<>(), badOlder = new ArrayList<>();
        String td = today();
        for (int i = recent.length() - 1; i >= 0; i--) {
            JSONObject o = recent.optJSONObject(i);
            if (o == null) continue;
            boolean isToday = td.equals(day(o.optLong("t")));
            if (o.optBoolean("ok")) { if (isToday) okToday.add(o); }
            else if (isToday) badToday.add(o);
            else if (o.optLong("t") > since && since > 0) badOlder.add(o);
        }
        JSONObject h = histDay(c, td);
        int posted = h.optInt(Prefs.REEL) + h.optInt(Prefs.IMAGE) + h.optInt(Prefs.TEXT), failed = h.optInt("fail");
        int quota = 0, schedDone = 0;
        for (String t : cfg.scheduledTypes()) { quota += cfg.types.get(t).perDay; schedDone += Prefs.scheduledToday(c, t); }

        ReportText.Section sum = m.section("📊 Summary (today)");
        sum.row("Posted", Prefs.perType(c, false));
        sum.row("Failed", String.valueOf(failed));
        sum.row("Success rate", posted + failed == 0 ? "—" : Math.round(100.0 * posted / (posted + failed)) + "%");
        sum.row("Scheduled today", schedDone + " of " + quota);
        sum.row("Still to post today", String.valueOf(Math.max(0, quota - schedDone)));
        sum.row("Timed posts", cfg.running ? "on ▶" : "off ⏸");
        sum.row("FB Auto can operate Facebook", Poster.isOn() ? "yes ✅" : "NO — Accessibility is off ❌");
        sum.row("Upload tracking", Uploads.isConnected() ? "on ✅" : "off ⚠️");
        sum.row("Waiting to be sent", String.valueOf(waiting(c)));

        earningsSection(c, m, "lastDailyEarn", "since the last daily report");

        ReportText.Section each = m.section("✅ Each post today (" + okToday.size() + ")");
        if (okToday.isEmpty()) each.line("No posts yet today.");
        for (JSONObject o : okToday) each.line(hm(o.optLong("t")) + "  " + o.optString("name") + " · " + o.optString("note"));

        ReportText.Section bad = m.section("❌ Failed today (" + badToday.size() + ")");
        if (badToday.isEmpty()) bad.line("None. 🎉");
        for (JSONObject o : badToday) bad.line(hm(o.optLong("t")) + "  " + o.optString("name") + " — " + o.optString("note"));
        if (!badOlder.isEmpty()) {
            ReportText.Section ob = m.section("❌ Older failures since the last report");
            for (JSONObject o : badOlder) ob.line(dayHm(o.optLong("t")) + "  " + o.optString("name") + " — " + o.optString("note"));
        }

        // ---- next 24 hours ----
        ReportText.Section next = m.section("🗓️ Next 24 hours");
        Calendar cal = Calendar.getInstance();
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        boolean any = false;
        if (!cfg.running) next.line("Timed posts are off (press START in FB Auto).");
        else for (String t : cfg.scheduledTypes()) {
            Prefs.Config kt = cfg.ofType(t);
            List<Integer> s = Prefs.slots(kt);
            int left = Math.max(0, kt.perDay - Prefs.scheduledToday(c, t));
            List<String> times = new ArrayList<>();
            for (int mi : s) if (mi > nowMin && left-- > 0) times.add(Prefs.hhmm(mi));
            for (int mi : s) if (mi <= nowMin) times.add(Prefs.hhmm(mi) + " (tomorrow)");
            next.row(typeLabel(t), times.isEmpty() ? "nothing" : String.join(", ", times));
            any = true;
        }
        if (cfg.running && !any) next.line("Nothing is ticked to post on the schedule.");

        // ---- folders ----
        ReportText.Section fol = m.section("📂 Folders");
        for (String t : Prefs.TYPES) {
            Prefs.Config kt = cfg.ofType(t);
            if (kt.folder.isEmpty()) continue;
            int left;
            try { left = Folder.waiting(c, Folder.scan(c, kt.folder, t)).size(); } catch (Exception e) { left = -1; }
            int level = k.lowLevel(t);
            String daysLeft = kt.perDay > 0 && left >= 0 ? String.format(Locale.US, "%.1f days", left / (double) kt.perDay) : "—";
            fol.row(typeLabel(t) + (cfg.types.get(t).enabled ? "" : " (not ticked)"),
                    (left < 0 ? "can't read the folder" : left + " left") + " · " + daysLeft + " · "
                            + Prefs.scheduledToday(c, t) + "/" + kt.perDay + " scheduled today"
                            + (left >= 0 && level > 0 && left < level ? " · ⚠️ RUNNING LOW" : ""));
        }
        if (fol.rows.isEmpty()) fol.line("No folders chosen yet.");

        // ---- Facebook notices ----
        ReportText.Section nt = m.section("🔔 Facebook notices");
        JSONArray hist = arr(c, "noticeHist"), period = new JSONArray();
        for (int i = 0; i < hist.length(); i++) {
            JSONObject o = hist.optJSONObject(i);
            if (o != null && o.optLong("t") > (since == 0 ? now - 24 * HOUR : since)) period.put(o);
        }
        if (!k.noticesOn) nt.line("Off.");
        else if (period.length() == 0) nt.line("No important notices. 👍");
        else { m.sections.remove(nt); noticeSections(m, period); }

        // ---- activity ----
        ReportText.Section act = m.section("📈 Activity");
        Calendar d = Calendar.getInstance();
        for (int i = 0; i < 7; i++) {
            JSONObject o = histDay(c, day(d.getTimeInMillis()));
            act.row(new SimpleDateFormat("EEE d MMM", Locale.US).format(d.getTime()),
                    "🎬 " + o.optInt(Prefs.REEL) + "  🖼 " + o.optInt(Prefs.IMAGE) + "  📝 " + o.optInt(Prefs.TEXT) + "  ❌ " + o.optInt("fail"));
            d.add(Calendar.DAY_OF_YEAR, -1);
        }
        int[] month = new int[4];
        String ym = td.substring(0, 7);
        JSONObject all = obj(c, "hist");
        for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
            String key = it.next();
            if (!key.startsWith(ym)) continue;
            JSONObject o = all.optJSONObject(key);
            month[0] += o.optInt(Prefs.REEL); month[1] += o.optInt(Prefs.IMAGE); month[2] += o.optInt(Prefs.TEXT); month[3] += o.optInt("fail");
        }
        act.row("This month", "🎬 " + month[0] + "  🖼 " + month[1] + "  📝 " + month[2] + "  ❌ " + month[3]);
        act.row("All time", Prefs.total(c) + " posts (" + Prefs.perType(c, true) + " since v4.8)");

        // ---- problems, grouped ----
        ReportText.Section pr = m.section("🛠️ Problems and warnings");
        JSONArray probs = arr(c, "problems");
        Map<String, Integer> groups = new LinkedHashMap<>();
        for (int i = 0; i < probs.length(); i++) {
            JSONObject o = probs.optJSONObject(i);
            if (o == null || o.optLong("t") <= (since == 0 ? now - 24 * HOUR : since)) continue;
            String g = o.optString("m");
            groups.put(g, groups.containsKey(g) ? groups.get(g) + 1 : 1);
        }
        if (groups.isEmpty()) pr.line("None. 👍");
        for (Map.Entry<String, Integer> e : groups.entrySet()) pr.line(e.getKey() + (e.getValue() > 1 ? "  (×" + e.getValue() + ")" : ""));

        // ---- settings ----
        ReportText.Section set = m.section("⚙️ Settings");
        for (String t : cfg.scheduledTypes()) {
            Prefs.Config kt = cfg.ofType(t);
            set.row(typeLabel(t), kt.perDay + " a day, every " + kt.every + (kt.everyHours ? " h" : " min") + ", from "
                    + kt.startTime + " · after posting: " + kt.afterPost);
        }
        set.row("Alerts", (k.alertPost ? "after each post ✅" : "after each post off") + " · " + (k.alertFail ? "failures ✅" : "failures off")
                + " · " + (k.lowOn ? "running low ✅" : "running low off"));
        set.row("Daily report", k.dailyOn ? "every day at " + k.dailyTime : "off");
        set.row("Facebook notices", k.noticesOn ? "every " + k.noticesEvery + " min (important ones at once)" : "off");
        m.footer(footer(c));
        return m;
    }

    // ======================================================================================
    // Alarms
    // ======================================================================================

    static final String ACTION_TICK = "com.autopost.reels.REPORT_TICK", ACTION_RETRY = "com.autopost.reels.REPORT_RETRY",
            ACTION_DAILY = "com.autopost.reels.REPORT_DAILY";

    private static PendingIntent pi(Context c, String action, int code) {
        return PendingIntent.getBroadcast(c, code, new Intent(c, Tick.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void setAlarm(Context c, String action, long at, int code) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, action, code));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, action, code));
        }
    }

    /** Sets (or clears) the 15-minute check and the daily report alarm. Safe to call often. */
    public static void arm(Context c) {
        Context app = c.getApplicationContext();
        Settings k = Settings.load(app);
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (!k.anyChannel()) {
            am.cancel(pi(app, ACTION_TICK, 10));
            am.cancel(pi(app, ACTION_DAILY, 12));
            return;
        }
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 15 * MIN,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES, pi(app, ACTION_TICK, 10));
        if (k.dailyOn) {
            boolean sentToday = today().equals(sp(app).getString("lastDaily", ""));
            long at = dailyAt(k.dailyTime, sentToday ? 1 : 0);
            if (at < System.currentTimeMillis()) at = System.currentTimeMillis() + 30_000;   // overdue: soon
            setAlarm(app, ACTION_DAILY, at, 12);
        } else {
            am.cancel(pi(app, ACTION_DAILY, 12));
        }
    }

    /** The regular check: outbox, daily report (also "as soon as possible" if the phone was off), low stock, notices. */
    static void tick(Context c, Runnable done) {
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            try {
                flushNow(app);
                SharedPreferences s = sp(app);
                if (System.currentTimeMillis() - s.getLong("lowCheckAt", 0) > 30 * MIN) {
                    s.edit().putLong("lowCheckAt", System.currentTimeMillis()).apply();
                    checkLowStock(app, null);
                }
                flushNotices(app, false);
            } catch (Exception ignored) {
            }
            MAIN.post(() -> {
                checkDaily(app);
                if (done != null) done.run();
            });
        });
    }

    /** Receives the report alarms. */
    public static class Tick extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            Poster.initLog(c);
            final PendingResult pr = goAsync();
            final boolean[] finished = {false};
            Runnable end = () -> {
                synchronized (finished) {
                    if (finished[0]) return;
                    finished[0] = true;
                }
                try { pr.finish(); } catch (Exception ignored) { }
            };
            MAIN.postDelayed(end, 50_000);                 // never hold the broadcast too long
            if (ACTION_DAILY.equals(intent.getAction())) {
                tick(c, () -> { arm(c); end.run(); });
            } else {
                tick(c, end);
            }
        }
    }
}
