package com.autopost.reels;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds things on a SCREENSHOT of Facebook. Facebook draws most of its screens as one picture and does
 * not tell Android what is on them (the Log shows "Buttons: (nothing)"), so the app looks at the pixels:
 * the grey "What's on your mind?" box, the green Photos/videos icon, the gallery tiles, the wide blue Post button.
 * Plain Java on an ARGB pixel array (w × h, a small copy of the screen) so it can be unit-tested.
 * Every method returns points/boxes in the SAME (small) pixel space; the caller scales them to the screen.
 */
final class Vision {
    private Vision() {
    }

    static int r(int c) { return (c >> 16) & 0xFF; }
    static int g(int c) { return (c >> 8) & 0xFF; }
    static int b(int c) { return c & 0xFF; }

    static boolean near(int a, int c, int tol) {
        return Math.abs(r(a) - r(c)) <= tol && Math.abs(g(a) - g(c)) <= tol && Math.abs(b(a) - b(c)) <= tol;
    }

    static boolean neutral(int c) {
        int mx = Math.max(r(c), Math.max(g(c), b(c))), mn = Math.min(r(c), Math.min(g(c), b(c)));
        return mx - mn <= 16;
    }

    /** Facebook blue (light and dark themes): #1877F2, #0866FF, #2D88FF… */
    static boolean blue(int c) {
        return b(c) >= 190 && r(c) <= 90 && g(c) >= 70 && g(c) <= 170;
    }

    /** The green of the Photos/videos icon (#45BD62 and similar). */
    static boolean green(int c) {
        return g(c) >= 140 && g(c) - r(c) >= 25 && g(c) - b(c) >= 35;
    }

    /**
     * The "What's on your mind?" box: a wide grey rounded bar near the top, different from the background at
     * the screen's left edge, 45–95 % of the width (the tab bar and top bar are full width). The text inside
     * breaks the rows through it, so rows above/below the text are enough. Returns {x, y} of its centre.
     */
    static int[] composerPill(int[] px, int w, int h) {
        int y0 = (int) (h * 0.04f), y1 = (int) (h * 0.32f);
        int top = -1, bottom = -1, rows = 0, minS = w, maxE = 0;
        for (int y = y0; y < y1; y++) {
            int bg = px[y * w + 1];
            int bestS = -1, bestE = -1, x = 0;
            while (x < w) {
                int c = px[y * w + x], s = x;
                while (x < w && near(px[y * w + x], c, 6)) x++;
                int len = x - s;
                // rows through the words are cut by them: half the width is still a lot
                if (len >= w * 0.35f && len <= w * 0.95f && neutral(c) && !near(c, bg, 5)) {
                    bestS = s;
                    bestE = x - 1;
                    break;
                }
                if (x == s) x++;
            }
            if (bestS < 0) {
                if (top >= 0 && y - bottom > h * 0.012f) {              // the band ended
                    if (rows >= 5 && bottom - top >= h * 0.015f) break;
                    top = -1;
                    rows = 0;
                    minS = w;
                    maxE = 0;
                }
                continue;
            }
            if (top < 0) top = y;
            bottom = y;
            rows++;
            minS = Math.min(minS, bestS);
            maxE = Math.max(maxE, bestE);
        }
        if (top < 0 || rows < 5 || bottom - top < h * 0.015f || maxE - minS < w * 0.45f) return null;
        return new int[]{(minS + maxE) / 2, (top + bottom) / 2};
    }

    /**
     * A wide blue button (Post, Next, Done at the bottom): rows below {@code fromY} where at least 55 % of the
     * pixels are Facebook blue (its white text doesn't matter). Returns {x, y} of its centre.
     */
    static int[] blueBar(int[] px, int w, int h, int fromY) {
        int top = -1, bottom = -1, minX = w, maxX = 0;
        for (int y = Math.max(0, fromY); y < h; y++) {
            int n = 0, lo = w, hi = 0;
            for (int x = 0; x < w; x++) {
                if (blue(px[y * w + x])) {
                    n++;
                    if (x < lo) lo = x;
                    if (x > hi) hi = x;
                }
            }
            if (n >= w * 0.55f) {
                if (top < 0) top = y;
                bottom = y;
                minX = Math.min(minX, lo);
                maxX = Math.max(maxX, hi);
            } else if (top >= 0) {
                break;
            }
        }
        if (top < 0 || bottom - top < h * 0.012f) return null;
        return new int[]{(minX + maxX) / 2, (top + bottom) / 2};
    }

    /**
     * Blue text/button in the top right corner (Next / Done / Post in a top bar). Returns its centre or null.
     */
    static int[] blueTopRight(int[] px, int w, int h) {
        int n = 0;
        long sx = 0, sy = 0;
        for (int y = (int) (h * 0.025f); y < h * 0.11f; y++) {
            for (int x = (int) (w * 0.6f); x < w; x++) {
                if (blue(px[y * w + x])) {
                    n++;
                    sx += x;
                    sy += y;
                }
            }
        }
        if (n < 12) return null;
        return new int[]{(int) (sx / n), (int) (sy / n)};
    }

    /**
     * The green Photos/videos icon at the left edge (x < 9 % of the width), first one below {@code fromY}.
     * Returns {x, y} of the icon's centre.
     */
    static int[] greenIcon(int[] px, int w, int h, int fromY, int toY) {
        int top = -1, bottom = -1, gap = 0;
        long sx = 0;
        int n = 0;
        for (int y = Math.max(0, fromY); y < Math.min(h, toY); y++) {
            int rowN = 0;
            for (int x = 0; x < w * 0.09f; x++) {
                if (green(px[y * w + x])) {
                    rowN++;
                    sx += x;
                    n++;
                }
            }
            if (rowN >= 2) {
                if (top < 0) top = y;
                bottom = y;
                gap = 0;
            } else if (top >= 0 && ++gap > 3) {
                break;
            }
        }
        if (top < 0 || n < 6) return null;
        return new int[]{(int) (sx / n), (top + bottom) / 2};
    }

    /**
     * Gallery tiles: square pictures separated by thin plain gaps. Finds the first rows of tiles (top to bottom,
     * left to right), at most {@code max}. Each box is {left, top, right, bottom}.
     */
    static List<int[]> gridTiles(int[] px, int w, int h, int max) {
        List<int[]> tiles = new ArrayList<>();
        int y = (int) (h * 0.07f);
        int end = (int) (h * 0.97f);
        while (y < end && tiles.size() < max) {
            while (y < end && plainRow(px, w, y)) y++;           // gap rows
            int t = y;
            while (y < end && !plainRow(px, w, y)) y++;          // a band of content
            int bt = y - 1;
            int bh = bt - t + 1;
            if (bh < w * 0.10f || bh > w * 0.7f) continue;        // header / text, or too tall for a tile row
            // columns inside the band that are plain (the vertical gaps between tiles)
            int x = 0;
            List<int[]> row = new ArrayList<>();
            while (x < w) {
                while (x < w && plainCol(px, w, x, t, bt)) x++;
                int l = x;
                while (x < w && !plainCol(px, w, x, t, bt)) x++;
                int rr = x - 1, tw = rr - l + 1;
                if (tw >= bh * 0.65f && tw <= bh * 1.5f) row.add(new int[]{l, t, rr, bt});
            }
            if (row.size() >= 2) {
                for (int[] tile : row) if (tiles.size() < max) tiles.add(tile);
            }
        }
        return tiles;
    }

    private static boolean plainRow(int[] px, int w, int y) {
        int c = px[y * w + w / 2];
        for (int x = 0; x < w; x += 3) if (!near(px[y * w + x], c, 10)) return false;
        return true;
    }

    /** A gap column: the same colour as the gap row just above the band (a plain Camera tile is not a gap). */
    private static boolean plainCol(int[] px, int w, int x, int t, int bt) {
        int c = px[Math.max(0, t - 1) * w + x];
        for (int y = t; y <= bt; y += 3) if (!near(px[y * w + x], c, 10)) return false;
        return true;
    }

    /** How "busy" a box is (standard deviation of brightness). A Camera tile is almost plain (small value). */
    static double busy(int[] px, int w, int[] box) {
        double s = 0, s2 = 0;
        int n = 0;
        for (int y = box[1]; y <= box[3]; y += 2) {
            for (int x = box[0]; x <= box[2]; x += 2) {
                int c = px[y * w + x];
                double l = 0.299 * r(c) + 0.587 * g(c) + 0.114 * b(c);
                s += l;
                s2 += l * l;
                n++;
            }
        }
        if (n == 0) return 0;
        double m = s / n;
        return Math.sqrt(Math.max(0, s2 / n - m * m));
    }

    /** A 4×4 colour signature of a box (48 numbers) — to recognise our own picture among the tiles. */
    static int[] signature(int[] px, int w, int[] box) {
        int[] sig = new int[48];
        int bw = box[2] - box[0] + 1, bh = box[3] - box[1] + 1;
        for (int gy = 0; gy < 4; gy++) {
            for (int gx = 0; gx < 4; gx++) {
                long sr = 0, sg = 0, sb = 0;
                int n = 0;
                int x0 = box[0] + gx * bw / 4, x1 = box[0] + (gx + 1) * bw / 4;
                int y0 = box[1] + gy * bh / 4, y1 = box[1] + (gy + 1) * bh / 4;
                for (int y = y0; y < y1; y += 2) {
                    for (int x = x0; x < x1; x += 2) {
                        int c = px[y * w + x];
                        sr += r(c);
                        sg += g(c);
                        sb += b(c);
                        n++;
                    }
                }
                int k = (gy * 4 + gx) * 3;
                if (n > 0) {
                    sig[k] = (int) (sr / n);
                    sig[k + 1] = (int) (sg / n);
                    sig[k + 2] = (int) (sb / n);
                }
            }
        }
        return sig;
    }

    static int distance(int[] a, int[] b) {
        int d = 0;
        for (int i = 0; i < a.length && i < b.length; i++) d += Math.abs(a[i] - b[i]);
        return d;
    }

    /**
     * Which tile to tap: the one that looks most like our picture ({@code mine}, may be null), else the first
     * tile that isn't almost plain (a Camera tile). Returns an index into {@code tiles}, or -1.
     */
    static int pickTile(int[] px, int w, List<int[]> tiles, int[] mine) {
        if (tiles.isEmpty()) return -1;
        if (mine != null) {
            int best = -1, bestD = Integer.MAX_VALUE;
            for (int i = 0; i < tiles.size(); i++) {
                int d = distance(signature(px, w, tiles.get(i)), mine);
                if (d < bestD) {
                    bestD = d;
                    best = i;
                }
            }
            if (best >= 0 && bestD <= 48 * 45) return best;     // close enough (average ≤ 45 per colour value)
        }
        for (int i = 0; i < tiles.size(); i++) if (busy(px, w, tiles.get(i)) >= 12) return i;
        return 0;
    }

    /** Dark/coloured "ink" on a light background, or light ink on a dark one. */
    private static boolean ink(int c, int bg) {
        int l = (r(c) * 3 + g(c) * 6 + b(c)) / 10, lb = (r(bg) * 3 + g(bg) * 6 + b(bg)) / 10;
        return Math.abs(l - lb) >= 45 || (!neutral(c) && !near(c, bg, 40));
    }

    /**
     * Facebook's tab row (Home, Messenger, Reels, Notifications, … Professional dashboard): the row of
     * icons just above the "What's on your mind?" box. Returns {x, y} of its RIGHTMOST icon (the dashboard
     * chart), or null.
     */
    static int[] rightmostTab(int[] px, int w, int h) {
        int[] pill = composerPill(px, w, h);
        int limit = pill != null ? pill[1] - (int) (h * 0.03f) : (int) (h * 0.14f);
        int y0 = (int) (h * 0.025f);
        // bands of rows with ink, from the top down to just above the grey box
        List<int[]> bands = new ArrayList<>();
        int top = -1;
        for (int y = y0; y < limit; y++) {
            int bg = px[y * w + 1], n = 0;
            for (int x = 0; x < w; x += 2) if (ink(px[y * w + x], bg)) n++;
            boolean has = n >= 2 && n < w / 2 * 0.9f;              // not a full-width line
            if (has && top < 0) top = y;
            if (!has && top >= 0) {
                bands.add(new int[]{top, y - 1});
                top = -1;
            }
        }
        if (top >= 0) bands.add(new int[]{top, limit - 1});
        int[] tab = null;
        for (int i = bands.size() - 1; i >= 0; i--) {             // the lowest real band = the tabs
            int[] b = bands.get(i);
            if (b[1] - b[0] >= h * 0.012f) { tab = b; break; }
        }
        if (tab == null) return null;
        // rightmost cluster of ink columns inside that band
        int right = -1, left = -1, gap = 0;
        for (int x = w - 2; x >= w / 2; x--) {
            int n = 0;
            for (int y = tab[0]; y <= tab[1]; y++) if (ink(px[y * w + x], px[y * w + 1])) n++;
            if (n >= 2) {
                if (right < 0) right = x;
                left = x;
                gap = 0;
            } else if (right >= 0 && ++gap > w * 0.012f) {
                break;
            }
        }
        if (right < 0) return null;
        return new int[]{(left + right) / 2, (tab[0] + tab[1]) / 2};
    }

    /**
     * Facebook's ☰ menu icon: three equal, evenly spaced dark bars near the top of the screen.
     * Returns its centre {x, y} (the rightmost one if several), or null.
     */
    static int[] hamburger(int[] px, int w, int h) {
        int maxY = Math.max(1, (int) (h * 0.16f));
        int minLen = Math.max(4, (int) (w * 0.022f)), maxLen = Math.max(minLen + 1, (int) (w * 0.08f));
        // dark runs per row
        java.util.List<int[]> runs = new java.util.ArrayList<>();       // {y, x0, x1}
        for (int y = 0; y < maxY; y++) {
            int x = 0;
            while (x < w) {
                if (!darkInk(px[y * w + x])) { x++; continue; }
                int x0 = x;
                while (x < w && darkInk(px[y * w + x])) x++;
                int len = x - x0;
                if (len >= minLen && len <= maxLen) runs.add(new int[]{y, x0, x - 1});
            }
        }
        // join runs on neighbouring rows into bars {yTop, yBottom, x0, x1}
        java.util.List<int[]> bars = new java.util.ArrayList<>();
        for (int[] r : runs) {
            int[] hit = null;
            for (int[] b : bars) {
                if (b[1] == r[0] - 1 && Math.abs(b[2] - r[1]) <= 2 && Math.abs(b[3] - r[2]) <= 2) { hit = b; break; }
            }
            if (hit != null) hit[1] = r[0];
            else bars.add(new int[]{r[0], r[0], r[1], r[2]});
        }
        int maxThick = Math.max(2, (int) (h * 0.008f)), maxGap = Math.max(4, (int) (w * 0.035f));
        int[] best = null;
        for (int i = 0; i < bars.size(); i++) {
            int[] a = bars.get(i);
            if (a[1] - a[0] + 1 > maxThick) continue;
            for (int j = 0; j < bars.size(); j++) {
                int[] b = bars.get(j);
                if (j == i || b[0] <= a[1] || !sameSpan(a, b) || b[1] - b[0] + 1 > maxThick) continue;
                int g1 = (b[0] + b[1]) - (a[0] + a[1]);                 // twice the centre distance
                if (g1 < 4 || g1 > 2 * maxGap) continue;
                for (int k = 0; k < bars.size(); k++) {
                    int[] c = bars.get(k);
                    if (k == i || k == j || c[0] <= b[1] || !sameSpan(a, c) || c[1] - c[0] + 1 > maxThick) continue;
                    int g2 = (c[0] + c[1]) - (b[0] + b[1]);
                    if (Math.abs(g2 - g1) > 3) continue;
                    int[] pt = {(a[2] + a[3]) / 2, (b[0] + b[1]) / 2};
                    if (best == null || pt[0] > best[0]) best = pt;
                }
            }
        }
        return best;
    }

    private static boolean sameSpan(int[] a, int[] b) {
        return Math.abs(a[2] - b[2]) <= 2 && Math.abs(a[3] - b[3]) <= 2;
    }

    private static boolean darkInk(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return (r * 299 + g * 587 + b * 114) / 1000 < 110;
    }
}
