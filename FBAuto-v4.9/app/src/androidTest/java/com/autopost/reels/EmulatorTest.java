package com.autopost.reels;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Posts reels on an emulator against the stand-in Facebook app (module :fakefb). */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class EmulatorTest {

    private static final Uri FAKE = Uri.parse("content://com.facebook.katana.fakerecords");

    private static Instrumentation instr() {
        return InstrumentationRegistry.getInstrumentation();
    }

    private static Context ctx() {
        return instr().getTargetContext();
    }

    private static File dir() {
        return new File(ctx().getFilesDir(), "vids");
    }

    private static void shell(String cmd) throws Exception {
        UiAutomation ua = instr().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        ParcelFileDescriptor pfd = ua.executeShellCommand(cmd);
        try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            byte[] buf = new byte[4096];
            while (in.read(buf) > 0) { /* drain */ }
        }
    }

    private static String logs() {
        StringBuilder sb = new StringBuilder("\n--- app log ---\n");
        List<String> l = Poster.log();
        for (int i = Math.max(0, l.size() - 40); i < l.size(); i++) sb.append(l.get(i)).append('\n');
        return sb.toString();
    }

    @BeforeClass
    public static void allow() throws Exception {
        String pkg = ctx().getPackageName();
        shell("settings put secure enabled_accessibility_services " + pkg + "/" + Poster.class.getName());
        shell("settings put secure accessibility_enabled 1");
        shell("cmd notification allow_listener " + pkg + "/" + Uploads.class.getName());
        shell("svc power stayon true");
        shell("input keyevent KEYCODE_WAKEUP");
        shell("wm dismiss-keyguard");
        long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end && !(Poster.isOn() && Uploads.isConnected())) Thread.sleep(500);
        assertTrue("Accessibility didn't start" + logs(), Poster.isOn());
        assertTrue("Notification access didn't start" + logs(), Uploads.isConnected());
    }

    @Before
    public void reset() throws Exception {
        waitIdle(180_000);
        ctx().getContentResolver().delete(FAKE, null, null);
        Prefs.clearState(ctx());
        Earnings.setLastEarningCheck(ctx()); // no automatic earnings check during the posting tests
        deleteTree(dir());
        dir().mkdirs();
        shell("input keyevent KEYCODE_WAKEUP");
        shell("wm dismiss-keyguard");
        shell("input keyevent KEYCODE_HOME");
        Thread.sleep(800);
    }

    // ---------- helpers ----------

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void video(String name) throws Exception {
        byte[] data = new byte[150_000];
        new Random(name.hashCode()).nextBytes(data);
        try (FileOutputStream os = new FileOutputStream(new File(dir(), name))) {
            os.write(data);
        }
    }

    private static void txt(String name, String text) throws Exception {
        try (FileOutputStream os = new FileOutputStream(new File(dir(), name))) {
            os.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void settingsFor(String type, boolean captionFromTxt, String afterPost, String bg, int bgNumber) {
        Prefs.Config k = new Prefs.Config();
        k.setType(type);
        k.folder = dir().getAbsolutePath();
        k.captionFromTxt = captionFromTxt;
        k.afterPost = afterPost;
        k.textBg = bg;
        k.bgNumber = bgNumber;
        k.running = false;
        Prefs.save(ctx(), k);
    }

    private static void png(String name) throws Exception {
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888);
        b.eraseColor(android.graphics.Color.BLUE);
        try (FileOutputStream os = new FileOutputStream(new File(dir(), name))) {
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, os);
        }
    }

    private static void settings(boolean captionFromTxt, String afterPost) {
        settingsFor(Prefs.REEL, captionFromTxt, afterPost, Prefs.BG_OFF, 1);
    }

    private static void waitIdle(long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            Poster p = Poster.get();
            if (p == null || !p.isBusy()) return;
            Thread.sleep(500);
        }
        fail("Reel didn't finish in " + ms / 1000 + "s" + logs());
    }

    private static void postOne() throws Exception {
        postOne("Post now");
    }

    private static void postOne(final String source) throws Exception {
        final boolean[] started = new boolean[1];
        instr().runOnMainSync(() -> started[0] = Poster.get().postNext(source));
        assertTrue("Didn't start" + logs(), started[0]);
        Thread.sleep(1000);
        waitIdle(180_000);
        Thread.sleep(1500); // let the move/delete thread finish
    }

    private static JSONObject fake() throws Exception {
        try (Cursor c = ctx().getContentResolver().query(FAKE, null, null, null, null)) {
            assertNotNull("Stand-in Facebook app not installed", c);
            c.moveToFirst();
            JSONObject o = new JSONObject();
            o.put("posts", new JSONArray(c.getString(0)));
            o.put("upload", c.getString(1));
            o.put("retries", c.getInt(2));
            o.put("overlayTaps", c.getColumnCount() > 3 ? c.getInt(3) : 0);
            o.put("feedShareTaps", c.getColumnCount() > 4 ? c.getInt(4) : 0);
            return o;
        }
    }

    // ---------- tests ----------

    @Test
    public void t1_screenOpensAndReadsThePageName() throws Exception {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("profile", "Zodiac Stars");                // Facebook is acting as a Page, not the account
        ctx().getContentResolver().update(FAKE, v, null, null);
        Prefs.setNameOnOpen(ctx(), "always");            // no "Read the Page name?" question in the test
        Activity a = instr().startActivitySync(new Intent(ctx(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        instr().waitForIdleSync();
        assertNotNull(a);
        // Opening the app reads the profile/Page from Facebook's ☰ Menu (name card) and comes back here.
        Thread.sleep(3000);
        waitIdle(60_000);
        assertEquals("Read the account instead of the active Page" + logs(), "Zodiac Stars", Prefs.pageName(ctx()));
        String log = String.join("\n", Poster.log());
        assertTrue("Didn't log the name" + logs(), log.contains("👤 Facebook is posting as: Zodiac Stars"));
        assertTrue("Didn't come back to the app" + logs(), log.contains("📲 Back to FB Auto"));
        assertFalse("Must not lock the screen after reading the name" + logs(), log.contains("🔒"));
        a.finish();
    }

    @Test
    public void t2_reelWithTxtCaptionThenMoved() throws Exception {
        video("a1.mp4");
        txt("a1.txt", "Hello from the txt file 🎬 #reels");
        settings(true, Prefs.MOVE);
        postOne();

        JSONObject f = fake();
        JSONArray posts = f.getJSONArray("posts");
        assertEquals("Expected one reel" + logs(), 1, posts.length());
        String log = String.join("\n", Poster.log());
        String afterShare = log.substring(log.lastIndexOf("Tapped Share"));
        assertFalse("Started the reel again after Share (duplicate/stuck draft risk)" + logs(),
                afterShare.contains("Trying another way") || afterShare.contains("Switching away"));
        JSONObject r = posts.getJSONObject(0);
        // Full Facebook: the video is shared straight into its Reels editor (Next → caption → Share now)
        assertEquals("Not posted as a reel" + logs(), "reel", r.getString("target"));
        assertTrue("Reel share not used" + logs(), log.contains("(reel share)"));
        assertEquals("Hello from the txt file 🎬 #reels", r.getString("text"));
        assertEquals("Wrong video shared" + logs(), 150_000, r.getLong("bytes"));
        assertTrue(r.getString("mime").startsWith("video/"));
        assertEquals("done", f.getString("upload"));
        assertTrue("Every tap must be logged" + logs(), log.contains("👆 Tap \"Next\""));
        assertTrue("Every typed text must be logged" + logs(), log.contains("⌨ Type into the text box"));
        assertEquals("post now · upload confirmed", Prefs.recent(ctx()).getJSONObject(0).optString("note"));
        assertEquals(1, Prefs.postedToday(ctx()));
        assertEquals("Post now must not count toward the schedule", 0, Prefs.scheduledToday(ctx()));
        // moved with its caption file
        assertFalse("video still in folder" + logs(), new File(dir(), "a1.mp4").exists());
        assertTrue("video not in Posted" + logs(), new File(dir(), "Posted/a1.mp4").exists());
        assertTrue(new File(dir(), "Posted/a1.txt").exists());
        assertFalse(new File(dir(), "a1.txt").exists());
    }

    @Test
    public void t2b_deadEndShareFallsBackToTheComposerRoute() throws Exception {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("deadEndShare", true);                  // sharing into Facebook opens a caption-only screen
        ctx().getContentResolver().update(FAKE, v, null, null);
        video("dead1.mp4");
        txt("dead1.txt", "Via What's on your mind");
        settings(true, Prefs.KEEP);
        final boolean[] started = new boolean[1];
        instr().runOnMainSync(() -> started[0] = Poster.get().postNext("Post now"));
        assertTrue("Didn't start" + logs(), started[0]);
        Thread.sleep(1000);
        waitIdle(330_000);                             // three dead ends (~35 s each), then the composer route
        Thread.sleep(1500);

        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Expected exactly one post" + logs(), 1, posts.length());
        JSONObject r = posts.getJSONObject(0);
        assertEquals("timeline", r.getString("target"));
        assertEquals("Via What's on your mind", r.getString("text"));
        assertEquals("Wrong video picked from the gallery" + logs(), 150_000, r.getLong("bytes"));
        String log = String.join("\n", Poster.log());
        assertTrue("Dead end not noticed" + logs(), log.contains("Dead end"));
        assertTrue("Not copied to the gallery" + logs(), log.contains("In the gallery"));
        assertTrue("Photos/videos not used" + logs(), log.contains("Photos/videos"));
        assertTrue("Every tap must be logged" + logs(), log.contains("👆 Tap \"What's on your mind?\""));
        assertTrue("Fell back after Share" + logs(), log.lastIndexOf("Trying another way") < log.indexOf("Tapped Share"));
    }

    @Test
    public void t3_nameCaptionThenDeleted() throws Exception {
        video("clip_b.mp4");
        txt("clip_b.txt", "this text must NOT be used");
        settings(false, Prefs.DELETE);
        postOne();

        JSONObject r = fake().getJSONArray("posts").getJSONObject(0);
        assertEquals("clip_b", r.getString("text"));
        assertFalse("video not deleted" + logs(), new File(dir(), "clip_b.mp4").exists());
        assertFalse("txt not deleted", new File(dir(), "clip_b.txt").exists());
        assertFalse(new File(dir(), "Posted").exists());
    }

    @Test
    public void t4_keepRandomNoRepeatsThenStartOver() throws Exception {
        video("v1.mp4");
        video("v2.mp4");
        video("v3.mp4");
        settings(false, Prefs.KEEP);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 3; i++) postOne();
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals(logs(), 3, posts.length());
        for (int i = 0; i < 3; i++) seen.add(posts.getJSONObject(i).getString("text"));
        assertEquals("A video was posted twice before all were posted" + logs(), 3, seen.size());
        assertTrue(new File(dir(), "v1.mp4").exists() && new File(dir(), "v2.mp4").exists() && new File(dir(), "v3.mp4").exists());

        postOne(); // all posted → starts over
        assertEquals(logs(), 4, fake().getJSONArray("posts").length());
        assertEquals(4, Prefs.postedToday(ctx()));
    }

    @Test
    public void t5_failedUploadIsRetried() throws Exception {
        video("c1.mp4");
        txt("c1.txt", "Caption FAIL_ONCE");
        settings(true, Prefs.MOVE);
        postOne();
        JSONObject f = fake();
        assertEquals("Retry not pressed" + logs(), 1, f.getInt("retries"));
        assertEquals("done", f.getString("upload"));
        assertTrue(Prefs.recent(ctx()).getJSONObject(0).optString("note").endsWith("upload confirmed"));
        assertTrue(new File(dir(), "Posted/c1.mp4").exists());
    }

    @Test
    public void t6_emptyFolder() throws Exception {
        settings(true, Prefs.MOVE);
        final boolean[] started = new boolean[1];
        instr().runOnMainSync(() -> started[0] = Poster.get().postNext("Post now"));
        assertFalse(started[0]);
    }

    private static void readEarningsVia(String dashName) throws Exception {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("dashName", dashName);
        ctx().getContentResolver().update(FAKE, v, null, null);
        Earnings.clear(ctx());
        // Like real Facebook: no link opens the dashboard, so the app must go ☰ Menu → dashboard → Monetization.
        instr().runOnMainSync(() -> Poster.get().refreshEarnings());
        Thread.sleep(1000);
        waitIdle(150_000);
        Earnings.Earning e = Earnings.lastEarning(ctx());
        assertNotNull("No earnings were read via " + dashName + logs(), e);
        assertEquals("$12.34", e.text);
        assertEquals(12.34, e.value, 1e-9);
        assertTrue(e.label, e.label.startsWith("Approximate earnings"));
        assertTrue("Didn't open " + dashName + logs(), String.join("\n", Poster.log()).contains("Opened " + dashName));
    }

    @Test
    public void t7_readsEarningsViaCreatorDashboard() throws Exception {
        readEarningsVia("Creator Dashboard");
    }

    @Test
    public void t7b_readsEarningsViaProfessionalDashboard() throws Exception {
        readEarningsVia("Professional dashboard");
    }

    @Test
    public void t7c_readsEarningsViaAnyDashboardName() throws Exception {
        readEarningsVia("Page Dashboard"); // a name the app was never told about
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("dashName", "Creator Dashboard");
        ctx().getContentResolver().update(FAKE, v, null, null);
    }

    @Test
    public void t8_postNowIgnoresDailyLimitScheduleRespectsIt() throws Exception {
        video("p1.mp4");
        video("p2.mp4");
        video("p3.mp4");
        settings(false, Prefs.KEEP);
        Prefs.Config k = Prefs.load(ctx());
        k.perDay = 1;
        Prefs.save(ctx(), k);

        postOne("Post now");
        postOne("Post now");
        assertEquals(2, Prefs.postedToday(ctx()));
        assertEquals(0, Prefs.scheduledToday(ctx()));

        postOne("Scheduled");
        assertEquals(3, Prefs.postedToday(ctx()));
        assertEquals(1, Prefs.scheduledToday(ctx()));

        // A scheduled time arrives, but today's 1 scheduled reel is already done → nothing is posted.
        k.running = true;
        Prefs.save(ctx(), k);
        instr().runOnMainSync(() -> new Scheduler().onReceive(ctx(), new Intent("com.autopost.reels.RETRY")));
        Thread.sleep(2000);
        assertFalse("Schedule posted beyond its daily limit" + logs(), Poster.get().isBusy());
        assertEquals(3, fake().getJSONArray("posts").length());
        k.running = false;
        Prefs.save(ctx(), k);
    }

    @Test
    public void t9_wakesUnlocksPostsAndLocksAgain() throws Exception {
        video("night.mp4");
        txt("night.txt", "Posted while the phone was asleep");
        settings(true, Prefs.MOVE);
        // A swipe (no-passcode) lock screen, screen off — like a phone lying on the table at night.
        shell("locksettings set-disabled false");
        shell("svc power stayon false");
        shell("input keyevent KEYCODE_SLEEP");
        Thread.sleep(3000);
        android.os.PowerManager pm = (android.os.PowerManager) ctx().getSystemService(Context.POWER_SERVICE);
        assertFalse("Screen should be off before the test", pm.isInteractive());

        postOne("Scheduled");

        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Reel not posted from a locked phone" + logs(), 1, posts.length());
        assertEquals("Posted while the phone was asleep", posts.getJSONObject(0).getString("text"));
        assertTrue("Didn't unlock" + logs(), String.join("\n", Poster.log()).contains("Screen on and unlocked"));
        assertTrue(new File(dir(), "Posted/night.mp4").exists());

        // …and it locked the phone again afterwards.
        Thread.sleep(5000);
        android.app.KeyguardManager km = (android.app.KeyguardManager) ctx().getSystemService(Context.KEYGUARD_SERVICE);
        assertTrue("Phone was not locked again" + logs(), km.isKeyguardLocked() || !pm.isInteractive());
        assertTrue(String.join("\n", Poster.log()).contains("screen locked"));
        shell("svc power stayon true");
    }

    @Test
    public void t10_captionNumberRemovedFromFileName() throws Exception {
        video("0139.Oh ya know, just tearing stuff up.mp4");
        settings(false, Prefs.KEEP);
        postOne();
        assertEquals("Oh ya know, just tearing stuff up", fake().getJSONArray("posts").getJSONObject(0).getString("text"));
    }

    @Test
    public void t11_sameScheduledTimeNeverPostsTwice() throws Exception {
        video("s1.mp4");
        video("s2.mp4");
        settings(false, Prefs.KEEP);
        Prefs.Config k = Prefs.load(ctx());
        java.util.Calendar now = java.util.Calendar.getInstance();
        k.startTime = Prefs.hhmm(now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE));
        k.every = 1;
        k.everyHours = true;
        k.perDay = 5;
        k.running = true;
        Prefs.save(ctx(), k);

        // The alarm for this time arrives…
        instr().runOnMainSync(() -> new Scheduler().onReceive(ctx(), new Intent("com.autopost.reels.RETRY")));
        Thread.sleep(1000);
        waitIdle(180_000);
        Thread.sleep(1500);
        // …and then again (a repeat alarm / the 3-minute retry) for the SAME time.
        instr().runOnMainSync(() -> new Scheduler().onReceive(ctx(), new Intent("com.autopost.reels.RETRY")));
        Thread.sleep(3000);
        waitIdle(180_000);

        assertEquals("The same posting time posted twice" + logs(), 1, fake().getJSONArray("posts").length());
        assertTrue(String.join("\n", Poster.log()).contains("Already posted for"));
        k.running = false;
        Prefs.save(ctx(), k);
    }

    @Test
    public void t12_pickedVideoIsNeverPickedTwice() throws Exception {
        video("only1.mp4");
        video("only2.mp4");
        settings(false, Prefs.MOVE);
        postOne();
        postOne();
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals(logs(), 2, posts.length());
        assertFalse("The same video was posted twice" + logs(),
                posts.getJSONObject(0).getString("text").equals(posts.getJSONObject(1).getString("text")));
    }

    @Test
    public void t13_photoWithTxtCaptionThenMoved() throws Exception {
        png("beach01.png");
        txt("beach01.txt", "0042. Beach day 🌊");
        settingsFor(Prefs.IMAGE, true, Prefs.MOVE, Prefs.BG_OFF, 1);
        postOne();
        JSONObject r = fake().getJSONArray("posts").getJSONObject(0);
        assertEquals("timeline", r.getString("target"));
        assertEquals("Beach day 🌊", r.getString("text"));
        // Shared photo → Facebook's composer: the caption box is only a hint until tapped
        assertTrue("The caption hint wasn't tapped" + logs(), String.join("\n", Poster.log()).contains("Tapped the caption box"));
        assertTrue("photo didn't reach Facebook" + logs(), r.getLong("bytes") > 0);
        assertTrue(r.getString("mime").startsWith("image/"));
        assertTrue("photo not moved" + logs(), new File(dir(), "Posted/beach01.png").exists());
        assertTrue(new File(dir(), "Posted/beach01.txt").exists());
    }

    @Test
    public void t14_textPostWithBackgroundNumber3() throws Exception {
        txt("0001.hello.txt", "0007. Hello from FB Auto");
        settingsFor(Prefs.TEXT, true, Prefs.MOVE, Prefs.BG_NUMBER, 3);
        postOne();
        JSONObject f = fake();
        JSONObject r = f.getJSONArray("posts").getJSONObject(0);
        assertEquals("Hello from FB Auto", r.getString("text"));
        assertEquals("timeline", r.getString("target"));
        assertEquals("Wrong background" + logs(), 3, r.getInt("bg"));
        assertEquals("Tapped a feed post's Share button!" + logs(), 0, f.getInt("feedShareTaps"));
        assertTrue("text file not moved" + logs(), new File(dir(), "Posted/0001.hello.txt").exists());
    }

    @Test
    public void t15_textPostRandomBackground() throws Exception {
        txt("t1.txt", "Random colour please");
        settingsFor(Prefs.TEXT, true, Prefs.KEEP, Prefs.BG_RANDOM, 1);
        postOne();
        int bg = fake().getJSONArray("posts").getJSONObject(0).getInt("bg");
        assertTrue("No random background chosen" + logs(), bg >= 1 && bg <= 8);
    }

    @Test
    public void t16_textPostPlain() throws Exception {
        txt("t2.txt", "Plain text post");
        settingsFor(Prefs.TEXT, true, Prefs.DELETE, Prefs.BG_OFF, 1);
        postOne();
        JSONObject r = fake().getJSONArray("posts").getJSONObject(0);
        assertEquals("Plain text post", r.getString("text"));
        assertEquals(0, r.getInt("bg"));
        assertFalse("text file not deleted", new File(dir(), "t2.txt").exists());
    }






    @Test
    public void t22_locksAfterAPostEvenWhenTheScreenWasAlreadyOn() throws Exception {
        txt("awake.txt", "Posted while you were holding the phone");
        settingsFor(Prefs.TEXT, true, Prefs.KEEP, Prefs.BG_OFF, 1);
        android.os.PowerManager pm = (android.os.PowerManager) ctx().getSystemService(Context.POWER_SERVICE);
        android.app.KeyguardManager km = (android.app.KeyguardManager) ctx().getSystemService(Context.KEYGUARD_SERVICE);
        shell("svc power stayon false");
        assertTrue("Screen should be on before the test", pm.isInteractive());
        postOne();                               // the app didn't wake the phone this time
        assertEquals(1, fake().getJSONArray("posts").length());
        Thread.sleep(5000);
        assertTrue("Screen was not locked after the job" + logs(), km.isKeyguardLocked() || !pm.isInteractive());
        assertTrue(String.join("\n", Poster.log()).contains("screen locked"));
        shell("svc power stayon true");
    }


    @Test
    public void t25_closesAnAndroidPopupAndCarriesOn() throws Exception {
        video("popup.mp4");
        txt("popup.txt", "Posted after the pop-up was closed");
        settings(true, Prefs.KEEP);
        CrashPopupActivity.closedByButton = false;
        final boolean[] started = new boolean[1];
        instr().runOnMainSync(() -> started[0] = Poster.get().postNext("Post now"));
        assertTrue(started[0]);
        Thread.sleep(2500);                        // Facebook is open; now Android's pop-up covers it
        Context testCtx = instr().getContext();   // the pop-up belongs to the test package, not to FB Auto
        testCtx.startActivity(new Intent(testCtx, CrashPopupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitIdle(180_000);
        Thread.sleep(1500);
        assertTrue("The pop-up wasn't closed" + logs(), String.join("\n", Poster.log()).contains("Closed an Android pop-up"));
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Not posted after the pop-up" + logs(), 1, posts.length());
        assertEquals("Posted after the pop-up was closed", posts.getJSONObject(0).getString("text"));
    }


    @Test
    public void t27_stopAllJobsMidPost() throws Exception {
        video("stopme.mp4");
        settings(false, Prefs.KEEP);
        final boolean[] ok = new boolean[1];
        instr().runOnMainSync(() -> ok[0] = Poster.get().postNext("Post now"));
        assertTrue("Didn't start" + logs(), ok[0]);
        Thread.sleep(2500);                                   // somewhere before Share
        instr().runOnMainSync(() -> Poster.get().stopAll());
        assertFalse("Still busy after Stop all" + logs(), Poster.get().isBusy());
        Thread.sleep(8000);                                   // nothing must carry on by itself
        assertFalse("Started again after Stop all" + logs(), Poster.get().isBusy());
        assertEquals("Posted after Stop all" + logs(), 0, fake().getJSONArray("posts").length());
        List<String> l = Poster.log();
        int at = -1;
        for (int i = 0; i < l.size(); i++) if (l.get(i).contains("All jobs stopped")) at = i;
        assertTrue("Not logged" + logs(), at >= 0);
        for (int i = at; i < l.size(); i++) {
            assertFalse("Locked the screen after Stop all" + logs(), l.get(i).contains("screen locked"));
        }
        // Share wasn't tapped: the video is free to be posted again
        assertNotNull("Item still reserved" + logs(), Folder.pickRandom(ctx(), Prefs.load(ctx())));
    }






    @Test
    public void t31_postsToTheProfileOpenInFacebook() throws Exception {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("profile", "Zodiac Stars");            // Facebook is acting as one of your Pages
        ctx().getContentResolver().update(FAKE, v, null, null);
        video("open1.mp4");
        settings(false, Prefs.KEEP);
        postOne();
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Not posted" + logs(), 1, posts.length());
        assertEquals("Didn't post to the open Page" + logs(), "Zodiac Stars", posts.getJSONObject(0).getString("profile"));
        String log = String.join("\n", Poster.log());
        assertTrue(log.contains("open in Facebook"));
        assertFalse("Tried to switch" + logs(), log.contains("Switching to"));
    }

    @Test
    public void t32_freshStartDiscardsAnOldDraft() throws Exception {
        // An unfinished post is left open in Facebook…
        Intent lite = ctx().getPackageManager().getLaunchIntentForPackage("com.facebook.katana");
        ctx().startActivity(lite.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Thread.sleep(2500);
        ctx().startActivity(new Intent().setClassName("com.facebook.katana", "com.facebook.katana.ComposerActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Thread.sleep(2000);
        shell("input text old_draft");
        Thread.sleep(1000);
        shell("input keyevent KEYCODE_HOME");
        Thread.sleep(1000);
        // …then a photo is posted: the app goes back, answers "Discard post?" with Discard, closes Facebook, posts fresh.
        png("fresh01.png");
        txt("fresh01.txt", "Fresh start");
        settingsFor(Prefs.IMAGE, true, Prefs.KEEP, Prefs.BG_OFF, 1);
        postOne();
        String log = String.join("\n", Poster.log());
        assertTrue("Old draft not discarded" + logs(), log.contains("Discarded an unfinished post"));
        assertTrue("Facebook not closed" + logs(), log.contains("closed Facebook for a fresh start"));
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Wrong number of posts" + logs(), 1, posts.length());
        assertEquals("Fresh start", posts.getJSONObject(0).getString("text"));
    }

    @Test
    public void t33_reelsAndPhotosEachOnTheirOwnSchedule() throws Exception {
        video("both1.mp4");
        png("both2.png");
        java.util.Calendar now = java.util.Calendar.getInstance();
        String t = Prefs.hhmm(now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE));
        Prefs.Config k = new Prefs.Config();
        for (String type : new String[]{Prefs.IMAGE, Prefs.REEL}) {      // both due now, 1 a day each
            k.setType(type);
            k.folder = dir().getAbsolutePath();
            k.enabled = true;
            k.startTime = t;
            k.perDay = 1;
            k.every = 1;
            k.captionFromTxt = false;
            k.afterPost = Prefs.KEEP;
        }
        k.setType(Prefs.TEXT);
        k.enabled = false;
        k.running = true;
        Prefs.save(ctx(), k);
        // the alarm: the first type due is posted, the other is checked again (the 3-minute retry)
        for (int round = 0; round < 3; round++) {
            instr().runOnMainSync(() -> new Scheduler().onReceive(ctx(), new Intent("com.autopost.reels.RETRY")));
            Thread.sleep(1500);
            waitIdle(240_000);
            Thread.sleep(1500);
        }
        JSONArray posts = fake().getJSONArray("posts");
        assertEquals("Expected one reel and one photo" + logs(), 2, posts.length());
        boolean video = false, image = false;
        for (int i = 0; i < 2; i++) {
            String mime = posts.getJSONObject(i).optString("mime");
            video |= mime.startsWith("video/");
            image |= mime.startsWith("image/");
        }
        assertTrue("Reel missing" + logs(), video);
        assertTrue("Photo missing" + logs(), image);
        assertEquals(1, Prefs.scheduledToday(ctx(), Prefs.REEL));
        assertEquals(1, Prefs.scheduledToday(ctx(), Prefs.IMAGE));
        k.running = false;
        Prefs.save(ctx(), k);
    }

    @Test
    public void t34_newScheduleStartsTodaysCountAgain() throws Exception {
        // A scheduled photo was posted under the old plan…
        Prefs.recordSuccess(ctx(), "old.jpg", "", true, Prefs.IMAGE);
        assertEquals(1, Prefs.scheduledToday(ctx(), Prefs.IMAGE));
        // …then you set a new plan for Photos (2 a day, every 2 minutes, from 03:13)
        Prefs.Config k = Prefs.load(ctx());
        k.setType(Prefs.IMAGE);
        k.every = 2;
        k.everyHours = false;
        k.perDay = 2;
        k.startTime = "03:13";
        Prefs.save(ctx(), k);
        assertEquals("Both new times must post" + logs(), 0, Prefs.scheduledToday(ctx(), Prefs.IMAGE));
        assertTrue(String.join("\n", Poster.log()).contains("📅 New schedule for Photos (03:13, 03:15)"));
        // saving the same plan again changes nothing
        Prefs.recordSuccess(ctx(), "new.jpg", "", true, Prefs.IMAGE);
        Prefs.save(ctx(), Prefs.load(ctx()));
        assertEquals(1, Prefs.scheduledToday(ctx(), Prefs.IMAGE));
        // counted separately per type: 2 photos, 0 reels, 0 texts; a reel adds to Reels only
        assertEquals(2, Prefs.postedToday(ctx(), Prefs.IMAGE));
        assertEquals(0, Prefs.postedToday(ctx(), Prefs.REEL));
        Prefs.recordSuccess(ctx(), "clip.mp4", "", false, Prefs.REEL);
        assertEquals(1, Prefs.postedToday(ctx(), Prefs.REEL));
        assertEquals(2, Prefs.total(ctx(), Prefs.IMAGE));
        assertEquals(1, Prefs.total(ctx(), Prefs.REEL));
        assertEquals(0, Prefs.total(ctx(), Prefs.TEXT));
        assertEquals("🎬 1  ·  🖼 2  ·  📝 0", Prefs.perType(ctx(), false));
    }

    @Test
    public void t35_dailyReportAndTimeRule() throws Exception {
        // Turning the daily report on at a time that has already passed today → the first report is tomorrow.
        Reports.Settings k = Reports.Settings.load(ctx());
        k.dailyOn = false;
        k.save(ctx());
        k.dailyOn = true;
        k.dailyTime = "00:00";
        k.save(ctx());
        assertEquals(Reports.today(), Reports.sp(ctx()).getString("lastDaily", ""));
        assertTrue(Reports.nextDailyText(ctx()).startsWith("Next report: "));
        // The full report has every section, and fits Telegram in pieces with the Page line on each.
        video("r1.mp4");
        settings(true, Prefs.MOVE);
        Prefs.recordSuccess(ctx(), "x.jpg", "", true, Prefs.IMAGE);
        Reports.countDay(ctx(), Prefs.IMAGE);
        ReportText.Msg m = Reports.buildDailyReport(ctx());
        String all = ReportText.plainText(m);
        for (String sec : new String[]{"📊 Summary (today)", "💰 Earnings", "✅ Each post today", "❌ Failed today",
                "🗓️ Next 24 hours", "📂 Folders", "🔔 Facebook notices", "📈 Activity", "🛠️ Problems and warnings", "⚙️ Settings"}) {
            assertTrue("Missing " + sec + "\n" + all, all.contains(sec));
        }
        assertTrue(all, all.contains("🎬 Reels") && all.contains("left"));
        m.withPage("Zodiac Stars");
        for (String piece : ReportText.telegramPieces(m, ReportText.TELEGRAM_PIECE)) {
            assertTrue(piece.startsWith("📘 <b>Zodiac Stars</b>"));
            assertTrue(piece.length() < 4096);
        }
        k.dailyOn = false;
        k.save(ctx());
    }
}
