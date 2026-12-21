# In-tunnel DNS degradation detection — design note

Date: 2026-12-18. Status: implemented for issue #204; see the 2026-12-21
addendum below for the owner visibility decision, incident-specific root-cause
evidence and the remaining reproduction limitation. Context: client Wi-Fi
reliability investigation (ТЗ `sessions/ТЗ-vpn-client-wifi-reliability-20261218.md`, W3).

## Problem

The 2026-12-17 evidence windows (10:26–10:33 and 19:07–19:57 UTC) show a
failure class the monitor cannot see: DNS resolution inside the tunnel failed
for tens of seconds at a time — the update control plane logged sustained
`UnknownHostException`/timeout streaks against the machine hosts, whose
traffic rides the tunnel — while the tunnel verification kept passing and no
reconnect happened. This is a *partial* degradation: the tunnel moves some
traffic but not the DNS path applications actually depend on. Neither the
pre-#175 passive liveness nor the vc40 proxy-downlink proof covers it,
because both only detect a fully blackholed proxy.

## Why verification can pass while DNS dies

The two paths differ in ways that matter under partial degradation:

- **Verification** is a small HTTPS/TCP fetch through the tunnel.
- **Application DNS** enters the tun toward the interface DNS server, is
  intercepted by xray, possibly rewritten/hijacked by the `dns-filter`
  outbound, and is then resolved against `1.1.1.1`/`1.0.0.1` **through the
  proxy chain** — which for most transports means UDP-over-tunnel
  encapsulation or an additional forwarding stage.

UDP forwarding can blackhole independently of TCP: NAT mapping timeouts on
rapid network churn, server-side UDP rate limiting, or transport-specific UDP
degradation all kill DNS while TCP verification stays green. The DNS path
also simply has more moving parts (filter rewrite, hijack rules, resolver
upstream) that can fail one at a time.

## Design

### Probe primitive

A raw DNS wire query over a `DatagramSocket` to the tun interface's configured
DNS server address:

- The packet enters the tun exactly like application DNS does — this is the
  same-path probe, unlike anything answered from a cache or a host resolver.
- `soTimeout` gives an exact, cancellable timeout bound; unlike
  `InetAddress.getAllByName`, the probe neither depends on netd caching nor
  blocks uninterruptibly inside a platform resolver call.
- The qname carries a random per-probe subdomain label
  (`<8-hex>.probe.plexus.ing` shape), which defeats caching at every layer:
  netd, xray, upstream resolvers. **Any well-formed DNS response — including
  NXDOMAIN — proves the path works**, so no server-side zone provisioning is
  needed; a wildcard record can be added later if answer realism ever matters.
- Cost is ~60–100 bytes per direction per probe — negligible against the
  existing HTTPS verification budget.

The alternative (`InetAddress` resolution) was rejected: netd caching makes
results path-inexact, timeouts are platform-controlled, and per-UID routing
quirks diverge from the application path in both directions.

### Cadence and integration

- The probe rides the existing monitor tick evaluation: cheap enough to run
  at the same cadence as verification, jittered in the same style as the
  direct-RU probe rounds so fixed behavioral rhythms do not become a DPI
  fingerprint.
- Night saver reduces or suspends probing exactly like the other active
  checks — radio cost discipline dominates detection latency while the screen
  is off.
- The probe only runs while the tunnel is connected and a usable physical
  network exists; during outages it would only measure the outage the
  verifier already detects.

### Failure handling

- Hysteresis: 2–3 consecutive probe failures (not one) classify as
  `TunnelVerification`-equivalent evidence and feed the existing
  reconnect/failover path — DNS hiccups on network churn must not alone
  trigger reconnects, because transitions already restart the tunnel through
  the #181 machinery.
- Probe latency is a soft signal only: degradation like the observed
  multi-second resolutions is worth a verbose diagnostic event but never
  triggers a reconnect by itself.
- Diagnostics stay local-only per the zero-telemetry boundary:
  `monitor.dnsprobe.outcome` with outcome class, consecutive-failure count
  and latency bucket — never qnames.

### Visibility analysis (open question for the owner)

Probe queries travel inside the tunnel, so censorship middleboxes see only
the same tunnel transport they already see. The exit node (ours) and the
upstream resolver (`1.1.1.1`) observe a randomized-subdomain query pattern at
roughly the monitor cadence. That is a behavioral fingerprint in the same
class as the existing verification probes, but it is new evidence at the
resolver layer and the ТЗ explicitly leaves the acceptability decision to the
owner. Mitigations if approved with constraints: lower cadence, jitter,
alignment with existing probe timing, or resolving a fixed first-party name
with cache-busting accepted as imperfect.

## Interaction with existing mechanisms

- **#181 network-transition repair** handles shape/transport transitions;
  the DNS probe covers the degradation class that survives them.
- **dns-filter enabled/disabled** changes the interception path but not the
  probe validity: the probe measures end-to-end resolution, whichever
  components sit in between. A filter misconfiguration that breaks resolution
  *is* a tunnel degradation from the user's perspective and should count.
- **#183 bootstrap DNS** is a separate concern (direct, outside the tunnel)
  and unaffected.

## Acceptance for the implementation PR

- Fake-transport unit tests: consecutive-failure hysteresis, success reset,
  NXDOMAIN-as-success, timeout bounding, night-saver cadence.
- No measurable steady-state traffic increase beyond a few KB/day.
- Reconnect behavior unchanged when DNS is healthy.


## 2026-12-21 implementation addendum for issue #204

### Owner visibility decision

The owner delegated the open visibility/cadence choice while asking for the
reliability fixes to ship in the next release. The implementation keeps the
random first-party qname shape (`<8-hex>.probe.plexus.ing`) on every monitor
tick, including ticks where passive traffic suppresses the HTTPS probe.
Rationale:

- `.invalid` is reserved but is also a special-cased namespace in resolver and
  middlebox implementations; a controlled first-party zone gives the most
  deterministic NXDOMAIN/NOERROR wire outcome without depending on its exact
  allocation.
- The exit is already first-party infrastructure, and Cloudflare is already
  the upstream resolver operator. The incremental visibility is therefore the
  randomized query rhythm, not a new trust boundary.
- Suppressing the canary while `traffic_proven` is true would recreate the
  measurement blind spot for long-lived TCP traffic. Issue #204 explicitly
  calls for DNS-liveness probing independent of `traffic_proven`.
- The probe is aligned with the existing monitor cadence rather than adding a
  second independent timer. Night saver stretches that cadence through the
  existing monitor intervals.

### Root-cause evidence and transport hardening

The exact 2026-12-21 incident cannot be retroactively proved to a single xray
line: access/DNS debug logs are deliberately disabled, no packet capture exists,
and the diagnostic export did not contain resolver-layer evidence. The field
signature is nevertheless specific: raw TCP through the tunnel worked while
cache-independent user-facing DNS hung for 35+ minutes.

Inspection of the pinned xray-core v26.11.9 source identified the fragile
component class matching that signature:

- with filtering enabled, unmatched A/AAAA application queries were hijacked
  into xray's internal DNS client;
- the classic UDP nameserver implementation centralizes upstream queries in a
  reusable UDP dispatcher association, while forwarded non-A/AAAA queries also
  used UDP forwarding;
- the production transports carry that upstream DNS as UDP-over-tunnel, a data
  plane that can degrade independently of the TCP plane used by the HTTPS
  verifier. VLESS/xhttp/vkturn transport details determine where the loss
  appears, but the client configuration made *all* user-facing resolution depend
  on it.

The implementation therefore removes the independent UDP dependency rather
than relying on reconnects alone: the internal resolvers are `tcp://1.1.1.1`
and `tcp://1.0.0.1`, `dns-filter` uses `rewriteNetwork: tcp`, and the
filtering-independent `dns-forward` outbound used when filtering is disabled
also converts upstream DNS to TCP while preserving the originally addressed
resolver. Applications still speak ordinary plaintext UDP/TCP DNS into the
tun; the conversion happens inside xray after filtering/policy evaluation.
This is a stock xray configuration mechanism, not an engine patch.

The canary remains necessary after that hardening: filter artifacts, routing
mistakes, Android owner attribution, xray dispatcher stalls and platform
constraints can still break resolution while generic TCP works. Canary failure
is therefore the authoritative user-facing DNS-plane signal and feeds the same
two-failure reconnect hysteresis as tunnel verification.

### Residual platform/upstream constraints

- App-inclusion split tunneling can keep the VPN application itself outside
  the tun (the same unresolved control-plane contour documented as issue
  #182). An unprotected canary socket would then measure the physical network,
  so the canary is deliberately skipped in that contour rather than producing
  false evidence.
- xray-core's TUN UDP full-cone table is keyed by source socket, not original
  destination. Upstream reports in the v26.11.9 timeframe show that UDP source
  port reuse can inherit a stale route. Android netd resolver socket behavior
  is OEM/version-dependent, so this cannot be named as the proven #204 cause;
  it is a residual upstream hazard to watch if canary failures survive the
  TCP/53 hardening.

### Live validation and remaining reproduction boundary

Validated on a rooted Android 16 x86_64 emulator with the instrumented vc42
build on 2026-12-21 (UTC):

- Baseline: `reality-msk` connected in 3365 ms; the in-app update manifest
  fetch returned HTTP 200; four consecutive monitor canaries succeeded with
  1372–1909 ms latencies. The tun interface was up with `10.0.0.2/32`.
- Controlled DNS-plane fault injection: an OUTPUT filter dropped UDP/53 only
  when routed into the active tun (`-o tun0`). The rule counter collected two
  probe packets (142 bytes); the first monitor tick logged
  `monitor.dnsprobe.outcome outcome=ioerror ... consecutiveFailures=1` and the
  next tick `consecutiveFailures=2` with `failureLayer=dns` and
  `engineRunning=true`.
- Recovery required no manual intervention: the service selected
  `reality-msk-gg`, connected in 1455 ms and logged
  `monitor.reconnect reason=verify-failure outcome=success`. Post-recovery
  canaries succeeded again with 1116–1452 ms latencies. The injected rule was
  removed and verified absent.

This validates the end-to-end client behavior required here: same-path DNS
failure evidence, two-failure hysteresis and automatic reconnect while the
engine remains up. It is still not a byte-for-byte reproduction of the owner
incident. The injection was at the tunnel entry path, not at the exit's
upstream resolver egress; after the TCP rewrite, upstream DNS is encapsulated
inside the proxy connection and cannot be selectively blocked from inside the
guest without also blocking the whole tunnel. No production exit firewall was
mutated. Consequently the exact original xray component remains unproven, and
the claim that exit-side UDP/53 loss no longer affects resolution rests on the
stock xray `rewriteNetwork: tcp` configuration, pinned xray source inspection
and positive emulator resolution — not on a production packet capture or an
isolated exit-side negative test. The original Motorola/carrier/wi-fi-flap
sequence was also not reproduced.
