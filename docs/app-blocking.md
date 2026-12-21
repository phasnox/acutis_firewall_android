---
layout: doc
title: "Scheduled App Blocking on Android (Device Owner)"
description: "Pause selected Android apps on a recurring schedule with Acutis Firewall's optional Device Owner mode. Runs independently of the VPN and requires a freshly reset phone plus a PIN."
lang: en
ref: app-blocking
date: 2026-12-20
---

# Scheduled app blocking on Android

Acutis Firewall can pause selected apps during repeating schedule windows. Android's
app-suspension API keeps the app's icon visible as paused, stops it opening during the
window, and releases it when the window ends. It needs no root, no AccessibilityService
and no screen overlays, and it runs independently of the VPN: the firewall can be off and
the schedule still applies.

Scheduled app blocking uses Acutis Firewall's optional **Device Owner mode**. It is not
available as a plain device admin.

## What you need

- **A freshly provisioned Device Owner.** Device Owner can only be set up on a
  factory-reset phone with **no accounts added**, using the `adb` command in
  [Uninstall protection](uninstall-protection.md). It is optional and is never enabled
  from Settings or the Play Store. Read that page first: forgetting the PIN can require
  a factory reset from recovery mode.
- **A PIN set in Acutis Firewall.** The App blocking screen requires both Device Owner
  mode and a PIN; if no PIN is set, it tells you to create one first. Adding a rule or
  turning one on does not prompt for the PIN. Editing, turning off or deleting an
  existing rule asks for the PIN when PIN protection is on.
- **Optional exact alarm access.** Starting and ending a window on time uses Android's
  **Alarms & reminders** special access (`SCHEDULE_EXACT_ALARM`). It is optional; the
  app-blocking screen warns when it is denied and links to that system setting.

Rules remain stored when Device Owner mode is not active, but they are not enforced.

## Add a schedule

1. Open **Settings → Security → App blocking**.
2. Tap **+** and choose a launchable app. Acutis Firewall itself is not offered. A rule
   targets one app; you can add more than one rule for the same app.
3. Choose the start and end times in 30-minute steps and select at least one day,
   Monday through Sunday. Start and end cannot be the same. Tap **Save**.
4. Acutis reconciles the rule immediately. If the current local time is inside the
   window, Android pauses the app until the window ends.

Tap an existing rule to edit it, use its switch to turn it on or off, or delete it.
Editing, disabling and deleting require the PIN when PIN protection is on. Adding or
enabling a rule only tightens blocking, so it does not prompt for the PIN.

## How schedules work

- **Half-hour steps, start included, end excluded.** A window is `[start, end)` in
  local time: the app is paused at exactly the start time and released at exactly the
  end time. For example, `08:00`–`08:30` blocks at `08:00` and `08:29`, and is over at
  `08:30`.
- **Overnight windows use the start day.** The selected days describe the day a window
  starts. A Friday `22:00`–`06:00` rule blocks Saturday at `01:00` because Friday is
  selected; it releases at Saturday `06:00`. It does not block Friday at `21:59`.
- **Overlapping rules combine.** If an app has several enabled rules and any one matches,
  the app stays paused. Removing or disabling one rule releases the app only when no
  other active window still covers it. Disabled rules are ignored.
- **One app per rule.** To block different schedules for the same app, add separate
  rules.

## Removing blocking and retrying failures

Turning a rule off, deleting it or editing its times triggers a reconciliation right
away, unsuspending the app if no remaining rule calls for it. If Android fails to
unsuspend a package, Acutis keeps it tracked, reports the package that failed, and
retries on the next reconciliation.

When you turn off **Uninstall protection** in the app with the PIN, Acutis first
unsuspends every app it has suspended under Device Owner mode. It calls
`clearDeviceOwnerApp` only after every tracked suspension has been released. If cleanup
fails, Device Owner mode stays active and Settings shows the error so you can retry
instead of leaving an app stuck paused. After cleanup succeeds, the app-blocking screen
returns to the Device Owner requirement and its controls are no longer enforced.

## Limitations

- **Clock and time zone.** Windows follow the phone's local clock and time zone. Changing
  the time or time zone shifts them; Acutis reschedules when Android reports a time or
  time-zone change, but a transition around the change can be late.
- **Uninstall and reinstall.** Uninstalling a scheduled app clears Android's suspension.
  The rule is kept, so reinstalling the app restores the schedule only at the next
  reconciliation, not necessarily immediately.
- **Packages Android exempts.** Android refuses to suspend protected system packages such
  as launchers, dialers and other critical components. The picker excludes Acutis
  Firewall, and any package Android still refuses is reported as a failure rather than
  claimed as blocked.
- **Missed windows when exact alarms are denied.** On Android 14 and later, exact alarm
  access is denied by default for new installs. Without **Alarms & reminders** access,
  Acutis falls back to inexact alarms and a periodic reconciliation about every 15
  minutes, so a window can start or end late, and a short window can be missed
  completely. Grant the special access from the warning on the App blocking screen or
  Android's special app access settings to keep transitions exact.

## Install it

- [Acutis Firewall on Google Play](https://play.google.com/store/apps/details?id=com.acutis.firewall)
- [Acutis Firewall on F-Droid](https://f-droid.org/packages/com.acutis.firewall/)
