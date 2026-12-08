package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Opens facebook.com links: a group page, or the professional dashboard with earnings. */
public class LinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Uri uri = getIntent().getData();
        String path = uri == null || uri.getPath() == null ? "" : uri.getPath();
        LinearLayout col = FakeFb.column(this);

        if (path.startsWith("/groups/")) {
            String group = path.substring("/groups/".length()).replaceAll("/+$", "");
            col.addView(FakeFb.label(this, "Group " + group, 22));
            TextView write = FakeFb.label(this, "Write something...", 18);
            write.setClickable(true);
            write.setOnClickListener(v -> startActivity(
                    new Intent(this, ComposerActivity.class).putExtra("group", group)));
            col.addView(write);
        } else if (path.startsWith("/professional_dashboard")) {
            // Like the real app: this web link does NOT open the dashboard, just the feed.
            col.addView(FakeFb.label(this, "facebook", 22));
            col.addView(FakeFb.label(this, "What's on your mind?", 18));
            col.addView(FakeFb.label(this, "Someone shared a video", 14));
        } else {
            col.addView(FakeFb.label(this, "Page not found", 18));
        }
        setContentView(col);
    }
}
