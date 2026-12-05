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
    // Photo posts: Facebook's photo composer. Text posts: "What's on your mind?" composer.
    // (Text posts never use plain "Share": the news feed underneath has a "Share" button on every post.)
    static final String[] IMAGE_POST_WORDS = {"Post", "Share now", "Share", "Publish", "បង្ហោះ", "ចែករំលែក"};
    static final String[] TEXT_POST_WORDS = {"Post", "Publish", "Share now", "បង្ហោះ"};
    static final String[] COMPOSER_WORDS = {"What's on your mind", "Write something", "Create post",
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
            case SWITCHING: return scanning ? "Scanning your Facebook pages…" : "Switching to " + switchTarget + "…";
            case OPENING: return "Opening Facebook for " + n + "…";
            case COMPOSING: return Prefs.TEXT.equals(kind) ? "Posting text " + n + "…"
                    : Prefs.IMAGE.equals(kind) ? "Posting photo " + n + "…" : "Posting " + n + " (Next → caption → Share)…";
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
        ways = Prefs.REEL.equals(kind) ? Prefs.shareOrder(Prefs.goodShareWay(this))
                : Prefs.IMAGE.equals(kind) ? new int[]{3} : new int[]{4};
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
        logLine("Scanning your Facebook profiles and pages…");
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
            fail("Facebook app not found");
            return;
        }
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(home);
        swStep = swTries = noNew = expWay = pgOpenTries = 0;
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

    private void switchTick(long now) {
        if (now - phaseAt > (scanning || swStep >= 4 ? 300_000 : 120_000)) {
            if (scanning) {
                if (!found.isEmpty()) {          // ran out of time: keep what was found
                    Prefs.setPages(this, new ArrayList<>(found));
                    logLine("Found " + found.size() + " profile(s)/page(s) (stopped early): " + String.join(", ", found));
                }
                logLine("Couldn't finish reading Facebook's profile list. Buttons on screen: " + Screen.read(this).tappableSummary());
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

        if (swStep == 0) {                       // Facebook home → open ☰ Menu
            AccessibilityNodeInfo m = findMenu(s);
            if (m != null && click(m)) {
                swStep = 1;
                nextAt = now + 3000;
            } else {
                nextAt = now + 1500;
            }
            return;
        }
        if (swStep == 1) {                       // Menu: who are we now? then open Pages / the switcher
            if (!menuRead) {
                menuRead = true;
                menuTexts.clear();
                menuTexts.putAll(s.textsWithTop());
                // Your current profile = the topmost name on the menu (your name card).
                topName = "";
                int topY = Integer.MAX_VALUE;
                for (java.util.Map.Entry<String, Integer> e : menuTexts.entrySet()) {
                    if (e.getValue() < H * 0.35f && e.getValue() < topY && Words.looksLikeName(e.getKey())) {
                        topName = e.getKey();
                        topY = e.getValue();
                    }
                }
                if (!scanning && !viaPages && Words.same(topName, switchTarget)) {
                    logLine("Already posting as " + switchTarget);
                    switchDone();
                    return;
                }
            }
            if (scanning && !accountOk) {            // first: which profile is active? open the switcher
                AccessibilityNodeInfo sw0 = s.containing(SWITCHER_WORDS);
                AccessibilityNodeInfo card0 = sw0 == null ? s.topCard(W, H) : null;
                if (sw0 != null && click(sw0)) {
                    swStep = 8;
                    nextAt = now + 2500;
                    return;
                }
                if (card0 != null) {
                    Rect r = new Rect();
                    card0.getBoundsInScreen(r);
                    tapAt(r.right - 28 * dm.density, r.exactCenterY());
                    swStep = 8;
                    nextAt = now + 2500;
                    return;
                }
                if (++acctTries > 4) {
                    logLine("Couldn't open the profile switcher to check your account — scanning anyway");
                    accountOk = true;
                }
                nextAt = now + 1500;
                return;
            }
            if ((scanning && pgTries < 99) || viaPages) {   // ☰ Menu → Pages lists every Page you manage
                if (openPagesTile(s, now, W, H)) return;
                if (viaPages) {
                    fail("couldn't find \"Pages\" in Facebook's ☰ Menu — nothing was posted. Buttons on screen: "
                            + s.tappableSummary());
                    return;
                }
                logLine("No \"Pages\" in the ☰ Menu — reading the profile switcher instead");
                pgTries = 99;
                performGlobalAction(GLOBAL_ACTION_BACK);   // back to Home, then open the Menu again
                swStep = 0;
                menuRead = false;
                nextAt = now + 2000;
                return;
            }
            AccessibilityNodeInfo sw = s.containing(SWITCHER_WORDS);
            if (sw != null && click(sw)) {
                swStep = 2;
                nextAt = now + 2500;
                return;
            }
            // The ⌄ arrow at the right end of your name card at the top of the menu.
            AccessibilityNodeInfo card = s.topCard(W, H);
            if (card != null) {
                Rect r = new Rect();
                card.getBoundsInScreen(r);
                tapAt(r.right - 28 * dm.density, r.exactCenterY());
                swStep = 2;
                nextAt = now + 2500;
                return;
            }
            if (++swTries > 6) {
                if (scanning) {
                    logLine("Couldn't find the profile switcher. Buttons on screen: " + s.tappableSummary());
                    scanning = false;
                    finish();
                } else {
                    fail("couldn't find Facebook's profile switcher — nothing was posted");
                }
                return;
            }
            nextAt = now + 1500;
            return;
        }
        if (swStep == 8) {                       // Scan: switcher open — your account is the first name in it
            // Facebook's switcher: the active one first (✓), then every other profile/Page. Each Page has a
            // small "Page" tag under its name; your own account has none. So: account = a name with no tag,
            // other than the one Facebook is acting as now (unless that is the only untagged name).
            java.util.LinkedHashMap<String, Integer> texts = s.textsWithTop();
            java.util.List<String> names = new java.util.ArrayList<>();
            java.util.List<Integer> ys = new java.util.ArrayList<>();
            java.util.List<Integer> tags = new java.util.ArrayList<>();
            for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                Integer was = menuTexts.get(e.getKey());
                boolean isNew = was == null || Math.abs(was - e.getValue()) > 8;
                if (!isNew) continue;
                boolean tag = false;
                for (String hd : PAGE_HEADERS) if (Words.same(e.getKey(), hd)) tag = true;
                if (tag) tags.add(e.getValue());
                else if (Words.looksLikeName(e.getKey())) {
                    names.add(e.getKey());
                    ys.add(e.getValue());
                }
            }
            // sort names top to bottom
            for (int i = 0; i < names.size(); i++) for (int j = i + 1; j < names.size(); j++) {
                if (ys.get(j) < ys.get(i)) {
                    java.util.Collections.swap(names, i, j);
                    java.util.Collections.swap(ys, i, j);
                }
            }
            boolean[] isPage = new boolean[names.size()];
            for (int ty : tags) {                          // a tag belongs to the nearest name above it
                int owner = -1;
                for (int i = 0; i < names.size(); i++) if (ys.get(i) < ty) owner = i;
                if (owner >= 0) isPage[owner] = true;
            }
            java.util.List<String> plain = new java.util.ArrayList<>();
            for (int i = 0; i < names.size(); i++) if (!isPage[i]) plain.add(names.get(i));
            String account = "";
            for (String n : plain) {
                if (!Words.same(n, topName)) {
                    account = n;
                    break;
                }
            }
            if (account.isEmpty() && !plain.isEmpty()) account = plain.get(0);   // you're already on it
            if (account.isEmpty() && tags.isEmpty() && !names.isEmpty()) account = names.get(0);
            if (!account.isEmpty()) Prefs.setAccount(this, account);
            else account = Prefs.account(this);
            accountOk = true;
            if (account.isEmpty()) {
                if (++acctTries <= 3) {                 // the switcher may still be opening
                    accountOk = false;
                    nextAt = now + 1500;
                    return;
                }
                logLine("Couldn't tell which one is your account — scanning anyway. Texts on screen: "
                        + String.join(", ", texts.keySet()));
            } else if (Words.same(account, topName)) {
                logLine("On your account " + account + " ✓");
            } else {
                AccessibilityNodeInfo acc = null;
                for (AccessibilityNodeInfo n : s.nodes) {
                    if (n.isVisibleToUser() && Words.same(n.getText(), account)) {
                        acc = n;
                        break;
                    }
                }
                if (acc != null) {
                    logLine("Facebook is acting as the Page \"" + topName + "\" — switching back to your account "
                            + account + " before scanning…");
                    tapCentre(acc);
                    swStep = 0;                         // Facebook reloads; then open the ☰ Menu again
                    menuRead = false;
                    swTries = 0;
                    nextAt = now + 9000;
                    return;
                }
                logLine("Couldn't tap your account " + account + " — scanning anyway");
            }
            performGlobalAction(GLOBAL_ACTION_BACK);      // close the switcher, back to the ☰ Menu
            swStep = 1;
            menuRead = false;
            nextAt = now + 1500;
            return;
        }
        if (swStep == 4 && swTries == 0 && !expLabel.isEmpty()) {
            // Did "View all" really open? If the screen is unchanged and the button is still there, try another way.
            String sigNow = String.join("|", s.textsWithTop().keySet());
            AccessibilityNodeInfo still = expander(s);
            boolean same = sigNow.equals(expSig) && still != null;
            if (same) {
                expWay++;
                if (expWay >= 4) {
                    logLine("\"" + expLabel + "\" didn't open after 4 ways of tapping. Buttons on screen: " + s.tappableSummary());
                } else {
                    logLine("\"" + expLabel + "\" didn't open — trying another way");
                }
                swStep = 2;
                nextAt = now + 700;
                return;
            }
            logLine("Opened the full list");
            expLabel = "";
        }
        if (swStep == 2 || swStep == 4) {        // Switcher (2) or the full "View all" list (4) is open
            boolean full = swStep == 4;
            int before = found.size();
            if (scanning) {
                for (java.util.Map.Entry<String, Integer> e : s.textsWithTop().entrySet()) {
                    String t = e.getKey();
                    Integer was = menuTexts.get(t);
                    boolean isNew = full || was == null || Math.abs(was - e.getValue()) > 8;
                    if (isNew && (full ? Words.looksLikePageName(t) : Words.looksLikeName(t))) found.add(t);
                }
                if (!topName.isEmpty()) found.add(topName);
            } else {
                AccessibilityNodeInfo target = null;
                Rect r = new Rect();
                for (AccessibilityNodeInfo n : s.nodes) {
                    if (!n.isVisibleToUser() || n.isEditable()) continue;
                    if (!Words.same(n.getText(), switchTarget) && !Words.same(n.getContentDescription(), switchTarget)) continue;
                    n.getBoundsInScreen(r);
                    Integer was = menuTexts.get(n.getText() == null ? "" : n.getText().toString().trim());
                    target = n;
                    if (full || was == null || Math.abs(was - r.top) > 8) break; // prefer the one in the switcher list
                }
                if (target != null && click(target)) {
                    logLine("Switching to " + switchTarget + "…");
                    swStep = 3;
                    nextAt = now + 8000;                 // Facebook reloads as the other profile
                    return;
                }
            }
            // "View all (53)" / "See all": open the complete list (tries 4 ways of tapping it).
            if (!full && expWay < 4) {
                AccessibilityNodeInfo more = expander(s);
                if (more != null) {
                    Rect er = new Rect();
                    more.getBoundsInScreen(er);
                    if (er.bottom > H * 0.93f || er.top < 0) {   // half hidden at the edge: bring it fully on screen
                        more.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
                    }
                    CharSequence lt = more.getText() != null && more.getText().length() > 0 ? more.getText() : more.getContentDescription();
                    expLabel = lt.toString().trim();
                    expSig = String.join("|", s.textsWithTop().keySet());
                    boolean ok = tapExpander(more, expWay, H);
                    logLine("Tapping \"" + expLabel + "\" (way " + (expWay + 1) + ")" + (ok ? "…" : " — tap refused"));
                    swStep = 4;
                    swTries = 0;
                    noNew = 0;
                    lastListSig = "";
                    nextAt = now + 3000;
                    return;
                }
            }
            // Scroll down until the list stops giving anything new.
            String sig = String.join("|", s.textsWithTop().keySet());
            boolean moved = !sig.equals(lastListSig);
            lastListSig = sig;
            if (scanning) noNew = found.size() == before ? noNew + 1 : 0;
            else noNew = moved ? 0 : noNew + 1;
            int maxScrolls = full ? 80 : 6;
            boolean atEnd = swTries > 0 && noNew >= 3;
            if (!atEnd && swTries < maxScrolls) {
                AccessibilityNodeInfo sc = s.scrollable();
                boolean ok = sc != null ? sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        : swipeUp(W, H);                  // list without a scroll action: swipe it
                if (!ok && sc != null) ok = swipeUp(W, H);
                if (ok) {
                    swTries++;
                    nextAt = now + 1300;
                    return;
                }
            }
            if (scanning) {
                List<String> names = new ArrayList<>(found);
                if (names.isEmpty()) {
                    logLine("No profile names found. Buttons on screen: " + s.tappableSummary());
                } else {
                    Prefs.setPages(this, names);
                    logLine("Found " + names.size() + " profile(s)/page(s): " + String.join(", ", names));
                }
                scanning = false;
                performGlobalAction(GLOBAL_ACTION_BACK);
                if (full) performGlobalAction(GLOBAL_ACTION_BACK);
                finish();
            } else if (!viaPages) {
                logLine("\"" + switchTarget + "\" isn't in the profile switcher — looking in ☰ Menu → Pages");
                viaPages = true;
                openHomeForSwitch();
            } else {
                fail("\"" + switchTarget + "\" isn't in Facebook's profile list — tap Scan my pages again");
            }
            return;
        }
        if (swStep == 5) {                       // ☰ Menu → Pages is open: read / find the Pages, scrolling down
            java.util.LinkedHashMap<String, Integer> texts = s.textsWithTop();
            String sig = String.join("|", texts.keySet());
            if (swTries == 0 && sig.equals(menuSig)) {   // Pages didn't open yet
                AccessibilityNodeInfo p = s.button(PAGES_TILE);
                if (++pgOpenTries <= 3 && p != null) {
                    if (pgOpenTries == 2) click(p); else tapCentre(p);
                    nextAt = now + 3000;
                    return;
                }
                if (pgOpenTries <= 3) {          // screen maybe still loading
                    nextAt = now + 2000;
                    return;
                }
                if (viaPages) {
                    fail("\"Pages\" didn't open — nothing was posted. Buttons on screen: " + s.tappableSummary());
                } else {
                    logLine("\"Pages\" didn't open — reading the profile switcher instead");
                    pgTries = 99;
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    swStep = 0;
                    menuRead = false;
                    nextAt = now + 2000;
                }
                return;
            }
            if (swTries == 0 && headerTexts.isEmpty()) {   // title and tabs ("Your Pages", "Liked Pages"…) at the top
                for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                    if (e.getValue() < H * 0.22f) headerTexts.add(e.getKey());
                }
            }
            int stopY = Integer.MAX_VALUE;           // "Discover", "Suggested"… : below that, Pages aren't yours
            for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                if (Words.isListStop(e.getKey()) && !headerTexts.contains(e.getKey()) && e.getValue() < stopY) {
                    stopY = e.getValue();
                    stopSeen = true;
                }
            }
            boolean moved = !sig.equals(lastListSig);
            lastListSig = sig;
            if (scanning) {
                int before = found.size();
                if (!topName.isEmpty()) found.add(topName);
                for (java.util.Map.Entry<String, Integer> e : texts.entrySet()) {
                    if (e.getValue() < stopY && Words.looksLikeListedPage(e.getKey())) found.add(e.getKey());
                }
                noNew = found.size() == before ? noNew + 1 : 0;
                if (!stopSeen && noNew < 3 && swTries < 80 && scrollDown(s, W, H)) {
                    swTries++;
                    nextAt = now + 1300;
                    return;
                }
                List<String> names = new ArrayList<>(found);
                if (names.size() <= 1) {
                    logLine("No Pages found on the Pages screen. Texts on screen: " + String.join(", ", texts.keySet()));
                }
                if (!names.isEmpty()) {
                    Prefs.setPages(this, names);
                    logLine("Found " + names.size() + " profile(s)/page(s): " + String.join(", ", names));
                }
                scanning = false;
                performGlobalAction(GLOBAL_ACTION_BACK);
                performGlobalAction(GLOBAL_ACTION_BACK);
                finish();
                return;
            }
            Rect r = new Rect();
            for (AccessibilityNodeInfo n : s.nodes) {
                if (!n.isVisibleToUser() || n.isEditable()) continue;
                if (!Words.same(n.getText(), switchTarget) && !Words.same(n.getContentDescription(), switchTarget)) continue;
                n.getBoundsInScreen(r);
                if (r.top >= stopY) continue;
                tapAt(r.exactCenterX(), r.exactCenterY());
                logLine("Opening the Page " + switchTarget + "…");
                swStep = 6;
                swTries = 0;
                nextAt = now + 4500;
                return;
            }
            noNew = moved ? 0 : noNew + 1;
            if (!stopSeen && noNew < 3 && swTries < 80 && scrollDown(s, W, H)) {
                swTries++;
                nextAt = now + 1300;
                return;
            }
            fail("\"" + switchTarget + "\" isn't in Facebook's Pages list — tap Scan my pages again");
            return;
        }
        if (swStep == 6) {                       // The Page is open: tap "Switch now" / "Switch to Page"
            AccessibilityNodeInfo b = switchButton(s);
            if (b != null) {
                tapCentre(b);
                logLine("Switching to " + switchTarget + "…");
                swStep = 7;
                nextAt = now + 3000;
                return;
            }
            if (++swTries > 6) {
                fail("couldn't find a Switch button on " + switchTarget + "'s Page — nothing was posted. Buttons on screen: "
                        + s.tappableSummary());
                return;
            }
            nextAt = now + 1500;
            return;
        }
        if (swStep == 7) {                       // A confirmation may pop up ("Switch to X?" → Switch)
            AccessibilityNodeInfo ok = s.button(new String[]{"Switch", "Switch now", "Switch profile", "Continue", "OK", "ប្តូរ"});
            if (ok != null && swTries == 0) {
                swTries = 1;
                tapCentre(ok);
            }
            swStep = 3;
            nextAt = now + 8000;                 // Facebook reloads as the Page
            return;
        }
        // swStep 3: switched
        logLine("Now posting as " + switchTarget);
        switchDone();
    }

    // ---------- OPENING: hand the video to Facebook ----------

    private void openWay() {
        captionOk = false;
        typeTries = nextTaps = dismissTaps = closeTaps = clears = clearIdx = 0;
        lastClearAt = awayUntil = shareDisabledSince = 0;
        lastClearWay = -1;
        loggedButtons = false;
        composerOpened = bgDone = false;
        composerTaps = bgTries = 0;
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
        int way = ways[wayIdx];
        if (way != 4) grantUriPermission(FB, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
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
                : way == 2 ? "Opened Facebook (video share)" : way == 3 ? "Opened Facebook (photo post)" : "Opened Facebook")
                + (Prefs.REEL.equals(kind) && wayIdx == 0 && Prefs.goodShareWay(this) == way ? " — worked last time" : ""));
        go(Phase.OPENING);
        nextAt = System.currentTimeMillis() + 4000;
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
        AccessibilityNodeInfo share = s.button(postWords());
        AccessibilityNodeInfo next = s.button(NEXT_WORDS);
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
        boolean stillThere = s.fb && (s.button(confirmWords()) != null || s.edit() != null);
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
