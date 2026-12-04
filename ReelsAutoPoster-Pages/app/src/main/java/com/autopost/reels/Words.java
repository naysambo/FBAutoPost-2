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
            "manage", "dashboard", "upgrades", "support", "accounts center", "ប្តូរ", "បង្កើត", "បិទ"};

    /** Could this text be the name of a Facebook profile or Page (not a menu item, badge or button)? */
    public static boolean looksLikeName(String t) {
        String l = norm(t);
        if (l.length() < 2 || l.length() > 60) return false;
        if (l.matches("[0-9+ ,.:%]+")) return false;   // badges like "9+", counts, times
        for (String b : NOT_NAMES) if (l.contains(b)) return false;
        return true;
    }
}
