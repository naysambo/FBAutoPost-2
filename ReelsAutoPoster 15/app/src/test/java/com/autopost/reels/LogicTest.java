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
    public void profileNamesVsMenuItems() {
        assertEquals(true, Words.looksLikeName("Yara Sim"));
        assertEquals(true, Words.looksLikeName("Digital Random Page"));
        assertEquals(true, Words.looksLikeName("Cambodia Food"));
        assertEquals(false, Words.looksLikeName("Create new profile or Page"));
        assertEquals(false, Words.looksLikeName("Friends (4 online)"));
        assertEquals(false, Words.looksLikeName("Settings and privacy"));
        assertEquals(false, Words.looksLikeName("9+"));
        assertEquals(false, Words.looksLikeName("Creator Dashboard"));
        assertEquals(false, Words.looksLikeName("See more"));
        // From a real switcher with 53 Pages
        for (String n : new String[]{"Page", "View all (53)", "Other accounts", "Your Pages"}) {
            assertEquals(n, false, Words.looksLikeName(n));
            assertEquals(n, false, Words.looksLikePageName(n));
        }
        for (String n : new String[]{"Zodiac Stars", "Better Life Tips", "Motivation Idea", "Corban Corner", "MUO Feed",
                "Kind Heart", "Dana Blog", "Funny Reels", "Daily Help Tips", "Cambodia Food"}) {
            assertEquals(n, true, Words.looksLikePageName(n));
        }
        assertEquals(true, Words.isExpander("View all (53)"));
        assertEquals(true, Words.isExpander("See more Pages"));
        assertEquals(false, Words.isExpander("Zodiac Stars"));
        // ☰ Menu → Pages screen
        for (String n : new String[]{"Pages", "Your Pages", "Page · Food & drink", "1.2K followers", "2h", "Discover",
                "Liked Pages", "Invites", "Create new Page", "12 new notifications"}) {
            assertEquals(n, false, Words.looksLikeListedPage(n));
        }
        for (String n : new String[]{"Zodiac Stars", "G-U-N Shop", "Breast Feeding Tips", "Gold Mining", "The Courage"}) {
            assertEquals(n, true, Words.looksLikeListedPage(n));
        }
        for (String n : new String[]{"6 new", "53 new", "1 new", "10 new", "99+ new", "New", "3 new notifications",
                "12 messages", "(5 new)"}) {
            assertEquals(n, false, Words.looksLikePageName(n));
            assertEquals(n, false, Words.looksLikeListedPage(n));
            assertEquals(n, false, Words.looksLikeName(n));
        }
        for (String n : new String[]{"New York Food", "News Today", "Zodiac Traits", "Outdoor Tips", "Camping Exp"}) {
            assertEquals(n, true, Words.looksLikePageName(n));
        }
        for (String n : new String[]{"Follow", "26,387,227 people follow this", "325,168 people follow this", "Like"}) {
            assertEquals(n, false, Words.looksLikeListedPage(n));
        }
        assertEquals(true, Words.isListStop("Recently visited Pages"));
        assertEquals(true, Words.isListStop("Discover"));
        assertEquals(true, Words.isListStop("Suggested for you"));
        assertEquals(false, Words.isListStop("Zodiac Signs"));
    }

    @Test
    public void captionTxtPairsWithItsVideo() {
        assertEquals(Folder.pairKey("clip01"), Folder.pairKey("Clip01"));
        assertEquals(Folder.pairKey("clip01"), Folder.pairKey("clip01.mp4"));       // clip01.mp4.txt
        assertEquals(Folder.pairKey("Sunset at Kep"), Folder.pairKey("Sunset  at Kep "));
        assertEquals(Folder.pairKey("0123. Sunset"), Folder.pairKey("0123. sunset"));
        assertEquals(false, Folder.pairKey("clip01").equals(Folder.pairKey("clip02")));
    }
}
