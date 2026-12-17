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
 * The posting engine. Operates the full Facebook app (com.facebook.katana, Android accessibility) to publish
 * one reel, photo or text post:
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

    /** The full Facebook app. (FB Lite Auto, the sister app, drives Facebook Lite "com.facebook.lite".) */
    public static final String FB = "com.facebook.katana";


    // Facebook's words (English + Khmer). Earlier words win.
    static final String[] SHARE_WORDS = {"Share now", "Share reel", "Share", "Post", "Publish",
            "ចែករំលែកឥឡូវនេះ", "ចែករំលែក", "បង្ហោះ"};
    static final String[] NEXT_WORDS = {"Next", "បន្ទាប់"};
    // Pop-up answers. "Keep editing" answers "Discard reel?" safely; "Discard" is never tapped.
    static final String[] DISMISS_WORDS = {"Keep editing", "Continue editing", "Not now", "Got it", "Skip", "OK",
            "Allow", "ពេលក្រោយ", "យល់ព្រម"};
    // Photo posts: Facebook's photo composer. Text posts: "What's on your mind?" composer.
    // (Text posts never use plain "Share": the news feed underneath has a "Share" button on every post.)
    static final String[] IMAGE_POST_WORDS = {"Post", "Share now", "Share", "Publish", "បង្ហោះ", "ចែករំលែក"};
    static final String[] TEXT_POST_WORDS = {"Post", "Publish", "Share now", "បង្ហោះ"};
    static final String[] COMPOSER_WORDS = {"What's on your mind", "Write something", "Create post",
            "តើអ្នកកំពុងគិតអ្វី", "សរសេរអ្វីមួយ", "បង្កើតការបង្ហោះ"};
    // Facebook's caption hints on the photo / video / reel composer (a hint, not a text box, until tapped).
    static final String[] CAPTION_HINT_WORDS = {"Say something about", "Write a caption", "Add a caption",
            "Describe your reel", "Describe your video", "Add a description", "Add title", "What's on your mind",
            "Write something", "Share something", "និយាយអ្វីមួយ", "សរសេរចំណងជើង", "តើអ្នកកំពុងគិតអ្វី"};
    static final String[] DONE_WORDS = {"Done", "រួចរាល់"};
    static final String[] BG_TOGGLE_WORDS = {"Choose a background", "Background colour", "Background color",
            "Text background", "background", "ផ្ទៃខាងក្រោយ"};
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

    /** The Log is kept in a file, so it survives app updates and restarts (the last 600 lines). */
    private static java.io.File logFile;
    private static int unsaved;

    private static Context appCtx;

    public static synchronized void initLog(Context c) {
        if (appCtx == null) appCtx = c.getApplicationContext();
        if (logFile != null) return;
        logFile = new java.io.File(c.getApplicationContext().getFilesDir(), "log.txt");
        if (!LOG.isEmpty() || !logFile.exists()) return;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(logFile), java.nio.charset.StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                LOG.add(l);
                if (LOG.size() > 600) LOG.remove(0);
            }
        } catch (Exception ignored) {
        }
    }

    private static synchronized void saveLog() {
        if (logFile == null) return;
        try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(logFile),
                java.nio.charset.StandardCharsets.UTF_8)) {
            for (String l : LOG) w.write(l.replace('\n', ' ') + "\n");
        } catch (Exception ignored) {
        }
    }

    public static void logLine(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + msg;
        synchronized (Poster.class) {
            LOG.add(line);
            if (LOG.size() > 600) LOG.remove(0);
        }
        // write the file now and then (and at once for important lines)
        if (++unsaved >= 5 || msg.startsWith("Ready") || msg.startsWith("✅") || msg.startsWith("❌")
                || msg.startsWith("👤") || msg.startsWith("📱")) {
            unsaved = 0;
            MAIN.post(Poster::saveLog);
        }
        if (msg.startsWith("⚠️") && appCtx != null) {        // 🛠️ Problem alert (rate-limited in Reports)
            final Context c = appCtx;
            MAIN.post(() -> Reports.problem(c, msg));
        }
        notifyUi();
    }

    private static void notifyUi() {
        final Listener l = listener;
        if (l != null) MAIN.post(l::onChange);
    }

    // ---------- the job ----------

    private enum Phase { IDLE, WAKING, RESETTING, OPENING, COMPOSING, CONFIRMING, UPLOADING, FINISHING, EARNINGS, PAGE_NAME }


    private static final long TICK = 1200;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Phase phase = Phase.IDLE;
    private long phaseAt, nextAt;

    private Prefs.Config cfg;
    private String kind = Prefs.REEL;   // what this job posts: reel / image / text
    private Folder.Video video;
    private String caption = "";
    private boolean scheduled;

    // How the video is handed to Facebook: 1 = "reel" share target, 0 = official Reels share, 2 = video share.
    private int[] ways = Prefs.shareOrder(-1);
    private int wayIdx;

    // COMPOSING
    private boolean composerOpened, bgDone;
    private int composerTaps, bgTries;
    private final java.util.Random random = new java.util.Random();
    private boolean captionOk;
    private int typeTries, nextTaps, dismissTaps, closeTaps, clears, clearIdx, hintTaps, doneTaps, liteKbClosed, bringBackTries;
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
        initLog(this);
        Reports.arm(this);
        instance = this;
        String v = "?";
        try {
            v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        logLine("Ready: FB Auto v" + v + " can operate Facebook");
        h.postDelayed(() -> {
            if (!Uploads.isConnected())
                logLine("⚠️ Upload tracking is off — allow notification access (FB Auto's yellow box, button ②)");
        }, 5000);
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
        // Only Facebook's own events matter here (the service can now also see Android's pop-ups).
        if (e == null || e.getPackageName() == null || !FB.contentEquals(e.getPackageName())) return;
        // When idle: if you open your earnings in Facebook yourself, save the amount.
        long now = System.currentTimeMillis();
        if (phase != Phase.IDLE || now - lastPassive < 3000) return;
        lastPassive = now;
        try {
            Screen s = Screen.read(this);
            if (s.fb) {
                readEarnings(s, true);
                readActiveFromSwitcher(s);                     // you opened ☰ Menu / the ⌄ switcher yourself
            }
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
            case RESETTING: return "Clearing Facebook for a fresh start…";
            case OPENING: return "Opening Facebook for " + n + "…";
            case COMPOSING: return Prefs.TEXT.equals(kind) ? "Posting text " + n + "…"
                    : Prefs.IMAGE.equals(kind) ? "Posting photo " + n + "…" : "Posting " + n + " (Next → caption → Share)…";
            case CONFIRMING: return "Checking Facebook accepted " + n + "…";
            case UPLOADING:
                int pc = Uploads.percent();
                return "Facebook is uploading " + n + (Uploads.isUploading() && pc >= 0 ? " — " + pc + "%" : "…");
            case EARNINGS: return "Reading your earnings (Creator Dashboard)…";
            case PAGE_NAME: return "Reading which profile/Page is open in Facebook…";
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

    /** Post now: the type shown in the app. */
    public boolean postNext(String why) {
        return postNext(why, null);
    }

    /**
     * Picks a random item of {@code type} (null = the type shown in the app) and posts it with THAT type's own
     * settings (folder, caption, after posting). Returns false if busy or nothing to post.
     */
    public boolean postNext(String why, String type) {
        if (isBusy()) {
            logLine("Still busy with the previous job");
            return false;
        }
        cfg = Prefs.load(this);
        if (type != null) cfg = cfg.ofType(type);
        video = Folder.pickRandom(this, cfg);
        if (video == null) {
            logLine(cfg.folder.isEmpty() ? "Choose a folder for " + Prefs.typeName(cfg.type) + " first"
                    : "Nothing left to post in the " + Prefs.typeName(cfg.type) + " folder");
            return false;
        }
        Prefs.markPicked(this, video.name); // reserved: can't be picked again while/after it's posted
        kind = cfg.type;
        caption = Folder.caption(this, cfg, video);
        if (Prefs.TEXT.equals(kind) && caption.isEmpty()) {
            logLine("Skipped " + video.name + ": the text file is empty");
            return false; // stays reserved, so it isn't picked again
        }
        scheduled = "Scheduled".equals(why);
        jobStartedAt = System.currentTimeMillis();
        pendingAlert = null;
        logLine("▶ " + why + ": " + video.name + "  (" + (Prefs.TEXT.equals(kind) ? "text" : "caption")
                + ": \"" + shorten(caption, 40) + "\")"
                + (Prefs.TEXT.equals(kind) || video.captionSource.isEmpty() ? "" : " · " + video.captionSource));
        // 1 = reel share, 0 = official Reels share, 2 = video share, 3 = photo share, 4 = text (Facebook home)
        // 5 = Facebook home → "What's on your mind?" → Photos/videos → pick it → caption → Post
        // Full Facebook accepts shared files (FB Auto v3.4's ways), so those go first; the composer route is the
        // fallback when a share lands on an unusable screen. Each fallback happens only BEFORE Post/Share.
        ways = Prefs.routeOrder(kind, Prefs.goodShareWay(this), Gallery.supported());
        galleryUri = null;
        wayIdx = 0;
        shareTapped = false;
        shareTaps = goneTicks = 0;
        retried = false;
        lastPct = -1;
        lockWhenDone = true;   // a posting job: lock the screen when it (and anything queued after it) is done
        // No switching: the post goes to the profile/Page that Facebook is using right now.
        logLine("Posting to the profile/Page open in Facebook");
        if (!Uploads.isConnected())
            logLine("⚠️ Upload tracking is off (no notification access): the post counts as done when Facebook "
                    + "closes the post screen — allow it in FB Auto's yellow box");
        wakeThen(this::startReset);   // fresh start: back to Facebook's home (discarding drafts), close Facebook, then share
        startTicking();
        return true;
    }

    public void stop() {
        pendingEarnings = false;
        wokeIt = false;
        if (!isBusy()) return;
        noLockOnce = true;   // you're holding the phone and stopped it yourself: don't lock it
        logLine("Stopped");
        finish();
    }

    /**
     * "Stop all jobs": ends whatever the app is doing right now (posting or reading
     * earnings), drops anything queued after it (the earnings check), cancels every waiting step, lets the
     * phone sleep again and goes to the Home screen. The phone is not locked (you're holding it).
     * An item whose Share wasn't tapped yet is released, so it can be picked again later. If Share was already
     * tapped, the post is with Facebook: it stays reserved (never posted twice) — the app just stops watching.
     */
    public void stopAll() {
        boolean was = isBusy();
        if (was && video != null && phase != Phase.EARNINGS && phase != Phase.PAGE_NAME) {
            if (!shareTapped) {
                Prefs.unmarkPicked(this, video.name);
                Prefs.recordFailure(this, Prefs.typeEmoji(kind) + " " + video.name, "stopped by you before Share (can be posted again)");
            } else {
                Prefs.recordFailure(this, Prefs.typeEmoji(kind) + " " + video.name, "stopped by you after Share (Facebook may still post it)");
            }
        }
        pendingEarnings = false;
        wokeIt = false;
        lockWhenDone = false;
        noLockOnce = false;
        phase = Phase.IDLE;
        afterWake = null;
        h.removeCallbacksAndMessages(null);   // every waiting step, retry, earnings check and screen lock
        releaseWake();
        if (was) press(GLOBAL_ACTION_HOME);
        logLine("⏹ All jobs stopped" + (was ? "" : " (nothing was running)"));
        notifyUi();
    }

    // ---------- looking at the screen (Facebook often tells Android nothing about its screen) ----------

    private int[] shotPx, mySig;
    private int shotW, shotH;
    private float shotScale = 1f;
    private long shotAt, lastActAt;
    private boolean shotBusy, shotDenied;

    /** True when a screenshot taken after the last tap is ready; otherwise asks for one (next tick). */
    private boolean freshShot() {
        if (shotPx != null && shotAt > lastActAt + 600) return true;
        requestShot();
        return false;
    }

    private void requestShot() {
        if (Build.VERSION.SDK_INT < 30 || shotBusy || shotDenied) return;
        shotBusy = true;
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult r) {
                    shotBusy = false;
                    try {
                        android.hardware.HardwareBuffer hb = r.getHardwareBuffer();
                        android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                        android.graphics.Bitmap sw = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                        hb.close();
                        int tw = Math.min(480, sw.getWidth());
                        float sc = sw.getWidth() / (float) tw;
                        int th = Math.round(sw.getHeight() / sc);
                        android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(sw, tw, th, true);
                        int[] p = new int[tw * th];
                        small.getPixels(p, 0, tw, 0, 0, tw, th);
                        shotPx = p;
                        shotW = tw;
                        shotH = th;
                        shotScale = sc;
                        shotAt = System.currentTimeMillis();
                    } catch (Exception e) {
                        logLine("📷 Couldn't read the screenshot: " + e.getClass().getSimpleName());
                    }
                }

                @Override
                public void onFailure(int code) {
                    shotBusy = false;
                    if (code == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                        shotDenied = true;
                        logLine("📷 Not allowed to look at the screen — switch FB Auto's Accessibility OFF and ON again");
                    }
                }
            });
        } catch (Exception e) {
            shotBusy = false;
        }
    }

    /** Taps a point found on the screenshot (small-picture coordinates → screen), logging how it was found. */
    private boolean tapShot(int[] pt, String what) {
        float x = pt[0] * shotScale, y = pt[1] * shotScale;
        logLine("👆 Tap " + what + " — found on the screen picture at (" + Math.round(x) + ", " + Math.round(y) + ")");
        return tapRaw(x, y);
    }

    private int toShotY(int screenY) {
        return Math.round(screenY / shotScale);
    }

    /** The colour signature of our picture (photo, or a video's first frame) — to find it among gallery tiles. */
    private static int[] sigOf(Context c, Uri u) {
        try {
            android.graphics.Bitmap b = c.getContentResolver().loadThumbnail(u, new android.util.Size(256, 256), null);
            int side = Math.min(b.getWidth(), b.getHeight());
            android.graphics.Bitmap sq = android.graphics.Bitmap.createBitmap(b, (b.getWidth() - side) / 2,
                    (b.getHeight() - side) / 2, side, side);
            android.graphics.Bitmap sm = android.graphics.Bitmap.createScaledBitmap(sq, 64, 64, true);
            int[] p = new int[64 * 64];
            sm.getPixels(p, 0, 64, 0, 0, 64, 64);
            return Vision.signature(p, 64, new int[]{0, 0, 63, 63});
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------- the Facebook composer route (photos / videos) ----------
    // 0 home: tap "What's on your mind?" → 1 Create post: tap "Photos/videos" → 2 gallery: tap the first
    // (newest = our copy) item → 3 confirm (Next / Done / Add…) until Create post is back → 4 caption + Post.

    static final String[] MEDIA_WORDS = {"Photos/videos", "Photo/video", "Photos/Videos", "Photo/Video",
            "Photos / videos", "Photo / video", "Add photos/videos", "Add photo/video", "Photos", "Photo", "Videos",
            "Video", "Gallery", "រូបថត/វីដេអូ", "រូបថត"};
    static final String[] CREATE_POST_WORDS = {"Create post", "Create a post", "បង្កើតការបង្ហោះ"};
    static final String[] PICK_DONE_WORDS = {"Done", "Next", "Add", "Attach", "Use", "Select", "Upload", "OK",
            "Continue", "រួចរាល់", "បន្ទាប់", "បន្ថែម"};
    static final String[] ALLOW_WORDS = {"Allow all", "Allow access to all", "Allow", "While using the app",
            "Only this time", "អនុញ្ញាត"};
    private Uri galleryUri;
    private int mStep, pickDoneTaps, skipFirst, galleryTries, mLogged = -1;
    private long mStepAt;

    /** "Create post": its title, or Photos/videos together with a Post button (the home also has "Photo"). */
    private boolean composerShown(Screen s) {
        return s.fb && (s.containing(CREATE_POST_WORDS) != null || s.edit() != null
                || ((s.button(MEDIA_WORDS) != null || s.looseButton(MEDIA_WORDS) != null) && s.button(TEXT_POST_WORDS) != null));
    }

    private void mGo(int step, long now) {
        mStep = step;
        mStepAt = now;
    }

    /** Writes what is on screen once per step (to follow up on what the app saw). */
    private void mLog(Screen s, String what) {
        if (mLogged == mStep) return;
        mLogged = mStep;
        logLine("🔎 " + what + " [" + (s.pkg().isEmpty() ? "?" : s.pkg()) + "] Buttons: " + s.tappableSummary()
                + " · Texts: " + shorten(String.join(" | ", s.textsWithTop().keySet()), 250));
    }

    /** Steps 0-3 of the composer route. true = handled this tick. */
    private boolean mediaTick(long now) {
        if (mStepAt == 0) mStepAt = now;
        Screen any = Screen.readAny(this);
        Screen s = any.fb ? Screen.read(this) : any;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int W = dm.widthPixels, H = dm.heightPixels;
        // Android asks "Allow Facebook to access photos and videos?" — allow (needed to see the gallery).
        if (!any.fb && !any.pkg().equals(getPackageName())) {
            AccessibilityNodeInfo allow = any.button(ALLOW_WORDS);
            if (allow != null && any.pkg().contains("permission")) {
                logLine("Android asks to let Facebook see your photos/videos — allowing");
                click(allow);
                nextAt = now + 1500;
                return true;
            }
        }
        switch (mStep) {
            case 0: {                                             // Facebook home → "What's on your mind?"
                if (!s.fb) return false;                          // let the normal "bring it back" handle it
                if (composerShown(s)) {
                    mLog(s, "Create post is open.");
                    if (ways[wayIdx] == 4) {                       // text post: straight to typing
                        composerOpened = true;
                        mGo(4, now);
                        return false;
                    }
                    mGo(1, now);
                    return true;
                }
                mLog(s, "Home screen.");
                AccessibilityNodeInfo box = s.containing(COMPOSER_WORDS);
                if (box != null && composerTaps < 4) {
                    composerTaps++;
                    logLine("Next: open \"What's on your mind?\"");
                    click(box);
                    nextAt = now + 2500;
                } else if (box == null && composerTaps < 4 && now - mStepAt > 2500) {
                    // Facebook didn't name the box: look at it. The grey box near the top.
                    if (!freshShot()) { nextAt = now + 800; return true; }
                    int[] pill = Vision.composerPill(shotPx, shotW, shotH);
                    if (pill != null) {
                        composerTaps++;
                        logLine("Next: open \"What's on your mind?\" (Facebook didn't name it; found its grey box)");
                        tapShot(pill, "\"What's on your mind?\"");
                        nextAt = now + 2500;
                    } else {
                        if (shotDenied || Build.VERSION.SDK_INT < 30) {
                            nextWay("Facebook doesn't show its buttons to the app, and the screen can't be looked at"
                                    + (Build.VERSION.SDK_INT < 30 ? " (needs Android 11+)" : ""));
                            return true;
                        }
                        logLine("🔎 No \"What's on your mind?\" box on the screen picture yet");
                        nextAt = now + 2000;
                    }
                } else if (now - mStepAt > 40_000) {
                    nextWay("Couldn't find \"What's on your mind?\" on Facebook's home");
                } else {
                    nextAt = now + 1500;
                }
                return true;
            }
            case 1: {                                             // Create post → "Photos/videos"
                if (!s.fb) return false;
                mLog(s, "Create post screen.");
                AccessibilityNodeInfo m = s.button(MEDIA_WORDS);
                if (m == null) m = s.looseButton(MEDIA_WORDS);
                AccessibilityNodeInfo box = s.edit();
                if (m != null) {
                    logLine("Next: tap \"" + Screen.textOf(m) + "\" to open the gallery");
                    click(m);
                    mGo(2, now);
                    nextAt = now + 3000;
                } else if (s.keyboard) {
                    press(GLOBAL_ACTION_BACK);                    // the keyboard may cover the list
                    nextAt = now + 1200;
                } else if (box != null && now - mStepAt > 1500) {
                    // Look at the screen: the green Photos/videos icon in the list under the text box.
                    if (!freshShot()) { nextAt = now + 800; return true; }
                    Rect er = new Rect();
                    box.getBoundsInScreen(er);
                    int from = toShotY(er.bottom);
                    int[] icon = Vision.greenIcon(shotPx, shotW, shotH, from, from + (int) (shotH * 0.3f));
                    if (icon != null) {
                        logLine("Next: tap \"Photos/videos\" (Facebook didn't name it; found its green icon)");
                        tapShot(new int[]{icon[0] + (int) (shotW * 0.07f), icon[1]}, "\"Photos/videos\"");
                        mGo(2, now);
                        nextAt = now + 3000;
                    } else if (now - mStepAt > 25_000) {
                        nextWay("Couldn't find \"Photos/videos\" on Create post (no green icon under the text box)");
                    } else {
                        logLine("🔎 No green Photos/videos icon under the text box yet");
                        nextAt = now + 2000;
                    }
                } else if (now - mStepAt > 25_000) {
                    nextWay("Couldn't find \"Photos/videos\" on Create post");
                } else {
                    nextAt = now + 1500;
                }
                return true;
            }
            case 2: {                                             // the gallery: first item = our copy
                if (any.pkg().equals(getPackageName())) return false;
                if (any.pkg().contains("camera")) {               // opened the camera by mistake
                    logLine("That opened the camera — going back and choosing the next item");
                    press(GLOBAL_ACTION_BACK);
                    skipFirst++;
                    nextAt = now + 2000;
                    return true;
                }
                if (composerShown(s) && now - mStepAt < 3000) {   // gallery not open yet
                    nextAt = now + 1000;
                    return true;
                }
                if (composerShown(s) && now - mStepAt > 6000 && galleryTries < 2) {
                    galleryTries++;                               // the tap didn't open the gallery: try again
                    logLine("The gallery didn't open — trying Photos/videos again");
                    mGo(1, now);
                    return true;
                }
                mLog(any, "Gallery screen.");
                AccessibilityNodeInfo first = any.firstGalleryItem(W, H, dm.density, skipFirst);
                if (first != null) {
                    logLine("Next: tap the first (newest) item in the gallery — that's " + video.name);
                    click(first);
                    mGo(3, now);
                    nextAt = now + 2500;
                } else if (now - mStepAt > 3000 && !composerShown(s)) {
                    // Look at the screen: square picture tiles. Ours is the newest — and we know how it looks.
                    if (!freshShot()) { nextAt = now + 800; return true; }
                    List<int[]> tiles = Vision.gridTiles(shotPx, shotW, shotH, 12);
                    int k = Vision.pickTile(shotPx, shotW, tiles, mySig);
                    if (k >= 0 && skipFirst > 0) k = Math.min(tiles.size() - 1, k + skipFirst);
                    if (k >= 0) {
                        int[] t = tiles.get(k);
                        logLine("Next: tap " + video.name + " in the gallery (tile " + (k + 1) + " of " + tiles.size()
                                + " found on the screen" + (mySig != null ? ", the one that looks most like it" : "") + ")");
                        tapShot(new int[]{(t[0] + t[2]) / 2, (t[1] + t[3]) / 2}, "the gallery tile");
                        mGo(3, now);
                        nextAt = now + 2500;
                    } else if (now - mStepAt > 30_000) {
                        nextWay("Couldn't find the pictures in Facebook's gallery");
                    } else {
                        logLine("🔎 No gallery tiles on the screen picture yet");
                        nextAt = now + 2000;
                    }
                } else if (now - mStepAt > 30_000) {
                    nextWay("Couldn't find the photos in Facebook's gallery");
                } else {
                    nextAt = now + 1500;
                }
                return true;
            }
            case 3: {                                             // confirm the choice until Create post is back
                if (any.pkg().contains("camera")) {
                    logLine("That opened the camera — going back and choosing the next item");
                    press(GLOBAL_ACTION_BACK);
                    skipFirst++;
                    mGo(2, now);
                    nextAt = now + 2000;
                    return true;
                }
                if (composerShown(s) && now - mStepAt > 1500) {
                    mLog(s, "Back on Create post with the item.");
                    logLine("Next: caption, then Post");
                    mGo(4, now);
                    return false;                                 // continue with caption + Post this tick
                }
                mLog(any, "After choosing the item.");
                AccessibilityNodeInfo ok = any.button(PICK_DONE_WORDS);
                if (ok == null) ok = any.looseButton(PICK_DONE_WORDS);
                if (ok != null && pickDoneTaps < 5) {
                    pickDoneTaps++;
                    mLogged = -1;                                 // log the next screen too
                    logLine("Next: confirm with \"" + Screen.textOf(ok) + "\"");
                    click(ok);
                    nextAt = now + 2500;
                } else if (ok == null && pickDoneTaps < 4 && now - mStepAt > 3500 && !composerShown(s)) {
                    // Look at the screen: a blue Next/Done — a wide bar at the bottom, or blue words top right.
                    if (!freshShot()) { nextAt = now + 800; return true; }
                    int[] b = Vision.blueBar(shotPx, shotW, shotH, (int) (shotH * 0.6f));
                    String where = "the blue button at the bottom";
                    if (b == null) {
                        b = Vision.blueTopRight(shotPx, shotW, shotH);
                        where = "the blue Next/Done at the top right";
                    }
                    if (b != null) {
                        pickDoneTaps++;
                        mLogged = -1;
                        logLine("Next: confirm the choice (" + where + ")");
                        tapShot(b, where);
                        nextAt = now + 2500;
                    } else {
                        logLine("🔎 No blue Next/Done on the screen picture — waiting for Create post to come back");
                        nextAt = now + 2500;
                    }
                } else if (now - mStepAt > 45_000) {
                    nextWay("The chosen item didn't come back to Create post");
                } else {
                    nextAt = now + 1500;
                }
                return true;
            }
            default:
                return false;
        }
    }

    // ---------- RESETTING: a fresh Facebook for every post ----------
    // Before each post: bring Facebook up, press Back until its home screen — answering "Discard post?"
    // and similar questions with Discard — then close Facebook, so the post starts in a freshly opened Facebook.
    // (Runs before the item is handed to Facebook, so nothing of THIS post can be lost.)

    static final String[] DISCARD_WORDS = {"Discard post", "Discard reel", "Discard draft", "Discard changes",
            "Discard", "Delete draft", "Don't save", "Do not save", "Leave", "Leave page", "Exit",
            "បោះបង់ការបង្ហោះ", "បោះបង់", "ចាកចេញ"};
    static final String[] HOME_WORDS = {"What's on your mind", "តើអ្នកកំពុងគិតអ្វី"};
    private int resetBacks, resetDiscards, resetOpens;
    private boolean resetKilled;

    private void startReset() {
        Intent fb = getPackageManager().getLaunchIntentForPackage(FB);
        if (fb == null) {
            fail("Facebook app not found");
            return;
        }
        fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);     // bring it up as it is (to clear what's left in it)
        startActivity(fb);
        resetBacks = resetDiscards = 0;
        resetOpens = 1;
        resetKilled = false;
        logLine("Fresh start: going back to Facebook's home…");
        go(Phase.RESETTING);
        nextAt = System.currentTimeMillis() + 3000;
    }

    private void resetTick(long now) {
        if (resetKilled) return;                          // waiting for the close + fresh open
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (resetBacks == 0 && resetOpens < 3) {     // Facebook not up yet
                resetOpens++;
                nextAt = now + 2000;
                return;
            }
            killFacebookThenPost("Facebook left");      // Back went past Facebook's home: it's closed already
            return;
        }
        // A question while going back ("Discard post?", "Save as draft?"): always throw the old draft away.
        AccessibilityNodeInfo d = s.button(DISCARD_WORDS);
        if (d == null) d = s.looseButton(new String[]{"Discard"});
        if (d != null && resetDiscards < 6 && click(d)) {
            resetDiscards++;
            logLine("Discarded an unfinished post (\"" + Screen.textOf(d) + "\")");
            nextAt = now + 1500;
            return;
        }
        // Home: the "What's on your mind?" box (not the text box of a composer).
        boolean home = s.edit() == null && s.containing(HOME_WORDS) != null;
        if (!home && resetBacks == 0 && s.tappableLabels().isEmpty() && now - phaseAt < 12_000) {
            nextAt = now + 1500;                          // Facebook still starting (splash): wait before pressing Back
            return;
        }
        if (home || resetBacks >= 8 || now - phaseAt > 45_000) {
            killFacebookThenPost(home ? "On Facebook's home" : "Went back " + resetBacks + " times");
            return;
        }
        if (s.keyboard) {
            press(GLOBAL_ACTION_BACK);      // close the keyboard first
            nextAt = now + 800;
            return;
        }
        press(GLOBAL_ACTION_BACK);
        resetBacks++;
        nextAt = now + 1300;
    }

    /** Home screen, close Facebook (unless it is still uploading an earlier post), then the fresh share. */
    @SuppressWarnings("deprecation")
    private void killFacebookThenPost(String why) {
        resetKilled = true;
        press(GLOBAL_ACTION_HOME);
        h.postDelayed(() -> {
            if (phase != Phase.RESETTING) return;
            if (Uploads.isUploading()) {
                logLine(why + " — Facebook is still uploading an earlier post, so it's left open");
            } else {
                try {
                    android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                    am.killBackgroundProcesses(FB);
                    logLine(why + " — closed Facebook for a fresh start");
                } catch (Exception e) {
                    logLine(why + " — couldn't close Facebook (" + e.getClass().getSimpleName() + "), continuing");
                }
            }
            h.postDelayed(() -> {
                if (phase != Phase.RESETTING) return;
                openWay();
            }, 2000);
        }, 1500);
    }

    // ---------- the tick ----------

    private long loginCheckAt;

    /** Facebook's login screen is showing while a post is being prepared (checked every 5 s, before Share only). */
    private boolean loggedOut(long now) {
        if (shareTapped || now - loginCheckAt < 5000) return false;
        if (phase != Phase.RESETTING && phase != Phase.OPENING && phase != Phase.COMPOSING) return false;
        loginCheckAt = now;
        Screen s = Screen.read(this);
        if (!s.fb) return false;
        boolean login = false, other = false;
        for (String t : s.texts()) {
            String l = Words.norm(t);
            if (l.equals("log in") || l.equals("log into facebook") || l.equals("ចូល")) login = true;
            if (l.startsWith("forgot password") || l.equals("create new account") || l.startsWith("mobile number or email"))
                other = true;
        }
        return login && other;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if (now < nextAt) return;
        if (clearSystemPopup(now)) return;     // e.g. "Smart suggestions keeps stopping" on top of Facebook
        if (loggedOut(now)) {
            fail("Facebook is logged out — open Facebook on the phone and log in");
            return;
        }
        switch (phase) {
            case WAKING: wakeTick(now); break;
            case RESETTING: resetTick(now); break;
            case OPENING: openingTick(now); break;
            case COMPOSING: composingTick(now); break;
            case CONFIRMING: confirmingTick(now); break;
            case UPLOADING: uploadingTick(now); break;
            case EARNINGS: earningsTick(now); break;
            case PAGE_NAME: pageNameTick(now); break;
            default: break;
        }
    }

    // ---------- Android pop-ups on top of Facebook ----------

    /** Android's own warnings that cover the screen and block every tap until they are closed. */
    private static final String[] SYS_POPUP = {"keeps stopping", "has stopped", "isn't responding", "isn’t responding",
            "not responding", "keeps crashing", "stopped working", "ឈប់ដំណើរការ"};
    private int popupTries;

    /**
     * If an Android pop-up ("… keeps stopping", "… isn't responding") is on screen, close it and wait a moment.
     * "Isn't responding" → Wait (don't kill the app); "keeps stopping" → Close app; otherwise Back.
     * Returns true when it acted, so this tick does nothing else.
     */
    private boolean clearSystemPopup(long now) {
        List<android.view.accessibility.AccessibilityWindowInfo> ws;
        try {
            ws = getWindows();
        } catch (Exception e) {
            return false;
        }
        for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
            AccessibilityNodeInfo r = w.getRoot();
            if (r == null || r.getPackageName() == null) continue;
            String pkg = r.getPackageName().toString();
            if (FB.equals(pkg) || getPackageName().equals(pkg)) continue;
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            Screen.collect(r, nodes);
            String title = null;
            for (AccessibilityNodeInfo n : nodes) {
                CharSequence t = n.getText();
                if (t == null) continue;
                String l = Words.norm(t);
                for (String k : SYS_POPUP) if (l.contains(k)) title = t.toString();
                if (title != null) break;
            }
            if (title == null) continue;
            boolean anr = Words.norm(title).contains("respond");
            String[] order = anr ? new String[]{"Wait", "OK", "Close app", "Close"}
                    : new String[]{"Close app", "Close", "OK", "Wait"};
            AccessibilityNodeInfo btn = null;
            for (String want : order) {
                for (AccessibilityNodeInfo n : nodes) {
                    if (n.isVisibleToUser() && (Words.same(n.getText(), want) || Words.same(n.getContentDescription(), want))) {
                        btn = n;
                        break;
                    }
                }
                if (btn != null) break;
            }
            popupTries++;
            boolean ok = btn != null && popupTries % 3 != 0 && click(btn);
            if (!ok) press(GLOBAL_ACTION_BACK);   // every third try, or no button: Back
            logLine("Closed an Android pop-up: \"" + title + "\"" + (ok ? " (tapped " + btn.getText() + ")" : " (Back)"));
            nextAt = now + 1500;
            return true;
        }
        popupTries = 0;
        return false;
    }

    // ---------- small screen helpers ----------


    /** Scrolls the list down one page (scroll action, or a finger swipe if there is none). */
    private boolean scrollDown(Screen s, int W, int H) {
        AccessibilityNodeInfo sc = s.scrollable();
        if (sc != null) {
            logLine("↕ Scroll down");
            if (sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        }
        return swipeUp(W, H);
    }

    private boolean swipeUp(int W, int H) {
        logLine("↕ Swipe up (scroll the list)");
        Path p = new Path();
        p.moveTo(W / 2f, H * 0.75f);
        p.lineTo(W / 2f, H * 0.35f);
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 350)).build(), null, null);
    }

    // ---------- OPENING: hand the video to Facebook ----------

    private void openWay() {
        captionOk = false;
        typeTries = nextTaps = dismissTaps = closeTaps = clears = clearIdx = hintTaps = doneTaps = liteKbClosed = bringBackTries = 0;
        lastClearAt = awayUntil = shareDisabledSince = 0;
        lastClearWay = -1;
        loggedButtons = false;
        composerOpened = bgDone = false;
        composerTaps = bgTries = 0;
        mStep = pickDoneTaps = skipFirst = galleryTries = 0;
        mLogged = -1;
        mStepAt = 0;
        if (ways[wayIdx] == 5 && galleryUri == null) {        // first copy it into the gallery (off the main thread)
            final Folder.Video v = video;
            final Context app = getApplicationContext();
            logLine("📁 Copying " + v.name + " into the gallery (" + (Gallery.isVideo(v.name) ? "Movies" : "Pictures")
                    + "/" + Gallery.FOLDER + ") so it is the newest item in Facebook's gallery…");
            go(Phase.OPENING);
            nextAt = Long.MAX_VALUE;
            new Thread(() -> {
                Gallery.cleanup(app, false);
                try {
                    Uri g = Gallery.publish(app, v);
                    int[] sig = sigOf(app, g);
                    MAIN.post(() -> {
                        mySig = sig;
                        if (phase != Phase.OPENING || video != v) { Gallery.removeNow(app, g); return; }
                        galleryUri = g;
                        logLine("📁 In the gallery");
                        openWay();
                    });
                } catch (Exception e) {
                    MAIN.post(() -> { if (phase == Phase.OPENING && video == v) fail("couldn't put it in the gallery: " + e.getMessage()); });
                }
            }, "gallery-copy").start();
            return;
        }
        Uri uri = MediaProvider.uriFor(video);
        Intent i = null;
        while (i == null && wayIdx < ways.length) {
            i = buildIntent(ways[wayIdx], uri);
            if (i == null) wayIdx++;
        }
        if (i == null) {
            fail("Facebook app not found, or it can't accept this file");
            return;
        }
        int way = ways[wayIdx];
        if (way < 4) grantUriPermission(FB, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        logLine("📲 Open Facebook" + (way >= 4 ? " (home screen)" : " (share the file into it)"));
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
        logLine((way == 0 ? "Opened Facebook Reels (official share)" : way == 1 ? "Opened Facebook (reel share)"
                : way == 2 ? "Opened Facebook (video share)" : way == 3 ? "Opened Facebook (photo post)"
                : way == 5 ? "Opened Facebook → next: What's on your mind? → Photos/videos" : "Opened Facebook")
                + (Prefs.REEL.equals(kind) && wayIdx == 0 && Prefs.goodShareWay(this) == way ? " — worked last time" : ""));
        go(Phase.OPENING);
        nextAt = System.currentTimeMillis() + 5000;
    }

    private Intent buildIntent(int kind, Uri uri) {
        PackageManager pm = getPackageManager();
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (kind == 4 || kind == 5) {
            // Facebook's home screen, fresh (the "What's on your mind?" box is at the top).
            Intent home = pm.getLaunchIntentForPackage(FB);
            if (home != null) home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            return home;
        }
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
        send.setType(kind == 3 ? "image/*" : "video/*");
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
            if ((kind == 2 || kind == 3) && !reel && !other && (pick == null || name.contains("default") || label.contains("feed"))) pick = r;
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
        if (now - phaseAt > 30_000) nextWay("Facebook didn't open");
    }

    // ---------- COMPOSING: pop-ups → Next → caption → Share ----------

    private void composingTick(long now) {
        if (((ways[wayIdx] == 5 && mStep < 4) || (ways[wayIdx] == 4 && mStep == 0)) && mediaTick(now)) return;
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (now < awayUntil) return; // we switched away on purpose
            // Facebook is usually still open behind (e.g. this app came to the front): bring it back
            // (twice at most) with its app intent — no restart, the post being made stays.
            if (bringBackTries < 2 && now - phaseAt > 3000) {
                bringBackTries++;
                Intent back = getPackageManager().getLaunchIntentForPackage(FB);
                if (back != null) {
                    back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(back);
                    logLine("Facebook went to the background — bringing it back");
                    awayUntil = now + 5000;
                    nextAt = now + 2000;
                    return;
                }
            }
            if (now - phaseAt > 12_000) nextWay("Facebook closed before sharing");
            return;
        }
        AccessibilityNodeInfo edit = s.edit();
        AccessibilityNodeInfo share = s.button(postWords());
        if (share == null) share = s.looseButton(postWords());      // Lite: "Post button", "SHARE NOW ›"…
        AccessibilityNodeInfo next = s.button(NEXT_WORDS);
        if (next == null) next = s.looseButton(NEXT_WORDS);
        boolean text = Prefs.TEXT.equals(kind);
        if (text && !composerOpened) {
            if (edit != null) {
                composerOpened = true;
            } else {
                // On Facebook's home screen: open the "What's on your mind?" box. Nothing else is tapped here.
                AccessibilityNodeInfo box = s.containing(COMPOSER_WORDS);
                if (box != null && composerTaps < 4 && click(box)) {
                    composerTaps++;
                    logLine("Opened \"What's on your mind?\"");
                    nextAt = now + 2500;
                } else if (now - phaseAt > 30_000) {
                    nextWay("Couldn't find \"What's on your mind?\"");
                }
                return;
            }
        }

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
        // 3b) Facebook: the caption box is often only a grey hint ("Say something about this…") until it is
        // tapped; only then does a real text box appear. Tap the hint (a few times at most) before sharing.
        if (edit == null && !captionOk && !caption.isEmpty() && hintTaps < 3) {
            AccessibilityNodeInfo hint = s.containing(text ? COMPOSER_WORDS : CAPTION_HINT_WORDS);
            if (hint != null && click(hint)) {
                hintTaps++;
                logLine("Tapped the caption box (\"" + Screen.textOf(hint) + "\")");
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
        // 4b) Text posts: the coloured background
        if (text && captionOk && !bgDone) {
            if (Prefs.BG_OFF.equals(cfg.textBg)) {
                bgDone = true;
            } else if (chooseBackground(s, now)) {
                return;
            }
        }
        // 5) Share / Post (when the caption is in, or there's no caption box on this screen)
        if (share != null && (captionOk || caption.isEmpty() || (edit == null && !text))) {
            boolean en = Screen.enabled(share);
            if (!en && shareDisabledSince == 0) shareDisabledSince = now;
            if (en || now - shareDisabledSince > 8000) {
                if (s.keyboard) {
                    press(GLOBAL_ACTION_BACK); // keyboard may sit on top of the Share bar
                    logLine("Closed the keyboard");
                    nextAt = now + 1000;
                    return;
                }
                tapShare(share, now);
                return;
            }
        }
        // 5b) Facebook may type the caption in its own full-screen text editor with a "Done" button on top;
        // the Post button shows again after Done. (Done never posts anything.)
        if (share == null && captionOk && doneTaps < 2) {
            AccessibilityNodeInfo done = s.button(DONE_WORDS);
            if (done != null && click(done)) {
                doneTaps++;
                logLine("Tapped Done (caption typed)");
                nextAt = now + 1800;
                return;
            }
        }
        // 5c) Facebook didn't name its Post button: look at the screen for the wide blue Post bar under the
        // text box. Tapped ONCE (then CONFIRMING never taps again). Keyboard closed first (it may cover the bar).
        if (share == null && edit != null && ways[wayIdx] >= 4 && (captionOk || caption.isEmpty())
                && (!text || bgDone) && now - phaseAt > 2500) {
            if (s.keyboard && liteKbClosed < 2) {
                liteKbClosed++;
                press(GLOBAL_ACTION_BACK);
                logLine("Closed the keyboard (it may cover the Post button)");
                nextAt = now + 1500;
                return;
            }
            if (!freshShot()) { nextAt = now + 800; return; }
            Rect er = new Rect();
            edit.getBoundsInScreen(er);
            int[] bar = Vision.blueBar(shotPx, shotW, shotH, toShotY(er.bottom));
            if (bar != null) {
                if (shareTaps == 0) Uploads.resetResult();
                logLine("Next: Post (Facebook didn't name the button; found the wide blue Post bar)");
                shareLabel = null;                       // a drawn bar: no label to look for afterwards
                tapShot(bar, "Post");
                shareTaps++;
                shareTapped = true;
                shareTapAt = now;
                goneTicks = 0;
                logLine("Tapped Share");
                go(Phase.CONFIRMING);
                nextAt = now + 2500;
                return;
            }
            if (!loggedButtons) {
                loggedButtons = true;
                logLine("🔎 No blue Post bar on the screen picture under the text box yet");
            }
        }
        if (text) {
            if (now - phaseAt > 60_000) nextWay("Couldn't find Facebook's Post button");
            return; // text posts: no Next, no clearing taps on the composer
        }
        // 6) Next (Reels editor → Reel Settings)
        if (share == null && next != null && nextTaps < 8 && Screen.enabled(next) && click(next)) {
            nextTaps++;
            captionOk = false; // check the caption again on the next screen (typed again only if missing)
            typeTries = 0;
            nextAt = now + 2500;
            return;
        }
        // 6b) Facebook: the caption is in and the composer is still showing its text box, but no Post
        // button was recognised. That is NOT a grey layer — never switch away from it (that lost the post before).
        // Close the keyboard once (it can hide a bottom Post/Share bar), log what's on screen, keep looking.
        if (share == null && next == null && captionOk && edit != null) {
            if (s.keyboard && liteKbClosed < 2) {
                liteKbClosed++;
                press(GLOBAL_ACTION_BACK);
                logLine("Closed the keyboard (looking for the Post button)");
                nextAt = now + 1500;
                return;
            }
            if (!loggedButtons) {
                loggedButtons = true;
                logLine("Caption is in, but no Post/Share button found yet. Buttons on screen: " + s.tappableSummary()
                        + " · Texts: " + shorten(String.join(" | ", s.textsWithTop().keySet()), 300));
            }
            // A share that landed on a caption-only screen is a dead end: full Facebook names its buttons, so 30 s
            // without Post/Next means another way is needed (the composer route is the last one).
            if (now - phaseAt > (ways[wayIdx] < 4 ? 30_000 : 60_000))
                nextWay("Dead end: the caption is in, but this screen has no Post/Share/Next button");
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

    private String[] postWords() {
        if (Prefs.TEXT.equals(kind)) return TEXT_POST_WORDS;
        // Create post (composer route) has "Post"; plain "Share" there would be a feed post's Share button.
        if (ways[wayIdx] == 5) return TEXT_POST_WORDS;
        return Prefs.IMAGE.equals(kind) ? IMAGE_POST_WORDS : SHARE_WORDS;
    }

    /** Buttons that mean "still on the composer" (for text/photos never plain "Share" — the feed has those). */
    private String[] confirmWords() {
        if (Prefs.REEL.equals(kind) && ways[wayIdx] != 5) return SHARE_WORDS;
        List<String> w = new ArrayList<>();
        for (String x : postWords()) if (!x.equalsIgnoreCase("Share")) w.add(x);
        return w.toArray(new String[0]);
    }

    /**
     * Text posts: picks Facebook's coloured background — a random one, or the N-th one.
     * Returns true if it did something this step (so the caller waits for the next look).
     */
    private boolean chooseBackground(Screen s, long now) {
        if (caption.length() > 130) {
            logLine("Text is longer than Facebook allows for a coloured background — posting it plain");
            bgDone = true;
            return false;
        }
        float density = getResources().getDisplayMetrics().density;
        List<AccessibilityNodeInfo> sw = s.swatches(density);
        if (sw.size() >= 3) {
            int n = sw.size(), idx;
            if (Prefs.BG_NUMBER.equals(cfg.textBg)) {
                idx = Math.min(Math.max(cfg.bgNumber, 1), n) - 1;
                if (cfg.bgNumber > n) logLine("Only " + n + " backgrounds are shown — using the last one");
            } else {
                idx = random.nextInt(n);
            }
            if (click(sw.get(idx))) {
                logLine("Text background " + (idx + 1) + " of " + n + (Prefs.BG_RANDOM.equals(cfg.textBg) ? " (random)" : ""));
                bgDone = true;
                nextAt = now + 1500;
                return true;
            }
        }
        if (bgTries >= 4) {
            logLine("Couldn't find Facebook's text backgrounds — posting with a plain background. Buttons on screen: "
                    + s.tappableSummary());
            bgDone = true;
            return false;
        }
        bgTries++;
        AccessibilityNodeInfo t = s.button(new String[]{"Aa"});
        if (t == null) t = s.containing(BG_TOGGLE_WORDS);
        if (t != null && click(t)) logLine("Opened Facebook's backgrounds");
        nextAt = now + 1500;
        return true;
    }

    /** Puts the caption into the text box, REPLACING what's there. Returns true when it's in. */
    private boolean putCaption(AccessibilityNodeInfo edit) {
        if (hasCaption(edit)) {
            logLine("Caption entered");
            return true;
        }
        typeTries++;
        logLine("⌨ Type into the text box (try " + typeTries + "): \"" + shorten(caption, 60) + "\"");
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

    /** The Share/Post button that was tapped, and where — to tell later whether that screen is still open. */
    private String shareLabel;
    private final Rect shareRect = new Rect();

    private void tapShare(AccessibilityNodeInfo share, long now) {
        if (shareTaps == 0) Uploads.resetResult();
        share.getBoundsInScreen(shareRect);
        shareLabel = Words.norm(Screen.textOf(share));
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
            press(GLOBAL_ACTION_BACK);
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
            press(GLOBAL_ACTION_RECENTS);
            h.postDelayed(this::returnToFacebook, 1300);
            nextAt = now + 4000;
        } else {
            press(GLOBAL_ACTION_BACK);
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
                    if (!n.isVisibleToUser() || d.contains("close") || d.contains("app info")) continue;
                    // Only the full Facebook app's card: never this app's own ("FB Auto" / "Facebook Auto Post"),
                    // nor Facebook Lite's or Messenger's.
                    if (d.contains("digital random")) continue;
                    if (Words.isFacebookCard(d)) {
                        card = n;
                        break;
                    }
                }
                if (card != null) break;
            }
        } catch (Exception ignored) {
        }
        if (card != null && click(card)) return;
        // No Facebook card recognised: bring Facebook back with its own app icon intent (no restart,
        // keeps the post being made). Never tap a card blindly — that could open another app (or this one).
        press(GLOBAL_ACTION_BACK);
        Intent back = getPackageManager().getLaunchIntentForPackage(FB);
        if (back != null) {
            back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            h.postDelayed(() -> startActivity(back), 600);
            logLine("Facebook's card not found in Recent apps — opened Facebook directly");
        }
    }

    /**
     * Taps a harmless spot to clear a grey layer: inside the caption box (only focuses it), or the middle of the
     * screen. NEVER the top bar — in Facebook its right side is the Notifications button.
     */
    private void tapTitleBar(AccessibilityNodeInfo edit) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float x = dm.widthPixels * 0.5f, y = dm.heightPixels * 0.5f;
        if (edit != null) {
            Rect r = new Rect();
            edit.getBoundsInScreen(r);
            if (!r.isEmpty() && r.top > dm.heightPixels * 0.12f) {
                x = r.left + Math.min(r.width() / 4f, 40 * dm.density);
                y = r.exactCenterY();
            }
        }
        tapAt(x, y);
    }

    // ---------- CONFIRMING: did Facebook accept it? ----------

    private void confirmingTick(long now) {
        // Proof 1: Facebook's upload notification appeared after the tap.
        boolean uploadSeen = Uploads.lastUploadSeenAt() > shareTapAt
                || (Uploads.result() != Uploads.Result.NONE && Uploads.resultAt() > shareTapAt);
        if (uploadSeen) {
            logLine("Facebook accepted the " + kindWord() + " — following the upload…");
            toUploading(now);
            return;
        }
        Screen s = Screen.read(this);
        // Proof 2: the post screen has closed (checked twice, to be sure): the very button that was tapped is gone
        // from where it was, and no text box still holds our caption. (Facebook returns to its feed, where every
        // post has its own "Share" button and the home has a text box — those don't count.)
        boolean stillThere = s.fb && (tappedButtonStillThere(s) || captionStillThere(s));
        if (!stillThere) {
            if (++goneTicks >= 2) {
                logLine("Facebook closed the post screen — accepted");
                toUploading(now);
            }
            return;
        }
        goneTicks = 0;
        // Pop-ups that may appear after Share (answered without leaving the screen).
        AccessibilityNodeInfo d = s.button(DISMISS_WORDS);
        if (d != null && click(d)) {
            logLine("Closed a pop-up after posting");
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
        // Share is NEVER tapped a second time — if Facebook already took the first tap, that would post twice.
        if (now - shareTapAt > 90_000) {
            // Unclear: keep this video out of the next picks so it can't be posted twice by mistake.
            Prefs.markPicked(this, video.name);
            fail("Share was tapped but Facebook didn't confirm — check Facebook (the video is kept, not repeated)");
        }
    }

    private boolean tappedButtonStillThere(Screen s) {
        if (shareLabel == null || shareLabel.isEmpty() || shareRect.isEmpty()) {
            return s.button(confirmWords()) != null && s.edit() != null;   // a composer: button + text box
        }
        Rect r = new Rect();
        int tol = Math.max(60, shareRect.height() * 2);
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            if (!Words.norm(Screen.textOf(n)).equals(shareLabel)) continue;
            n.getBoundsInScreen(r);
            if (Math.abs(r.centerX() - shareRect.centerX()) < tol && Math.abs(r.centerY() - shareRect.centerY()) < tol)
                return true;
        }
        return false;
    }

    private boolean captionStillThere(Screen s) {
        String c = Words.norm(caption);
        if (c.length() > 12) c = c.substring(0, 12);
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser() || !n.isEditable()) continue;
            String t = Words.norm(n.getText());
            if (c.isEmpty() ? !t.isEmpty() : t.contains(c)) return true;
        }
        return false;
    }

    /** "reel", "photo" or "text post" — for the Log. */
    private String kindWord() {
        return Prefs.TEXT.equals(kind) ? "text post" : Prefs.IMAGE.equals(kind) ? "photo" : "reel";
    }

    /** Facebook's feed is showing (not the dashboard): its composer box or a post's own buttons. */
    private static boolean feedShown(Screen s) {
        for (String t : s.texts()) {
            String l = Words.norm(t);
            if (l.startsWith("what's on your mind") || l.startsWith("like button") || l.startsWith("share button")
                    || l.startsWith("comment, ") || l.startsWith("write a comment") || l.equals("hide post"))
                return true;
        }
        return false;
    }

    private void toUploading(long now) {
        if (Prefs.TEXT.equals(kind)) {
            success(true, "posted"); // text posts have nothing to upload
            return;
        }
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
        long grace = Prefs.IMAGE.equals(kind) ? 30_000 : 60_000; // photos often post without a notification
        if (!seen && now - uploadWaitFrom > grace) {
            success(false, "shared (no upload notification)");
        } else if (now - uploadWaitFrom > 45 * 60_000L) {
            Prefs.markPicked(this, video.name);
            Prefs.recordFailure(this, Prefs.typeEmoji(kind) + " " + video.name, "still uploading after 45 min (video kept)");
            logLine("Upload still running after 45 min; video kept");
            finish();
        }
    }

    // ---------- results ----------

    private long jobStartedAt;
    /** The ✅ Posted report, sent when the whole job (file step, earnings check) is done. */
    private Reports.PostInfo pendingAlert;
    /** Runs after the next earnings check (the daily report reads the earnings first). */
    private Runnable afterEarnings;

    private static String routeName(int way) {
        switch (way) {
            case 0: return "official Reels share";
            case 1: return "Reels share";
            case 2: return "video share";
            case 3: return "photo share";
            case 4: return "What's on your mind?";
            default: return "What's on your mind? → Photo/video";
        }
    }

    private void success(boolean confirmed, String note) {
        Prefs.recordSuccess(this, video.name, note, scheduled, kind);
        Reports.PostInfo info = new Reports.PostInfo();
        info.type = kind;
        info.name = video.name;
        info.caption = caption;
        info.folder = cfg.folder;
        info.scheduled = scheduled;
        info.startedAt = jobStartedAt > 0 ? jobStartedAt : System.currentTimeMillis();
        info.endedAt = System.currentTimeMillis();
        info.attempts = wayIdx + 1;
        info.route = routeName(ways[wayIdx]) + (confirmed ? ", upload confirmed" : "");
        info.file = Prefs.KEEP.equals(cfg.afterPost) ? "kept in the folder"
                : !confirmed ? (Prefs.MOVE.equals(cfg.afterPost) ? "will be moved to Posted in 15 minutes" : "will be deleted in 15 minutes")
                : "…";
        pendingAlert = info;
        if (Reports.wantsEarningsFirst(this)) pendingEarnings = true;   // the alert shows fresh earnings
        if (Prefs.REEL.equals(kind) && ways[wayIdx] <= 2) Prefs.setGoodShareWay(this, ways[wayIdx]); // first next time
        logLine("✅ Posted " + video.name + (scheduled
                ? " (" + Prefs.scheduledToday(this, kind) + " of " + cfg.perDay + " scheduled " + Prefs.typeName(kind) + " today)" : " (Post now)"));
        if (System.currentTimeMillis() - Earnings.lastEarningCheck(this) > EARNINGS_EVERY) pendingEarnings = true;
        if (Prefs.KEEP.equals(cfg.afterPost)) {
            finish();
            return;
        }
        if (!confirmed) {
            Folder.queueCleanup(this, video, kind); // wait 15 min so Facebook can finish uploading
            MAIN.postDelayed(() -> Folder.runPendingCleanup(getApplicationContext()), Folder.CLEANUP_DELAY_MS + 30_000);
            logLine((Prefs.MOVE.equals(cfg.afterPost) ? "Will move " : "Will delete ") + video.name + " in 15 minutes");
            finish();
            return;
        }
        go(Phase.FINISHING);
        final Folder.Video v = video;
        final Prefs.Config k = cfg;
        final Context app = getApplicationContext();
        final Reports.PostInfo info2 = info;
        new Thread(() -> {
            boolean ok = Folder.afterPost(app, k, v);
            info2.file = ok ? (Prefs.DELETE.equals(k.afterPost) ? "deleted" : "moved to the Posted folder")
                    : "⚠️ couldn't " + k.afterPost + " it (see the 📁 message)";
            MAIN.post(this::finish);
        }, "after-post").start();
    }

    private void fail(String why) {
        if (video != null && phase != Phase.EARNINGS) {
            Prefs.recordFailure(this, Prefs.typeEmoji(kind) + " " + video.name, (scheduled ? "scheduled · " : "post now · ") + why);
            // Facebook never received it → it may be picked again later. Otherwise it stays reserved.
            if (!shareTapped) {
                Prefs.unmarkPicked(this, video.name);
                Gallery.removeNow(this, galleryUri);   // never reached Facebook: remove the gallery copy now
                galleryUri = null;
            }
        }
        logLine("❌ Not posted: " + why);
        if (video != null && phase != Phase.EARNINGS && phase != Phase.PAGE_NAME) {
            Reports.alertPostProblem(getApplicationContext(), kind, video.name, cfg == null ? "" : cfg.folder, why, shareTapped);
        }
        pendingAlert = null;
        finish(); // just leave Facebook; the next reel starts it fresh, which clears any half-made draft
    }

    private void finish() {
        phase = Phase.IDLE;
        afterWake = null;
        h.removeCallbacks(ticker);
        h.postDelayed(() -> press(GLOBAL_ACTION_HOME), 1500);
        releaseWake();
        notifyUi();
        if (!pendingEarnings) {
            Reports.PostInfo a = pendingAlert;
            pendingAlert = null;
            if (a != null) Reports.alertPostSuccess(getApplicationContext(), a);
            Runnable r = afterEarnings;
            afterEarnings = null;
            if (r != null) h.postDelayed(r, 1500);
        }
        if (pendingEarnings) {
            h.postDelayed(() -> { if (!isBusy()) refreshEarnings(); }, 4000);
            return;
        }
        wokeIt = false;
        boolean lock = lockWhenDone && !noLockOnce;
        lockWhenDone = noLockOnce = false;
        if (lock) lockSoon();             // only after a posting job — not after Refresh earnings
    }

    private boolean noLockOnce, lockWhenDone;

    /**
     * Locks the screen after a posting job — whether or not the app woke the phone.
     * Waits until Facebook has gone to Home; skips it if another job started in the meantime.
     */
    private void lockSoon() {
        h.postDelayed(() -> {
            if (isBusy() || pendingEarnings) return;           // more work queued: lock after that one
            if (Build.VERSION.SDK_INT < 28) {
                logLine("Can't lock the screen on Android " + Build.VERSION.RELEASE + " (needs Android 9 or newer)");
                return;
            }
            if (press(GLOBAL_ACTION_LOCK_SCREEN)) logLine("🔒 Job finished — screen locked");
            else logLine("Couldn't lock the screen");
        }, 3000);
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
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            boolean on = pm.isInteractive(), locked = km != null && km.isKeyguardLocked();
            String why = !on ? "the screen didn't turn on" : locked ? "the lock screen stayed up" : "the screen wasn't ready";
            if (scheduled && video != null) Scheduler.retryAfterWakeFailure(this, kind);
            fail("couldn't unlock the screen — " + why + " (screen on: " + (on ? "yes" : "no")
                    + " · lock screen showing: " + (locked ? "yes" : "no") + ")");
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

    // ---------- EARNINGS: dashboard link, else ☰ Menu → Creator Dashboard → Earnings ----------

    static final String[] MENU_WORDS = {"Menu", "Open menu", "Main menu", "Bookmarks", "ម៉ឺនុយ"};
    /** Things only Facebook's ☰ Menu shows: two of them on screen = the menu is open. */
    static final String[] MENU_OPEN_WORDS = {"Your shortcuts", "See more", "See less", "Settings and privacy",
            "Settings & privacy", "Help and support", "Help & support", "Log out", "Creator Dashboard",
            "Professional dashboard", "Memories", "Saved", "Marketplace", "Find friends", "Feeds", "Ad Center"};
    static final String[] DASHBOARD_WORDS = {"Creator Dashboard", "Professional dashboard", "Creator studio",
            "ផ្ទាំងគ្រប់គ្រងអ្នកបង្កើត", "ផ្ទាំងគ្រប់គ្រងអ្នកជំនាញ", "Dashboard", "ផ្ទាំងគ្រប់គ្រង"};
    static final String[] EARNINGS_WORDS = {"Approximate earnings", "Estimated earnings", "Earnings", "Monetization",
            "Monetisation", "Content monetization", "ប្រាក់ចំណូល", "ការរកប្រាក់"};

    private final Set<String> earnClicked = new HashSet<>();
    private boolean viaMenu, dashOpened, seeMoreTapped;
    private int menuTaps, scrolls, menuLinkTries, menuShotTaps, menuScrolls;
    private String earnSeen = "-";
    private long dashAt;

    /** Opens Facebook and reads the earnings (after the current reel, if busy). */
    public void refreshEarnings() {
        if (isBusy()) {
            pendingEarnings = true;
            logLine("Will read earnings after this post");
            return;
        }
        pendingEarnings = false;
        earnClicked.clear();
        viaMenu = dashOpened = false;
        resetMenuSteps();
        scrolls = 0;
        earnSeen = "-";
        video = null;
        wakeThen(this::startEarnings);
        startTicking();
    }

    /**
     * Reads the earnings, then runs {@code then} (the daily report). If the screen was off, it is locked again
     * afterwards. Returns false if FB Auto is busy.
     */
    public boolean refreshEarningsThen(Runnable then) {
        if (isBusy()) return false;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        lockWhenDone = !pm.isInteractive();
        afterEarnings = then;
        refreshEarnings();
        return true;
    }

    private void resetMenuSteps() {
        menuTaps = menuLinkTries = menuShotTaps = menuScrolls = 0;
        seeMoreTapped = false;
    }

    /** Full Facebook opens its own dashboard link; if that doesn't land on the dashboard, ☰ Menu is used. */
    private void startEarnings() {
        Intent link = new Intent(Intent.ACTION_VIEW, Uri.parse(Earnings.earningsLink(this)));
        link.setPackage(FB);
        link.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        boolean opened = false;
        if (getPackageManager().resolveActivity(link, 0) != null) {
            try {
                logLine("📲 Open Facebook's dashboard link (" + Earnings.earningsLink(this) + ")");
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
        logLine("📲 Open Facebook");
        startActivity(home);
        viaMenu = true;
        scrolls = 0;
        resetMenuSteps();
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

    /** Logs what Facebook shows (once per different screen), so a stuck step can be followed in the Log. */
    private void logScreen(String where, Screen s) {
        String sig = String.join("|", s.texts());
        if (sig.equals(earnSeen)) return;
        earnSeen = sig;
        logLine("🔎 " + where + ". Buttons: " + s.tappableSummary() + " · Texts: "
                + shorten(String.join(" | ", s.texts()), 300));
    }

    private void earningsTick(long now) {
        if (now - phaseAt > 100_000) {
            logLine("Couldn't find the earnings amount — open Creator Dashboard once in Facebook yourself and it "
                    + "will be saved");
            Earnings.setLastEarningCheck(this);
            finish();
            return;
        }
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (!viaMenu && now - phaseAt > 10_000) {
                logLine("The dashboard link didn't open in Facebook — going to ☰ Menu → Creator Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        logScreen(dashOpened ? "Earnings screen" : "Earnings: looking for the dashboard", s);
        if (readEarnings(s, false)) {
            finish();
            return;
        }
        if (dashOpened && feedShown(s)) {                  // that's the feed (e.g. the link opened it), not the dashboard
            logLine("🔎 That's Facebook's feed, not the dashboard — going to ☰ Menu → Creator Dashboard");
            dashOpened = false;
            earnClicked.clear();
            if (!viaMenu) {
                viaMenu = true;
                resetMenuSteps();
            }
        }
        if (!dashOpened && Earnings.looksLikeDashboard(s.texts()) && !menuOpen(s) && !feedShown(s)) {
            dashOpened = true;                                  // the link (or a tap) landed on the dashboard
            dashAt = now;
            scrolls = 0;
        }
        if (dashOpened) {
            if (s.texts().isEmpty() && now - dashAt > 12_000) {
                logLine("The dashboard opened, but Facebook shows nothing readable on it — please send a screenshot "
                        + "of that screen so the amount can be found there");
                Earnings.setLastEarningCheck(this);
                finish();
                return;
            }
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
        if (!viaMenu && feedShown(s)) {                     // the link opened the feed: the menu is reachable from here
            logLine("The dashboard link opened Facebook's feed — going to ☰ Menu → Creator Dashboard…");
            viaMenu = true;
            resetMenuSteps();
            nextAt = now + 1000;
            return;
        }
        if (!viaMenu) {                                     // the link didn't show the dashboard: use the menu
            if (now - phaseAt > 10_000) {
                logLine("The dashboard link didn't show the dashboard — going to ☰ Menu → Creator Dashboard…");
                openFacebookHome();
                nextAt = now + 5000;
            }
            return;
        }
        // In ☰ Menu: tap Creator Dashboard (it's called Professional dashboard on some accounts)
        if (menuOpen(s)) {
            AccessibilityNodeInfo d = exact(s, DASHBOARD_WORDS);
            if (d == null) d = shortContaining(s, "dashboard");      // e.g. "Page Dashboard"
            if (d != null) {
                String dn = Screen.textOf(d);
                logLine("Next: open " + dn);
                if (click(d)) {
                    logLine("Opened " + dn);
                    dashAt = now;
                    dashOpened = true;
                    scrolls = 0;
                    nextAt = now + 5000;
                    return;
                }
            }
            if (!seeMoreTapped) {                           // the menu's tiles are folded: "See more"
                AccessibilityNodeInfo more = exact(s, new String[]{"See more", "Show more"});
                if (more != null) {
                    seeMoreTapped = true;
                    click(more);
                    nextAt = now + 2500;
                    return;
                }
            }
            if (menuScrolls < 6) {                          // scroll the MENU (never the home feed)
                menuScrolls++;
                DisplayMetrics dm = getResources().getDisplayMetrics();
                scrollDown(s, dm.widthPixels, dm.heightPixels);
                nextAt = now + 2000;
                return;
            }
            logLine("☰ Menu is open, but no Creator Dashboard / Professional dashboard item was found");
            Earnings.setLastEarningCheck(this);
            finish();
            return;
        }
        if (!openMenu(s, now)) {
            logLine("Couldn't open Facebook's ☰ Menu — please send a screenshot of Facebook's home screen");
            Earnings.setLastEarningCheck(this);
            finish();
        }
    }

    private void scroll(Screen s, long now) {
        if (scrolls >= 8) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (scrollDown(s, dm.widthPixels, dm.heightPixels)) scrolls++;
        nextAt = now + 2000;
    }

    /** True when Facebook's ☰ Menu is on screen (two of its own items are visible). */
    private boolean menuOpen(Screen s) {
        int hits = 0;
        for (String w : MENU_OPEN_WORDS) if (exact(s, new String[]{w}) != null && ++hits >= 2) return true;
        return false;
    }

    /** A visible short item (a menu tile, not a feed post) whose label contains the word. */
    private static AccessibilityNodeInfo shortContaining(Screen s, String word) {
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            String l = Words.norm(Screen.textOf(n));
            if (l.length() <= 40 && l.contains(word)) return n;
        }
        return null;
    }

    /** A visible node whose text or spoken label is exactly one of the words (after cleaning). */
    private static AccessibilityNodeInfo exact(Screen s, String[] words) {
        for (String w : words) {
            String wl = Words.norm(w);
            for (AccessibilityNodeInfo n : s.nodes) {
                if (!n.isVisibleToUser()) continue;
                if (Words.norm(Screen.textOf(n)).equals(wl) || Words.norm(Words.liteLabel(n.getText())).equals(wl)
                        || Words.norm(Words.liteLabel(n.getContentDescription())).equals(wl)) return n;
            }
        }
        return null;
    }

    /**
     * One step towards Facebook's ☰ Menu: tap the button named "Menu" (twice at most), then Facebook's own menu
     * link (fb://bookmarks), then the ☰ icon found on the screen picture. Returns false when every way was tried.
     * Never scrolls the home feed.
     */
    private boolean openMenu(Screen s, long now) {
        if (menuTaps < 2) {
            AccessibilityNodeInfo m = findMenu(s);
            if (m != null) {
                menuTaps++;
                logLine("Next: open ☰ Menu");
                click(m);
                nextAt = now + 3000;
                return true;
            }
            if (menuTaps == 0 && menuLinkTries == 0 && now - phaseAt < 6000) {   // Facebook may still be loading
                nextAt = now + 1500;
                return true;
            }
            menuTaps = 2;
            logLine("🔎 No button named \"Menu\" on Facebook's screen. Buttons: " + s.tappableSummary());
        }
        if (menuLinkTries < 1) {
            menuLinkTries++;
            Intent bm = new Intent(Intent.ACTION_VIEW, Uri.parse("fb://bookmarks"));
            bm.setPackage(FB);
            bm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (getPackageManager().resolveActivity(bm, 0) != null) {
                try {
                    logLine("📲 Open Facebook's menu (fb://bookmarks)");
                    startActivity(bm);
                    nextAt = now + 4000;
                    return true;
                } catch (Exception ignored) {
                }
            }
        }
        if (menuShotTaps < 2) {
            if (!freshShot()) { nextAt = now + 800; return true; }
            int[] icon = Vision.hamburger(shotPx, shotW, shotH);
            menuShotTaps++;
            if (icon != null) {
                tapShot(icon, "☰ Menu");
                nextAt = now + 3000;
                return true;
            }
            logLine("🔎 No ☰ icon found on the screen picture");
            nextAt = now + 1500;
            return true;
        }
        return false;
    }

    /** Facebook's menu button (☰, or the Menu tab). Its label is "Menu" (exact wins) or contains "menu". */
    private AccessibilityNodeInfo findMenu(Screen s) {
        AccessibilityNodeInfo partial = null;
        for (String w : MENU_WORDS) {
            String wl = Words.norm(w);
            for (AccessibilityNodeInfo n : s.nodes) {
                if (!n.isVisibleToUser()) continue;
                for (CharSequence t : new CharSequence[]{n.getContentDescription(), n.getText()}) {
                    String l = Words.norm(Words.liteLabel(t));
                    if (l.isEmpty() || l.length() > 40) continue;
                    if (l.equals(wl)) return n;
                    if (partial == null && l.contains(wl) && !l.contains("messenger")) partial = n;
                }
            }
        }
        return partial;
    }

    // ---------- PAGE NAME: ☰ Menu → ⌄ profile switcher → the active profile/Page → back to this app ----------

    private boolean nameReturnToApp;
    private int switchTries;
    private long switchTapAt;
    private String cardName;

    /**
     * Opens Facebook's ☰ Menu, then the ⌄ profile switcher next to the name card, and reads which profile/Page is
     * active (✓). The name card itself shows your ACCOUNT even while a Page is active, so it is only a last resort.
     * Comes back to this app afterwards. Not a posting job: no waking, no locking. Returns false if busy.
     */
    public boolean readPageName(boolean returnToApp) {
        if (isBusy()) return false;
        if (!screenReady()) return false;
        nameReturnToApp = returnToApp;
        video = null;
        earnSeen = "-";
        switchTries = 0;
        switchTapAt = 0;
        cardName = null;
        logLine("👤 Reading which profile/Page is active in Facebook (☰ Menu)…");
        if (!openFacebookHome()) {
            logLine("Facebook app not found");
            return false;
        }
        go(Phase.PAGE_NAME);
        nextAt = System.currentTimeMillis() + 4000;
        startTicking();
        return true;
    }

    private void pageNameTick(long now) {
        if (now - phaseAt > 60_000) {
            nameFallback("time ran out");
            return;
        }
        Screen s = Screen.read(this);
        if (!s.fb) return;
        logScreen("Page name: Facebook", s);
        int H = getResources().getDisplayMetrics().heightPixels;
        List<String[]> items = itemsOf(s);
        if (PageName.switcherOpen(items)) {
            String name = PageName.active(items, H);
            if (name != null) {
                savePageName(name, "the active one in the ⌄ profile switcher", true);
                press(GLOBAL_ACTION_BACK);                   // close the switcher
                h.postDelayed(this::endPageName, 1200);
                phase = Phase.IDLE;
                notifyUi();
                return;
            }
            if (now - switchTapAt > 10_000) nameFallback("the profile switcher showed no name");
            return;
        }
        String seen = activeFromTexts(s);                  // "MUO Feed, see your profile" anywhere on screen
        if (seen != null) {
            savePageName(seen, "☰ Menu: \"" + seen + ", see your profile\"", true);
            endPageName();
            return;
        }
        if (menuOpen(s)) {
            String own = PageName.activeFromMenu(items);    // "MUO Feed, see your profile" = the active one
            if (own != null) {
                savePageName(own, "☰ Menu: \"" + own + ", see your profile\"", true);
                endPageName();
                return;
            }
            if (cardName == null) cardName = PageName.find(items, H);
            if (now - switchTapAt < 4000) return;            // waiting for the switcher to open
            if (switchTries >= 3) {
                nameFallback("the ⌄ profile switcher didn't open");
                return;
            }
            switchTries++;
            switchTapAt = now;
            openSwitcher(s);
            nextAt = now + 3000;
            return;
        }
        if (!openMenu(s, now)) nameFallback("☰ Menu didn't open");
    }

    /** Taps the ⌄ next to the name card at the top of ☰ Menu. */
    private void openSwitcher(Screen s) {
        logLine("Next: open the ⌄ profile switcher");
        // 1) a button that says what it is
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            String l = Words.norm(Words.liteLabel(n.getContentDescription()) + " " + Words.liteLabel(n.getText()));
            if (l.contains("see all profiles") || l.contains("open profile switcher") || l.contains("profile switcher")
                    || l.contains("switch profile")
                    || l.contains("switch account") || l.contains("your profiles") || l.contains("all profiles")) {
                click(n);
                return;
            }
        }
        // 2) the thing to the right of the name, on the same row (the ⌄, often unlabelled, may carry a "9+" badge)
        AccessibilityNodeInfo nameNode = null;
        if (cardName != null) {
            for (AccessibilityNodeInfo n : s.nodes) {
                if (n.isVisibleToUser() && cardName.equals(PageName.clean(Screen.textOf(n)))) { nameNode = n; break; }
            }
        }
        if (nameNode == null) {
            logLine("🔎 Couldn't find the name card in ☰ Menu");
            return;
        }
        Rect nr = new Rect(), card = new Rect(), r = new Rect();
        nameNode.getBoundsInScreen(nr);
        card.set(nr);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        for (AccessibilityNodeInfo p = nameNode.getParent(); p != null; p = p.getParent()) {   // the white card
            p.getBoundsInScreen(r);
            if (r.width() > dm.widthPixels * 0.98f && r.height() > dm.heightPixels * 0.5f) break;
            if (r.contains(nr) && r.height() < dm.heightPixels * 0.2f) card.set(r);
        }
        AccessibilityNodeInfo right = null;
        int bestLeft = -1;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser() || !n.isClickable()) continue;
            n.getBoundsInScreen(r);
            if (r.left < nr.right || Math.abs(r.centerY() - nr.centerY()) > Math.max(nr.height(), r.height())) continue;
            if (r.width() > dm.widthPixels / 3) continue;
            if (r.left > bestLeft) { bestLeft = r.left; right = n; }
        }
        if (right != null) {
            click(right);
            return;
        }
        // 3) no node: tap the right end of the name card, where Facebook draws the ⌄
        float x = card.right - Math.max(card.height() / 2f, 24 * dm.density), y = nr.centerY();
        logLine("👆 Tap the ⌄ at the right end of the name card at (" + Math.round(x) + ", " + Math.round(y) + ")");
        tapRaw(x, y);
    }

    /** The switcher couldn't be read: show the menu card's name, saying it may be the account, not the Page. */
    private void nameFallback(String why) {
        if (cardName != null) {
            logLine("⚠️ Couldn't read the active profile/Page (" + why + "). ☰ Menu's name card says \"" + cardName
                    + "\" — that may be your account, not the Page. Please send a screenshot of the ⌄ profile switcher.");
            savePageName(cardName + " (account?)", "☰ Menu's name card", true);
        } else {
            logLine("Couldn't read the profile/Page name (" + why + ") — please send a screenshot of ☰ Menu and of the "
                    + "⌄ profile switcher");
        }
        endPageName();
    }

    private void endPageName() {
        phase = Phase.IDLE;
        h.removeCallbacks(ticker);
        notifyUi();
        if (nameReturnToApp) {
            logLine("📲 Back to FB Auto");
            Intent me = new Intent(this, MainActivity.class);
            me.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try { startActivity(me); } catch (Exception ignored) { }
        }
        if (pendingEarnings) h.postDelayed(() -> { if (!isBusy()) refreshEarnings(); }, 4000);
    }

    /** Every visible labelled thing: {label, left, top, right, bottom, selected/checked ? "1" : "0"}. */
    private static List<String[]> itemsOf(Screen s) {
        List<String[]> items = new ArrayList<>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            String flag = n.isSelected() || n.isChecked() ? "1" : "0";
            CharSequence t = n.getText(), d = n.getContentDescription();
            String tl = t == null ? "" : t.toString().trim(), dl = Words.liteLabel(d);
            // Both: Facebook may put "MUO Feed" in the text and "MUO Feed, see your profile" in the description.
            if (!tl.isEmpty()) items.add(new String[]{tl, "" + r.left, "" + r.top, "" + r.right, "" + r.bottom, flag});
            if (!dl.isEmpty() && !dl.equals(tl))
                items.add(new String[]{dl, "" + r.left, "" + r.top, "" + r.right, "" + r.bottom, flag});
        }
        return items;
    }

    /** "X, see your profile" in any text or description on screen (Facebook's label for the active profile). */
    private static String activeFromTexts(Screen s) {
        List<String[]> items = new ArrayList<>();
        for (String t : s.texts()) items.add(new String[]{Words.liteLabel(t), "0", "0", "0", "0", "0"});
        return PageName.activeFromMenu(items);
    }

    /** You opened the ⌄ profile switcher in Facebook yourself: keep the name current. */
    private void readActiveFromSwitcher(Screen s) {
        List<String[]> items = itemsOf(s);
        String own = PageName.activeFromMenu(items);
        if (own != null) { savePageName(own, "☰ Menu", false); return; }
        if (!PageName.switcherOpen(items)) return;
        String name = PageName.active(items, getResources().getDisplayMetrics().heightPixels);
        if (name != null) savePageName(name, "the ⌄ profile switcher", false);
    }

    private void savePageName(String name, String how, boolean log) {
        String old = Prefs.pageName(this);
        Prefs.setPageName(this, name);
        if (log || !name.equals(old)) logLine("👤 Facebook is posting as: " + name + " (" + how + ")");
        notifyUi();
    }

    // ---------- small helpers ----------

    private static String shorten(String s, int n) {
        s = s.replace('\n', ' ');
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    /**
     * Clicks the node or its nearest clickable parent; falls back to a finger tap on it.
     * Facebook draws its whole screen on one big view: when the nearest clickable parent is much bigger
     * than the item (a third of the screen or more), "clicking" it would tap the middle of the screen — so the
     * item itself is tapped with a finger instead.
     */
    private boolean click(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        String lbl = Screen.textOf(node);
        logLine("👆 Tap \"" + (lbl.isEmpty() ? "(no label)" : shorten(lbl, 40)) + "\" at ("
                + r.centerX() + ", " + r.centerY() + ")");
        DisplayMetrics dm = getResources().getDisplayMetrics();
        long screen = (long) dm.widthPixels * dm.heightPixels;
        Rect pr = new Rect();
        for (AccessibilityNodeInfo n = node; n != null; n = n.getParent()) {
            if (!n.isClickable()) continue;
            if (n != node && !r.isEmpty()) {
                n.getBoundsInScreen(pr);
                long area = (long) pr.width() * pr.height(), own = (long) r.width() * r.height();
                if (area > screen / 3 && area > own * 6) break;   // the big canvas: tap the item instead
            }
            if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                lastActAt = System.currentTimeMillis();
                return true;
            }
        }
        if (r.isEmpty()) return false;
        return tapRaw(r.exactCenterX(), r.exactCenterY());
    }

    /** Back / Home / Recent apps / Lock — written to the Log BEFORE it is done. */
    private boolean press(int action) {
        String what = action == GLOBAL_ACTION_BACK ? "◀ Press Back" : action == GLOBAL_ACTION_HOME ? "🏠 Press Home"
                : action == GLOBAL_ACTION_RECENTS ? "🗂 Open Recent apps" : action == GLOBAL_ACTION_LOCK_SCREEN
                ? "🔒 Lock the screen" : "Global action " + action;
        logLine(what);
        lastActAt = System.currentTimeMillis();
        return performGlobalAction(action);
    }

    /** A finger tap at a point — written to the Log BEFORE it is done. */
    private boolean tapAt(float x, float y) {
        logLine("👆 Tap at (" + Math.round(x) + ", " + Math.round(y) + ")");
        return tapRaw(x, y);
    }

    private boolean tapRaw(float x, float y) {
        lastActAt = System.currentTimeMillis();
        Path p = new Path();
        p.moveTo(x, y);
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
    }
}
