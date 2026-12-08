package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.InputStream;

/** Fake Facebook "Create post" screen. Opened from the feed, from a group, or by sharing a photo/video. */
public class ComposerActivity extends Activity {

    private long mediaBytes = 0;
    private String mime = null;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        final String target = in.getStringExtra("group") != null ? "group:" + in.getStringExtra("group") : "timeline";

        // Shared photo/video: read it fully, like Facebook does, to prove the file is reachable.
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri uri = in.getParcelableExtra(Intent.EXTRA_STREAM);
            mime = in.getType();
            if (uri != null) {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) mediaBytes += n;
                } catch (Exception e) {
                    mediaBytes = -1; // could not read the file
                }
            }
            if (FakeFb.deadEnd(this)) return;
        }

        LinearLayout col = FakeFb.column(this);
        Button post = FakeFb.button(this, "POST");
        col.addView(FakeFb.label(this, "Create post", 20));
        col.addView(post);
        final EditText edit = new EditText(this);
        draftBox = edit;
        edit.setHint("What\u2019s on your mind?");
        edit.setMinLines(3);
        col.addView(edit);
        // Like Facebook's photo/video composer: only a grey hint until it's tapped; then the text box shows.
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            edit.setVisibility(android.view.View.GONE);
            android.widget.TextView hint = FakeFb.label(this, "Say something about this\u2026", 16);
            hint.setClickable(true);
            hint.setOnClickListener(v -> {
                hint.setVisibility(android.view.View.GONE);
                edit.setVisibility(android.view.View.VISIBLE);
                edit.requestFocus();
            });
            col.addView(hint, col.indexOfChild(edit));
        }

        // Text backgrounds like Facebook: "Aa" opens a row of 8 unlabelled colour squares.
        final int[] chosenBg = {0};
        final LinearLayout swatches = new LinearLayout(this);
        swatches.setVisibility(android.view.View.GONE);
        int[] colours = {0xFFE53935, 0xFF8E24AA, 0xFF3949AB, 0xFF039BE5, 0xFF00897B, 0xFF7CB342, 0xFFFDD835, 0xFFF4511E};
        int px = (int) (40 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < colours.length; i++) {
            final int number = i + 1;
            android.view.View sq = new android.view.View(this);
            sq.setBackgroundColor(colours[i]);
            sq.setClickable(true);
            sq.setOnClickListener(v -> chosenBg[0] = number);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px, px);
            lp.rightMargin = px / 4;
            swatches.addView(sq, lp);
        }
        Button aa = FakeFb.button(this, "Aa");
        aa.setOnClickListener(v -> swatches.setVisibility(android.view.View.VISIBLE));
        col.addView(aa);
        col.addView(swatches);
        if (mediaBytes != 0) col.addView(FakeFb.label(this, "📎 1 attachment (" + mediaBytes + " bytes)", 14));
        // Like Facebook's Create post: "Photos/videos" opens its gallery; the chosen item comes back here,
        // and then the text box is only a hint until tapped.
        if (!Intent.ACTION_SEND.equals(in.getAction())) {
            Button media = FakeFb.button(this, "Photos/videos");
            media.setOnClickListener(v -> startActivityForResult(new Intent(this, GalleryActivity.class), 5));
            col.addView(media);
            col.addView(FakeFb.label(this, "Music", 15));
            col.addView(FakeFb.label(this, "Tag people", 15));
        }
        composeEdit = edit;
        composeCol = col;
        setContentView(col);

        post.setOnClickListener(v -> {
            String text = edit.getText().toString();
            FakeFb.record(this, text, target, mediaBytes, mime, chosenBg[0]);
            if (mediaBytes > 0) FakeFb.simulateUpload(this, text.contains("FAIL_ONCE"));
            finish();
        });
    }

    private EditText draftBox, composeEdit;
    private LinearLayout composeCol;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 5 || res != RESULT_OK || data == null || data.getData() == null) return;
        mime = data.getStringExtra("mime");
        mediaBytes = 0;
        try (InputStream is = getContentResolver().openInputStream(data.getData())) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) mediaBytes += n;
        } catch (Exception e) {
            mediaBytes = -1;
        }
        composeCol.addView(FakeFb.label(this, "📎 1 attachment (" + mediaBytes + " bytes)", 14));
        if (composeEdit.getText().length() == 0) {
            composeEdit.setVisibility(android.view.View.GONE);
            android.widget.TextView hint = FakeFb.label(this, "Say something about this\u2026", 16);
            hint.setClickable(true);
            hint.setOnClickListener(v -> {
                hint.setVisibility(android.view.View.GONE);
                composeEdit.setVisibility(android.view.View.VISIBLE);
                composeEdit.requestFocus();
            });
            composeCol.addView(hint, composeCol.indexOfChild(composeEdit));
        }
    }

    /** Like Facebook: Back on a composer with text asks "Discard post?" (Discard / Keep editing). */
    @Override
    public void onBackPressed() {
        if (draftBox != null && draftBox.getText().length() > 0) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Discard post?")
                    .setMessage("If you leave, your post will be lost.")
                    .setPositiveButton("Discard", (d, w) -> {
                        FakeFb.prefs(this).edit().putInt("discards", FakeFb.prefs(this).getInt("discards", 0) + 1).commit();
                        finish();
                    })
                    .setNegativeButton("Keep editing", null)
                    .show();
            return;
        }
        super.onBackPressed();
    }
}
