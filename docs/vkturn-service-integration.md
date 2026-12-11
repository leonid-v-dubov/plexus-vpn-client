# vkturn integration into PlexusVpnService (P5 design)

Status: design record, 2026-12-10. Builds on `vkturn-config-delivery.md` (P3)
and the P2/P4 runtime pieces. Nothing here is implemented yet.

## Shape of the integration

vkturn is **one more same-exit transport candidate**, not a separate mode. A
synthetic `Endpoint` with `protocol = TransportProtocol.AmneziaWg` and the same
title as its exit joins the candidate universe last, so the existing
orchestrator, backoff, health evidence, monitor loop and recovery probing work
unchanged:

- direct REALITY decoys first, relays, the xhttp reserve — exactly as today;
- vkturn last: the most expensive path (VK TURN relay + terminator + AWG),
  reached only after the cheaper candidates of the same exit failed;
- while vkturn is connected it behaves like a reserve transport: primary
  recovery probing keeps running and the tunnel moves back when a direct path
  heals (`isReserveTransport` extends to `AmneziaWg`);
- `sameExit` holds because `exitKey` derives from the title and the synthetic
  endpoint carries its exit's title. Throughput demotion evidence is scoped
  per endpoint id, so the slow fallback never poisons direct siblings beyond
  the existing shared-outer-path rules.

## Activation gates

The candidate exists only when ALL hold:

1. the subscription snapshot carries `#plexus-vkturn` metadata (server fleet
   configuration, absent = feature off server-side);
2. the process runs the combined gocore runtime — official-runtime builds
   probe it once by reflection (`awgmobile.Awgmobile` presence) and never
   offer the candidate;
3. device peer material exists in the encrypted store or can be minted
   (provisioning below).

## Provisioning timing — the key bootstrap decision

The device peer is minted **eagerly after every successful subscription
refresh**, never first at failover time. Rationale: vkturn exists for
networks where nothing of ours is reachable any more — a control-plane mint
at that moment may already be impossible, while a subscription refresh by
definition happened when connectivity still worked. Minting is idempotent
and cheap (one POST); failure is silent and retry happens at the next
refresh. The minted material (device keypair, tunnel address, server
parameters) sits encrypted until needed.

At vkturn connect time the client only needs fresh VK TURN credentials —
harvested against `u.myteam.vmailru.net`, which is precisely the
infrastructure expected to survive the whitelist scenarios this transport
targets. If material is missing at connect time anyway (fresh install
straight into a hostile network), a lazy mint is still attempted; its
failure simply removes the candidate from that run.

## Network binding of control-plane traffic

All vkturn control-plane traffic (device-peer mint, credential harvest)
must avoid the tunnel even when a blackhole interface exists:

- harvest transport: `Network.openConnection` bound to the underlying
  physical network (`ConnectivityManager.allNetworks`, first with
  TRANSPORT_WIFI/CELLULAR, never TRANSPORT_VPN), plugged into
  `UrlConnectionHarvestTransport`'s connection factory;
- the same network binding wraps the mint POST;
- when no underlying network is found the operation fails as a network
  failure — never silently through the tunnel (a tunnel-bound mint would
  both loop and leak).

## Connect sequence (inside `AndroidTunnelOperations`)

For the vkturn endpoint, `startTunnel` replaces the xray path:

1. load device state; build the credential pipeline:
   `VkTurnCredentialCache` over `FallbackVkTurnHarvester(HttpVkTurnHarvester,
   WebViewVkTurnHarvester)` with the network-bound transport;
2. `Turnvkmobile.start(shimConfig, protector, credentialSource, events)` —
   protector delegates to `VpnService.protect(fd)` for every off-device
   socket the shim opens, events feed `DiagnosticLog` metadata
   (kind/slot/pool counts only);
3. `waitEstablished` bounded (~15 s) — a pool that never establishes is a
   connect-level failure of this candidate;
4. establish the TUN interface with the server-hinted MTU (default 880)
   instead of the xray-path 1500;
5. `Awgmobile.startTunnel(tunFd, tunnelConfigJson, protector)` with
   `endpoint = 127.0.0.1:<shimPort>`;
6. traffic verification is unchanged (`TunnelTrafficVerifier`).

Teardown stops the AWG tunnel and the shim. `preflightConnect` is a no-op
success for vkturn: there is no meaningful direct TCP probe of a relayed
path — the connect itself is the evidence.

## Failure and recovery semantics

- Shim pool death or rotation failure surface through the event listener;
  the monitor loop's existing probe failure path handles reconnection —
  v1 recovery is a full reconnect of the candidate (shim restart),
  `Tunnel.rebind()` is a later refinement.
- Rotation keeps working inside a connected tunnel because the shim's new
  streams are protected off-device exactly like the initial ones.
- Credential refresh happens through `CredentialSource` callbacks — the
  engine asks, the cache decides; the service does not schedule anything.

## Honest v1 limitations (documented, not hidden)

- **Domain bypass lists are not honored in vkturn mode.** Bypass compiles
  into xray routing rules; AWG has no routing engine, and interface-level
  routes are IP-based, not domain-based. In fallback scenarios connectivity
  outranks the bypass optimization. Re-evaluate if a DNS-aware bypass layer
  ever lands.
- **Night-saver traffic limiting cannot be enforced inside AWG** (the
  blackhole lives in xray routing). While the night traffic limiter is
  active the vkturn candidate is excluded rather than silently punching
  through; interface-level split tunneling still applies in daytime.
- **IPv6**: the AWG config carries `allowed_ip=0.0.0.0/0` only; the interface
  still offers IPv6 locally but traffic v6 is out of scope for v1.
- Battery/churn cost of the extra shim streams is accepted for a fallback
  transport that only activates when nothing else works.

## Diagnostics and privacy

Events and failures log kinds, pool counts, timings and error classes only.
Never: TURN urls/usernames/credentials, terminator secrets, device public or
private keys, subscription tokens. This matches the repo's diagnostic rules;
the zero-telemetry invariant is unchanged — nothing new leaves the device.

## Open questions resolved during implementation

- Exact synthetic-endpoint id scheme (`<exit>:vkturn` style) and its
  interaction with persisted health evidence.
- Whether reusing the same MTU for the xhttp reserve and vkturn simplifies
  interface rebuilds (probably not — different engines anyway).
- Rotation-soak behavior on real devices (P7 measurement).
