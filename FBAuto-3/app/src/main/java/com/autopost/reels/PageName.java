package com.autopost.reels;

import java.util.List;
import java.util.Locale;

/**
 * Finds the name of the profile/Page Facebook is using, on Facebook's ☰ Menu: the name card at the top
 * ("Yara Sim" with the round picture and the ⌄ profile switcher). Plain Java, unit-tested.
 */
public final class PageName {
    private PageName() {}

    /** Labels of the profile switcher button next to the name. */
    private static final String[] SWITCHER = {"switch profile", "see all profiles", "profile switcher",
            "switch account", "switch between", "your profiles", "all profiles", "switch to"};

    /** Words on the menu that are never a name. */
    private static final String[] NOT_A_NAME = {"menu", "search", "your shortcuts", "shortcuts", "see more",
            "see less", "notifications", "settings", "settings and privacy", "settings & privacy", "home", "facebook",
            "back", "create", "close", "messenger", "help and support", "log out", "friends", "pages", "groups",
            "reels", "video", "marketplace", "profile", "your profile", "creator dashboard", "professional dashboard",
            "memories", "saved", "feeds", "events", "dismiss", "more", "ម៉ឺនុយ"};

    /**
     * @param items each {label, left, top, right, bottom} of a visible thing on the menu screen
     * @param screenH screen height in pixels
     * @return the name, or null if none was recognised
     */
    public static String find(List<String[]> items, int screenH) {
        // 1) the text on the same row as the profile switcher (⌄), to its left
        for (String[] sw : items) {
            String l = Words.norm(sw[0]);
            boolean isSwitch = false;
            for (String k : SWITCHER) if (l.contains(k)) { isSwitch = true; break; }
            if (!isSwitch) continue;
            int st = i(sw[2]), sb = i(sw[4]), sl = i(sw[1]);
            int cy = (st + sb) / 2, tol = Math.max((sb - st), screenH / 25);
            String best = null;
            int bestRight = Integer.MIN_VALUE;
            for (String[] it : items) {
                if (it == sw) continue;
                int t = i(it[2]), b = i(it[4]), r = i(it[3]);
                if (Math.abs((t + b) / 2 - cy) > tol || r > sl + 10) continue;
                String n = clean(it[0]);
                if (n != null && r > bestRight) { best = n; bestRight = r; }
            }
            if (best != null) return best;
        }
        // 2) the topmost name-like text above "Your shortcuts" (or in the top third of the screen)
        int cutoff = screenH / 3;
        for (String[] it : items) {
            if (Words.norm(it[0]).equals("your shortcuts")) cutoff = Math.min(cutoff, i(it[2]));
        }
        String best = null;
        int bestTop = Integer.MAX_VALUE, bestLeft = Integer.MAX_VALUE;
        for (String[] it : items) {
            int t = i(it[2]), lft = i(it[1]);
            if (t >= cutoff) continue;
            String n = clean(it[0]);
            if (n == null) continue;
            if (t < bestTop - 4 || (Math.abs(t - bestTop) <= 4 && lft < bestLeft)) {
                best = n; bestTop = t; bestLeft = lft;
            }
        }
        return best;
    }

    /** "Yara Sim, View your profile" → "Yara Sim"; null when it isn't a name. */
    static String clean(String label) {
        if (label == null) return null;
        String s = label.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        String low = s.toLowerCase(Locale.ROOT);
        int comma = s.indexOf(',');
        if (comma > 0) {
            String rest = low.substring(comma + 1);
            if (rest.contains("profile") || rest.contains("double tap") || rest.contains("button")
                    || rest.contains("tab") || rest.contains("selected")) {
                s = s.substring(0, comma).trim();
                low = s.toLowerCase(Locale.ROOT);
            } else {
                return null;                                   // a sentence, not a name
            }
        }
        for (String suffix : new String[]{"'s profile picture", "'s profile", " profile picture", " view your profile"}) {
            if (low.endsWith(suffix)) {
                s = s.substring(0, s.length() - suffix.length()).trim();
                low = s.toLowerCase(Locale.ROOT);
            }
        }
        if (low.startsWith("go to ") || low.startsWith("view ") || low.startsWith("open ")) return null;
        if (s.length() < 2 || s.length() > 60) return null;
        if (!s.matches(".*\\p{L}.*")) return null;              // "9+", "12"
        String n = Words.norm(s);
        for (String w : NOT_A_NAME) if (n.equals(w)) return null;
        if (n.contains("notification") || n.contains("unread") || n.contains("online") || n.contains("search")
                || n.contains("see all") || n.contains("switch")) return null;
        return s;
    }

    private static int i(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }
}
