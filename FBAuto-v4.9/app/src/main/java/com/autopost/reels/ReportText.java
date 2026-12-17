package com.autopost.reels;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Report messages (plain Java, unit-tested): the message model, how it looks in Telegram (HTML), in an email (HTML +
 * plain text), splitting long Telegram messages, input checks, retry timing and the Google Apps Script for email.
 */
public final class ReportText {
    private ReportText() {}

    /** Telegram allows 4096 characters; pieces stay under this, leaving room for the Page line and "(1/3)". */
    public static final int TELEGRAM_PIECE = 3900;

    // ---------------- the message ----------------

    /** One row: "label: value", or a plain line when label is empty. */
    public static final class Row {
        public final String label, value;
        public Row(String label, String value) { this.label = label == null ? "" : label; this.value = value == null ? "" : value; }
    }

    public static final class Section {
        public final String title;
        public final List<Row> rows = new ArrayList<>();
        public Section(String title) { this.title = title == null ? "" : title; }
        public Section row(String label, Object value) { rows.add(new Row(label, String.valueOf(value))); return this; }
        public Section line(String text) { rows.add(new Row("", text)); return this; }
    }

    /** A report message: subject, title, intro, sections of rows and a footer. {@link #page} is set by withPage(). */
    public static final class Msg {
        public String kind = "", subject = "", title = "", intro = "", footer = "", page = "";
        public final List<Section> sections = new ArrayList<>();

        public Msg(String kind, String title) { this.kind = kind; this.title = title; this.subject = title; }
        public Msg intro(String s) { intro = s == null ? "" : s; return this; }
        public Msg footer(String s) { footer = s == null ? "" : s; return this; }
        public Msg subject(String s) { subject = s == null ? "" : s; return this; }
        public Section section(String t) { Section s = new Section(t); sections.add(s); return s; }

        /** Adds the Page name: first line in Telegram, blue bar in the email, and "Page | …" in the subject. */
        public Msg withPage(String pageName) {
            page = pageName == null ? "" : pageName.trim();
            if (!page.isEmpty() && !subject.startsWith(page + " | ")) subject = page + " | " + subject;
            return this;
        }
    }

    // ---------------- Telegram (HTML) ----------------

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String pageLine(Msg m) {
        return m.page.isEmpty() ? "📘 <b>FB Auto</b>" : "📘 <b>" + esc(m.page) + "</b>";
    }

    /** The lines of a Telegram message after the Page line. Every line is complete HTML on its own. */
    static List<String> telegramLines(Msg m) {
        List<String> l = new ArrayList<>();
        l.add("<b>" + esc(m.title) + "</b>");
        if (!m.intro.isEmpty()) for (String p : m.intro.split("\n")) l.add(esc(p));
        for (Section s : m.sections) {
            if (s.rows.isEmpty() && s.title.isEmpty()) continue;
            l.add("");
            if (!s.title.isEmpty()) l.add("<b>" + esc(s.title) + "</b>");
            for (Row r : s.rows) {
                for (String part : r.value.split("\n")) {
                    if (r.label.isEmpty()) l.add(esc(part));
                    else { l.add(esc(r.label) + ": <b>" + esc(part) + "</b>"); }
                }
            }
        }
        if (!m.footer.isEmpty()) { l.add(""); l.add("<i>" + esc(m.footer) + "</i>"); }
        return l;
    }

    /** The message as Telegram pieces, each under {@code max} characters and each starting with the Page line. */
    public static List<String> telegramPieces(Msg m, int max) {
        String head = pageLine(m);
        List<String> lines = telegramLines(m);
        List<StringBuilder> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int room = max - head.length() - 12;                 // " (12/12)\n"
        for (String line : lines) {
            if (line.length() > room) line = line.substring(0, Math.max(0, room - 1)) + "…"; // a giant single line
            if (cur.length() + line.length() + 1 > room && cur.length() > 0) {
                parts.add(cur);
                cur = new StringBuilder();
                if (line.isEmpty()) continue;                // don't start a piece with a blank line
            }
            if (cur.length() > 0) cur.append('\n');
            cur.append(line);
        }
        if (cur.length() > 0) parts.add(cur);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            String mark = parts.size() > 1 ? " (" + (i + 1) + "/" + parts.size() + ")" : "";
            out.add(head + mark + "\n" + parts.get(i));
        }
        return out;
    }

    // ---------------- email ----------------

    public static String plainText(Msg m) {
        StringBuilder b = new StringBuilder();
        if (!m.page.isEmpty()) b.append(m.page).append('\n');
        b.append(m.title).append('\n');
        if (!m.intro.isEmpty()) b.append(m.intro).append('\n');
        for (Section s : m.sections) {
            b.append('\n');
            if (!s.title.isEmpty()) b.append(s.title).append('\n');
            for (Row r : s.rows) b.append(r.label.isEmpty() ? "" : r.label + ": ").append(r.value).append('\n');
        }
        if (!m.footer.isEmpty()) b.append('\n').append(m.footer).append('\n');
        return b.toString();
    }

    public static String html(Msg m) {
        String e = "font-family:Arial,Helvetica,sans-serif;";
        StringBuilder b = new StringBuilder();
        b.append("<div style=\"").append(e).append("max-width:640px;margin:0 auto;color:#1c1e21\">");
        b.append("<div style=\"background:#1877F2;color:#fff;padding:12px 16px;border-radius:10px 10px 0 0;font-size:16px;font-weight:bold\">📘 ")
                .append(esc(m.page.isEmpty() ? "FB Auto" : m.page)).append("</div>");
        b.append("<div style=\"border:1px solid #dddfe2;border-top:0;padding:16px;border-radius:0 0 10px 10px\">");
        b.append("<h2 style=\"margin:0 0 8px;font-size:19px\">").append(esc(m.title)).append("</h2>");
        if (!m.intro.isEmpty()) b.append("<p style=\"margin:0 0 12px;color:#444\">").append(esc(m.intro).replace("\n", "<br>")).append("</p>");
        for (Section s : m.sections) {
            if (s.rows.isEmpty() && s.title.isEmpty()) continue;
            if (!s.title.isEmpty())
                b.append("<h3 style=\"margin:16px 0 6px;font-size:15px;color:#1877F2\">").append(esc(s.title)).append("</h3>");
            b.append("<table style=\"border-collapse:collapse;width:100%;font-size:14px\">");
            for (Row r : s.rows) {
                b.append("<tr>");
                if (r.label.isEmpty()) {
                    b.append("<td colspan=\"2\" style=\"padding:4px 0;border-bottom:1px solid #f0f2f5\">")
                            .append(esc(r.value).replace("\n", "<br>")).append("</td>");
                } else {
                    b.append("<td style=\"padding:4px 8px 4px 0;color:#65676b;white-space:nowrap;vertical-align:top;border-bottom:1px solid #f0f2f5\">")
                            .append(esc(r.label)).append("</td><td style=\"padding:4px 0;font-weight:bold;border-bottom:1px solid #f0f2f5\">")
                            .append(esc(r.value).replace("\n", "<br>")).append("</td>");
                }
                b.append("</tr>");
            }
            b.append("</table>");
        }
        if (!m.footer.isEmpty()) b.append("<p style=\"margin:16px 0 0;color:#65676b;font-size:12px\">").append(esc(m.footer)).append("</p>");
        b.append("</div></div>");
        return b.toString();
    }

    // ---------------- checks ----------------

    private static final Pattern TOKEN = Pattern.compile("^\\d{6,12}:[A-Za-z0-9_-]{30,50}$");
    private static final Pattern URL = Pattern.compile("^https://script\\.google\\.com/(a/[^/]+/)?macros/s/[A-Za-z0-9_-]{20,}/exec/?$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$");
    private static final Pattern CHAT = Pattern.compile("^(-?\\d{3,20}|@[A-Za-z][A-Za-z0-9_]{3,})$");

    /** A Telegram bot token looks like 123456789:AAH… */
    public static boolean tokenOk(String s) { return s != null && TOKEN.matcher(s.trim()).matches(); }

    /** A Google Apps Script web app address that ends in /exec. */
    public static boolean scriptUrlOk(String s) { return s != null && URL.matcher(s.trim()).matches(); }

    public static boolean emailOk(String s) { return s != null && EMAIL.matcher(s.trim()).matches(); }

    /** A chat ID: a number (groups and channels are negative), or @channelname. */
    public static boolean chatOk(String s) { return s != null && CHAT.matcher(s.trim()).matches(); }

    /** Bot username from a token check / chat list: "@name". */
    public static String botLink(String username) {
        return username == null || username.isEmpty() ? "https://t.me/BotFather" : "https://t.me/" + username.replace("@", "");
    }

    // ---------------- retries ----------------

    /** Wait before try number {@code attempt} (1 = first retry): 1, 2, 4, 8 … minutes, at most 60. */
    public static long retryDelayMs(int attempt) {
        long min = 1L << Math.max(0, Math.min(6, attempt - 1));
        return Math.min(60, min) * 60_000L;
    }

    /** Messages that still haven't gone out after this long are dropped (and logged). */
    public static final long GIVE_UP_MS = 2L * 24 * 60 * 60_000L;

    // ---------------- Google Apps Script (email) ----------------

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    /** An 18-character secret that the script checks, so nobody else can use it to send mail. */
    public static String newSecret() {
        SecureRandom r = new SecureRandom();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 18; i++) b.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        return b.toString();
    }

    private static String js(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    /** The script to paste at script.google.com. It only sends to {@code to}, and only with {@code secret}. */
    public static String appsScript(String to, String secret) {
        return "// FB Auto — sends your reports from your own Gmail.\n"
                + "// 1) Paste all of this at script.google.com (New project), replacing what is there. Save.\n"
                + "// 2) Choose the function \"authorize\" at the top and press Run. Allow the permission.\n"
                + "// 3) Deploy > New deployment > type: Web app. Execute as: Me. Who has access: Anyone. Deploy.\n"
                + "// 4) Copy the Web app URL (it ends in /exec) into FB Auto.\n"
                + "// It only ever sends to the address below, and only when FB Auto gives the right secret.\n\n"
                + "const TO = '" + js(to.trim()) + "';\n"
                + "const SECRET = '" + js(secret) + "';\n\n"
                + "function doPost(e) {\n"
                + "  let d;\n"
                + "  try { d = JSON.parse(e.postData.contents); } catch (err) { return out({ok: false, error: 'bad request'}); }\n"
                + "  if (!d || d.secret !== SECRET) return out({ok: false, error: 'wrong secret'});\n"
                + "  if (d.ping) return out({ok: true, quota: MailApp.getRemainingDailyQuota()});\n"
                + "  MailApp.sendEmail({to: TO, subject: String(d.subject || 'FB Auto report').slice(0, 240),\n"
                + "                     body: String(d.text || ''), htmlBody: String(d.html || ''), name: 'FB Auto'});\n"
                + "  return out({ok: true, quota: MailApp.getRemainingDailyQuota()});\n"
                + "}\n\n"
                + "function doGet() { return out({ok: true, app: 'FB Auto reports'}); }\n\n"
                + "// Run this once, from the editor, to give the script permission to send mail.\n"
                + "function authorize() { Logger.log('Emails left today: ' + MailApp.getRemainingDailyQuota()); }\n\n"
                + "function out(o) {\n"
                + "  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);\n"
                + "}\n";
    }

    // ---------------- plain-language errors ----------------

    /** Turns a Telegram error into words a beginner can act on. */
    public static String telegramError(int code, String description) {
        String d = description == null ? "" : description.toLowerCase();
        if (code == 401 || d.contains("unauthorized")) return "Wrong bot token — copy it again from @BotFather";
        if (code == 404) return "Wrong bot token — copy it again from @BotFather";
        if (d.contains("chat not found")) return "Chat not found — press Start in your bot, then Find my chat ID again";
        if (d.contains("bot was blocked")) return "You blocked the bot — open it in Telegram and press Restart";
        if (d.contains("kicked") || d.contains("not a member") || d.contains("have no rights"))
            return "The bot isn't in that group/channel any more (or isn't an admin of the channel)";
        if (code == 429) return "Telegram says too many messages — will try again later";
        if (code == 409 || d.contains("webhook")) return "This bot uses a webhook — make a new bot just for FB Auto";
        if (code <= 0) return "No internet connection";
        return "Telegram error " + code + (description == null || description.isEmpty() ? "" : ": " + description);
    }

    /** Turns an email (Apps Script) error into words a beginner can act on. */
    public static String emailError(int code, String body) {
        String b = body == null ? "" : body.toLowerCase();
        if (b.contains("wrong secret"))
            return "Wrong secret — copy the script again, paste it, and deploy a New version";
        if (b.contains("<html") || b.contains("sign in") || b.contains("accounts.google"))
            return "Google showed a sign-in page — deploy the script with Who has access: Anyone";
        if (b.contains("authorization is required") || b.contains("authorize"))
            return "The script needs permission — open it, run \"authorize\" once and allow it";
        if (b.contains("service invoked too many times") || b.contains("limit exceeded"))
            return "Gmail's daily limit is reached (about 100 emails a day) — will try again later";
        if (code == 404) return "That web app address doesn't exist — copy the /exec URL again";
        if (code <= 0) return "No internet connection";
        return "Email error " + code + (body == null || body.isEmpty() ? "" : ": " + (body.length() > 120 ? body.substring(0, 119) + "…" : body));
    }
}
