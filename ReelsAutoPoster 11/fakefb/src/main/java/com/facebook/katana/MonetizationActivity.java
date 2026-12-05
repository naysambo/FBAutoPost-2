package com.facebook.katana;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/** Fake Monetization overview with the earnings amount. */
public class MonetizationActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Content monetization", 22));
        col.addView(FakeFb.label(this, "Approximate earnings", 16));
        col.addView(FakeFb.label(this, "Last 28 days", 13));
        col.addView(FakeFb.label(this, "$12.34", 30));
        setContentView(col);
    }
}
