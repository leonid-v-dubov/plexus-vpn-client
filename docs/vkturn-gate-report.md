# VK-TURN Phase 1 gate report (FINAL — fill after 18:35 UTC data)

Evidence: `vkturn-measurements.md`, raw logs in `C:	empkturn-*`,
auto-digest `C:	empkturn-final-analysis.txt`.

## Gate criteria verdicts

| Criterion | Target | Measured | Verdict |
|---|---|---|---|
| sustained bandwidth | 3-5 mbit/s | 3.50-3.54 aggregate x2 streams, ~4 min continuous zero-loss | PASS (fill evening peak) |
| evening peak bandwidth | holds at RF peak | FILL: local/MSK 16:00 UTC results | TBD |
| credential lifetime | known + renewable | 8h embedded hypothesis; FILL round-33 verdict | TBD |
| allocation survival vs expiry | classified | FILL: soak behavior at 16:22 UTC | TBD |
| re-harvest cost | seconds, reliable | 0.33-1.6 s, 10/10 in samples | PASS |
| quota / scaling | pooling feasible | 10 concurrent/credential, per-credential scope | PASS |
| fallback transports | TCP/TLS work | identical throughput UDP=TCP=TLS | PASS |
| harvest stealth shape | acceptable | creation-answer shape works; join-link blocked (phase-2 decision) | PASS w/ note |

## Key answers from the expiry experiment

- Round-32/33 verdict: FILL
- Allocation death at expiry: FILL (died exactly / survived / degraded)
- Rotation policy implication: FILL (proactive 30-90min confirmed /
  lazy re-harvest viable)

## Gate decision

FILL: GO / NO-GO / conditional, with reasoning and user sign-off.
