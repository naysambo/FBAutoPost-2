package com.facebook.katana;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * Fake Facebook Lite gallery (tests only), opened by Create post → "Photos/videos": a "Camera" tile first,
 * then the phone's photos and videos, NEWEST first, as unlabelled-looking square tiles ("Photo" / "Video").
 * Tapping a tile selects it and shows "Next"; Next returns it to Create post.
 */
public class GalleryActivity extends Activity {
    private Uri chosen;
    private String chosenMime;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = FakeFb.column(this);
        col.addView(FakeFb.label(this, "Gallery", 20));
        final Button next = FakeFb.button(this, "Next");
        next.setVisibility(View.GONE);
        next.setOnClickListener(v -> {
            setResult(RESULT_OK, new Intent().setData(chosen).putExtra("mime", chosenMime));
            finish();
        });
        col.addView(next);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        int px = (int) (100 * getResources().getDisplayMetrics().density);
        View camera = tile(Color.DKGRAY, px);
        camera.setContentDescription("Camera");
        camera.setOnClickListener(v -> FakeFb.prefs(this).edit()
                .putInt("cameraTaps", FakeFb.prefs(this).getInt("cameraTaps", 0) + 1).commit());
        grid.addView(camera);
        Uri files = MediaStore.Files.getContentUri("external");
        String sel = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                + "," + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")";
        try (Cursor c = getContentResolver().query(files, new String[]{MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.MEDIA_TYPE}, sel, null,
                MediaStore.Files.FileColumns.DATE_ADDED + " DESC, " + MediaStore.Files.FileColumns._ID + " DESC")) {
            int count = 0;
            while (c != null && c.moveToNext() && count < 30) {
                long id = c.getLong(0);
                final String mime = c.getString(1);
                boolean video = c.getInt(2) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                final Uri u = Uri.withAppendedPath(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));
                View t = tile(video ? 0xFF3949AB : 0xFF7CB342, px);
                t.setContentDescription(video ? "Video" : "Photo");
                t.setOnClickListener(v -> {
                    chosen = u;
                    chosenMime = mime;
                    next.setVisibility(View.VISIBLE);
                });
                grid.addView(t);
                count++;
            }
        } catch (Exception e) {
            col.addView(FakeFb.label(this, "No access to photos: " + e.getMessage(), 14));
        }
        col.addView(grid);
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private View tile(int colour, int px) {
        View v = new View(this);
        v.setBackgroundColor(colour);
        v.setClickable(true);
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = px;
        lp.height = px;
        lp.setMargins(6, 6, 6, 6);
        v.setLayoutParams(lp);
        return v;
    }
}
