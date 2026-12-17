# Facebook Auto Post ("FB Auto") v4.9 — by Digital Random (Android)

**FB Auto** posts random videos (Reels), photos or text from folders on the phone to Facebook, on a daily
schedule or with "Post now", by operating the **full Facebook app** (`com.facebook.katana`) through Android
accessibility. Top bar: **Facebook Auto Post**.

It is built from **FB Lite Auto v2.4** (same features, logging, per-type settings and tested flows), switched to
the full Facebook app. App ID `com.autopost.reels`, version 4.0 (versionCode 40), so it replaces FB Auto v3.4.
FB Lite Auto (`com.autopost.lite`) can stay installed next to it.

## What it does
- **What to post:** tick list ☑ 🎬 Videos (Reels) · ☑ 🖼 Images (Photos) · ☐ 📝 Text. Each ticked type runs on
  **its own schedule**, with its own folder, When to post, Caption and After posting (tap 🎬 / 🖼 / 📝 to see and
  change that type's settings).
- **Posts go to** the profile/Page that Facebook is using at that moment. To post as a Page, switch to it in
  Facebook yourself and leave it there.
- **Caption:** same-name `.txt` (falls back to the file name) or the file name; a leading "0123." / "0124-" is
  removed. Text posts: coloured background random / fixed number / none (texts over ~130 characters go out plain).
- **After posting:** move to `Posted` · delete (asks first) · keep (starts over when all are posted).
- **Earnings dashboard**, **Control centre** (START/STOP · POST 1 NOW · ⏹ STOP ALL JOBS), **Recent posts**,
  **Log** with 📋 Copy the whole log.
- The screen is locked after every posting job.

## How a post is made in full Facebook
1. Wake + unlock (no secure lock), then a **fresh start**: Back to Facebook's home (old drafts answered with
   Discard), Home, close Facebook (unless an earlier upload is still running).
2. Hand the item to Facebook, in this order (the next way is tried only **before** Post/Share):
   - **Videos:** Reels share target → official `SHARE_TO_REEL` (optional App ID) → plain video share
     (the way that worked last time goes first) → **composer route**.
   - **Images:** photo share → **composer route**.
   - **Text:** home → What's on your mind? → text → background → Post.
   - *Composer route:* the item is copied into the gallery (`Movies/FB Auto` or `Pictures/FB Auto`) as the newest
     item → home → **What's on your mind?** → **Photo/video** → our tile → Next/Done → caption → **Post**.
3. Pop-ups with a known answer are closed, the caption is typed (never twice), then **Post/Share is tapped once**.
4. Facebook's upload notification is followed (Retry once on failure).
5. File moved/deleted/kept, gallery copy removed after 30 min, earnings checked every 6 h, screen locked.

A share that lands on a caption-only screen with no Post/Share/Next for 30 s counts as a dead end, and the next
way is tried. Every tap, typed text and Back/Home/Recent/Lock press is written to the Log **before** it is done,
with what was seen on each screen ("🔎 …").

## Profile/Page name and earnings (v4.1)
- **Now posting as:** when the app opens it asks "Read the Page name from Facebook?" (Read it / Not now,
  "Remember my choice"; change it later on the card: ask me / read automatically / don't read). Reading opens
  Facebook's ☰ Menu (fb://bookmarks when there's no Menu button) and takes the **active** profile/Page — the one
  labelled "MUO Feed, see your profile" — never "Yara Sim, switch into your profile" (your account). If that label
  is missing it opens the ⌄ profile switcher and takes the one with ✓. Then it comes back and shows it big.
- **Earnings:** Facebook's dashboard link first; if that doesn't show the dashboard → ☰ Menu (the button named
  "Menu", else `fb://bookmarks`, else the ☰ icon found on the screen picture) → "See more" if needed →
  **Creator Dashboard** / Professional dashboard → Earnings. The home feed is never scrolled; every screen seen is
  logged ("🔎 Earnings: …").

## Notification access (upload tracking)
Android has no pop-up for notification access; apps can only open the Settings switch. FB Auto asks with a
dialog when it opens and access is off (it opens FB Auto's own switch on Android 11+), shows ✅/⚠️ status at the top,
asks Android to restart the watcher if it's allowed but not running, and warns in the Log when a post starts without
it. Greyed-out switch (Android 13+, app installed from an APK): Settings → Apps → Facebook Auto Post → ⋮ →
Allow restricted settings.
A **🔔 Notification access** button is always at the top of the main screen (and in Details & advanced). The app
checks for its own watcher exactly: an older FB Auto's grant that is still listed doesn't count — switch FB Auto OFF
and ON in that screen.

## Which version is running? (v4.5)
- The version is shown under the title ("by Digital Random · v4.9").
- The Log is kept in a file: it survives updates and restarts. Each time the app opens it writes
  "📱 FB Auto v4.9 opened · Accessibility: on/OFF · upload tracking: on/off".
- "Ready: FB Auto vX can operate Facebook" appears only when Accessibility connects. **After every update switch FB
  Auto OFF and ON in Accessibility** — until then the app can't operate Facebook (it can't read the Page name either;
  the Page-name card says so in red).

## Changing the schedule during the day (v4.9)
"Posts per day" counts scheduled posts of that type today. When you change a type's When to post (every, hours/
minutes, posts per day, start time), that type's count starts again from 0, so every time shown under "Every day at"
posts. The Log says "📅 New schedule for Photos (03:13, 03:15) — today's scheduled count starts again from 0".
A posting time that already posted is still never posted twice.

## Counts per type (v4.9)
Posts today and total posts are counted separately for 🎬 Reels, 🖼 Photos and 📝 Text: under the hero numbers,
in the Earnings card ("📊 Today: 🎬 1 · 🖼 2 · 📝 0 / 📈 Total: …"), in the status line ("scheduled today 🖼 2/2 ·
🎬 1/3") and with an emoji in Recent posts. Per-type totals start with v4.8 (older posts are in the overall total).

## 📣 Reports by Telegram & email (v4.9)
Main screen → **📣 Set up reports**. Messages go to **your own Telegram bot** and **your own Gmail** (through a small
Google Apps Script you paste once). No other servers. Code: `Reports.java` (engine), `ReportText.java` (message
format, splitting, checks, the script), `Notices.java` (sorting Facebook's notices), `ReportsActivity.java` (setup).

**Setup (step by step on the screen)**
- Telegram: Open @BotFather → /newbot → paste the token → **Check token** (shows your bot's name) → **Open my
  bot** → Start (or add it to a group / make it a channel admin) → **🔎 Find my chat ID** → pick → **Send a test**.
- Email: type the address → **📋 Copy the script** (or **📤 Send it to myself** to open it on a computer) →
  script.google.com → paste → run **authorize** → Deploy as Web app (Execute as: Me, Who has access: Anyone) → paste
  the /exec URL → **Send a test**. The script only sends to that address and only with the 18-character secret.
- **Save** checks: token looks like 123456789:AAH…, a chat is chosen, the URL is a script.google.com /exec address,
  the email is valid, and warns when no notice type is ticked. Changes are also kept automatically.

**What is sent**
| Message | When |
|---|---|
| ✅ Posted | after every successful post — after its file step and (at most every 30 min) a fresh earnings read |
| ❌ Post failed / ⚠️ Check Facebook (may be live) / 🔐 Not logged in (≤ every 3 h) | when a post ends badly |
| 📁 Posted, but the file step failed | moving/deleting the original failed (also the delayed 15-min one) |
| ⚠️ Running low / 🚫 Folder empty | fewer than N left (per type, 0 = off): once a day; empty: once |
| 🛠️ Problem | any other ⚠️ line in the Log (Accessibility off when a post was due, folder access…), same one ≤ every 6 h |
| 🔔 / ‼️ Facebook notices | Facebook's own phone notifications, sorted (©️ 🚫 ⛔ 🔐 at once; 📉 💰 ⚖️ ℹ️ every 15 min–12 h) |
| 👀 Now watching | first time notices are on: what is already there (up to 10) |
| 📊 Full daily report | once a day at your time (or as soon as the phone is back on); reads earnings first |
| ✅ Test message | Send a test |

Daily report: Summary · Earnings · Each post today · Failures (+ older since the last report) · Next 24 hours ·
Folders (left, days left, ⚠️ RUNNING LOW) · Facebook notices · Activity (7 days, this month, all time) · Problems
grouped (×n) · Settings.

**Sending:** every message goes to the outbox (up to 50); failures are retried after 1, 2, 4 … minutes (at most
hourly) for 2 days, then dropped and logged. Telegram messages over 3,900 characters are split (1/3), (2/3)… with the
Page line on each. Errors are explained in plain words (wrong token, chat not found, wrong secret…). Status per
channel and the number waiting show on the main screen and the Reports screen.

**Different from the browser version:** Facebook notices come from Facebook's notifications on the phone (no page is
opened, nothing is marked as read; needs 🔔 Notification access). There is no "Page status page" reader, and no
backups (FB Auto has none). Reports go out while the phone is on and FB Auto may run in the background.

## Build the APK (GitHub)
1. New repository → **Add file → Upload files** → drag the contents of the `FBAuto` folder → Commit.
2. Actions → the finished ✅ run → Artifacts → **FBAuto-apk** (`FBAuto.apk`).
3. The emulator tests (Android 11 and 14) run against `:fakefb`, a stand-in Facebook app with the package
   `com.facebook.katana`. **Tests only — never install it on a phone.**

The APK is signed with the key in `app/fbauto.keystore`, so every later build installs over this one.
The first install may need FB Auto v3.4 uninstalled first if v3.4 was signed with a different key.

## After installing
1. Accessibility → **FB Auto** ON. After every update switch it **OFF and ON** again (screen-picture permission).
2. Notification access ON (upload tracking), battery "run in background".
3. Facebook installed, signed in, switched to the profile/Page to post as.
4. The Log should say "Ready: FB Auto v4.9 can operate Facebook".

## Tests
- `app/src/test` (24): schedule maths, per-type settings, earnings reading, label cleaning, route order,
  Recent-apps card rule, screen-picture finders on made-up screens.
- `app/src/androidTest` (emulator): reel via Reels share, **dead-end share → composer route**, name caption +
  delete, keep/no repeats, failed upload retried, empty folder, earnings, Post now vs daily limit,
  wake/unlock/lock, same slot never twice, picked item never twice, photo with caption, text backgrounds,
  lock when the screen was already on, Android pop-up, stop all jobs mid-post, posts to the open profile,
  fresh start discards an old draft, Reels + Photos each on their own schedule.

## Not built (on purpose)
Random "human-like" scrolling of Home/Video/Notifications to make Facebook treat the automation as a person. That
would mean getting around Facebook's automation checks. Safer: fewer posts per day, real captions, or Meta
Business Suite's own scheduler.
