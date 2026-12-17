package com.autopost.reels;

import android.app.Notification;
import android.app.PendingIntent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Watches the Facebook app's notifications to follow uploads:
 * the progress bar ("Uploading… 45%"), when it finishes, and when it fails.
 * The progress bar is read from the notification's progress values, so it works in any language.
 */
public class Uploads extends NotificationListenerService {

    public enum Result { NONE, SUCCESS, FAILED }

    // ---- live state, read by PostService and the dashboard ----
    private static volatile boolean connected = false;
    private static volatile boolean uploading = false;
    private static volatile int percent = -1;          // -1 = unknown
    private static volatile String title = "", text = "";
    private static volatile long lastUploadSeenAt = 0;  // last time an upload notification was posted/updated
    private static volatile Result result = Result.NONE;
    private static volatile long resultAt = 0;
    private static volatile String resultText = "";
    private static volatile Notification lastFailure;

    private static final Map<String, Long> activeKeys = new HashMap<>();
    private static Uploads instance;

    private static final String[] FAIL_WORDS = {
            "couldn't", "could not", "can't", "cannot", "failed", "fail", "error", "try again", "retry",
            "unable", "not posted", "បរាជ័យ", "មិនអាច", "ព្យាយាមម្តងទៀត"};
    private static final String[] UPLOAD_WORDS = {
            "uploading", "posting", "processing", "sending", "sharing", "កំពុងផ្ទុក", "កំពុងបង្ហោះ", "កំពុងដំណើរការ"};
    private static final String[] RETRY_WORDS = {"retry", "try again", "ព្យាយាម"};

    public static boolean isConnected() {
        return connected;
    }

    public static boolean isUploading() {
        return uploading;
    }

    public static int percent() {
        return percent;
    }

    public static String title() {
        return title;
    }

    public static String text() {
        return text;
    }

    public static long lastUploadSeenAt() {
        return lastUploadSeenAt;
    }

    public static Result result() {
        return result;
    }

    public static long resultAt() {
        return resultAt;
    }

    public static String resultText() {
        return resultText;
    }

    @Override
    public void onListenerConnected() {
        Poster.initLog(this);
        connected = true;
        instance = this;
        Poster.logLine("Notification watcher connected (upload tracking on)");
        Reports.onWatcherConnected(this);
    }

    /** Facebook's notifications on the phone right now, as {title, text} (for reports: Facebook notices). */
    public static java.util.List<String[]> facebookNotifications() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        Uploads u = instance;
        if (u == null || !connected) return out;
        try {
            StatusBarNotification[] all = u.getActiveNotifications();
            if (all == null) return out;
            for (StatusBarNotification sbn : all) {
                if (!Poster.FB.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                Bundle ex = n.extras;
                CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
                CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
                CharSequence tx = big != null ? big : ex.getCharSequence(Notification.EXTRA_TEXT);
                out.add(new String[]{t == null ? "" : t.toString(), tx == null ? "" : tx.toString()});
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        instance = null;
    }

    private static String lower(CharSequence cs) {
        return cs == null ? "" : cs.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String s, String[] words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!Poster.FB.equals(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence tx = big != null ? big : ex.getCharSequence(Notification.EXTRA_TEXT);
        int max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        int prog = ex.getInt(Notification.EXTRA_PROGRESS, 0);
        boolean indeterminate = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
        String all = lower(t) + " " + lower(tx);
        String key = sbn.getKey();

        boolean hasProgress = max > 0 || indeterminate;
        boolean looksUploading = hasProgress || (ongoing && containsAny(all, UPLOAD_WORDS));
        boolean failed = containsAny(all, FAIL_WORDS) || hasRetryAction(n);

        synchronized (activeKeys) {
            if (looksUploading && !failed) {
                activeKeys.put(key, System.currentTimeMillis());
                uploading = true;
                percent = max > 0 ? Math.min(100, prog * 100 / max) : -1;
                title = t == null ? "Uploading" : t.toString();
                text = tx == null ? "" : tx.toString();
                lastUploadSeenAt = System.currentTimeMillis();
                return;
            }
            boolean wasUpload = activeKeys.remove(key) != null;
            boolean uploadFailure = failed && (wasUpload || containsAny(all, new String[]{"upload", "post", "video", "reel", "បង្ហោះ"}));
            if (!uploadFailure && !wasUpload && !ongoing && (n.flags & Notification.FLAG_GROUP_SUMMARY) == 0) {
                // Not about an upload: one of Facebook's own notices (reports sort and forward the important ones).
                Reports.onFacebookNotice(this, t == null ? "" : t.toString(), tx == null ? "" : tx.toString());
            }
            if (uploadFailure) {
                lastFailure = n;
                setResult(Result.FAILED, all);
                uploading = !activeKeys.isEmpty();
            } else if (wasUpload) {
                // Same notification changed from a progress bar to a final message: finished.
                percent = 100;
                setResult(Result.SUCCESS, all);
                uploading = !activeKeys.isEmpty();
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (!Poster.FB.equals(sbn.getPackageName())) return;
        synchronized (activeKeys) {
            if (activeKeys.remove(sbn.getKey()) != null) {
                // The progress notification went away: normally means the upload completed.
                // A failure notification that follows within seconds overrides this.
                uploading = !activeKeys.isEmpty();
                percent = 100;
                setResult(Result.SUCCESS, "upload notification closed");
            }
        }
    }

    private static void setResult(Result r, String what) {
        result = r;
        resultAt = System.currentTimeMillis();
        resultText = what.trim();
        Poster.logLine(r == Result.SUCCESS ? "📶 Facebook says the upload finished"
                : "⚠️ Facebook says the upload failed: " + shorten(what));
    }

    private static String shorten(String s) {
        s = s.trim();
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    private static boolean hasRetryAction(Notification n) {
        return retryAction(n) != null;
    }

    private static PendingIntent retryAction(Notification n) {
        if (n == null || n.actions == null) return null;
        for (Notification.Action a : n.actions) {
            if (containsAny(lower(a.title), RETRY_WORDS)) return a.actionIntent;
        }
        return null;
    }

    /** Presses Facebook's own "Retry" button on the last failed-upload notification. */
    public static boolean retryLastFailure() {
        PendingIntent pi = retryAction(lastFailure);
        if (pi == null) return false;
        try {
            pi.send();
            result = Result.NONE;
            Poster.logLine("🔁 Pressed Facebook's Retry on the failed upload");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Clears an old result so the next post starts fresh. */
    public static void resetResult() {
        result = Result.NONE;
        resultAt = 0;
    }
}
