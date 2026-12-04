package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fake profile switcher: your profile, your Pages, and "Create new profile or Page". */
public class SwitcherActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        for (String n : new String[]{"Yara Sim", "Digital Random Page", "Cambodia Food"}) {
            TextView t = FakeFb.label(this, n, 18);
            t.setClickable(true);
            t.setOnClickListener(v -> {
                FakeFb.prefs(this).edit().putString("profile", n).commit();
                setContentView(FakeFb.label(this, "Switching to " + n + "…", 18));
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    startActivity(new Intent(this, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    finish();
                }, 1500);
            });
            col.addView(t);
        }
        TextView create = FakeFb.label(this, "Create new profile or Page", 16);
        create.setClickable(true);
        col.addView(create);
        setContentView(col);
    }
}
