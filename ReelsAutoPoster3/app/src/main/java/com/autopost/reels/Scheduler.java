package com.autopost.reels;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Calendar;
import java.util.List;

/** Wakes the app at each posting time of the day (exact alarms), and re-arms after a restart. */
public class Scheduler extends BroadcastReceiver {

    private static final String SLOT = "com.autopost.reels.SLOT";
    private static final String RETRY = "com.autopost.reels.RETRY";

    /** The next posting time after now (today or tomorrow), or null if none. */
    public static Calendar next(Prefs.Config k) {
        List<Integer> slots = Prefs.slots(k);
        if (slots.isEmpty()) return null;
        Calendar now = Calendar.getInstance();
        for (int day = 0; day < 2; day++) {
            for (int m : slots) {
                Calendar c = Calendar.getInstance();
                c.add(Calendar.DAY_OF_YEAR, day);
                c.set(Calendar.HOUR_OF_DAY, m / 60);
                c.set(Calendar.MINUTE, m % 60);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                if (c.after(now)) return c;
            }
        }
        return null;
    }

    private static PendingIntent pi(Context c, String action, int code) {
        return PendingIntent.getBroadcast(c, code, new Intent(c, Scheduler.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sets the alarm for the next posting time (or clears it when stopped). */
    public static void reschedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pi(c, SLOT, 1));
        Prefs.Config k = Prefs.load(c);
        if (!k.running || k.folder.isEmpty()) return;
        Calendar n = next(k);
        if (n == null) return;
        long at = n.getTimeInMillis();
        try {
            PendingIntent show = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), pi(c, SLOT, 1));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, SLOT, 1));
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        Folder.runPendingCleanup(c);
        Prefs.Config k = Prefs.load(c);
        Calendar soon = Calendar.getInstance();
        soon.add(Calendar.SECOND, 30); // an alarm a moment early still belongs to its posting time
        String slot = Prefs.currentSlotKey(k, soon);
        if (k.running) {
            if (slot.isEmpty()) {
                // Not a posting time (e.g. an old retry from yesterday): nothing to do.
            } else if (slot.equals(Prefs.lastSlotDone(c))) {
                Poster.logLine("Already posted for " + slot.substring(11) + " — skipping the repeat");
            } else if (Prefs.scheduledToday(c) >= k.perDay) {
                Poster.logLine("Daily limit reached (" + k.perDay + " reels today)");
            } else {
                Poster p = Poster.get();
                if (p == null) {
                    Poster.logLine("⚠️ Missed a reel: the app's Accessibility permission is off");
                } else if (p.isBusy()) {
                    // Previous reel still uploading: try again in 3 minutes.
                    AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3 * 60_000L, pi(c, RETRY, 3));
                } else if (p.postNext("Scheduled")) {
                    Prefs.setLastSlotDone(c, slot); // this posting time is taken care of
                }
            }
        }
        if (SLOT.equals(intent.getAction())) reschedule(c);
    }

    /** After a restart, time change or app update. */
    public static class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            Folder.runPendingCleanup(c);
            reschedule(c);
        }
    }
}
