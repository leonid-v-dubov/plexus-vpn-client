# WORKLOG

## 2026-12-22 — faster first restore retry after a failed connect sweep

- Field incident reconstruction: after a full connect sweep failure the
  restore backoff scheduled the first retry at 60 s, roughly doubling the
  user-visible outage on top of the ~40 s the sweep itself had spent.
- Fix: `VpnRestorePlanner.FirstRetryMs` lowered to 15 s — the sweep already
  spreads load over its candidates/timeouts, so a fast first retry is cheap
  while user-perceived outage is dominated by this delay. Exponential
  doubling and the 30 min cap unchanged (shift bound raised 5→7 so the
  staircase still reaches the cap); `NightFirstRetryMs` stays 5 min.
- Files: `VpnRestorePlanner`, `VpnRestorePlannerTest`,
  `docs/vpn-restoration-scheduler-review.md`.

## 2026-12-22 — early-death escalation to the reserve transport class

- Field incident: a verified tunnel died 20–60 s after every connect on a
  wifi network (DPI-shaping signature), the sweep kept re-landing on
  same-class primary entries, and the xhttp reserve sat unused for ~7 min.
  Connect verification was one-shot: a route that verified and died was
  recorded as a connect SUCCESS, so same-class siblings cycled forever.
- Fix: monitor-declared tunnel death within the early-death window (3 min
  from connect success or the latest network change) now journals
  `ConnectFailureClass.EarlyTunnelDeath` — a ConnectAttempt event weighing
  connect-level in health rates. Two distinct physical primary paths
  (host:port+transport+security) freshly marked apply a class-level
  `early-death-escalation` penalty (−80) to every primary, so the reserve
  leads the next sweep. One early death never escalates; engine crashes
  never mark; offline stays evidence-free (#220 untouched).
- Files: shared/control `EarlyTunnelDeathPolicy` (new), `EndpointHealth`,
  `EndpointSelectionPolicy`; `PlexusVpnService` monitor bookkeeping +
  `monitor.early_death` diagnostic; 6 new shared-control tests.
- Verified: `:shared:control:jvmTest`, `:androidApp:testFullDebugUnitTest`,
  `:androidApp:testPlayDebugUnitTest`, full/play release Kotlin compile,
  `scripts/check_module_boundaries.py` — all green.
