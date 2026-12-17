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


    /**
     * Facebook draws its own screen and often gives a button no text, only a spoken description such as
     * "Menu, tab 6 of 6", "Post, button", "Cambodia Food, double tap to activate". This returns the plain label
     * ("Menu", "Post", "Cambodia Food"), keeping the original letters. Plain texts come back unchanged.
     */
    public static String liteLabel(CharSequence cs) {
        if (cs == null) return "";
        String t = cs.toString().replaceAll("[\\u00A0\\u2007\\u202F\\u2009\\u200A]", " ")
                .replaceAll("[\\u200B\\u200C\\u200D\\u2060\\uFEFF]", "").trim();
        String before;
        do {
            before = t;
            t = t.replaceFirst("(?i)[,.]?\\s*(tab|item)\\s+\\d+\\s+of\\s+\\d+\\s*$", "")
                    .replaceFirst("(?i)[,.]?\\s*double[- ]tap to [^,]*$", "")
                    .replaceFirst("(?i),\\s*(button|link|heading|image|selected|not selected|checked|not checked"
                            + "|expanded|collapsed|switch|tab|in list)\\s*$", "")
                    .trim();
        } while (!t.equals(before));
        return t;
    }

    /**
     * A Recent-apps card that belongs to the full Facebook app: its label contains "facebook" but not "lite"
     * (Facebook Lite), "messenger", or "auto" (this app's own card: "FB Auto" / "Facebook Auto Post").
     */
    public static boolean isFacebookCard(CharSequence label) {
        String l = norm(label);
        return l.contains("facebook") && !l.contains("lite") && !l.contains("messenger") && !l.contains("auto");
    }
}
