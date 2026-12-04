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
    private TextView pageChosen;
    private TextView pageInfo;
    private long lastPagesAt = -1;
    private EditText bgNumberEdit;
    private TextView folderTitle, captionHint;
    private Button nowBtn;
    private static final int ID_REEL = 41, ID_IMAGE = 42, ID_TEXT = 43, ID_BG_OFF = 51, ID_BG_RANDOM = 52, ID_BG_NUMBER = 53;
    private TextView folderName, folderInfo, timesLine, statusLine, nowLine, logView, permWarn;
    private EditText everyEdit, perDayEdit, startEdit, appIdEdit;
    private RadioGroup unitGroup, captionGroup, afterGroup;
    private Button startBtn;
    private android.widget.CheckBox lockBox;
    private TextView earnAmount, earnLabel, earnChange, earnUpdated, todayLine;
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
        cfg = Prefs.load(this);
        build();
        building = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Poster.setListener(this);
        Folder.runPendingCleanup(this);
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
        if (pageInfo != null && Prefs.pagesScannedAt(this) != lastPagesAt) {
            lastPagesAt = Prefs.pagesScannedAt(this);
            refreshPages();
        }
        refreshEarnings();
        refreshStatus();
        refreshRecent();
        refreshFolder();
    }

    // ---------- small UI helpers ----------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card(String title, LinearLayout root) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(14));
        c.setBackground(bg);
        c.setElevation(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        if (title != null) {
            TextView t = text(title, 17, Color.rgb(5, 5, 5), true);
            t.setPadding(0, 0, 0, dp(6));
            c.addView(t);
        }
        root.addView(c, lp);
        return c;
    }

    private EditText number(String value, int ems) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setEms(ems);
        e.setGravity(Gravity.CENTER);
        e.setTextSize(18);
        return e;
    }

    private RadioButton radio(int id, String label) {
        RadioButton r = new RadioButton(this);
        r.setId(id);
        r.setText(label);
        r.setTextSize(15);
        r.setPadding(dp(4), dp(6), 0, dp(6));
        return r;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private final TextWatcher onEdit = new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
        public void onTextChanged(CharSequence s, int a, int b, int c) { }
        public void afterTextChanged(Editable e) { if (!building) { readUi(); refreshTimes(); } }
    };

    // ---------- the screen ----------

    private void build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(240, 242, 245));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(16), dp(14), dp(30));
        scroll.addView(root);

        // Header: logo + "FB Auto" + "Digital Random"
        LinearLayout head = row();
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.app_logo);
        head.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(dp(12), 0, 0, 0);
        names.addView(text("FB Auto", 24, Color.rgb(5, 5, 5), true));
        names.addView(text("Digital Random", 13, BLUE, true));
        head.addView(names);
        root.addView(head);
        TextView sub = text("Posts your videos to Facebook Reels, one at a time, in random order.", 13, GREY, false);
        sub.setPadding(0, dp(2), 0, dp(12));
        root.addView(sub);

        setupBox = new LinearLayout(this);
        setupBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(setupBox);

        // Dashboard: earnings
        LinearLayout dash = card("💰 Earnings", root);
        earnAmount = text("—", 36, GREEN, true);
        dash.addView(earnAmount);
        earnLabel = text("", 13, GREY, false);
        dash.addView(earnLabel);
        earnChange = text("", 14, GREEN, true);
        earnChange.setPadding(0, dp(3), 0, 0);
        dash.addView(earnChange);
        chart = new ChartView(this);
        dash.addView(chart, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));
        earnUpdated = text("", 12, GREY, false);
        dash.addView(earnUpdated);
        todayLine = text("", 14, Color.BLACK, true);
        todayLine.setPadding(0, dp(6), 0, dp(2));
        dash.addView(todayLine);
        LinearLayout eb = row();
        Button refresh = new Button(this);
        refresh.setText("Refresh earnings");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(v -> {
            Poster p = Poster.get();
            if (p == null) {
                Toast.makeText(this, "First allow the app to operate Facebook (yellow box)", Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, "Opening Facebook to read your earnings…", Toast.LENGTH_SHORT).show();
            p.refreshEarnings();
        });
        Button link = new Button(this);
        link.setText("Earnings link");
        link.setAllCaps(false);
        link.setOnClickListener(v -> editLink());
        eb.addView(refresh, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        eb.addView(link, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dash.addView(eb);
        dash.addView(text("Refresh opens Facebook → ☰ Menu → Creator / Professional Dashboard → Monetization by itself (about 30–60 s). "
                + "It also updates every 6 hours after a reel, and whenever you open your earnings in Facebook.", 12, GREY, false));

        // 1. What to post + folder
        LinearLayout f = card("1 · What to post", root);
        typeGroup = new RadioGroup(this);
        typeGroup.setOrientation(LinearLayout.HORIZONTAL);
        typeGroup.addView(radio(ID_REEL, "🎬 Reels  "));
        typeGroup.addView(radio(ID_IMAGE, "🖼 Photos  "));
        typeGroup.addView(radio(ID_TEXT, "📝 Text"));
        typeGroup.check(Prefs.IMAGE.equals(cfg.type) ? ID_IMAGE : Prefs.TEXT.equals(cfg.type) ? ID_TEXT : ID_REEL);
        typeGroup.setOnCheckedChangeListener((g, id) -> {
            if (building) return;
            readUi();
            cfg.setType(id == ID_IMAGE ? Prefs.IMAGE : id == ID_TEXT ? Prefs.TEXT : Prefs.REEL);
            Prefs.save(this, cfg);
            Scheduler.reschedule(this);
            refreshAll();
        });
        f.addView(typeGroup);
        folderTitle = text("", 14, Color.BLACK, true);
        folderTitle.setPadding(0, dp(8), 0, dp(2));
        f.addView(folderTitle);
        folderName = text("", 15, Color.BLACK, false);
        f.addView(folderName);
        folderInfo = text("", 13, GREY, false);
        f.addView(folderInfo);
        Button choose = new Button(this);
        choose.setText("Choose folder");
        choose.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK_FOLDER);
        });
        f.addView(choose);

        // 1b. Post as (profile / Page)
        LinearLayout pg = card("👤 Post as", root);
        pg.addView(text("The app switches Facebook to this profile or Page before every post.", 12, GREY, false));
        pageChosen = text("", 16, Color.BLACK, true);
        pg.addView(pageChosen);
        Button choosePage = new Button(this);
        choosePage.setText("👤 Choose page");
        choosePage.setAllCaps(false);
        choosePage.setOnClickListener(v -> choosePageDialog());
        pg.addView(choosePage);
        Button scan = new Button(this);
        scan.setText("🔍 Scan my pages");
        scan.setAllCaps(false);
        scan.setOnClickListener(v -> {
            Poster p = Poster.get();
            if (p == null) {
                Toast.makeText(this, "First allow the app to operate Facebook (yellow box)", Toast.LENGTH_LONG).show();
                return;
            }
            if (p.scanPages()) Toast.makeText(this, "Opening Facebook to read your pages — don't touch the phone", Toast.LENGTH_LONG).show();
        });
        pg.addView(scan);
        pageInfo = text("", 12, GREY, false);
        pg.addView(pageInfo);

        // 2. When
        LinearLayout w = card("2 · ⏰ When to post", root);
        LinearLayout r1 = row();
        r1.addView(text("Post 1 reel every ", 15, Color.BLACK, false));
        everyEdit = number(String.valueOf(cfg.every), 3);
        r1.addView(everyEdit);
        w.addView(r1);
        unitGroup = new RadioGroup(this);
        unitGroup.setOrientation(LinearLayout.HORIZONTAL);
        unitGroup.addView(radio(ID_HOURS, "hours   "));
        unitGroup.addView(radio(ID_MINUTES, "minutes"));
        unitGroup.check(cfg.everyHours ? ID_HOURS : ID_MINUTES);
        unitGroup.setOnCheckedChangeListener((g, id) -> { if (!building) { readUi(); refreshTimes(); } });
        w.addView(unitGroup);
        LinearLayout r2 = row();
        r2.addView(text("Reels per day ", 15, Color.BLACK, false));
        perDayEdit = number(String.valueOf(cfg.perDay), 3);
        r2.addView(perDayEdit);
        w.addView(r2);
        LinearLayout r3 = row();
        r3.addView(text("Start each day at ", 15, Color.BLACK, false));
        startEdit = new EditText(this);
        startEdit.setText(cfg.startTime);
        startEdit.setEms(4);
        startEdit.setGravity(Gravity.CENTER);
        startEdit.setTextSize(18);
        startEdit.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        r3.addView(startEdit);
        w.addView(r3);
        timesLine = text("", 13, BLUE, true);
        timesLine.setPadding(0, dp(4), 0, 0);
        w.addView(timesLine);
        everyEdit.addTextChangedListener(onEdit);
        perDayEdit.addTextChangedListener(onEdit);
        startEdit.addTextChangedListener(onEdit);

        // 3. Caption (reels & photos)
        LinearLayout cap = card("3 · 📝 Caption", root);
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
        bgCard = card("3 · 🎨 Text background", root);
        bgGroup = new RadioGroup(this);
        bgGroup.addView(radio(ID_BG_RANDOM, "Random — a different colour each time"));
        LinearLayout numRow = row();
        bgGroup.addView(radio(ID_BG_NUMBER, "Always background number"));
        bgGroup.addView(radio(ID_BG_OFF, "None (plain text)"));
        bgGroup.check(Prefs.BG_OFF.equals(cfg.textBg) ? ID_BG_OFF : Prefs.BG_NUMBER.equals(cfg.textBg) ? ID_BG_NUMBER : ID_BG_RANDOM);
        bgGroup.setOnCheckedChangeListener((g, id) -> { if (!building) { readUi(); refreshBg(); } });
        bgCard.addView(bgGroup);
        numRow.addView(text("Number ", 15, Color.BLACK, false));
        bgNumberEdit = number(String.valueOf(cfg.bgNumber), 3);
        bgNumberEdit.addTextChangedListener(onEdit);
        numRow.addView(bgNumberEdit);
        numRow.addView(text("  (1 = Facebook's first colour)", 12, GREY, false));
        bgCard.addView(numRow);
        bgCard.addView(text("Each .txt file in the folder is one post. Facebook only allows coloured backgrounds "
                + "for short texts (about 130 characters); longer texts are posted plain.", 12, GREY, false));

        // 4. After posting
        LinearLayout after = card("4 · 📦 After posting", root);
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
        lockBox = new android.widget.CheckBox(this);
        lockBox.setText("Lock the phone again when done\n(only when the app woke it up)");
        lockBox.setTextSize(15);
        lockBox.setChecked(cfg.lockAfter);
        lockBox.setPadding(dp(4), dp(8), 0, dp(4));
        lockBox.setOnCheckedChangeListener((b, on) -> { if (!building) readUi(); });
        after.addView(lockBox);

        // Start / Stop
        startBtn = new Button(this);
        startBtn.setTextSize(20);
        startBtn.setTextColor(Color.WHITE);
        startBtn.setTypeface(Typeface.DEFAULT_BOLD);
        startBtn.setOnClickListener(v -> toggle());
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
        big.topMargin = dp(4);
        root.addView(startBtn, big);
        statusLine = text("", 15, Color.BLACK, true);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setPadding(0, dp(10), 0, dp(2));
        root.addView(statusLine);
        nowLine = text("", 13, BLUE, false);
        nowLine.setGravity(Gravity.CENTER);
        root.addView(nowLine);
        Button now = new Button(this);
        nowBtn = now;
        now.setText("📤  POST 1 NOW");
        now.setTextSize(17);
        now.setTextColor(Color.WHITE);
        now.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable nb = new GradientDrawable();
        nb.setCornerRadius(dp(12));
        nb.setColor(BLUE);
        now.setBackground(nb);
        now.setOnClickListener(v -> postNow());
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        tp.topMargin = dp(12);
        root.addView(now, tp);
        TextView nowHint = text("Posts one random item from your folder right now. Works with START or STOP, "
                + "and doesn't change the schedule or its daily count.", 12, GREY, false);
        nowHint.setGravity(Gravity.CENTER);
        nowHint.setPadding(dp(8), dp(4), dp(8), dp(12));
        root.addView(nowHint);

        // Recent
        LinearLayout rec = card("🧾 Recent reels", root);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        rec.addView(recentBox);

        // Details (log + advanced), collapsed
        TextView more = text("▸ Details & advanced", 14, BLUE, true);
        more.setPadding(dp(4), dp(6), 0, dp(6));
        root.addView(more);
        advancedBox = new LinearLayout(this);
        advancedBox.setOrientation(LinearLayout.VERTICAL);
        advancedBox.setVisibility(View.GONE);
        root.addView(advancedBox);
        more.setOnClickListener(v -> {
            boolean show = advancedBox.getVisibility() != View.VISIBLE;
            advancedBox.setVisibility(show ? View.VISIBLE : View.GONE);
            more.setText(show ? "▾ Details & advanced" : "▸ Details & advanced");
        });
        LinearLayout adv = card(null, advancedBox);
        adv.addView(text("Facebook App ID (optional)", 13, Color.BLACK, true));
        adv.addView(text("Only if Facebook asks for it when sharing to Reels. Leave empty otherwise.", 12, GREY, false));
        appIdEdit = new EditText(this);
        appIdEdit.setText(cfg.appId);
        appIdEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        appIdEdit.addTextChangedListener(onEdit);
        adv.addView(appIdEdit);
        Button battery = new Button(this);
        battery.setText("Let it run in the background (battery)");
        battery.setAllCaps(false);
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        adv.addView(battery);
        LinearLayout logCard = card("Log", advancedBox);
        logView = text("", 11, Color.rgb(40, 40, 40), false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logCard.addView(logView);

        setContentView(scroll);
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
        cfg.lockAfter = lockBox.isChecked();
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
        if (!Poster.isOn()) {
            Toast.makeText(this, "First allow the app to operate Facebook (the yellow box at the top)", Toast.LENGTH_LONG).show();
            return false;
        }
        if (getPackageManager().getLaunchIntentForPackage(Poster.FB) == null) {
            Toast.makeText(this, "The Facebook app is not installed", Toast.LENGTH_LONG).show();
            return false;
        }
        if (cfg.folder.isEmpty()) {
            Toast.makeText(this, "Choose your folder first (step 1)", Toast.LENGTH_LONG).show();
            return false;
        }
        if (Folder.scan(this, cfg).isEmpty()) {
            Toast.makeText(this, "There is nothing to post in that folder (" + typeWords()[1] + ")", Toast.LENGTH_LONG).show();
            return false;
        }
        if (forStart && Prefs.slots(cfg).isEmpty()) {
            Toast.makeText(this, "Check the start time, e.g. 08:00", Toast.LENGTH_LONG).show();
            return false;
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
            if (!ready(true)) return;
            cfg.running = true;
            save();
            Calendar n = Scheduler.next(cfg);
            Toast.makeText(this, "Started! First reel at " + (n == null ? "?" : Prefs.hhmm(n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE))),
                    Toast.LENGTH_LONG).show();
        }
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
        refreshBg();
    }

    private void refreshBg() {
        if (bgNumberEdit != null) bgNumberEdit.setEnabled(bgGroup.getCheckedRadioButtonId() == ID_BG_NUMBER);
    }

    private void refreshPages() {
        if (pageChosen == null) return;
        String chosen = Prefs.page(this);
        pageChosen.setText(chosen.isEmpty() ? "Posting as: whatever profile Facebook is using" : "Posting as: " + chosen);
        long at = Prefs.pagesScannedAt(this);
        pageInfo.setText(at == 0 ? "Tap Scan my pages to list your profiles and Pages."
                : "Found " + Prefs.pages(this).size() + " · scanned "
                + DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS));
    }

    private static final String NO_SWITCH = "Whatever profile Facebook is using (don't switch)";

    /** A searchable list of the scanned profiles/Pages. */
    private void choosePageDialog() {
        List<String> pages = Prefs.pages(this);
        if (pages.isEmpty()) {
            Toast.makeText(this, "Tap Scan my pages first", Toast.LENGTH_LONG).show();
            return;
        }
        final List<String> all = new java.util.ArrayList<>();
        all.add(NO_SWITCH);
        all.addAll(pages);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint("🔍 Search " + pages.size() + " pages");
        search.setSingleLine(true);
        box.addView(search);
        final List<String> shown = new java.util.ArrayList<>(all);
        final android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, shown);
        android.widget.ListView list = new android.widget.ListView(this);
        list.setAdapter(ad);
        box.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (getResources().getDisplayMetrics().heightPixels * 0.55f)));
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                .setTitle("Post as").setView(box).setNegativeButton("Cancel", null).create();
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int e) { }
            public void onTextChanged(CharSequence c, int a, int b, int e) { }
            public void afterTextChanged(android.text.Editable e) {
                String q = Words.norm(e);
                shown.clear();
                for (String n : all) if (q.isEmpty() || Words.norm(n).contains(q)) shown.add(n);
                ad.notifyDataSetChanged();
            }
        });
        list.setOnItemClickListener((parent, view, pos, id) -> {
            String n = shown.get(pos);
            String name = NO_SWITCH.equals(n) ? "" : n;
            Prefs.setPage(this, name);
            Toast.makeText(this, name.isEmpty() ? "Posting as whatever profile Facebook is using" : "Posting as " + name,
                    Toast.LENGTH_SHORT).show();
            refreshPages();
            d.dismiss();
        });
        d.show();
    }

    private void refreshAll() {
        refreshPages();
        refreshType();
        refreshEarnings();
        refreshSetup();
        refreshFolder();
        refreshTimes();
        refreshStatus();
        refreshRecent();
    }

    private boolean notificationAccess() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return Uploads.isConnected() || (flat != null && flat.contains(getPackageName()));
    }

    private void refreshSetup() {
        setupBox.removeAllViews();
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isDeviceSecure()) {
            LinearLayout w = card("🔒 Your phone has a PIN / pattern / fingerprint lock", setupBox);
            ((GradientDrawable) w.getBackground()).setStroke(dp(2), RED);
            w.addView(text("Android doesn't let any app unlock it, so scheduled reels can't post while the phone is locked. "
                    + "Set Screen lock to Swipe or None, and the app will wake the screen, unlock it and post by itself.", 13, Color.BLACK, false));
            Button b = new Button(this);
            b.setText("Open screen lock settings");
            b.setAllCaps(false);
            b.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            });
            w.addView(b);
        }
        boolean acc = Poster.isOn(), notif = notificationAccess();
        if (acc && notif) return;
        LinearLayout c = card("⚠️ First, allow the app", setupBox);
        ((GradientDrawable) c.getBackground()).setStroke(dp(2), Color.rgb(249, 171, 0));
        if (!acc) {
            Button b = new Button(this);
            b.setText("① Allow it to operate Facebook");
            b.setAllCaps(false);
            b.setOnClickListener(v -> {
                Toast.makeText(this, "Find \"FB Auto\" and switch it ON", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            });
            c.addView(b);
        }
        if (!notif) {
            Button b = new Button(this);
            b.setText("② Allow it to see upload progress");
            b.setAllCaps(false);
            b.setOnClickListener(v -> {
                Toast.makeText(this, "Find \"FB Auto\" and allow it", Toast.LENGTH_LONG).show();
                startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            });
            c.addView(b);
        }
        c.addView(text("Switch greyed out? Phone Settings → Apps → Digital Random | FB Auto → ⋮ → Allow restricted settings.", 12, GREY, false));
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
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(cfg.running ? RED : GREEN);
        startBtn.setBackground(bg);
        startBtn.setText(cfg.running ? "■  STOP" : "▶  START");
        int today = Prefs.scheduledToday(this);
        if (cfg.running) {
            Calendar n = Scheduler.next(cfg);
            String when = n == null ? "—" : Prefs.hhmm(n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE))
                    + (n.get(Calendar.DAY_OF_YEAR) != Calendar.getInstance().get(Calendar.DAY_OF_YEAR) ? " tomorrow" : "");
            statusLine.setText(today >= cfg.perDay
                    ? "✅ Schedule done for today: " + today + " of " + cfg.perDay + " posted"
                    : "▶ Running · next reel at " + when + " · " + today + " of " + cfg.perDay + " scheduled today");
            statusLine.setTextColor(GREEN);
        } else {
            statusLine.setText("⏸ Schedule stopped · " + Prefs.postedToday(this) + " posted today · " + Prefs.total(this) + " in total");
            statusLine.setTextColor(GREY);
        }
        Poster p = Poster.get();
        String now = p == null ? "" : p.status();
        nowLine.setText(now);
        nowLine.setVisibility(now.isEmpty() ? View.GONE : View.VISIBLE);
        if (advancedBox.getVisibility() == View.VISIBLE) {
            StringBuilder sb = new StringBuilder();
            List<String> l = Poster.log();
            for (int i = Math.max(0, l.size() - 40); i < l.size(); i++) sb.append(l.get(i)).append('\n');
            logView.setText(sb.length() == 0 ? "(empty)" : sb.toString());
        }
    }

    private void refreshEarnings() {
        if (earnAmount == null) return;
        List<Earnings.Earning> list = Earnings.earnings(this);
        chart.setData(list);
        int all = Prefs.postedToday(this), sched = Prefs.scheduledToday(this);
        todayLine.setText("📊 Posts today: " + all + (all > sched ? " (" + (all - sched) + " by Post now)" : "")
                + "   ·   Total: " + Prefs.total(this));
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
            TextView t = text((ok ? "✅ " : "❌ ") + o.optString("name"), 14, Color.BLACK, false);
            t.setPadding(0, dp(5), 0, 0);
            recentBox.addView(t);
            String when = DateUtils.getRelativeTimeSpanString(o.optLong("t"), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString();
            String note = o.optString("note");
            recentBox.addView(text("     " + when + (note.isEmpty() ? "" : " · " + note), 12, ok ? GREY : RED, false));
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
            line.setColor(GREEN);
            line.setStrokeWidth(2.5f * d);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeJoin(Paint.Join.ROUND);
            fill.setColor(Color.argb(30, 30, 142, 62));
            dot.setColor(GREEN);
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
