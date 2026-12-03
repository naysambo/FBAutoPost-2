package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.InputStream;

/** Fake "Create post" screen. Opened from the feed, from a group, or by sharing a photo/video. */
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
        }

        LinearLayout col = FakeFb.column(this);
        Button post = FakeFb.button(this, "POST");
        col.addView(FakeFb.label(this, "Create post", 20));
        col.addView(post);
        final EditText edit = new EditText(this);
        edit.setHint("What's on your mind?");
        edit.setMinLines(3);
        col.addView(edit);
        if (mediaBytes != 0) col.addView(FakeFb.label(this, "📎 1 attachment (" + mediaBytes + " bytes)", 14));
        setContentView(col);

        post.setOnClickListener(v -> {
            String text = edit.getText().toString();
            FakeFb.record(this, text, target, mediaBytes, mime);
            if (mediaBytes > 0) FakeFb.simulateUpload(this, text.contains("FAIL_ONCE"));
            finish();
        });
    }
}
