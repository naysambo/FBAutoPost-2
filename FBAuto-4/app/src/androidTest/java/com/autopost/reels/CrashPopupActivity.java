package com.autopost.reels;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Looks like Android's "Smart suggestions keeps stopping" dialog: only "Close app" (or Back) makes it go away. */
public class CrashPopupActivity extends Activity {
    static volatile boolean closedByButton;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setFinishOnTouchOutside(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(48, 48, 48, 48);
        TextView t = new TextView(this);
        t.setText("Smart suggestions keeps stopping");
        t.setTextSize(18);
        col.addView(t);
        Button info = new Button(this);
        info.setText("App info");
        col.addView(info);
        Button close = new Button(this);
        close.setText("Close app");
        close.setOnClickListener(v -> { closedByButton = true; finish(); });
        col.addView(close);
        Button fb = new Button(this);
        fb.setText("Send feedback");
        col.addView(fb);
        setContentView(col);
    }
}
