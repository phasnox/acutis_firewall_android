# Plan: scheduled app blocking in Device Owner mode

Status: proposed

## Goal

Add schedule-based app blocking to Acutis Firewall using the existing opt-in
Device Owner mode. During a configured window Android suspends the selected
packages via `DevicePolicyManager.setPackagesSuspended`; when the window ends they
are unsuspended. No AccessibilityService, no root, no screen overlays.

Out of scope for this plan:

- AccessibilityService fallback for non-device-owner installs.
- Daily usage limits, app timers, or foreground-time tracking for apps. This is
  schedule windows only, matching the existing `TimeRule` schedule model.
- Blocking Acutis Firewall itself, launcher, dialer, or other non-suspendable
  packages; the UI excludes Acutis and reports packages Android refuses to suspend.
- `setApplicationHidden` (hides the icon entirely). Suspension keeps the launcher
  icon as "paused", which is clearer and reversible at the window end.

## Current state (relevant facts in this repo)

- `app/src/main/java/com/acutis/firewall/admin/UninstallProtectionAdminReceiver.kt`
  and `UninstallProtectionManager.kt` own the single active admin/device owner
  component (`ComponentName(context, UninstallProtectionAdminReceiver::class.java)`).
- `UninstallProtectionManager` already has `isDeviceOwner()`, device-owner hardening
  (`setUninstallBlocked`, `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`), and
  `disableProtection()` which calls `clearDeviceOwnerApp(context.packageName)`.
- `docs/uninstall-protection.md` documents the provisioning command on a freshly
  reset device with no accounts:
  `adb shell dpm set-device-owner com.acutis.firewall/.admin.UninstallProtectionAdminReceiver`.
- `device_admin.xml` intentionally has `<uses-policies />`; Device Owner APIs do not
  need policies declared there.
- `TimeRule` (`data/db/entities/TimeRule.kt`) is domain/category/custom-list oriented
  and `TimeRuleRepository.checkAndUpdateTimeRule` is called from the DNS path. App
  rules do not belong in that table; mixing them would make the DNS matcher branch on
  a second target type and would entangle app blocking with VPN DNS queries.
- `AppDatabase` is at version 4 with hand-written `Migration` objects; `AppModule`
  provides DAOs and `DevicePolicyManager`.
- `TimeRulesViewModel` already shows the project's PIN convention: deleting a rule
  or switching an active rule off requires the PIN when PIN protection is enabled;
  adding rules does not.
- `SettingsViewModel` owns the uninstall-protection UI and runs
  `applyDeviceOwnerHardening()` on resume when the device is owner.
- `AcutisFirewallApp` implements `Configuration.Provider` with `HiltWorkerFactory`;
  `TimeRuleWorker` is the existing `@HiltWorker` pattern.
- `BootReceiver` and `UninstallProtectionAdminReceiver` use the Hilt
  `EntryPointAccessors` pattern rather than `@AndroidEntryPoint`. Follow that for
  new receivers.
- Min SDK 29, target SDK 36. `setPackagesSuspended` and `isPackageSuspended` are
  available well below min SDK.
- Working assumption: app blocking runs whenever Device Owner mode is active and
  at least one enabled app rule exists. It must not depend on the VPN being enabled
  or on the firewall being started. When Device Owner is not active, rules stay in
  the database but are inert.

## Design

### 1. Data model and migration

Add a separate Room entity `AppBlockRule`:

```
app_block_rules
  id            INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL
  packageName   TEXT    NOT NULL
  startHour     INTEGER NOT NULL   // 0..23
  startMinute   INTEGER NOT NULL   // 0 or 30
  endHour       INTEGER NOT NULL   // 0..23
  endMinute     INTEGER NOT NULL   // 0 or 30
  daysOfWeek    TEXT    NOT NULL   // ISO day numbers "1,2,...,7", same as TimeRule
  isEnabled     INTEGER NOT NULL   // boolean
```

- One app per rule in v1. A parent can add multiple rules for the same package
  (for example weekday mornings and weekend evenings).
- `daysOfWeek` uses ISO numbering `1 = Monday ... 7 = Sunday`, matching
  `TimeRule`.
- Store `packageName` only. Resolve the display label from `PackageManager` at UI
  time; fall back to the package name when the app is uninstalled.
- Bump `AppDatabase` to version 5, add `AppBlockRule::class` to `entities`, add
  `MIGRATION_4_5` with the `CREATE TABLE IF NOT EXISTS` statement matching the schema
  exactly, and add the migration to `AppModule.provideAppDatabase`. Provide
  `AppBlockRuleDao` through `AppModule`.
- DAO: flow for all rules, suspend list queries for enabled/all rules, insert,
  update, delete, delete-by-id, set-enabled. Follow `TimeRuleDao` naming.
- Repository `AppBlockRuleRepository`: CRUD + `getAllRulesList()` /
  `getEnabledRulesList()`, plus constructors for schedule rules mirroring
  `TimeRuleRepository.createScheduleRule`.
- Do not change `TimeRule` entity or DNS rule semantics.

### 2. Schedule semantics

Create pure Kotlin `service/AppBlockSchedule.kt`:

```kotlin
fun blockedPackages(rules: List<AppBlockRule>, now: ZonedDateTime): Set<String>
fun nextTransition(rules: List<AppBlockRule>, now: ZonedDateTime): ZonedDateTime?
```

Rules:

- A window is `[start, end)` local time: blocked at start, unblocked at end. This
  avoids the end-minute off-by-one and lets alarm transitions line up exactly with
  state changes. (Existing DNS `TimeRule` uses an inclusive end; leave it untouched.)
- `start == end` is invalid. The add/edit dialog rejects it with an inline error;
  repository validation rejects it too.
- Same-day window (`start < end`): active when
  `start <= nowLocalTime < end` and today's ISO day is in `daysOfWeek`.
- Overnight window (`start > end`): `daysOfWeek` describes the day the block
  starts. If `now >= start`, match today; if `now < end`, match yesterday's ISO
  day. Example: Friday 22:00–06:00 blocks Saturday 01:00 because Friday is in the
  rule's days.
- Multiple enabled rules for one package: package is blocked if any rule matches.
  Disabled rules are ignored.
- `nextTransition` looks ahead through the next 8 local days over enabled rules and
  returns the earliest start or end boundary strictly after `now`. Return `null`
  when no enabled rule exists. Use `LocalDate.atTime(...).atZone(zone)`; DST gaps
  resolve to the shifted time produced by java.time.
- Accept `ZonedDateTime` as an argument (default `ZonedDateTime.now()`) so tests
  use fixed times without a clock framework.

### 3. Device Owner suspension policy

Create `admin/AppBlockPolicyManager.kt` (thin DPM wrapper, testable with MockK):

- Injected with `@ApplicationContext`, `DevicePolicyManager`, and
  `UninstallProtectionManager` (for `componentName` and `isDeviceOwner()`). Update
  the "only place that touches DevicePolicyManager" comment in
  `UninstallProtectionManager` to say both policy wrappers use it.
- `isAvailable()`: `UninstallProtectionManager.isDeviceOwner()`.
- `setSuspended(packages: Set<String>, suspended: Boolean): Set<String>`:
  - No-op when not device owner.
  - Calls `devicePolicyManager.setPackagesSuspended(componentName, packages.toTypedArray(), suspended)`.
  - The DPM return is the array of package names whose status was **not** set;
    return those failures to the caller.
  - Catch `SecurityException` / `IllegalArgumentException` and treat the requested
    packages as failed; never let a DPM failure crash the app.
- `isSuspended(packageName): Boolean`: wraps
  `isPackageSuspended(componentName, packageName)`; returns `false` for
  `NameNotFoundException` (package uninstalled) and for platform errors. Catch
  `SecurityException` too.
- No new admin receiver and no `<uses-policies>` entries. Reuse
  `UninstallProtectionAdminReceiver` as the admin/device owner component.

### 4. Reconciliation and persisted state

Add a persisted `app_block_suspended_packages` string-set key to
`SettingsDataStore` (flow + suspend setter). It records packages this app has
suspended, so deleting a rule or turning the feature off still knows what to
unsuspend.

Create `service/AppBlockManager.kt` (`@Singleton`, injects repository,
`AppBlockPolicyManager`, `SettingsDataStore`, scheduler, and context):

- `suspend fun reconcileAndSchedule(now: ZonedDateTime = ZonedDateTime.now())`
  serialized by a `Mutex` (alarms, boot, rule edits, and UI resume can overlap).
  Run work on `Dispatchers.IO`.
- Algorithm:
  1. Load all rules and the persisted tracked set.
  2. If not device owner: skip DPM calls, clear tracked set, cancel the alarm,
     cancel the periodic worker, return. Rules remain stored.
  3. Build `known = tracked ∪ packages in rules`, with `desired = blockedPackages(rules, now)`.
  4. Query current platform state for `known` via `policy.isSuspended`. Treat a
     package absent from the platform as not suspended and drop it from `tracked`.
  5. `toSuspend = desired - currentlySuspended`;
     `toUnsuspend = currentlySuspended - desired`.
  6. Call `policy.setSuspended(toSuspend, true)` and
     `policy.setSuspended(toUnsuspend, false)`; collect failed package names.
  7. Update tracked state: packages successfully suspended stay tracked; tracked
     packages that failed to unsuspend stay tracked so the next reconcile retries;
     packages that were uninstalled are removed. If a package is not desired and
     unsuspend succeeds, remove it.
  8. Schedule the next transition alarm from `AppBlockSchedule.nextTransition`
     over enabled rules; cancel if null.
  9. Maintain the periodic reconciliation worker: enqueue when device owner is
     active and at least one enabled rule exists; cancel when none.
- Expose `suspend fun releaseAll()`: unsuspend every tracked package (and cancel
  alarm/worker), used before clearing Device Owner. Best-effort; failures are
  logged and retried on the next reconcile while still device owner.
- Do not use `setApplicationHidden`, `setUninstallBlocked` on target packages, or
  `DISALLOW_UNINSTALL_APPS` for app blocking.
- Log failed package names; expose last reconcile failures in memory for the
  ViewModel banner when a parent adds/toggles a rule. Background failures are
  logged (optional notification can be added later).

### 5. Triggering reconciliation

All paths call the same `reconcileAndSchedule()`:

1. **After every rule mutation**: add, edit, delete, enable/disable. The
   `AppBlockingViewModel` calls it after the repository write completes and
   refreshes UI state.
2. **Exact alarm at the next boundary**, via `AppBlockAlarmReceiver`.
3. **Boot / app update / time changes**: add `AppBlockReceiver` (manifest receiver,
   `exported="false"`, Hilt entry point like `BootReceiver`) with intent filters
   for:
   - custom action `com.acutis.firewall.action.APP_BLOCK_RECONCILE` (used by the
     explicit alarm PendingIntent),
   - `BOOT_COMPLETED`,
   - `MY_PACKAGE_REPLACED`,
   - `ACTION_TIME_CHANGED`,
   - `ACTION_TIMEZONE_CHANGED`,
   - `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`
     (API 31+, guard with SDK check).
   Use `goAsync()` and a short coroutine; always call `pendingResult.finish()` in
   `finally`. Keep `BootReceiver`'s VPN logic untouched; a second receiver for the
   same system broadcasts is fine.
4. **Periodic safety net**: `worker/AppBlockReconcileWorker` (`@HiltWorker`) every
   15 minutes while enabled rules exist. Calls `reconcileAndSchedule()` and returns
   success. Use unique periodic work name; `KEEP` policy. Cancel when disabled.
5. **UI resume / app start**: `AppBlockingViewModel` refresh and
   `SettingsViewModel.refreshUninstallProtectionState()` call
   `reconcileAndSchedule()` on a coroutine, which also handles re-provisioning the
   device owner without a reboot.

Alarm handling:

- Manifest permission: `<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />`.
- `alarmScheduler.schedule(triggerAtMillis)`:
  - On API 31+, if `alarmManager.canScheduleExactAlarms()`:
    `setExactAndAllowWhileIdle(RTC_WAKEUP, triggerAtMillis, pendingIntent)`.
    Otherwise use `setAndAllowWhileIdle` as a best-effort fallback (the 15-minute
    worker still reconciles).
  - On API 29–30: `setExactAndAllowWhileIdle` directly.
  - PendingIntent: explicit `Intent(context, AppBlockReceiver::class.java)` with a
    stable request code and `FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE`.
- `alarmScheduler.cancel()` uses the same PendingIntent and `FLAG_NO_CREATE`/cancel.
- The scheduling wrapper should be a small class (`service/AppBlockScheduler.kt`)
  so `AppBlockManager` remains unit-testable without `AlarmManager`.

### 6. UI

New screen `ui/screens/appblocking/AppBlockingScreen.kt` +
`AppBlockingViewModel.kt`; route `Screen.AppBlocking` in `NavGraph`.

Entry point: add a clickable item in `SettingsScreen` under Security
("App blocking"), with a description reflecting device-owner state. Keep Home's
two-card Quick Actions layout unchanged.

Screen states:

1. **Not device owner**:
   - Banner explaining scheduled app blocking requires Device Owner mode, with the
     existing provisioning instructions/link (`docs/uninstall-protection.md`) and
     the adb command. No add/edit/delete/enable controls.
   - Existing rules (if any) may be shown read-only, or list + banner; do not imply
     they are enforced.
2. **Device owner, no PIN set**:
   - Show "Set a PIN first" message, matching uninstall protection's requirement;
     adding rules is disabled until `settingsDataStore.hasPin()` is true. A PIN is
     required so a child cannot delete or weaken rules.
3. **Device owner with PIN**:
   - List of app rules: app icon/label, package name fallback, schedule summary
     (same formatter style as `TimeRulesScreen`), days summary, enabled switch,
     edit tap, delete button.
   - FAB adds a rule. Dialog:
     - App picker: launchable apps, resolved like
       `SettingsViewModel.launchableApps()`; exclude `context.packageName`; sorted
       by label; show package name fallback. When editing, the app is fixed.
     - Start/end time on 30-minute sliders and day chips, mirroring the existing
       Time Rules dialog. Prefer extracting the schedule/day controls from
       `TimeRulesScreen.AddEditRuleDialog` into a shared composable and using it in
       both dialogs rather than duplicating the slider logic. Reject `start == end`.
     - Save writes the rule then calls `appBlockManager.reconcileAndSchedule()`.
   - PIN gating in `AppBlockingViewModel`:
     - Adding a rule is allowed once a PIN exists (no PIN prompt for tightening).
     - Deleting, disabling, or editing an existing rule requires the PIN when
       `pinEnabled && hasPin` (mirror `TimeRulesViewModel`'s PinDialog flow;
       editing is gated because changing the window can weaken protection).
   - Exact-alarm warning card when API 31+ `!canScheduleExactAlarms()`:
     "App blocking may start or stop late" with a button opening
     `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM` for this package. Re-check on
     `ON_RESUME`.
   - Optional status line: enforce status ("N apps currently paused") derived from
     tracked set / rules; keep it simple and refresh on resume.
   - After save/toggle/delete, show a snackbar/dialog if DPM reported packages that
     could not be suspended (for example launcher or device-admin apps).

Strings: add all new user-visible text to `app/src/main/res/values/strings.xml`
(and update existing device-admin strings; see below). Reuse existing `cancel`,
`save`, `delete`, `time_rules` labels where appropriate.

### 7. Cleanup and Device Owner lifecycle

- Before `UninstallProtectionManager.disableProtection()` clears device owner in
  `SettingsViewModel.disableUninstallProtectionInternal()`, call
  `appBlockManager.releaseAll()` and await it. Ordering matters: once
  `clearDeviceOwnerApp()` returns, this app can no longer unsuspend packages.
- Add a `SettingsViewModelTest` assertion that release is called before
  `disableProtection`.
- `UninstallProtectionAdminReceiver.onDisabled` only clears tracked-set state
  after the admin is gone (do not call DPM there: this app is no longer the owner
  and the call cannot succeed). Never rely on `onDisabled` for unsuspending; the
  release must happen before `clearDeviceOwnerApp()`. Do not touch DataStore in
  `onDisableRequested`; keep its 2-second constraint intact.
- If rules are deleted while a package is suspended, reconcile computes
  `toUnsuspend = currentlySuspended - desired`; the package is unsuspended even
  though it no longer appears in any rule. This is why the persisted tracked set is
  required.
- If the target package is uninstalled while a rule exists, clear it from tracked
  state; keep the rule so reinstalling the package restores the schedule, and show
  the package name in the UI until then.
- Keep `device_admin.xml` empty of policies; Device Owner APIs do not require them.
  Verify on an emulator that `dpm set-device-owner` with the existing receiver
  still works and that the device-admin consent description is updated honestly:
  `strings.xml` `device_admin_description` / `uninstall_protection_explanation`
  currently says Acutis uses no other device-administration capability. It must
  mention that in Device Owner mode Acutis also pauses selected apps on schedule.
  Update `docs/uninstall-protection.md` (device owner section) and
  `PLAY-STORE.md` (device admin explanation) to match; add a short
  `docs/app-blocking.md` guide if the feature ships. Check the Spanish docs mirror
  if those pages are updated.

## Implementation steps

### Step 1 — Data layer and schedule math

- Add `data/db/entities/AppBlockRule.kt`, `data/db/AppBlockRuleDao.kt`,
  `data/repository/AppBlockRuleRepository.kt`.
- Bump `AppDatabase` to 5, add `MIGRATION_4_5`, register entity/DAO in `AppModule`.
- Add `service/AppBlockSchedule.kt` with `blockedPackages` and `nextTransition`.
- Tests:
  - `AppBlockScheduleTest`: same-day boundaries (start inclusive, end exclusive),
    outside window, overnight Friday 22:00–06:00 at Saturday 01:00 vs Friday
    21:59, disabled rule ignored, multiple rules union, `nextTransition` across
    midnight/week/DST, null when no enabled rules, start == end rejected.
  - `AppBlockRuleRepositoryTest`: CRUD delegation and rule constructors, mirroring
    `TimeRuleRepositoryTest`.

Acceptance: unit tests compile and pass; migration SQL verified by a Room
in-memory/instrumented check or by opening an existing v4 database on emulator.

### Step 2 — Device Owner policy and reconciliation

- Add `admin/AppBlockPolicyManager.kt`.
- Add tracked-set flow/setter to `SettingsDataStore`.
- Add `service/AppBlockManager.kt` and `service/AppBlockScheduler.kt`.
- Update `UninstallProtectionManager` doc comment; wire cleanup in
  `SettingsViewModel` and receiver as described above.
- Tests (`AppBlockManagerTest` with MockK DPM/DAO/store and a fake scheduler):
  - suspends desired packages and unsuspends no-longer-desired packages; only calls
    DPM for diffs; returns/handles failed packages;
  - deleting a rule unsuspends its package (tracked set);
  - no rules / feature inactive unsuspends tracked packages;
  - not device owner: no DPM calls, alarm cancelled, tracked set cleared;
  - DPM `SecurityException` does not crash;
  - uninstalled package handled;
  - next alarm scheduled at earliest transition and cancelled when no rules;
  - periodic worker enqueue/cancel conditions;
  - cleanup before clear device owner in `SettingsViewModelTest`.

Acceptance: policy unit tests pass; no direct DPM calls outside policy wrapper.

### Step 3 — Alarms, boot receiver, worker

- Manifest: add `SCHEDULE_EXACT_ALARM`; register `AppBlockReceiver` (`exported=false`)
  with the actions above.
- Implement `AppBlockReceiver` with Hilt entry point + `goAsync`.
- Implement `AppBlockReconcileWorker` and schedule/cancel logic in manager.
- Add `AppBlockScheduler` with `canScheduleExactAlarms`, exact/inexact scheduling,
  cancel, and settings intent helper.
- Keep `AppBlockScheduler` thin (a small interface around AlarmManager); cover
  scheduling/cancel decisions in `AppBlockManagerTest` with a fake scheduler and
  verify exact/inexact behavior on the emulator.
- Verify manifest attributes test still passes; optionally extend
  `ManifestAttributesTest` to lock the new receiver's `exported=false`.

Acceptance: on emulator with device owner, alarm fires at start/end boundary and
reconcile runs on boot, package replace, and timezone change.

### Step 4 — UI

- Extract shared schedule/day selector if practical; add `AppBlockingScreen`,
  `AppBlockingViewModel`, route, and Settings item.
- Add strings and update existing device-admin strings.
- ViewModel tests (`AppBlockingViewModelTest`):
  - device owner inactive vs active state; PIN requirement; exact-alarm warning;
  - add/edit/delete/toggle calls repository then `appBlockManager.reconcileAndSchedule()`;
  - PIN prompt required for delete, disable, and edit when PIN enabled;
  - app picker excludes own package and shows installed labels/fallback;
  - invalid start == end cannot be saved.
- Compose UI smoke via emulator.

Acceptance: feature is usable end-to-end in Device Owner mode; non-DO installs see
clear explanation and no enforcement claims.

### Step 5 — Docs, store text, verification

- Update `docs/uninstall-protection.md`, `PLAY-STORE.md`, device-admin strings,
  changelog (when release is prepared), optional `docs/app-blocking.md` and Spanish
  mirror.
- Run static/unit verification:
  ```bash
  ./gradlew testDebugUnitTest
  ./gradlew lintDebug
  ./gradlew assembleDebug
  ```
- Manual device-owner checklist on a freshly reset emulator (API 35/36), skipping
  account setup:
  1. Install debug APK, run `adb shell dpm set-device-owner com.acutis.firewall/.admin.UninstallProtectionAdminReceiver`.
  2. Open Settings → App blocking; confirm device owner active; set a PIN if needed.
  3. Add a rule for a test app with the window starting in 1 minute and ending in
     3 minutes. Confirm app icon shows paused and app cannot be opened at start;
     confirm it opens normally after end.
  4. Reboot during a block window: suspended state restored after boot. Reboot
     after the window ends: reconcile unsuspends.
  5. Delete/toggle off a rule during its window: package is unsuspended immediately.
  6. Revoke exact alarm access (or test with it denied): warning shows, worker/alarm
     fallback eventually reconciles; granting access reschedules exact alarm.
  7. Change timezone/time while a rule exists: alarm is rescheduled.
  8. With PIN: try disabling/deleting/editing rule; PIN prompt appears.
  9. Turn off uninstall protection with PIN while apps are suspended: all Acutis
     suspensions are released before device owner is cleared; apps open normally
     and app blocking UI returns to the device-owner-required state.
  10. Confirm uninstall protection hardening and VPN filtering still work
      independently of app blocking.
- Manual non-device-owner check: no crash, no DPM calls, screen explains
  provisioning requirement; `dpm set-device-owner` instructions still valid.

## Risks and notes

- **Locked-out apps after ownership loss**: unsuspending before
  `clearDeviceOwnerApp` is mandatory; add test for ordering and verify that
  `releaseAll` retries failures while still owner.
- **Exact alarms**: Android 14+ denies `SCHEDULE_EXACT_ALARM` by default for new
  installs. The feature still works with inexact alarms + 15-minute worker, but
  boundaries may be late until the user enables "Alarms & reminders". Make this
  visible, not silent.
- **Non-suspendable packages**: Android refuses to suspend launchers, dialers,
  permission controller, device admins, etc. DPM returns them as failures; surface
  them in UI instead of claiming success. App picker can remain all launchable apps
  minus Acutis; do not add `QUERY_ALL_PACKAGES`.
- **Play policy**: no AccessibilityService is added; app blocking is an advanced
  Device Owner capability provisioned via adb, matching the existing opt-in
  uninstall-protection model. Update Play Console device-admin explanation
  honestly. `SCHEDULE_EXACT_ALARM` is a normal manifest permission with a user
  special-access toggle.
- **Battery/process death**: Device Owner mode prevents force-stop/clear-data in
  the app's normal path (documented in `docs/uninstall-protection.md`); alarms,
  boot/update receivers, periodic worker, and UI resume provide multiple
  reconciliation points.
- **Existing DNS features untouched**: do not modify `TimeRule`, DNS matching, or
  `FirewallVpnService` for this feature. App blocking is independent of the VPN;
  both can run at the same time.
