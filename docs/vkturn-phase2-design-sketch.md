# VK-TURN Phase 2 design sketch (decision-support draft, NOT approved work)

This document exists to accelerate the user's go/no-go review. Nothing here
is implemented outside `engines/turnvk`; Phase 2 starts only on explicit
approval. Facts cite `vkturn-measurements.md` (2026-12-09).

## 1. Product shape

A new transport candidate in the client's failover matrix: **vkturn**. When
selected, the AWG tunnel's endpoint is rewritten to `127.0.0.1:<shim-port>`;
the shim (Go engine, gomobile bundle) carries datagrams over VK-relayed
TURN media to the terminator, which re-injects them toward the real AWG
interface. Peer minting/revocation/accounting unchanged — terminator is a
dumb datagram mover in front of the existing AWG server side.

Position in the matrix: below direct Reality and relay entries in cost
(latency ~100 ms added RTT, third-party ride), above nothing — this is the
end-state-filter survival transport, not a performance option. Selection
policy: candidate only when hard failure evidence accumulates on direct
paths, or explicit user opt-in.

## 2. Credential lifecycle (measured facts drive this)

- Harvest: automated guest chain (`auth/guest → wim → okcalls → anonymLogin
  → startConversation`), cost 0.4-1.6 s, no captcha observed. WebView
  interactive fallback only if VK adds anti-bot — the decision-2 premise
  ("anti-bot arms race is unavoidable") did not materialize so far.
- Credential lifetime 8h (embedded expiry). Policy: re-harvest at 6-7h or
  on first allocation failure; harvest is cheap enough to be optimistic.
- Allocation survival: TBD by the running soak. Refresh re-authenticates, so
  allocations die at credential expiry regardless — media-health-driven
  rebind is mandatory anyway (pion never signals refresh failure).
- Reconnect cost estimate: harvest 1.5s + allocate ~0.3s + DTLS ~0.2s +
  HELLO ~0.1s ≈ 2s worst case — comparable to a Reality reconnect.

## 3. Stream pool

- Default 2 streams (3.5 mbit/s clean aggregate), allow 3 for high-demand
  profiles (5.2 mbit/s measured). More is abuse surface without benefit.
- Endpoints: credentials are fleet-wide — pick by measured RTT, rotate on
  failure. Both urls of a harvest answer are valid candidates.
- One stream failure must not flap the tunnel: the shim already supervises
  per-stream rebinds independently.

## 4. Control transport policy

- Primary: UDP (lowest RTT, best camouflage as call media).
- Fallback ladder on control-plane failure evidence: UDP → TCP → TLS.
  TLS costs +50 ms RTT but no throughput penalty (measured) and is the
  most DPI-resistant shape (TLS 1.3 + valid VK wildcard cert).
- The fallback decision belongs in the same health-evidence framework as
  the existing transport failover — no separate machinery.

## 5. Server terminator (production shape)

- Go daemon co-located with the AWG server side; forwards datagrams to
  `127.0.0.1:<awg-port>` instead of echo mode. One additional UDP port
  open on the host; media-path authentication is the mutual DTLS +
  exporter-bound HELLO already implemented.
- Deployment secret rotation story needed: the measurement incident showed
  process command lines leak it — production shape must read the secret
  from a file at runtime, never CLI args (client side too: Android
  `ps` visibility). **Design correction required before Phase 2.**
- Capacity: single terminator CPU cost trivial at these rates; one instance
  per AWG exit.

## 6. Hard risks carried into Phase 2

1. **De-whitelisting of VK relay IPs** kills the transport regardless of
   protocol shaping. No mitigation — this is the existential risk of the
   whole class; the hedge is that killing VK calls infra is politically
   expensive for the filter operators.
2. **VK countermeasures against the harvest chain**: guest creation may
   gain captcha/account requirements (already happened once on vk.ru).
   Mitigation: WebView interactive fallback design ready; monitor harvest
   success rate in production telemetry-free manner (local diagnostics).
3. **Abuse-scale visibility**: per-user 3 mints/day + video-call-shaped
   traffic is a light footprint; multi-user scale multiplies it. Personal
   plan-Z first, fleet decision later.
4. **Fragmentation**: >1000-byte datagrams split into multi-frame sequences;
   loss correlation slightly amplifies effective loss for large packets.
   Inner AWG MTU should be tuned down (~880-900) in vkturn mode — measure
   in Phase 2 integration testing.
5. **Credential expiry wall**: all streams die at 8h regardless — schedule
   rebind BEFORE expiry (harvest at 7h, rebind streams lazily onto the new
   credential). Zero-downtime rotation is possible because rebind is
   per-stream and the pool tolerates single-stream absence.

## 5a. The terminator-to-AWG forwarding leg (production shape)

Already implemented in the terminator: `-forward <ip:port>` switches each
media session from echo mode to a dedicated upstream UDP socket toward the
AWG endpoint; upstream replies route back into the owning stream. Per-
session sockets give correct NAT-like demuxing without inspecting payload.

Leg properties:
- terminator on the RF host, AWG on the foreign VPS: this is the single
  controlled cross-border flow of the whole design. It carries only
  AWG-encrypted UDP (opaque WireGuard-shaped datagrams) at tunnel rates.
- Failure handling: if the leg breaks, media health evidence on all
  streams degrades — the client sees a normal tunnel failure and the
  failover matrix does its ordinary job; no special machinery.
- Hardening options when needed: pin the flow through the existing xhttp
  reserve or any surviving server-side transport; since it is ONE flow
  from ONE controlled host, even exotic shaping is cheap. Initial shape:
  plain UDP, same profile as today's relay-to-VPS operational traffic.
- The RF terminator thus never needs foreign whitelist status for the
  media plane itself; only this one thin upstream leg crosses the border.

## 6a. Rotation policy and channel diversity (user review 2026-12-09)

**Rotation**: production default is randomized rotation every 30-90 min:
harvest fresh credential, rebind pool streams one at a time (zero user-
visible interruption — the pool tolerates single-stream absence by design).
Rationale: continuous multi-hour allocations are the strongest relay-
telemetry anomaly (real calls last minutes); rotation also spreads load
across the relay fleet and constantly exercises the rebind path. Cost:
mint count multiplies (~48/day at 30 min vs 3/day for full-lifetime use)
— the API-side empty-call anomaly grows. Resolution of that tension is
the join-link harvest shape (minting via joins into one persistent call
looks *more* natural, not less) — priority of unblocking
`getAnonymTokenByLink` (webapp apiKey) is raised accordingly.

**Channel diversity**: the engine stack (wire protocol, shim, terminator,
pooling) is transport-agnostic by design; only the credential harvest
module and TURN endpoint selection are VK-specific. Additional whitelisted
media/TURN carriers plug in as new harvest modules behind the same
transport interface — vkturn is the first carrier of the class, and
switching between carriers lives in the existing failover matrix, not in
new machinery.

## 7. User decisions (2026-12-09 review)

1. **WebView interactive harvester: build ahead as a pluggable library** —
   not integrated into the app, but implemented and tested as a drop-in
   module so it can be wired in quickly if VK deploys anti-bot against the
   automated chain.
2. **Fleet exposure: separate role only** if ever. Personal plan-Z first.
   Detectability analysis: the API-side pattern (empty calls nobody joins)
   is low-volume noise at personal scale; the relay-telemetry side (TURN
   allocations relaying media to non-participant internet hosts for hours)
   is trivially visible IF VK builds even basic relay analytics, and
   statistically obvious at fleet scale. Legal framing: ToS violation in
   fact, gray-zone use of freely-issued anonymous credentials; criminal
   exposure implausible at personal scale, but fleet scale becomes both
   visible and potentially actionable. Not a legal opinion.
3. **Terminator placement: tests stay on the main VPS; production shape
   should prefer an RF host.** Rationale: the relay-to-terminator leg then
   stays entirely inside the RF perimeter instead of depending on VK
   datacenter foreign connectivity surviving the end state. The new
   terminator-to-AWG cross-border leg is a single controlled UDP flow —
   datacenter connectivity is not consumer filtering, and worst case that
   one flow can ride its own fallback transport. Cost: RF jurisdiction
   exposure (the host forwards opaque encrypted UDP), RF VPS cost; the
   existing MSK firstbyte host is a theoretical co-location candidate with
   the usual production-inventory trade-off.
4. **Measurement service on UDP 46000: conditional close** — if no further
   tests are pending, stop the service and close the firewall port, but
   document the exact re-enablement steps (systemd unit, ufw rule, binary
   deployment) so re-setup takes minutes. If more tests are needed, keep
   running.
