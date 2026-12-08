package com.facebook.katana;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** Shared helpers for the fake Facebook app: records posts and simulates uploads. */
public class FakeFb {

    static final String CHANNEL = "uploads";
    static final int UPLOAD_ID = 777;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("fake", Context.MODE_PRIVATE);
    }

    static synchronized void record(Context c, String text, String target, long mediaBytes, String mime) {
        record(c, text, target, mediaBytes, mime, 0);
    }

    static synchronized void record(Context c, String text, String target, long mediaBytes, String mime, int bg) {
        try {
            JSONArray a = new JSONArray(prefs(c).getString("posts", "[]"));
            JSONObject o = new JSONObject();
            o.put("text", text);
            o.put("target", target);
            o.put("bytes", mediaBytes);
            o.put("mime", mime == null ? "" : mime);
            o.put("bg", bg);
            o.put("profile", profile(c));
            o.put("t", System.currentTimeMillis());
            a.put(o);
            prefs(c).edit().putString("posts", a.toString()).commit();
        } catch (Exception ignored) {
        }
    }

    /**
     * Test switch "deadEndShare": a shared file opens a screen with only a caption box — no Post, Share or Next
     * (as Facebook sometimes does). The app must then fall back to the composer route.
     */
    static boolean deadEnd(android.app.Activity a) {
        if (!prefs(a).getBoolean("deadEndShare", false)) return false;
        LinearLayout col = column(a);
        col.addView(label(a, "New post", 20));
        android.widget.EditText e = new android.widget.EditText(a);
        e.setHint("Add a caption");
        col.addView(e);
        a.setContentView(col);
        return true;
    }

    static String profile(Context c) {
        return prefs(c).getString("profile", "Yara Sim");
    }

        static void setStatus(Context c, String s) {
        prefs(c).edit().putString("upload", s).commit();
    }

    static TextView label(Context c, String s, int sp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        t.setPadding(24, 18, 24, 18);
        return t;
    }

    static Button button(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(24, 48, 24, 24);
        return l;
    }

    // ---------- upload simulation with a progress notification ----------

    private static final Handler H = new Handler(Looper.getMainLooper());

    /** Shows "Uploading…" with a progress bar, then "Your post is now live" (or a failure with Retry). */
    static void simulateUpload(Context ctx, boolean fail) {
        Context c = ctx.getApplicationContext();
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Uploads", NotificationManager.IMPORTANCE_LOW));
        }
        setStatus(c, "uploading");
        for (int i = 0; i <= 5; i++) {
            final int pc = i * 20;
            H.postDelayed(() -> {
                if (pc < 100) {
                    nm.notify(UPLOAD_ID, builder(c).setContentTitle("Uploading…")
                            .setContentText(pc + "%").setOngoing(true).setProgress(100, pc, false).build());
                } else if (fail) {
                    Intent retry = new Intent(c, RetryReceiver.class);
                    PendingIntent pi = PendingIntent.getBroadcast(c, 0, retry,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    nm.notify(UPLOAD_ID, builder(c).setContentTitle("Couldn't upload your post")
                            .setContentText("Tap Retry to try again").setOngoing(false)
                            .addAction(new Notification.Action.Builder(null, "Retry", pi).build()).build());
                    setStatus(c, "failed");
                } else {
                    nm.notify(UPLOAD_ID, builder(c).setContentTitle("Your post is now live")
                            .setContentText("Tap to see it").setOngoing(false).build());
                    setStatus(c, "done");
                }
            }, 1500L * (i + 1));
        }
    }

    @SuppressWarnings("deprecation")
    private static Notification.Builder builder(Context c) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        return b.setSmallIcon(android.R.drawable.stat_sys_upload).setOnlyAlertOnce(true);
    }
}
