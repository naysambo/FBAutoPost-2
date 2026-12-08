package com.autopost.reels;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * One look at the screen: every node of every Facebook window (Facebook sometimes puts its
 * bottom button bar or pop-ups in a separate window layer), plus whether a keyboard is open.
 * All decisions of the posting engine are made from one of these snapshots.
 */
final class Screen {

    final boolean fb;                        // Facebook is the app in front
    final AccessibilityNodeInfo root;        // active window (may be another app)
    final List<AccessibilityNodeInfo> nodes; // all Facebook nodes (empty when Facebook isn't in front)
    final boolean keyboard;

    private Screen(boolean fb, AccessibilityNodeInfo root, List<AccessibilityNodeInfo> nodes, boolean keyboard) {
        this.fb = fb;
        this.root = root;
        this.nodes = nodes;
        this.keyboard = keyboard;
    }

    static Screen read(AccessibilityService s) {
        AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
        } catch (Exception ignored) {
        }
        boolean fb = isFb(root);
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        boolean keyboard = false;
        if (fb) collect(root, nodes);
        try {
            for (AccessibilityWindowInfo w : s.getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) keyboard = true;
                AccessibilityNodeInfo r = w.getRoot();
                if (!fb || r == null || !isFb(r) || r.equals(root)) continue;
                collect(r, nodes);
            }
        } catch (Exception ignored) {
        }
        return new Screen(fb, root, nodes, keyboard);
    }

    /** The app in front, whatever it is (Facebook, or Android's photo picker / permission pop-up). */
    static Screen readAny(AccessibilityService s) {
        AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
        } catch (Exception ignored) {
        }
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        boolean keyboard = false;
        if (root != null) collect(root, nodes);
        try {
            for (AccessibilityWindowInfo w : s.getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) keyboard = true;
            }
        } catch (Exception ignored) {
        }
        return new Screen(isFb(root), root, nodes, keyboard);
    }

    /** Package of the app in front ("" if unknown). */
    String pkg() {
        return root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
    }

    /**
     * The first photo/video of a gallery grid (top-left), skipping a "Camera" tile. Items labelled as a
     * photo/video win; otherwise the top-left square tile. {@code skip}: how many first items to pass over.
     */
    AccessibilityNodeInfo firstGalleryItem(int W, int H, float density, int skip) {
        List<AccessibilityNodeInfo> tiles = new ArrayList<>();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || n.isEditable()) continue;
            n.getBoundsInScreen(r);
            float w = r.width(), h = r.height();
            if (w < 48 * density || h < 48 * density || w > W * 0.55f || r.top < H * 0.06f) continue;
            if (Math.abs(w - h) > Math.max(w, h) * 0.3f) continue;          // square-ish thumbnails only
            String l = Words.norm(textOf(n));
            if (l.contains("camera") || l.contains("record") || l.contains("take a") || l.contains("capture")
                    || l.contains("album") || l.contains("folder") || l.contains("ថត")) continue;
            boolean dup = false;                                            // nested nodes with the same box
            for (AccessibilityNodeInfo t : tiles) {
                android.graphics.Rect tr = new android.graphics.Rect();
                t.getBoundsInScreen(tr);
                if (tr.equals(r)) { dup = true; break; }
            }
            if (!dup) tiles.add(n);
        }
        final android.graphics.Rect a = new android.graphics.Rect(), b = new android.graphics.Rect();
        final float rowTol = 16 * density;
        java.util.Collections.sort(tiles, (x, y) -> {
            x.getBoundsInScreen(a);
            y.getBoundsInScreen(b);
            if (Math.abs(a.top - b.top) > rowTol) return Integer.compare(a.top, b.top);
            return Integer.compare(a.left, b.left);
        });
        List<AccessibilityNodeInfo> media = new ArrayList<>();
        for (AccessibilityNodeInfo t : tiles) {
            String l = Words.norm(textOf(t));
            if (l.contains("photo") || l.contains("video") || l.contains("image") || l.contains("taken")
                    || l.contains("រូបថត") || l.contains("វីដេអូ")) media.add(t);
        }
        List<AccessibilityNodeInfo> pick = media.isEmpty() ? tiles : media;
        return pick.size() > skip ? pick.get(skip) : null;
    }

    static boolean isFb(AccessibilityNodeInfo n) {
        return n != null && n.getPackageName() != null && Poster.FB.contentEquals(n.getPackageName());
    }

    static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n == null) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out);
    }

    /** The first visible text box. */
    AccessibilityNodeInfo edit() {
        for (AccessibilityNodeInfo n : nodes) if (n.isEditable() && n.isVisibleToUser()) return n;
        return null;
    }

    /** A visible button whose whole label is one of the words (earlier words win). */
    AccessibilityNodeInfo button(String[] words) {
        for (String w : words) {
            for (AccessibilityNodeInfo n : nodes) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                if (Words.same(n.getText(), w) || Words.same(n.getContentDescription(), w)) return n;
            }
        }
        return null;
    }

    /**
     * Facebook: a button whose label STARTS with one of the words, e.g. "Post button", "SHARE NOW ›",
     * "Post (1)". Only short labels; never "Share to …", stories or groups. Used when {@link #button} finds nothing.
     */
    AccessibilityNodeInfo looseButton(String[] words) {
        for (String w : words) {
            String wl = Words.norm(w);
            for (AccessibilityNodeInfo n : nodes) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                String l = Words.norm(textOf(n)).replaceAll("[^\\p{L}\\p{N} ]", " ").replaceAll("\\s+", " ").trim();
                if (l.isEmpty()) continue;
                boolean hit = l.equals(wl) || (l.startsWith(wl + " ") && l.length() <= wl.length() + 10);
                if (hit && !l.contains(" to ") && !l.contains("story") && !l.contains("group")) return n;
            }
        }
        return null;
    }

    /** A visible item whose short label CONTAINS one of the words (earlier words win). */
    AccessibilityNodeInfo containing(String[] words) {
        for (String w : words) {
            String wl = Words.norm(w);
            for (AccessibilityNodeInfo n : nodes) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                String t = Words.norm(n.getText()).isEmpty() ? Words.norm(n.getContentDescription()) : Words.norm(n.getText());
                if (!t.isEmpty() && t.length() <= 60 && t.contains(wl)) return n;
            }
        }
        return null;
    }

    /** True if the node, or the clickable parent that would receive a tap, is enabled. */
    static boolean enabled(AccessibilityNodeInfo n) {
        for (AccessibilityNodeInfo x = n; x != null; x = x.getParent()) {
            if (x.isClickable()) return x.isEnabled();
        }
        return n.isEnabled();
    }

    private static boolean tappable(AccessibilityNodeInfo n) {
        for (AccessibilityNodeInfo x = n; x != null; x = x.getParent()) if (x.isClickable()) return true;
        return false;
    }

    private static String label(AccessibilityNodeInfo n) {
        String t = Words.norm(n.getText());
        return t.isEmpty() ? Words.norm(Words.liteLabel(n.getContentDescription())) : t;
    }

    /**
     * The words shown on a node: its text, or — Facebook often has no text, only a spoken
     * description — its description without the "…, button" / "…, tab 6 of 6" endings.
     */
    static String textOf(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t != null && t.toString().trim().length() > 0) return t.toString().trim();
        return Words.liteLabel(n.getContentDescription());
    }

    /** Labels of visible tappable things (for decisions and for the log). */
    List<String> tappableLabels() {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || !tappable(n)) continue;
            String l = label(n);
            if (!l.isEmpty() && l.length() <= 30) out.add(l);
        }
        return new ArrayList<>(out);
    }

    String tappableSummary() {
        StringBuilder sb = new StringBuilder();
        for (String l : tappableLabels()) {
            if (sb.length() > 300) break;
            sb.append(sb.length() == 0 ? "" : " | ").append(l);
        }
        return sb.length() == 0 ? "(nothing)" : sb.toString();
    }

    /**
     * A pop-up that hides everything else: its "close"/"dismiss" (X) is the only labelled tappable thing.
     * (When other buttons are visible we don't tap a close — the Reels editor's own X would cancel the reel.)
     */
    AccessibilityNodeInfo onlyClose() {
        AccessibilityNodeInfo close = null;
        int others = 0;
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || !tappable(n)) continue;
            String l = label(n);
            if (l.isEmpty()) continue;
            if (l.equals("close") || l.equals("dismiss") || l.equals("×") || l.equals("x") || l.equals("បិទ")) {
                if (close == null) close = n;
            } else {
                others++;
            }
        }
        return others == 0 ? close : null;
    }

    /** All texts on screen (text + description), for earnings and error detection. */
    List<String> texts() {
        List<String> out = new ArrayList<>();
        for (AccessibilityNodeInfo n : nodes) {
            if (n.getText() != null && n.getText().length() > 0) out.add(n.getText().toString());
            if (n.getContentDescription() != null && n.getContentDescription().length() > 0) {
                out.add(n.getContentDescription().toString());
            }
        }
        return out;
    }

    boolean shows(String[] words) {
        for (String t : texts()) {
            String l = Words.norm(t);
            if (l.length() > 120) continue;
            for (String w : words) if (l.contains(Words.norm(w))) return true;
        }
        return false;
    }

    AccessibilityNodeInfo scrollable() {
        for (AccessibilityNodeInfo n : nodes) if (n.isScrollable() && n.isVisibleToUser()) return n;
        return null;
    }

    /**
     * Facebook's text-background swatches (the row of coloured squares), left to right.
     * First: items labelled with "background"; otherwise: a row of 5+ small, square, unlabelled tappable items.
     */
    List<AccessibilityNodeInfo> swatches(float density) {
        List<AccessibilityNodeInfo> labelled = new ArrayList<>();
        java.util.Map<Integer, List<AccessibilityNodeInfo>> rows = new java.util.HashMap<>();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || n.isEditable() || !n.isClickable()) continue;
            n.getBoundsInScreen(r);
            float w = r.width() / density, hgt = r.height() / density;
            boolean small = w >= 16 && w <= 90 && hgt >= 16 && hgt <= 90 && Math.abs(w - hgt) <= Math.max(w, hgt) * 0.3f;
            if (!small) continue;
            String l = label(n);
            if (l.contains("background") && !l.contains("choose") && !l.equals("background")) {
                labelled.add(n);
            } else if (l.isEmpty()) {
                int key = Math.round(r.centerY() / (8 * density));
                List<AccessibilityNodeInfo> row = rows.get(key);
                if (row == null) rows.put(key, row = new ArrayList<>());
                row.add(n);
            }
        }
        List<AccessibilityNodeInfo> pick = labelled.size() >= 3 ? labelled : new ArrayList<>();
        if (pick.isEmpty()) {
            for (List<AccessibilityNodeInfo> row : rows.values()) if (row.size() >= 5 && row.size() > pick.size()) pick = row;
        }
        final android.graphics.Rect a = new android.graphics.Rect(), b = new android.graphics.Rect();
        java.util.Collections.sort(pick, (x, y) -> {
            x.getBoundsInScreen(a);
            y.getBoundsInScreen(b);
            return Integer.compare(a.left, b.left);
        });
        return pick;
    }

    /** A visible item whose whole text is exactly this name. */
    AccessibilityNodeInfo named(String name) {
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || n.isEditable()) continue;
            if (Words.same(n.getText(), name) || Words.same(n.getContentDescription(), name)) return n;
        }
        return null;
    }

    /** Is this name shown in the top part of the screen (the menu's profile card)? */
    boolean nameAtTop(String name, int screenH) {
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || n.isEditable()) continue;
            if (!Words.same(n.getText(), name) && !Words.same(n.getContentDescription(), name)) continue;
            n.getBoundsInScreen(r);
            if (r.top < screenH * 0.35f) return true;
        }
        return false;
    }

    /** The topmost wide tappable card (the menu's profile card with your name), or null. */
    AccessibilityNodeInfo topCard(int screenW, int screenH) {
        AccessibilityNodeInfo best = null;
        int bestTop = Integer.MAX_VALUE;
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || !n.isClickable()) continue;
            n.getBoundsInScreen(r);
            if (r.width() < screenW * 0.5f || r.height() > screenH * 0.2f || r.top > screenH * 0.4f) continue;
            if (r.top < bestTop) {
                bestTop = r.top;
                best = n;
            }
        }
        return best;
    }

    /** Short visible texts with their vertical position (for reading profile names). */
    java.util.LinkedHashMap<String, Integer> textsWithTop() {
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser() || n.isEditable()) continue;
            String t = textOf(n);   // Facebook: names are often only in the description
            if (t.isEmpty() || t.length() > 60) continue;
            n.getBoundsInScreen(r);
            if (!out.containsKey(t)) out.put(t, r.top);
        }
        return out;
    }
}
