package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fake "All tools": the earnings entry is called "Monetization" (or whatever the test sets). */
public class MenuActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "All tools", 22));
        String dashName = FakeFb.prefs(this).getString("dashName", "Monetization");
        for (String it : new String[]{"Planner", "Inbox", "Ads", dashName, "Settings"}) {
            TextView t = FakeFb.label(this, it, 18);
            t.setClickable(true);
            t.setPadding(24, 30, 24, 30);
            if (it.equals(dashName)) {
                t.setOnClickListener(v -> startActivity("Monetization".equals(dashName)
                        ? new Intent(this, MonetizationActivity.class)
                        : new Intent(this, DashboardActivity.class).putExtra("title", dashName)));
            }
            col.addView(t);
        }
        setContentView(col);
    }
}
