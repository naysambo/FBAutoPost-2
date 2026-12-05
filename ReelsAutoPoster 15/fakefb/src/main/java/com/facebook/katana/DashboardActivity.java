package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fake Creator Dashboard: earnings are one more tap away, under "Monetization". */
public class DashboardActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        String title = getIntent().getStringExtra("title");
        col.addView(FakeFb.label(this, title == null ? "Creator Dashboard" : title, 22));
        col.addView(FakeFb.label(this, "Insights", 16));
        col.addView(FakeFb.label(this, "Views 12,345", 14));
        TextView mon = FakeFb.label(this, "Monetization", 18);
        mon.setClickable(true);
        mon.setOnClickListener(v -> startActivity(new Intent(this, MonetizationActivity.class)));
        col.addView(mon);
        col.addView(FakeFb.label(this, "Tools", 16));
        setContentView(col);
    }
}
