# vkturn unified xray-path design (supersedes the split mode)

Status: approved direction 2026-12-11, implementation in flight.
The original `vkturn-service-integration.md` split mode (AWG owns the TUN,
xray down) is superseded before ever shipping: it cannot honor bypass
routing. This document is the authoritative design; the older doc stays as
history of the analysis.

## Core decision: routing before encapsulation

xray always owns the Android TUN through its native tun inbound — in every
mode, vkturn included. All routing, sniffing, bypass catalogs and freedom
fragmentation work unchanged. Non-bypass traffic in vkturn mode leaves xray
through a socks5 outbound to a loopback proxy that is backed by the AWG
tunnel:

```
Android TUN -> xray tun inbound (all routing as in normal mode)
  |- bypass/direct rules -> freedom outbound, protected sockets, unchanged
  `- default -> socks5 outbound 127.0.0.1:<awg-socks-port>
        `- in-process socks5 server (awgmobile)
             `- gvisor netstack dial inside the AWG channel-TUN device
                  `- AWG encrypt -> UDP -> shim -> VK TURN -> terminator -> AWG server
```

Consequences:

- No split mode in PlexusVpnService: tunnel ownership, monitor loop,
  liveness, night saver and teardown stay uniform across all transports.
- A vkturn connect attempt is: ensure device peer + credential -> start shim
  -> start awg netstack-socks daemon -> start xray with the vkturn config
  variant. The daemon never touches the TUN fd.
- The socks egress IP is the tunnel address; server-side NAT is unchanged.
- xray cannot speak AWG itself (server expects junk-obfuscated messages),
  so amneziawg-go client-side is permanent — no simplification there.

## New component: awgmobile socks mode

- Channel-TUN AWG device + gvisor netstack, ported from the proven e2e
  harness (same gvisor replace + one-line patch, now inside gocore).
- socks5 server on 127.0.0.1, random high port, auth-less (loopback only):
  - CONNECT: netstack TCP dial through the tunnel;
  - UDP ASSOCIATE: netstack UDP through the tunnel (QUIC/DNS inside the
    tunnel depend on this — required, not optional);
  - domain ATYP: resolve through the tunnel (UDP 53 to a fixed resolver
    such as 1.1.1.1 dialed via netstack) so censored DNS never decides
    routed traffic; xray may also resolve locally for routing decisions —
    both paths must agree nothing leaks outside intent.
- Same protector callback discipline: every UDP socket the AWG device
  opens goes through protect() before use; the socks listener is loopback
  and exempt by construction.
- Stats/rebind/stop mirror the existing tunnel API shape.

## xray config variant

`XrayConfigCompiler` gains a vkturn flag producing: same tun inbound, same
routing rules (bypass conditional — see below), default outbound socks5 to
the loopback port instead of vless+reality. The freedom bypass outbound is
identical to normal mode. Defensive log normalization unchanged.

## Whitelist-mode (БС) conditional bypass

The bypass premise "direct RU connectivity always works" breaks in
whitelist mode: only whitelisted destinations pass direct, and vkturn is
then typically the only working transport (VK infra is whitelisted by
construction). Non-whitelisted RU sites must then ride the tunnel, or they
are simply unreachable. Therefore bypass in vkturn mode is conditional on
direct-path evidence:

- While a vkturn session is active, the service probes direct RU
  reachability outside the tunnel (credential-free TLS fetches to a small
  reference set of high-whitelist-probability RU hosts, same protect()
  machinery and privacy discipline as the existing recovery probes —
  no credentials, no user data, timings/kinds only in diagnostics).
- Evidence is scoped per network exactly like existing health state
  (hashed Wi-Fi/operator + country).
- Three consecutive probe failures -> bypass suppressed: the next config
  compile (and a live reconnect if the session is active) routes Internet
  bypass traffic through the tunnel too. The local-network system carve-out
  remains direct because it is LAN reachability, not an Internet bypass.
  Three consecutive successes restore it. Evidence decays after three days
  like other demotions.
- Normal (non-vkturn) modes are unaffected: there bypass stays static —
  in whitelist mode those transports do not connect at all anyway, so no
  wrong-direct traffic exists to fix.
- Imperfect by nature: whitelisted RU services then hairpin through the
  exit country and geo-blocking services may degrade. Documented as the
  accepted tradeoff — reachability of everything else wins.

## What carries over from the split-mode implementation

Kept: shim lifecycle, credential cache wiring, device peer minting and
provisioning, failover candidate synthesis/evidence, network-bound
control-plane transports, reflection bridge.
Removed: AWG-owns-TUN session path, detached-fd bookkeeping, non-xray
liveness special cases, bypass exclusion under night limiter (bypass now
works — the night interaction returns to uniform behavior).

## Risks / verification gates

1. Double userspace hop cost (xray netstack + awg netstack): measure
   throughput and battery on the phone against the split-mode numbers
   before accepting; the TURN chain is the expected bottleneck.
2. UDP associate correctness: QUIC and DNS in-tunnel must be exercised in
   the emulator e2e, not just TCP.
3. gvisor replace/patch must not break the libXray API surface — the
   javap signature comparison gate from the spike stays.
4. Loopback-only binding of the socks port is a security invariant
   (no auth): lint-test or unit-assert the bind address.
