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
 * Fake profile switcher, laid out like the real one with many Pages: your profile, a "Page" section title,
 * the first few Pages, "View all (40)", "Other accounts" and "Create new profile or Page".
 * "View all" opens the complete list (extra "all" = true), which has to be scrolled to the end.
 */
public class SwitcherActivity extends Activity {
    static final String[] FIRST = {"Digital Random Page", "Zodiac Stars", "Better Life Tips", "Motivation Idea"};

    static List<String> allPages() {
        List<String> out = new ArrayList<>();
        for (String n : FIRST) out.add(n);
        for (int i = 1; i <= 35; i++) out.add(String.format("Test Page %02d", i));
        out.add("Cambodia Food");             // only reachable after "View all" + scrolling to the bottom
        return out;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        if (getIntent().getBooleanExtra("all", false)) {
            col.addView(FakeFb.label(this, "Your Pages", 22));
            for (String n : allPages()) col.addView(choice(n));
            ScrollView sv = new ScrollView(this);
            sv.addView(col);
            setContentView(sv);
            return;
        }
        // Like the real switcher: the active profile first (✓), then your account (if a Page is active), then each
        // Page with "N notifications" and a small "Page" tag under its name — there is no section title.
        String current = FakeFb.profile(this);
        col.addView(choice(current));
        col.addView(FakeFb.label(this, "✓", 14));
        if (!"Yara Sim".equals(current)) {
            col.addView(choice("Yara Sim"));
            col.addView(FakeFb.label(this, "4 notifications", 13));
        }
        for (String n : FIRST) {
            if (n.equals(current)) continue;
            col.addView(choice(n));
            col.addView(FakeFb.label(this, "9 notifications", 13));
            if (n.equals(FIRST[FIRST.length - 1])) {
                // Like Facebook Lite: this "Page" tag is drawn, not text — only its spoken label says "Page".
                android.view.View tag = new android.view.View(this);
                tag.setContentDescription("Page");
                col.addView(tag, new LinearLayout.LayoutParams(120, 40));
            } else {
                col.addView(FakeFb.label(this, "Page", 12));
            }
        }
        // Like the real app: the text itself isn't "clickable" for accessibility, and the big container around it
        // accepts a click but does nothing. Only a real touch on "View all" opens the full list.
        TextView all = FakeFb.label(this, "View all (" + allPages().size() + ")", 16);
        all.setClickable(false);
        all.setPadding(24, 40, 24, 40);
        all.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
                startActivity(new Intent(this, SwitcherActivity.class).putExtra("all", true));
            }
            return true;
        });
        col.addView(all);
        col.setClickable(true);
        col.setOnClickListener(v -> { });
        TextView other = FakeFb.label(this, "Other accounts", 16);
        other.setClickable(true);
        col.addView(other);
        TextView create = FakeFb.label(this, "Create new profile or Page", 16);
        create.setClickable(true);
        col.addView(create);
        setContentView(col);
    }

    private TextView choice(String n) {
        TextView t = FakeFb.label(this, n, 18);
        t.setClickable(true);
        t.setPadding(24, 40, 24, 40);          // tall rows, like the real list, so 40 Pages don't fit on one screen
        t.setOnClickListener(v -> {
            FakeFb.prefs(this).edit().putString("profile", n).commit();
            setContentView(FakeFb.label(this, "Switching to " + n + "…", 18));
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                startActivity(new Intent(this, HomeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                finish();
            }, 1500);
        });
        return t;
    }
}
