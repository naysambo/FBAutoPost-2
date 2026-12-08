package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.InputStream;

/**
 * Stand-in for Facebook's "share to Reels" screens (test only):
 * editor with a tip pop-up ("Got it") and Next → details with a caption box and "Share now".
 */
public class ReelActivity extends Activity {

    private long bytes = 0;
    private String mime;
    private Runnable closeOverlay;   // set while the grey overlay is showing
    private boolean onDetails;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        Uri uri = in.getData() != null ? in.getData() : in.getParcelableExtra(Intent.EXTRA_STREAM);
        mime = getContentResolver().getType(uri);
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bytes += n;
        } catch (Exception e) {
            bytes = -1;
        }
        if (FakeFb.deadEnd(this)) return;
        showEditor();
    }

    private boolean paused;

    @Override
    protected void onPause() {
        super.onPause();
        paused = true;
    }

    /** Like on the user's tablet: leaving Facebook and coming back redraws the screen without the overlay. */
    @Override
    protected void onResume() {
        super.onResume();
        if (paused && closeOverlay != null) closeOverlay.run();
        paused = false;
    }

    /** Like real Facebook: Back closes the grey overlay first; on Reel Settings it goes back to the editor. */
    @Override
    public void onBackPressed() {
        if (closeOverlay != null) {
            closeOverlay.run();
        } else if (onDetails) {
            showEditor();
        } else {
            super.onBackPressed();
        }
    }

    private void showEditor() {
        onDetails = false;
        closeOverlay = null;
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Edit reel", 20));
        col.addView(FakeFb.label(this, "🎞 Video (" + bytes + " bytes)", 14));
        final LinearLayout tip = FakeFb.column(this);
        tip.addView(FakeFb.label(this, "Tip: add music and effects to your reel", 14));
        Button got = FakeFb.button(this, "Got it");
        got.setOnClickListener(v -> tip.setVisibility(View.GONE));
        tip.addView(got);
        col.addView(tip);
        Button next = FakeFb.button(this, "Next");
        next.setOnClickListener(v -> showDetails());
        col.addView(next);
        setContentView(col);
    }

    /**
     * Like the user's real Facebook: "Reel Settings", an "Add title" box, a bottom "Share now" bar —
     * and a grey overlay over everything that hides the Share bar until the screen is tapped.
     */
    private void showDetails() {
        onDetails = true;
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Reel Settings", 20));
        final EditText caption = new EditText(this);
        caption.setHint("Add title");
        col.addView(caption);
        for (String row : new String[]{"Location", "Share to groups", "Add to playlist", "Share to your story",
                "Boost post", "Who can see this?", "Scheduling options"}) {
            android.widget.TextView t = FakeFb.label(this, row, 15);
            t.setClickable(true);
            col.addView(t);
        }
        final LinearLayout bottomBar = new LinearLayout(this);
        // Real Facebook labels this with a non-breaking space; the app must still find it.
        Button share = FakeFb.button(this, "Share\u00A0now");
        share.setOnClickListener(v -> {
            String text = caption.getText().toString();
            FakeFb.record(this, text, "reel", bytes, mime);
            if (bytes > 0) FakeFb.simulateUpload(this, text.contains("FAIL_ONCE"));
            // Like the real app: the Reel Settings screen stays up for a while after Share
            // (the upload is already starting). The poster must NOT start the reel again.
            // Then, like the user's real Facebook (Dec 8): it returns to the feed, where "What's on your mind?" and
            // every post's own "Share" button are visible — that is NOT the reel screen still being open.
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                startActivity(new android.content.Intent(this, HomeActivity.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
            }, 8000);
        });
        bottomBar.addView(share);
        col.addView(bottomBar);
        frame.addView(col);

        // The grey overlay, as on the user's tablet: it hides the whole screen from accessibility and its
        // only button is "close" (X). Closing it (X, tap, Back, or leaving and returning) shows the screen.
        final android.widget.FrameLayout grey = new android.widget.FrameLayout(this);
        grey.setBackgroundColor(0x88000000);
        grey.setClickable(true);
        android.widget.TextView x = FakeFb.label(this, "✕", 22);
        x.setContentDescription("close");
        x.setClickable(true);
        x.setTextColor(0xFFFFFFFF);
        grey.addView(x, new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP | android.view.Gravity.END));
        col.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        closeOverlay = () -> {
            frame.removeView(grey);
            col.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            FakeFb.prefs(this).edit().putInt("overlayTaps", FakeFb.prefs(this).getInt("overlayTaps", 0) + 1).commit();
            closeOverlay = null;
        };
        grey.setOnClickListener(v -> { if (closeOverlay != null) closeOverlay.run(); });
        x.setOnClickListener(v -> { if (closeOverlay != null) closeOverlay.run(); });
        frame.addView(grey, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
    }
}
