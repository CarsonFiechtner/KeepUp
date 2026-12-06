# KeepUp — Technical Design

This document describes how KeepUp is built **today**: its architecture, the main algorithms, the data
model, background work, integrations, build and release, testing, and the tradeoffs behind each choice.
It ends with known limitations and next steps.

Related documents:

- [`DESIGN.md`](DESIGN.md) — the original product design and requirements (goals, user stories,
  milestones). Written before implementation; its §17 records decisions made along the way.
- [`QUESTIONS.md`](QUESTIONS.md) — judgment calls made during implementation, with alternatives.
- [`../README.md`](../README.md) — features, install and development quick start.

---

## Contents

1. [Overview](#1-overview)
2. [Principles and constraints](#2-principles-and-constraints)
3. [Code layout](#3-code-layout)
4. [Domain model](#4-domain-model)
5. [Core algorithms](#5-core-algorithms)
6. [Data layer](#6-data-layer)
7. [Write path and integrity rules](#7-write-path-and-integrity-rules)
8. [UI architecture](#8-ui-architecture)
9. [Automatic tracking](#9-automatic-tracking)
10. [Background work: reminder, sync, widget, app icon](#10-background-work-reminder-sync-widget-app-icon)
11. [Backup, export and restore](#11-backup-export-and-restore)
12. [Build, CI and release](#12-build-ci-and-release)
13. [Testing](#13-testing)
14. [Key tradeoffs](#14-key-tradeoffs)
15. [Known limitations and risks](#15-known-limitations-and-risks)
16. [Next steps](#16-next-steps)

---

## 1. Overview

KeepUp is a single-user, offline-first Android habit tracker. Users define habits that repeat **daily,
weekly or monthly**, measured as **done / not done** or **an amount in a unit** (built-in or custom), with an
**"at least"** or **"at most"** goal. Values are logged by hand or pulled automatically from **Health
Connect** (steps) and Android's **Usage Stats** (total screen time, or time in a named group of apps).

Two ideas shape most of the design:

- **Strict, trustworthy history.** Only today can be logged or edited; goal changes apply from the next
  period; a period with no data is a miss. Streaks therefore mean something, and the code enforces
  this centrally rather than relying on the UI.
- **Streaks that grow.** A streak advances through six stages (Seed, Sprout, Sapling, Oak, Silverbough,
  World Tree). The stage drives the habit's color, its badge, and the launcher icon.

There is no server and no account. All data lives in a local SQLite database; backups are files the user
exports, plus Android Auto Backup.

## 2. Principles and constraints

| Principle | Consequence |
|---|---|
| Offline, private by default | No network permission is needed for the app's own features; no analytics or crash reporting. Health and usage data never leave the device unless exported. |
| One place for rules | Evaluation, streaks, stages and locking rules live in a pure Kotlin module with exhaustive JVM tests. |
| Data loss is the worst failure | Exported Room schemas, migration tests, a lossless JSON export, a restore that first snapshots current data and runs in one transaction. |
| Sideloaded distribution | Signed GitHub Releases installed via an updater such as Obtainium. This permits `USE_EXACT_ALARM` and `PACKAGE_USAGE_STATS`, which Play policy restricts. |
| Modern minimum SDK | `minSdk 34` (Android 14): Health Connect is part of the OS, and older code paths (permissions, notifications, alarms) are unnecessary. |

## 3. Code layout

Two Gradle modules:

```
:core:domain   Pure Kotlin (JVM). No Android dependencies. Fast unit tests.
  domain/model        Habit, Goal, MeasureUnit, Entry, HabitSource, AppGroup, enums
  domain/period       Period, PeriodRange, PeriodCalculator (anchored periods)
  domain/evaluation   HabitEvaluator, StreakCalculator, StreakStage, HabitHistory, ValueMath
  domain/rules        HistoryLock (integrity rules)
  domain/reminder     ReminderPlanner (what the nightly reminder lists, when it fires)
  domain/usage        UsageAggregator (usage events → foreground time per day per app)

:app           Android application
  data/db             Room entities, DAOs, database, mappers, converters
  data/repo           HabitRepository, EntryRepository, AppGroupRepository
  data/prefs          SettingsRepository (Preferences DataStore)
  data/export         ExportService (JSON), CsvExport, ImportService (restore)
  domainops           HabitActions: the single write path for user actions
  autotrack           StepsSource / UsageSource (+ Android implementations), AutoTrackingSync, SyncWorker
  reminders           ReminderScheduler (AlarmManager), ReminderReceiver, ReminderNotifier
  launcher            AppIconManager (activity-alias switching), AppIconUpdater
  widget              Glance home-screen widget and its actions
  ui/…                Compose screens, view models, pure state builders, theme, stage art
  di                  Hilt modules
tools/gen_stage_art.py  Generates the stage illustrations and launcher icons (VectorDrawables)
```

**Stack:** Kotlin 2.4, Jetpack Compose + Material 3, Hilt, Room, Preferences DataStore, WorkManager,
Glance, Health Connect client, kotlinx.serialization, Navigation Compose with type-safe routes. Build: AGP 9
(built-in Kotlin), Gradle 9, version catalog, KSP.

**Why only two modules:** the domain module isolates the logic that must be correct and tested on the JVM.
Splitting the app further (feature modules) would add build overhead without benefit for a single-developer
app of this size.

## 4. Domain model

```
MeasureUnit(id, name, label, kind: BINARY|NUMBER, decimals 0..3, quickAddStep, isBuiltin)
Goal(direction: AT_LEAST|AT_MOST, target, effectiveFrom: LocalDate, ramp: GoalRamp?)
GoalRamp(step > 0, everyPeriods >= 1, cap?)
Habit(id, name, description?, icon (emoji), color*, period: DAILY|WEEKLY|MONTHLY,
      anchorDate, unit, goals: List<Goal>, source: HabitSource, archivedAt?, sortOrder, createdAt)
HabitSource(type: MANUAL|HEALTH_STEPS|USAGE_SCREEN_TIME|USAGE_APP_GROUP, appGroupId?)
Entry(id, habitId, date: LocalDate, loggedAt: Instant, value, note?, origin: MANUAL|HEALTH_CONNECT|USAGE_STATS|IMPORT)
AppGroup(id, name, packages)
```

\* `color` is stored but no longer used for display since v0.8.0; colors follow the streak stage.

- **Binary habits are numeric habits.** "Done" is a value of 1, and the goal for a daily binary habit is
  "at least 1". A weekly binary habit with target 3 means "done on 3 days a week", because toggling
  allows at most one entry per day. One evaluation engine serves every habit type.
- **Avoid habits are "at most 0" habits.** `Habit.isAvoid(periodStart)` is true for a manual habit whose
  goal in force is "at most 0" (`Goal.isZeroLimit`); there is no separate flag or column. Each day is
  checked in as **Avoided** (an entry of 0) or **Slipped** (an entry of 1). Because it's derived from the
  goal, an existing "at most 0" habit becomes an Avoid habit automatically, and switching between Avoid
  and an amount limit is an ordinary goal edit.
- **Goals are versioned.** Each goal has an `effectiveFrom` date. A period is evaluated with the goal in
  force on the period's **start** date, so raising a target never rewrites past results.
- **Goals can ramp.** A goal version may carry a `GoalRamp`: the target moves by `step` (up for "at
  least", down for "at most") after `everyPeriods` completed periods in a row, stopping at the optional
  `cap` (limits never go below 0). Avoid goals and daily done/not-done goals never ramp. See §5.2.
- **`anchorDate`** is the habit's start date (today or later at creation). It anchors weekly and monthly
  periods and starts the first period.
- **Dates vs instants.** "Which day does this count toward" is a `LocalDate` (stored as an epoch day).
  `loggedAt` is an `Instant`, kept for display and ordering only. Time-zone changes therefore never move
  an entry to another day.

## 5. Core algorithms

### 5.1 Anchored periods (`PeriodCalculator`)

- **Daily:** each calendar day.
- **Weekly:** 7-day blocks starting on the anchor's weekday. Period *k* = `[anchor + 7k, anchor + 7k + 6]`.
- **Monthly:** one-month blocks starting on the anchor's day of month. Period *k* starts at
  `anchor.plusMonths(k)`, always computed from the anchor rather than chained, so anchors on the
  29th–31st clamp in short months without drifting (Jan 31 → Feb 28 → Mar 31).
- Dates before the anchor have no period (the habit hadn't started).

*Tradeoff:* per-habit anchors make "this week" mean something different for each habit, so Today shows
"N days left" per habit instead of a shared week header. The benefit is that every period is a full period
from the first day.

### 5.2 Evaluation (`HabitEvaluator`)

The value of a period is the sum of its entries, rounded to the unit's display precision before it is
compared with the target, so `0.1 + 0.2` meets a goal of `0.3`. Status rules:

| Situation | AT_LEAST | AT_MOST |
|---|---|---|
| Period starts in the future | NOT_SCHEDULED | NOT_SCHEDULED |
| Current period, goal met | COMPLETED (early) | IN_PROGRESS (can't be confirmed until it ends); **Avoid** habits with a check-in: COMPLETED (early) |
| Current period, not met | IN_PROGRESS | MISSED as soon as the limit is exceeded, else IN_PROGRESS |
| Past period, met | COMPLETED | COMPLETED **only if the period has at least one entry** |
| Past period, not met, or no entries | MISSED | MISSED |

**"No data is a miss"** is the strictest rule. For a manual "at most" habit (e.g. "≤ 2 coffees") an empty
day could mean zero coffees or a forgotten log, so the user records a zero explicitly with **Log 0**.
Automatic sources write real zeros (e.g. 0 minutes of social media) whenever their data source can be read.

**Avoid check-ins count right away.** An Avoided check-in completes the current period immediately, like
an "at least" goal met early, so it moves to the Done strip and extends the streak. A slip later in the
period still exceeds the limit and turns it into MISSED. Other "at most" habits keep the stricter rule,
since more can still be logged before the period ends.

**Progress bars** (`PeriodResult.fill`): "at least" fills toward the target; "at most" shows how much of
the limit is **left**, so a full bar always means on track, and it drains as the limit is used. On Today,
a missed limit shows a full red bar, and an Avoid habit that isn't checked in yet fills with the share of
the day (or week/month) that has passed (`HabitRowState.elapsed`, from an injected clock refreshed every
10 minutes).

**Earn-it goal ramps.** For a ramping goal version, the target of each period depends on the periods
before it, so `HabitEvaluator.evaluateAll` walks the version's periods in order:

1. The version starts at its own `target` with a count of 0.
2. Each period is evaluated against the current target. COMPLETED adds 1 to the count; MISSED resets it
   to 0 and **holds** the target; IN_PROGRESS and NOT_SCHEDULED leave it alone.
3. When the count reaches `everyPeriods`, the target takes one step (`GoalRamp.next`, rounded to the
   unit's precision, capped at the cap, at 0 for limits, and at 7 / 28 for "done on N days" week / month
   goals) and the count restarts.

The resolved target is returned as `PeriodResult.goal`, so every screen shows the earned target without
knowing about ramps. `PeriodResult.ramp` (`RampProgress`) carries the count so far, the next target
(null once capped) and whether this is the first period at a newly earned target. A new goal version
starts a fresh ramp from its own target. Because it's all derived from the entries, history stays
deterministic: past targets can't change unless past entries do, and they can't.

*Cost:* `evaluate` for one period walks from the version's first period, so screens that evaluate many
single periods (heatmap) are O(n²) for ramping goals; streaks and history use one `evaluateAll` walk.
A few years of daily data stays well under a million cheap steps.

### 5.3 Streaks (`StreakCalculator`)

Walk all periods from the first to the current one: COMPLETED increments the run, MISSED resets it,
IN_PROGRESS and NOT_SCHEDULED are neutral. The current streak is the run at the end, so an unfinished
today never breaks a streak. The best streak is the maximum run. There are no skips, freezes or partial
credit, by design.

*Cost:* O(periods × days per period), recomputed in memory. A few years of daily data is thousands of
cheap iterations; see [§14](#14-key-tradeoffs) on caching.

### 5.4 Streak stages (`StreakStage`)

| Stage | Daily | Weekly | Monthly |
|---|---|---|---|
| Seed | < 7 days | 0 weeks | 0 months |
| Sprout | 7 days | 1 week | 1 month |
| Sapling | 30 days | 4 weeks | 2 months |
| Oak | 90 days | 13 weeks | 3 months |
| Silverbough | 365 days | 52 weeks | 12 months |
| World Tree | 1095 days | 156 weeks | 36 months |

Thresholds are counted in the habit's own periods. Monthly thresholds are compressed at the low end, since
a monthly streak can't reach "one week". `StreakStage.next()` returns the next stage and the periods still
needed, which the detail screen shows ("Your sprout becomes a sapling in 7 days").

### 5.5 History and stats (`HabitHistory`)

All periods up to an "as of" date (today, or the archive date for archived habits, so archiving doesn't
turn later days into misses). Completion rate = completed / (completed + missed); an in-progress period
counts only once completed. The "recent" window is 30 days, 12 weeks or 12 months.

### 5.6 Reminder planning (`ReminderPlanner`)

The nightly reminder lists:

- daily "at least" habits that aren't complete;
- manual "at most" habits with **no entry today**, as a nudge to log 0;
- Avoid habits not checked in yet (reason `CHECK_IN`): daily ones each night, weekly/monthly ones on the
  second-to-last day if the period has no check-in;
- weekly/monthly habits on the **second-to-last day** of their period if not complete ("at most" ones
  only if the period has no data at all);
- never automatic "at most" habits such as screen-time limits, since there is nothing to do about them.

`nextTrigger(now, time)` returns today at the configured time, or tomorrow if that has passed. It is
computed with zoned date-times, so the wall-clock time survives DST changes.

### 5.7 Usage aggregation (`UsageAggregator`)

The input is a stream of RESUMED / PAUSED / SCREEN_OFF events. Track one foreground app at a time:

- a RESUMED for a different app closes the previous session;
- PAUSED for the current app closes it; SCREEN_OFF (screen off, lock, shutdown) closes whatever is open;
- a PAUSED with no preceding RESUME at the start of the range counts from the range start;
- an app still open at the end counts until "now".

Sessions are split at local midnights. Stray pauses and repeated resumes are ignored. The result is
foreground milliseconds per day per package.

## 6. Data layer

### 6.1 Room schema (version 3)

| Table | Key columns | Notes |
|---|---|---|
| `unit` | id, name, label, kind, decimals, quick_add, is_builtin | Built-ins seeded on creation (Done, Times, Minutes, Hours, Steps, Liters, Milliliters, Pages, Kilometers). |
| `habit` | id, period, anchor_date, unit_id → unit (RESTRICT), source_type, source_config, sort_order, created_at, archived_at | `source_config` holds the app-group id for group habits. |
| `habit_goal` | habit_id → habit (CASCADE), effective_from, direction, target, ramp_step?, ramp_every?, ramp_cap? | Unique (habit_id, effective_from). Ramp columns are all null when the goal doesn't ramp. |
| `entry` | habit_id → habit (CASCADE), date, logged_at, value, note, origin, external_key | Index (habit_id, date); unique (habit_id, external_key) for idempotent auto-sync. |
| `app_group`, `app_group_member` | group id, package | Members cascade with the group. |
| `usage_daily` | (date, package) → foreground_ms | Saved at every usage sync (see §9.3). |

- Dates are stored as **epoch days**, instants as **epoch millis**, enums as their names.
- Schemas are exported to `app/schemas/` and committed. v1 → v2 (new tables) and v2 → v3 (nullable ramp
  columns on `habit_goal`) are Room **auto-migrations**, covered by `MigrationTest`. The schemas are bundled into **debug** builds' assets only, because
  Robolectric migration tests can only read app assets.

### 6.2 Reads

Repositories expose `Flow`s. The central read is **daily totals for every habit**
(`SELECT habit_id, date, SUM(value) … GROUP BY habit_id, date`), grouped in memory into
`Map<habitId, Map<LocalDate, Double>>`. A date key exists if and only if the day has at least one entry,
which is how "no data" is told apart from "zero". Today, History, the widget, the reminder and the
app-icon logic all derive their state from this map plus the habit list.

### 6.3 Settings

Preferences DataStore: theme mode, reminder on/off and time, whether notification permission was asked,
last export time, last auto-sync time, whether the app icon follows the streak.

## 7. Write path and integrity rules

Every user-initiated write goes through **`HabitActions`**, which enforces **`HistoryLock`** from the
domain module:

| Action | Allowed when |
|---|---|
| Add an entry (incl. Log 0, Avoided, Slipped) | The entry date is **today**, the habit has started, isn't archived, and isn't automatic. |
| Edit or delete an entry | It's a **manual** entry dated **today**. |
| Change goal (incl. its ramp) | Always, but it takes effect at the **start of the next period**. A second edit in the same period replaces the pending one; editing back to the goal in force cancels it. A changed ramp starts a new version, whose count starts at 0. |
| Change period, unit or source | Only while the habit is **in setup** (its start date is today or in the future). |
| Move the start date | In setup **and** nothing has been logged yet; new date ≥ today. |
| Automatic sources | May update a day only within the **settle window**: today and the 2 days before. |

`HabitActions` throws `HistoryLockedException`; the UI mirrors the rules (disabled fields, hidden buttons)
but is not relied on. The widget and the notification actions use the same path. For Avoid habits,
`markAvoided` (idempotent, used by the notification), `toggleAvoided` (check in or undo, used by the card
and widget) and `logSlip` (replaces today's Avoided check-in with a slip) do nothing to a day that already
has a slip.

*Scope of protection:* the goal is to prevent accidental or impulsive edits, not tampering. The database
file and JSON restore are not cryptographically protected; restore replaces all data wholesale and is not an
editing path.

## 8. UI architecture

- **MVVM with unidirectional data flow.** Each screen's `ViewModel` combines repository flows into one
  immutable `UiState` (`StateFlow`); the composable renders it and sends events back.
- **Pure state builders.** `TodayStateBuilder`, `HistoryStateBuilder` and `HeatmapBuilder` turn
  (habits, totals, dates) into UI state with no Android dependencies, which makes them unit-testable.
  Heavy combining runs on `Dispatchers.Default`.
- **"Today" is a moving value.** View models hold `today` as state, refreshed on resume and by a coroutine
  that wakes at the next local midnight. A `Clock` is injected everywhere: it follows the device's
  current time zone in production and is fixed in tests.
- **Navigation:** Navigation Compose with `@Serializable` routes. There are three top-level destinations
  (Today, History, Settings); the bottom bar is hidden on other screens.
- **Today:** a header with a date picker; a summary card (done/total ring, what's left, best running streak);
  a 7-day week strip of completion rings; habit cards (stacked streak tile on the left with stage art
  above the count—or dimmed Seed art at streak 0—inline habit emoji with title and progress text, one-tap
  action on the right, progress bar); a Done strip; weekly/monthly and upcoming sections. A bottom sheet handles
  exact amounts, notes, and editing today's entries, with undo via snackbar. Avoid habits show an
  **Avoided** button on the card ("Avoided · locks in at midnight" once checked in) and **Avoided** /
  **Slipped** buttons in the sheet.
- **Goal ramps:** in the editor, a **Change over time** switch under the goal sets a ramp: step, "after N days/weeks"
  (daily habits) or N weeks/months, and an optional "Up to" / "Down to". For a ramp in force, the target
  field shows the earned target; saving the form unchanged keeps the version's own start target, so
  opening and saving doesn't reset progress. The Today card adds "goal up!" / "limit down!" in the first
  period at a new target, the log sheet and detail screen show "2 of 7 days at this goal · next 30", the
  detail chart's goal line steps with the target, and the nightly reminder marks "(new goal)".
- **Habit editor:** the tracking type is Done, Avoid, Amount or Auto. Avoid uses the built-in Times unit
  and the goal "at most 0"; after setup it can still switch to and from Amount, since that's a goal edit.
- **Habit detail:** a stage hero with progress to the next stage; stat cards; a 6-month / 1-year heatmap
  (Canvas) for daily habits; a bar chart of recent periods with the goal line (Canvas); a period list for
  weekly/monthly habits; the six-stage growth row; entries; goal history.
- **Theme:** a fixed white/near-black and green Material 3 scheme (no wallpaper-based dynamic color).
  Light/dark follows the system or a user override. Stage colors (sage → mint → leaf → forest → silver →
  gold) have separate light and dark values.
- **Stage art pipeline:** `tools/gen_stage_art.py` holds one declarative spec per stage (paths, circles,
  ellipses, linear and radial gradients). It emits `drawable/stage_N.xml` (in-app art),
  `ic_launcher_stage_N_fg/_bg.xml`, and `mipmap-anydpi/ic_launcher_stage_N.xml` (adaptive icons, with the
  art scaled into the 66 dp safe zone). The same art is therefore used in-app and on the home screen, and
  `StageArtRenderTest` renders every drawable to catch broken XML.

## 9. Automatic tracking

### 9.1 Common design (`AutoTrackingSync`)

```
sources (interfaces)          sync                                   storage
StepsSource ──┐                                                     entry rows
UsageSource ──┼──> AutoTrackingSync.syncAll()  ── upsert by ──────> (habit_id, external_key)
              │     • per habit: days in [max(start, today−2) .. today]
              │     • one entry per day, key "hc:steps:<date>" / "usage:total:<date>" / "usage:group:<id>:<date>"
              └──── usage_daily (per-app totals, saved first)
```

- **Idempotent.** Re-syncing replaces a day's value instead of adding to it.
- **Settle window.** Late data (e.g. a watch syncing steps hours later) can still land within 2 days; older
  days are frozen.
- **Triggers:** Today resuming, right before the nightly reminder, Settings → Sync now, and an hourly
  WorkManager job (`SyncWorker`, which reaches Hilt through an `EntryPoint`). A `Mutex` serializes runs.
- **Automatic habits can't be logged by hand.** This keeps synced data trustworthy (see
  [QUESTIONS.md](QUESTIONS.md) Q-A1).

### 9.2 Health Connect steps

- `aggregateGroupByPeriod` with a one-day `Period` slicer over local date-times. Health Connect
  deduplicates overlapping sources (e.g. phone + watch) according to the user's priority settings.
- Permissions: `READ_STEPS`, plus `READ_HEALTH_DATA_IN_BACKGROUND` when the feature is available (checked
  at runtime). Without background permission, syncs simply happen while the app is open.
- A rationale activity (and the `VIEW_PERMISSION_USAGE` alias) is required by Health Connect even for
  sideloaded apps.
- Reading starts at the habit's start date; older history isn't backfilled.

### 9.3 Usage Stats (screen time and app groups)

- Access is the special app-op `PACKAGE_USAGE_STATS`, granted by the user in system settings. Detection
  checks the app op, then the permission (some versions report `MODE_DEFAULT`), then falls back to a test
  read.
- `UsageStatsManager.queryEvents` maps ACTIVITY_RESUMED / ACTIVITY_PAUSED / ACTIVITY_STOPPED /
  SCREEN_NON_INTERACTIVE / KEYGUARD_SHOWN / DEVICE_SHUTDOWN events onto the aggregator (§5.7). It looks
  back 3 hours before the window so that an app already open at midnight is attributed correctly.
- Android keeps raw events only for a few days, so **per-app daily totals are persisted** in `usage_daily`
  at every sync. Totals are then derived from the saved table, not from events.
- **Total screen time** = all apps except home-screen launchers and System UI. **App groups** sum their
  member packages. Values are stored in minutes and displayed as durations ("1h 25m").
- A launcher-intent `<queries>` element lists apps for the picker without `QUERY_ALL_PACKAGES`.

## 10. Background work: reminder, sync, widget, app icon

**Nightly reminder.** `ReminderScheduler` keeps exactly one exact alarm (`setExactAndAllowWhileIdle`,
`USE_EXACT_ALARM`), falling back to an inexact alarm. `ReminderReceiver` (Hilt `@AndroidEntryPoint`,
`goAsync`) syncs automatic sources, asks `ReminderPlanner` what to list, posts one `InboxStyle`
notification (up to 6 lines plus "+N more"), and schedules the next alarm. It also re-arms after
`BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED` and `MY_PACKAGE_REPLACED`. When exactly one done/not-done
habit is left, the notification has a "Done" action that goes through `HabitActions.markDone`
(idempotent). Avoid habits can be checked in from it: **Avoided** and **Slipped** when it's the only item,
otherwise one **All avoided** button (or "*name*: avoided" for a single Avoid habit among others). After
one of these, the receiver re-posts the remaining items quietly, or removes the notification if none are
left.

**Sync.** An hourly periodic WorkManager job with the KEEP policy; see §9.1.

**Widget.** Glance. It is built from the same `TodayStateBuilder` as the Today screen. Its buttons are
`ActionCallback`s calling `HabitActions` (including an Avoided chip for Avoid habits). It refreshes when data changes while the process is alive (a
debounced collector in `KeepUpApplication`) and otherwise every 30 minutes (Android's minimum).

**App icon.** Six `activity-alias` entries (`launcher.Stage1..6`) target `MainActivity`, each with its own
adaptive icon; exactly one is enabled. `AppIconUpdater` computes the highest stage among active habits'
current streaks (or a fixed Silverbough if the user turned this off). It applies the change only when the
app is **not** visible (`ProcessLifecycleOwner` ON_STOP, or immediately when backgrounded), because changing
the enabled launcher component can close or refresh a visible app. `AppIconManager` enables the new alias
before disabling the others, so a launcher entry always exists.

## 11. Backup, export and restore

- **JSON export** (format version 3): units, habits, goals (with ramps), entries, app groups and saved usage, with
  ISO-8601 dates. It is written through the Storage Access Framework to a location the user picks.
- **CSV export:** one row per entry (date, habit, value, unit, note, origin, logged_at), RFC 4180 quoting.
- **Restore** in two steps:
  1. Parse and validate the file: app marker, schema version ≤ current, referential integrity, enum and
     date formats.
  2. After the user confirms, write the **current** data to `files/backups/keepup-pre-restore-*.json`
     (newest 5 kept), then delete and reinsert all tables, preserving ids, in **one transaction**.
  Version-1 and version-2 files still restore (goals without ramp fields simply don't ramp). A round-trip test checks that export → restore → export is identical.
- **Android Auto Backup** includes the database and DataStore files.
- Settings (theme, reminder time) are not part of the JSON export.

## 12. Build, CI and release

- **Versioning:** `versionName` comes from the release tag (`0.8.0`); `versionCode = major×10000 +
  minor×100 + patch`, so it always increases.
- **Build types:** debug uses the application id suffix `.debug` and the label "KeepUp Dev", so it installs
  alongside the release. Release builds are minified with R8 and resources are shrunk.
- **CI** (`.github/workflows/ci.yml`, every push): `test lintDebug assembleDebug`. It uploads the debug APK
  and the UI-test screenshots as artifacts, and test reports on failure. Lint ignores test sources: lint's
  Kotlin analysis crashes on a Hilt test module, while app sources are fully checked.
- **Release** (`.github/workflows/release.yml`): runs on a pushed `v*` tag, or **manually** with a version
  input (the workflow then creates the tag itself). It decodes the keystore from repository secrets, runs
  `test assembleRelease`, verifies the signature with `apksigner`, and publishes `keepup-vX.Y.Z.apk` as a
  GitHub Release. Tags containing `-` are marked as pre-releases.
- **Signing:** one PKCS12 release key, kept in repository secrets and in an offline copy. Losing it means
  future releases can't install over existing ones.
- **Distribution:** an updater such as Obtainium watches GitHub Releases.

## 13. Testing

| Layer | What's covered | How |
|---|---|---|
| Domain | Anchored periods (incl. month-end clamping, leap years, tiling), evaluation status table, rounding, goal versioning, earn-it goal ramps (steps, holds after a miss, caps, new versions), strict streaks, stages and thresholds, completion rates, history-lock rules, reminder planning and DST-safe scheduling, usage aggregation (midnight splits, switches, screen-off, stray events) | JUnit 4 + Truth on the JVM |
| State builders | Today ordering, sections, Log 0, Avoid check-ins and bar fill, past days, upcoming; history grid and trend; heatmap levels | JVM unit tests |
| Data | Backup round trip and validation, CSV escaping, v1→v2 and v2→v3 migrations, reordering, start-date lock, saving ramps | Robolectric, in-memory Room, Hilt test modules |
| Background | Reminder receiver (notification contents, Done / Avoided / Slipped / All avoided actions, nothing when all done); auto-sync (settle window, idempotency, permissions, usage totals and groups); icon switching | Robolectric + Hilt, fake `StepsSource` / `UsageSource` |
| UI | End-to-end flow: create habits of each kind, log, toggle, open the sheet, detail, history, a future start date, automatic-source form, a past day, dark mode. Writes screenshots. | Robolectric + Compose UI test (native graphics), fixed clock |
| Art | Every stage drawable and launcher icon renders | Robolectric native graphics |

About 130 tests run in CI in roughly 3 minutes.

## 14. Key tradeoffs

| Decision | Chosen | Alternative | Why |
|---|---|---|---|
| Where rules live | Pure Kotlin domain module + single write path | Rules in view models / DAOs | Correctness is the core value; JVM tests are fast and exhaustive; the widget and notifications reuse the same path. |
| Streak/stat computation | Recompute in memory from daily totals | Cached `period_summary` table | Data volumes are small (tens of habits × years); a cache would need invalidation on goal edits, backfills and restores. Revisit if profiling shows a problem. |
| Values | `REAL` + rounding to unit precision on compare | Fixed-point integers | Simpler schema and math; the rounding rule avoids floating-point surprises at the comparison boundary. |
| Weekly/monthly periods | Anchored to each habit's start date | Calendar weeks/months | Every period is a full period; no "partial first week". Cost: no shared "this week" across habits. |
| Missing data | A miss (strict) | Neutral / skipped | Matches the product goal of honest streaks; Log 0 and Avoid check-ins cover "at most" habits. |
| Goal ramps | Earn-it: step only after N completed periods in a row; a miss holds the target | Fixed calendar schedule | A bad week doesn't leave you chasing a target that kept rising. Cost: the target depends on history, so it's computed by walking periods instead of read from the goal. |
| Ramp storage | Rule on the goal version (step, interval, cap), targets derived | Materialized future goal versions | Earn-it targets can't be known in advance; derived targets stay consistent with the entries and restore cleanly. |
| Avoid habits | Derived from "at most 0" on a manual habit | A new habit type column | No schema or backup change; existing habits convert automatically; switching is a goal edit. Cost: "at most 0" with a non-Times unit is also treated as Avoid. |
| Avoid timing | A check-in completes the day immediately (a later slip still misses it) | Confirm only after midnight | Checking in should feel like finishing something. Other limits still wait for the period to end. |
| Limit bars | Show what's left (full = on track) | Show what's used | An untouched limit looked like zero progress; now a full bar means good for every habit type. |
| Auto-tracked habits | Read-only | Manual adjustments on top | Keeps synced data trustworthy; avoids double counting. |
| Settle window | 2 days | Unlimited backfill / none | Absorbs late Health Connect data without letting old history change indefinitely. |
| Screen time | Own aggregation from events + persisted per-app totals | `queryUsageStats` daily buckets | Buckets are imprecise at day boundaries; events are lost after a few days, so totals must be saved. Cost: may differ slightly from Digital Wellbeing. |
| Reminder timing | Exact alarm (`USE_EXACT_ALARM`) | WorkManager | WorkManager can't promise "at 21:00"; sideloading makes the permission acceptable. |
| App icon | Activity-alias switching, applied when backgrounded | Fixed icon | The icon reflects progress. Cost: some launchers may drop the home-screen shortcut on a switch (there's a toggle). |
| Stage art | Generated VectorDrawables from one spec | Bitmaps / hand-written XML / Compose drawing | Sharp at any size, shared between in-app and launcher icons, reviewable as code. Gradients need `aapt:attr`. |
| Charts | Hand-drawn Compose Canvas | Chart library | Few chart types needed; no dependency or theming friction. |
| DI | Hilt | Manual DI | Clean integration with view models, receivers, WorkManager entry points and test module replacement. |
| Modules | 2 | Feature modules | Build simplicity for a single-developer app. |
| Distribution | Signed GitHub Releases + updater | Play Store | No review or policy constraints on usage access and exact alarms; free. |

## 15. Known limitations and risks

- **Launcher behavior on icon switch** varies between launchers; a home-screen shortcut may need re-adding.
- **Screen time accuracy** depends on usage events; values can differ from Digital Wellbeing, and data is
  lost if the app isn't opened (or doesn't sync in the background) for longer than Android keeps events.
- **Health Connect background reads** depend on the Health Connect version and permission; otherwise data
  syncs only while the app is open (still within the 2-day window).
- **Widget date rollover** can lag up to 30 minutes after midnight if KeepUp isn't running.
- **OEM battery optimization** on some devices can delay alarms or WorkManager jobs.
- **Duration input** is minutes only (display is "1h 25m"); time-of-day and rating value types aren't
  supported.
- **Restore safety copies** are kept in app storage but there is no in-app "undo last restore" yet.
- **Single device:** no sync between devices beyond export/restore and Auto Backup.
- **Robolectric limits:** dialog windows (bottom sheets) can't be screenshotted, so the log sheet's look
  isn't covered by automated screenshots.

## 16. Next steps

Roughly in priority order; none are committed.

1. **Field feedback pass.** Tune wording, spacing and defaults after real daily use; confirm icon switching
   behavior across launchers and adjust (e.g. switch only on stage *increases*, or prompt before switching).
2. **Undo last restore** using the saved safety copies, and optionally include settings in exports.
3. **Duration input** (`h:mm`) for minute-based habits.
4. **More Health Connect metrics:** sleep, exercise minutes, distance, mindfulness. The `StepsSource`
   pattern generalizes to a metric-parameterized source.
5. **Weekday schedules** ("Mon/Wed/Fri") and a **DAYS counting mode** ("on 3 days each week" for amount
   habits). The schema can add these through a migration.
6. **Value types:** time of day ("in bed by 23:00") and ratings (1–5).
7. **Categories/tags** and filtering on Today and History.
8. **Performance safeguard:** a `period_summary` cache if history grows large enough to matter.
9. **Widget variants:** a compact "x of y done" widget; per-widget habit selection.
10. **Developer experience:** add ktlint/detekt to CI; a SessionStart or setup script for cloud
    environments that installs the Android SDK.
11. **Optional encrypted export** for users who store backups in cloud folders.
