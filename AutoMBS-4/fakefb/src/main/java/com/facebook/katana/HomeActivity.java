package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Fake Meta Business Suite. Like the real app it may open on the Content tab (a long list of posts whose titles
 * look like names — they must never be scanned), with a bottom bar Home · Content · + · Inbox · More.
 * Home: the round Page picture at the top-left (opens "Your Account"), the title "Home", "Create post",
 * "Create reel", "All tools", and a feed "Share" that must never be tapped.
 */
public class HomeActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        show(FakeFb.prefs(this).getString("tab", "content"));
    }

    private void show(String tab) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout body = FakeFb.column(this);
        if ("home".equals(tab)) {
            LinearLayout top = new LinearLayout(this);
            TextView pic = FakeFb.label(this, "◉", 22);       // the Page's round picture (no text, no label)
            pic.setClickable(true);
            pic.setOnClickListener(v -> startActivity(new Intent(this, SwitcherActivity.class)));
            top.addView(pic, new LinearLayout.LayoutParams(96, 96));
            TextView title = FakeFb.label(this, "Home", 20);
            title.setPadding(160, 0, 0, 0);
            top.addView(title);
            body.addView(top);
            // Like the real Home: a big profile picture under the cover photo. Tapping it opens
            // "Facebook profile picture" — the WRONG panel for switching Pages.
            TextView big = FakeFb.label(this, "◎", 40);
            big.setClickable(true);
            big.setContentDescription("Profile picture");
            big.setOnClickListener(v -> startActivity(new Intent(this, ProfilePicActivity.class)));
            body.addView(big, new LinearLayout.LayoutParams(140, 140));
            body.addView(FakeFb.label(this, FakeFb.profile(this), 20));
            body.addView(FakeFb.label(this, "11,729", 14));
            body.addView(FakeFb.label(this, "Facebook followers", 13));
            android.widget.Button create = FakeFb.button(this, "Create post");
            create.setOnClickListener(v -> startActivity(new Intent(this, ComposerActivity.class)));
            body.addView(create);
            body.addView(FakeFb.button(this, "Create reel"));
            android.widget.Button tools = FakeFb.button(this, "All tools");
            tools.setOnClickListener(v -> startActivity(new Intent(this, MenuActivity.class)));
            body.addView(tools);
            body.addView(FakeFb.label(this, "Recent post from your Page", 14));
            android.widget.Button feedShare = FakeFb.button(this, "Share");
            feedShare.setOnClickListener(v -> FakeFb.prefs(this).edit()
                    .putInt("feedShareTaps", FakeFb.prefs(this).getInt("feedShareTaps", 0) + 1).commit());
            body.addView(feedShare);
            page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            body.addView(FakeFb.label(this, "Content", 22));
            body.addView(FakeFb.button(this, "Create"));
            for (int i = 1; i <= 30; i++) {
                body.addView(FakeFb.label(this, "Zodiac Signs Best at Something " + i, 16));
                body.addView(FakeFb.label(this, i * 37 + " viewers", 12));
                body.addView(FakeFb.button(this, "Boost post"));
            }
            ScrollView sv = new ScrollView(this);
            sv.addView(body);
            page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        LinearLayout nav = new LinearLayout(this);
        for (String t : new String[]{"Home", "Content", "+", "Inbox", "More"}) {
            TextView x = FakeFb.label(this, t, 14);
            x.setPadding(24, 24, 24, 24);
            x.setClickable(true);
            if (t.equals("More")) x.setOnClickListener(v -> startActivity(new Intent(this, MenuActivity.class)));
            if (t.equals("Home") || t.equals("Content")) {
                x.setOnClickListener(v -> {
                    FakeFb.prefs(this).edit().putString("tab", t.toLowerCase()).commit();
                    show(t.toLowerCase());
                });
            }
            nav.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
        }
        page.addView(nav);
        setContentView(page);
    }

    @Override
    protected void onStop() {
        super.onStop();
        FakeFb.prefs(this).edit().putString("tab", "content").commit();   // next launch opens on Content again
    }
}
