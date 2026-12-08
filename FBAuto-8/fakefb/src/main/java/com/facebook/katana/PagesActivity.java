package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Fake "☰ Menu → Pages": title, tabs, every Page you manage (each with a "Page · category" line) — long enough
 * that it must be scrolled — then a "Discover" section of suggested Pages that are NOT yours.
 * Tapping a Page opens it (extra "page") with a "Switch now" button.
 */
public class PagesActivity extends Activity {
    static final String ONLY_HERE = "Hidden Bakery";   // in the Pages list, but not in the profile switcher

    static List<String> yourPages() {
        List<String> l = SwitcherActivity.allPages();
        l.add(ONLY_HERE);
        return l;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        String page = getIntent().getStringExtra("page");
        if (page != null) {
            col.addView(FakeFb.label(this, page, 24));
            col.addView(FakeFb.label(this, "1.2K followers", 14));
            Button sw = FakeFb.button(this, "Switch now");
            sw.setOnClickListener(v -> {
                FakeFb.prefs(this).edit().putString("profile", page).commit();
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    startActivity(new Intent(this, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                }, 1000);
            });
            col.addView(sw);
            col.addView(FakeFb.button(this, "Message"));
            setContentView(col);
            return;
        }
        col.addView(FakeFb.label(this, "Pages", 22));
        if (!"Yara Sim".equals(FakeFb.profile(this))) {
            // Acting as a Page: the real app shows suggestions here, not the Pages you manage.
            col.addView(FakeFb.label(this, "Recently visited Pages", 18));
            String[][] sug = {{"Pink Floyd", "Musician/band", "26,387,227 people follow this"},
                    {"WhatsApp", "App page", "40,112,904 people follow this"},
                    {"Easy recipes life", "Chef", "325,168 people follow this"}};
            for (String[] p : sug) {
                col.addView(FakeFb.label(this, p[0], 18));
                col.addView(FakeFb.label(this, p[1], 13));
                col.addView(FakeFb.label(this, p[2], 13));
                col.addView(FakeFb.button(this, "Follow"));
            }
            setContentView(col);
            return;
        }
        LinearLayout tabs = new LinearLayout(this);
        tabs.addView(FakeFb.label(this, "Your Pages", 14));
        tabs.addView(FakeFb.label(this, "Liked Pages", 14));
        tabs.addView(FakeFb.label(this, "Invites", 14));
        col.addView(tabs);
        for (String n : yourPages()) col.addView(row(n, "Page · Food & drink"));
        col.addView(FakeFb.label(this, "Discover", 20));
        col.addView(row("Suggested Pizza Place", "Page · Restaurant"));
        col.addView(row("Some Other Brand", "Page · Brand"));
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private LinearLayout row(String name, String sub) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, 18, 0, 18);
        TextView t = FakeFb.label(this, name, 18);
        t.setClickable(true);
        if (name.hashCode() % 3 == 0) r.addView(FakeFb.label(this, (Math.abs(name.hashCode()) % 60 + 1) + " new", 12));
        t.setOnClickListener(v -> startActivity(new Intent(this, PagesActivity.class).putExtra("page", name)));
        r.addView(t);
        r.addView(FakeFb.label(this, sub, 13));
        if (name.equals(SwitcherActivity.FIRST[0])) {        // like Facebook Lite: buttons under a Page
            r.addView(FakeFb.button(this, "Switch Now"));
            r.addView(FakeFb.label(this, "You can manage this Page using Meta Business Suite.", 13));
            r.addView(FakeFb.button(this, "Manage Page"));
        }
        return r;
    }
}
