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

    private static void settings(boolean captionFromTxt, String afterPost) {
        Prefs.Config k = new Prefs.Config();
        k.folder = dir().getAbsolutePath();
        k.captionFromTxt = captionFromTxt;
        k.afterPost = afterPost;
        k.running = false;
        Prefs.save(ctx(), k);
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
            return o;
        }
    }

    // ---------- tests ----------

    @Test
    public void t1_screenOpens() {
        Activity a = instr().startActivitySync(new Intent(ctx(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        instr().waitForIdleSync();
        assertNotNull(a);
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
        assertEquals("reel", r.getString("target"));
        assertEquals("Hello from the txt file 🎬 #reels", r.getString("text"));
        assertEquals(150_000, r.getLong("bytes"));
        assertTrue(r.getString("mime").startsWith("video/"));
        assertEquals("done", f.getString("upload"));
        assertTrue("The grey overlay was not cleared" + logs(), f.getInt("overlayTaps") >= 1);
        assertTrue("The pop-up's close (X) was not used" + logs(), String.join("\n", Poster.log()).contains("Closed Facebook's pop-up"));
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
    public void t2b_remembersTheWayThatWorked() throws Exception {
        video("w1.mp4");
        settings(false, Prefs.KEEP);
        postOne();
        int good = Prefs.goodShareWay(ctx());
        assertTrue("The way that worked was not remembered" + logs(), good >= 0);
        video("w2.mp4");
        postOne();
        assertTrue("Second reel didn't start with the way that worked" + logs(),
                String.join("\n", Poster.log()).contains("worked last time"));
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
        assertTrue(String.join("\n", Poster.log()).contains("phone locked again"));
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
}
