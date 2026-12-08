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
            "memories", "saved", "feeds", "events", "dismiss", "more", "page", "your pages", "other accounts",
            "create new profile or page", "go to accounts center", "accounts center", "meta", "switch profile",
            "selected", "checked", "current profile", "ម៉ឺនុយ"};

    /** Things only the ⌄ profile switcher shows: one of them on screen = the switcher is open. */
    public static final String[] SWITCHER_SHEET = {"create new profile or page", "other accounts",
            "go to accounts center", "accounts center", "view all", "create new page", "add account",
            "log into another account", "switch profile", "your profiles"};

    /** A check mark next to the active profile. */
    private static final String[] CHECK = {"✓", "✔", "☑", "selected", "checked", "current profile", "active profile",
            "currently active", "check mark", "checkmark"};

    /** True when the labels show the ⌄ profile switcher (sheet or page). */
    public static boolean switcherOpen(List<String[]> items) {
        for (String[] it : items) {
            String n = Words.norm(it[0]);
            for (String w : SWITCHER_SHEET) if (n.equals(w) || n.startsWith(w + " ")) return true;
        }
        return false;
    }

    /**
     * The profile/Page that is active in the ⌄ profile switcher: the one Android reports as selected/checked,
     * or labelled "…, selected", or next to a ✓; otherwise the first one (Facebook lists the active one first).
     * @param items each {label, left, top, right, bottom, flag}; flag "1" = selected/checked
     */
    public static String active(List<String[]> items, int screenH) {
        // 1) selected/checked by Android, or "Name, selected"
        for (String[] it : items) {
            boolean flagged = it.length > 5 && "1".equals(it[5]);
            String low = Words.norm(it[0]);
            if (flagged || low.endsWith(", selected")) {
                String n = clean(it[0]);
                if (n != null) return n;
            }
        }
        // 2) the name nearest to a check mark (same row, or the row just above it)
        for (String[] ck : items) {
            String low = Words.norm(ck[0]);
            boolean isCheck = false;
            for (String c : CHECK) if (low.equals(Words.norm(c)) || low.equals(c)) { isCheck = true; break; }
            if (!isCheck) continue;
            int cy = (i(ck[2]) + i(ck[4])) / 2;
            String best = null;
            int bestD = Integer.MAX_VALUE;
            for (String[] it : items) {
                if (it == ck) continue;
                String n = clean(it[0]);
                if (n == null || isTag(it[0])) continue;
                int t = i(it[2]), b = i(it[4]);
                if (t > i(ck[4])) continue;                       // names below the check don't count
                int d = Math.abs((t + b) / 2 - cy);
                if (d < bestD && d < screenH / 8) { best = n; bestD = d; }
            }
            if (best != null) return best;
        }
        // 3) the first profile in the list (Facebook puts the active one first)
        String best = null;
        int bestTop = Integer.MAX_VALUE;
        for (String[] it : items) {
            String n = clean(it[0]);
            if (n == null || isTag(it[0])) continue;
            if (i(it[2]) < bestTop) { best = n; bestTop = i(it[2]); }
        }
        return best;
    }

    private static boolean isTag(String label) {
        String n = Words.norm(label);
        return n.equals("page") || n.startsWith("view all") || n.contains("accounts center") || n.startsWith("create new");
    }

    /**
     * @param items each {label, left, top, right, bottom} of a visible thing on the menu screen
     * @param screenH screen height in pixels
     * @return the name, or null if none was recognised
     */
    public static String find(List<String[]> items, int screenH) {
        // 0) Facebook labels the ACTIVE profile/Page "MUO Feed, see your profile"; other profiles are buttons like
        //    "Yara Sim, switch into your profile" (seen on the user's tablet, Dec 8).
        String own = activeFromMenu(items);
        if (own != null) return own;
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

    /** The name in "X, see your profile" (or "X, view your profile") on ☰ Menu = the active profile/Page. */
    public static String activeFromMenu(List<String[]> items) {
        for (String[] it : items) {
            String lab = it[0] == null ? "" : it[0].replace('\n', ' ').trim();
            String low = lab.toLowerCase(Locale.ROOT);
            for (String k : new String[]{", see your profile", ", view your profile", ", go to your profile"}) {
                int at = low.lastIndexOf(k);
                if (at > 0 && low.substring(at + k.length()).trim().isEmpty()) {
                    String n = lab.substring(0, at).trim();
                    if (n.length() >= 2 && n.length() <= 60 && n.matches(".*\\p{L}.*")) return n;
                }
            }
        }
        return null;
    }

    /** "Yara Sim, View your profile" → "Yara Sim"; null when it isn't a name. */
    static String clean(String label) {
        if (label == null) return null;
        String s = label.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        String low = s.toLowerCase(Locale.ROOT);
        int comma = s.indexOf(',');
        if (comma > 0) {
            String rest = low.substring(comma + 1);
            if (rest.contains("switch into") || rest.contains("switch to")) return null;   // another profile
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
                || n.contains("see all") || n.contains("switch") || n.startsWith("view all")
                || n.contains("accounts center") || n.startsWith("create new") || n.contains("profile or page"))
            return null;
        return s;
    }

    private static int i(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }
}
