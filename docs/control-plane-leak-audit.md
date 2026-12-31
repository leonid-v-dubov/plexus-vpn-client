# Control-plane and leak-hygiene audit

Date: 2026-12-18; updated 2026-12-21 for connected-session quality reference probes and the in-tunnel DNS canary. Scope: the Android client in this repository. This audit is
part of the foreign-traffic metering response program, but it is not a promise
of traffic invisibility: a VPN client necessarily creates some network evidence.
The privacy boundary here is narrower — application traffic must not bypass the
tunnel unintentionally, plaintext application DNS must not expose destinations,
and every deliberate physical-network control-plane flow must be explicit.

## Small fixes landed with this audit

1. **Plaintext application DNS can no longer fall into the inclusion-mode
   terminal direct rule.** When DNS filtering is enabled, port-53 traffic is
   still intercepted by the xray DNS outbound. When filtering is disabled, an
   explicit port-53 `proxy` rule now sits after the local-network carve-out and
   before user domain/application inclusion rules. Exclusion mode already sent
   that traffic to the first outbound; the explicit rule makes the invariant
   independent of split-tunnel mode and broad user bypass atoms.
2. **Application-owner inclusion rules now stay behind system network rules.**
   The proxied-UID rule is inserted after the LAN carve-out and DNS rule, not
   ahead of them. Included applications therefore keep local-network access
   and cannot bypass DNS hygiene, while their Internet traffic still precedes
   the terminal direct catch-all.
3. **The soft kill switch treats `NoEndpoints` as a failure boundary.** A
   reconnect that loses every usable endpoint no longer closes an existing
   blackhole interface into direct physical routing when the soft kill switch
   is enabled. Fail-open behavior without that setting is unchanged.
4. **Interface reuse is address-family-shape-aware.** The kill-switch blackhole
   may be reused only when its IPv6 mirror still matches the current underlying
   network. This removes stale `::/0` reuse across reconnects, but it is not
   the complete network-transition fix: see issue #181.

## First-party and control-plane traffic inventory

Visibility classes used below:

- **physical-direct**: the operator sees the connection on the physical network;
- **tunneled**: the operator sees only tunnel transport, while the destination
  sees the VPN exit;
- **mixed/contour-dependent**: routing depends on the app's split-tunnel
  contours or on whether a verified tunnel already exists;
- **local-only**: no automatic network upload exists.

| Flow | Current path and visibility | Assessment / cost of changing it |
| --- | --- | --- |
| Sign-in, bearer minting, provisioning, subscription fetch, account split-tunnel sync, feedback and availability upload | `VpnAuthClient` uses strict platform TLS, no redirects and the first-party `api.plexus.ing` / `ru.api.plexus.ing` host family over process-default connectivity. In the ordinary full-tunnel shape these requests ride the tunnel after it is up. In domain-inclusion mode the terminal direct rule can send them direct inside xray; in app-inclusion mode Android can keep the VPN app itself outside the tun because the user picker cannot include it. | **Mixed/contour-dependent, not acceptable as an accidental invariant.** TLS hides paths and tokens, but SNI/IP of the machine API family strongly correlate with Plexus use. Making it tunnel-internal is not a tiny routing patch: recovery must not depend circularly on a dead tunnel, and the right failure semantics are a product/trust decision. Tracked as issue #182. |
| Update metadata | Full-flavor service-loop checks use the same first-party host family, strict platform TLS and no redirects. Checks are rate-limited, paused by night saver and fire-and-forget so they do not delay tunnel health probing. The Play flavor does not use this updater. | Same inclusion-contour exposure as the rest of the machine API. The current comment that machine hosts are reachable "exactly while the tunnel is up" is an aspiration, not a guaranteed routing invariant in inclusion contours. Covered by issue #182. |
| Update artifact download | The full flavor now downloads artifact bytes in its own process through the foreground update-download service, using bounded parallel HTTP ranges. In the ordinary full tunnel those requests ride the tunnel; app-inclusion capture and domain-inclusion terminal direct routing can still make them physical-direct. While a verified tunnel is connected or degraded the client prefers the direct `api` edge host to avoid the Moscow-relay hairpin, with the other first-party mirror as fallback. | **Separate-process structural gap fixed; routing policy still contour-dependent.** Because the downloader is now in-process, owner-UID or contour policy can actually govern it. That explicit control-plane policy remains issue #182 rather than being claimed here. |
| Push | No FCM or other client push channel exists in this app. Night saver merely avoids blocking other applications' push infrastructure packages. | Nothing to tunnel. |
| Crash reporting and diagnostics | There is no automatic Crashlytics/analytics upload. `DiagnosticLog` is local, verbose networking diagnostics are opt-in, and feedback/diagnostic export is user-initiated. Availability reporting is separately opt-in, default off, coarse-cohort only and queued locally when disabled. | **Local-only / consented.** No unexpected leak found. Preserve the rule that diagnostics never gain destination, endpoint-address or network-name telemetry by default. |
| Endpoint RTT rows and relay ping-pool coverage | Foreground-only direct TCP connects to endpoint entry host:port. Sockets are `protect()`ed outside an active tunnel because these probes measure the direct entry path by definition. Relay coverage is capped to stale groups, roughly a few handshakes per hour per relay. | **Deliberate physical-direct measurement.** It carries no credentials or user payload, but entry IP correlation is inherent. It cannot be tunnel-internal without measuring the tunnel loop instead of the direct path. Possible reduction is a product decision, not an accidental leak. |
| Provider baseline speedtest | Runs only while the tunnel is down, foreground-bound and non-roaming, against the first-party payload host. | **Deliberate physical-direct measurement.** Its purpose is direct-path comparison. It is not a reconnect-window application leak. |
| Tunnel traffic verification | Cloudflare and Google mass-market static assets ride the tunnel; verification consumes and discards at least 32 KiB of response payload so early-stalled behavioral blackholes cannot pass, all targets must fail before failure is counted, and body contents never enter diagnostics. | **Tunneled third-party connectivity probes.** They do not expose the physical operator to those destinations, but they remain third-party probes from the VPN exit. |
| In-tunnel DNS canary | Once per monitor cycle a raw DNS wire query rides INTO the tun on a socket that is deliberately never `protect()`ed, because the probe must measure the interception/forwarding path applications depend on. The qname is a random single-use `<8hex>.probe.plexus.ing` label; NXDOMAIN counts as success because it proves the resolver path alive end to end. Resolution chains through the tunnel's proxied TCP/53 upstream, so the physical operator sees only tunnel traffic, while the authoritative resolver for the first-party probe namespace observes the random labels. | **Deliberate first-party liveness evidence.** The authoritative-side visibility is inherent to choosing a first-party namespace — it is what makes the signal cache-independent — but the labels are random per probe and carry no user, device, endpoint or network identity. Diagnostics record outcome, latency, failure layer and the consecutive counter only, never qnames or resolver addresses. A third-party or rootless qname would trade this first-party visibility for third-party visibility without reducing the signal volume. |
| Connected-session quality reference probes | Only after an in-tunnel latency sample already crosses the degradation threshold, credential-free HTTPS probes reuse the compile-time mass-market global reference set on protected sockets. One bounded round is cached for two minutes per network and serves both quality attribution and the opt-in availability baseline cache; no credentials, user payload, hostnames or target identities enter diagnostics or telemetry, only local numeric latencies/coarse state. | **Deliberate physical-direct environment measurement.** It exists solely as the false-positive veto that keeps genuinely slow or whitelist-limited upstreams from causing failover flapping. The cadence is suspect-triggered rather than periodic, but it is still visible control-plane evidence and inherits the Java TLS/client-identity cover-consistency limitation tracked as issue #184. |
| Reserve recovery probes | While a reserve transport is active, credential-free TLS GETs are opened directly to candidate entry host:port with the decoy SNI/host. They require real byte movement (at least 20 KiB) to detect middlebox freezing, then a pinned full connect validates the actual transport. | **Deliberate physical-direct recovery evidence.** The probe cannot ride the reserve it is trying to escape. The credential-free shape is correct for tcp-reality/tls, but xhttp-reality is currently outside the probe matrix: a naive outer-TLS probe would not prove xhttp framing and can false-negative on small cover responses. Issue #185 tracks that recovery gap. The Java TLS fingerprint and in-TLS client User-Agent are not fully cover-consistent either; issue #184 tracks that structural probe hardening. |
| vkturn direct-RU whitelist evidence | While vkturn is active, jittered credential-free TLS probes to constant high-whitelist-probability RU hosts (`vk.com`, `ya.ru`, `www.gosuslugi.ru`) are protected outside the tunnel. | **Deliberate physical-direct environment probe.** The destinations are domestic mass-market constants, not user data, and the cadence is jittered; suppressing the probes would blind whitelist-mode detection. They inherit the same Java TLS/client-identity cover-consistency limitation tracked as issue #184. |
| Availability direct-internet baseline classification | Only when opt-in availability reporting is enabled and a connect/passive-verification failure needs classification, credential-free HTTPS probes check a small shuffled set of compile-time mass-market global references and then RU whitelist references on protected sockets. Results are cached for at most two minutes per network attachment; only the coarse `global`/`ru-only`/`none`/`unknown` state may enter the consented report. | **Deliberate physical-direct environment probe.** It exists precisely to avoid blaming the VPN for a dead or whitelist-only underlying network. The destinations are constants rather than user data, the round is failure-triggered and bounded, and hostnames never enter diagnostics or telemetry. It inherits the same Java TLS/client-identity cover-consistency limitation tracked as issue #184. |
| vkturn peer mint and credential harvest | vkturn control-plane traffic is deliberately bound to the underlying physical network rather than the tunnel. Minting uses the token-keyed first-party subscription API; harvesting uses the VK TURN/API chain implemented in the private artifact. | **Necessary bootstrap/fallback traffic, but visibility is structural.** Routing it through the tunnel it is meant to replace can be circular, especially when ordinary transports are dead. The first-party mint half inherits issue #182; longer-term cover consistency belongs with the vkturn/selfsteal deployment design. |
| Bootstrap DNS resolver selection | Before engine start, plaintext UDP/TCP 53 probes race public anycast resolvers (`1.1.1.1`, `8.8.8.8`, `9.9.9.9`) on protected sockets. The probe name is the constant `cloudflare.com`; the result is cached per network key. xray can then use the selected physical resolver for endpoint hostnames before the tunnel exists. | **Unavoidable pre-tunnel plaintext DNS today, but visible.** It leaks no browsing destination in the probe itself, yet simultaneous use of several public resolvers is distinguishable and endpoint hostname lookups can correlate with VPN infrastructure. The tradeoff is real: operator DNS may be filtered, lying or captive, while public resolvers are visible. Issue #183 tracks reducing this without losing censorship resistance. |

## Plaintext application DNS verdict

There are two separate DNS classes:

1. **Post-tunnel application DNS.** This must never leave plaintext to a public
   resolver in any split-tunnel mode. The audit found the inclusion-mode hole:
   unmatched UDP/TCP port-53 traffic fell through to the terminal direct rule
   when DNS filtering was disabled. The compiler fix above closes it. The
   local-network carve-out remains deliberate: DNS sent to a home router,
   carrier-private resolver or loopback stub cannot be usefully proxied through
   a consumer VPN exit and stays on the LAN/physical access network.
2. **Pre-tunnel bootstrap DNS.** This cannot be tunnel-internal because the
   tunnel does not exist yet. It is limited to resolver selection and endpoint
   resolution, but it is still visible physical-network evidence. The correct
   stage-2 question is not "why is bootstrap DNS direct" but how to reduce the
   amount and distinctiveness of that traffic without accepting operator-DNS
   failure. That is issue #183.

## Kill-switch and failover verdict

Positive evidence:

- Ownerless `INVALID_UID` flows are fail-closed blackholed before user rules,
  mitigating explicit binds into the visible tun interface by excluded apps or
  other Android users.
- Night traffic restriction is enforced inside xray owner routing, not Android
  exclusion, and split exclusions are deliberately suspended while that
  restriction is active so excluded apps cannot evade the block.
- Ordinary failover with the soft kill switch enabled reuses the live
  blackhole interface rather than closing it, so application traffic does not
  fall back to physical routing during endpoint-to-endpoint reconnects.
- Total connect failure preserves that blackhole; this audit extends the same
  treatment to the `NoEndpoints` boundary.
- Hard lockdown state is re-read in the monitor loop rather than cached forever.

Residual gaps:

- **Network-transition repair is proactive but heuristic.** A service-owned
  connectivity callback re-evaluates the interface shape after a debounce
  window; a mismatch must then persist through `NetworkShapeRebuildPolicy`
  hysteresis/holddown before the tunnel restarts, and pure shape rebuilds pin
  the existing endpoint as the first candidate rather than paying a full
  reselection first (fixed in the #181/#211 work). The residual risk is
  selection accuracy: Android does not expose its network ranking, so the
  shape mirrors the validated-first, ethernet > wifi > cellular heuristic —
  a network setup where the system genuinely routes differently can still
  produce a wrong-shape interface until the next transition. Removing that
  class entirely would take an active probe of the protected path.
- **Interface replacement is fail-closed with one fallback exception.** The
  replacement interface is established before the superseded descriptor
  closes, so split-tunnel/night-capture/network-transition rebuilds no longer
  open a direct physical-routing window. The exception is platforms that
  refuse `establish()` over a live interface: one close-and-retry fallback
  keeps the rebuild possible there at the cost of the window, and any genuine
  establish failure of the new shape remains fail-open at the system layer —
  Android gives the application no way to filter traffic without an
  interface.
- **Soft kill switch is not hard lockdown.** If the user revokes VPN consent,
  or if no interface was ever established, Android gives the application no
  way to keep filtering traffic. The UI must keep steering users who need that
  guarantee to the system always-on/lockdown setting.

## Follow-up tickets

- #182 — make first-party control-plane routing explicit in inclusion
  contours. Update artifacts are in-process transport now, so they can follow
  that policy instead of inheriting the separate system downloader process.
- #183 — reduce bootstrap DNS visibility without losing censorship resistance.
- #184 — make credential-free recovery/whitelist probes cover-consistent at
  the TLS/HTTP fingerprint layer.
- #185 — design xhttp-reality reserve recovery probing without small-cover
  false negatives or unauthenticated transport misuse.

## Non-goals and accepted evidence

Direct entry RTT probes, reserve recovery probes, vkturn whitelist probes,
availability baseline probes and provider baseline measurement are intentional
physical-network measurements.
They produce network evidence, but removing or tunneling them would destroy
the measurement or create a bootstrap loop. The correct controls are cadence,
credential-free payloads, no user destinations, jitter where behavioral rhythm
matters, and explicit documentation — all present at the time of this audit.
Full TLS/HTTP cover consistency is not yet present and is tracked as issue
#184 rather than being silently claimed here.
