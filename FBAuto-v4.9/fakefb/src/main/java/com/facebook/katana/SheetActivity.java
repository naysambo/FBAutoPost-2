package com.facebook.katana;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Fake Facebook Lite profile switcher SHEET (tests only), like the real one: the ☰ Menu (or a profile with posts,
 * extra "over" = "profile") stays behind, dimmed, and a sheet at the bottom lists your profile (✓) and your Page
 * with "• 1 notification", then "Go to Accounts Center" and "Meta". Only the names in the sheet are profiles.
 */
public class SheetActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout frame = new FrameLayout(this);
        LinearLayout behind = FakeFb.column(this);
        if ("profile".equals(getIntent().getStringExtra("over"))) {
            behind.addView(FakeFb.label(this, "Yara Sim", 20));
            behind.addView(FakeFb.label(this, "What's on your mind?", 15));
            behind.addView(FakeFb.label(this, "Armando Gonzalez Rios", 16));
            behind.addView(FakeFb.label(this, "feliz cumpleaños", 16));
            behind.addView(FakeFb.label(this, "Rodolfo Ramirez", 16));
            behind.addView(FakeFb.label(this, "Like", 13));
            behind.addView(FakeFb.label(this, "Comment", 13));
        } else {
            behind.addView(FakeFb.label(this, "Menu", 22));
            behind.addView(FakeFb.label(this, "Yara Sim", 18));
            behind.addView(FakeFb.label(this, "View your profile", 13));
            for (String t : new String[]{"Invite friends", "Messages", "Groups", "Friends", "Reels", "Marketplace",
                    "Pages", "Saved", "Memories", "Birthdays", "Events", "Instagram Lite", "Settings & privacy"}) {
                behind.addView(FakeFb.label(this, t, 15));
            }
        }
        frame.addView(behind);
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackgroundColor(Color.WHITE);
        sheet.setPadding(24, 24, 24, 24);
        TextView handle = FakeFb.label(this, "", 8);     // the drag handle: spoken label "Dismiss"
        handle.setContentDescription("Dismiss");
        handle.setClickable(true);
        sheet.addView(handle);
        sheet.addView(FakeFb.label(this, "Yara Sim", 17));
        TextView tick = FakeFb.label(this, "", 14);
        tick.setContentDescription("Selected");
        sheet.addView(tick);
        // Like Facebook Lite: name and counter in ONE label, the red dot is a picture (no separator)
        sheet.addView(FakeFb.label(this, SwitcherActivity.FIRST[0] + "\n1 notification", 17));
        sheet.addView(FakeFb.label(this, SwitcherActivity.FIRST[1], 17));
        sheet.addView(FakeFb.label(this, "Go to Accounts Center", 15));
        sheet.addView(FakeFb.label(this, "Meta", 13));
        frame.addView(sheet, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(frame);
    }
}
