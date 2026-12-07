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

    public static final String FB = "com.facebook.pages.app";   // Meta Business Suite

    // Facebook's words (English + Khmer). Earlier words win.
    static final String[] SHARE_WORDS = {"Share now", "Share reel", "Publish", "Post now", "Share", "Post",
            "ចែករំលែកឥឡូវនេះ", "ចែករំលែក", "បង្ហោះ"};
    static final String[] NEXT_WORDS = {"Next", "បន្ទាប់"};
    // Pop-up answers. "Keep editing" answers "Discard reel?" safely; "Discard" is never tapped.
    static final String[] DISMISS_WORDS = {"Keep editing", "Continue editing", "Not now", "Got it", "Skip", "OK",
            "Allow", "ពេលក្រោយ", "យល់ព្រម"};
    // Photo posts: Facebook's photo composer. Text posts: "What's on your mind?" composer.
    // (Text posts never use plain "Share": the news feed underneath has a "Share" button on every post.)
    static final String[] IMAGE_POST_WORDS = {"Publish", "Post now", "Post", "Share now", "Share", "បង្ហោះ", "ចែករំលែក"};
    static final String[] TEXT_POST_WORDS = {"Publish", "Post now", "Post", "Share now", "បង្ហោះ"};
    static final String[] COMPOSER_WORDS = {"Create post", "What's on your mind", "Write something", "Create a post",
            "តើអ្នកកំពុងគិតអ្វី", "សរសេរអ្វីមួយ", "បង្កើតការបង្ហោះ"};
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

    private enum Phase { IDLE, WAKING, SWITCHING, OPENING, COMPOSING, CONFIRMING, UPLOADING, FINISHING, EARNINGS }

    // Facebook's profile switcher (the ⌄ next to your name at the top of the ☰ menu)
    static final String[] SWITCHER_WORDS = {"Switch profile", "Switch profiles", "See all profiles", "All profiles",
            "Profile switcher", "Switch account", "ប្តូរប្រវត្តិរូប"};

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
        logLine("Ready: DR | Auto MBS v" + v + " can operate Business Suite");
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
            case SWITCHING: return scanning ? "Scanning your Business Suite pages…" : "Switching to " + switchTarget + "…";
            case OPENING: return "Opening Business Suite for " + n + "…";
            case COMPOSING: return Prefs.TEXT.equals(kind) ? "Posting text " + n + "…"
                    : Prefs.IMAGE.equals(kind) ? "Posting photo " + n + "…" : "Posting " + n + " (Next → caption → Share)…";
            case CONFIRMING: return "Checking Business Suite accepted " + n + "…";
            case UPLOADING:
                int pc = Uploads.percent();
                return "Business Suite is uploading " + n + (Uploads.isUploading() && pc >= 0 ? " — " + pc + "%" : "…");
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
        Prefs.markPicked(this, video.name); // reserved: can't be picked again while/after it's posted
        kind = cfg.type;
        caption = Folder.caption(this, cfg, video);
        if (Prefs.TEXT.equals(kind) && caption.isEmpty()) {
            logLine("Skipped " + video.name + ": the text file is empty");
            return false; // stays reserved, so it isn't picked again
        }
        scheduled = "Scheduled".equals(why);
        logLine("▶ " + why + ": " + video.name + "  (" + (Prefs.TEXT.equals(kind) ? "text" : "caption")
                + ": \"" + shorten(caption, 40) + "\")"
                + (Prefs.TEXT.equals(kind) || video.captionSource.isEmpty() ? "" : " · " + video.captionSource));
        // 1 = reel share, 0 = official Reels share, 2 = video share, 3 = photo share, 4 = text (Facebook home)
        // Business Suite: direct share first; if it doesn't take it, create the reel/post inside Business Suite
        // and pick the newest item from its gallery (5 = video, 6 = photo).
        if (Prefs.REEL.equals(kind)) {
            int[] o = Prefs.shareOrder(Prefs.goodShareWay(this));
            ways = java.util.Arrays.copyOf(o, o.length + 1);
            ways[o.length] = 5;
        } else {
            ways = Prefs.IMAGE.equals(kind) ? new int[]{3, 6} : new int[]{4};
        }
        wayIdx = 0;
        shareTapped = false;
        shareTaps = goneTicks = 0;
        retried = false;
        lastPct = -1;
        lockWhenDone = true;   // a posting job: lock the screen when it (and anything queued after it) is done
        wakeThen(() -> switchThen(Prefs.page(this), this::openWay));
        startTicking();
        return true;
    }

    /** Reads the names of your profiles and Pages from Facebook's profile switcher. */
    public boolean scanPages() {
        if (isBusy()) {
            logLine("Still busy — try again in a moment");
            return false;
        }
        video = null;
        scanning = true;
        viaPages = false;
        accountOk = false;
        acctTries = 0;
        logLine("Scanning your Business Suite profiles and pages…");
        wakeThen(() -> {
            switchTarget = "";
            afterSwitch = null;
            openHomeForSwitch();
        });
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

    // ---------- the tick ----------

    private void tick() {
        long now = System.currentTimeMillis();
        if (now < nextAt) return;
        if (clearSystemPopup(now)) return;     // e.g. "Smart suggestions keeps stopping" on top of Facebook
        switch (phase) {
            case WAKING: wakeTick(now); break;
            case SWITCHING: switchTick(now); break;
            case OPENING: openingTick(now); break;
            case COMPOSING: composingTick(now); break;
            case CONFIRMING: confirmingTick(now); break;
            case UPLOADING: uploadingTick(now); break;
            case EARNINGS: earningsTick(now); break;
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
            if (!ok) performGlobalAction(GLOBAL_ACTION_BACK);   // every third try, or no button: Back
            logLine("Closed an Android pop-up: \"" + title + "\"" + (ok ? " (tapped " + btn.getText() + ")" : " (Back)"));
            nextAt = now + 1500;
            return true;
        }
        popupTries = 0;
        return false;
    }

    // ---------- SWITCHING: post as the chosen profile/Page ----------

    private String switchTarget = "";
    private Runnable afterSwitch;
    private boolean scanning;
    private int swStep, swTries, noNew;
    private String lastListSig = "";

    // Route via ☰ Menu → Pages (lists every Page you manage; scroll to see them all).
    static final String[] PAGES_TILE = {"Pages", "Your Pages", "ទំព័រ"};
    private boolean viaPages, menuRead, stopSeen;
    // Scan step 0: make sure Facebook is on your own account, not acting as one of your Pages —
    // as a Page, ☰ Menu → Pages shows suggestions ("Recently visited", "… people follow this"), not your Pages.
    private boolean accountOk;
    private int acctTries;
    private static final String[] PAGE_HEADERS = {"Page", "Pages", "Your Pages", "ទំព័រ"};
    private int pgTries, pgOpenTries;
    private String menuSig = "";
    private final java.util.Set<String> headerTexts = new java.util.HashSet<>();

    private static String sigOf(Screen s) {
        return String.join("|", s.textsWithTop().keySet());
    }

    private void tapCentre(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) click(n);
        else tapAt(r.exactCenterX(), r.exactCenterY());
    }

    /** Scrolls the list down one page (scroll action, or a finger swipe if there is none). */
    private boolean scrollDown(Screen s, int W, int H) {
        AccessibilityNodeInfo sc = s.scrollable();
        if (sc != null && sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        return swipeUp(W, H);
    }

    /** On the ☰ Menu: tap "Pages" (opening "See more" or scrolling the menu to find it). false = gave up. */
    private boolean openPagesTile(Screen s, long now, int W, int H) {
        if (pgTries >= 8) return false;
        pgTries++;
        AccessibilityNodeInfo p = s.button(PAGES_TILE);
        if (p != null) {
            menuSig = sigOf(s);
            tapCentre(p);
            logLine("Opening ☰ Menu → Pages…");
            swStep = 5;
            swTries = noNew = pgOpenTries = 0;
            lastListSig = "";
            headerTexts.clear();
            stopSeen = false;
            nextAt = now + 3500;
            return true;
        }
        AccessibilityNodeInfo more = s.button(new String[]{"See more", "មើលច្រើនទៀត"});
        if (more != null) {
            tapCentre(more);
            nextAt = now + 2000;
            return true;
        }
        scrollDown(s, W, H);
        nextAt = now + 1500;
        return true;
    }

    /** On a Page that was opened from the Pages list: the button that makes you act as that Page. */
    private AccessibilityNodeInfo switchButton(Screen s) {
        AccessibilityNodeInfo b = s.button(new String[]{"Switch now", "Switch to Page", "Switch to " + switchTarget,
                "Switch Profile", "Switch", "ប្តូរឥឡូវនេះ", "ប្តូរ"});
        if (b == null) b = s.containing(new String[]{"Switch now", "Switch to"});
        return b;
    }

    private int expWay;                  // which way of tapping "View all" we're on (0..3)
    private String expSig = "", expLabel = "";

    /**
     * The "View all (53)" / "See all" button of the profile list. Prefers a label the ☰ Menu didn't have
     * (so the Menu's own "See more" is used only as a last resort), and one with a number or "page" in it.
     */
    private AccessibilityNodeInfo expander(Screen s) {
        Rect r = new Rect();
        AccessibilityNodeInfo best = null;
        int bestScore = -1;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            CharSequence t = n.getText() != null && n.getText().length() > 0 ? n.getText() : n.getContentDescription();
            if (!Words.isExpander(t)) continue;
            n.getBoundsInScreen(r);
            if (r.isEmpty()) continue;
            String l = Words.norm(t);
            Integer was = menuTexts.get(t.toString().trim());
            if (was != null && Math.abs(was - r.top) <= 8) continue;   // the Menu behind the profile list
            int score = 0;
            if (was == null) score += 4;                                // not a Menu label at all
            if (l.matches(".*\\d.*") || l.contains("page") || l.contains("profile")) score += 2;
            if (l.startsWith("view all") || l.startsWith("see all")) score += 1;
            if (score > bestScore) {
                best = n;
                bestScore = score;
            }
        }
        return best;
    }

    /** Taps "View all" a different way on each try: finger tap on the text, click, tap on its row, tap on its left. */
    private boolean tapExpander(AccessibilityNodeInfo n, int way, int H) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        float d = getResources().getDisplayMetrics().density;
        switch (way) {
            case 0:
                return tapAt(r.exactCenterX(), r.exactCenterY());
            case 1:
                for (AccessibilityNodeInfo p = n; p != null; p = p.getParent()) {
                    if (p.isClickable()) return p.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                return false;
            case 2: {                                   // the centre of its own row (not a big container)
                Rect pr = new Rect();
                for (AccessibilityNodeInfo p = n.getParent(); p != null; p = p.getParent()) {
                    p.getBoundsInScreen(pr);
                    if (pr.height() > H / 4) break;
                    if (p.isClickable()) return tapAt(pr.exactCenterX(), pr.exactCenterY());
                }
                return tapAt(r.exactCenterX(), r.exactCenterY());
            }
            default:
                return tapAt(r.left + 6 * d, r.exactCenterY());
        }
    }

    private boolean swipeUp(int W, int H) {
        Path p = new Path();
        p.moveTo(W / 2f, H * 0.75f);
        p.lineTo(W / 2f, H * 0.35f);
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 350)).build(), null, null);
    }
    private final java.util.Map<String, Integer> menuTexts = new java.util.HashMap<>();
    private String topName = "";
    private final java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();

    /** Makes sure Facebook is using {@code target} (a profile/Page name), then runs {@code then}. */
    private void switchThen(String target, Runnable then) {
        scanning = false;
        if (target == null || target.trim().isEmpty()) {
            then.run();
            return;
        }
        switchTarget = target.trim();
        afterSwitch = then;
        viaPages = false;
        openHomeForSwitch();
    }

    private void openHomeForSwitch() {
        Intent home = getPackageManager().getLaunchIntentForPackage(FB);
        if (home == null) {
            fail("Meta Business Suite app not found");
            return;
        }
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(home);
        swStep = swTries = noNew = expWay = pgOpenTries = 0;
        mbsCurrent = "";
        mbsSelector = null;
        homeTaps = 0;
        badSelectors.clear();
        if (pgTries != 99) pgTries = 0;
        menuRead = stopSeen = false;
        lastListSig = expSig = expLabel = menuSig = "";
        headerTexts.clear();
        menuTexts.clear();
        found.clear();
        topName = "";
        go(Phase.SWITCHING);
        nextAt = System.currentTimeMillis() + 4500;
    }

    private void switchDone() {
        Runnable r = afterSwitch;
        afterSwitch = null;
        if (r != null) r.run();
    }

    // Business Suite: the Page you act as is shown at the top of Home (its picture + name, with ▾).
    // Tapping it opens the list of your Pages (and Instagram accounts, which are skipped).
    static final String[] MBS_SWITCH_WORDS = {"Switch account", "Switch accounts", "Switch Page", "Change Page",
            "Select Page", "Select account", "Account switcher", "Your account", "Switch business", "ប្តូរគណនី"};
    private String mbsCurrent = "";
    private Rect mbsSelector = null;

    static final String[] MBS_HOME_TAB = {"Home", "ទំព័រដើម"};
    static final String[] MBS_SHEET_HEADERS = {"Your Account", "Your Accounts", "Your account", "Accounts",
            "Switch account", "គណនីរបស់អ្នក"};
    private int homeTaps;

    /** Business Suite's bottom "Home" tab (the app may open on Content, Inbox…). */
    private AccessibilityNodeInfo mbsHomeTab(Screen s, int H) {
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            if (!Words.same(n.getText(), "Home") && !Words.same(n.getContentDescription(), "Home")
                    && !Words.same(n.getText(), "ទំព័រដើម")) continue;
            n.getBoundsInScreen(r);
            if (r.top > H * 0.80f) return n;
        }
        return null;
    }

    /** Is this Business Suite's Home (the title "Home" at the top)? */
    private boolean mbsOnHome(Screen s, int H) {
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            if (!Words.same(n.getText(), "Home") && !Words.same(n.getText(), "ទំព័រដើម")) continue;
            n.getBoundsInScreen(r);
            if (r.top < H * 0.12f) return true;
        }
        return false;
    }

    /**
     * The account button on Business Suite Home: the round Page picture at the top-left (or a node described
     * "Switch account"…). Tapping it opens the "Your Account" panel with every Page.
     */
    private AccessibilityNodeInfo mbsSelectorNode(Screen s, int W, int H) {
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.top > H * 0.15f) continue;
            String l = Words.norm(n.getContentDescription());
            if (l.isEmpty() || l.contains("profile picture") || l.contains("cover")) continue;
            for (String w : MBS_SWITCH_WORDS) if (l.contains(Words.norm(w))) return n;
        }
        // The small round picture in the TOP BAR, on the same row as the "Home" title and to its left — not the
        // big profile pictures under the cover photo (those open "Facebook profile picture").
        Rect home = null;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser() || (!Words.same(n.getText(), "Home") && !Words.same(n.getText(), "ទំព័រដើម"))) continue;
            Rect hr = new Rect();
            n.getBoundsInScreen(hr);
            if (hr.top < H * 0.12f) home = hr;
        }
        AccessibilityNodeInfo best = null;
        int bestTop = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.height() < 8 || r.width() > W * 0.22f || r.left > W * 0.22f) continue;
            if (Words.same(n.getText(), "Home")) continue;
            if (home != null) {
                int cy = r.centerY();
                if (cy < home.top - 40 || cy > home.bottom + 40 || r.right > home.left) continue;   // not in the top bar
            } else if (r.top > H * 0.08f) {
                continue;
            }
            boolean tappable = n.isClickable() || (n.getParent() != null && n.getParent().isClickable());
            if (!tappable && n.getContentDescription() == null) continue;
            if (badSelectors.contains(r.centerX() / 20 + "," + r.centerY() / 20)) continue;   // opened the wrong panel before
            if (r.top < bestTop) {
                best = n;
                bestTop = r.top;
            }
        }
        return best;
    }

    private final java.util.Set<String> badSelectors = new java.util.HashSet<>();

    /** A line in the account list that is one of your Pages (not Instagram, not a button). */
    static boolean mbsPageLine(String t) {
        String l = Words.norm(t);
        if (l.startsWith("@") || l.contains("instagram") || l.contains("business settings") || l.contains("add account")
                || l.contains("add page") || l.contains("business portfolio") || l.contains("all businesses")
                || l.equals("facebook page") || l.equals("home")) return false;
        for (String h : MBS_SHEET_HEADERS) if (Words.same(t, h)) return false;
        return Words.looksLikePageName(t);
    }

    /**
     * Reads the "Your Account" panel: every name with "Facebook Page" just under it (Instagram accounts and
     * the screen behind the panel are left out). Returns name → its y; sheetTop = the panel's first line.
     */
    private java.util.LinkedHashMap<String, Integer> mbsSheetPages(Screen s, int[] sheetTop) {
        java.util.LinkedHashMap<String, Integer> texts = s.textsWithTop();
        // Every row has the SAME grey line "Facebook Page", so read the tags node by node (a text map keeps
        // each text only once). A row may also be one node described "Name, Facebook Page, 15".
        java.util.List<Integer> tagYs = new java.util.ArrayList<>();
        java.util.LinkedHashMap<String, Integer> rowNames = new java.util.LinkedHashMap<>();
        int headerY = -1;
        Rect nr = new Rect();
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(nr);
            for (CharSequence cs : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                if (cs == null) continue;
                String raw = cs.toString().trim();
                String l = Words.norm(raw);
                if (l.equals("facebook page")) {
                    tagYs.add(nr.top);
                } else if (l.contains("facebook page")) {
                    int k = l.indexOf("facebook page");
                    String name = raw.substring(0, Math.min(k, raw.length())).replaceAll("[,·•\\s]+$", "").trim();
                    if (mbsPageLine(name)) rowNames.put(name, nr.top);
                }
                for (String h : MBS_SHEET_HEADERS) if (Words.same(raw, h)) headerY = nr.top;
            }
        }
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        if (!tagYs.isEmpty()) {
            for (int ty : tagYs) {                     // the name is the closest line above its tag
                String owner = null;
                int oy = Integer.MIN_VALUE;
                for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                    int y = e.getValue();
                    if (y < ty && y > oy && ty - y < 200 && mbsPageLine(e.getKey())) {
                        owner = e.getKey();
                        oy = y;
                    }
                }
                if (owner != null) out.put(owner, oy);
            }
            for (java.util.Map.Entry<String, Integer> e : rowNames.entrySet()) out.putIfAbsent(e.getKey(), e.getValue());
        } else if (!rowNames.isEmpty()) {
            out.putAll(rowNames);
        } else if (headerY >= 0) {                   // no tags: every name below the panel's header
            for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                if (e.getValue() > headerY && mbsPageLine(e.getKey())) out.put(e.getKey(), e.getValue());
            }
        }
        int top = headerY;
        for (int y : out.values()) if (top < 0 || y < top) top = y;
        sheetTop[0] = top;
        return out;
    }

    /** Scrolls the "Your Account" panel only — never the list behind it. */
    private boolean scrollSheet(Screen s, int sheetTop, int W, int H) {
        Rect r = new Rect();
        AccessibilityNodeInfo best = null;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isScrollable() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (sheetTop >= 0 && (r.top > sheetTop + 40 || r.bottom < sheetTop)) continue;   // not around the panel
            if (r.top < H * 0.03f && r.height() > H * 0.9f && sheetTop > H * 0.15f) continue; // the page behind
            if (best == null || r.top > 0) best = n;
        }
        if (best != null && best.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        int y0 = Math.max(sheetTop + 60, (int) (H * 0.30f));
        Path p = new Path();
        p.moveTo(W / 2f, Math.min(H * 0.85f, y0 + H * 0.45f));
        p.lineTo(W / 2f, y0);
        return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 400)).build(), null, null);
    }

    private void switchTick(long now) {
        if (now - phaseAt > (scanning ? 300_000 : 120_000)) {
            if (scanning) {
                if (!found.isEmpty()) {
                    Prefs.setPages(this, new ArrayList<>(found));
                    logLine("Found " + found.size() + " page(s) (stopped early): " + String.join(", ", found));
                }
                logLine("Couldn't finish reading the Page list. Buttons on screen: " + Screen.read(this).tappableSummary());
                scanning = false;
                finish();
            } else {
                fail("couldn't switch to \"" + switchTarget + "\" — nothing was posted");
            }
            return;
        }
        Screen s = Screen.read(this);
        if (!s.fb) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int W = dm.widthPixels, H = dm.heightPixels;

        if (swStep == 0 || swStep == 1) {          // Business Suite Home → tap the Page picture (top-left)
            if (!mbsOnHome(s, H) && homeTaps < 3) {
                AccessibilityNodeInfo home = mbsHomeTab(s, H);
                if (home != null && click(home)) {
                    homeTaps++;
                    logLine("Going to Business Suite Home…");
                    nextAt = now + 2500;
                    return;
                }
            }
            AccessibilityNodeInfo sel = mbsSelectorNode(s, W, H);
            if (sel == null) {
                if (++swTries > 8) {
                    String why = "couldn't find the Page picture at the top of Business Suite Home. Buttons on screen: "
                            + s.tappableSummary();
                    if (scanning) {
                        logLine(why);
                        scanning = false;
                        finish();
                    } else {
                        fail(why + " — nothing was posted");
                    }
                    return;
                }
                if (swTries == 4) performGlobalAction(GLOBAL_ACTION_BACK);   // a tip/sheet may cover Home
                nextAt = now + 1500;
                return;
            }
            CharSequence d = sel.getContentDescription();
            mbsCurrent = d != null && mbsPageLine(d.toString().trim()) ? d.toString().trim() : "";
            topName = mbsCurrent;
            if (!scanning && !mbsCurrent.isEmpty() && Words.same(mbsCurrent, switchTarget)) {
                logLine("Already posting as " + switchTarget);
                switchDone();
                return;
            }
            menuTexts.clear();
            menuTexts.putAll(s.textsWithTop());
            mbsSelector = new Rect();
            sel.getBoundsInScreen(mbsSelector);
            tapCentre(sel);
            logLine(scanning ? "Opening \"Your Account\" (the Page list)…" : "Opening \"Your Account\" to switch to " + switchTarget + "…");
            swStep = 2;
            swTries = noNew = pgOpenTries = 0;
            lastListSig = "";
            nextAt = now + 2500;
            return;
        }
        if (swStep == 2) {                          // the "Your Account" panel is open
            int[] top = {-1};
            java.util.LinkedHashMap<String, Integer> pages = mbsSheetPages(s, top);
            if (pages.isEmpty()) {                   // the wrong panel ("Facebook profile picture", Edit Page info…)?
                for (String t : s.textsWithTop().keySet()) {
                    String l = Words.norm(t);
                    if (l.contains("profile picture") || l.contains("edit page info") || l.contains("cover photo")) {
                        if (mbsSelector != null) badSelectors.add(mbsSelector.centerX() / 20 + "," + mbsSelector.centerY() / 20);
                        logLine("That opened \"" + t + "\" — closing it and tapping the picture in the top bar instead");
                        performGlobalAction(GLOBAL_ACTION_BACK);
                        swStep = 1;
                        swTries = 0;
                        nextAt = now + 1500;
                        return;
                    }
                }
            }
            String sig = String.join("|", pages.keySet());
            if (pages.isEmpty() && swTries == 0) {   // not open yet
                if (++pgOpenTries <= 3) {
                    if (pgOpenTries == 2 && mbsSelector != null) tapAt(mbsSelector.exactCenterX(), mbsSelector.exactCenterY());
                    nextAt = now + 2000;
                    return;
                }
            }
            if (scanning) {
                int before = found.size();
                found.addAll(pages.keySet());
                noNew = found.size() == before ? noNew + 1 : 0;
            } else {
                Rect r = new Rect();
                for (AccessibilityNodeInfo n : s.nodes) {
                    if (!n.isVisibleToUser() || n.isEditable()) continue;
                    if (!Words.same(n.getText(), switchTarget) && !Words.same(n.getContentDescription(), switchTarget)) continue;
                    n.getBoundsInScreen(r);
                    if (top[0] >= 0 && r.top < top[0] - 10) continue;     // only inside the panel
                    boolean already = n.isSelected() || (n.getParent() != null && n.getParent().isSelected());
                    tapCentre(n);
                    logLine(already ? "Already posting as " + switchTarget : "Switching to " + switchTarget + "…");
                    swStep = 3;
                    nextAt = now + (already ? 2000 : 7000);
                    return;
                }
                noNew = sig.equals(lastListSig) ? noNew + 1 : 0;
            }
            lastListSig = sig;
            if (expWay == 0) {                       // "See all" / "View all", if the panel has one
                AccessibilityNodeInfo more = expander(s);
                if (more != null) {
                    expWay = 1;
                    tapCentre(more);
                    nextAt = now + 2500;
                    return;
                }
            }
            if (noNew < 3 && swTries < 80 && scrollSheet(s, top[0], W, H)) {
                swTries++;
                nextAt = now + 1300;
                return;
            }
            if (scanning) {
                List<String> names = new ArrayList<>(found);
                if (names.isEmpty()) {
                    logLine("No Pages found in \"Your Account\". Texts on screen: " + String.join(", ", s.textsWithTop().keySet()));
                } else {
                    Prefs.setPages(this, names);
                    logLine("Found " + names.size() + " page(s): " + String.join(", ", names));
                }
                scanning = false;
                performGlobalAction(GLOBAL_ACTION_BACK);
                finish();
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK);
                fail("\"" + switchTarget + "\" isn't in Business Suite's \"Your Account\" list — tap Scan my pages again");
            }
            return;
        }
        if (swStep == 3) {                          // Business Suite reloads as the other Page
            logLine("Now posting as " + switchTarget);
            switchDone();
        }
    }

    // ---------- OPENING: hand the video to Facebook ----------

    private void openWay() {
        captionOk = false;
        typeTries = nextTaps = dismissTaps = closeTaps = clears = clearIdx = 0;
        lastClearAt = awayUntil = shareDisabledSince = 0;
        lastClearWay = -1;
        loggedButtons = false;
        composerOpened = bgDone = false;
        homeTaps = 0;
        composerTaps = bgTries = 0;
        mediaPicked = createTapped = false;
        pickTaps = 0;
        if (wayIdx < ways.length && ways[wayIdx] >= 5) {
            openGalleryWay(ways[wayIdx]);
            return;
        }
        Uri uri = MediaProvider.uriFor(video);
        Intent i = null;
        while (i == null && wayIdx < ways.length && ways[wayIdx] < 5) {
            i = buildIntent(ways[wayIdx], uri);
            if (i == null) wayIdx++;
        }
        if (i == null && wayIdx < ways.length && ways[wayIdx] >= 5) {
            openGalleryWay(ways[wayIdx]);
            return;
        }
        if (i == null) {
            fail("Meta Business Suite not found, or it can't accept this file");
            return;
        }
        int way = ways[wayIdx];
        if (way != 4) grantUriPermission(FB, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            wayIdx++;
            if (wayIdx < ways.length) {
                openWay();
            } else {
                fail("Couldn't open Business Suite: " + e.getMessage());
            }
            return;
        }
        logLine((way == 0 ? "Opened Business Suite Reels (official share)" : way == 1 ? "Opened Business Suite (reel share)"
                : way == 2 ? "Opened Business Suite (video share)" : way == 3 ? "Opened Business Suite (photo post)" : "Opened Business Suite")
                + (Prefs.REEL.equals(kind) && wayIdx == 0 && Prefs.goodShareWay(this) == way ? " — worked last time" : ""));
        go(Phase.OPENING);
        nextAt = System.currentTimeMillis() + 4000;
    }

    // ---------- way 5 / 6: create inside Business Suite and pick the newest gallery item ----------

    private boolean mediaPicked, createTapped;
    private int pickTaps;
    private Uri galleryCopy;
    static final String[] CREATE_REEL_WORDS = {"Create reel", "Create Reel", "Reel", "បង្កើត Reel"};
    static final String[] CREATE_POST_WORDS = {"Create post", "Create a post", "Post", "បង្កើតការបង្ហោះ"};
    static final String[] ADD_MEDIA_WORDS = {"Add photo/video", "Add photos/videos", "Add media", "Photo/video",
            "Add photo", "Add video", "Gallery", "Camera roll"};

    /** Copies the file into the phone's gallery as its newest item, then opens Business Suite's Home. */
    private void openGalleryWay(int way) {
        final Folder.Video v = video;
        go(Phase.OPENING);
        nextAt = Long.MAX_VALUE;
        logLine("Business Suite didn't take a direct share — creating the " + (way == 5 ? "reel" : "post")
                + " inside Business Suite and picking it from the gallery");
        new Thread(() -> {
            Uri g = null;
            try {
                g = Folder.copyToGallery(this, v, way == 5);
            } catch (Exception e) {
                logLine("Couldn't put the file in the gallery: " + e.getMessage());
            }
            final Uri gu = g;
            h.post(() -> {
                if (gu == null) {
                    fail("couldn't hand the file to Business Suite");
                    return;
                }
                galleryCopy = gu;
                Intent home = getPackageManager().getLaunchIntentForPackage(FB);
                if (home == null) {
                    fail("Meta Business Suite app not found");
                    return;
                }
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                startActivity(home);
                go(Phase.OPENING);
                nextAt = System.currentTimeMillis() + 4000;
            });
        }).start();
    }

    /** Way 5/6, before the normal composing: tap Create reel/post, then the newest gallery item. true = acted. */
    private boolean pickFromGallery(Screen s, long now, int way) {
        if (mediaPicked) return false;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        Rect r = new Rect();
        // A gallery grid: thumbnails described as photo/video. The newest is the first one (top-left).
        AccessibilityNodeInfo first = null;
        int fy = Integer.MAX_VALUE, fx = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : s.nodes) {
            if (!n.isVisibleToUser()) continue;
            CharSequence d = n.getContentDescription();
            String l = Words.norm(d);
            boolean thumb = l.contains("video") || l.contains("photo") || l.contains("image") || l.contains("thumbnail");
            if (!thumb || l.length() > 80 || l.contains("add ") || l.contains("camera")) continue;
            n.getBoundsInScreen(r);
            if (r.top < dm.heightPixels * 0.12f || r.width() > dm.widthPixels * 0.6f) continue;
            if (r.top < fy - 20 || (Math.abs(r.top - fy) <= 20 && r.left < fx)) {
                first = n;
                fy = r.top;
                fx = r.left;
            }
        }
        if (first != null && createTapped) {
            tapCentre(first);
            mediaPicked = true;
            logLine("Picked the newest " + (way == 5 ? "video" : "photo") + " in the gallery");
            nextAt = now + 2500;
            return true;
        }
        if (!createTapped) {
            AccessibilityNodeInfo c = s.button(way == 5 ? CREATE_REEL_WORDS : CREATE_POST_WORDS);
            if (c == null) c = s.containing(way == 5 ? new String[]{"Create reel"} : new String[]{"Create post"});
            if (c != null && click(c)) {
                createTapped = true;
                logLine("Tapped " + (c.getText() != null ? c.getText() : c.getContentDescription()));
                nextAt = now + 3000;
                return true;
            }
        } else if (pickTaps < 3) {
            AccessibilityNodeInfo add = s.button(ADD_MEDIA_WORDS);
            if (add != null && click(add)) {
                pickTaps++;
                nextAt = now + 2500;
                return true;
            }
        }
        if (now - phaseAt > 40_000) {
            nextWay("Couldn't pick the file from Business Suite's gallery");
            return true;
        }
        nextAt = now + 1500;
        return true;
    }

    private void removeGalleryCopy() {
        final Uri g = galleryCopy;
        galleryCopy = null;
        if (g == null) return;
        new Thread(() -> {
            try {
                getContentResolver().delete(g, null, null);
            } catch (Exception ignored) {
            }
        }).start();
    }

    private Intent buildIntent(int kind, Uri uri) {
        PackageManager pm = getPackageManager();
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (kind == 4) {
            // Text post: Facebook's home screen, fresh (the "What's on your mind?" box is at the top).
            Intent home = pm.getLaunchIntentForPackage(FB);
            if (home != null) home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            return home;
        }
        if (kind >= 5) return null;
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
        if (now - phaseAt > 20_000) nextWay("Business Suite didn't open");
    }

    // ---------- COMPOSING: pop-ups → Next → caption → Share ----------

    private void composingTick(long now) {
        Screen s = Screen.read(this);
        if (!s.fb) {
            if (now < awayUntil) return; // we switched away on purpose
            if (createTapped && !mediaPicked && wayIdx < ways.length && ways[wayIdx] >= 5) {
                Screen any = Screen.readAny(this);           // Android's photo picker (another app)
                if (any.fb && getPackageName().equals(String.valueOf(any.root.getPackageName()))) return;
                if (any.fb && pickFromGallery(any, now, ways[wayIdx])) return;
            }
            if (now - phaseAt > 12_000) nextWay("Business Suite closed before sharing");
            return;
        }
        AccessibilityNodeInfo edit = s.edit();
        AccessibilityNodeInfo share = s.button(postWords());
        AccessibilityNodeInfo next = s.button(NEXT_WORDS);
        boolean text = Prefs.TEXT.equals(kind);
        if (!text && wayIdx < ways.length && ways[wayIdx] >= 5 && !mediaPicked) {
            AccessibilityNodeInfo tip = s.button(DISMISS_WORDS);
            if (tip != null && dismissTaps < 6 && click(tip)) {
                dismissTaps++;
                nextAt = now + 1500;
                return;
            }
            if (pickFromGallery(s, now, ways[wayIdx])) return;
        }
        if (text && !composerOpened) {
            if (edit != null) {
                composerOpened = true;
            } else {
                // On Facebook's home screen: open the "What's on your mind?" box. Nothing else is tapped here.
                AccessibilityNodeInfo box = s.containing(COMPOSER_WORDS);
                if (box == null && composerTaps == 0 && homeTaps < 2) {   // Business Suite opened on another tab
                    AccessibilityNodeInfo home = mbsHomeTab(s, getResources().getDisplayMetrics().heightPixels);
                    if (home != null && click(home)) {
                        homeTaps++;
                        nextAt = now + 2500;
                        return;
                    }
                }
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
            nextWay("Business Suite showed an error");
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
                logLine("Closed Business Suite's pop-up (X)");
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
                    performGlobalAction(GLOBAL_ACTION_BACK); // keyboard may sit on top of the Share bar
                    logLine("Closed the keyboard");
                    nextAt = now + 1000;
                    return;
                }
                tapShare(share, now);
                return;
            }
        }
        if (text) {
            if (now - phaseAt > 60_000) nextWay("Couldn't find Business Suite's Post button");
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
        if (now - phaseAt > 90_000) nextWay("Couldn't find Business Suite's Share button");
    }

    private String[] postWords() {
        return Prefs.TEXT.equals(kind) ? TEXT_POST_WORDS : Prefs.IMAGE.equals(kind) ? IMAGE_POST_WORDS : SHARE_WORDS;
    }

    /** Buttons that mean "still on the composer" (for text/photos never plain "Share" — the feed has those). */
    private String[] confirmWords() {
        if (Prefs.REEL.equals(kind)) return SHARE_WORDS;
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
            logLine("Text is longer than Business Suite allows for a coloured background — posting it plain");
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
            logLine("Couldn't find Business Suite's text backgrounds — posting with a plain background. Buttons on screen: "
                    + s.tappableSummary());
            bgDone = true;
            return false;
        }
        bgTries++;
        AccessibilityNodeInfo t = s.button(new String[]{"Aa"});
        if (t == null) t = s.containing(BG_TOGGLE_WORDS);
        if (t != null && click(t)) logLine("Opened Business Suite's backgrounds");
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
            logLine("Tapped the screen to clear Business Suite's grey layer");
            nextAt = now + 1500;
        } else if (way == 0) {
            logLine("Switching away from Business Suite and back…");
            awayUntil = now + 9000;
            performGlobalAction(GLOBAL_ACTION_RECENTS);
            h.postDelayed(this::returnToFacebook, 1300);
            nextAt = now + 4000;
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK);
            logLine("Pressed Back to clear Business Suite's grey layer");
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
            logLine("Business Suite accepted the reel — following the upload…");
            toUploading(now);
            return;
        }
        Screen s = Screen.read(this);
        // Proof 2: the Reel Settings screen has closed (checked twice, to be sure).
        boolean stillThere = s.fb && (s.button(confirmWords()) != null || s.edit() != null);
        if (!stillThere) {
            if (++goneTicks >= 2) {
                logLine("Business Suite closed the reel screen — accepted");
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
            logLine("Closed Business Suite's pop-up (X) after Share");
            nextAt = now + 1500;
            return;
        }
        // Facebook often stays on this screen for a while after Share: be patient.
        // Share is NEVER tapped a second time — if Facebook already took the first tap, that would post twice.
        if (now - shareTapAt > 90_000) {
            // Unclear: keep this video out of the next picks so it can't be posted twice by mistake.
            Prefs.markPicked(this, video.name);
            fail("Share was tapped but Business Suite didn't confirm — check Business Suite (the video is kept, not repeated)");
        }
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
            Prefs.recordFailure(this, video.name, "still uploading after 45 min (video kept)");
            logLine("Upload still running after 45 min; video kept");
            finish();
        }
    }

    // ---------- results ----------

    private void success(boolean confirmed, String note) {
        Prefs.recordSuccess(this, video.name, note, scheduled);
        if (Prefs.REEL.equals(kind)) Prefs.setGoodShareWay(this, ways[wayIdx]); // use this way first next time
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
            // Facebook never received it → it may be picked again later. Otherwise it stays reserved.
            if (!shareTapped) Prefs.unmarkPicked(this, video.name);
        }
        logLine("❌ Not posted: " + why);
        finish(); // just leave Facebook; the next reel starts it fresh, which clears any half-made draft
    }

    private void finish() {
        removeGalleryCopy();
        phase = Phase.IDLE;
        scanning = false;
        afterSwitch = null;
        afterWake = null;
        h.removeCallbacks(ticker);
        h.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_HOME), 1500);
        releaseWake();
        notifyUi();
        if (pendingEarnings) {
            h.postDelayed(() -> { if (!isBusy()) refreshEarnings(); }, 4000);
            return;
        }
        wokeIt = false;
        boolean lock = lockWhenDone && !noLockOnce;
        lockWhenDone = noLockOnce = false;
        if (lock) lockSoon();             // only after a posting job — not after Scan my pages or Refresh earnings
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
            if (performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) logLine("🔒 Post done — screen locked");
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

    // Business Suite: ☰ Menu / All tools → Monetization → earnings
    static final String[] MENU_WORDS = {"All tools", "More", "Menu", "Tools", "See all tools", "ម៉ឺនុយ", "ឧបករណ៍ទាំងអស់"};
    static final String[] DASHBOARD_WORDS = {"Monetization", "Monetisation", "Monetize", "Monetise",
            "Professional dashboard", "Creator monetization", "ការរកប្រាក់", "Dashboard"};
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
        wakeThen(() -> switchThen(Prefs.page(this), this::startEarnings));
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
            logLine("Business Suite app not found");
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
            logLine("Couldn't find the earnings amount — open it once in Business Suite yourself and it will be saved");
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
