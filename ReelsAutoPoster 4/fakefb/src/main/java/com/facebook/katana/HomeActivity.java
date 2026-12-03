package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fake home feed: ☰ menu button at the top-left and "What's on your mind?". */
public class HomeActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        // Like Facebook's tablet layout: ☰ at the top-left, then the logo.
        LinearLayout top = new LinearLayout(this);
        TextView menu = FakeFb.label(this, "☰", 22);
        menu.setContentDescription("Open menu");
        menu.setClickable(true);
        menu.setOnClickListener(v -> startActivity(new Intent(this, MenuActivity.class)));
        top.addView(menu);
        top.addView(FakeFb.label(this, "facebook", 22));
        col.addView(top);
        TextView box = FakeFb.label(this, "What's on your mind?", 18);
        box.setClickable(true);
        box.setOnClickListener(v -> startActivity(new Intent(this, ComposerActivity.class)));
        col.addView(box);
        col.addView(FakeFb.label(this, "Someone shared a photo", 14));
        setContentView(col);
    }
}
