# Open questions & judgment calls

Things I decided without asking so I could keep moving. Reviewed on 2026-11-25: everything below was
accepted as-is except Q-S1, which changed as noted.

## Start dates (v0.3.0)

- **Q-S1. Moving a start date — decided (v0.7.1):** the start date can move only while the habit is in
  setup *and* nothing has been logged for it yet.

## History & backups (v0.3.0)

- **Q-H1. Restore safety copies.** Restoring a backup first saves your current data to the app's private
  storage (newest 5 kept). There's no button to get back to that copy yet; it's a safety net I can
  recover with you if needed. *Alternative:* add "Undo last restore" in Settings.
- **Q-H2. Settings aren't in backups.** Theme and (later) the reminder time aren't part of the JSON
  export. *Alternative:* include them.
- **Q-H3. History trend.** The "daily habits completed" chart on the History tab only covers daily habits
  (weekly/monthly ones don't have a per-day result). Days where nothing was decided yet (e.g. today
  before anything is done) show no bar.
- **Q-H4. Archived habits' stats** are computed up to the day they were archived, so archiving doesn't
  turn the following days into misses.

## Nightly reminder (v0.4.0)

- **Q-R1. On by default.** The reminder is on at 21:00 and the app asks for notification permission
  once, on first launch after updating. Turn it off or change the time in Settings → Reminders.
- **Q-R2. Weekly/monthly "at most" habits** (e.g. "at most 3 drinks a week") are listed on the
  second-to-last day only if nothing at all has been logged that period, since an empty period counts as
  a miss. *Alternative:* never list them.
- **Q-R3. "Done" button** on the notification appears only when exactly one done/not-done habit is left
  (with several, it'd be unclear which one it marks). Tapping the notification opens Today.
- **Q-R4. Battery optimization.** The reminder uses an exact alarm, which fires on time even in Doze, so
  I haven't added a prompt to exempt KeepUp from battery optimization. If reminders ever arrive late,
  tell me and I'll add it.

## Health Connect steps (v0.5.0)

- **Q-A1. No manual adjustments on automatic habits.** Step habits only take values from Health Connect;
  the "+" and Log buttons are hidden. (The design doc listed manual adjustments as optional; I left them
  out to keep auto data trustworthy.) *Alternative:* allow a manual "+steps" entry on top.
- **Q-A2. Days without step data are misses,** consistent with the strict rule. If Health Connect has
  nothing for a day (phone off, step app not syncing), that day counts as missed once it's past the 2-day
  settle window.
- **Q-A3. When syncing happens:** when you open the app, right before the 9pm reminder, from Settings →
  Sync now, and roughly hourly in the background. Background reads need Health Connect's "read in
  background" permission, which KeepUp requests when your Health Connect version supports it.
- **Q-A4. No backfill before the start date.** A new step habit starts counting from its start date,
  even though Health Connect may have older steps.

## Screen time & app groups (v0.6.0)

- **Q-U1. What counts as screen time.** The sum of time every app is in the foreground, excluding home
  screens (launchers) and System UI, measured from Android's usage events. It may differ a little from
  Digital Wellbeing, whose exact method isn't public. Compare the two for a few days and tell me if the
  gap is big.
- **Q-U2. No usage means zero.** Once Usage access is allowed, a day with no recorded usage is a real 0
  minutes, so "at most" screen-time habits complete on it, unlike manual "at most" habits, which need
  Log 0.
- **Q-U3. Minutes unit.** Screen-time habits use the Minutes unit, displayed as durations ("2h",
  "1h 25m") since v0.7.0 (see Q-P3).
- **Q-U4. App groups are shared.** One group can back several habits (e.g. daily and weekly limits on
  "Social"). Editing a group's apps changes what's counted from the next sync on; days already outside
  the 2-day window keep their values.
- **Q-U5. Backups now include app groups and saved per-app usage** (backup format version 2). Older
  backups still restore.

## Polish & widget (v0.7.0)

- **Q-P1. Widget contents.** Shows all of today's habits (daily first, then weekly/monthly) with the
  same one-tap actions as the Today screen; tapping a name opens the app. It refreshes whenever data
  changes while KeepUp is running, and otherwise at least every 30 minutes (Android's minimum), so after
  midnight it can show yesterday for up to half an hour. *Alternative:* daily habits only, or a smaller
  "x of y done" widget.
- **Q-P2. Reordering** lives in Settings → Reorder habits (up/down arrows). Unfinished habits still float
  above finished ones on Today; the order applies within each group.
- **Q-P3. Minutes shown as durations.** The built-in Minutes unit displays as "1h 25m"; you still type
  plain minutes when logging. Custom units are unaffected.
- **Q-P4. Duration input** (typing "1:25") isn't implemented; tell me if you'd use it.

## Redesign (v0.8.0)

- **Q-V1. Monthly thresholds.** Daily habits: Sprout at 1 week, Sapling 1 month, Oak 3 months,
  Silverbough 1 year, World Tree 3 years. Weekly habits: 1, 4, 13, 52, 156 weeks. A monthly streak can't
  hit "1 week", so monthly habits use 1, 2, 3, 12, 36 months.
- **Q-V2. Icon switching on stock launchers.** The icon changes when you leave KeepUp (switching while
  it's open can close it). On some launchers, changing the icon can remove
  KeepUp from the home screen, so you'd re-add it from the app drawer. If that happens on each level-up and
  bugs you, turn off Settings → App icon follows your best streak (fixed Silverbough icon).
- **Q-V3. Week strip rings** show the share of *daily* habits completed each day; weekly/monthly habits
  don't have a per-day result.
- **Q-V4. Old habit colors** chosen before v0.8.0 are kept in the database (and in backups) but no longer
  used; colors come from the streak stage.

## Avoid habits

- **Q-AV1. Weekly and monthly Avoid habits** need just one Avoided check-in per period: one check-in marks the
  week as avoided so far, and any slip that week misses it. The card still offers a daily check-in.
  *Alternative:* require a check-in every day of the period.
- **Q-AV2. Which habits count as Avoid.** Any manual habit whose goal is "at most 0" is treated as Avoid,
  including existing ones, so a habit set up as "at most 0 times" switches over automatically. A slip is
  recorded as 1 in the habit's unit.
- **Q-AV3. Other limits** ("at most 2 coffees") still wait until the day ends before they count as done.
  Their bar now shows how much of the limit is left instead of how much was used.

## Goals that change over time

- **Q-R1. Editing a ramping goal restarts its count.** Changing the step, interval or cap starts a new goal
  version next period, from the target shown in the form (the one earned so far), with the count at 0.
  Opening the editor and saving without changes keeps everything as is.
- **Q-R2. Interval choices.** Daily habits step after N days or N weeks; weekly habits after N weeks;
  monthly habits after N months. "1 week" on a daily habit means 7 completed days in a row.
- **Q-R3. "Done on N days" goals** stop stepping at 7 days a week or 28 days a month, even without a cap.
- **Q-R4. Step-up notice** is a small "goal up!" (or "limit down!") on the Today card for the first day,
  week or month at the new target, and "(new goal)" in the nightly reminder. *Alternative:* a separate
  notification when a step is earned.

