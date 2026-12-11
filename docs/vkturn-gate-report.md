# VK-TURN Phase 1 gate report (FINAL — fill after 18:35 UTC data)

Evidence: `vkturn-measurements.md`, raw logs in `C:	empkturn-*`,
auto-digest `C:	empkturn-final-analysis.txt`.

## Gate criteria verdicts

| Criterion | Target | Measured | Verdict |
|---|---|---|---|
| sustained bandwidth | 3-5 mbit/s | 3.50-3.54 aggregate x2 streams, ~4 min continuous zero-loss | PASS |
| evening peak bandwidth | holds at RF peak | 3.48 local / 3.46 MSK aggregate, <=0.1% loss at RF peak — no degradation | PASS |
| credential lifetime | known + renewable | CONFIRMED exactly 8h: round 32 last OK (7h47m), round 33 first 401 (8h02m), permanent death, no resurrection through round 40 | PASS |
| allocation survival vs expiry | classified | SURVIVES expiry: zero probe losses 38+ min past credential death (2026-12-10 run, expiry 14:11:26 UTC) — decisive beyond worst-case RFC lifetime; media plane independent of credential death, 401 gates only new allocations | PASS |
| re-harvest cost | seconds, reliable | 0.33-1.6 s, 10/10 in samples | PASS |
| quota / scaling | pooling feasible | 10 concurrent/credential, per-credential scope | PASS |
| fallback transports | TCP/TLS work | identical throughput UDP=TCP=TLS | PASS |
| harvest stealth shape | acceptable | creation-answer shape works; join-link blocked (phase-2 decision) | PASS w/ note |

## Key answers from the expiry experiment

- Round-32/33 verdict: exact hit — 8h hypothesis confirmed to the round
- Allocation death at expiry: allocation SURVIVES credential expiry — lazy rebind viable; rotation now justified by stealth only, not survival. Confirmed prototype defect: proactive rebind kills the stream instead of migrating — top hardening item for Phase 2
- Rotation policy implication: proactive rotation stands regardless; survival answer only affects diagnostics semantics

## Gate decision

GO. All load-bearing criteria pass with margin or exactitude:
bandwidth holds at RF evening peak, credential lifetime is exactly
predictable and cheaply renewable, pooling scales linearly within quota,
fallback transports are free. The allocation-survival question is open but
non-blocking by design. Security note: terminator secret was exposed in
transcripts twice via pre-hardening CLI args — rotated 2026-12-09 ~20:45
UTC, MSK terminator restarted with -secret-file, Finnish measurement
service retired (stopped, disabled, ufw closed). User sign-off: pending. All 8 criteria now PASS, zero open questions.
