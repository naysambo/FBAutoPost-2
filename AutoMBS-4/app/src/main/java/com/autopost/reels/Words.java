package com.autopost.reels;

import java.util.Locale;

/** Matching Facebook's on-screen labels (no Android classes, so it's unit-testable). */
public final class Words {
    private Words() {
    }

    /** Lower-case, ordinary spaces only (Facebook uses non-breaking and invisible spaces), trimmed. */
    public static String norm(CharSequence cs) {
        if (cs == null) return "";
        String t = cs.toString()
                .replace('\u2019', '\'').replace('\u2018', '\'')
                .replaceAll("[\\u00A0\\u2007\\u202F\\u2009\\u200A]", " ")
                .replaceAll("[\\u200B\\u200C\\u200D\\u2060\\uFEFF]", "")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
        return t;
    }

    /**
     * Removes a leading number followed by "." or "-" from a caption:
     * "0139.Oh ya know" → "Oh ya know", "0124- Sunset" → "Sunset", "12 - Hello" → "Hello".
     * Kept as they are: numbers without "." or "-" after them ("2024 was great"), and numbers like
     * "1.5 million" or "12-25 party" (a digit right after the "." or "-").
     */
    public static String cleanCaption(String s) {
        if (s == null) return "";
        String out = s.replaceFirst("^\\s*\\d+\\s*[.\\-–—](?!\\d)\\s*", "");
        return out.trim().isEmpty() ? s.trim() : out.trim();
    }

    /** "Share now" matches "Share now", "share now", "Share now, button", "Share now button". */
    public static boolean same(CharSequence cs, String word) {
        String l = norm(cs), w = norm(word);
        if (l.isEmpty()) return false;
        return l.equals(w) || l.startsWith(w + ",") || l.equals(w + " button") || l.startsWith(w + " button,");
    }


    private static final String[] NOT_NAMES = {"create", "add ", "see ", "switch", "setting", "log out", "log in",
            "close", "cancel", "profile", "menu", "notification", "help", "privacy", "friends", "groups", "memories",
            "saved", "reels", "marketplace", "feeds", "events", "shortcuts", "see more", "done", "online", "meta ",
            "manage", "dashboard", "upgrades", "support", "accounts center", "view all", "view more", "show all",
            "show more", "see all", "other account", "search", "more options", "go back", "ប្តូរ", "បង្កើត", "បិទ"};

    /** Could this text be the name of a Facebook profile or Page (not a menu item, badge or button)? */
    public static boolean looksLikeName(String t) {
        String l = norm(t);
        if (isBadge(l)) return false;
        if (l.length() < 2 || l.length() > 60) return false;
        if (l.matches("[0-9+ ,.:%]+")) return false;   // badges like "9+", counts, times
        for (String b : NOT_NAMES) if (l.contains(b)) return false;
        for (String b : NOT_NAMES_EXACT) if (l.equals(b)) return false;
        return true;
    }

    private static final String[] UI_WORDS = {"people follow", "follow this", "people like this", "recently visited",
            "create new", "create a ", "view all", "view more", "show all",
            "show more", "see all", "see more", "other account", "search", "switch profile", "settings", "log out",
            "log in", "add account", "add profile", "cancel", "close", "more options", "go back", "បង្កើត", "ប្តូរ"};

    /**
     * Lighter check for the full "Your Pages" list, where the ☰ Menu isn't on screen: a Page may well be
     * called "Funny Reels" or "Daily Help Tips", so only obvious buttons and section titles are left out.
     */
    public static boolean looksLikePageName(String t) {
        String l = norm(t);
        if (l.length() < 2 || l.length() > 80) return false;
        if (isBadge(l)) return false;
        if (l.matches("[0-9+ ,.:%()]+")) return false;
        for (String b : UI_WORDS) if (l.contains(b)) return false;
        for (String b : NOT_NAMES_EXACT) if (l.equals(b)) return false;
        return !isExpander(t);
    }

    private static final String[] LIST_STOPS = {"recently visited", "pages you might like", "discover", "suggested", "pages you may like", "liked pages",
            "invites", "people also", "more pages", "followed pages", "pages you follow", "following",
            "recommended", "popular", "ស្វែងរក"};

    /** A section title on Facebook's Pages screen after which the Pages are NOT yours (suggestions, liked…). */
    public static boolean isListStop(CharSequence t) {
        String l = norm(t);
        if (l.isEmpty() || l.length() > 40) return false;
        for (String w : LIST_STOPS) if (l.startsWith(w)) return true;
        return false;
    }

    private static final String[] LIST_NOISE = {"people follow", "follow this", "people like this", "follower", " likes", "like this", "message", "notification",
            "insights", "promote", "boost", "invite", "new post", "create", "manage", "professional", "dashboard",
            "meta business", "ad center", "· ", " ·", "•"};

    /** A line on the Pages screen that is a Page's name (not "Page · Food", "1.2K followers", a tab or a button). */
    public static boolean looksLikeListedPage(String t) {
        if (!looksLikePageName(t) || isListStop(t)) return false;
        String l = norm(t);
        for (String w : LIST_NOISE) if (l.contains(w)) return false;
        if (l.matches("\\d+[smhdw]") || l.matches("[0-9.,]+[km]?\\+?")) return false;   // "2h", "1.2K"
        return true;
    }

    /** Unread badges and counters shown next to a Page: "6 new", "99+ new", "3 new notifications", "New", "២ ថ្មី". */
    static boolean isBadge(String l) {
        String x = l.replace("+", " ").replaceAll("[()\\[\\]•·]", " ").replaceAll("\\s+", " ").trim();
        return x.matches("([0-9០-៩.,]+ ?[km]? ?)?(new|news|unread|ថ្មី)( (notifications?|messages?|posts?|updates?|items?))?")
                || x.matches("[0-9០-៩.,]+ ?[km]? ?(notifications?|messages?|updates?|unread|ថ្មី)");
    }

    /** Section titles in Facebook's profile list that are never a profile or Page. */
    private static final String[] NOT_NAMES_EXACT = {"your account", "your accounts", "facebook page", "home",
            "content", "inbox", "more", "create", "follow", "following", "like", "liked", "message", "see all",
            "page", "pages", "your pages", "your pages and profiles",
            "profiles", "back", "more", "all", "home", "ទំព័រ"};

    private static final String[] EXPAND = {"view all", "see all", "view more", "see more", "show all", "show more",
            "មើលទាំងអស់", "មើលច្រើនទៀត"};

    /** "View all (53)", "See more Pages"… — a button that expands the profile/Page list. */
    public static boolean isExpander(CharSequence t) {
        String l = norm(t);
        if (l.isEmpty() || l.length() > 40) return false;
        for (String e : EXPAND) if (l.startsWith(e)) return true;
        return false;
    }
}
