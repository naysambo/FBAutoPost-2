package com.autopost.reels;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** The app's only screen: folder, when, caption, after posting, Start/Stop. */
public class MainActivity extends Activity implements Poster.Listener {

    private static final int PICK_FOLDER = 7;
    private static final int BLUE = Color.rgb(24, 119, 242), GREEN = Color.rgb(30, 142, 62),
            RED = Color.rgb(217, 48, 37), GREY = Color.rgb(101, 103, 107);
    private static final int ID_HOURS = 11, ID_MINUTES = 12, ID_TXT = 21, ID_NAME = 22,
            ID_MOVE = 31, ID_DELETE = 32, ID_KEEP = 33;

    private Prefs.Config cfg;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean building = true;

    private LinearLayout setupBox, recentBox, advancedBox, captionCard, bgCard;
    private RadioGroup typeGroup, bgGroup;
    private EditText bgNumberEdit;
    private TextView folderTitle, captionHint;
    private Button nowBtn;
    private static final int ID_REEL = 41, ID_IMAGE = 42, ID_TEXT = 43, ID_BG_OFF = 51, ID_BG_RANDOM = 52, ID_BG_NUMBER = 53;
    private TextView folderName, folderInfo, timesLine, statusLine, nowLine, logView, permWarn;
    private EditText everyEdit, perDayEdit, startEdit, appIdEdit;
    private RadioGroup unitGroup, captionGroup, afterGroup;
    private Button startBtn;
    private TextView earnAmount, earnLabel, earnChange, earnUpdated, todayLine;
    private TextView pageNameView, pageNameInfo, nameModeView, reportsLine;
    private static long lastAutoNameRead;
    private boolean lastConnected;
    private ChartView chart;

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Poster.initLog(this);
        Reports.arm(this);
        if (b == null) {
            Poster.logLine("📱 FB Auto v" + versionName() + " opened · Accessibility: "
                    + (Poster.isOn() ? "on" : "OFF — the app can't operate Facebook (switch FB Auto OFF and ON in Accessibility)")
                    + " · upload tracking: " + (Uploads.isConnected() ? "on" : "off"));
        }
        cfg = Prefs.load(this);
        build();
        building = false;
        if (b == null) {
            if (Poster.isOn() && !notificationAccess()) askNotificationAccess();   // then the page-name question
            else nameOnOpen();
        }
    }

    /**
     * When the app is opened: open Facebook, read the profile/Page it is using from ☰ Menu, come back here
     * and show it big. Not more than once every 2 minutes, and never while a post is being made.
     */
    /** On opening: read the profile/Page name from Facebook — ask first, always, or never (your choice). */
    private void nameOnOpen() {
        String mode = Prefs.nameOnOpen(this);
        if ("never".equals(mode)) return;
        if ("always".equals(mode)) { autoReadPageName(); return; }
        Poster p = Poster.get();
        if (p == null || p.isBusy() || getPackageManager().getLaunchIntentForPackage(Poster.FB) == null) return;
        android.widget.CheckBox remember = new android.widget.CheckBox(this);
        remember.setText("Remember my choice");
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        box.addView(remember);
        String last = Prefs.pageName(this);
        new AlertDialog.Builder(this)
                .setTitle("👤 Read the Page name from Facebook?")
                .setMessage((last.isEmpty() ? "" : "Last read: " + last + "\n\n")
                        + "FB Auto can open Facebook now, check which profile/Page is active (☰ Menu), and come "
                        + "back here to show it. Posts go to that profile/Page.")
                .setView(box)
                .setPositiveButton("Read it", (d, w) -> {
                    if (remember.isChecked()) Prefs.setNameOnOpen(this, "always");
                    lastAutoNameRead = 0;
                    autoReadPageName();
                    refreshPageName();
                })
                .setNegativeButton("Not now", (d, w) -> {
                    if (remember.isChecked()) Prefs.setNameOnOpen(this, "never");
                    refreshPageName();
                })
                .show();
    }

    private void autoReadPageName() {
        Poster p = Poster.get();
        if (p == null || p.isBusy()) return;
        if (System.currentTimeMillis() - lastAutoNameRead < 120_000) return;
        if (getPackageManager().getLaunchIntentForPackage(Poster.FB) == null) return;
        lastAutoNameRead = System.currentTimeMillis();
        handler.postDelayed(() -> {
            Poster q = Poster.get();
            if (q != null && !q.isBusy()) q.readPageName(true);
        }, 1200);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Poster.setListener(this);
        Folder.runPendingCleanup(this);
        rebindUploadsIfNeeded();
        refreshAll();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
        save();
    }

    @Override
    public void onChange() {
        if (Uploads.isConnected() != lastConnected) {
            lastConnected = Uploads.isConnected();
            refreshSetup();
        }
        refreshPageName();
        refreshEarnings();
        refreshStatus();
        refreshRecent();
        refreshFolder();
    }

    // ---------- Facebook-style look ----------

    static final int FB_BLUE = Color.rgb(24, 119, 242), FB_BLUE_DARK = Color.rgb(11, 95, 204),
            FB_BG = Color.rgb(240, 242, 245), FB_TEXT = Color.rgb(5, 5, 5), FB_DIVIDER = Color.rgb(228, 230, 235),
            FB_LIGHT_BLUE = Color.rgb(231, 243, 255), FB_GREEN = Color.rgb(66, 183, 42), FB_RED = Color.rgb(228, 30, 63);
    private static final int BTN_PRIMARY = 0, BTN_SECONDARY = 1, BTN_LIGHT = 2;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private android.graphics.drawable.Drawable ripple(android.graphics.drawable.Drawable d) {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), d, null);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.1f);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    /** A Facebook-style button: blue (primary), grey (secondary) or light blue. */
    private Button fbButton(String label, int style) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(44));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        int bg = style == BTN_PRIMARY ? FB_BLUE : style == BTN_LIGHT ? FB_LIGHT_BLUE : FB_DIVIDER;
        int fg = style == BTN_PRIMARY ? Color.WHITE : style == BTN_LIGHT ? FB_BLUE : FB_TEXT;
        b.setTextColor(fg);
        b.setBackground(ripple(rounded(bg, 8)));
        return b;
    }

    private void addFull(LinearLayout parent, View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        parent.addView(v, lp);
    }

    private LinearLayout cardBox(LinearLayout root) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        GradientDrawable bg = rounded(Color.WHITE, 12);
        bg.setStroke(dp(1), FB_DIVIDER);
        c.setBackground(bg);
        c.setElevation(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        root.addView(c, lp);
        return c;
    }

    /** A plain card with a bold title (used for the setup / warning banners). */
    private LinearLayout card(String title, LinearLayout root) {
        LinearLayout c = cardBox(root);
        if (title != null) {
            TextView t = text(title, 16, FB_TEXT, true);
            t.setPadding(0, 0, 0, dp(6));
            c.addView(t);
        }
        return c;
    }

    /** A section card like Facebook's: round tinted icon, step badge, title and a grey subtitle. */
    private LinearLayout section(String icon, String step, String title, String subtitle, LinearLayout root) {
        LinearLayout c = cardBox(root);
        LinearLayout head = row();
        TextView ic = text(icon, 20, FB_TEXT, false);
        ic.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(FB_LIGHT_BLUE);
        ic.setBackground(circle);
        head.addView(ic, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout tt = new LinearLayout(this);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.setPadding(dp(12), 0, 0, 0);
        tt.addView(text(title, 17, FB_TEXT, true));
        if (subtitle != null) tt.addView(text(subtitle, 13, GREY, false));
        head.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (step != null) {
            TextView st = text(step, 12, Color.WHITE, true);
            st.setGravity(Gravity.CENTER);
            GradientDrawable sb = new GradientDrawable();
            sb.setShape(GradientDrawable.OVAL);
            sb.setColor(FB_BLUE);
            st.setBackground(sb);
            head.addView(st, new LinearLayout.LayoutParams(dp(24), dp(24)));
        }
        c.addView(head);
        View line = new View(this);
        line.setBackgroundColor(FB_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2 + 1));
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(8);
        c.addView(line, lp);
        return c;
    }

    private EditText field(EditText e) {
        e.setGravity(Gravity.CENTER);
        e.setTextSize(17);
        e.setTextColor(FB_TEXT);
        e.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        e.setBackground(rounded(FB_BG, 8));
        e.setPadding(dp(12), dp(8), dp(12), dp(8));
        e.setMinWidth(dp(76));
        return e;
    }

    private EditText number(String value, int ems) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setEms(ems);
        return field(e);
    }

    /** An option row with a Facebook-blue radio circle. */
    private RadioButton radio(int id, String label) {
        RadioButton r = new RadioButton(this);
        r.setId(id);
        r.setText(label);
        r.setTextSize(15);
        r.setTextColor(FB_TEXT);
        r.setButtonTintList(android.content.res.ColorStateList.valueOf(FB_BLUE));
        r.setPadding(dp(6), dp(9), 0, dp(9));
        return r;
    }

    /** A pill "chip" that is still a RadioButton (selected = light blue with a blue outline). */
    private RadioButton chip(int id, String label) {
        RadioButton r = new RadioButton(this);
        r.setId(id);
        r.setText(label);
        r.setTextSize(15);
        r.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        r.setGravity(Gravity.CENTER);
        r.setButtonDrawable(null);
        r.setPadding(dp(10), dp(10), dp(10), dp(10));
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        GradientDrawable on = rounded(FB_LIGHT_BLUE, 20);
        on.setStroke(dp(2), FB_BLUE);
        sl.addState(new int[]{android.R.attr.state_checked}, on);
        sl.addState(new int[]{}, rounded(FB_BG, 20));
        r.setBackground(sl);
        r.setTextColor(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{FB_BLUE, FB_TEXT}));
        return r;
    }

    private void addChip(RadioGroup g, RadioButton r) {
        RadioGroup.LayoutParams lp = new RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(3), 0, dp(3), 0);
        g.addView(r, lp);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout labelRow(String label, View field) {
        LinearLayout r = row();
        r.setPadding(0, dp(6), 0, dp(6));
        r.addView(text(label, 15, FB_TEXT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(field);
        return r;
    }

    private TextView stat(LinearLayout parent, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(4), dp(10), dp(4), dp(10));
        col.setBackground(rounded(FB_BG, 10));
        TextView v = text("—", 18, FB_TEXT, true);
        v.setGravity(Gravity.CENTER);
        col.addView(v);
        TextView l = text(label, 12, GREY, false);
        l.setGravity(Gravity.CENTER);
        col.addView(l);
        lastStatLabel = text("", 11, GREY, false);              // per type: "🎬0 🖼2 📝0"
        lastStatLabel.setGravity(Gravity.CENTER);
        col.addView(lastStatLabel);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(4), 0, dp(4), 0);
        parent.addView(col, lp);
        return v;
    }

    private final TextWatcher onEdit = new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
        public void onTextChanged(CharSequence s, int a, int b, int c) { }
        public void afterTextChanged(Editable e) { if (!building) { readUi(); refreshTimes(); refreshType(); } }
    };

    private TextView headerPill, statToday, statTotal, statNext, scheduleSummary, statTodayTypes, statTotalTypes, lastStatLabel;
    private final java.util.Map<String, android.widget.CheckBox> tickBoxes = new java.util.HashMap<>();
    private final List<TextView> typeTags = new ArrayList<>();

    /** "Settings for 🎬 Reels" — at the top of each card whose settings belong to the chosen type. */
    private TextView typeTag() {
        TextView t = text("", 13, FB_BLUE, true);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        t.setBackground(rounded(FB_LIGHT_BLUE, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(4);
        t.setLayoutParams(lp);
        typeTags.add(t);
        return t;
    }

    private static String typeIcon(String t) {
        return Prefs.IMAGE.equals(t) ? "🖼" : Prefs.TEXT.equals(t) ? "📝" : "🎬";
    }

    /** Puts the chosen type's own settings into the fields (when another type is tapped). */
    private void loadTypeFields() {
        boolean was = building;
        building = true;
        everyEdit.setText(String.valueOf(cfg.every));
        unitGroup.check(cfg.everyHours ? ID_HOURS : ID_MINUTES);
        perDayEdit.setText(String.valueOf(cfg.perDay));
        startEdit.setText(cfg.startTime);
        captionGroup.check(cfg.captionFromTxt ? ID_TXT : ID_NAME);
        afterGroup.check(Prefs.DELETE.equals(cfg.afterPost) ? ID_DELETE : Prefs.KEEP.equals(cfg.afterPost) ? ID_KEEP : ID_MOVE);
        building = was;
    }

    // ---------- the screen ----------

    private void build() {
        try {
            getWindow().setStatusBarColor(FB_BLUE_DARK);
            getWindow().setNavigationBarColor(Color.WHITE);
        } catch (Exception ignored) { }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(FB_BG);

        // Top bar, like Facebook's: wordmark on blue, live status pill on the right
        LinearLayout bar = row();
        bar.setBackgroundColor(FB_BLUE);
        bar.setPadding(dp(16), dp(12), dp(12), dp(12));
        bar.setElevation(dp(3));
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        TextView word = text("Facebook Auto Post", 20, Color.WHITE, true);
        word.setLetterSpacing(-0.01f);
        word.setSingleLine(true);
        word.setEllipsize(android.text.TextUtils.TruncateAt.END);
        brand.addView(word);
        brand.addView(text("by Digital Random  ·  v" + versionName(), 12, Color.argb(220, 255, 255, 255), false));
        bar.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        headerPill = text("", 13, Color.WHITE, true);
        headerPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        headerPill.setBackground(rounded(Color.argb(60, 255, 255, 255), 16));
        bar.addView(headerPill);
        page.addView(bar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(30));
        scroll.addView(root);
        page.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Profile-style hero: gradient cover, round logo, name, three stats
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable hbg = rounded(Color.WHITE, 12);
        hbg.setStroke(dp(1), FB_DIVIDER);
        hero.setBackground(hbg);
        hero.setClipToOutline(true);
        hero.setElevation(dp(1));
        android.widget.FrameLayout cover = new android.widget.FrameLayout(this);
        View grad = new View(this);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.rgb(11, 95, 204), FB_BLUE, Color.rgb(0, 198, 255)});
        gd.setCornerRadii(new float[]{dp(12), dp(12), dp(12), dp(12), 0, 0, 0, 0});
        grad.setBackground(gd);
        cover.addView(grad, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(92)));
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.app_logo);
        logo.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.WHITE);
        logo.setBackground(ring);
        logo.setPadding(dp(2), dp(2), dp(2), dp(2));   // a thin white ring; the round picture fills the circle
        logo.setClipToOutline(true);
        logo.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        logo.setElevation(dp(2));
        android.widget.FrameLayout.LayoutParams llp = new android.widget.FrameLayout.LayoutParams(dp(88), dp(88));
        llp.topMargin = dp(46);
        llp.leftMargin = dp(16);
        cover.addView(logo, llp);
        hero.addView(cover, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(136)));
        LinearLayout hb = new LinearLayout(this);
        hb.setOrientation(LinearLayout.VERTICAL);
        hb.setPadding(dp(16), dp(6), dp(16), dp(14));
        hb.addView(text("Facebook Auto Post", 21, FB_TEXT, true));
        TextView sub = text("Posts your videos, photos and text to Facebook, one at a time, in random order.", 14, GREY, false);
        sub.setPadding(0, dp(2), 0, dp(12));
        hb.addView(sub);
        LinearLayout stats = row();
        statToday = stat(stats, "Posts today");
        statTodayTypes = lastStatLabel;
        statTotal = stat(stats, "Total posts");
        statTotalTypes = lastStatLabel;
        statNext = stat(stats, "Next post");
        hb.addView(stats);
        hero.addView(hb);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(10);
        root.addView(hero, hlp);

        // The profile/Page Facebook is posting as, big (read from Facebook's ☰ Menu when the app opens)
        LinearLayout pn = new LinearLayout(this);
        pn.setOrientation(LinearLayout.VERTICAL);
        pn.setPadding(dp(16), dp(12), dp(16), dp(14));
        GradientDrawable pnbg = rounded(FB_LIGHT_BLUE, 12);
        pnbg.setStroke(dp(2), FB_BLUE);
        pn.setBackground(pnbg);
        pn.addView(text("👤  NOW POSTING AS", 12, FB_BLUE_DARK, true));
        pageNameView = text("", 30, FB_TEXT, true);
        pageNameView.setMaxLines(2);
        pageNameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pageNameView.setPadding(0, dp(2), 0, dp(2));
        pn.addView(pageNameView);
        pageNameInfo = text("", 12, GREY, false);
        pn.addView(pageNameInfo);
        nameModeView = text("", 13, FB_BLUE_DARK, true);
        nameModeView.setPadding(0, dp(8), 0, 0);
        nameModeView.setOnClickListener(v -> {
            String m = Prefs.nameOnOpen(this);
            Prefs.setNameOnOpen(this, "ask".equals(m) ? "always" : "always".equals(m) ? "never" : "ask");
            refreshPageName();
        });
        pn.addView(nameModeView);
        Button readName = fbButton("↻  Read it from Facebook again", BTN_LIGHT);
        readName.setOnClickListener(v -> {
            Poster p = Poster.get();
            if (p == null) { Toast.makeText(this, "First allow the app to operate Facebook (yellow box)", Toast.LENGTH_LONG).show(); return; }
            if (!p.readPageName(true)) Toast.makeText(this, "Busy — try again when the current job is done", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rnp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rnp.topMargin = dp(8);
        pn.addView(readName, rnp);
        LinearLayout.LayoutParams pnp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pnp.bottomMargin = dp(10);
        root.addView(pn, pnp);

        setupBox = new LinearLayout(this);
        setupBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(setupBox);

        // Dashboard: earnings
        LinearLayout dash = section("💰", null, "Earnings", "From your Professional dashboard → Monetization", root);
        earnAmount = text("—", 38, FB_GREEN, true);
        dash.addView(earnAmount);
        earnLabel = text("", 13, GREY, false);
        dash.addView(earnLabel);
        earnChange = text("", 14, FB_GREEN, true);
        earnChange.setPadding(0, dp(3), 0, 0);
        dash.addView(earnChange);
        chart = new ChartView(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120));
        clp.topMargin = dp(8);
        dash.addView(chart, clp);
        earnUpdated = text("", 12, GREY, false);
        dash.addView(earnUpdated);
        todayLine = text("", 14, FB_TEXT, true);
        todayLine.setPadding(dp(12), dp(10), dp(12), dp(10));
        todayLine.setBackground(rounded(FB_BG, 8));
        addFull(dash, todayLine, 10);
        LinearLayout eb = row();
        Button refresh = fbButton("↻  Refresh earnings", BTN_PRIMARY);
        refresh.setOnClickListener(v -> {
            Poster p = Poster.get();
            if (p == null) {
                Toast.makeText(this, "First allow the app to operate Facebook (yellow box)", Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, "Opening Facebook to read your earnings…", Toast.LENGTH_SHORT).show();
            p.refreshEarnings();
        });
        Button link = fbButton("🔗  Earnings link", BTN_SECONDARY);
        link.setOnClickListener(v -> editLink());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half.rightMargin = dp(8);
        eb.addView(refresh, half);
        eb.addView(link, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        addFull(dash, eb, 12);
        TextView eh = text("Refresh opens Facebook → ☰ Menu → Creator / Professional Dashboard → Monetization by itself (about 30–60 s). "
                + "It also updates every 6 hours after a reel, and whenever you open your earnings in Facebook.", 12, GREY, false);
        eh.setPadding(0, dp(8), 0, 0);
        dash.addView(eh);

        // 1. What to post + folder
        LinearLayout f = section("📂", "1", "What to post", "Tick what the schedule posts — each type on its own schedule", root);
        LinearLayout ticks = new LinearLayout(this);
        ticks.setOrientation(LinearLayout.VERTICAL);
        ticks.setPadding(dp(12), dp(6), dp(12), dp(6));
        ticks.setBackground(rounded(FB_BG, 10));
        for (String t : Prefs.TYPES) {
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(typeIcon(t) + "  " + (Prefs.REEL.equals(t) ? "Videos (Reels)" : Prefs.IMAGE.equals(t) ? "Images (Photos)" : "Text"));
            cb.setTextSize(16);
            cb.setTextColor(FB_TEXT);
            cb.setChecked(cfg.ofType(t).enabled);
            cb.setOnCheckedChangeListener((b, on) -> {
                if (building) return;
                readUi();
                cfg.types.get(t).enabled = on;
                if (t.equals(cfg.type)) cfg.enabled = on;
                Prefs.save(this, cfg);
                Scheduler.reschedule(this);
                refreshAll();
            });
            ticks.addView(cb);
            tickBoxes.put(t, cb);
        }
        addFull(f, ticks, 6);
        TextView pickHint = text("Tap a type to see and change its folder, schedule, caption and after posting:", 13, GREY, false);
        pickHint.setPadding(0, dp(10), 0, 0);
        f.addView(pickHint);
        typeGroup = new RadioGroup(this);
        typeGroup.setOrientation(LinearLayout.HORIZONTAL);
        addChip(typeGroup, chip(ID_REEL, "🎬 Reels"));
        addChip(typeGroup, chip(ID_IMAGE, "🖼 Photos"));
        addChip(typeGroup, chip(ID_TEXT, "📝 Text"));
        typeGroup.check(Prefs.IMAGE.equals(cfg.type) ? ID_IMAGE : Prefs.TEXT.equals(cfg.type) ? ID_TEXT : ID_REEL);
        typeGroup.setOnCheckedChangeListener((g, id) -> {
            if (building) return;
            readUi();                                          // keep the settings of the type we leave
            cfg.setType(id == ID_IMAGE ? Prefs.IMAGE : id == ID_TEXT ? Prefs.TEXT : Prefs.REEL);
            loadTypeFields();                                  // show the settings of the type we open
            Prefs.save(this, cfg);
            Scheduler.reschedule(this);
            refreshAll();
        });
        addFull(f, typeGroup, 4);
        scheduleSummary = text("", 13, BLUE, true);
        scheduleSummary.setPadding(dp(12), dp(8), dp(12), dp(8));
        scheduleSummary.setBackground(rounded(FB_LIGHT_BLUE, 8));
        addFull(f, scheduleSummary, 4);
        LinearLayout folderBox = new LinearLayout(this);
        folderBox.setOrientation(LinearLayout.VERTICAL);
        folderBox.setPadding(dp(12), dp(10), dp(12), dp(12));
        folderBox.setBackground(rounded(FB_BG, 10));
        folderTitle = text("", 13, GREY, true);
        folderBox.addView(folderTitle);
        folderName = text("", 16, FB_TEXT, true);
        folderName.setPadding(0, dp(2), 0, 0);
        folderBox.addView(folderName);
        folderInfo = text("", 13, GREY, false);
        folderBox.addView(folderInfo);
        addFull(f, folderBox, 12);
        Button choose = fbButton("📁  Choose folder", BTN_LIGHT);
        choose.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK_FOLDER);
        });
        addFull(f, choose, 10);

        // 1b. Where posts go: always the profile/Page open in Facebook (no scanning, no switching)
        LinearLayout pg = section("👤", null, "Posts go to", "The profile or Page open in Facebook", root);
        TextView where = text("📍  Every post goes to the profile or Page that Facebook is using at that moment "
                + "(the one with ✓ in its ⌄ profile switcher). The app never switches profiles.\n\n"
                + "To post as a Page: open Facebook, switch to that Page yourself, and leave it there.",
                13, FB_TEXT, false);
        where.setPadding(dp(12), dp(10), dp(12), dp(10));
        where.setBackground(rounded(FB_LIGHT_BLUE, 10));
        addFull(pg, where, 4);

        // 2. When
        LinearLayout w = section("⏰", "2", "When to post", "The daily schedule of this type", root);
        w.addView(typeTag());
        everyEdit = number(String.valueOf(cfg.every), 3);
        w.addView(labelRow("Post 1 every", everyEdit));
        unitGroup = new RadioGroup(this);
        unitGroup.setOrientation(LinearLayout.HORIZONTAL);
        addChip(unitGroup, chip(ID_HOURS, "hours"));
        addChip(unitGroup, chip(ID_MINUTES, "minutes"));
        unitGroup.check(cfg.everyHours ? ID_HOURS : ID_MINUTES);
        unitGroup.setOnCheckedChangeListener((g, id) -> { if (!building) { readUi(); refreshTimes(); } });
        addFull(w, unitGroup, 2);
        perDayEdit = number(String.valueOf(cfg.perDay), 3);
        View r2 = labelRow("Posts per day", perDayEdit);
        addFull(w, r2, 8);
        startEdit = new EditText(this);
        startEdit.setText(cfg.startTime);
        startEdit.setEms(4);
        startEdit.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        field(startEdit);
        w.addView(labelRow("Start each day at", startEdit));
        timesLine = text("", 13, BLUE, true);
        timesLine.setPadding(dp(12), dp(10), dp(12), dp(10));
        timesLine.setBackground(rounded(FB_LIGHT_BLUE, 8));
        addFull(w, timesLine, 8);
        everyEdit.addTextChangedListener(onEdit);
        perDayEdit.addTextChangedListener(onEdit);
        startEdit.addTextChangedListener(onEdit);

        // 3. Caption (reels & photos)
        LinearLayout cap = section("✏️", "3", "Caption", "What is written above your post", root);
        cap.addView(typeTag());
        captionCard = cap;
        captionGroup = new RadioGroup(this);
        captionGroup.addView(radio(ID_TXT, "From a .txt file with the same name\n(uses the file name if there is none)"));
        captionGroup.addView(radio(ID_NAME, "The file name"));
        captionGroup.check(cfg.captionFromTxt ? ID_TXT : ID_NAME);
        captionGroup.setOnCheckedChangeListener((g, id) -> { if (!building) readUi(); });
        cap.addView(captionGroup);
        captionHint = text("", 12, GREY, false);
        cap.addView(captionHint);
        cap.addView(text("A number at the start like \"0123.\" or \"0124-\" is removed automatically.", 12, GREY, false));

        // 3. Text background (text posts)
        bgCard = section("🎨", "3", "Text background", "Coloured backgrounds for text posts", root);
        bgGroup = new RadioGroup(this);
        bgGroup.addView(radio(ID_BG_RANDOM, "Random — a different colour each time"));
        LinearLayout numRow = row();
        bgGroup.addView(radio(ID_BG_NUMBER, "Always background number"));
        bgGroup.addView(radio(ID_BG_OFF, "None (plain text)"));
        bgGroup.check(Prefs.BG_OFF.equals(cfg.textBg) ? ID_BG_OFF : Prefs.BG_NUMBER.equals(cfg.textBg) ? ID_BG_NUMBER : ID_BG_RANDOM);
        bgGroup.setOnCheckedChangeListener((g, id) -> { if (!building) { readUi(); refreshBg(); } });
        bgCard.addView(bgGroup);
        numRow.setPadding(0, dp(4), 0, dp(6));
        numRow.addView(text("Number ", 15, FB_TEXT, false));
        bgNumberEdit = number(String.valueOf(cfg.bgNumber), 3);
        bgNumberEdit.addTextChangedListener(onEdit);
        numRow.addView(bgNumberEdit);
        numRow.addView(text("  (1 = Facebook's first colour)", 12, GREY, false));
        bgCard.addView(numRow);
        bgCard.addView(text("Each .txt file in the folder is one post. Facebook only allows coloured backgrounds "
                + "for short texts (about 130 characters); longer texts are posted plain.", 12, GREY, false));

        // 4. After posting
        LinearLayout after = section("📦", "4", "After posting", "What happens to a file once it's on Facebook", root);
        after.addView(typeTag());
        afterGroup = new RadioGroup(this);
        afterGroup.addView(radio(ID_MOVE, "Move it to a \"Posted\" folder"));
        afterGroup.addView(radio(ID_DELETE, "Delete it"));
        afterGroup.addView(radio(ID_KEEP, "Keep it (start over when all are posted)"));
        afterGroup.check(Prefs.DELETE.equals(cfg.afterPost) ? ID_DELETE : Prefs.KEEP.equals(cfg.afterPost) ? ID_KEEP : ID_MOVE);
        afterGroup.setOnCheckedChangeListener((g, id) -> {
            if (building) return;
            if (id == ID_DELETE && !Prefs.DELETE.equals(cfg.afterPost)) {
                new AlertDialog.Builder(this)
                        .setTitle("Delete videos after posting?")
                        .setMessage("Each video (and its .txt) will be deleted from your phone after it is posted. This can't be undone.")
                        .setPositiveButton("Yes, delete", (d, x) -> { readUi(); refreshFolder(); })
                        .setNegativeButton("Cancel", (d, x) -> afterGroup.check(Prefs.KEEP.equals(cfg.afterPost) ? ID_KEEP : ID_MOVE))
                        .setCancelable(false).show();
            } else {
                readUi();
                refreshFolder();
            }
        });
        after.addView(afterGroup);
        permWarn = text("", 13, RED, false);
        after.addView(permWarn);
        after.addView(text("The .txt caption file goes with its video.", 12, GREY, false));
        TextView lockNote = text("🔒  The phone is locked automatically after every post (scheduled or Post now), "
                + "even when it was already on.", 13, FB_TEXT, false);
        lockNote.setPadding(dp(12), dp(10), dp(12), dp(10));
        lockNote.setBackground(rounded(FB_BG, 8));
        addFull(after, lockNote, 10);

        // Control centre: Start / Stop + Post now
        LinearLayout ctl = section("🚀", null, "Control centre", "Start the daily schedule, or post one right now", root);
        startBtn = new Button(this);
        startBtn.setAllCaps(false);
        startBtn.setTextSize(19);
        startBtn.setTextColor(Color.WHITE);
        startBtn.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        startBtn.setStateListAnimator(null);
        startBtn.setOnClickListener(v -> toggle());
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        big.topMargin = dp(4);
        ctl.addView(startBtn, big);
        statusLine = text("", 14, FB_TEXT, true);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setPadding(0, dp(10), 0, dp(2));
        ctl.addView(statusLine);
        nowLine = text("", 13, BLUE, false);
        nowLine.setGravity(Gravity.CENTER);
        nowLine.setPadding(dp(10), dp(6), dp(10), dp(6));
        nowLine.setBackground(rounded(FB_LIGHT_BLUE, 8));
        addFull(ctl, nowLine, 6);
        Button now = new Button(this);
        nowBtn = now;
        now.setAllCaps(false);
        now.setText("📤  POST 1 NOW");
        now.setTextSize(17);
        now.setTextColor(Color.WHITE);
        now.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        now.setStateListAnimator(null);
        GradientDrawable nb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{FB_BLUE, Color.rgb(0, 140, 255)});
        nb.setCornerRadius(dp(28));
        now.setBackground(ripple(nb));
        now.setOnClickListener(v -> postNow());
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        tp.topMargin = dp(12);
        ctl.addView(now, tp);
        TextView nowHint = text("Posts one random item from your folder right now. Works with START or STOP, "
                + "and doesn't change the schedule or its daily count.", 12, GREY, false);
        nowHint.setGravity(Gravity.CENTER);
        nowHint.setPadding(dp(8), dp(6), dp(8), 0);
        ctl.addView(nowHint);
        Button stopAll = new Button(this);
        stopAll.setAllCaps(false);
        stopAll.setText("⏹  STOP ALL JOBS");
        stopAll.setTextSize(17);
        stopAll.setTextColor(Color.WHITE);
        stopAll.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        stopAll.setStateListAnimator(null);
        GradientDrawable sb = rounded(FB_RED, 28);
        stopAll.setBackground(ripple(sb));
        stopAll.setOnClickListener(v -> confirmStopAll());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        sp.topMargin = dp(14);
        ctl.addView(stopAll, sp);
        TextView stopHint = text("Stops everything right away: the post in progress, earnings checks "
                + "and the daily schedule. Press START to turn the schedule back on.", 12, GREY, false);
        stopHint.setGravity(Gravity.CENTER);
        stopHint.setPadding(dp(8), dp(6), dp(8), 0);
        ctl.addView(stopHint);

        // Recent
        // 📣 Reports by Telegram & email
        LinearLayout rep = section("📣", null, "Reports", "Telegram & email: after each post, daily report, alerts", root);
        reportsLine = text("", 13, FB_TEXT, false);
        reportsLine.setPadding(0, dp(4), 0, dp(4));
        rep.addView(reportsLine);
        Button openReports = fbButton("📣  Set up reports (Telegram & email)", BTN_PRIMARY);
        openReports.setOnClickListener(v -> startActivity(new Intent(this, ReportsActivity.class)));
        addFull(rep, openReports, 8);

        LinearLayout rec = section("🔔", null, "Recent posts", "Your latest activity", root);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        rec.addView(recentBox);

        // Details (log + advanced), collapsed
        TextView more = text("⚙️  Details & advanced   ▸", 15, FB_TEXT, true);
        more.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable mb = rounded(Color.WHITE, 12);
        mb.setStroke(dp(1), FB_DIVIDER);
        more.setBackground(ripple(mb));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.bottomMargin = dp(10);
        root.addView(more, mlp);
        advancedBox = new LinearLayout(this);
        advancedBox.setOrientation(LinearLayout.VERTICAL);
        advancedBox.setVisibility(View.GONE);
        root.addView(advancedBox);
        more.setOnClickListener(v -> {
            boolean show = advancedBox.getVisibility() != View.VISIBLE;
            advancedBox.setVisibility(show ? View.VISIBLE : View.GONE);
            more.setText(show ? "⚙️  Details & advanced   ▾" : "⚙️  Details & advanced   ▸");
        });
        LinearLayout adv = card(null, advancedBox);
        adv.addView(text("Facebook App ID (optional)", 14, FB_TEXT, true));
        adv.addView(text("Only if Facebook asks for it when sharing to Reels. Leave empty otherwise.", 12, GREY, false));
        appIdEdit = new EditText(this);
        appIdEdit.setText(cfg.appId);
        appIdEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        appIdEdit.addTextChangedListener(onEdit);
        field(appIdEdit);
        appIdEdit.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        addFull(adv, appIdEdit, 8);
        Button notifBtn = fbButton("🔔  Notification access (Facebook upload status)", BTN_SECONDARY);
        notifBtn.setOnClickListener(v -> openNotificationSettings());
        addFull(adv, notifBtn, 10);
        Button battery = fbButton("🔋  Let it run in the background (battery)", BTN_SECONDARY);
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        addFull(adv, battery, 10);
        LinearLayout logCard = card("📜 Log", advancedBox);
        logView = text("", 11, Color.rgb(40, 40, 40), false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(10), dp(10), dp(10), dp(10));
        logView.setBackground(rounded(FB_BG, 8));
        logCard.addView(logView);
        Button copyLog = fbButton("📋  Copy the whole log", BTN_LIGHT);
        copyLog.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("FB Auto log", String.join("\n", Poster.log())));
            Toast.makeText(this, "Log copied — paste it in the chat", Toast.LENGTH_SHORT).show();
        });
        addFull(logCard, copyLog, 8);

        setContentView(page);
    }

    // ---------- reading & saving ----------

    private static int num(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception x) {
            return def;
        }
    }

    private void readUi() {
        cfg.every = Math.max(1, num(everyEdit, 1));
        cfg.everyHours = unitGroup.getCheckedRadioButtonId() == ID_HOURS;
        cfg.perDay = Math.max(1, num(perDayEdit, 1));
        cfg.startTime = startEdit.getText().toString().trim();
        cfg.captionFromTxt = captionGroup.getCheckedRadioButtonId() == ID_TXT;
        int bg = bgGroup.getCheckedRadioButtonId();
        cfg.textBg = bg == ID_BG_OFF ? Prefs.BG_OFF : bg == ID_BG_NUMBER ? Prefs.BG_NUMBER : Prefs.BG_RANDOM;
        cfg.bgNumber = Math.max(1, num(bgNumberEdit, 1));
        int a = afterGroup.getCheckedRadioButtonId();
        cfg.afterPost = a == ID_DELETE ? Prefs.DELETE : a == ID_KEEP ? Prefs.KEEP : Prefs.MOVE;
        cfg.appId = appIdEdit.getText().toString().trim();
        android.widget.CheckBox tb = tickBoxes.get(cfg.type);
        if (tb != null) cfg.enabled = tb.isChecked();
    }

    private void save() {
        readUi();
        Prefs.save(this, cfg);
        Scheduler.reschedule(this);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        if (!tree.toString().equals(cfg.folder)) Prefs.setPostedNames(this, new java.util.HashSet<>());
        cfg.folder = tree.toString();
        save();
        refreshAll();
    }

    // ---------- actions ----------

    private boolean ready(boolean forStart) {
        if (!basicsReady()) return false;
        return folderReady();
    }

    /** The app may operate Facebook, and Facebook is installed. */
    private boolean basicsReady() {
        if (!Poster.isOn()) {
            Toast.makeText(this, "First allow the app to operate Facebook (the yellow box at the top)", Toast.LENGTH_LONG).show();
            return false;
        }
        if (getPackageManager().getLaunchIntentForPackage(Poster.FB) == null) {
            Toast.makeText(this, "Facebook is not installed — get it from the Play Store", Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    /** The type shown has a folder with something to post (for Post now). */
    private boolean folderReady() {
        if (cfg.folder.isEmpty()) {
            Toast.makeText(this, "Choose your folder first (step 1)", Toast.LENGTH_LONG).show();
            return false;
        }
        if (Folder.scan(this, cfg).isEmpty()) {
            Toast.makeText(this, "There is nothing to post in that folder (" + typeWords()[1] + ")", Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    /** START: every type switched on needs a folder with something in it and a valid start time. */
    private boolean readyToStart() {
        List<String> on = cfg.scheduledTypes();
        if (on.isEmpty()) {
            Toast.makeText(this, "Tick at least one of Videos, Images or Text (step 1) and choose its folder",
                    Toast.LENGTH_LONG).show();
            return false;
        }
        for (String t : on) {
            Prefs.Config kt = cfg.ofType(t);
            if (Folder.scan(this, kt).isEmpty()) {
                Toast.makeText(this, "There is nothing to post in the " + Prefs.typeName(t) + " folder",
                        Toast.LENGTH_LONG).show();
                return false;
            }
            if (Prefs.slots(kt).isEmpty()) {
                Toast.makeText(this, "Check the start time of " + Prefs.typeName(t) + ", e.g. 08:00", Toast.LENGTH_LONG).show();
                return false;
            }
        }
        return true;
    }

    private void toggle() {
        readUi();
        if (cfg.running) {
            cfg.running = false;
            Poster p = Poster.get();
            if (p != null) p.stop();
            save();
            Toast.makeText(this, "Stopped", Toast.LENGTH_SHORT).show();
        } else {
            if (!basicsReady() || !readyToStart()) return;
            cfg.running = true;
            save();
            String[] t = new String[1];
            Calendar n = Scheduler.nextAny(this, cfg, t);
            Toast.makeText(this, "Started! First post at " + (n == null ? "?" : Prefs.hhmm(n.get(Calendar.HOUR_OF_DAY) * 60
                    + n.get(Calendar.MINUTE)) + " (" + Prefs.typeName(t[0]) + ")"), Toast.LENGTH_LONG).show();
        }
        refreshAll();
    }

    private void confirmStopAll() {
        new AlertDialog.Builder(this)
                .setTitle("Stop all jobs?")
                .setMessage("This stops right away:\n\n"
                        + "• the post being made now (if Share wasn't tapped yet, the item can be posted again later)\n"
                        + "• earnings checks\n"
                        + "• the daily schedule (no more posts until you press START)\n\n"
                        + "Files already posted are still moved or deleted as you chose.")
                .setPositiveButton("Stop all", (d, w) -> stopAllJobs())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void stopAllJobs() {
        readUi();
        cfg.running = false;
        Prefs.save(this, cfg);
        Scheduler.cancelAll(this);
        Poster p = Poster.get();
        if (p != null) p.stopAll();
        else Poster.logLine("⏹ All jobs stopped (schedule off)");
        Toast.makeText(this, "All jobs stopped — schedule is off", Toast.LENGTH_LONG).show();
        refreshAll();
    }

    private void postNow() {
        save();
        if (!ready(false)) return;
        Poster p = Poster.get();
        if (p != null && p.postNext("Post now")) {
            Toast.makeText(this, "Posting a random video now… (doesn't change the schedule)", Toast.LENGTH_LONG).show();
        } else if (p != null) {
            Toast.makeText(this, "Already posting — please wait", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- showing state ----------

    /** {singular, plural, button word} for the chosen type. */
    private String[] typeWords() {
        if (Prefs.IMAGE.equals(cfg.type)) return new String[]{"photo", "photos", "PHOTO"};
        if (Prefs.TEXT.equals(cfg.type)) return new String[]{"text", "texts", "TEXT"};
        return new String[]{"video", "videos", "REEL"};
    }

    private void refreshType() {
        if (folderTitle == null) return;
        boolean text = Prefs.TEXT.equals(cfg.type);
        folderTitle.setText("📁 " + (text ? "Text folder (.txt files)" : Prefs.IMAGE.equals(cfg.type) ? "Photo folder" : "Video folder"));
        captionCard.setVisibility(text ? View.GONE : View.VISIBLE);
        bgCard.setVisibility(text ? View.VISIBLE : View.GONE);
        captionHint.setText(Prefs.IMAGE.equals(cfg.type) ? "e.g. beach01.jpg + beach01.txt → the text in beach01.txt"
                : "e.g. clip01.mp4 + clip01.txt → the text in clip01.txt");
        nowBtn.setText("📤  POST 1 " + typeWords()[2] + " NOW");
        String tn = typeIcon(cfg.type) + " " + Prefs.typeName(cfg.type);
        for (TextView t : typeTags) t.setText("Settings for " + tn);
        if (scheduleSummary != null) {
            cfg.store();
            StringBuilder sb = new StringBuilder();
            for (String t : Prefs.TYPES) {
                Prefs.TypeCfg x = cfg.types.get(t);
                if (!x.enabled) continue;
                if (sb.length() > 0) sb.append("\n");
                sb.append(typeIcon(t)).append(" ").append(Prefs.typeName(t)).append(": ");
                if (x.folder.isEmpty()) sb.append("no folder yet");
                else sb.append(x.perDay).append(" a day, every ").append(x.every).append(x.everyHours ? " h" : " min")
                        .append(", from ").append(x.startTime);
            }
            scheduleSummary.setText(sb.length() == 0 ? "Nothing is ticked — tick Videos, Images or Text above"
                    : "On the schedule:\n" + sb);
        }
        refreshBg();
    }

    private void refreshBg() {
        if (bgNumberEdit != null) bgNumberEdit.setEnabled(bgGroup.getCheckedRadioButtonId() == ID_BG_NUMBER);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void refreshReports() {
        if (reportsLine == null) return;
        Reports.Settings k = Reports.Settings.load(this);
        if (!k.tgOn && !k.mailOn) {
            reportsLine.setText("Off. Get a message on Telegram or by email after every post, when something fails, "
                    + "and a full report every day.");
            reportsLine.setTextColor(GREY);
            return;
        }
        int w = Reports.waiting(this);
        reportsLine.setText((k.tgOn ? "✈️ Telegram " + (Reports.lastOk(this, "tg") ? "✅" : "❌") + "   " : "")
                + (k.mailOn ? "✉️ Email " + (Reports.lastOk(this, "mail") ? "✅" : "❌") + "   " : "")
                + (w > 0 ? "· " + w + " waiting" : "") + "\n" + Reports.nextDailyText(this));
        reportsLine.setTextColor(Reports.lastOk(this, "tg") && Reports.lastOk(this, "mail") ? FB_TEXT : FB_RED);
    }

    private void refreshPageName() {
        refreshReports();
        if (pageNameView == null) return;
        String n = Prefs.pageName(this);
        long at = Prefs.pageNameAt(this);
        Poster p = Poster.get();
        boolean reading = p != null && p.isBusy() && p.status().startsWith("Reading which profile");
        pageNameView.setText(n.isEmpty() ? (reading ? "Reading…" : "Not read yet") : n);
        if (!Poster.isOn()) {
            pageNameInfo.setText("⚠️ Accessibility is off for FB Auto, so it can't read Facebook. After every update: "
                    + "Settings → Accessibility → FB Auto → switch OFF and ON.");
            pageNameInfo.setTextColor(FB_RED);
            String m0 = Prefs.nameOnOpen(this);
            nameModeView.setText("When FB Auto opens: " + ("always".equals(m0) ? "read it automatically"
                    : "never".equals(m0) ? "don't read it" : "ask me") + "  ▸ tap to change");
            return;
        }
        pageNameInfo.setTextColor(GREY);
        pageNameView.setTextColor(n.isEmpty() ? GREY : FB_TEXT);
        pageNameInfo.setText(reading ? "Reading it from Facebook's ☰ Menu…"
                : at == 0 ? "Read from Facebook's ☰ Menu when the app opens (Accessibility must be on)."
                : "Read from Facebook " + android.text.format.DateUtils.getRelativeTimeSpanString(at,
                        System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS)
                        + ". Every post goes to this profile/Page.");
        String m = Prefs.nameOnOpen(this);
        nameModeView.setText("When FB Auto opens: " + ("always".equals(m) ? "read it automatically"
                : "never".equals(m) ? "don't read it" : "ask me") + "  ▸ tap to change");
    }

    private void refreshAll() {
        refreshPageName();
        refreshType();
        refreshEarnings();
        refreshSetup();
        refreshFolder();
        refreshTimes();
        refreshStatus();
        refreshRecent();
    }

    /**
     * Android has no pop-up for notification access: an app can only open the Settings switch. So the app asks
     * here, with a dialog, and opens FB Auto's own switch (Android 11+) or the list of apps.
     */
    private void askNotificationAccess() {
        new AlertDialog.Builder(this)
                .setTitle("🔔 Allow FB Auto to see upload progress")
                .setMessage("FB Auto follows Facebook's \"Uploading… / Posted / Couldn't post\" notifications to know "
                        + "when a post has really finished, and to press Retry once if an upload fails.\n\n"
                        + "Android only allows this from Settings: on the next screen switch FB Auto ON.\n\n"
                        + "Switch greyed out? Phone Settings → Apps → Facebook Auto Post → ⋮ → Allow restricted "
                        + "settings, then try again.")
                .setPositiveButton("Open settings", (d, w) -> openNotificationSettings())
                .setNegativeButton("Later", (d, w) -> nameOnOpen())
                .show();
    }

    private void openNotificationSettings() {
        Toast.makeText(this, "Find \"FB Auto\" and switch it ON", Toast.LENGTH_LONG).show();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
                i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new android.content.ComponentName(this, Uploads.class).flattenToString());
                startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    /** Allowed in Settings, but Android hasn't started the watcher (happens after an update): ask it to. */
    private void rebindUploadsIfNeeded() {
        if (Uploads.isConnected() || !notificationAllowedInSettings()) return;
        try {
            android.service.notification.NotificationListenerService.requestRebind(
                    new android.content.ComponentName(this, Uploads.class));
        } catch (Exception ignored) {
        }
    }

    /** This exact upload watcher (not just this package: an older FB Auto's grant can stay listed). */
    private boolean notificationAllowedInSettings() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null) return false;
        android.content.ComponentName me = new android.content.ComponentName(this, Uploads.class);
        for (String part : flat.split(":")) {
            if (me.equals(android.content.ComponentName.unflattenFromString(part))) return true;
        }
        return false;
    }

    /** An older FB Auto's notification access is still listed, but not for this version's watcher. */
    private boolean staleNotificationGrant() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(getPackageName() + "/") && !notificationAllowedInSettings();
    }

    private boolean notificationAccess() {
        return Uploads.isConnected() || notificationAllowedInSettings();
    }

    private void refreshSetup() {
        setupBox.removeAllViews();
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isDeviceSecure()) {
            LinearLayout w = card("🔒 Your phone has a PIN / pattern / fingerprint lock", setupBox);
            GradientDrawable wb = rounded(Color.rgb(255, 235, 238), 12);
            wb.setStroke(dp(1), Color.rgb(244, 160, 170));
            w.setBackground(wb);
            w.addView(text("Android doesn't let any app unlock it, so scheduled reels can't post while the phone is locked. "
                    + "Set Screen lock to Swipe or None, and the app will wake the screen, unlock it and post by itself.", 13, Color.BLACK, false));
            Button b = fbButton("Open screen lock settings", BTN_SECONDARY);
            b.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            });
            addFull(w, b, 10);
        }
        boolean acc = Poster.isOn(), notif = notificationAccess();
        if (acc && notif) {
            // Always visible: what the app is allowed to do
            boolean running = Uploads.isConnected();
            TextView ok = text("✅ Operates Facebook   ·   " + (running ? "✅ Sees upload progress"
                    : "⚠️ Upload tracking allowed but not running — switch FB Auto OFF and ON in Notification access"),
                    12, running ? Color.rgb(30, 110, 40) : Color.rgb(150, 90, 0), true);
            ok.setPadding(dp(12), dp(8), dp(12), dp(8));
            ok.setBackground(rounded(running ? Color.rgb(232, 245, 233) : Color.rgb(255, 248, 225), 10));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.bottomMargin = dp(6);
            setupBox.addView(ok, olp);
            Button nb = fbButton(running ? "🔔  Notification access settings" : "🔔  Fix notification access (upload status)",
                    running ? BTN_LIGHT : BTN_PRIMARY);
            nb.setOnClickListener(v -> openNotificationSettings());
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = dp(10);
            setupBox.addView(nb, nlp);
            return;
        }
        LinearLayout c = card("⚠️ First, allow the app", setupBox);
        GradientDrawable cb = rounded(Color.rgb(255, 248, 225), 12);
        cb.setStroke(dp(1), Color.rgb(255, 204, 128));
        c.setBackground(cb);
        if (!acc) {
            Button b = fbButton("①  Allow it to operate Facebook", BTN_PRIMARY);
            b.setOnClickListener(v -> {
                Toast.makeText(this, "Find \"FB Auto\" and switch it ON", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            });
            addFull(c, b, 8);
        }
        if (!notif) {
            Button b = fbButton("②  Allow it to see upload progress (notifications)", BTN_PRIMARY);
            b.setOnClickListener(v -> openNotificationSettings());
            addFull(c, b, 8);
            TextView why = text((staleNotificationGrant()
                    ? "An older FB Auto's notification access is still switched on, but not for this version. "
                    + "In the screen that opens, switch FB Auto OFF and then ON again. "
                    : "Needed to follow Facebook's upload notifications (Uploading… / Posted / Retry). ")
                    + "Android has no pop-up for this — switch FB Auto ON in the screen that opens.", 12, GREY, false);
            why.setPadding(0, dp(4), 0, 0);
            c.addView(why);
        }
        TextView rs = text("Switch greyed out? Phone Settings → Apps → Facebook Auto Post → ⋮ → Allow restricted settings.", 12, GREY, false);
        rs.setPadding(0, dp(8), 0, 0);
        c.addView(rs);
    }

    private void refreshFolder() {
        if (cfg.folder.isEmpty()) {
            folderName.setText("No folder chosen yet");
            folderInfo.setText(Prefs.TEXT.equals(cfg.type) ? "Put your texts in one folder — one .txt file per post."
                    : "Put your " + typeWords()[1] + " (and optional .txt captions) in one folder.");
        } else {
            String shown = cfg.folder.startsWith("/") ? cfg.folder : Uri.decode(Uri.parse(cfg.folder).getLastPathSegment());
            folderName.setText("📁 " + shown);
            List<Folder.Video> all = Folder.scan(this, cfg);
            int left = Folder.waiting(this, all).size();
            int withTxt = 0;
            for (Folder.Video v : all) if (!v.txtUri.isEmpty()) withTxt++;
            folderInfo.setText(Prefs.TEXT.equals(cfg.type)
                    ? left + " texts waiting · " + all.size() + " .txt files in folder"
                    : left + " " + typeWords()[1] + " waiting · " + all.size() + " in folder · " + withTxt + " with .txt caption");
        }
        boolean needWrite = !Prefs.KEEP.equals(cfg.afterPost) && !cfg.folder.isEmpty() && !Folder.canChange(this, cfg.folder);
        permWarn.setText(needWrite ? "⚠️ Tap \"Choose folder\" again and pick the same folder to allow moving/deleting." : "");
        permWarn.setVisibility(needWrite ? View.VISIBLE : View.GONE);
    }

    private void refreshTimes() {
        List<Integer> s = Prefs.slots(cfg);
        if (s.isEmpty()) {
            timesLine.setText("⚠️ Enter a start time like 08:00");
            timesLine.setTextColor(RED);
            return;
        }
        StringBuilder sb = new StringBuilder("Every day at: ");
        for (int i = 0; i < s.size(); i++) {
            if (i == 8 && s.size() > 9) {
                sb.append(" … ").append(Prefs.hhmm(s.get(s.size() - 1)));
                break;
            }
            sb.append(i == 0 ? "" : ", ").append(Prefs.hhmm(s.get(i)));
        }
        if (s.size() < cfg.perDay) sb.append("\n(only ").append(s.size()).append(" fit before midnight)");
        timesLine.setText(sb.toString());
        timesLine.setTextColor(s.size() < cfg.perDay ? Color.rgb(176, 96, 0) : BLUE);
    }

    private void refreshStatus() {
        if (startBtn == null) return;
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, cfg.running
                ? new int[]{FB_RED, Color.rgb(255, 82, 82)} : new int[]{FB_GREEN, Color.rgb(54, 164, 32)});
        bg.setCornerRadius(dp(28));
        startBtn.setBackground(ripple(bg));
        startBtn.setText(cfg.running ? "■  STOP" : "▶  START");
        int today = Prefs.scheduledToday(this), quota = 0;
        for (String t : cfg.scheduledTypes()) quota += cfg.types.get(t).perDay;
        String[] nt = new String[1];
        Calendar n = cfg.running ? Scheduler.nextAny(this, cfg, nt) : null;
        if (cfg.running) {
            String when = n == null ? "—" : Prefs.hhmm(n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE))
                    + (n.get(Calendar.DAY_OF_YEAR) != Calendar.getInstance().get(Calendar.DAY_OF_YEAR) ? " tomorrow" : "");
            StringBuilder per = new StringBuilder();          // "🖼 2/2 · 🎬 1/3" — each ticked type on its own
            for (String t : cfg.scheduledTypes()) {
                if (per.length() > 0) per.append(" · ");
                per.append(Prefs.typeEmoji(t)).append(' ').append(Prefs.scheduledToday(this, t)).append('/')
                        .append(cfg.types.get(t).perDay);
            }
            statusLine.setText(today >= quota
                    ? "✅ Schedule done for today: " + per + " posted"
                    : "▶ Running · next: " + (nt[0] == null ? "" : Prefs.typeName(nt[0]) + " at ") + when
                    + " · scheduled today " + per);
            statusLine.setTextColor(GREEN);
        } else {
            statusLine.setText("⏸ Schedule stopped · posted today: " + Prefs.perType(this, false));
            statusLine.setTextColor(GREY);
        }
        Poster p = Poster.get();
        String now = p == null ? "" : p.status();
        if (headerPill != null) {
            boolean busy = p != null && p.isBusy();
            headerPill.setText(busy ? "⚡ Working" : cfg.running ? "● Running" : "⏸ Paused");
            statToday.setText(String.valueOf(Prefs.postedToday(this)));
            statTotal.setText(String.valueOf(Prefs.total(this)));
            statTodayTypes.setText(Prefs.perType(this, false).replace("  ·  ", " "));
            statTotalTypes.setText(Prefs.perType(this, true).replace("  ·  ", " "));
            Calendar nx = n;
            statNext.setText(nx == null ? "—" : Prefs.hhmm(nx.get(Calendar.HOUR_OF_DAY) * 60 + nx.get(Calendar.MINUTE)));
        }
        nowLine.setText(now);
        nowLine.setVisibility(now.isEmpty() ? View.GONE : View.VISIBLE);
        if (advancedBox.getVisibility() == View.VISIBLE) {
            StringBuilder sb = new StringBuilder();
            List<String> l = Poster.log();
            for (int i = Math.max(0, l.size() - 80); i < l.size(); i++) sb.append(l.get(i)).append('\n');
            logView.setText(sb.length() == 0 ? "(empty)" : sb.toString());
        }
    }

    private void refreshEarnings() {
        if (earnAmount == null) return;
        List<Earnings.Earning> list = Earnings.earnings(this);
        chart.setData(list);
        int all = Prefs.postedToday(this), sched = Prefs.scheduledToday(this);
        todayLine.setText("📊 Today: " + Prefs.perType(this, false)
                + (all > sched ? "   (" + (all - sched) + " by Post now)" : "")
                + "\n📈 Total: " + Prefs.perType(this, true));
        if (list.isEmpty()) {
            earnAmount.setText("—");
            earnLabel.setText("Tap Refresh earnings, or open your earnings in the Facebook app once.");
            earnChange.setText("");
            earnUpdated.setText("");
            return;
        }
        Earnings.Earning last = list.get(list.size() - 1);
        earnAmount.setText(last.text);
        earnLabel.setText(last.label);
        if (list.size() >= 2) {
            Earnings.Earning prev = list.get(list.size() - 2);
            double d = last.value - prev.value;
            earnChange.setText((d > 0 ? "▲ +" : d < 0 ? "▼ " : "■ ") + String.format(Locale.US, "%.2f", d) + " since "
                    + DateUtils.getRelativeTimeSpanString(prev.time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS));
            earnChange.setTextColor(d > 0 ? GREEN : d < 0 ? RED : GREY);
        } else {
            earnChange.setText("");
        }
        earnUpdated.setText("Updated " + DateUtils.getRelativeTimeSpanString(last.time, System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS) + " · one point per day");
    }

    private void editLink() {
        EditText e = new EditText(this);
        e.setText(Earnings.earningsLink(this));
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle("Earnings page link")
                .setMessage("Optional — leave it as it is. Only if you paste a different link will the app try it first; "
                        + "otherwise it goes ☰ Menu → (any) Dashboard → Monetization by itself.")
                .setView(e)
                .setPositiveButton("Save", (d, w) -> Earnings.setEarningsLink(this, e.getText().toString()))
                .setNeutralButton("Reset", (d, w) -> Earnings.setEarningsLink(this, "https://www.facebook.com/professional_dashboard/"))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void refreshRecent() {
        if (recentBox == null) return;
        recentBox.removeAllViews();
        JSONArray a = Prefs.recent(this);
        if (a.length() == 0) {
            recentBox.addView(text("Nothing posted yet. Tap \"Post one reel now\" to try it.", 13, GREY, false));
            return;
        }
        for (int i = 0; i < Math.min(6, a.length()); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            boolean ok = o.optBoolean("ok");
            LinearLayout r = row();
            r.setGravity(Gravity.TOP);
            r.setPadding(0, dp(8), 0, dp(8));
            TextView ic = text(ok ? "✓" : "!", 16, Color.WHITE, true);
            ic.setGravity(Gravity.CENTER);
            GradientDrawable icb = new GradientDrawable();
            icb.setShape(GradientDrawable.OVAL);
            icb.setColor(ok ? FB_GREEN : FB_RED);
            ic.setBackground(icb);
            r.addView(ic, new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, 0, 0);
            col.addView(text(o.optString("name"), 14, FB_TEXT, true));
            String when = DateUtils.getRelativeTimeSpanString(o.optLong("t"), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString();
            String note = o.optString("note");
            col.addView(text((ok ? "✅ " : "❌ ") + when + (note.isEmpty() ? "" : " · " + note), 12, ok ? GREY : RED, false));
            r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            recentBox.addView(r);
        }
    }

    static class ChartView extends View {
        private List<Earnings.Earning> data;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);

        ChartView(Context c) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            line.setColor(FB_BLUE);
            line.setStrokeWidth(2.5f * d);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeJoin(Paint.Join.ROUND);
            fill.setColor(Color.argb(36, 24, 119, 242));
            dot.setColor(FB_BLUE);
            label.setColor(GREY);
            label.setTextSize(11 * d);
        }

        void setData(List<Earnings.Earning> d) {
            int from = Math.max(0, d.size() - 30);
            data = d.subList(from, d.size());
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight(), pad = 8 * d, bottom = h - 16 * d;
            if (data == null || data.size() < 2) {
                c.drawText("The chart appears after readings on 2 different days", pad, h / 2, label);
                return;
            }
            double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
            for (Earnings.Earning e : data) {
                min = Math.min(min, e.value);
                max = Math.max(max, e.value);
            }
            if (max - min < 0.01) {
                max += 1;
                min = Math.max(0, min - 1);
            }
            Path p = new Path(), area = new Path();
            int n = data.size();
            for (int i = 0; i < n; i++) {
                float x = pad + (w - 2 * pad) * i / (n - 1);
                float y = (float) (bottom - (bottom - pad) * (data.get(i).value - min) / (max - min));
                if (i == 0) {
                    p.moveTo(x, y);
                    area.moveTo(x, bottom);
                }
                p.lineTo(x, y);
                area.lineTo(x, y);
                if (i == n - 1) {
                    area.lineTo(x, bottom);
                    c.drawCircle(x, y, 4 * d, dot);
                }
            }
            area.close();
            c.drawPath(area, fill);
            c.drawPath(p, line);
            c.drawText(DateUtils.formatDateTime(getContext(), data.get(0).time, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_NO_YEAR),
                    pad, h - 2 * d, label);
            String end = DateUtils.formatDateTime(getContext(), data.get(n - 1).time, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_NO_YEAR);
            c.drawText(end, w - pad - label.measureText(end), h - 2 * d, label);
        }
    }
}
