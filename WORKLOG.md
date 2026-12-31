# WORKLOG

## 2026-12-31 — bulk-transfer tunnel verification (#261, #262; shipped in 0.3.47/vc51)

- Tunnel verification no longer accepts connect/TLS/headers as proof of a
  usable stream. The probe fetches large static Cloudflare/Google objects and
  requires at least 32 KiB of response payload inside an overall deadline
  before marking success. `latencyMs` intentionally remains first-response
  timing rather than becoming bulk-download duration.
- This closes the false-connected blackhole shape observed in the field:
  tiny/`generate_204` responses could pass while sustained streams froze
  around ~12 KiB. Regression coverage includes exact-32-KiB success and a
  12-KiB stall failure.
- Published as release 0.3.47 (versionCode 51) on 2026-12-31: release run
  53030653760 succeeded on `a6a727a`, reproduced engine hash matched
  committed provenance and vkturn was present; unsigned artifact hashes were
  verified before signing; APKs were signed offline with the upload key;
  signed host artifacts were verified 4/4; the production manifest signature
  is valid with update-key kid `200d5db5c4c2658d`; a byte-exact ranged arm64
  download was verified through the production Cloudflare website path.
- Distribution caveat observed during publication: small manifest/HEAD
  responses through `ru.api` succeeded, but client-like four-range bulk
  retries from RU paths hit the same freeze/timeout class that motivated this
  release. That is an active network-path condition, not an artifact-hash
  mismatch; `api`, `ru.api` and the website host all serve the vc51 manifest.

## 2026-12-28 — logical exits scored by full-path latency; manual fastest tap resolves strictly (#253, #257; shipped in 0.3.46/vc50)

- Server-measured relay→exit connect RTT (`plexus-lane-connect-ms`) is added
  to the locally measured entry RTT, so relayed logical exits display and
  order by the honest full path instead of collapsing to the cheap Moscow
  entry leg. Rows without measured CONNECT telemetry render unknown rather
  than presenting the automatic selection's conservative cold-start prior as
  evidence; through-tunnel verification latency stays out of row ordering.
- Cache migration to the telemetry-bearing subscription is proven by the
  cached document content itself (any lane CONNECT marker): the first
  foreground migration refresh bypasses the inherited 6h automatic-attempt
  gate once, repeat attempts use their own 15-minute gate. Before this, an
  upgraded client could sit on a pre-telemetry cache for hours behind the
  ordinary throttle — the field shape of "Moscow/Finland ping never
  appears".
- Automatic/background fastest-EU resolution is unchanged (15 ms incumbent
  hysteresis, no spontaneous exit switching), but a deliberate user tap on
  the automatic-fastest control is now a command: it resolves with zero
  margin, so any challenger even 1 ms faster wins. The strictness is
  threaded into the connect-time re-resolution — without that, hysteresis
  would silently undo the tap while the old tunnel is still the incumbent.
  Exact ties keep the incumbent; concrete-city rows and all non-interactive
  paths keep existing behavior. Phone-verified: Frankfurt at +11 ms inside
  the old margin switched to Helsinki within 4 s of the tap; a repeat tap
  on the already-fastest row caused no tunnel restart.
- Published as release 0.3.46 (versionCode 50) to the direct channel on
  2026-12-28: CI release run with reproduced-engine hash match and vkturn
  present, APKs signed with the offline upload key, manifest signed with
  the update key, byte-exact download verified through the production
  serving path.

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
