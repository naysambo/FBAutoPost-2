package com.facebook.katana;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;

/** The wrong panel: what the big profile picture on Home opens. */
public class ProfilePicActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Facebook profile picture", 18));
        col.addView(FakeFb.button(this, "See profile picture"));
        col.addView(FakeFb.button(this, "Select profile picture"));
        col.addView(FakeFb.button(this, "Edit Page info"));
        setContentView(col);
    }
}
