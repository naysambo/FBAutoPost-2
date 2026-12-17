package com.autopost.reels;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;

/** Fast checks of the schedule maths (run on the computer, no phone needed). */
public class LogicTest {

    private static Prefs.Config cfg(int every, boolean hours, int perDay, String start) {
        Prefs.Config k = new Prefs.Config();
        k.every = every;
        k.everyHours = hours;
        k.perDay = perDay;
        k.startTime = start;
        return k;
    }

    @Test
    public void everyTwoHoursFivePerDay() {
        assertEquals(Arrays.asList(480, 600, 720, 840, 960), Prefs.slots(cfg(2, true, 5, "08:00")));
    }

    @Test
    public void everyThirtyMinutes() {
        assertEquals(Arrays.asList(9 * 60, 9 * 60 + 30, 10 * 60), Prefs.slots(cfg(30, false, 3, "9:00")));
    }

    @Test
    public void stopsAtMidnight() {
        // 10 wanted, but only 22:00, 22:30, 23:00, 23:30 fit in the day
        assertEquals(Arrays.asList(1320, 1350, 1380, 1410), Prefs.slots(cfg(30, false, 10, "22:00")));
    }

    @Test
    public void badStartTime() {
        assertEquals(0, Prefs.slots(cfg(1, true, 5, "25:00")).size());
        assertEquals(0, Prefs.slots(cfg(1, true, 5, "abc")).size());
    }

    @Test
    public void timeFormats() {
        assertEquals(510, Prefs.parseTime("8:30"));
        assertEquals(510, Prefs.parseTime("08.30"));
        assertEquals(480, Prefs.parseTime("8"));
        assertEquals("07:05", Prefs.hhmm(425));
        assertEquals(60, cfg(1, true, 1, "0:00").everyMinutes());
        assertEquals(1, cfg(0, false, 1, "0:00").everyMinutes()); // 0 is treated as 1
    }

    @Test
    public void baseName() {
        assertEquals("clip01", Folder.base("clip01.mp4"));
        assertEquals("my.video", Folder.base("my.video.mov"));
    }

    private static Earnings.Earning e(String... texts) {
        return Earnings.findEarning(Arrays.asList(texts));
    }

    @Test
    public void readsEarnings() {
        Earnings.Earning a = e("Professional dashboard", "Approximate earnings", "Last 28 days", "$0.39");
        assertNotNull(a);
        assertEquals("$0.39", a.text);
        assertEquals(0.39, a.value, 1e-9);
        assertEquals("Approximate earnings · Last 28 days", a.label);
        assertEquals(1234.56, e("Earnings", "US$1,234.56").value, 1e-9);
        assertEquals(1234.56, e("Estimated earnings", "1.234,56 €").value, 1e-9);
        assertEquals(25000, e("ប្រាក់ចំណូល", "25,000 ៛").value, 1e-9);
    }

    @Test
    public void ignoresPostsThatMentionMoney() {
        assertNull(e("Followers", "1,200", "Views"));
        assertNull(e("My total earnings this year were amazing, I made so much money from my shop", "$500"));
        assertEquals(false, Earnings.looksLikeDashboard(Arrays.asList("News Feed", "What's on your mind?")));
        assertEquals(true, Earnings.looksLikeDashboard(Arrays.asList("Professional dashboard")));
        assertEquals(true, Earnings.looksLikeDashboard(Arrays.asList("Creator Dashboard")));
        assertEquals(true, Earnings.looksLikeDashboard(Arrays.asList("Page Dashboard")));
    }

    @Test
    public void facebookButtonLabels() {
        assertEquals(true, Words.same("Share now", "Share now"));
        assertEquals(true, Words.same("Share\u00A0now", "Share now"));      // non-breaking space
        assertEquals(true, Words.same("Share\u200B now ", "Share now"));    // invisible character
        assertEquals(true, Words.same("Share now, button", "Share now"));    // spoken label
        assertEquals(true, Words.same("SHARE NOW", "Share now"));
        assertEquals(false, Words.same("Share to groups", "Share"));
        assertEquals(false, Words.same("Share to your story", "Share"));
        assertEquals(false, Words.same("Shared by you", "Share"));
        assertEquals(true, Words.same("Next", "Next"));
    }

    @Test
    public void wayThatWorkedGoesFirst() {
        assertEquals("[1, 0, 2]", Arrays.toString(Prefs.shareOrder(-1)));
        assertEquals("[2, 1, 0]", Arrays.toString(Prefs.shareOrder(2)));
        assertEquals("[0, 1, 2]", Arrays.toString(Prefs.shareOrder(0)));
        assertEquals("[1, 0, 2]", Arrays.toString(Prefs.shareOrder(1)));
    }

    @Test
    public void clearingWayThatWorkedGoesFirst() {
        assertEquals("[1, 0, 2]", Arrays.toString(Prefs.clearOrder(-1))); // tap, switch, Back
        assertEquals("[0, 1, 2]", Arrays.toString(Prefs.clearOrder(0)));  // switch worked last time
        assertEquals("[2, 1, 0]", Arrays.toString(Prefs.clearOrder(2)));
    }

    @Test
    public void captionNumbersRemoved() {
        assertEquals("Oh ya know, just tearing stuff up", Words.cleanCaption("0139.Oh ya know, just tearing stuff up"));
        assertEquals("Sunset at the beach", Words.cleanCaption("0124- Sunset at the beach"));
        assertEquals("Hello", Words.cleanCaption("12 - Hello"));
        assertEquals("Hello", Words.cleanCaption("7.Hello"));
        assertEquals("2024 was great", Words.cleanCaption("2024 was great"));     // no . or -
        assertEquals("1.5 million views", Words.cleanCaption("1.5 million views")); // a decimal number
        assertEquals("12-25 party", Words.cleanCaption("12-25 party"));             // a date
        assertEquals("0139.", Words.cleanCaption("0139."));                         // nothing left → unchanged
        assertEquals("Oh ya know", Words.cleanCaption("Oh ya know"));
    }

    @Test
    public void onePostPerScheduledTime() {
        Prefs.Config k = cfg(1, true, 1, "09:45");
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(2026, java.util.Calendar.DECEMBER, 4, 9, 44, 0);
        assertEquals("", Prefs.currentSlotKey(k, c));                 // before the time
        c.set(java.util.Calendar.MINUTE, 45);
        assertEquals("2026-12-04 09:45", Prefs.currentSlotKey(k, c));
        c.set(java.util.Calendar.MINUTE, 48);                          // the 3-minute retry → same time slot
        assertEquals("2026-12-04 09:45", Prefs.currentSlotKey(k, c));
        k = cfg(2, true, 3, "08:00");
        c.set(java.util.Calendar.HOUR_OF_DAY, 10);
        c.set(java.util.Calendar.MINUTE, 30);
        assertEquals("2026-12-04 10:00", Prefs.currentSlotKey(k, c));
    }

    @Test
    public void eachTypeKeepsItsOwnFolder() {
        Prefs.Config k = new Prefs.Config();
        k.folder = "/reels";
        k.setType(Prefs.IMAGE);
        assertEquals("", k.folder);
        k.folder = "/photos";
        k.setType(Prefs.TEXT);
        k.folder = "/texts";
        k.setType(Prefs.REEL);
        assertEquals("/reels", k.folder);
        k.setType(Prefs.IMAGE);
        assertEquals("/photos", k.folder);
        k.setType(Prefs.TEXT);
        assertEquals("/texts", k.folder);
    }

    @Test
    public void curlyApostropheMatches() {
        assertEquals(true, Words.norm("What\u2019s on your mind?").contains(Words.norm("What's on your mind")));
    }


    @Test
    public void captionTxtPairsWithItsVideo() {
        assertEquals(Folder.pairKey("clip01"), Folder.pairKey("Clip01"));
        assertEquals(Folder.pairKey("clip01"), Folder.pairKey("clip01.mp4"));       // clip01.mp4.txt
        assertEquals(Folder.pairKey("Sunset at Kep"), Folder.pairKey("Sunset  at Kep "));
        assertEquals(Folder.pairKey("0123. Sunset"), Folder.pairKey("0123. sunset"));
        assertEquals(false, Folder.pairKey("clip01").equals(Folder.pairKey("clip02")));
    }

    @Test
    public void liteSpokenLabels() {
        // Facebook Lite gives many buttons only a spoken label: the plain words are read out of it.
        assertEquals("Menu", Words.liteLabel("Menu, tab 6 of 6"));
        assertEquals("Post", Words.liteLabel("Post, button"));
        assertEquals("Post", Words.liteLabel("Post, Button, double tap to activate"));
        assertEquals("Cambodia Food", Words.liteLabel("Cambodia Food, double-tap to open"));
        assertEquals("Home", Words.liteLabel("Home, tab 1 of 6, selected"));
        assertEquals("Share now", Words.liteLabel("Share\u00A0now"));
        assertEquals("Page", Words.liteLabel("Page"));
        assertEquals("Hello, world", Words.liteLabel("Hello, world"));   // a normal comma stays
        assertEquals("", Words.liteLabel(null));
        assertEquals(true, Words.same("Menu, tab 6 of 6", "Menu"));
    }





    // ---------- looking at the screen (Vision) on made-up screens ----------

    private static int[] screen(int w, int h, int colour) {
        int[] p = new int[w * h];
        java.util.Arrays.fill(p, colour);
        return p;
    }

    private static void box(int[] p, int w, int l, int t, int r, int b, int colour) {
        for (int y = t; y <= b; y++) for (int x = l; x <= r; x++) p[y * w + x] = colour;
    }

    @Test
    public void visionFindsWhatsOnYourMind() {
        int w = 480, h = 800;
        int[] p = screen(w, h, 0xFFFFFFFF);
        box(p, w, 0, 0, w - 1, 30, 0xFFF7F7F7);            // status bar
        box(p, w, 10, 66, 40, 100, 0xFFB070C0);            // avatar
        box(p, w, 48, 70, 430, 98, 0xFFF0F2F5);            // the grey box
        box(p, w, 60, 80, 200, 88, 0xFF050505);            // its words
        box(p, w, 0, 120, w - 1, 400, 0xFF8040A0);         // stories
        int[] c = Vision.composerPill(p, w, h);
        org.junit.Assert.assertNotNull(c);
        org.junit.Assert.assertTrue("x " + c[0], c[0] > 150 && c[0] < 330);
        org.junit.Assert.assertTrue("y " + c[1], c[1] >= 75 && c[1] <= 93);
        // dark theme too
        int[] d = screen(w, h, 0xFF242526);
        box(d, w, 48, 70, 430, 98, 0xFF3A3B3C);
        org.junit.Assert.assertNotNull(Vision.composerPill(d, w, h));
        // no box → nothing
        org.junit.Assert.assertNull(Vision.composerPill(screen(w, h, 0xFFFFFFFF), w, h));
    }

    @Test
    public void visionFindsGreenIconAndBluePost() {
        int w = 480, h = 800;
        int[] p = screen(w, h, 0xFFFFFFFF);
        box(p, w, 0, 80, w - 1, 190, 0xFFF0F2F5);          // the text box
        box(p, w, 50, 200, 70, 214, 0xFFE00030);           // a red swatch (not green, not at the edge)
        box(p, w, 8, 222, 20, 234, 0xFF45BD62);            // Photos/videos icon
        box(p, w, 8, 242, 20, 254, 0xFFE91E63);            // Music icon
        box(p, w, 8, 383, 470, 408, 0xFF1877F2);           // Post bar
        box(p, w, 220, 392, 260, 400, 0xFFFFFFFF);         // "Post"
        int[] g = Vision.greenIcon(p, w, h, 190, 430);
        org.junit.Assert.assertNotNull(g);
        org.junit.Assert.assertTrue("green y " + g[1], g[1] >= 222 && g[1] <= 234);
        int[] b = Vision.blueBar(p, w, h, 190);
        org.junit.Assert.assertNotNull(b);
        org.junit.Assert.assertTrue("blue y " + b[1], b[1] >= 383 && b[1] <= 408);
        org.junit.Assert.assertNull(Vision.blueBar(p, w, h, 420));   // nothing below it
    }

    @Test
    public void visionPicksOurTileNotTheCamera() {
        int w = 480, h = 800;
        int[] p = screen(w, h, 0xFFFFFFFF);
        box(p, w, 0, 0, w - 1, 60, 0xFF1877F2);            // header
        int s = 150, gap = 15;
        int[][] colours = {{0xFF303030}, {0xFF20A040, 0xFFF0E020}, {0xFF2050C0, 0xFFC02020}, {0xFF808080, 0xFF101010}};
        int k = 0;
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 3; col++) {
                int l = col * (s + gap), t = 100 + row * (s + gap);
                int[] cs = colours[Math.min(k, 3)];
                box(p, w, l, t, l + s - 1, t + s - 1, cs[0]);
                if (cs.length > 1) box(p, w, l, t + s / 2, l + s - 1, t + s - 1, cs[1]);   // two-colour picture
                k++;
            }
        }
        java.util.List<int[]> tiles = Vision.gridTiles(p, w, h, 12);
        assertEquals(6, tiles.size());
        // without knowing our picture: the first busy tile (the plain Camera tile is skipped)
        assertEquals(1, Vision.pickTile(p, w, tiles, null));
        // knowing it: the tile that looks like it (the blue/red one)
        int[] mine = Vision.signature(p, w, tiles.get(2));
        assertEquals(2, Vision.pickTile(p, w, tiles, mine));
    }

    @Test
    public void visionFindsTheDashboardTab() {
        int w = 480, h = 800;
        int[] p = screen(w, h, 0xFFFFFFFF);
        box(p, w, 10, 22, 80, 36, 0xFF1877F2);             // "facebook" logo
        box(p, w, 400, 22, 420, 36, 0xFF202020);           // + / search / ☰
        int[] tabsX = {40, 130, 230, 330, 425};
        for (int x : tabsX) box(p, w, x, 44, x + 16, 58, 0xFF65676B);   // tab icons
        box(p, w, 0, 66, w - 1, 66, 0xFFDDDDDD);           // thin line under the tabs
        box(p, w, 48, 72, 430, 98, 0xFFF0F2F5);            // "What's on your mind?"
        int[] t = Vision.rightmostTab(p, w, h);
        org.junit.Assert.assertNotNull(t);
        org.junit.Assert.assertTrue("x " + t[0], t[0] >= 425 && t[0] <= 441);
        org.junit.Assert.assertTrue("y " + t[1], t[1] >= 44 && t[1] <= 58);
    }

    @Test
    public void eachTypeKeepsItsOwnSettings() {
        Prefs.Config k = new Prefs.Config();
        k.setType(Prefs.REEL);
        k.folder = "/reels"; k.perDay = 3; k.every = 2; k.everyHours = true; k.startTime = "09:00";
        k.captionFromTxt = true; k.afterPost = Prefs.MOVE;
        k.setType(Prefs.IMAGE);
        assertEquals("", k.folder);                       // a fresh type, not the reels' settings
        k.folder = "/photos"; k.perDay = 2; k.every = 30; k.everyHours = false; k.startTime = "18:00";
        k.captionFromTxt = false; k.afterPost = Prefs.DELETE;
        k.setType(Prefs.TEXT);
        k.enabled = false;                                // text is switched off (and has no folder)
        k.setType(Prefs.REEL);
        assertEquals("/reels", k.folder);
        assertEquals(3, k.perDay);
        assertEquals("09:00", k.startTime);
        assertEquals(Prefs.MOVE, k.afterPost);
        Prefs.Config photos = k.ofType(Prefs.IMAGE);
        assertEquals("/photos", photos.folder);
        assertEquals(Prefs.DELETE, photos.afterPost);
        assertEquals(false, photos.captionFromTxt);
        assertEquals(java.util.Arrays.asList(1080, 1110), Prefs.slots(photos));   // 18:00, 18:30
        assertEquals(Prefs.REEL, k.type);                 // ofType doesn't change the shown type
        assertEquals(java.util.Arrays.asList(Prefs.REEL, Prefs.IMAGE), k.scheduledTypes());
        k.enabled = false;                                // switch reels off
        assertEquals(java.util.Arrays.asList(Prefs.IMAGE), k.scheduledTypes());
    }

    @Test
    public void routesForFullFacebook() {
        // videos: share ways (reel target, official Reels, plain video), then the composer route
        assertEquals("[1, 0, 2, 5]", Arrays.toString(Prefs.routeOrder(Prefs.REEL, -1, true)));
        // the share way that worked last time goes first
        assertEquals("[2, 1, 0, 5]", Arrays.toString(Prefs.routeOrder(Prefs.REEL, 2, true)));
        // images: photo share, then the composer route
        assertEquals("[3, 5]", Arrays.toString(Prefs.routeOrder(Prefs.IMAGE, 1, true)));
        // text: Facebook home → What's on your mind?
        assertEquals("[4]", Arrays.toString(Prefs.routeOrder(Prefs.TEXT, 1, true)));
        // Android 9 and older: no gallery copy, so no composer route
        assertEquals("[1, 0, 2]", Arrays.toString(Prefs.routeOrder(Prefs.REEL, -1, false)));
        assertEquals("[3]", Arrays.toString(Prefs.routeOrder(Prefs.IMAGE, -1, false)));
    }

    @Test
    public void recentAppsCardIsOnlyFullFacebook() {
        org.junit.Assert.assertTrue(Words.isFacebookCard("Facebook"));
        org.junit.Assert.assertTrue(Words.isFacebookCard("Facebook, double tap to open"));
        org.junit.Assert.assertFalse(Words.isFacebookCard("Facebook Lite"));
        org.junit.Assert.assertFalse(Words.isFacebookCard("Messenger"));
        org.junit.Assert.assertFalse(Words.isFacebookCard("Facebook Messenger"));
        org.junit.Assert.assertFalse("never this app's own card", Words.isFacebookCard("FB Auto"));
        org.junit.Assert.assertFalse("never this app's own card", Words.isFacebookCard("Facebook Auto Post"));
        org.junit.Assert.assertFalse(Words.isFacebookCard("Chrome"));
    }

    /** A made-up Facebook top: white, a word "facebook" and a ☰ icon at the top right. */
    @Test
    public void visionFindsTheMenuIcon() {
        int w = 480, h = 800;
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, 0xFFFFFFFF);
        for (int y = 20; y < 32; y++) for (int x = 20; x < 120; x++) if ((x / 6) % 2 == 0) px[y * w + x] = 0xFF1877F2;
        // ☰ at x 440..455, bars at y 20-21, 26-27, 32-33
        for (int y : new int[]{20, 21, 26, 27, 32, 33}) for (int x = 440; x <= 455; x++) px[y * w + x] = 0xFF050505;
        // an "E"-like letter (bars of different lengths) must not count
        for (int y : new int[]{40, 46, 52}) for (int x = 200; x <= (y == 46 ? 208 : 214); x++) px[y * w + x] = 0xFF050505;
        int[] m = Vision.hamburger(px, w, h);
        org.junit.Assert.assertNotNull("menu icon not found", m);
        assertEquals(447, m[0]);
        assertEquals(26, m[1]);
        // a plain screen has none
        java.util.Arrays.fill(px, 0xFFFFFFFF);
        org.junit.Assert.assertNull(Vision.hamburger(px, w, h));
    }

    private static String[] it(String label, int l, int t, int r, int b) {
        return new String[]{label, "" + l, "" + t, "" + r, "" + b};
    }

    /** Facebook's ☰ Menu on the user's tablet: the name card "Yara Sim" with the ⌄ switcher and a "9+" badge. */
    @Test
    public void pageNameFromTheMenuCard() {
        java.util.List<String[]> menu = new java.util.ArrayList<>();
        menu.add(it("Yara Sim", 70, 55, 300, 90));
        menu.add(it("See all profiles", 660, 50, 710, 95));
        menu.add(it("9+", 680, 50, 705, 70));
        menu.add(it("Your shortcuts", 12, 115, 200, 135));
        menu.add(it("Camping…", 10, 210, 75, 230));
        menu.add(it("Friends (1 online)", 20, 290, 350, 320));
        menu.add(it("Creator Dashboard", 375, 290, 700, 320));
        assertEquals("Yara Sim", PageName.find(menu, 1280));
        // no switcher label: the topmost name above "Your shortcuts"; "Menu" header and badges are skipped
        java.util.List<String[]> phone = new java.util.ArrayList<>();
        phone.add(it("Menu", 20, 40, 120, 70));
        phone.add(it("Search", 600, 40, 650, 70));
        phone.add(it("Guera Reels, View your profile", 20, 110, 500, 160));
        phone.add(it("Your shortcuts", 12, 200, 200, 220));
        assertEquals("Guera Reels", PageName.find(phone, 1280));
        // nothing name-like
        java.util.List<String[]> none = new java.util.ArrayList<>();
        none.add(it("Menu", 20, 40, 120, 70));
        none.add(it("12", 20, 80, 60, 100));
        org.junit.Assert.assertNull(PageName.find(none, 1280));
    }

    /** The user's real ☰ Menu (log, Dec 8): acting as the Page "MUO Feed"; "Yara Sim" is the account to switch into. */
    @Test
    public void pageNameIsTheActivePageNotTheAccount() {
        java.util.List<String[]> menu = new java.util.ArrayList<>();
        menu.add(it("MUO Feed, see your profile", 20, 60, 600, 110));
        menu.add(it("your profile picture", 20, 60, 70, 110));
        menu.add(it("MUO Feed", 80, 70, 300, 100));
        menu.add(it("Yara Sim, switch into your profile", 10, 40, 60, 70));
        menu.add(it("Open profile switcher, 9+ notifications", 650, 60, 710, 110));
        menu.add(it("9+", 680, 55, 705, 75));
        menu.add(it("Your shortcuts", 12, 130, 200, 150));
        menu.add(it("Zodiac Stars", 300, 170, 360, 230));
        assertEquals("MUO Feed", PageName.activeFromMenu(menu));
        assertEquals("MUO Feed", PageName.find(menu, 1280));
        org.junit.Assert.assertNull("a profile to switch INTO is never the active one",
                PageName.clean("Yara Sim, switch into your profile"));
    }

    /** The ⌄ profile switcher: the active profile has a ✓ (or is listed first). */
    @Test
    public void activeProfileInTheSwitcher() {
        java.util.List<String[]> sheet = new java.util.ArrayList<>();
        sheet.add(it("Zodiac Stars", 20, 100, 400, 150));
        sheet.add(it("✓", 20, 155, 60, 175));
        sheet.add(it("Yara Sim", 20, 200, 400, 250));
        sheet.add(it("4 notifications", 20, 255, 300, 275));
        sheet.add(it("Digital Random Page", 20, 300, 400, 350));
        sheet.add(it("Page", 20, 355, 80, 375));
        sheet.add(it("View all (40)", 20, 400, 300, 440));
        sheet.add(it("Create new profile or Page", 20, 460, 500, 500));
        org.junit.Assert.assertTrue(PageName.switcherOpen(sheet));
        assertEquals("Zodiac Stars", PageName.active(sheet, 1280));
        // Android marks the active row as selected
        java.util.List<String[]> sel = new java.util.ArrayList<>();
        sel.add(new String[]{"Yara Sim", "20", "100", "400", "150", "0"});
        sel.add(new String[]{"MUO Feed", "20", "200", "400", "250", "1"});
        sel.add(new String[]{"Other accounts", "20", "300", "400", "350", "0"});
        assertEquals("MUO Feed", PageName.active(sel, 1280));
    }

    // ---------------- reports ----------------

    private static ReportText.Msg sample() {
        ReportText.Msg m = new ReportText.Msg("posted", "✅ Posted 🖼 photo.jpg").intro("Posted to MUO Feed <test>");
        m.section("📝 Post").row("Caption", "Sunset & sea").row("File", "photo.jpg");
        m.section("💰 Earnings").row("Latest", "$1.20").line("Read 5 minutes ago");
        m.footer("FB Auto v4.9");
        return m.withPage("MUO Feed");
    }

    @Test
    public void reportMessageLooksRight() {
        ReportText.Msg m = sample();
        assertEquals("MUO Feed | ✅ Posted 🖼 photo.jpg", m.subject);
        m.withPage("MUO Feed");                                   // not twice
        assertEquals("MUO Feed | ✅ Posted 🖼 photo.jpg", m.subject);
        java.util.List<String> p = ReportText.telegramPieces(m, ReportText.TELEGRAM_PIECE);
        assertEquals(1, p.size());
        org.junit.Assert.assertTrue(p.get(0).startsWith("📘 <b>MUO Feed</b>\n<b>✅ Posted"));
        org.junit.Assert.assertTrue("HTML must be escaped", p.get(0).contains("Posted to MUO Feed &lt;test&gt;"));
        org.junit.Assert.assertTrue(p.get(0).contains("Caption: <b>Sunset &amp; sea</b>"));
        String h = ReportText.html(m);
        org.junit.Assert.assertTrue(h.contains("#1877F2") && h.contains("MUO Feed") && h.contains("Sunset &amp; sea"));
        org.junit.Assert.assertTrue(ReportText.plainText(m).contains("Caption: Sunset & sea"));
    }

    @Test
    public void longTelegramMessagesAreSplitWithThePageOnEachPiece() {
        ReportText.Msg m = new ReportText.Msg("daily", "📊 Daily report");
        ReportText.Section s = m.section("✅ Each post");
        for (int i = 0; i < 400; i++) s.line("08:" + (i % 60) + "  🖼 a-long-file-name-number-" + i + ".jpg · moved to Posted");
        m.withPage("MUO Feed");
        java.util.List<String> p = ReportText.telegramPieces(m, ReportText.TELEGRAM_PIECE);
        org.junit.Assert.assertTrue(p.size() >= 4);
        for (int i = 0; i < p.size(); i++) {
            org.junit.Assert.assertTrue("piece too long: " + p.get(i).length(), p.get(i).length() < 4000);
            org.junit.Assert.assertTrue(p.get(i).startsWith("📘 <b>MUO Feed</b> (" + (i + 1) + "/" + p.size() + ")"));
        }
        // nothing lost
        String all = String.join("\n", p);
        org.junit.Assert.assertTrue(all.contains("number-0.jpg") && all.contains("number-399.jpg"));
    }

    @Test
    public void reportSettingsChecks() {
        org.junit.Assert.assertTrue(ReportText.tokenOk("123456789:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"));
        org.junit.Assert.assertFalse(ReportText.tokenOk("123456789"));
        org.junit.Assert.assertFalse(ReportText.tokenOk("AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"));
        org.junit.Assert.assertTrue(ReportText.scriptUrlOk("https://script.google.com/macros/s/AKfycbx1234567890abcdefghijKLMN/exec"));
        org.junit.Assert.assertFalse(ReportText.scriptUrlOk("https://script.google.com/macros/s/AKfycbx1234567890abcdefghijKLMN/dev"));
        org.junit.Assert.assertFalse(ReportText.scriptUrlOk("https://example.com/exec"));
        org.junit.Assert.assertTrue(ReportText.emailOk("me@gmail.com"));
        org.junit.Assert.assertFalse(ReportText.emailOk("me@gmail"));
        org.junit.Assert.assertTrue(ReportText.chatOk("-1001234567890"));
        org.junit.Assert.assertTrue(ReportText.chatOk("@mychannel"));
        org.junit.Assert.assertFalse(ReportText.chatOk("hello"));
        // retries: 1, 2, 4 … minutes, never more than 60
        assertEquals(60_000L, ReportText.retryDelayMs(1));
        assertEquals(120_000L, ReportText.retryDelayMs(2));
        assertEquals(240_000L, ReportText.retryDelayMs(3));
        assertEquals(3_600_000L, ReportText.retryDelayMs(30));
        // the email script only sends to the address and checks the secret
        String sec = ReportText.newSecret();
        assertEquals(18, sec.length());
        String js = ReportText.appsScript("me@gmail.com", sec);
        org.junit.Assert.assertTrue(js.contains("const TO = 'me@gmail.com';") && js.contains("const SECRET = '" + sec + "';"));
        org.junit.Assert.assertTrue(js.contains("function authorize()") && js.contains("d.secret !== SECRET"));
        // plain-language errors
        org.junit.Assert.assertTrue(ReportText.telegramError(401, "Unauthorized").startsWith("Wrong bot token"));
        org.junit.Assert.assertTrue(ReportText.telegramError(400, "Bad Request: chat not found").startsWith("Chat not found"));
        org.junit.Assert.assertTrue(ReportText.emailError(200, "{\"ok\":false,\"error\":\"wrong secret\"}").startsWith("Wrong secret"));
    }

    @Test
    public void facebookNoticesAreSorted() {
        assertEquals(Notices.COPYRIGHT, Notices.classify("Your reel has matched content owned by someone else (copyright)", ""));
        assertEquals(Notices.VIOLATION, Notices.classify("Your post goes against our Community Standards", ""));
        assertEquals(Notices.RESTRICTION, Notices.classify("MUO Feed: Your Page is restricted from monetizing", ""));
        assertEquals(Notices.SECURITY, Notices.classify("We noticed a new login from a new device", ""));
        assertEquals(Notices.RECOMMEND, Notices.classify("Your content won't be recommended to people who don't follow you", ""));
        assertEquals(Notices.MONEY, Notices.classify("Your payout of $102.34 has been sent", ""));
        assertEquals(Notices.APPEAL, Notices.classify("We reviewed your appeal", ""));
        assertEquals(Notices.VIOLATION, Notices.classify("ការបង្ហោះរបស់អ្នកបំពានលើស្តង់ដារសហគមន៍", ""));
        assertEquals(Notices.MONEY, Notices.classify("ប្រាក់ចំណូលរបស់អ្នកបានកើនឡើង", ""));
        // everyday notifications aren't reported
        org.junit.Assert.assertNull(Notices.classify("Dara and 12 others liked your post", ""));
        org.junit.Assert.assertNull(Notices.classify("Sok commented on your reel", ""));
        org.junit.Assert.assertNull(Notices.classify("Today is Vanna's birthday", ""));
        org.junit.Assert.assertNull(Notices.classify("Zodiac Stars: 5 new followers", ""));
        // your own words always keep a notice
        assertEquals(Notices.OTHER, Notices.classify("Sok commented: price please", "price, order"));
        // time removed, title kept, same notice spotted again even when numbers change
        assertEquals("MUO Feed: Your reel got 1,204 views", Notices.clean("MUO Feed", "Your reel got 1,204 views · 2h"));
        assertEquals(Notices.key("money", "Your payout of $102.34 has been sent"),
                Notices.key("money", "Your payout of $99.10 has been sent"));
        org.junit.Assert.assertTrue(Notices.important(Notices.SECURITY));
        org.junit.Assert.assertFalse(Notices.important(Notices.MONEY));
    }
}
