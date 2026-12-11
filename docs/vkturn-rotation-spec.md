# TZ: stream rotation mechanics for the turnvk engine

Implementation spec for a fresh session. Read first:
`docs/vkturn-phase2-design-sketch.md` (§6a rotation policy, user decisions),
`docs/vkturn-gate-report.md` (measured facts), `engines/turnvk/README.md`.
Code anchor: `engines/turnvk/internal/client/shim.go`.

## Measured facts that shape this work (do not re-measure)

- Allocations SURVIVE credential expiry (zero media loss 38+ min past death).
  Rotation therefore serves stealth-duration only, never survival — a missed
  or failed rotation MUST NOT be treated as an error state.
- Credential lifetime exactly 8h; harvest cost 0.3-1.6s.
- Quota: 10 concurrent allocations per credential.
- Current rebind is a close-stub (`shim.go` heartbeatLoop: `s.Close()`),
  no respawn exists — the night-2026-12-09 soak died at first rebind,
  proving the defect empirically.

## Goal

Production-grade rotation inside the Go engine:

1. **Pool supervisor**: streams that die (any reason) are respawned with
   exponential backoff (start ~1s, cap ~30s, jittered) as long as the shim
   is running. The shim must report pool health (established/total) so the
   future client integration can treat sustained partial pools as evidence.
2. **Rotation scheduler**: per-stream randomized rotation age in a
   configurable window (default 60-120 min, staggered — the existing
   `index*13s` deterministic staggering is a starting point, make it
   randomized instead). When a stream reaches its rotation age, the pool
   respawns it — with a FRESH credential if the provider has one.
3. **Credential provider interface** (Go interface in the engine):
   `type CredentialProvider interface { Credentials(ctx) (Credential, error) }`
   — the measurement binaries implement it from `-cred` JSON files
   (re-reading the file each rotation, so an external harvester process can
   refresh credentials out-of-band); production will implement it over the
   harvester. The engine must not embed harvest logic.
4. **Overlap cutover**: replacement stream is fully established (TURN
   allocation + DTLS + HELLO ack) BEFORE the old stream closes; old stream
   then drains ~2s for in-flight packets. Target: zero-loss cutover at the
   frame level. Measure and report cutover loss in the soak harness.
5. **Failure semantics**: rotation failure (harvest/allocate/DTLS failure)
   keeps the OLD stream running — never trade a working stream for a
   rotation attempt. Retry next tick with backoff. Rotation is best-effort
   stealth, liveness is mandatory.

## Harness upgrades (part of the deliverable)

- `turnvk-soak`: must follow streams across respawns (measure end-to-end
  datagram flow, not one stream identity) so rotation itself is measured.
  Report per-cutover loss events distinctly from network loss.
- A rotation-focused measurement run: pool of 2 streams, rotation window
  2-4min (accelerated), 30+ min, expect: continuous probe flow, cutover
  loss ≈ 0, no stream-count collapse. Record numbers into
  `docs/vkturn-measurements.md`.

## Hard requirements

- No secrets in process args or logs (use the cmdutil `-cred`/`-secret-file`
  discipline already in place).
- `go test ./...`, `go vet`, race tests green; extend the loopback
  integration test with a rotation scenario (short ages, fake fast clock
  not required — real short timers acceptable).
- Keep measurement-only scope: NO client/app integration in this work.
- English, conventional commits, feature branch in a worktree off
  `feat/vkturn-transport` (coordinate: cherry-pick/merge back after
  review, additive changes preferred).

## Explicitly out of scope

- Harvest logic itself (provider interface only), join-link minting,
  WebView library integration, client failover-matrix wiring.
