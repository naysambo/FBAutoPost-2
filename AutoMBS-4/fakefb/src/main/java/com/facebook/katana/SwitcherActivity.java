package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Fake "Your Account" panel, like the real one: every Page as a row — name, "Facebook Page" under it and a
 * notification count — the active one highlighted; an Instagram account (skipped). 40 Pages: must be scrolled.
 */
public class SwitcherActivity extends Activity {
    static final String[] FIRST = {"Digital Random Page", "Zodiac Stars", "Better Life Tips", "Motivation Idea"};

    static List<String> allPages() {
        List<String> out = new ArrayList<>();
        for (String n : FIRST) out.add(n);
        for (int i = 1; i <= 35; i++) out.add(String.format("Test Page %02d", i));
        out.add("Cambodia Food");
        return out;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Your Account", 20));
        String current = FakeFb.profile(this);
        int i = 0;
        for (String n : allPages()) {
            col.addView(row(n, "Facebook Page", (i++ * 7) % 30 + 1, n.equals(current)));
            if (i == 3) col.addView(row("zodiac.stars.ig", "Instagram account", 4, false));
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private LinearLayout row(String name, String kind, int badge, boolean active) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(24, 30, 24, 30);
        r.setClickable(true);
        r.setSelected(active);
        if (active) r.setBackgroundColor(0xFFE3EEF9);
        r.addView(FakeFb.label(this, name, 18));
        r.addView(FakeFb.label(this, kind, 13));
        r.addView(FakeFb.label(this, String.valueOf(badge), 12));
        if (kind.equals("Facebook Page")) {
            r.setOnClickListener(v -> {
                FakeFb.prefs(this).edit().putString("profile", name).commit();
                setContentView(FakeFb.label(this, "Switching to " + name + "…", 18));
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    startActivity(new Intent(this, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                }, 1500);
            });
        }
        return r;
    }
}
