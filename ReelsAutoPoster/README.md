# Digital Random | FB Auto (Android)

**FB Auto** posts videos from one folder to **Facebook Reels**, in random order, on a daily schedule,
by operating the Facebook app on the phone (Android accessibility).

One screen: an **earnings dashboard** on top, then four choices + START.

**Earnings dashboard**: latest amount from Facebook's Professional dashboard, change since the
previous day, 30-day chart, reels today/total, Refresh button, editable earnings link. Updates by
itself every 6 hours after a reel and whenever you open your earnings in Facebook.

Choices:
1. **Video folder**
2. **When**: post 1 reel every X hours/minutes · reels per day · start time
3. **Caption**: same-name `.txt` file (falls back to the name) or the video's file name
4. **After posting**: move to `Posted` folder · delete · keep (starts over when all are posted)

## Build the APK (GitHub)
1. New repository → **Add file → Upload files** → drag the `ReelsAutoPoster` folder → Commit.
2. If Actions shows "Get started with GitHub Actions": **set up a workflow yourself**,
   name it `build-apk.yml`, paste `.github/workflows/build-apk.yml` from this folder, Commit.
3. Actions → finished ✅ run → Artifacts → **ReelsAutoPoster-apk**.

## How a reel is posted
Facebook's official share-to-Reels intent (`com.facebook.reels.SHARE_TO_REEL`) → tap Next →
type caption → tap Share now → follow Facebook's upload notification (Retry once on failure) →
move/delete/keep. If Facebook doesn't accept the Reels share, the app falls back to Facebook's
reel share target, then a normal video share.

## Tests
- `app/src/test`: schedule maths and earnings reading ($, US$, €, ៛; ignores feed posts).
- `app/src/androidTest` + `fakefb/` (test-only stand-in for Facebook, never install it on a phone):
  reel with .txt caption + move, name caption + delete, keep + random without repeats + start over,
  failed upload + Retry, empty folder, earnings read ($12.34). Runs on Android 11 and 14 emulators in GitHub Actions.
