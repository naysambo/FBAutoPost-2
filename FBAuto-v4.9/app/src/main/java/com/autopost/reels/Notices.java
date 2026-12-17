package com.autopost.reels;

import java.util.Locale;

/**
 * Sorting Facebook's own notifications into report types (plain Java, unit-tested), in English and Khmer.
 * The phone gets them from Facebook's notifications (no web page is opened, nothing is marked as read).
 */
public final class Notices {
    private Notices() {}

    public static final String COPYRIGHT = "copyright", VIOLATION = "violation", RESTRICTION = "restriction",
            SECURITY = "security", RECOMMEND = "recommend", MONEY = "money", APPEAL = "appeal", OTHER = "other";

    /** All kept types, in the order they are shown. */
    public static final String[] TYPES = {COPYRIGHT, VIOLATION, RESTRICTION, SECURITY, RECOMMEND, MONEY, APPEAL, OTHER};

    public static String label(String type) {
        switch (type) {
            case COPYRIGHT: return "©️ Copyright";
            case VIOLATION: return "🚫 Violation";
            case RESTRICTION: return "⛔ Restriction";
            case SECURITY: return "🔐 Security";
            case RECOMMEND: return "📉 Recommendations";
            case MONEY: return "💰 Monetization";
            case APPEAL: return "⚖️ Appeals";
            default: return "ℹ️ Other";
        }
    }

    /** These four are sent at once and marked ‼️. */
    public static boolean important(String type) {
        return COPYRIGHT.equals(type) || VIOLATION.equals(type) || RESTRICTION.equals(type) || SECURITY.equals(type);
    }

    private static final String[] W_COPYRIGHT = {"copyright", "rights manager", "intellectual property", "matched content",
            "content you don't own", "music in your", "audio is unavailable", "muted", "រក្សាសិទ្ធិ", "កម្មសិទ្ធិបញ្ញា"};
    private static final String[] W_VIOLATION = {"community standards", "violat", "goes against", "go against",
            "against our", "we removed", "was removed", "has been removed", "removed your", "took down", "strike",
            "warning", "spam", "false information", "partly false", "fact-check", "បំពាន", "ដកចេញ", "ការព្រមាន"};
    private static final String[] W_RESTRICTION = {"restrict", "restricted", "limited", "limits", "suspended",
            "disabled", "unpublished", "can't post", "cannot post", "can't go live", "can't use", "temporarily blocked",
            "ineligible", "not eligible", "account status", "page status", "at risk", "ដាក់កម្រិត", "ផ្អាក", "បិទ"};
    private static final String[] W_SECURITY = {"log in", "login", "logged in", "new device", "password",
            "security", "suspicious", "two-factor", "2fa", "confirm it's you", "confirm it’s you", "verify",
            "verification", "someone tried", "recovery", "សុវត្ថិភាព", "ពាក្យសម្ងាត់", "ចូលគណនី", "ផ្ទៀងផ្ទាត់"};
    private static final String[] W_RECOMMEND = {"recommend", "recommendation", "distribution", "won't be shown",
            "shown to fewer", "reach is", "fewer people", "ណែនាំ", "ចែកចាយ"};
    private static final String[] W_MONEY = {"monetiz", "monetis", "earning", "payout", "payment", "paid", "bonus",
            "facebook stars", "sent you stars", "received stars", "ads on reels", "in-stream", "subscriptions", "creator fund", " tax ", "tax info", "invoice", "revenue",
            "ប្រាក់ចំណូល", "ការរកប្រាក់", "ទូទាត់", "ប្រាក់"};
    private static final String[] W_APPEAL = {"appeal", "request a review", "requested a review", "review decision",
            "decision", "disagree", "we reviewed", "reviewed your", "ប្តឹងឧទ្ធរណ៍", "ពិនិត្យឡើងវិញ"};

    /** Everyday notifications that aren't reported. */
    private static final String[] W_IGNORE = {"liked", "likes your", "reacted", "commented", "replied", "comment on",
            "mentioned you", "tagged you", "friend request", "accepted your", "people you may know", "birthday",
            "in the group", "posted in", "group", "insight", "people reached", "views on", "viewed your", "followers",
            "new follower", "followed you", "started following", "shared your", "shared a", "is live", "went live",
            "memories", "on this day", "suggested", "invited you", "story", "marketplace", "event", "poke",
            "uploading", "upload", "posting", "your reel is ready", "your post is", "your video is ready",
            "ចូលចិត្ត", "បញ្ចេញមតិ", "ឆ្លើយតប", "ថ្ងៃខួបកំណើត", "មិត្តភក្តិ", "ក្រុម", "បានចែករំលែក"};

    /** "Your reel goes against … · 2h" → "Your reel goes against …" (time, extra spaces and line breaks removed). */
    public static String clean(String title, String text) {
        String t = title == null ? "" : title.trim(), x = text == null ? "" : text.trim();
        String s = x.isEmpty() ? t : t.isEmpty() || t.equalsIgnoreCase("facebook") || x.startsWith(t) ? x : t + ": " + x;
        s = s.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        s = s.replaceAll("\\s*[·•]\\s*(\\d+\\s*(s|m|h|d|w|y|min|mins|hr|hrs|hours?|days?|weeks?|minutes?|seconds?)|just now|yesterday)\\s*(ago)?$", "");
        s = s.replaceAll("\\s+(\\d+\\s*(minutes?|hours?|days?|weeks?)\\s+ago|just now|yesterday)$", "");
        return s.trim();
    }

    private static boolean has(String l, String[] words) {
        for (String w : words) if (l.contains(w)) return true;
        return false;
    }

    /**
     * The report type of a notice, or null when it's an everyday notification that isn't reported.
     * @param ownWords your own words (one per line or comma): a notice with one of them is always kept
     */
    public static String classify(String notice, String ownWords) {
        String l = notice == null ? "" : notice.toLowerCase(Locale.ROOT);
        if (l.isEmpty()) return null;
        if (has(l, W_COPYRIGHT)) return COPYRIGHT;
        if (has(l, W_SECURITY) && !l.contains("comment")) return SECURITY;
        if (has(l, W_VIOLATION)) return VIOLATION;
        if (has(l, W_RESTRICTION)) return RESTRICTION;
        if (has(l, W_APPEAL)) return APPEAL;
        if (has(l, W_RECOMMEND)) return RECOMMEND;
        if (has(l, W_MONEY)) return MONEY;
        if (ownWords != null) {
            for (String w : ownWords.split("[,\\n]")) {
                String t = w.trim().toLowerCase(Locale.ROOT);
                if (!t.isEmpty() && l.contains(t)) return OTHER;
            }
        }
        if (has(l, W_IGNORE)) return null;
        return OTHER;
    }

    /** A key for spotting the same notice again: type + the words without numbers. */
    public static String key(String type, String notice) {
        String n = Words.norm(notice).replaceAll("[0-9]+", "#").replaceAll("\\s+", " ");
        if (n.length() > 160) n = n.substring(0, 160);
        return type + "|" + n;
    }
}
