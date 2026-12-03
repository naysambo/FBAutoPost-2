package com.autopost.reels;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Posts one reel by operating the Facebook app (Android accessibility):
 * hands the video to Facebook's Reels screen, taps Next, types the caption, taps Share.
 */
public class Poster extends AccessibilityService {

    public static final String FB = "com.facebook.katana";

    // Words on Facebook's buttons (English + Khmer). Earlier words win.
    static final String[] SHARE_WORDS = {"Share now", "Share reel", "Share", "Post", "Publish",
            "ចែករំលែកឥឡូវនេះ", "ចែករំលែក", "បង្ហោះ"};
    static final String[] NEXT_WORDS = {"Next", "បន្ទាប់"};
    // Pop-ups to close. "Keep editing" answers a "Discard reel?" question safely; never "Discard".
    static final String[] DISMISS_WORDS = {"Keep editing", "Continue editing", "Not now", "Got it", "Skip", "OK", "Allow",
            "ពេលក្រោយ", "យល់ព្រម"};
    static final String[] ERROR_WORDS = {"something went wrong", "couldn't", "can't share", "cannot share",
            "not supported", "try again later", "មានបញ្ហា"};

    public interface Listener {
        void onChange();
    }

    private static Poster instance;
    private static Listener listener;
    private static final List<String> LOG = new ArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static Poster get() {
        return instance;
    }

    public static boolean isOn() {
        return instance != null;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    public static synchronized List<String> log() {
        return new ArrayList<>(LOG);
    }

    public static void logLine(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + msg;
        synchronized (Poster.class) {
            LOG.add(line);
            if (LOG.size() > 200) LOG.remove(0);
        }
        notifyUi();
    }

    private static void notifyUi() {
        final Listener l = listener;
        if (l != null) MAIN.post(l::onChange);
    }

    // ---------- one reel at a time ----------

    private enum Step { IDLE, UNLOCKING, OPENING, EDITING, CONFIRM, UPLOADING, FINISHING, EARNINGS }

    private static final long TICK = 1500;
    private static final long EDIT_TIMEOUT = 75_000;
    private static final long NO_UPLOAD_GRACE = 60_000;
    private static final long UPLOAD_MAX = 45 * 60_000L;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Step step = Step.IDLE;
    private long stepAt, nextAt, tappedAt;
    private Folder.Video video;
    private String caption;
    private boolean scheduled; // true = from the schedule, false = Post now
    private Prefs.Config cfg;
    private int method;          // position in ORDER
    // Ways to hand the video to Facebook, in the order tried:
    // 1 = Facebook's "reel" share target, 0 = official SHARE_TO_REEL (often needs an App ID), 2 = normal video share.
    // This reel's order: the way that worked last time goes first (see Prefs.shareOrder).
    private int[] order = Prefs.shareOrder(-1);
    private boolean typed, retried, loggedButtons;
    private long shareSeenAt, lastClearAt;
    private int clearTaps, shareTaps, closeTaps;
    private int lastClearWay = -1, clearWays;
    private static final String[] CLEAR_NAMES = {"switching away and back", "tapping the screen", "pressing Back"};
    private int typeTries, nextTaps, dismissTaps, lastPct = -1;
    private PowerManager.WakeLock wake;
    private boolean pendingEarnings;
    private final java.util.Set<String> earnClicked = new java.util.HashSet<>();
    private long lastPassive;
    private static final long EARNINGS_EVERY = 6 * 60 * 60_000L;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (step == Step.IDLE) return;
            try {
                tick();
            } catch (Exception e) {
                logLine("Error: " + e.getMessage());
            }
            h.postDelayed(this, TICK);
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        String v = "?";
        try {
            v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        logLine("Ready: FB Auto v" + v + " can operate Facebook");
    }

    @Override
    public void onDestroy() {
        instance = null;
        h.removeCallbacksAndMessages(null);
        releaseWake();
        super.onDestroy();
        notifyUi();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        // When idle: if you open your earnings in Facebook yourself, save the amount.
        long now = System.currentTimeMillis();
        if (step != Step.IDLE || now - lastPassive < 3000) return;
        lastPassive = now;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null || !FB.contentEquals(root.getPackageName())) return;
            readEarnings(root, true);
        } catch (Exception ignored) {
        }
    }

    /** Saves the earnings amount if this Facebook screen shows one. */
    private boolean readEarnings(AccessibilityNodeInfo root, boolean passive) {
        List<String> texts = new ArrayList<>();
        collectTexts(root, texts);
        if (passive && !Earnings.looksLikeDashboard(texts)) return false;
        Earnings.Earning e = Earnings.findEarning(texts);
        if (e == null) return false;
        if (Earnings.saveEarning(this, e)) logLine("💰 Earnings: " + e.text + " (" + e.label + ")");
        Earnings.setLastEarningCheck(this);
        notifyUi();
        return true;
    }

    // Words for finding the way to the earnings (English + Khmer). Matched as "label contains word".
    static final String[] MENU_WORDS = {"Menu", "ម៉ឺនុយ"};
    // Known names first; then ANY item with "Dashboard" in it (Facebook renames it from time to time).
    static final String[] DASHBOARD_WORDS = {"Creator Dashboard", "Professional dashboard", "Creator studio",
            "ផ្ទាំងគ្រប់គ្រងអ្នកបង្កើត", "ផ្ទាំងគ្រប់គ្រងអ្នកជំនាញ", "Dashboard", "ផ្ទាំងគ្រប់គ្រង"};
    static final String[] EARNINGS_WORDS = {"Approximate earnings", "Estimated earnings", "Earnings", "Monetization",
            "Monetisation", "Content monetization", "ប្រាក់ចំណូល", "ការរកប្រាក់"};

    private boolean viaMenu, dashOpened;
    private int menuTaps, scrolls;

    /**
     * Opens Facebook's Professional dashboard and reads the earnings (after the current reel, if busy).
     * First tries the earnings link; if Facebook doesn't open the dashboard from it, goes there like a
     * person would: Menu → Professional dashboard → Monetization / Earnings.
     */
    public void refreshEarnings() {
        if (isBusy()) {
            pendingEarnings = true;
            logLine("Will read earnings after this reel");
            return;
        }
        pendingEarnings = false;
        earnClicked.clear();
        viaMenu = false;
        dashOpened = false;
        menuTaps = 0;
        scrolls = 0;
        video = null;
        wakeUp();
        unlockThen(this::startEarnings);
        h.removeCallbacks(ticker);
        h.postDelayed(ticker, TICK);
    }

    private void startEarnings() {
        Intent link = new Intent(Intent.ACTION_VIEW, Uri.parse(Earnings.earningsLink(this)));
        link.setPackage(FB);
        link.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        boolean opened = false;
        boolean customLink = !Earnings.DEFAULT_LINK.equals(Earnings.earningsLink(this));
        if (customLink && getPackageManager().resolveActivity(link, 0) != null) {
            try {
                startActivity(link);
                opened = true;
            } catch (Exception ignored) {
            }
        }
        if (!opened && !openFacebookHome()) {
            logLine("Facebook app not found");
            finish();
            return;
        }
        logLine("Reading your earnings…");
        set(Step.EARNINGS);
        nextAt = System.currentTimeMillis() + 5000;
    }

    /** Starts Facebook fresh on its home screen, then the menu route is used. */
    private boolean openFacebookHome() {
        Intent home = getPackageManager().getLaunchIntentForPackage(FB);
        if (home == null) return false;
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(home);
        viaMenu = true;
        scrolls = 0;
        return true;
    }

    private void earningsTick(long now) {
        if (now - stepAt > 90_000) {
            logLine("Couldn't find the earnings amount — open it once in Facebook yourself and it will be saved");
            Earnings.setLastEarningCheck(this);
            finish();
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        boolean fb = root != null && root.getPackageName() != null && FB.contentEquals(root.getPackageName());
        if (!fb) {
            if (!viaMenu && now - stepAt > 10_000) {
                logLine("Going to ☰ Menu → Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        // 1) The amount is on screen: done.
        if (readEarnings(root, false)) {
            finish();
            return;
        }
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all);
        List<String> texts = new ArrayList<>();
        collectTexts(root, texts);

        // 2) "Professional dashboard" is visible (in the menu): open it.
        if (!dashOpened) {
            AccessibilityNodeInfo d = findContains(all, DASHBOARD_WORDS);
            if (d != null && click(d)) {
                dashOpened = true;
                scrolls = 0;
                logLine("Opened " + (d.getText() != null ? d.getText() : d.getContentDescription()));
                nextAt = now + 5000;
                return;
            }
        }
        // 3) On the dashboard: open Monetization / Earnings, or scroll to find it.
        if (dashOpened || Earnings.looksLikeDashboard(texts)) {
            for (String w : EARNINGS_WORDS) {
                if (earnClicked.contains(w)) continue;
                AccessibilityNodeInfo n = findContains(all, new String[]{w});
                if (n != null && click(n)) {
                    earnClicked.add(w);
                    scrolls = 0;
                    nextAt = now + 4000;
                    return;
                }
            }
            scroll(root, now);
            return;
        }
        // 4) Link didn't lead to the dashboard: start again from Facebook's home screen.
        if (!viaMenu) {
            if (now - stepAt > 8_000) {
                logLine("Going to ☰ Menu → Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        // 5) Open Facebook's Menu (☰ / profile tab) — once, or again if scrolling found nothing.
        if (menuTaps == 0 || (scrolls >= 12 && menuTaps < 3)) {
            AccessibilityNodeInfo m = findMenu(all);
            if (m != null && click(m)) {
                menuTaps++;
                scrolls = 0;
                nextAt = now + 3000;
                return;
            }
        }
        // 6) Scroll the menu to reach "Professional dashboard".
        scroll(root, now);
    }

    private void scroll(AccessibilityNodeInfo root, long now) {
        if (scrolls >= 12) return;
        AccessibilityNodeInfo sc = findScrollable(root);
        if (sc != null && sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) scrolls++;
        nextAt = now + 2000;
    }

    /** A visible node with a short label containing one of the words (earlier words win). */
    private AccessibilityNodeInfo findContains(List<AccessibilityNodeInfo> all, String[] words) {
        for (String w : words) {
            String wl = w.toLowerCase(Locale.ROOT);
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                CharSequence t = n.getText() != null && n.getText().length() > 0 ? n.getText() : n.getContentDescription();
                if (t != null && t.length() <= 60 && t.toString().toLowerCase(Locale.ROOT).contains(wl)) return n;
            }
        }
        return null;
    }

    /**
     * Facebook's menu button: the ☰ at the top-left (tablets/new layout) or the Menu tab at the bottom.
     * Its label contains "menu" — e.g. "Menu", "Open menu", "Menu, tab 6 of 6". Exact "Menu" wins.
     */
    private AccessibilityNodeInfo findMenu(List<AccessibilityNodeInfo> all) {
        AccessibilityNodeInfo partial = null;
        for (String w : MENU_WORDS) {
            String wl = w.toLowerCase(Locale.ROOT);
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser()) continue;
                for (CharSequence t : new CharSequence[]{n.getContentDescription(), n.getText()}) {
                    if (t == null || t.length() > 40) continue;
                    String l = t.toString().trim().toLowerCase(Locale.ROOT);
                    if (l.equals(wl)) return n;
                    if (partial == null && l.contains(wl)) partial = n;
                }
            }
        }
        return partial;
    }

    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isScrollable() && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo r = findScrollable(n.getChild(i));
            if (r != null) return r;
        }
        return null;
    }

    @Override
    public void onInterrupt() {
    }

    public boolean isBusy() {
        return step != Step.IDLE;
    }

    /** What the app is doing, for the main screen. */
    public String status() {
        if (step == Step.IDLE) return "";
        if (step == Step.UNLOCKING) return "Waking the screen and unlocking…";
        if (step == Step.EARNINGS) return viaMenu ? "Going to ☰ Menu → Dashboard → Earnings…"
                : "Reading your earnings in Facebook…";
        String n = video == null ? "" : video.name;
        switch (step) {
            case OPENING: return "Opening Facebook Reels for " + n + "…";
            case EDITING: return "Posting " + n + " (Next → caption → Share)…";
            case CONFIRM: return "Checking " + n + " was shared…";
            case UPLOADING:
                int pc = Uploads.percent();
                return "Facebook is uploading " + n + (Uploads.isUploading() && pc >= 0 ? " — " + pc + "%" : "…");
            default: return "Finishing " + n + "…";
        }
    }

    /** Picks a random video and posts it as a reel. Returns false if busy or nothing to post. */
    public boolean postNext(String why) {
        if (isBusy()) {
            logLine("Still posting the previous reel");
            return false;
        }
        cfg = Prefs.load(this);
        video = Folder.pickRandom(this, cfg);
        if (video == null) {
            logLine(cfg.folder.isEmpty() ? "Choose a video folder first" : "No videos in the folder");
            return false;
        }
        caption = Folder.caption(this, cfg, video);
        scheduled = "Scheduled".equals(why);
        logLine("▶ " + why + ": " + video.name + "  (caption: \"" + shorten(caption, 40) + "\")");
        wakeUp();
        unlockThen(() -> {
            method = 0;
            order = Prefs.shareOrder(Prefs.goodShareWay(this));
            open();
        });
        h.removeCallbacks(ticker);
        h.postDelayed(ticker, TICK);
        notifyUi();
        return true;
    }

    public void stop() {
        pendingEarnings = false;
        wokeIt = false; // you're holding the phone: don't lock it
        if (!isBusy()) return;
        logLine("Stopped");
        finish();
    }

    private void set(Step s) {
        step = s;
        stepAt = System.currentTimeMillis();
        notifyUi();
    }

    // ---------- opening Facebook with the video ----------

    private void open() {
        typed = false;
        loggedButtons = false;
        shareSeenAt = 0;
        lastClearAt = 0;
        clearTaps = 0;
        closeTaps = 0;
        lastClearWay = -1;
        clearWays = 0;
        shareTaps = 0;
        typeTries = 0;
        nextTaps = 0;
        dismissTaps = 0;
        Uri uri = MediaProvider.uriFor(video);
        Intent i = null;
        while (i == null && method <= 2) {
            i = buildIntent(order[method], uri);
            if (i == null) method++;
        }
        if (i == null) {
            fail("Facebook app not found or it can't accept videos");
            return;
        }
        grantUriPermission(FB, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
            int kind = order[method];
            logLine((kind == 0 ? "Opened Facebook Reels (official share)" : kind == 1 ? "Opened Facebook (reel share)" : "Opened Facebook (video share)")
                    + (method == 0 && Prefs.goodShareWay(this) == kind ? " — the way that worked last time" : ""));
        } catch (Exception e) {
            method++;
            if (method <= 2) {
                open();
                return;
            }
            fail("Couldn't open Facebook: " + e.getMessage());
            return;
        }
        set(Step.OPENING);
        nextAt = System.currentTimeMillis() + 5000;
    }

    private Intent buildIntent(int m, Uri uri) {
        PackageManager pm = getPackageManager();
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (m == 0) {
            // Facebook's official "share to Reels" entry point.
            Intent i = new Intent("com.facebook.reels.SHARE_TO_REEL");
            i.setDataAndType(uri, "video/*");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            if (!cfg.appId.trim().isEmpty()) i.putExtra("com.facebook.platform.extra.APPLICATION_ID", cfg.appId.trim());
            i.setPackage(FB);
            i.addFlags(flags);
            return pm.resolveActivity(i, 0) != null ? i : null;
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("video/*");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setPackage(FB);
        send.addFlags(flags);
        ResolveInfo pick = null;
        for (ResolveInfo r : pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)) {
            String name = r.activityInfo.name.toLowerCase(Locale.ROOT);
            CharSequence l = r.loadLabel(pm);
            String label = l == null ? "" : l.toString().toLowerCase(Locale.ROOT);
            boolean reel = name.contains("reel") || label.contains("reel");
            boolean other = name.contains("story") || name.contains("group") || name.contains("messenger")
                    || label.contains("story") || label.contains("group");
            if (m == 1 && reel) { pick = r; break; }
            if (m == 2 && !reel && !other) {
                if (pick == null || name.contains("default") || label.contains("feed")) pick = r;
            }
        }
        if (pick == null) return null;
        send.setComponent(new ComponentName(pick.activityInfo.packageName, pick.activityInfo.name));
        return send;
    }

    /** Tries the next way of opening Facebook, or gives up. */
    private void nextMethod(String why) {
        logLine(why);
        performGlobalAction(GLOBAL_ACTION_BACK);
        method++;
        if (method > 2) {
            fail(why);
            return;
        }
        logLine("Trying another way to share…");
        h.postDelayed(this::open, 1500);
        set(Step.OPENING);
        nextAt = Long.MAX_VALUE;
    }

    // ---------- the posting steps ----------

    private void tick() {
        long now = System.currentTimeMillis();
        if (now < nextAt) return;
        if (step == Step.UNLOCKING) {
            unlockTick(now);
            return;
        }
        if (step == Step.EARNINGS) {
            earningsTick(now);
            return;
        }
        if (step == Step.UPLOADING) {
            checkUpload(now);
            return;
        }
        if (step == Step.FINISHING) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        boolean fb = root != null && root.getPackageName() != null && FB.contentEquals(root.getPackageName());

        if (step == Step.OPENING) {
            if (fb) set(Step.EDITING);
            else if (now - stepAt > 20_000) nextMethod("Facebook didn't open");
            return;
        }
        if (step == Step.CONFIRM) {
            if (!fb || (findEditable(root) == null && find(root, SHARE_WORDS) == null)) {
                shared();
            } else if (now - stepAt > 6_000 && shareTaps < 3) {
                // Still on the same screen: an overlay probably caught the tap. Clear it and tap Share again.
                shareTaps++;
                clearOverlay(findEditable(root));
                set(Step.EDITING);
                nextAt = now + 2000;
            } else if (now - stepAt > 15_000) {
                fail("Share was tapped but Facebook didn't finish");
            }
            return;
        }
        // EDITING
        if (now - stepAt > EDIT_TIMEOUT) {
            nextMethod("Couldn't find Facebook's Share button");
            return;
        }
        if (!fb) {
            // While switching away and back, Facebook is briefly not on screen: that's expected.
            if (lastClearWay == 0 && now - lastClearAt < 8000) return;
            if (now - stepAt > 10_000) nextMethod("Facebook closed before sharing");
            return;
        }
        List<String> texts = new ArrayList<>();
        collectTexts(root, texts);
        AccessibilityNodeInfo edit = findEditable(root);
        if (edit == null && containsAny(texts, ERROR_WORDS)) {
            nextMethod("Facebook showed an error");
            return;
        }
        // 1) Close tips/pop-ups ("Not now", "Got it"…)
        if (dismissTaps < 6) {
            AccessibilityNodeInfo d = find(root, DISMISS_WORDS);
            if (d != null && click(d)) {
                dismissTaps++;
                nextAt = now + 1500;
                return;
            }
        }
        // 1b) A pop-up covers everything and its only button is "close" (X): close it.
        //     (Only when it's the ONLY button — the Reels editor's own X would cancel the reel.)
        if (closeTaps < 4) {
            AccessibilityNodeInfo x = onlyCloseButton(root);
            if (x != null && click(x)) {
                closeTaps++;
                logLine("Closed Facebook's pop-up (X)");
                nextAt = now + 2000;
                return;
            }
        }
        // 2) Type the caption when the caption box is on screen
        if (edit != null && !typed && !caption.isEmpty()) {
            type(edit);
            nextAt = now + 1500;
            return;
        }
        // 3) Share
        AccessibilityNodeInfo share = find(root, SHARE_WORDS);
        if (share != null && lastClearWay >= 0) {
            // The last clearing way worked: use it first from now on.
            if (Prefs.goodClearWay(this) != lastClearWay) Prefs.setGoodClearWay(this, lastClearWay);
            logLine("Grey screen cleared (" + CLEAR_NAMES[lastClearWay] + ")");
            lastClearWay = -1;
        }
        boolean ready = typed || caption.isEmpty() || nextTaps >= 4;
        if (share != null && ready && !enabled(share) && shareSeenAt == 0) shareSeenAt = now;
        if (share != null && ready && (enabled(share) || now - shareSeenAt > 8000)) {
            Uploads.resetResult();
            if (click(share)) {
                tappedAt = System.currentTimeMillis();
                retried = false;
                lastPct = -1;
                logLine("Tapped Share");
                set(Step.CONFIRM);
                nextAt = now + 4000;
            }
            return;
        }
        // 3b) Next (Reels editor → Reel Settings). Also brings us back if Back went one screen too far.
        if (share == null && nextTaps < 8) {
            AccessibilityNodeInfo next = find(root, NEXT_WORDS);
            if (next != null && enabled(next) && click(next)) {
                nextTaps++;
                typed = false; // re-check the caption on the next screen (retyped only if it was lost)
                typeTries = 0;
                nextAt = now + 3000;
                return;
            }
        }
        // 3c) No Share button although the caption is in: Facebook's grey overlay is probably covering
        //     the screen. Press Back to close it (a tap is used as a backup), then look again.
        boolean blocked = share == null && edit == null && now - stepAt > 8000; // screen hidden behind something
        if (share == null && ((ready && (typed || nextTaps > 0)) || blocked) && clearTaps < 6 && now - lastClearAt > 2000) {
            clearOverlay(edit);
            lastClearAt = now;
            nextAt = now + (lastClearWay == 0 ? 4000 : 1500);
            return;
        }
        if (!loggedButtons && now - stepAt > 30_000) {
            loggedButtons = true;
            logLine("No Share button yet. Buttons on screen: " + buttonsOnScreen(root));
        }
    }

    private void type(AccessibilityNodeInfo edit) {
        CharSequence cur = edit.getText();
        String first = caption.length() > 12 ? caption.substring(0, 12) : caption;
        if (cur != null && cur.toString().contains(first)) {
            typed = true;
            logLine("Caption entered");
            return;
        }
        typeTries++;
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (typeTries <= 2) {
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, caption);
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        } else {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("caption", caption));
            edit.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        }
        if (typeTries > 5) {
            typed = true;
            logLine("Couldn't confirm the caption, sharing anyway");
        }
    }

    private void shared() {
        if (Uploads.isConnected()) {
            logLine("Shared — following Facebook's upload…");
            set(Step.UPLOADING);
        } else {
            success(false, "shared");
        }
    }

    private void checkUpload(long now) {
        Uploads.Result r = Uploads.result();
        if (r != Uploads.Result.NONE && Uploads.resultAt() > tappedAt) {
            if (now - Uploads.resultAt() < 5000) return; // a failure may still replace "finished"
            if (r == Uploads.Result.SUCCESS) {
                success(true, "upload confirmed");
            } else if (!retried && Uploads.retryLastFailure()) {
                retried = true;
                tappedAt = now;
                set(Step.UPLOADING);
            } else {
                fail("upload failed: " + Uploads.resultText());
            }
            return;
        }
        boolean seen = Uploads.lastUploadSeenAt() > tappedAt;
        if (seen) {
            int pc = Uploads.percent();
            if (pc >= 0 && pc / 25 != lastPct / 25) {
                lastPct = pc;
                logLine("Uploading… " + pc + "%");
            }
            notifyUi();
        }
        if (!seen && now - stepAt > NO_UPLOAD_GRACE) {
            success(false, "shared (no upload notification)");
        } else if (now - stepAt > UPLOAD_MAX) {
            Prefs.recordFailure(this, video.name, "still uploading after 45 min (file kept)");
            logLine("Upload still running after 45 min; file kept");
            finish();
        }
    }

    // ---------- results ----------

    private void success(boolean confirmed, String note) {
        Prefs.recordSuccess(this, video.name, note, scheduled);
        if (Prefs.goodShareWay(this) != order[method]) Prefs.setGoodShareWay(this, order[method]); // use it first next time
        if (System.currentTimeMillis() - Earnings.lastEarningCheck(this) > EARNINGS_EVERY) pendingEarnings = true;
        logLine("✅ Posted " + video.name + (scheduled
                ? " (" + Prefs.scheduledToday(this) + " of " + cfg.perDay + " scheduled today)" : " (Post now)"));
        if (Prefs.KEEP.equals(cfg.afterPost)) {
            finish();
            return;
        }
        if (!confirmed) {
            Folder.queueCleanup(this, video); // wait 15 min so Facebook can finish uploading
            MAIN.postDelayed(() -> Folder.runPendingCleanup(getApplicationContext()), Folder.CLEANUP_DELAY_MS + 30_000);
            logLine((Prefs.MOVE.equals(cfg.afterPost) ? "Will move " : "Will delete ") + video.name + " in 15 minutes");
            finish();
            return;
        }
        set(Step.FINISHING);
        final Folder.Video v = video;
        final Prefs.Config k = cfg;
        final Context app = getApplicationContext();
        new Thread(() -> {
            Folder.afterPost(app, k, v);
            MAIN.post(this::finish);
        }, "after-post").start();
    }

    private void fail(String why) {
        if (video != null) Prefs.recordFailure(this, video.name, (scheduled ? "scheduled · " : "post now · ") + why);
        logLine("❌ Not posted: " + why);
        if (step == Step.EDITING || step == Step.CONFIRM) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            h.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_BACK), 600);
        }
        finish();
    }

    private void finish() {
        step = Step.IDLE;
        afterUnlock = null;
        h.removeCallbacks(ticker);
        h.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_HOME), 1500);
        releaseWake();
        notifyUi();
        if (pendingEarnings) {
            // An earnings check follows; the lock happens after that one.
            h.postDelayed(() -> { if (!isBusy()) refreshEarnings(); }, 4000);
            return;
        }
        if (wokeIt) {
            wokeIt = false;
            if (Prefs.load(this).lockAfter && android.os.Build.VERSION.SDK_INT >= 28) {
                h.postDelayed(() -> {
                    if (!isBusy() && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) logLine("🔒 Done — phone locked again");
                }, 3000);
            }
        }
    }

    // ---------- screen: wake up and remove a no-passcode lock ----------

    private Runnable afterUnlock;
    private int unlockTries;
    private boolean wokeIt; // true when this job had to wake/unlock the phone → lock it again afterwards

    private boolean screenReady() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return pm.isInteractive() && (km == null || !km.isKeyguardLocked());
    }

    /** Runs {@code then} once the screen is on and the lock screen is gone (waits/retries if needed). */
    private void unlockThen(Runnable then) {
        if (screenReady()) {
            then.run();
            return;
        }
        afterUnlock = then;
        unlockTries = 0;
        wokeIt = true;
        logLine("Waking the screen…");
        set(Step.UNLOCKING);
        nextAt = System.currentTimeMillis() + 1500;
    }

    private void unlockTick(long now) {
        if (screenReady()) {
            logLine("Screen on and unlocked");
            Runnable r = afterUnlock;
            afterUnlock = null;
            if (r != null) r.run();
            return;
        }
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardSecure() && km.isKeyguardLocked() && now - stepAt > 6000) {
            afterUnlock = null;
            fail("the phone is locked with a PIN/pattern/fingerprint — set Screen lock to Swipe or None");
            return;
        }
        if (now - stepAt > 30_000) {
            afterUnlock = null;
            fail("couldn't unlock the screen");
            return;
        }
        unlockTries++;
        if (unlockTries % 2 == 1) {
            // Ask Android to turn the screen on and dismiss the (no-passcode) lock screen.
            startActivity(new Intent(this, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else {
            // Still there: swipe it up like a finger.
            swipeUp();
        }
        nextAt = now + 2500;
    }

    /**
     * Clears Facebook's grey overlay. An open keyboard is closed with Back. Otherwise the ways are
     * tried in the order that worked before (default: switch away and back, tap the screen, Back).
     */
    private void clearOverlay(AccessibilityNodeInfo edit) {
        if (keyboardOpen()) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            clearTaps++;
            lastClearWay = -1;
            logLine("Pressed Back to close the keyboard");
            return;
        }
        int[] order = Prefs.clearOrder(Prefs.goodClearWay(this));
        int way = order[clearWays % order.length];
        clearWays++;
        lastClearWay = way;
        if (way == 0) {
            switchAwayAndBack();
        } else if (way == 1) {
            clearTap(edit);
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK);
            clearTaps++;
            logLine("Pressed Back to clear Facebook's grey screen");
        }
    }

    /**
     * Leaves Facebook for the recent-apps screen and comes straight back (taps the Facebook card),
     * which makes Facebook redraw its screen without the grey overlay.
     */
    private void switchAwayAndBack() {
        clearTaps++;
        logLine("Switching away from Facebook and back…");
        performGlobalAction(GLOBAL_ACTION_RECENTS);
        h.postDelayed(() -> {
            // Prefer the Facebook card if the recent-apps screen tells us where it is.
            AccessibilityNodeInfo card = null;
            try {
                for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r == null) continue;
                    List<AccessibilityNodeInfo> all = new ArrayList<>();
                    collect(r, all);
                    for (AccessibilityNodeInfo n : all) {
                        String d = norm(n.getContentDescription()) + " " + norm(n.getText());
                        if (n.isVisibleToUser() && d.contains("facebook") && !d.contains("close")
                                && !d.contains("app info")) {
                            card = n;
                            break;
                        }
                    }
                    if (card != null) break;
                }
            } catch (Exception ignored) {
            }
            if (card == null || !click(card)) {
                // The current app's card sits in the middle of the recent-apps screen.
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                Path p = new Path();
                p.moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.45f);
                dispatchGesture(new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
            }
        }, 1300);
    }

    /**
     * A finger tap on the screen's title area (top middle), where nothing gets opened by mistake.
     * It dismisses Facebook's grey overlay / tips so the buttons underneath can be found.
     */
    private void clearTap(AccessibilityNodeInfo edit) {
        clearTaps++;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density;
        // Right part of the title bar: just above the caption box when we know where it is.
        float x = dm.widthPixels * 0.78f;
        float y = dm.heightPixels * 0.06f;
        if (edit != null) {
            Rect r = new Rect();
            edit.getBoundsInScreen(r);
            if (!r.isEmpty()) y = Math.max(32 * density, r.top - 28 * density);
        }
        Path p = new Path();
        p.moveTo(x, y);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
        logLine("Tapped the screen to clear Facebook's grey overlay");
    }

    /** True when the on-screen keyboard is showing. */
    private boolean keyboardOpen() {
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void swipeUp() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        Path p = new Path();
        p.moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.85f);
        p.lineTo(dm.widthPixels / 2f, dm.heightPixels * 0.25f);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 350)).build(), null, null);
    }

    // ---------- screen ----------

    @SuppressWarnings("deprecation")
    private void wakeUp() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (wake == null) {
                wake = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "reels:post");
                wake.setReferenceCounted(false);
            }
            wake.acquire(60 * 60_000L);
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            boolean locked = km != null && km.isKeyguardLocked();
            if (!pm.isInteractive() || locked) {
                startActivity(new Intent(this, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            if (km != null && km.isKeyguardSecure() && locked) {
                logLine("⚠️ Phone is locked with a PIN/pattern — set Screen lock to Swipe or None");
            }
        } catch (Exception e) {
            logLine("Couldn't wake the screen: " + e.getMessage());
        }
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {
        }
    }

    // ---------- finding things on screen ----------

    private static String shorten(String s, int n) {
        s = s.replace('\n', ' ');
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    private static boolean containsAny(List<String> texts, String[] words) {
        for (String t : texts) {
            String l = t.toLowerCase(Locale.ROOT);
            if (l.length() > 120) continue;
            for (String w : words) if (l.contains(w.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private void collectTexts(AccessibilityNodeInfo n, List<String> out) {
        if (n == null) return;
        if (n.getText() != null) out.add(n.getText().toString());
        if (n.getContentDescription() != null) out.add(n.getContentDescription().toString());
        for (int i = 0; i < n.getChildCount(); i++) collectTexts(n.getChild(i), out);
    }

    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isEditable() && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo r = findEditable(n.getChild(i));
            if (r != null) return r;
        }
        return null;
    }

    /** A visible, non-editable node whose whole label equals one of the words (earlier words win). */
    private AccessibilityNodeInfo find(AccessibilityNodeInfo root, String[] words) {
        List<AccessibilityNodeInfo> all = fbNodes(root);
        for (String w : words) {
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                if (same(n.getText(), w) || same(n.getContentDescription(), w)) return n;
            }
        }
        return null;
    }

    /**
     * Every node in every Facebook window on screen — not only the active one, because Facebook
     * sometimes draws its bottom button bar ("Share now") in a separate window layer.
     */
    private List<AccessibilityNodeInfo> fbNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        if (root != null) collect(root, all);
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || r.getPackageName() == null || !FB.contentEquals(r.getPackageName())) continue;
                if (root != null && r.equals(root)) continue;
                collect(r, all);
            }
        } catch (Exception ignored) {
        }
        return all;
    }

    static boolean same(CharSequence cs, String word) {
        return Words.same(cs, word);
    }

    static String norm(CharSequence cs) {
        return Words.norm(cs);
    }

    /** True if the node, or the clickable parent that would receive the tap, is enabled. */
    private static boolean enabled(AccessibilityNodeInfo n) {
        for (AccessibilityNodeInfo x = n; x != null; x = x.getParent()) {
            if (x.isClickable()) return x.isEnabled();
        }
        return n.isEnabled();
    }

    /** The "close"/"dismiss" button when it is the only tappable labelled thing on screen, else null. */
    private AccessibilityNodeInfo onlyCloseButton(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo close = null;
        int others = 0;
        for (AccessibilityNodeInfo n : fbNodes(root)) {
            if (!n.isVisibleToUser()) continue;
            boolean tappable = false;
            for (AccessibilityNodeInfo x = n; x != null && !tappable; x = x.getParent()) tappable = x.isClickable();
            if (!tappable) continue;
            String l = norm(n.getText()).isEmpty() ? norm(n.getContentDescription()) : norm(n.getText());
            if (l.isEmpty()) continue;
            if (l.equals("close") || l.equals("dismiss") || l.equals("×") || l.equals("x") || l.equals("បិទ")) {
                if (close == null) close = n;
            } else if (n.isEditable() || l.length() > 0) {
                others++;
            }
        }
        return others == 0 ? close : null;
    }

    /** For the log: the short labels of tappable things on screen (helps fix a new Facebook layout). */
    private String buttonsOnScreen(AccessibilityNodeInfo root) {
        java.util.LinkedHashSet<String> labels = new java.util.LinkedHashSet<>();
        for (AccessibilityNodeInfo n : fbNodes(root)) {
            if (!n.isVisibleToUser()) continue;
            boolean tappable = false;
            for (AccessibilityNodeInfo x = n; x != null && !tappable; x = x.getParent()) tappable = x.isClickable();
            if (!tappable) continue;
            for (CharSequence t : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                String l = norm(t);
                if (!l.isEmpty() && l.length() <= 30) labels.add(l);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String l : labels) {
            if (sb.length() > 300) break;
            sb.append(sb.length() == 0 ? "" : " | ").append(l);
        }
        return sb.toString();
    }

    private void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n == null) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out);
    }

    private boolean click(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo n = node;
        while (n != null) {
            if (n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            n = n.getParent();
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        Path p = new Path();
        p.moveTo(r.exactCenterX(), r.exactCenterY());
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
    }
}
