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
        col.addView(FakeFb.label(this, "Yara Sim", 20));
        col.addView(FakeFb.label(this, "Your shortcuts", 14));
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
        col.addView(FakeFb.label(this, "See more", 16));
        col.addView(FakeFb.label(this, "Help and support", 16));
        col.addView(FakeFb.label(this, "Settings and privacy", 16));
        sv.addView(col);
        setContentView(sv);
    }
}
