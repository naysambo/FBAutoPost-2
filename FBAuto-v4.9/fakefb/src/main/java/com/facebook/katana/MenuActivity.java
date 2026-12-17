package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Fake menu drawer, laid out like the user's Facebook: shortcut tiles including "Creator Dashboard". */
public class MenuActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout col = FakeFb.column(this);
        // Name card like the real menu: your name, and an unlabelled ⌄ on the right that opens the profile switcher.
        LinearLayout card = new LinearLayout(this);
        card.setClickable(true);
        card.setGravity(android.view.Gravity.CENTER_VERTICAL);
        // Like the real menu (user's tablet, Dec 8): the ACTIVE profile/Page is "<name>, see your profile"; when a
        // Page is active, your account is a small button "Yara Sim, switch into your profile".
        String active = FakeFb.profile(this);
        if (!"Yara Sim".equals(active)) {
            android.view.View acct = new android.view.View(this);
            acct.setContentDescription("Yara Sim, switch into your profile");
            acct.setClickable(true);
            int ap = (int) (32 * getResources().getDisplayMetrics().density);
            card.addView(acct, new LinearLayout.LayoutParams(ap, ap));
        }
        TextView name = FakeFb.label(this, active, 20);
        name.setContentDescription(active + ", see your profile");
        card.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        android.view.View arrow = new android.view.View(this);
        arrow.setContentDescription("Open profile switcher, 9+ notifications");
        arrow.setBackgroundColor(0xFFDDDDDD);
        arrow.setClickable(true);
        arrow.setOnClickListener(v -> startActivity(new Intent(this, SwitcherActivity.class)));
        int px = (int) (40 * getResources().getDisplayMetrics().density);
        card.addView(arrow, new LinearLayout.LayoutParams(px, px));
        col.addView(card, new LinearLayout.LayoutParams(-1, -2));
        col.addView(FakeFb.label(this, "Your shortcuts", 14));
        // A shortcut with a Page's exact name — the app must NOT take it as "already posting as this Page".
        TextView shortcut = FakeFb.label(this, "Cambodia Food", 14);
        shortcut.setClickable(true);
        col.addView(shortcut);
        String dashName = FakeFb.prefs(this).getString("dashName", "Creator Dashboard");
        String[][] tiles = {{"Friends (4 online)", dashName}, {"Groups", "Memories"},
                {"Saved", "Reels"}, {"Marketplace", "Feeds"}};
        for (String[] row : tiles) {
            LinearLayout r = new LinearLayout(this);
            for (String it : row) {
                TextView t = FakeFb.label(this, it, 16);
                t.setPadding(24, 36, 48, 36);
                t.setClickable(true);
                if (it.equals(dashName)) {
                    t.setOnClickListener(v -> startActivity(new Intent(this, DashboardActivity.class).putExtra("title", dashName)));
                }
                r.addView(t);
            }
            col.addView(r);
        }
        // "See more" reveals more tiles, including "Pages" (like the real menu).
        TextView more = FakeFb.label(this, "See more", 16);
        more.setClickable(true);
        final int at = col.getChildCount() + 1;
        more.setOnClickListener(v -> {
            more.setText("See less");
            more.setOnClickListener(null);
            String[][] extra = {{"Ad Center", "Events"}, {"Find friends", "Finds"}, {"Pages", "Pokes"}, {"Support", ""}};
            int i = at - 1;
            for (String[] row : extra) {
                LinearLayout r = new LinearLayout(this);
                for (String it : row) {
                    if (it.isEmpty()) continue;
                    TextView t = FakeFb.label(this, it, 16);
                    t.setPadding(24, 36, 48, 36);
                    t.setClickable(true);
                    if (it.equals("Pages")) t.setOnClickListener(x -> startActivity(new Intent(this, PagesActivity.class)));
                    r.addView(t);
                }
                col.addView(r, i++);
            }
        });
        col.addView(more);
        col.addView(FakeFb.label(this, "Help and support", 16));
        col.addView(FakeFb.label(this, "Settings and privacy", 16));
        sv.addView(col);
        setContentView(sv);
    }
}
