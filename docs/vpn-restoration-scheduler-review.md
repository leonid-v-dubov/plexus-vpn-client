# VPN restoration scheduler review

Issue: plexus-vpn-client#196. Written after the measured 43-minute watchdog
starvation incident on the owner's Motorola Edge 60 Neo (field forensics in the
issue body; companion death-forensics work in #199). This document is the
acceptance artifact for two of the issue's directions: the scheduler-alternative
review and the documented restoration-latency expectations per device state.

## The incident shape

The restoration design assumes a periodic JobScheduler watchdog (job 731001,
15-minute interval) as the cross-OEM floor for recreating a killed tunnel
process. On the incident day the watchdog fired regularly until 18:40, then
produced a 43-minute gap while the phone lay motionless, and only fired again
when a motion-triggered idle exit occurred at 19:22. For most of that gap the
tunnel process was dead and user traffic went direct — silently, because
always-on VPN was not enrolled, so nothing system-side restarted the service.

Three platform facts combine into this failure:

1. **OEM idle is far more aggressive than AOSP doze.** The Motorola build
   enters inactivity in seconds-to-minutes scale rather than the AOSP ~30-60
   minutes, and defers jobs wholesale.
2. **The battery-optimization exemption does not cover JobScheduler.** It
   protects against standby buckets and lets the app start foreground services
   from the background, but jobs of a whitelisted app are still deferred in
   idle. The exemption the app already asks for is necessary but not
   sufficient.
3. **A dead process cannot act.** Everything the app schedules in advance is
   subject to platform deferral; everything it would want to do after death
   requires something platform-side to recreate it first.

## Alternatives review

The scheduler header has carried a deliberate-design note since the watchdog
was introduced: platform JobScheduler only, no WorkManager dependency, no
periodic keepalive traffic, no exact-alarm drain. This review re-examined that
position against the incident evidence. The position survives; two marginal
improvements did not (implemented in the same change set).

### WorkManager — confirmed rejected

WorkManager on API 23+ is a JobScheduler client. It inherits exactly the same
idle deferral semantics — the same maintenance windows, the same OEM-specific
starvation — and adds no timing authority whatsoever. Its expedited-work API
wraps the same quota-limited expedited jobs discussed below. Cost: a large
dependency and a second scheduling abstraction for zero restoration gain.

### Exact alarms — confirmed rejected

`setExactAndAllowWhileIdle` can fire inside idle, but it is the wrong tool on
every axis: `SCHEDULE_EXACT_ALARM` is a restricted permission on Android 13+
(Play policy grants it only to clock/calendar-core apps), per-app exact-alarm
frequency is quota-limited, and a repeating alarm firing every few minutes is
precisely the battery drain pattern the platform is trying to kill — for a
privacy VPN that holds a foreground service anyway, it would be disproportionate.
`setAlarmClock` is user-visible and even more restricted in intent.

### Expedited and user-initiated jobs — confirmed rejected

Expedited jobs are one-shot only and cannot combine `setMinimumLatency`/
`setOverrideDeadline` with the expedited flag, so they cannot express
backoff-delayed restoration at all. They are also quota-limited per app, and
when the quota is exhausted the job silently degrades to regular — the failure
mode this review exists to eliminate. User-initiated jobs are semantically
false here (no user is present at 3 AM when the process dies) and require a
permission whose revocation behavior would become a new fragility.

### High-priority FCM push — rejected on posture, not just mechanics

A server-sent high-priority FCM message could theoretically wake the app. It
would require Google Play services on every install (the full flavor is
deliberately usable without), a server-side push infrastructure keyed to
device tokens, and — decisive for this app — a continuous device-to-server
identity mapping that contradicts the zero-telemetry posture. It would also
still be unreliable: aggressive OEM idle defers even high-priority FCM on
exactly the devices where the incident happened.

### START_STICKY — already present, proven insufficient on OEMs

The service is already `START_STICKY`. The #199 forensics showed that on the
owner's Motorola the platform-side restart records never proved execution:
the service restart is posted but idle machinery blocks or defers the actual
recreation. Stock Android behavior cannot be relied on across the OEM fleet.

### Foreground service — already present, does not address process death

The tunnel already runs as a foreground service. It reduces kill probability
but does nothing once the process is dead — which is the only case this
document is about.

### Always-on VPN — the only real fix, hence the enrollment workstream

When the user enrolls the app as the system always-on VPN, **the system
itself** starts the service after boot, after package replacement, and when
the VPN process dies — independently of anything the app schedules. During
always-on service launch the platform even places the app on the device-idle
temporary whitelist (60 seconds in AOSP) so the service can bootstrap inside
idle. No app-side mechanism can exceed this, because it does not depend on
the app being alive at all. Two honest caveats:

- Real-world OEM evidence (seedvault#778 and similar reports) shows always-on
  services occasionally still die unrestarted on some builds. The JobScheduler
  watchdog therefore stays as the floor — always-on is the fix, the watchdog
  is the safety net, not vice versa.
- Always-on without "Block connections without VPN" still allows direct
  fallback during the restart gap; with blocking, the same gap becomes a
  connectivity pause instead of a leak. The enrollment UI explains this
  trade-off rather than pushing one choice.

## What changed in the scheduler itself

Two marginal improvements survived scrutiny and are implemented:

1. **Explicit 5-minute flex on the periodic watchdog.** The one-argument
   `setPeriodic(interval)` silently uses `flex = interval`, so the old spec
   allowed executions anywhere in a 30-minute envelope *even with zero idle
   deferral* (the field log shows a 22-minute gap before the starvation
   began). The platform minimum flex of 5 minutes bounds the worst-case
   non-idle gap to 20 minutes. The cost is nil: the same number of executions
   per hour, merely less batching freedom for a job that takes milliseconds.
2. **No network constraint on the watchdog.** The evaluation is a purely
   local intent/state check; a network constraint it does not need only gives
   the scheduler another reason to defer and is conceptually wrong. The
   one-shot restore job keeps its network constraint because starting the
   tunnel with no network at all is pointless work.

Persisted jobs survive app updates with their original shape, so
`ensureWatchdog` now compares the pending job's interval/flex and re-registers
when an older shape is found.

Explicitly **not** changed: the 15-minute period (platform minimum for
periodic jobs) and the backoff staircase (15s doubling capped at 30 minutes,
5-minute first retry at night) — both remain the deliberate cost/battery
balance.

## Restoration-latency expectations per device state

These are the documented expectations the acceptance test measures against.
"Restoration" means a verified tunnel again, not merely a started process —
measured by the restoration tracker from the platform-reported death timestamp
to the next verified connect.

| Device state | Not enrolled in always-on | Enrolled in always-on |
| --- | --- | --- |
| Interactive / screen on | Watchdog floor: worst case ~20 min; typical: next 10-15-min boundary. Often faster via sticky restart when the platform honors it. | System restart within seconds; app-side floor irrelevant in practice. |
| Light idle / maintenance windows (AOSP-like) | Tens of minutes worst case; jobs run at maintenance windows. | Seconds to ~1 minute (temp-whitelisted launch). |
| Deep idle, aggressive OEM (incident class) | **Unbounded — measured 43 minutes.** The watchdog is starved until any idle exit (motion, charging, screen). This is the residual risk the enrollment flow exists to retire. | Expected seconds-to-minutes; if the OEM build misbehaves even here, the watchdog remains starved and the outage is bounded only by idle exit — the measurement loop exists precisely to catch such devices. |
| Force-stopped by user | Nothing restores, by platform design. No expectation. | Same — force-stop clears even always-on effectiveness until the user relaunches the app. |
| After reboot | Boot receiver schedules a restore probe ~15 s after boot; full restore bounded by network availability. Note the credential-encrypted subscription can require the first unlock on some devices. | System starts the always-on service after boot (after first unlock where credential storage requires it). |
| After app update | Same boot-receiver path after package replacement. | System restarts the always-on service on package replace. |

Measurement loop: `reliability.restoration.completed` events in the local
diagnostic ring carry exact durations, coarse buckets and close-time device
state; the persistent bucket histogram survives ring rotation and is the
before/after evidence for any device-state claim above.

## Kill-in-idle acceptance test (owner-class Motorola)

The reproducible before/after test the issue demands. Requires the physical
device on USB; never run against a production session the user actively needs.

1. Baseline: connect the tunnel, verify traffic, screen off, phone stationary.
2. Force deep idle: `adb shell dumpsys deviceidle force-idle deep`
   (confirm with `adb shell dumpsys deviceidle get deep`).
3. Kill the app process the way the OEM does:
   `adb shell am kill ing.plexus.vpn` (or wait for a natural kill and use the
   processdeath journal row as the opening evidence).
4. Wait. Do not touch the phone — motion exits idle on these builds.
5. Measure: time from kill to the tunnel-verified restoration, using
   `adb logcat` service lines plus the in-app diagnostic export
   (`reliability.restoration.completed`, `reliability.processdeath`).
   The process-death timestamp in `vpn-process-deaths.jsonl` is the exact
   episode opening.
6. Release the device: `adb shell dumpsys deviceidle unforce` and verify the
   tunnel is healthy.

Before/after reading: "before" on this device class is the incident measurement
(43 minutes, bounded only by idle exit). "After" splits by enrollment: without
always-on the honest target is only the tightened non-idle bound (~20 minutes)
plus faster maintenance-window behavior; with always-on the target is
seconds-to-minutes inside idle. A result outside those expectations is a new
incident class and belongs in a follow-up issue with the histogram evidence
attached.

## Addendum 2026-12-24 — enrolled-device starvation measured, deadman alarm added

The anticipated "new incident class" materialized on the owner's Motorola
Edge 60 Neo running 0.3.40 (vc44) **with always-on VPN enrolled**, battery
exemption granted and doze whitelist active. The in-app diagnostic export
(`reliability.processdeath` / `reliability.restoration.completed`) shows five
process deaths on 2026-12-24; four restored in 1–4 minutes via watchdog or
activity start, but the 04:06:08Z death produced **zero watchdog evaluations
for 93 minutes** — the periodic job was deferred wholesale — and restored only
when the watchdog finally fired at 05:39:21Z as the device left idle
(`durationMs=5841481`, `bucket=gte30m`). The platform-side always-on restart
did not produce a faster path either: no service start appears in the journal
inside the gap, meaning the OEM defers even system-initiated process creation
for this UID inside its aggressive idle. This matches the seedvault#778-class
caveat above: on this build, always-on enrollment alone does not bound the
outage.

One narrowly-scoped mechanism was added on top of the unchanged JobScheduler
floor: a **deadman exact alarm** (`VpnDeadmanAlarmReceiver` +
`VpnReliabilityScheduler.ensureDeadman`). While durable intent says a tunnel
should exist, a single `setExactAndAllowWhileIdle` alarm is kept pending
~15 minutes out; every reliability evaluation re-arms it, and the
`AlarmManager`-owned pending intent survives process death, so the next tick
wakes the app inside deep idle and runs the same `evaluate()` path as the
watchdog. Explicit disconnect cancels it together with the watchdog.

Why this does not contradict the exact-alarm rejection above:

- It is one alarm per ~15 minutes — the same order as the watchdog job — not
  the "repeating alarm every few minutes" drain pattern the rejection
  described. Each fire is a few milliseconds of local state checks when the
  tunnel is healthy.
- It requests **no new consent surface**: `canScheduleExactAlarms()` is
  already satisfied through the battery-optimization exemption the app asks
  for (Android 14+ counts the power-save exemption list). The
  `SCHEDULE_EXACT_ALARM` manifest entry exists only in the `full` flavor so
  Android 12/13 installs get the permission pre-granted as a bonus path; on
  Android 14+ it stays denied-by-default and the feature simply rides the
  exemption. The `play` flavor declares nothing and the code path is inert
  wherever `canScheduleExactAlarms()` is false.
- Failure mode is the status quo: if the OEM defers exact alarms too, the
  deadman joins the watchdog in the starved pool and nothing regresses.

Expected effect on the incident class above: deep-idle process death moves
from unbounded (bounded only by idle exit — measured 93 minutes) to roughly
one deadman interval plus connect time (~15–20 minutes worst case), pending
on-device confirmation via the kill-in-idle acceptance test. The test
procedure is unchanged; run it with the phone stationary in forced deep idle
and read `reliability.restoration.completed` for the new `deadman-alarm`
source in skip/restore lines.
