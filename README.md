# Health Sync (Samsung Health → Health Connect → Supabase)

A tiny Android app. It reads workouts, daily totals and every other
record type (weight, body fat, sleep, heart rate, ...) from Health Connect, which Samsung Health writes to, and sends
them to your own Supabase project every ~2 hours and whenever you open the app.

## 1. Database
Run `supabase/001_workouts.sql`, then `supabase/002_all_records.sql`, once in the Supabase project (Claude can do this).
It makes a private `health` schema (`workouts`, `daily_activity`, `records`,
`daily_series`) that the public API can't read, plus two functions, `sync_health` and
`sync_health_records`, that the app calls with its own random token. The first phone that syncs registers its token; others are refused.
To pair a new phone: `delete from health.sync_device;` then sync from the new phone.

## 2. Build the APK (pick one)
- **Android Studio:** File > Open this folder, wait for Gradle sync, then
  Build > Build App Bundle(s) / APK(s) > Build APK(s). The file is at
  `app/build/outputs/apk/debug/app-debug.apk`. Or plug in the phone with USB
  debugging on and press Run.
- **GitHub:** push this folder to a private repo. The "Build APK" action builds it;
  download `health-sync-apk` from the run's Artifacts.

## 3. On the phone
1. Samsung Health > Settings > Health Connect: allow Samsung Health to write
   everything you want synced.
2. Copy the APK to the phone and open it (allow "Install unknown apps" for your
   file manager when asked).
3. Open Health Sync. Paste the Supabase project URL and the publishable key
   (Supabase > Project Settings > API Keys). Tap **Save settings**.
4. Tap **Allow Health Connect access** and choose Allow all, including reading
   in the background and past data.
5. Tap **Sync now**. The first sync sends the last 30 days.
6. Tap **Import full history** once to send everything older than 30 days. Allow
   "Access past data" if asked, and keep the app open until it says it's finished.
   If it stops, tap it again and it carries on.
7. Optional, for reliable background sync: Settings > Apps > Health Sync >
   Battery > Unrestricted.

## Notes
- `health.records` has one row per reading; `health.daily_series` packs dense data
  (heart rate, steps, ...) into one row per day. Units are in the key or `unit` column.
- Workout GPS routes and medical records (FHIR) aren't synced.
- Samsung Health may not write calories or distance for every workout; those
  fields stay empty when it doesn't.
- Deleted workouts aren't removed from Supabase.
- No keys are stored in this code; the app keeps them in its private storage.

## Food widget (v1.1)
- Long-press the home screen > Widgets > Health Sync > **Today's food**, drag it out,
  and resize it to 4 x 3 or taller to see today's foods under the macro bars.
- The ring shows calories left against the day's target; the bars show protein,
  carbs and fat. Targets live in `health.targets` (a row with `day` null is the
  default; a row for a date overrides it that day).
- Tap **+** to type or dictate a food. It goes to `health.food_queue` as
  `pending` and shows on the widget as Pending until Claude turns it into
  `health.food_log` rows and marks it `processed`.
- The phone uses only `health_today`, `health_queue_food` and
  `health_cancel_queued`, which check the device token (`supabase/003_food_widget.sql`).
- **5. Keep syncing in the background** asks Android to stop limiting the app's
  battery use, which Samsung phones often do. Background sync now runs hourly.

## Dashboard and exercise allowance (v1.2)
- Opening the app shows a dashboard: calories left (with today's exercise
  allowance), macros, today's food and workouts, and 7, 14 or 30-day charts of
  calories eaten against target, workout calories, steps, weight and body fat.
  It syncs Health Connect each time it opens. Setup and sync buttons are under
  **Settings**.
- Exercise allowance (`supabase/004_exercise_allowance_dashboard.sql`): on days
  without a manual row in `health.targets`, the target is the default plus half
  the calories that day's workouts burned (total burn minus resting burn),
  rounded to 10 kcal and capped at 400 kcal, split about 3/4 carbs and 1/4 fat.
- CI signs every build with one cached key (`healthsync-debug-key-v1`) so new
  APKs install over old ones, and posts the key fingerprint as a commit status.
