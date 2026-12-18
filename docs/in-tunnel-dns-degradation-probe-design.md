# In-tunnel DNS degradation detection — design note

Date: 2026-12-18. Status: design, implementation pending owner decision and
field data from the W1 diagnostics ring. Context: client Wi-Fi reliability
investigation (ТЗ `sessions/ТЗ-vpn-client-wifi-reliability-20261218.md`, W3).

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
