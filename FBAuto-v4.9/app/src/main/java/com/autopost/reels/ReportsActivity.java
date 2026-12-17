package com.autopost.reels;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * Settings → Reports by Telegram & email. A step-by-step screen: every step has a button that opens the right place,
 * every field is checked, and each channel shows ✅ / ❌ with what to do.
 */
public class ReportsActivity extends Activity implements Reports.Listener {

    private static final int BLUE = Color.rgb(24, 119, 242), BG = Color.rgb(240, 242, 245), TEXT = Color.rgb(28, 30, 33),
            GREY = Color.rgb(101, 103, 107), GREEN = Color.rgb(30, 130, 60), RED = Color.rgb(200, 40, 40),
            LIGHT = Color.rgb(231, 243, 255);

    private Reports.Settings k;
    private LinearLayout root;
    private Switch tgOn, mailOn, alertPost, alertFail, lowOn, problemsOn, earningsFirst, dailyOn, noticesOn;
    private EditText token, chat, mailTo, mailUrl, lowReel, lowPhoto, lowText, ownWords;
    private TextView botLine, chatName, tgStatus, mailStatus, topStatus, nextDaily, secretLine, everyLine;
    private Button dailyTimeBtn, openBot, flushBtn, clearBtn;
    private final CheckBox[] types = new CheckBox[Notices.TYPES.length];
    private boolean building = true;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Poster.initLog(this);
        k = Reports.Settings.load(this);
        build();
        building = false;
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Reports.setListener(this);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Reports.setListener(null);
        readUi();
        k.save(this);                  // always kept, even without pressing Save
    }

    @Override
    public void onReportsChanged() { refresh(); }

    // ======================================================================================
    // Layout
    // ======================================================================================

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private void add(LinearLayout parent, View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        parent.addView(v, lp);
    }

    private LinearLayout card(String title, String sub) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        c.setBackground(rounded(Color.WHITE, 12));
        c.setElevation(dp(1));
        c.addView(text(title, 18, TEXT, true));
        if (sub != null) add(c, text(sub, 13, GREY, false), 2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(10), dp(10), dp(10), 0);
        root.addView(c, lp);
        return c;
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? Color.WHITE : BLUE);
        b.setBackground(rounded(primary ? BLUE : LIGHT, 22));
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setMinHeight(dp(46));
        b.setStateListAnimator(null);
        return b;
    }

    private Switch toggle(LinearLayout parent, String label, boolean on) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(15);
        s.setTextColor(TEXT);
        s.setChecked(on);
        s.setPadding(0, dp(6), 0, dp(6));
        s.setOnCheckedChangeListener((v, c) -> { if (!building) { readUi(); k.save(this); refresh(); } });
        add(parent, s, 6);
        return s;
    }

    private EditText field(LinearLayout parent, String label, String value, String hint, int inputType) {
        add(parent, text(label, 13, GREY, true), 10);
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setBackground(rounded(BG, 10));
        add(parent, e, 4);
        return e;
    }

    private TextView step(LinearLayout parent, String number, String title, String help) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView n = text(number, 14, Color.WHITE, true);
        n.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(BLUE);
        n.setBackground(circle);
        row.addView(n, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView t = text(title, 15, TEXT, true);
        t.setPadding(dp(10), 0, 0, 0);
        row.addView(t);
        add(parent, row, 14);
        TextView h = null;
        if (help != null) {
            h = text(help, 13, GREY, false);
            h.setPadding(dp(36), dp(2), 0, 0);
            add(parent, h, 0);
        }
        return h;
    }

    private LinearLayout buttonRow(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        add(parent, r, 8);
        return r;
    }

    private void inRow(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(row.getChildCount() == 0 ? 0 : dp(6), 0, 0, 0);
        row.addView(b, lp);
    }

    private void open(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            toast("No app can open " + url);
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private String clipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip().getItemCount() == 0) return "";
        CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        return t == null ? "" : t.toString().trim();
    }

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        sv.addView(page);

        // ---- top bar ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(BLUE);
        bar.setPadding(dp(6), dp(10), dp(16), dp(12));
        TextView back = text("‹", 30, Color.WHITE, true);
        back.setPadding(dp(10), 0, dp(12), dp(4));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        LinearLayout tt = new LinearLayout(this);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.addView(text("📣 Reports", 21, Color.WHITE, true));
        tt.addView(text("by Telegram & email — to your own bot and your own Gmail", 12, Color.argb(225, 255, 255, 255), false));
        bar.addView(tt);
        page.addView(bar);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, 0, 0, dp(24));
        page.addView(root);

        // ---- status + tests ----
        LinearLayout st = card("📶 Status", null);
        topStatus = text("", 14, TEXT, false);
        add(st, topStatus, 6);
        LinearLayout r1 = buttonRow(st);
        Button test = button("✅ Send a test", true);
        test.setOnClickListener(v -> sendTest());
        inRow(r1, test);
        Button full = button("📊 Full report now", false);
        full.setOnClickListener(v -> sendFull());
        inRow(r1, full);
        LinearLayout r2 = buttonRow(st);
        flushBtn = button("📤 Send waiting now", false);
        flushBtn.setOnClickListener(v -> { toast("Sending…"); Reports.flushOutbox(this, this::refresh); });
        inRow(r2, flushBtn);
        clearBtn = button("🗑 Clear waiting", false);
        clearBtn.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Clear waiting messages?")
                .setMessage("Messages that couldn't be sent yet will be thrown away.")
                .setPositiveButton("Clear", (d, w) -> { Reports.clearOutbox(this); refresh(); })
                .setNegativeButton("Keep", null).show());
        inRow(r2, clearBtn);

        // ---- Telegram ----
        LinearLayout tg = card("✈️ Telegram", "Messages go to your own Telegram bot — free, instant, on your phone.");
        tgOn = toggle(tg, "Send to Telegram", k.tgOn);
        step(tg, "1", "Make a bot", "In Telegram, open @BotFather, send /newbot, choose a name and a username that ends "
                + "in \"bot\". BotFather answers with a token like 123456789:AAH…");
        LinearLayout tr = buttonRow(tg);
        Button father = button("Open @BotFather", false);
        father.setOnClickListener(v -> open("https://t.me/BotFather"));
        inRow(tr, father);
        token = field(tg, "Bot token", k.tgToken, "123456789:AAH…", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout tr2 = buttonRow(tg);
        Button paste = button("📋 Paste", false);
        paste.setOnClickListener(v -> { token.setText(clipboard()); checkToken(); });
        inRow(tr2, paste);
        Button check = button("Check token", false);
        check.setOnClickListener(v -> checkToken());
        inRow(tr2, check);
        botLine = text("", 13, GREY, false);
        add(tg, botLine, 6);
        step(tg, "2", "Press Start in your bot", "Open your new bot and press Start (or send it \"hi\").\n"
                + "For a group: add the bot to the group and send a message there.\n"
                + "For a channel: make the bot an admin of the channel and post something.");
        LinearLayout tr3 = buttonRow(tg);
        openBot = button("Open my bot", false);
        openBot.setOnClickListener(v -> open(ReportText.botLink(k.tgBot)));
        inRow(tr3, openBot);
        step(tg, "3", "Find my chat ID", "FB Auto lists the chats that just wrote to your bot. Pick yours.");
        LinearLayout tr4 = buttonRow(tg);
        Button find = button("🔎 Find my chat ID", true);
        find.setOnClickListener(v -> findChats());
        inRow(tr4, find);
        chat = field(tg, "Chat ID", k.tgChat, "e.g. 123456789 or -100…", InputType.TYPE_CLASS_TEXT);
        chatName = text("", 13, GREY, false);
        add(tg, chatName, 4);
        step(tg, "4", "Send a test", "Tick Send to Telegram above, then press ✅ Send a test at the top.");
        tgStatus = text("", 13, GREY, false);
        add(tg, tgStatus, 10);

        // ---- Email ----
        LinearLayout ml = card("✉️ Email (your Gmail)", "Reports are sent from your own Gmail by a small Google script "
                + "that only you control. It only sends to the address below.");
        mailOn = toggle(ml, "Send by email", k.mailOn);
        mailTo = field(ml, "Send reports to", k.mailTo, "you@gmail.com", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        step(ml, "1", "Get the script", "It has your address and a secret in it. Easiest on a computer: "
                + "\"Send the script to myself\", then open it there.");
        LinearLayout mr = buttonRow(ml);
        Button copy = button("📋 Copy the script", false);
        copy.setOnClickListener(v -> copyScript());
        inRow(mr, copy);
        Button share = button("📤 Send it to myself", false);
        share.setOnClickListener(v -> shareScript());
        inRow(mr, share);
        step(ml, "2", "Paste it at script.google.com", "New project → delete what's there → paste → Save (💾).");
        LinearLayout mr2 = buttonRow(ml);
        Button gs = button("🌐 Open script.google.com", false);
        gs.setOnClickListener(v -> open("https://script.google.com/home/projects/create"));
        inRow(mr2, gs);
        step(ml, "3", "Allow it to send mail", "At the top choose the function \"authorize\" and press ▶ Run. "
                + "Google asks for permission: choose your account → Advanced → Go to (unsafe) → Allow. "
                + "It's your own script, so this is expected.");
        step(ml, "4", "Deploy it", "Deploy → New deployment → ⚙ Web app. Execute as: Me. Who has access: Anyone. "
                + "Deploy, then copy the Web app URL (it ends in /exec).");
        mailUrl = field(ml, "Web app URL", k.mailUrl, "https://script.google.com/macros/s/…/exec", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout mr3 = buttonRow(ml);
        Button paste2 = button("📋 Paste", false);
        paste2.setOnClickListener(v -> { mailUrl.setText(clipboard()); readUi(); k.save(this); refresh(); });
        inRow(mr3, paste2);
        step(ml, "5", "Send a test", "Tick Send by email above, then press ✅ Send a test at the top.");
        secretLine = text("", 12, GREY, false);
        add(ml, secretLine, 10);
        Button newSecret = button("🔑 Make a new secret", false);
        newSecret.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Make a new secret?")
                .setMessage("Only if someone else saw your script. Afterwards you must copy the script again, paste it, "
                        + "and deploy a New version — until then, email stops working.")
                .setPositiveButton("New secret", (d, w) -> { k.mailSecret = ReportText.newSecret(); k.save(this); refresh(); })
                .setNegativeButton("Cancel", null).show());
        add(ml, newSecret, 6);
        mailStatus = text("", 13, GREY, false);
        add(ml, mailStatus, 10);

        // ---- What to send ----
        LinearLayout ws = card("📨 What to send", null);
        alertPost = toggle(ws, "✅ A message after every successful post", k.alertPost);
        alertFail = toggle(ws, "❌ At once when a post fails", k.alertFail);
        problemsOn = toggle(ws, "🛠️ Problems that need you (at most every 6 h each)", k.problemsOn);
        earningsFirst = toggle(ws, "💰 Read the latest earnings from Facebook before sending (at most every 30 min)", k.earningsFirst);
        lowOn = toggle(ws, "⚠️ Warn when a folder is running low", k.lowOn);
        add(ws, text("Warn when fewer than this many are left (0 = off):", 13, GREY, false), 4);
        LinearLayout lowRow = new LinearLayout(this);
        lowRow.setOrientation(LinearLayout.HORIZONTAL);
        add(ws, lowRow, 4);
        lowReel = smallNumber(lowRow, "🎬", k.lowReel);
        lowPhoto = smallNumber(lowRow, "🖼", k.lowPhoto);
        lowText = smallNumber(lowRow, "📝", k.lowText);

        add(ws, text("📊 Full daily report", 16, TEXT, true), 16);
        dailyOn = toggle(ws, "Send the full report once a day", k.dailyOn);
        LinearLayout dr = buttonRow(ws);
        dailyTimeBtn = button("🕐 " + k.dailyTime, false);
        dailyTimeBtn.setOnClickListener(v -> pickTime());
        inRow(dr, dailyTimeBtn);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(quick);
        for (String t : new String[]{"07:00", "11:50", "18:00", "21:00", "23:55"}) {
            Button q = button(t, false);
            q.setTextSize(13);
            q.setMinHeight(dp(36));
            q.setOnClickListener(v -> setDailyTime(t));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(6), 0);
            quick.addView(q, lp);
        }
        add(ws, hs, 8);
        nextDaily = text("", 13, BLUE, true);
        add(ws, nextDaily, 8);
        add(ws, text("If the phone is off at that time, the report goes out as soon as it's back on. Turning it on "
                + "(or picking a time that has passed today) starts tomorrow.", 12, GREY, false), 4);

        // ---- Facebook notices ----
        LinearLayout fn = card("🔔 Facebook notices", "Forwards Facebook's own important notifications from this "
                + "phone. Likes, comments, friends, birthdays and groups are left out. Needs 🔔 Notification access.");
        noticesOn = toggle(fn, "Forward Facebook's notices", k.noticesOn);
        everyLine = text("", 13, GREY, true);
        add(fn, everyLine, 8);
        HorizontalScrollView hs2 = new HorizontalScrollView(this);
        hs2.setHorizontalScrollBarEnabled(false);
        LinearLayout every = new LinearLayout(this);
        every.setOrientation(LinearLayout.HORIZONTAL);
        hs2.addView(every);
        int[] mins = {15, 30, 60, 120, 360, 720};
        String[] names = {"15 min", "30 min", "1 hour", "2 hours", "6 hours", "12 hours"};
        for (int i = 0; i < mins.length; i++) {
            final int mm = mins[i];
            Button q = button(names[i], false);
            q.setTextSize(13);
            q.setMinHeight(dp(36));
            q.setOnClickListener(v -> { k.noticesEvery = mm; readUi(); k.save(this); refresh(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(6), 0);
            every.addView(q, lp);
        }
        add(fn, hs2, 6);
        add(fn, text("Which notices (‼️ = sent at once):", 13, GREY, true), 12);
        for (int i = 0; i < Notices.TYPES.length; i++) {
            String t = Notices.TYPES[i];
            CheckBox cb = new CheckBox(this);
            cb.setText(Notices.label(t) + (Notices.important(t) ? "  ‼️" : ""));
            cb.setTextSize(15);
            cb.setTextColor(TEXT);
            cb.setChecked(k.noticeTypes.contains(t));
            cb.setOnCheckedChangeListener((v, c) -> { if (!building) { readUi(); k.save(this); } });
            types[i] = cb;
            add(fn, cb, 0);
        }
        ownWords = field(fn, "Your own words (always forwarded; separate with commas)", k.ownWords,
                "e.g. price, order, copyright claim", InputType.TYPE_CLASS_TEXT);
        LinearLayout nr = buttonRow(fn);
        Button checkNow = button("🔎 Check Facebook now", true);
        checkNow.setOnClickListener(v -> {
            readUi();
            k.save(this);
            Reports.checkNoticesNow(this, (t, ok) -> toast(t));
        });
        inRow(nr, checkNow);

        // ---- save ----
        LinearLayout sv2 = card("💾 Save", "Changes are kept automatically. Save also checks everything and tells you "
                + "what's missing.");
        Button save = button("💾 Save reports", true);
        save.setOnClickListener(v -> saveChecked());
        add(sv2, save, 10);

        // ---- how it works ----
        LinearLayout how = card("ℹ️ Good to know", null);
        add(how, text("• Only Telegram and your own Google script are used — no other servers.\n"
                + "• If sending fails (no internet, wrong setting), the message waits and is tried again after 1, 2, 4 … "
                + "minutes (at most every hour) for 2 days. Up to 50 messages wait.\n"
                + "• Long Telegram messages are split into parts (1/3), (2/3)…, each starting with your Page name.\n"
                + "• Alerts don't spam: \"not logged in\" at most every 3 h, the same problem every 6 h, running low "
                + "once a day per type.\n"
                + "• Reports go out while the phone is on and FB Auto is allowed to run in the background (🔋 battery).\n"
                + "• Free Gmail sends about 100 emails a day through scripts.\n"
                + "• Keep your bot token and script secret: anyone with them could send you messages.", 13, TEXT, false), 6);

        setContentView(sv);
    }

    private EditText smallNumber(LinearLayout row, String emoji, int value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(text(emoji, 18, TEXT, false));
        EditText e = new EditText(this);
        e.setText(String.valueOf(value));
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setTextSize(15);
        e.setGravity(Gravity.CENTER);
        e.setBackground(rounded(BG, 10));
        e.setPadding(dp(8), dp(8), dp(8), dp(8));
        box.addView(e, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        row.addView(box, lp);
        return e;
    }

    // ======================================================================================
    // Actions
    // ======================================================================================

    private static int num(EditText e, int def) {
        try { return Math.max(0, Math.min(999, Integer.parseInt(e.getText().toString().trim()))); } catch (Exception x) { return def; }
    }

    private void readUi() {
        if (token == null) return;
        k.tgOn = tgOn.isChecked();
        String newToken = token.getText().toString().trim();
        if (!newToken.equals(k.tgToken)) { k.tgBot = ""; }
        k.tgToken = newToken;
        String newChat = chat.getText().toString().trim();
        if (!newChat.equals(k.tgChat)) k.tgChatName = "";
        k.tgChat = newChat;
        k.mailOn = mailOn.isChecked();
        k.mailTo = mailTo.getText().toString().trim();
        k.mailUrl = mailUrl.getText().toString().trim();
        k.alertPost = alertPost.isChecked();
        k.alertFail = alertFail.isChecked();
        k.problemsOn = problemsOn.isChecked();
        k.earningsFirst = earningsFirst.isChecked();
        k.lowOn = lowOn.isChecked();
        k.lowReel = num(lowReel, 5);
        k.lowPhoto = num(lowPhoto, 5);
        k.lowText = num(lowText, 5);
        k.dailyOn = dailyOn.isChecked();
        k.noticesOn = noticesOn.isChecked();
        k.noticeTypes.clear();
        for (int i = 0; i < types.length; i++) if (types[i].isChecked()) k.noticeTypes.add(Notices.TYPES[i]);
        k.ownWords = ownWords.getText().toString().trim();
    }

    private void refresh() {
        if (topStatus == null) return;
        Reports.Settings s = k;
        int waiting = Reports.waiting(this);
        StringBuilder b = new StringBuilder();
        b.append("Telegram: ").append(!s.tgOn ? "off" : Reports.lastOk(this, "tg") ? "on ✅" : "on, but the last try failed ❌").append('\n');
        b.append("Email: ").append(!s.mailOn ? "off" : Reports.lastOk(this, "mail") ? "on ✅" : "on, but the last try failed ❌").append('\n');
        b.append("Waiting to be sent: ").append(waiting).append('\n');
        b.append(Reports.nextDailyText(this));
        if (!Uploads.isConnected()) b.append("\n⚠️ Notification access is off: Facebook notices and upload results can't be read.");
        topStatus.setText(b.toString());
        flushBtn.setVisibility(waiting > 0 ? View.VISIBLE : View.GONE);
        clearBtn.setVisibility(waiting > 0 ? View.VISIBLE : View.GONE);
        tgStatus.setText("Last result: " + Reports.statusLine(this, "tg"));
        tgStatus.setTextColor(Reports.lastOk(this, "tg") ? GREY : RED);
        mailStatus.setText("Last result: " + Reports.statusLine(this, "mail"));
        mailStatus.setTextColor(Reports.lastOk(this, "mail") ? GREY : RED);
        botLine.setText(s.tgBot.isEmpty() ? (ReportText.tokenOk(token.getText().toString()) ? "Press Check token." : "")
                : "✅ Your bot: @" + s.tgBot);
        botLine.setTextColor(s.tgBot.isEmpty() ? GREY : GREEN);
        openBot.setText(s.tgBot.isEmpty() ? "Open my bot (check the token first)" : "Open @" + s.tgBot);
        chatName.setText(s.tgChatName.isEmpty() ? "" : "✅ Sending to: " + s.tgChatName);
        chatName.setTextColor(GREEN);
        secretLine.setText("Secret inside your script: " + s.mailSecret + " (FB Auto sends it with every email; "
                + "the script refuses anything without it.)");
        dailyTimeBtn.setText("🕐 Report time: " + s.dailyTime);
        nextDaily.setText(Reports.nextDailyText(this));
        String ev = s.noticesEvery >= 60 ? (s.noticesEvery / 60) + (s.noticesEvery == 60 ? " hour" : " hours") : s.noticesEvery + " min";
        everyLine.setText("Send collected notices every " + ev + " (important ones ‼️ at once):");
    }

    private void saveChecked() {
        readUi();
        k.save(this);
        List<String> issues = k.check();
        refresh();
        if (issues.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("✅ Saved")
                    .setMessage("Everything looks right. Press Send a test to make sure messages arrive.")
                    .setPositiveButton("Send a test", (d, w) -> sendTest()).setNegativeButton("Later", null).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Saved — but please check")
                .setMessage("• " + String.join("\n• ", issues)).setPositiveButton("OK", null).show();
    }

    private void sendTest() {
        readUi();
        k.save(this);
        toast("Sending a test…");
        Reports.sendNow(this, Reports.testMessage(this), (t, ok) -> {
            new AlertDialog.Builder(this).setTitle(ok ? "✅ Test sent" : "Test result")
                    .setMessage(t + (ok ? "\n\nCheck your Telegram / inbox (and the Spam folder the first time)." : ""))
                    .setPositiveButton("OK", null).show();
            refresh();
        });
    }

    private void sendFull() {
        readUi();
        k.save(this);
        toast("Building the full report…");
        Reports.sendFullReportNow(this, (t, ok) -> {
            new AlertDialog.Builder(this).setTitle(ok ? "📊 Full report sent" : "Full report").setMessage(t)
                    .setPositiveButton("OK", null).show();
            refresh();
        });
    }

    private void checkToken() {
        readUi();
        String tok = k.tgToken;
        if (!ReportText.tokenOk(tok)) {
            botLine.setText("❌ That doesn't look like a bot token. It looks like 123456789:AAH… — copy it from @BotFather.");
            botLine.setTextColor(RED);
            return;
        }
        botLine.setText("Checking…");
        botLine.setTextColor(GREY);
        new Thread(() -> {
            String[] r = Reports.checkToken(tok);
            runOnUiThread(() -> {
                if ("1".equals(r[0])) {
                    k.tgBot = r[1];
                    k.save(this);
                    refresh();
                    toast("✅ Token works: @" + r[1] + ". Now open your bot and press Start.");
                } else {
                    botLine.setText("❌ " + r[1]);
                    botLine.setTextColor(RED);
                }
            });
        }, "check-token").start();
    }

    private void findChats() {
        readUi();
        String tok = k.tgToken;
        if (!ReportText.tokenOk(tok)) {
            toast("Paste your bot token first (step 1)");
            return;
        }
        toast("Looking for chats…");
        new Thread(() -> {
            String[] err = new String[1];
            List<Reports.Chat> chats = Reports.findTelegramChats(tok, err);
            runOnUiThread(() -> {
                if (chats == null || chats.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("No chat found yet").setMessage(err[0])
                            .setPositiveButton("Open my bot", (d, w) -> open(ReportText.botLink(k.tgBot)))
                            .setNegativeButton("OK", null).show();
                    return;
                }
                String[] items = new String[chats.size()];
                for (int i = 0; i < items.length; i++) items[i] = chats.get(i).toString();
                new AlertDialog.Builder(this).setTitle("Send reports to which chat?")
                        .setItems(items, (d, which) -> {
                            Reports.Chat c = chats.get(which);
                            building = true;
                            chat.setText(c.id);
                            tgOn.setChecked(true);
                            building = false;
                            readUi();
                            k.tgChatName = c.name + " (" + c.kind + ")";
                            k.save(this);
                            refresh();
                            toast("✅ Chosen: " + c.name + ". Now press Send a test.");
                        }).show();
            });
        }, "find-chats").start();
    }

    private String script() {
        readUi();
        k.save(this);
        return ReportText.appsScript(k.mailTo, k.mailSecret);
    }

    private void copyScript() {
        if (!ReportText.emailOk(mailTo.getText().toString())) {
            toast("Type the address that should receive the reports first");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("FB Auto script", script()));
            toast("✅ Script copied. Paste it at script.google.com (step 2).");
        } catch (Exception e) {
            shareScript();                          // copying failed: send it as a file/message instead
        }
    }

    private void shareScript() {
        if (!ReportText.emailOk(mailTo.getText().toString())) {
            toast("Type the address that should receive the reports first");
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "FB Auto — Google Apps Script for email reports");
        i.putExtra(Intent.EXTRA_TEXT, script());
        startActivity(Intent.createChooser(i, "Send the script to yourself"));
    }

    private void pickTime() {
        int m = Prefs.parseTime(k.dailyTime);
        if (m < 0) m = 11 * 60 + 50;
        new TimePickerDialog(this, (v, hh, mm) -> setDailyTime(String.format(Locale.US, "%02d:%02d", hh, mm)),
                m / 60, m % 60, true).show();
    }

    private void setDailyTime(String t) {
        readUi();
        k.dailyTime = t;
        k.save(this);                             // saves straight away
        refresh();
        toast(Reports.nextDailyText(this));
    }
}
