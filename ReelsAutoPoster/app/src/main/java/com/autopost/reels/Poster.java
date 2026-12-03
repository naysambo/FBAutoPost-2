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
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The posting engine. Operates the Facebook app (Android accessibility) to publish one reel:
 *
 *   WAKING      screen on, no-passcode lock removed
 *   OPENING     the video is handed to Facebook (3 ways; the one that worked last time first)
 *   COMPOSING   pop-ups closed → Next → caption → Share
 *   CONFIRMING  waits for proof that Facebook accepted it (upload notification, or the screen closing)
 *   UPLOADING   follows Facebook's upload notification to the end (Retry once on failure)
 *
 * Golden rule: once Share has been tapped, the reel is never started again in another way —
 * no switching away, no new share — so there are no duplicates and no half-made drafts.
 */
public class Poster extends AccessibilityService {

    public static final String FB = "com.facebook.katana";

    // Facebook's words (English + Khmer). Earlier words win.
    static final String[] SHARE_WORDS = {"Share now", "Share reel", "Share", "Post", "Publish",
            "ចែករំលែកឥឡូវនេះ", "ចែករំលែក", "បង្ហោះ"};
    static final String[] NEXT_WORDS = {"Next", "បន្ទាប់"};
    // Pop-up answers. "Keep editing" answers "Discard reel?" safely; "Discard" is never tapped.
    static final String[] DISMISS_WORDS = {"Keep editing", "Continue editing", "Not now", "Got it", "Skip", "OK",
            "Allow", "ពេលក្រោយ", "យល់ព្រម"};
    static final String[] ERROR_WORDS = {"something went wrong", "couldn't", "can't share", "cannot share",
            "not supported", "try again later", "មានបញ្ហា"};

    public interface Listener {
        void onChange();
    }

    // ---------- shared state, log ----------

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
            if (LOG.size() > 250) LOG.remove(0);
        }
        notifyUi();
    }

    private static void notifyUi() {
        final Listener l = listener;
        if (l != null) MAIN.post(l::onChange);
    }

    // ---------- the job ----------

    private enum Phase { IDLE, WAKING, OPENING, COMPOSING, CONFIRMING, UPLOADING, FINISHING, EARNINGS }

    private static final long TICK = 1200;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Phase phase = Phase.IDLE;
    private long phaseAt, nextAt;

    private Prefs.Config cfg;
    private Folder.Video video;
    private String caption = "";
    private boolean scheduled;

    // How the video is handed to Facebook: 1 = "reel" share target, 0 = official Reels share, 2 = video share.
    private int[] ways = Prefs.shareOrder(-1);
    private int wayIdx;

    // COMPOSING
    private boolean captionOk;
    private int typeTries, nextTaps, dismissTaps, closeTaps, clears, clearIdx;
    private long lastClearAt, awayUntil, shareDisabledSince;
    private int lastClearWay = -1;
    private boolean loggedButtons;
    private static final String[] CLEAR_NAMES = {"switching away and back", "tapping the screen", "pressing Back"};

    // CONFIRMING / UPLOADING
    private boolean shareTapped;
    private long shareTapAt, uploadWaitFrom;
    private int shareTaps, goneTicks, lastPct = -1;
    private boolean retried;

    // screen
    private PowerManager.WakeLock wake;
    private Runnable afterWake;
    private int wakeTries;
    private boolean wokeIt;

    // earnings
    private boolean pendingEarnings;
    private long lastPassive;
    private static final long EARNINGS_EVERY = 6 * 60 * 60_000L;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (phase == Phase.IDLE) return;
            try {
                tick();
            } catch (Exception e) {
                logLine("Error: " + e);
            }
            if (phase != Phase.IDLE) h.postDelayed(this, TICK);
        }
    };

    // ---------- service ----------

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
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        // When idle: if you open your earnings in Facebook yourself, save the amount.
        long now = System.currentTimeMillis();
        if (phase != Phase.IDLE || now - lastPassive < 3000) return;
        lastPassive = now;
        try {
            Screen s = Screen.read(this);
            if (s.fb) readEarnings(s, true);
        } catch (Exception ignored) {
        }
    }

    public boolean isBusy() {
        return phase != Phase.IDLE;
    }

    /** One line for the main screen. */
    public String status() {
        String n = video == null ? "" : video.name;
        switch (phase) {
            case IDLE: return "";
            case WAKING: return "Waking the screen and unlocking…";
            case OPENING: return "Opening Facebook for " + n + "…";
            case COMPOSING: return "Posting " + n + " (Next → caption → Share)…";
            case CONFIRMING: return "Checking Facebook accepted " + n + "…";
            case UPLOADING:
                int pc = Uploads.percent();
                return "Facebook is uploading " + n + (Uploads.isUploading() && pc >= 0 ? " — " + pc + "%" : "…");
            case EARNINGS: return "Reading your earnings (☰ Menu → Dashboard)…";
            default: return "Finishing " + n + "…";
        }
    }

    private void go(Phase p) {
        phase = p;
        phaseAt = System.currentTimeMillis();
        notifyUi();
    }

    private void startTicking() {
        h.removeCallbacks(ticker);
        h.postDelayed(ticker, TICK);
    }

    // ---------- public actions ----------

    /** Picks a random video and posts it as a reel. Returns false if busy or nothing to post. */
    public boolean postNext(String why) {
        if (isBusy()) {
            logLine("Still busy with the previous job");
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
        ways = Prefs.shareOrder(Prefs.goodShareWay(this));
        wayIdx = 0;
        shareTapped = false;
        shareTaps = goneTicks = 0;
        retried = false;
        lastPct = -1;
        wakeThen(this::openWay);
        startTicking();
        return true;
    }

    public void stop() {
        pendingEarnings = false;
        wokeIt = false; // you're holding the phone: don't lock it
        if (!isBusy()) return;
        logLine("Stopped");
        finish();
    }

    // ---------- the tick ----------

    private void tick() {
        long now = System.currentTimeMillis();
        if (now < nextAt) return;
        switch (phase) {
            case WAKING: wakeTick(now); break;
            case OPENING: openingTick(now); break;
            case COMPOSING: composingTick(now); break;
            case CONFIRMING: confirmingTick(now); break;
            case UPLOADING: uploadingTick(now); break;
            case EARNINGS: earningsTick(now); break;
            default: break;
        }
    }

    // ---------- OPENING: hand the video to Facebook ----------

    private void openWay() {
        captionOk = false;
        typeTries = nextTaps = dismissTaps = closeTaps = clears = clearIdx = 0;
        lastClearAt = awayUntil = shareDisabledSince = 0;
        lastClearWay = -1;
        loggedButtons = false;
        Uri uri = MediaProvider.uriFor(video);
        Intent i = null;
        while (i == null && wayIdx < ways.length) {
            i = buildIntent(ways[wayIdx], uri);
            if (i == null) wayIdx++;
        }
        if (i == null) {
            fail("Facebook app not found, or it can't accept videos");
            return;
        }
        grantUriPermission(FB, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        int kind = ways[wayIdx];
        try {
            startActivity(i);
        } catch (Exception e) {
            wayIdx++;
            if (wayIdx < ways.length) {
                openWay();
            } else {
                fail("Couldn't open Facebook: " + e.getMessage());
            }
            return;
        }
        logLine((kind == 0 ? "Opened Facebook Reels (official share)" : kind == 1 ? "Opened Facebook (reel share)"
                : "Opened Facebook (video share)") + (wayIdx == 0 && Prefs.goodShareWay(this) == kind ? " — worked last time" : ""));
        go(Phase.OPENING);
        nextAt = System.currentTimeMillis() + 4000;
    }

    private Intent buildIntent(int kind, Uri uri) {
        PackageManager pm = getPackageManager();
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (kind == 0) {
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
            if (kind == 1 && reel) {
                pick = r;
                break;
            }
            if (kind == 2 && !reel && !other && (pick == null || name.contains("default") || label.contains("feed"))) pick = r;
        }
        if (pick == null) return null;
        send.setComponent(new ComponentName(pick.activityInfo.packageName, pick.activityInfo.name));
        return send;
    }

    /** Tries the next way of handing over the video. Only allowed BEFORE Share was tapped. */
    private void nextWay(String why) {
        logLine(why);
        if (shareTapped) {
            fail(why); // never start a second copy of a reel that may already be posted
            return;
        }
        wayIdx++;
        if (wayIdx >= ways.length) {
            fail(why);
            return;
        }
        logLine("Trying another way to share…");
        go(Phase.OPENING);
        nextAt = Long.MAX_VALUE;
        h.postDelayed(this::openWay, 1500); // the new share starts Facebook fresh (clears the old draft)
    }

    private void openingTick(long now) {
        Screen s = Screen.read(this);
        if (s.fb) {
            go(Phase.COMPOSING);
            return;
        }
        if (now - phaseAt > 20_000) nextWay("Facebook didn't open");
    }

    // ---------- COMPOSING: pop-ups → Next → caption → Share ----------

    private void composingTick(long now) {
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (now < awayUntil) return; // we switched away on purpose
            if (now - phaseAt > 12_000) nextWay("Facebook closed before sharing");
            return;
        }
        AccessibilityNodeInfo edit = s.edit();
        AccessibilityNodeInfo share = s.button(SHARE_WORDS);
        AccessibilityNodeInfo next = s.button(NEXT_WORDS);

        // The grey screen is gone if Share or the caption box is visible again: remember what cleared it.
        if (lastClearWay >= 0 && (share != null || edit != null)) {
            Prefs.setGoodClearWay(this, lastClearWay);
            logLine("Grey screen cleared by " + CLEAR_NAMES[lastClearWay]);
            lastClearWay = -1;
        }

        // 1) Facebook error with nothing usable on screen
        if (edit == null && share == null && next == null && s.shows(ERROR_WORDS)) {
            nextWay("Facebook showed an error");
            return;
        }
        // 2) Pop-ups with a known answer (Not now, Got it, Keep editing…)
        if (dismissTaps < 6) {
            AccessibilityNodeInfo d = s.button(DISMISS_WORDS);
            if (d != null && click(d)) {
                dismissTaps++;
                logLine("Closed a pop-up (" + Words.norm(d.getText() != null ? d.getText() : d.getContentDescription()) + ")");
                nextAt = now + 1500;
                return;
            }
        }
        // 3) A pop-up covering everything whose only button is X (close)
        if (closeTaps < 4) {
            AccessibilityNodeInfo x = s.onlyClose();
            if (x != null && click(x)) {
                closeTaps++;
                logLine("Closed Facebook's pop-up (X)");
                nextAt = now + 1800;
                return;
            }
        }
        // 4) The caption
        if (edit != null && !captionOk && !caption.isEmpty()) {
            captionOk = putCaption(edit);
            nextAt = now + 1200;
            return;
        }
        // 5) Share (when the caption is in, or there's no caption box on this screen)
        if (share != null && (captionOk || caption.isEmpty() || edit == null)) {
            boolean en = Screen.enabled(share);
            if (!en && shareDisabledSince == 0) shareDisabledSince = now;
            if (en || now - shareDisabledSince > 8000) {
                if (s.keyboard) {
                    performGlobalAction(GLOBAL_ACTION_BACK); // keyboard may sit on top of the Share bar
                    logLine("Closed the keyboard");
                    nextAt = now + 1000;
                    return;
                }
                tapShare(share, now);
                return;
            }
        }
        // 6) Next (Reels editor → Reel Settings)
        if (share == null && next != null && nextTaps < 8 && Screen.enabled(next) && click(next)) {
            nextTaps++;
            captionOk = false; // check the caption again on the next screen (typed again only if missing)
            typeTries = 0;
            nextAt = now + 2500;
            return;
        }
        // 7) Nothing to tap: something is covering the screen (Facebook's grey layer). Clear it.
        // Only when NOTHING is tappable (or the caption is already in) — never while the editor shows its tools.
        boolean blocked = share == null && next == null && now - phaseAt > 4000
                && (captionOk || s.tappableLabels().isEmpty());
        if (blocked && clears < 8 && now - lastClearAt > 2500) {
            clearScreen(s, edit);
            return;
        }
        if (!loggedButtons && now - phaseAt > 25_000) {
            loggedButtons = true;
            logLine("Waiting for Share. Buttons on screen: " + s.tappableSummary());
        }
        if (now - phaseAt > 90_000) nextWay("Couldn't find Facebook's Share button");
    }

    /** Puts the caption into the text box, REPLACING what's there. Returns true when it's in. */
    private boolean putCaption(AccessibilityNodeInfo edit) {
        if (hasCaption(edit)) {
            logLine("Caption entered");
            return true;
        }
        typeTries++;
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        if (typeTries <= 2) {
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, caption);
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        } else {
            // Paste over everything (select all first) — never adds a second copy.
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("caption", caption));
            CharSequence cur = edit.getText();
            Bundle sel = new Bundle();
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cur == null ? 0 : cur.length());
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
            edit.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        }
        if (typeTries >= 5) {
            logLine("Couldn't confirm the caption — sharing anyway");
            return true;
        }
        return false;
    }

    private boolean hasCaption(AccessibilityNodeInfo edit) {
        String cur = Words.norm(edit.getText());
        String want = Words.norm(caption);
        String head = want.length() > 20 ? want.substring(0, 20) : want;
        return !head.isEmpty() && cur.contains(head);
    }

    private void tapShare(AccessibilityNodeInfo share, long now) {
        if (shareTaps == 0) Uploads.resetResult();
        if (!click(share)) return;
        shareTaps++;
        if (!shareTapped) {
            shareTapped = true;
            shareTapAt = now;
        }
        goneTicks = 0;
        logLine(shareTaps == 1 ? "Tapped Share" : "Tapped Share again");
        go(Phase.CONFIRMING);
        nextAt = now + 2500;
    }

    /**
     * Clears whatever covers Facebook (its grey layer). Keyboard → Back. Otherwise the ways are tried in
     * the order that worked before: tap the screen, switch away and back, press Back.
     */
    private void clearScreen(Screen s, AccessibilityNodeInfo edit) {
        long now = System.currentTimeMillis();
        clears++;
        lastClearAt = now;
        if (s.keyboard) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            logLine("Closed the keyboard");
            nextAt = now + 1200;
            return;
        }
        int[] order = Prefs.clearOrder(Prefs.goodClearWay(this));
        int way = order[clearIdx++ % order.length];
        lastClearWay = way;
        if (way == 1) {
            tapTitleBar(edit);
            logLine("Tapped the screen to clear Facebook's grey layer");
            nextAt = now + 1500;
        } else if (way == 0) {
            logLine("Switching away from Facebook and back…");
            awayUntil = now + 9000;
            performGlobalAction(GLOBAL_ACTION_RECENTS);
            h.postDelayed(this::returnToFacebook, 1300);
            nextAt = now + 4000;
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK);
            logLine("Pressed Back to clear Facebook's grey layer");
            nextAt = now + 1500;
        }
    }

    /** From the recent-apps screen, tap the Facebook card (or the middle card, which is the current app). */
    private void returnToFacebook() {
        AccessibilityNodeInfo card = null;
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                List<AccessibilityNodeInfo> all = new ArrayList<>();
                Screen.collect(r, all);
                for (AccessibilityNodeInfo n : all) {
                    String d = Words.norm(n.getContentDescription()) + " " + Words.norm(n.getText());
                    if (n.isVisibleToUser() && d.contains("facebook") && !d.contains("close") && !d.contains("app info")) {
                        card = n;
                        break;
                    }
                }
                if (card != null) break;
            }
        } catch (Exception ignored) {
        }
        if (card == null || !click(card)) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            tapAt(dm.widthPixels / 2f, dm.heightPixels * 0.45f);
        }
    }

    /** Taps the empty right part of the title bar (above the caption box), where nothing opens by mistake. */
    private void tapTitleBar(AccessibilityNodeInfo edit) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float x = dm.widthPixels * 0.78f, y = dm.heightPixels * 0.06f;
        if (edit != null) {
            Rect r = new Rect();
            edit.getBoundsInScreen(r);
            if (!r.isEmpty()) y = Math.max(32 * dm.density, r.top - 28 * dm.density);
        }
        tapAt(x, y);
    }

    // ---------- CONFIRMING: did Facebook accept it? ----------

    private void confirmingTick(long now) {
        // Proof 1: Facebook's upload notification appeared after the tap.
        boolean uploadSeen = Uploads.lastUploadSeenAt() > shareTapAt
                || (Uploads.result() != Uploads.Result.NONE && Uploads.resultAt() > shareTapAt);
        if (uploadSeen) {
            logLine("Facebook accepted the reel — following the upload…");
            toUploading(now);
            return;
        }
        Screen s = Screen.read(this);
        // Proof 2: the Reel Settings screen has closed (checked twice, to be sure).
        boolean stillThere = s.fb && (s.button(SHARE_WORDS) != null || s.edit() != null);
        if (!stillThere) {
            if (++goneTicks >= 2) {
                logLine("Facebook closed the reel screen — accepted");
                toUploading(now);
            }
            return;
        }
        goneTicks = 0;
        // Pop-ups that may appear after Share (answered without leaving the screen).
        AccessibilityNodeInfo d = s.button(DISMISS_WORDS);
        if (d != null && click(d)) {
            logLine("Closed a pop-up after Share");
            nextAt = now + 1500;
            return;
        }
        AccessibilityNodeInfo x = s.onlyClose();
        if (x != null && click(x)) {
            logLine("Closed Facebook's pop-up (X) after Share");
            nextAt = now + 1500;
            return;
        }
        // Facebook often stays on this screen for a while after Share: be patient.
        // Only if Share is still there and enabled after 20 s with no upload sign, tap it once more.
        AccessibilityNodeInfo share = s.button(SHARE_WORDS);
        // (Only with upload tracking on — otherwise we couldn't tell a slow upload from an ignored tap.)
        if (share != null && Screen.enabled(share) && Uploads.isConnected() && now - shareTapAt > 20_000 && shareTaps < 2) {
            tapShare(share, now);
            return;
        }
        if (now - shareTapAt > 90_000) {
            // Unclear: keep this video out of the next picks so it can't be posted twice by mistake.
            Prefs.markPicked(this, video.name);
            fail("Share was tapped but Facebook didn't confirm — check Facebook (the video is kept, not repeated)");
        }
    }

    private void toUploading(long now) {
        if (!Uploads.isConnected()) {
            success(false, "shared");
            return;
        }
        uploadWaitFrom = now;
        go(Phase.UPLOADING);
    }

    // ---------- UPLOADING: follow Facebook's notification ----------

    private void uploadingTick(long now) {
        Uploads.Result r = Uploads.result();
        if (r != Uploads.Result.NONE && Uploads.resultAt() > shareTapAt) {
            if (now - Uploads.resultAt() < 4000) return; // a failure message may still replace "finished"
            if (r == Uploads.Result.SUCCESS) {
                success(true, "upload confirmed");
            } else if (!retried && Uploads.retryLastFailure()) {
                retried = true;
                shareTapAt = now;
                uploadWaitFrom = now;
            } else {
                fail("upload failed: " + Uploads.resultText());
            }
            return;
        }
        boolean seen = Uploads.lastUploadSeenAt() > shareTapAt;
        if (seen) {
            int pc = Uploads.percent();
            if (pc >= 0 && pc / 25 != lastPct / 25) {
                lastPct = pc;
                logLine("Uploading… " + pc + "%");
            }
            notifyUi();
        }
        if (!seen && now - uploadWaitFrom > 60_000) {
            success(false, "shared (no upload notification)");
        } else if (now - uploadWaitFrom > 45 * 60_000L) {
            Prefs.markPicked(this, video.name);
            Prefs.recordFailure(this, video.name, "still uploading after 45 min (video kept)");
            logLine("Upload still running after 45 min; video kept");
            finish();
        }
    }

    // ---------- results ----------

    private void success(boolean confirmed, String note) {
        Prefs.recordSuccess(this, video.name, note, scheduled);
        Prefs.setGoodShareWay(this, ways[wayIdx]); // use this way first next time
        logLine("✅ Posted " + video.name + (scheduled
                ? " (" + Prefs.scheduledToday(this) + " of " + cfg.perDay + " scheduled today)" : " (Post now)"));
        if (System.currentTimeMillis() - Earnings.lastEarningCheck(this) > EARNINGS_EVERY) pendingEarnings = true;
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
        go(Phase.FINISHING);
        final Folder.Video v = video;
        final Prefs.Config k = cfg;
        final Context app = getApplicationContext();
        new Thread(() -> {
            Folder.afterPost(app, k, v);
            MAIN.post(this::finish);
        }, "after-post").start();
    }

    private void fail(String why) {
        if (video != null && phase != Phase.EARNINGS) {
            Prefs.recordFailure(this, video.name, (scheduled ? "scheduled · " : "post now · ") + why);
        }
        logLine("❌ Not posted: " + why);
        finish(); // just leave Facebook; the next reel starts it fresh, which clears any half-made draft
    }

    private void finish() {
        phase = Phase.IDLE;
        afterWake = null;
        h.removeCallbacks(ticker);
        h.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_HOME), 1500);
        releaseWake();
        notifyUi();
        if (pendingEarnings) {
            h.postDelayed(() -> { if (!isBusy()) refreshEarnings(); }, 4000);
            return;
        }
        if (wokeIt) {
            wokeIt = false;
            if (Prefs.load(this).lockAfter && Build.VERSION.SDK_INT >= 28) {
                h.postDelayed(() -> {
                    if (!isBusy() && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) logLine("🔒 Done — phone locked again");
                }, 3000);
            }
        }
    }

    // ---------- WAKING: screen on, no-passcode lock removed ----------

    private boolean screenReady() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return pm.isInteractive() && (km == null || !km.isKeyguardLocked());
    }

    @SuppressWarnings("deprecation")
    private void wakeThen(Runnable then) {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (wake == null) {
                wake = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "fbauto:post");
                wake.setReferenceCounted(false);
            }
            wake.acquire(60 * 60_000L);
        } catch (Exception e) {
            logLine("Couldn't keep the screen on: " + e.getMessage());
        }
        if (screenReady()) {
            then.run();
            return;
        }
        afterWake = then;
        wakeTries = 0;
        wokeIt = true;
        logLine("Waking the screen…");
        go(Phase.WAKING);
        nextAt = System.currentTimeMillis() + 800;
    }

    private void wakeTick(long now) {
        if (screenReady()) {
            logLine("Screen on and unlocked");
            Runnable r = afterWake;
            afterWake = null;
            if (r != null) r.run();
            return;
        }
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardSecure() && km.isKeyguardLocked() && now - phaseAt > 6000) {
            fail("the phone is locked with a PIN/pattern/fingerprint — set Screen lock to Swipe or None");
            return;
        }
        if (now - phaseAt > 30_000) {
            fail("couldn't unlock the screen");
            return;
        }
        if (++wakeTries % 2 == 1) {
            startActivity(new Intent(this, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            Path p = new Path();
            p.moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.85f);
            p.lineTo(dm.widthPixels / 2f, dm.heightPixels * 0.25f);
            dispatchGesture(new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 350)).build(), null, null);
        }
        nextAt = now + 2200;
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {
        }
    }

    // ---------- EARNINGS: ☰ Menu → Dashboard → Monetization ----------

    static final String[] MENU_WORDS = {"Menu", "ម៉ឺនុយ"};
    static final String[] DASHBOARD_WORDS = {"Creator Dashboard", "Professional dashboard", "Creator studio",
            "ផ្ទាំងគ្រប់គ្រងអ្នកបង្កើត", "ផ្ទាំងគ្រប់គ្រងអ្នកជំនាញ", "Dashboard", "ផ្ទាំងគ្រប់គ្រង"};
    static final String[] EARNINGS_WORDS = {"Approximate earnings", "Estimated earnings", "Earnings", "Monetization",
            "Monetisation", "Content monetization", "ប្រាក់ចំណូល", "ការរកប្រាក់"};

    private final Set<String> earnClicked = new HashSet<>();
    private boolean viaMenu, dashOpened;
    private int menuTaps, scrolls;

    /** Opens Facebook and reads the earnings (after the current reel, if busy). */
    public void refreshEarnings() {
        if (isBusy()) {
            pendingEarnings = true;
            logLine("Will read earnings after this reel");
            return;
        }
        pendingEarnings = false;
        earnClicked.clear();
        viaMenu = dashOpened = false;
        menuTaps = scrolls = 0;
        video = null;
        wakeThen(this::startEarnings);
        startTicking();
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
        go(Phase.EARNINGS);
        nextAt = System.currentTimeMillis() + 5000;
    }

    private boolean openFacebookHome() {
        Intent home = getPackageManager().getLaunchIntentForPackage(FB);
        if (home == null) return false;
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(home);
        viaMenu = true;
        scrolls = 0;
        return true;
    }

    private boolean readEarnings(Screen s, boolean passive) {
        List<String> texts = s.texts();
        if (passive && !Earnings.looksLikeDashboard(texts)) return false;
        Earnings.Earning e = Earnings.findEarning(texts);
        if (e == null) return false;
        if (Earnings.saveEarning(this, e)) logLine("💰 Earnings: " + e.text + " (" + e.label + ")");
        Earnings.setLastEarningCheck(this);
        notifyUi();
        return true;
    }

    private void earningsTick(long now) {
        if (now - phaseAt > 90_000) {
            logLine("Couldn't find the earnings amount — open it once in Facebook yourself and it will be saved");
            Earnings.setLastEarningCheck(this);
            finish();
            return;
        }
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (!viaMenu && now - phaseAt > 10_000) {
                logLine("Going to ☰ Menu → Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        if (readEarnings(s, false)) {
            finish();
            return;
        }
        if (!dashOpened) {
            AccessibilityNodeInfo d = s.containing(DASHBOARD_WORDS);
            if (d != null && click(d)) {
                dashOpened = true;
                scrolls = 0;
                logLine("Opened " + (d.getText() != null ? d.getText() : d.getContentDescription()));
                nextAt = now + 5000;
                return;
            }
        }
        if (dashOpened || Earnings.looksLikeDashboard(s.texts())) {
            for (String w : EARNINGS_WORDS) {
                if (earnClicked.contains(w)) continue;
                AccessibilityNodeInfo n = s.containing(new String[]{w});
                if (n != null && click(n)) {
                    earnClicked.add(w);
                    scrolls = 0;
                    nextAt = now + 4000;
                    return;
                }
            }
            scroll(s, now);
            return;
        }
        if (!viaMenu) {
            if (now - phaseAt > 8_000) {
                logLine("Going to ☰ Menu → Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        if (menuTaps == 0 || (scrolls >= 12 && menuTaps < 3)) {
            AccessibilityNodeInfo m = findMenu(s);
            if (m != null && click(m)) {
                menuTaps++;
                scrolls = 0;
                nextAt = now + 3000;
                return;
            }
        }
        scroll(s, now);
    }

    private void scroll(Screen s, long now) {
        if (scrolls >= 12) return;
        AccessibilityNodeInfo sc = s.scrollable();
        if (sc != null && sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) scrolls++;
        nextAt = now + 2000;
    }

    /** Facebook's menu button (☰ top-left, or the Menu tab). Its label contains "menu"; exact "Menu" wins. */
    private AccessibilityNodeInfo findMenu(Screen s) {
        AccessibilityNodeInfo partial = null;
        for (String w : MENU_WORDS) {
            String wl = Words.norm(w);
            for (AccessibilityNodeInfo n : s.nodes) {
                if (!n.isVisibleToUser()) continue;
                for (CharSequence t : new CharSequence[]{n.getContentDescription(), n.getText()}) {
                    String l = Words.norm(t);
                    if (l.isEmpty() || l.length() > 40) continue;
                    if (l.equals(wl)) return n;
                    if (partial == null && l.contains(wl)) partial = n;
                }
            }
        }
        return partial;
    }

    // ---------- small helpers ----------

    private static String shorten(String s, int n) {
        s = s.replace('\n', ' ');
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    /** Clicks the node or its nearest clickable parent; falls back to a finger tap on it. */
    private boolean click(AccessibilityNodeInfo node) {
        for (AccessibilityNodeInfo n = node; n != null; n = n.getParent()) {
            if (n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        return tapAt(r.exactCenterX(), r.exactCenterY());
    }

    private boolean tapAt(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
    }
}
