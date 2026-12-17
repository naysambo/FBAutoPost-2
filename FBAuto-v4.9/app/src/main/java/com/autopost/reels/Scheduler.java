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

    /** The next posting time of ANY type on the schedule (and its type in {@code typeOut[0]}), or null. */
    public static Calendar nextAny(Context c, Prefs.Config k, String[] typeOut) {
        Calendar best = null;
        for (String t : k.scheduledTypes()) {
            Prefs.Config kt = k.ofType(t);
            Calendar n = next(kt);
            // today's quota of this type is done → its next time is tomorrow's first
            if (n != null && Prefs.scheduledToday(c, t) >= kt.perDay
                    && n.get(Calendar.DAY_OF_YEAR) == Calendar.getInstance().get(Calendar.DAY_OF_YEAR)) {
                List<Integer> sl = Prefs.slots(kt);
                n = Calendar.getInstance();
                n.add(Calendar.DAY_OF_YEAR, 1);
                n.set(Calendar.HOUR_OF_DAY, sl.get(0) / 60);
                n.set(Calendar.MINUTE, sl.get(0) % 60);
                n.set(Calendar.SECOND, 0);
                n.set(Calendar.MILLISECOND, 0);
            }
            if (n != null && (best == null || n.before(best))) {
                best = n;
                if (typeOut != null) typeOut[0] = t;
            }
        }
        return best;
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
        if (!k.running) return;
        Calendar n = nextAny(c, k, null);
        if (n == null) return;
        long at = n.getTimeInMillis();
        try {
            PendingIntent show = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), pi(c, SLOT, 1));
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, SLOT, 1));
        }
    }

    /**
     * A scheduled post couldn't start because the screen didn't unlock: give that posting time one more try in
     * 3 minutes (once per posting time).
     */
    public static void retryAfterWakeFailure(Context c, String type) {
        String slot = Prefs.lastSlotDone(c, type);
        if (slot.isEmpty() || slot.equals(Prefs.wakeRetried(c, type))) return;
        Prefs.setWakeRetried(c, type, slot);
        Prefs.setLastSlotDone(c, type, "");                  // this posting time isn't done yet
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3 * 60_000L, pi(c, RETRY, 3));
        Poster.logLine("🔁 Will try the " + Prefs.typeName(type) + " post of " + slot.substring(11) + " once more in 3 minutes");
    }

    /** "Stop all jobs": clears the next posting alarm and any "try again in 3 minutes" alarm. */
    public static void cancelAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pi(c, SLOT, 1));
        am.cancel(pi(c, RETRY, 3));
    }

    /** A type whose posting time has come and isn't done yet: {type, slot key}. null if none. */
    static String[] due(Context c, Prefs.Config k, boolean log) {
        Calendar soon = Calendar.getInstance();
        soon.add(Calendar.SECOND, 30); // an alarm a moment early still belongs to its posting time
        String repeat = null;
        for (String t : k.scheduledTypes()) {
            Prefs.Config kt = k.ofType(t);
            String slot = Prefs.currentSlotKey(kt, soon);
            if (slot.isEmpty()) continue;
            if (slot.equals(Prefs.lastSlotDone(c, t))) {
                repeat = Prefs.typeName(t) + " at " + slot.substring(11);
                continue;
            }
            if (Prefs.scheduledToday(c, t) >= kt.perDay) {
                if (log) Poster.logLine("Daily limit reached for " + Prefs.typeName(t) + " (" + kt.perDay + " today)");
                Prefs.setLastSlotDone(c, t, slot);
                continue;
            }
            return new String[]{t, slot};
        }
        if (log && repeat != null) Poster.logLine("Already posted for " + repeat + " — skipping the repeat");
        return null;
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        Poster.initLog(c);
        Folder.runPendingCleanup(c);
        Prefs.Config k = Prefs.load(c);
        if (k.running) {
            String[] d = due(c, k, true);
            if (d != null) {
                Poster p = Poster.get();
                AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                if (p == null) {
                    Poster.logLine("⚠️ Missed a " + Prefs.typeName(d[0]) + " post: the app's Accessibility permission is off");
                } else if (p.isBusy()) {
                    // Another post is still running: try again in 3 minutes.
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3 * 60_000L, pi(c, RETRY, 3));
                } else {
                    if (p.postNext("Scheduled", d[0])) Prefs.setLastSlotDone(c, d[0], d[1]); // taken care of
                    // Another type due at the same time: it goes after this one (checked again in 3 minutes).
                    if (due(c, Prefs.load(c), false) != null) {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3 * 60_000L, pi(c, RETRY, 3));
                    }
                }
            }
        }
        if (SLOT.equals(intent.getAction())) reschedule(c);
    }

    /** After a restart, time change or app update. */
    public static class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
        Poster.initLog(c);
        Reports.arm(c);
            Folder.runPendingCleanup(c);
            reschedule(c);
        }
    }
}
