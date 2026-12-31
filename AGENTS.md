# plexus-vpn-client

Compose Multiplatform Plexus VPN client monorepo. The normative module
architecture lives in `plexus-vpn-project/module-architecture.md`;
do not erode those boundaries inside this repository.

## Commands

- `./gradlew :androidApp:assembleDebug` — Android debug APK
- `./gradlew :shared:config:jvmTest :shared:control:jvmTest :shared:subscription:jvmTest` — shared JVM tests
- `./gradlew :androidApp:lintFullDebug :androidApp:lintPlayDebug` — Android lint
- `python scripts/check_module_boundaries.py` — frozen module boundary scan
- `python scripts/check_design_drift.py` — consumed design artifact integrity check
- `python scripts/check_zero_telemetry.py <dependency-report>` — zero-telemetry dependency scan

## Android subscription flow

- First-run sign-in lives in `androidApp/auth`: Google Credential Manager plus
  email/password against the first-party machine host family (`api.*`, then
  `ru.api.*`), then the server-side `/api/vpn/provision` bootstrap. The UI
  must require explicit Terms
  acceptance before either path because provisioning sends `{"aup":true}` as
  abuse-handling evidence. Session cookies are credential material: only
  `EncryptedAuthStore` may persist them, with the same Android Keystore AES-GCM
  discipline as subscription snapshots. A provisioning 401/403 must be confirmed
  against `/me` before wiping the credential copy; only a confirmed dead session
  signs the user out locally and returns them to sign-in, while network ambiguity
  stays retryable. A total tunnel failure triggers the
  rate-limited subscription refresh loop in `MainActivity` because throttle-lane
  changes invalidate cached endpoint ports. Ordinary automatic refreshes are
  checked while the app is open and on foreground resume: successful snapshots
  pace the next check to at least 24h (a longer server-supplied interval wins),
  while failed automatic attempts wait 6h before retrying. Additive
  subscription-schema rollouts may permit a bounded one-shot migration refresh
  inside the same 6h attempt throttle; they must never become a recurring
  exception to the 24h floor.
- Subscription URLs, endpoint UUIDs and cached transport parameters are credential
  material. Only `EncryptedSubscriptionStore` may persist subscription snapshots;
  it uses a non-exportable Android Keystore AES-GCM key with randomized encryption.
  Never write these values to plaintext files, logs or diagnostics.
- Subscription fetches must keep strict platform TLS validation and must not follow
  redirects. The legacy `Accept: text/plain, */*` header is deliberate: invalid
  tokens otherwise negotiate an empty 500 instead of the intended 404.
- Domain bypass atoms are resolved per network country client-side
  (`CountryBypassPresets.effectiveDomainBypass`): a server list verbatim-matching
  any shipped historical default is superseded by the bundled catalog of the
  detected country (an unknown or uncatalogued
  country bypasses nothing), while a hand-edited or deliberately
  cleared server list is manual control and applies verbatim. Editing the list
  server-side therefore opts out of the automatic per-country behavior.
- Connect uses the persisted selected `Endpoint` through `XrayConfigCompiler`;
  never reintroduce positional subscription indexing as route selection.
- Subscription add/replace/delete management lives on the Settings subscription
  page. The main connect page only exposes subscription refresh and a no-profile
  entry point into Settings. Deleting the local subscription stops an active
  tunnel; replacing it while connected reconnects so the active tunnel matches
  the stored profile.
- Every xray config passed to the engine must keep the defensive log normalization
  (`logLevel`, `access:none`, `dnsLog:false`).

## Bidirectional split tunneling

- Split tunneling has exclusion and inclusion modes. Exclusion keeps the
  historical direction (listed domain atoms route direct and everything else
  uses the first proxy outbound). Inclusion reverses it: listed domain atoms
  route proxy and an explicit terminal `tcp,udp` catch-all routes the rest
  direct. Inclusion is therefore fail-open for unsniffed/unmatched traffic by
  product design; never silently reuse exclusion rules for it.
- The local settings mirror is the routing authority. `#plexus-split-v3`
  subscription metadata is only an account-synchronization input stored in the
  encrypted snapshot; the tunnel does not branch on account metadata directly.
  A null exclusion domain list means legacy server/catalog behavior, while a
  present empty list is a deliberate clearing. Country presets and the
  automatic country catalog apply only in exclusion mode.
- Application inclusion is a union with domain inclusion. Android first uses
  `addAllowedApplication` for the included packages; xray also receives their
  owner UIDs as a proxy rule placed after the ownerless/night block rules and
  after the local-network/DNS system rules, but before domain rules. That owner
  rule is required because the terminal direct catch-all would otherwise turn
  app-only inclusion back into direct traffic.
  If none of the synced packages is installed, no owner rule exists and the
  inclusion setup degrades to direct instead of accidentally becoming a full
  VPN tunnel. Exclusion mode uses `addDisallowedApplication` as before.
- Local-network destinations are a system carve-out ahead of all user split
  rules: RFC1918, carrier-grade NAT, loopback/link-local, multicast and limited
  broadcast route `direct` inside xray for tcp/udp. A consumer VPN exit cannot
  reach the user's LAN, so proxying those destinations only breaks local
  connectivity without a privacy benefit. The rule also covers DNS sent
  directly to private resolvers and survives vkturn whitelist suppress-bypass
  mode; suppression applies to Internet bypasses, not local reachability.
- Plain UDP/TCP DNS to non-local resolvers is tunnel hygiene, not a user split
  atom: with filtering disabled an explicit port-53 `proxy` rule precedes user
  domain/application rules and the inclusion terminal direct catch-all; with
  filtering enabled the same traffic goes to `dns-filter`. Never let the
  inclusion catch-all turn plaintext application DNS into physical-network
  direct traffic.
- Account synchronization is opt-in and whole-state last-write-wins through
  `GET/PUT /api/vpn/split-tunnel`; there is no line-level merging. Enabling
  sync with divergent local and account copies must ask the user which copy
  wins. Afterwards a dirty local mirror uploads and an undirty mirror downloads
  when the account revision differs from the last synced one; if dirty devices
  race, the later PUT is the server-side last write. Never compare local
  wall-clock edit times with server `updatedAt` — mobile clocks are not a
  causal clock. Applying a remote state is not itself a local edit.
- Inclusion mode with both inclusion lists empty is invalid. The client blocks
  activation and the server rejects the write; do not represent it as an empty
  Android allowed-application list, which Android treats as a full tunnel.
- While the night traffic restriction is active, split app inclusion/exclusion
  capture is temporarily disabled exactly like exclusions were before: the
  disallowed apps must enter the tunnel before xray can blackhole them.

## DNS filtering

- DNS filtering is a device-local Android feature enabled by default in the
  full/direct distribution so it works without a settings visit; the detailed
  design and dynamic verification contract lives in `docs/dns-filtering.md`.
  It is not server policy, not account-synchronized split-tunnel state and not
  an antivirus product. An explicit off choice, the category switches and the
  allowlist stay in local settings only.
- DNS filtering is full-flavor/direct-distribution only. Google Play policy
  prohibits apps that block or interfere with another app displaying ads,
  so the play flavor must not expose the controls, enforce migrated local
  preferences or bundle the artifact. A threat-only Play variant is a
  separate future product/policy decision.
- The runtime uses xray's DNS outbound plus the bundled geosite artifact in
  `androidApp/src/full/assets/dns-filter/`; `scripts/build_dns_filter.py` owns
  deliberate artifact updates and attribution. The compressed asset keeps the
  nonstandard `.datgz` suffix because AAPT silently unpacks terminal `.gz`
  assets and strips the extension. The runtime artifact store must
  remain fail-open: a missing or corrupt artifact disables filtering for that
  connect attempt, never VPN connectivity.
- Routing order is security-sensitive: ownerless and night-saver blackhole UID
  rules stay first; then the local-network system carve-out goes `direct`.
  With filtering enabled, `dns-vpn` internal resolver traffic goes to `proxy`
  and port-53 TUN traffic goes to `dns-filter`; with filtering disabled the
  explicit port-53 rule goes to the filtering-independent `dns-forward`
  outbound. Both DNS outbounds chain through `proxy` and carry upstream DNS as
  TCP/53, so resolution does not depend on the independently fragile
  UDP-over-tunnel plane. `dns-forward` preserves the application-chosen
  resolver address; `dns-filter` keeps the documented 1.1.1.1 rewrite. Only
  then come the inclusion-mode proxied-UID rule, domain rules and terminal
  direct catch-all. The inclusion UID rule must not precede the LAN/DNS system
  rules because non-blocked DNS still exits through `proxy` and LAN
  reachability must survive inclusion.
- There are no per-domain logs or blocked-query counters. Any future artifact
  update channel must preserve the zero-telemetry boundary and use signed or
  otherwise strongly authenticated first-party metadata.

## Tunnel verification

- Monitor verification must cover both independent user-facing planes: the
  existing HTTPS/TCP probe and the cache-busting in-tunnel DNS canary. HTTPS
  success requires at least 32 KiB of response payload (consumed and discarded,
  never logged); status-only or zero-byte probes are blind to behavioral
  blackholes that pass the first few kilobytes and then freeze user traffic.
  Passive
  proxy-downlink evidence may suppress the ordinary HTTPS liveness probe (apart
  from the connected-session quality samples), but it never suppresses the DNS
  canary because long-lived traffic does not prove that new names still
  resolve. DNS failures use the same two-consecutive-failure reconnect
  hysteresis as other tunnel verification failures.
- Monitor probes (HTTPS verify, DNS canary and the quality reference) ride
  the same sacrificial hard-budget worker as connect verification, because
  platform DNS resolution inside them can outlive every socket timeout;
  abandonment logs `monitor.probe.abandoned` and degrades to an ordinary
  failed or no-reference result through the existing failure paths.
- The canary is a raw UDP DNS wire query to the interface DNS server with a
  random `<8-hex>.probe.plexus.ing` qname. It must never be protected outside
  the tunnel; doing so would measure the physical network instead of the user
  DNS path. NXDOMAIN is success because it proves the wire path. Query names
  and resolver addresses never enter diagnostics - only outcome class, latency
  and consecutive failure count. App-inclusion mode can leave the VPN app itself
  outside the tun (issue #182); in that contour the canary is skipped rather
  than measuring the wrong path.

## Leak hygiene and kill-switch boundaries

- The dated control-plane/DNS/kill-switch inventory lives in
  `docs/control-plane-leak-audit.md`. Treat deliberate physical-network probes
  as part of the threat model: credential-free, bounded, non-user-destination
  traffic only. Do not add automatic crash analytics or push telemetry under
  the control-plane umbrella.
- With the soft kill switch enabled, ordinary failover, total connect failure
  and the no-endpoints boundary preserve an existing blackhole interface;
  closing it would turn a reconnect/failure window into direct application
  traffic. Fail-open behavior without the setting is unchanged, and explicit
  user stop/revoke still closes the interface because that is user intent.
- Interface reuse requires the full shape key: mtu/address, the IPv6 mirror
  bit and the split-tunnel/night-capture fingerprint. Never reuse a stale
  `::/0` interface after the underlying network lost global IPv6 merely
  because mtu/address match, and never close the old interface before its
  replacement is established - `establish()` over a live interface
  deactivates the superseded one atomically, so close-first ordering only
  opens a direct-routing window (one close-and-retry fallback exists for
  platforms that refuse the atomic replace).
- A service-owned debounced connectivity callback repairs address-family
  shape drift proactively, but never on one instantaneous sample: the raw
  comparison feeds `net/NetworkShapeRebuildPolicy.kt`, which requires the
  dangerous over-advertised-IPv6 direction (interface keeps `::/0` while the
  network lost global IPv6) to persist across repeated evaluations and
  applies post-rebuild holddown before a flip-back may trigger another
  restart. The opposite missing-IPv6 direction (IPv4-only interface on a
  v6-capable network) is classified and logged once per transition as
  `network.shape.ignored` but never rebuilds: Android answers IPv6 lookups on
  an IPv4-only VPN interface with `unreachable default`, so apps fall back to
  IPv4 instantly, and the next natural reconnect mirrors the regained
  capability. A persisted over-advertised mismatch restarts the tunnel
  through the normal debounced restart machinery (`network.shape.mismatch`
  in diagnostics), with the currently connected endpoint pinned as the
  first candidate because the
  expensive part of a pure shape rebuild is reselection, not interface
  replacement. Network selection is the validated-first ethernet > wifi >
  cellular heuristic in `net/UnderlyingNetworkSelection.kt` - if a dogfood
  ever shows the system routing differently than the heuristic assumes, that
  file is the place to fix it.

## Transport failover

- Route failover is same-exit only: the selected endpoint pins the user-facing
  exit, while primary REALITY/TLS transports and the xhttp reserve of that same
  exit remain one candidate universe. A reserve must never silently change the
  egress geography.
- User-visible endpoint rows are logical exits, not transport mechanics. Direct
  paths, country relays and the xhttp reserve of the same exit collapse into one
  row; users never choose the underlying relay or transport manually. Manual selection pins
  the exit only, while transport choice inside it is automatic.
- The endpoint picker also exposes the local pseudo-selection sentinel
  `automatic:fastest-eu` (`EndpointSelectionIds.AutomaticFastestEu`). It is
  persisted as the snapshot selection but is never a server route id: connect
  resolves it to the fastest measured non-Russian logical exit, currently a
  transitional inventory heuristic until subscriptions publish explicit exit
  geography. Repository selection validation and refresh preservation must
  treat that sentinel as valid even though no endpoint carries the id.
- The subscription carries two direct REALITY decoys of the same edge path
  (`reality` and `reality-ru`, differing only in SNI). They are one logical
  direct slot per physical edge host:port: the selection policy keeps only the
  country-preferred decoy in the candidate window (ru decoy for
  Russian/unknown-country networks, primary decoy on known foreign networks),
  and the orchestrator gives the alternate decoy exactly one try when the first
  decoy's path came up but verification failed. A connect-level failure of the
  shared host:port skips the sibling — never burn failover time on the same
  dead address. Multiple physical exits may share one logical-exit title; each
  edge keeps its own direct slot, and the candidate window widens per additional
  edge so the relay and reserve seats are not squeezed out.
- Standard `vless` xhttp+reality links are first-class primary transports:
  the parser preserves pbk/sid/spiderX/fp/path/host metadata, the compiler
  emits `realitySettings` rather than `tlsSettings`, and xhttp never receives
  `xtls-rprx-vision` or `mux.cool`. Direct xhttp-reality configs emit only
  `path` unless the link explicitly carries `host`; xray's own
  serverName/address host fallback is intentional. Cloudflare xhttp+tls
  remains the reserve transport, while xhttp+reality direct/relay routes are
  primary candidates in their route class. tcp-reality and xhttp-reality on
  one outer host:port still share one physical candidate slot; the best local
  evidence wins the slot, verification failure may fall forward to the other
  transport after same-transport decoys, but throughput demotion is keyed by
  host:port+transport+security so one shape never inherits the other's
  passive demotion.
- `reality-v6` is deliberately NOT one of those same-host decoys: it is the
  primary REALITY decoy reached through a separate AAAA-only hostname, so it is
  an independent direct physical path with its own host:port collapse/health
  key. Android passes the same global-IPv6 capability test used for tun setup
  into connect planning. On a v4-only network the route is filtered before
  preflight, so it cannot consume attempts or accumulate noise; on a v6-capable
  Russian/unknown-country network it leads the direct candidates, while on a
  known foreign network the healthy v4 primary still leads. User-visible rows
  remain logical exits, so the extra address family never becomes a separate
  row or a separate UI ping target.
- Relay SNI decoy variants collapse the same way by outer relay host:port: they
  are censorship variants of one physical path, not independent failover paths.
  The candidate window reserves seats for up to two physical relay groups before
  the xhttp reserve, so a sibling relay is tried before the reserve instead of
  being crowded out by decoy inventory. After a verification/TLS-shaped failure
  the orchestrator may retry one alternate decoy of the relay box, but only
  after independent sibling relays and only while that insertion cannot push
  the reserve outside the total attempt budget; connect-level failure still
  never retries the same dead host:port through another decoy.
- The Cloudflare-fronted xhttp reserve is geo-filtered before scoring: Russian
  censorship blocks the Cloudflare edge itself at connect level (availability
  telemetry shows ConnectTimeout even from home ISPs, zero successes fleet-wide),
  so on Russian - and unknown-country, since an unreported country is most
  likely a Russian network hiding it - networks the family leaves the candidate
  universe entirely and vkturn is the only reserve tier there. On known foreign
  networks the same path verifies healthy and stays the last reserve. The
  reciprocal rule applies to vkturn: known foreign networks drop AmneziaWG/VKTurn
  candidates before scoring, while Russian and unknown-country networks keep
  them, so the two reserve paths are split by geography rather than treated as
  interchangeable. The CF filter keys on exactly the CF family (the
  `XhttpFallback` route class or any xhttp shape without reality camouflage):
  xhttp-reality direct/relay routes are never geo-filtered.
- Connect retries are breadth-first across physical candidates: every candidate
  gets its first attempt before a retryable connect-level failure earns that
  endpoint's later second attempt. This keeps sibling-relay failover operational
  instead of burning the whole failover window on repeated timeouts of one outer
  address.
- Tunnel stage implementations receive per-stage timeouts and must honor them;
  the orchestrator additionally backstops every stage one grace interval beyond
  its own deadline and applies a hard total sweep budget. These coroutine
  budgets cannot physically interrupt a blocking native call, so the service
  also runs a connect-progress watchdog: when a connect produces no progress
  or terminal outcome beyond the expected budget, it is classified as a
  connect timeout, published as an error instead of looking `already-active`
  to reliability restore, and its generation is cancelled. That emergency path
  deliberately avoids taking `tunnelLock` or blocking in engine/native stop on
  the main thread; the cancelled operation still owns teardown if the blocking
  call ever returns, and the next serialized engine start performs the normal
  stop-before-start. Read-only traffic verification additionally runs on a
  sacrificial hard-budget worker because platform DNS resolution inside
  HttpURLConnection can outlive all socket timeouts; abandoning that probe is
  safe, unlike abandoning engine start/stop. Implementations still own timely
  cancellation of their own blocking work.
- The subscription exchange reads are bounded: the response body is capped
  (2 MiB, far above real documents) and fails a wall-clock deadline, because
  per-read socket timeouts alone cannot bound a slow-drip response and an
  unbounded buffer is heap-exhaustion surface.
- Subscription links may carry optional `plexus-prio=<int>` ordering metadata.
  Higher values win only after the local health/static score and before the
  per-installation hash tiebreak; absent or malformed values are ignored, so a
  marker-free subscription keeps the legacy ordering exactly. Route ids and
  priorities are cached only inside the encrypted subscription snapshot.
  Fail-forward stickiness is deliberate: once a client lands on a healthy
  backup relay, recovery of the old relay at the same priority does not flap
  it back. A strictly higher server priority is stronger than both the
  current-endpoint bonus and reconnect hysteresis, so server demotion still
  pulls the next reconnect away.
- Relay endpoints collapse to physical relay groups by entry host:port (the
  SNI decoy variants of one box share that outer address), and each
  installation rendezvous-prefers one group inside the best `plexus-prio`
  tier before the per-link hash tiebreak. This spreads the fleet across
  physical relays proportional to relay count rather than published variant
  count, keeps the assignment stable per installation, and remaps only the
  affected share when relays join or leave the inventory. A demoted relay
  group is never preferred because server priority is compared before the
  group stage. Group weights are deliberately equal: overload steering is the
  server's demotion priority, and capacity weighting would need a dedicated
  subscription marker. Relay subscription inventory is stable availability-independent
  data � transient entry outages are handled by this client failover matrix,
  not by waiting for routes to disappear from a refreshed subscription.
- Relay locality inside one country uses the ping pool: foreground coverage
  probing measures one TCP-connect RTT per physical relay group (never only
  the currently preferred one, which would lock the pool onto the first hash
  winner) at most once per hour per network, and the rendezvous input is
  restricted to groups within `best + max(20ms, 30%)` of the nearest measured
  group. Evidence is scoped per network exactly like health, uses the median
  of the newest samples as flap protection instead of a consecutive-count
  state machine, and expires after 24h. Groups without evidence stay eligible
  (fail-open), and with no evidence at all the ordering is byte-identical to
  the pre-pool behavior. The pool gates locality only: RTT never measures
  relay quality (a congested upstream keeps a low handshake RTT), so connect
  and throughput evidence still dominate in the score stages before the group
  preference is compared. This is relay-entry selection inside one pinned
  exit, not latency-based exit switching.
- Client throughput feedback is passive evidence only: fixed 60-second
  TrafficStats windows count only when at least 6 MiB moved through the active
  tunnel, and explicit speedtest results are recorded once for the technical
  endpoint that stayed active for the whole measurement. There is no active
  probing just for throughput. Samples are scoped exactly like connectivity
  health (hashed Wi-Fi/operator identity plus country), compare only same-exit
  siblings on that network, and never contain server names, UUIDs or network
  names. A sample is poor only when it is materially below a demonstrated
  sibling reference; the per-network provider baseline is the fallback
  reference when no sibling was ever measured, because otherwise a hash-pinned
  congested relay could never accumulate poor verdicts. Uniformly slow
  networks still do not demote everything because their baseline is equally
  slow. Three
  consecutive poor samples demote a path, three consecutive good samples
  restore it, and demotions always expire after three days so an unused path
  re-enters rotation for re-evaluation. Direct decoy variants sharing one
  edge host:port share throughput demotion because they are the same outer
  path even though they remain separate connect-level candidates. The local
  demotion is a score penalty applied before `plexus-prio` and the stable
  fleet hash, but it does not erase hard connectivity failure evidence.
- Connected-session quality failover is separate from binary liveness. Passive
  user traffic still proves liveness and suppresses the ordinary probe, but it
  no longer proves quality: while passive evidence exists a real HTTPS/TCP
  tunnel latency probe runs no more often than every 5 minutes (15 minutes in
  night saver), with one accelerated confirmation after suspect evidence or a
  contradictory hard failure. Probe latencies use the monotonic uptime clock
  (`System.nanoTime` maps to it on Android), excluding deep sleep, so doze
  cannot manufacture degradation. A sample is degradation-suspect only above
  max(2.5s, 4x the best latency the same endpoint+network demonstrated at
  connect/healthy verification); below max(1.2s, 2x baseline) it is healthy
  and the middle band is inconclusive hysteresis. Suspect samples trigger a bounded
  credential-free direct global-reference probe outside the tunnel, cached
  for two minutes per network so accelerated confirmations cannot become a
  probe burst; a missing reference leaves the sample inconclusive without
  blaming the route, while a measured direct reference within max(1s, 2x
  direct) of the tunnel is positive network-limited evidence and resets the
  episode. Two degraded samples inside a 10-minute evidence window, or a
  newly formed passive throughput demotion (already hysteresis-filtered),
  cause one immediate same-exit reconnect with current stickiness disabled.
  Probe-triggered degradation is journaled as `TunnelQuality` and applies a
  72-point selection penalty for 6h, shared across decoys of the same
  host:port+transport+security path; ordinary fast connects/probes do not
  clear it early because that is exactly the blind evidence shape.
  `TunnelQuality` is excluded from the generic ageless verification-failure
  score so the penalty really expires. This is transport failover inside the
  pinned exit, never latency-based exit switching. For a continuously passive
  tunnel, reference-attributable degradation has a worst-case detection budget
  of roughly six minutes in normal mode (5-minute quality cadence plus one
  steady monitor tick) and twenty minutes in night saver; idle tunnels already
  probe faster for liveness.
  The availability wire shape does not change: a direct-attributed quality
  episode uses the existing passive-failure/degradedSeconds path from its
  first confirmed sample until healthy/network-limited evidence or episode
  expiry closes it.
- Connect verification is a one-shot proof: a tunnel that verifies and
  then dies within the early-death window (three minutes from connect
  success or the latest physical network change, whichever is newer) is
  journaled as `ConnectFailureClass.EarlyTunnelDeath` � a ConnectAttempt
  failure that weighs connect-level in the failure rate, so a
  "connects then dies" path cannot keep a verified-looking score. When
  at least two DISTINCT physical primary paths (host:port+transport+
  security, so decoy siblings count once) on the same network carry a
  fresh early-death mark (fifteen-minute evidence window), the selection
  policy applies a class-level `early-death-escalation` penalty to every
  primary transport and the reserve leads the next sweep � the
  behavioral-shaping signature where every sibling passes the same
  one-shot verification and dies the same way. One early death never
  escalates, and engine crashes never mark the path.
- A fresh network tries the direct exit path first. Relay and reserve transports
  take over from connect-level health evidence; Wi-Fi health is scoped by hashed
  SSID plus the registered network country when Android exposes one; cellular
  health uses hashed operator plus that country. Crossing into another country
  starts with a fresh direct attempt instead of inheriting the previous
  country's failure memory. Relay links may carry the explicit entry-country
  marker `plexus-geo=<iso alpha-2>`: a relay in the network's own country is
  the first indirect candidate, a relay anywhere else yields to the Cloudflare
  reserve. Unknown-country networks keep the Russian-fronting assumption (an
  unreported country is most likely a Russian network hiding it), and
  pre-marker subscriptions fall back to the same legacy behavior — relay
  country must stay server-published metadata, never new name heuristics.
- Cost-aware selection is dormant stage-1 scaffolding. `NetworkKeyFacts`
  parses the existing network key into transport+country without changing the
  legacy country semantics; `TrafficCostProfile.ConnectivityFirst` remains
  the connect-path default and must stay byte-for-byte unchanged.
  `ForeignTrafficSaving` is pure/inert policy coverage only: prefer usable
  RU-entry relays, filter foreign-visible direct/reserve entries while they
  are usable, prefer selfsteal then vk decoys, and carry
  `OnlyForeignEntriesHealthy` as a warning state when saving cannot offer a
  domestic entry. No user-facing setting exists. The byte-accounting
  inventory and split-tunnel audit live in
  `docs/traffic-cost-groundwork.md`.
- Soft relay rebalancing is connect-time and jittered, never mid-tunnel. The
  service monitor watches only the encrypted endpoint inventory/priority list;
  when a foreground subscription refresh changes it, `RelayRebalancePolicy`
  qualifies exactly three server-visible signals � the current relay is below
  the best published relay priority, inventory gained a physical relay, or a
  demoted relay regained priority. Even then only installations whose fresh
  rendezvous assignment moved to another physical relay reconnect. The delay
  is a deterministic per-installation 60�300 second jitter, the snapshot is
  re-checked before the reconnect, and that one reconnect ranks with current
  stickiness disabled. Equal-priority relay recovery alone is not a reason,
  so healthy fail-forward clients do not flap back.
- While a reserve is connected, `PlexusVpnService` probes primary transports
  outside the tunnel with credential-free TLS decoy fetches. Recovery requires a
  minimum reserve dwell, repeated probe successes and a pinned single-shot
  primary connect; a failed return is suppressed before probing again. Do not
  turn this into latency-based exit switching.
- The credential-free probe never receives endpoint UUIDs or subscription
  material. It covers tcp-reality/tcp-tls only; xhttp-reality recovery probing
  needs a cover-shape-aware design (issue #185), because outer TLS bytes alone
  neither exercise xhttp framing nor guarantee a large enough cover response.
  Every probe result remains only a transport-reachability hint and the actual
  recovery decision is still validated by the normal tunnel-start and
  traffic-verification path.
- The vkturn fallback (carrier -> terminator -> AmneziaWG) is a reserve
  transport candidate family: synthetic `AmneziaWg` endpoints per exit join the
  candidate universe last — one per datagram carrier, `<exit>:vkturn@directudp`
  sorting deterministically ahead of `<exit>:vkturn@turn` because the direct
  path is the cheaper connect (no harvest, no relay telemetry, lower latency)
  and fails fast where filtered. `isReserveTransport` covers them, so reserve
  dwell, primary recovery probing and health evidence apply unchanged, and
  scoped per-network evidence demotes each carrier independently. Carrier
  switching lives in this failover matrix — there is deliberately no
  in-engine cross-carrier machinery. The candidates exist only while the
  subscription carries `#plexus-vkturn` metadata, the combined gocore runtime
  is bundled and the active network is Russian or unknown-country; known foreign
  networks neither synthesize them nor keep an already active vkturn tunnel —
  the monitor force-reconnects out of that roaming shadow path (all access is
  reflection-gated — an official libXray-only build never offers it). Because
  xray keeps the detached TUN fd in vkturn mode exactly as on every other
  transport, the night traffic limiter enforces uniformly through the same
  blocked-uid mechanism — no candidate exclusion is needed or implemented.
  A vkturn start is uniform
  with every other transport: the shim plus amneziawg netstack-socks daemon
  comes up first (the daemon points at the shim's loopback port), then xray
  starts with a compiled config whose default outbound is an auth-less socks5
  hop into the daemon loopback. xray therefore keeps the detached TUN fd,
  owner routing, sniffing and the traffic-consumption metrics unchanged, and
  domain bypass rules apply inside xray exactly as on vless — except that
  whitelist-mode evidence can suppress the bypass list entirely so traffic
  that would be blackholed direct rides the tunnel instead. The per-install device peer is
  minted eagerly after every successful subscription refresh against the
  token-keyed `/vkturn-peer` endpoint and lives in the encrypted store; at
  connect time the only network dependency is a fresh harvested VK TURN
  credential plus a lazy mint fallback. vkturn control-plane traffic (mint,
  harvest) is bound to the underlying physical network, never to the tunnel.
  The credential harvester itself is NOT in this repo: the implementation
  (VK Teams/OK Calls API chain, WebView fallback, third-party client keys)
  lives in the private `plexus-vpn-vkturn` repo and is compiled in only via
  `-Pplexus.vkturnAar=<path-to-aar>` on dogfood builds. The app keeps only
  the benign seam (`vkturnharvest/VkTurn*` API types, credential store/cache)
  and resolves `vkturnharvest.impl.VkTurnHarvesterProviderImpl` by reflection
  exactly like `GocoreRuntime`; builds without the artifact keep a working
  `@directudp` carrier and fail `@turn` connects cleanly.
- Android per-app exclusion is not a complete TUN boundary by itself: excluded
  apps and other Android users can explicitly bind sockets to the visible TUN
  interface. The xray Android config therefore registers connection-owner
  resolution, keeps sniffing `routeOnly` so the original packet tuple remains
  available, and fail-closed blackholes ownerless `INVALID_UID` flows before all
  bypass/proxy rules. Do not reorder or weaken that rule without a replacement
  forced-bind mitigation.


## Night battery saver

- Night saver is a local client policy: a configurable local-time window
  (default 00:00-06:00, wrap-around supported, collapsed start=end inactive)
  plus a non-interactive device state (screen off or keyguard locked). While it
  is active the full-flavor service-loop update checks pause, steady tunnel
  probes stretch from 15/60s to 120/300s, reserve recovery probes stretch
  from 60s to 600s, and passive throughput evidence collection resets instead
  of smearing short bursts across the sparse monitor interval.
- Optional night traffic restriction is enforced inside xray owner routing,
  never through Android per-app exclusion: exclusion would bypass the tunnel
  rather than stop traffic. The ownerless `INVALID_UID` blackhole stays first;
  the night UID block rule follows it and precedes bypass/proxy rules. Split
  tunnel exclusions are temporarily not applied while the restriction is
  active, because otherwise excluded apps could evade it. Owner-based
  routing requires `ConnectivityManager.getConnectionOwnerUid`, and minSdk 29
  (Android 10) is the deliberate floor: older Android cannot attribute
  connections to apps at all.
- The editable allowlist defaults to messengers; the user identity remains in
  control after the first toggle because the effective list is materialized.
  Push infrastructure packages and the VPN app itself stay allowed, while UIDs
  below `FIRST_APPLICATION_UID` are never blocked. Shared UIDs fail open when
  any package in the shared UID is allowed. The blocked inventory deliberately
  matches launcher-entry apps that can be shown in settings; do not add
  `QUERY_ALL_PACKAGES` for this feature without a deliberate Play-policy
  decision.
- Android activity probes must stay foreground-bound: endpoint RTT rows,
  relay-coverage probes, ordinary subscription-refresh ticks, update-download
  polling and provider baseline measurements stop in `onStop`. The tunnel-failure subscription
  refresh is the deliberate exception because total-failure recovery currently
  lives in `MainActivity` and the service stops itself after a non-lockdown
  failure; do not "fix" that lifecycle without moving recovery ownership into
  the service.

## Background-operation reliability UI

- The main connect screen is a fixed, non-scrolling layout: the connect
  control must never move when auxiliary UI appears. Transient surfaces
  therefore live in reserved fixed-height slots — the compact update banner
  bottom-anchored in the hero gap above the connect button, and the
  background-operation status row under the endpoints card.
- The update banner is the single-line compact form of the update card
  (title plus one action, inline progress while downloading); the full
  detail body remains available through the manual-check dialog.
- The background-operation row mirrors the battery-optimization exemption
  state (`PowerManager.isIgnoringBatteryOptimizations`, refreshed in
  `onResume`) and opens the Reliability settings page. That page explains
  why exemption keeps the tunnel alive overnight and why Android 12+ background
  restoration depends on it (battery exemption is the stock-Android exception
  that permits relaunching the VPN foreground service from a job), offers the system
  exemption dialog through `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
  with a fallback to the battery-optimization settings list, and deep-links
  `Settings.ACTION_VPN_SETTINGS` for the manual always-on VPN toggle (there
  is no API to query or enable always-on programmatically).
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is declared in the full flavor
  only; the play flavor relies on the settings-list fallback, like the
  self-update permission split.
- Desired-state restore is service/background-owned, not activity-owned: the
  explicit connect path synchronously persists `vpn_desired_connected`, while
  explicit stop/revoke/profile deletion clears it. Only a desired-state session
  that previously reached a verified tunnel is eligible for automatic restore;
  a first attempt that never connected must not retry silently behind an error
  screen. Speed-test measurement tunnels are ephemeral and must never set that
  user intent. `PlexusVpnService` is sticky for stock-Android process restart,
  `TunnelStartRestorer` rebuilds the memory-only start handoff from the encrypted
  subscription, and every application process birth posts a deferred
  `process-start` restore evaluation � deferred so a birth caused by the sticky
  service start observes that service instead of duplicating it. JobScheduler
  plus `BOOT_COMPLETED` remain the cross-OEM fallback.
  A chained `setExactAndAllowWhileIdle` deadman alarm
  (`VpnDeadmanAlarmReceiver`, ~15 min, armed only while durable intent needs a
  tunnel) is the deep-idle path: it survives process death and fires where
  JobScheduler starves on aggressive OEM builds; it self-disables wherever
  `canScheduleExactAlarms()` is false, which the battery-optimization exemption
  already satisfies on Android 14+ - see the 2026-12-24 addendum in
  `docs/vpn-restoration-scheduler-review.md`.
  Restore jobs perform no keepalive polling themselves; they only evaluate local
  durable intent and start the foreground service, with exponential backoff after
  restore-connect failures. Process-death forensics use `ApplicationExitInfo` on
  API 30+ and store only platform process metadata � never endpoint ids, hosts,
  subscription material, network names or credentials.

- Fully-offline devices never run connect sweeps: `AndroidNetworkIdentityProvider.isOffline()`
  (same predicate as the `offline` network key/facts; present-but-unvalidated networks still
  count as online) gates `PlexusVpnService.startTunnel` (fast NetworkUnreachable failure),
  parks monitor ticks and monitor-driven reconnects on connectivity-callback wakeups, and
  makes restore evaluation answer `SkipOffline` while re-arming the network-gated restore job.
  `ConnectFailureClass.NetworkUnreachable` is local-path noise: it is neither endpoint health
  evidence nor an availability-report outcome (`isEndpointHealthRelevant` filters both).

## Session statistics

- Main-screen session uptime and byte totals are local-only, memory-only
  session state. A successful tunnel start anchors a new baseline; automatic
  reconnects start a new session just like manual connects. Byte totals count
  only traffic xray sent to the `proxy` outbound — the VPN exit — and are read
  from the loopback metrics endpoint while the main activity is foreground.
  Domain bypass traffic that entered the tunnel but exited directly and
  per-app exclusions that never entered it are deliberately absent from these
  session counters. The full traffic statistics screen remains the place that
  shows the VPN/bypass split. These values are never persisted, logged or
  uploaded.
- The foreground VPN notification exposes the same memory-only session state:
  exit country/flag, short connection status, uptime, current proxy-outbound
  download/upload rates and downloaded bytes. It reads only the loopback xray
  metrics endpoint, refreshes cosmetic counters about every five seconds while
  the screen is interactive and about every five minutes while it is off �
  state transitions still repaint immediately � and resets whenever a reconnect
  anchors a new session. Notification text must stay localized through the
  app's en/ru/de resources; unknown future countries may fall back to the
  endpoint title and emoji flag rather than leaking raw route mechanics.

## Traffic-consumption accounting

- The traffic statistics feature answers "how much went through the VPN versus
  around it" and is deliberately separate from the memory-only session
  statistics above. Measurement is local-only: xray is compiled with
  `stats`+`policy`+`metrics` (loopback-only HTTP listener on an ephemeral
  port, random per boot), and the service monitor loop folds the per-outbound
  counter deltas (`proxy` = through the VPN exit, `direct` = domain bypass
  that entered the tunnel but exited directly) into coarse time buckets.
  Per-app split-tunnel exclusions never enter the tunnel, so their share is
  measured through Android per-UID `TrafficStats` deltas of the excluded
  packages. All three classes are plaintext byte volumes only — no
  destinations, no payload metadata, no per-app breakdown beyond the
  aggregate excluded class.
- Persistence is local SQLite (`traffic-stats.db`) in app-private storage:
  quarter-hour buckets for the recent month, compacted to day buckets for the
  recent quarter, then month buckets beyond that. The data never leaves the
  device, is never written to logs, diagnostics or feedback attachments, and
  is never uploaded; the statistics page offers a one-tap erase. The
  server-side quota accounting stays the only consumption signal the service
  ever sees. Do not weaken these invariants without an explicit user-facing
  consent redesign.

## Speed measurement

- Speedtest payloads stay on the first-party machine API host family
  (`api.plexus.ing`, then `ru.api.plexus.ing`) and never depend on a third-party
  speedtest network. Early host/transport failures may retry on the mirror host;
  late partial measurements follow the existing truncation rule instead of
  silently mixing bytes across connections.
- Throughput measurements use a small fixed number of parallel disjoint byte
  ranges while keeping the selected total byte count unchanged. A single TCP
  flow measures per-flow VPN/TCP behavior, not the aggregate capacity users
  recognize from real applications or Speedtest-style measurements.
- Endpoint measurements take their TCP ramp-up warm-up inside the
  user-selected byte total, never on top of it: the size the user picks is the
  quota cost. The baseline probe is the inverse case (unpicked background
  traffic) and may spend its warm-up beyond the measured portion. The baseline
  row is labelled "Direct" because it is a same-target comparison, not a
  Speedtest-style estimate of ISP capacity.
- The provider baseline is a direct comparison measurement to that same
  first-party payload host, not a Speedtest.net-style estimate of total internet
  capacity. It is measured only while the tunnel is down, excludes the warm-up
  portion from the throughput calculation and is cached per physical network.
- Measurement lifecycle is part of correctness: switching endpoints, stopping
  the tunnel or starting another measurement must cancel the previous job and
  close the active HTTP stream; updating UI state alone does not interrupt a
  blocking read. Measurements also need stall/overall bounds rather than
  indefinite progress.
- Displayed endpoint latency is the logical exit's homogeneous full-path
  connect estimate, not whichever technical entry currently represents the row.
  Direct entries use the direct TCP-connect RTT to the endpoint entry
  (`EndpointPingProber`): a blocking connect costs exactly one kernel handshake,
  and the minimum across three samples discards first-hit DNS cost and transient
  queueing. Relay-carried exits add the server-measured relay-to-exit CONNECT leg
  (`plexus-lane-connect-ms`) to that entry RTT, so the row stays stable across
  connect/disconnect representative flips instead of collapsing to the Moscow
  first leg. Probe sockets are protected outside the tunnel through the service's
  `socketProtector` hook so an active VPN cannot bend the measurement back into
  its own tunnel loop. Refreshes pause while the tunnel reconnects or a
  speedtest is running, because those samples would measure load queueing
  rather than the idle latency users compare rows by. Never substitute health
  probe durations here: `plexus-lane-ms` is a full HTTPS probe duration with
  TLS handshakes and body transfer, not an RTT. The cold-start relay prior is
  automatic-selection guardrail input only; rows without measured CONNECT
  telemetry render unknown rather than presenting that prior as evidence.
  Automatic exit comparison uses the same homogeneous direct/relay leg family
  for every row and deliberately does not mix in through-tunnel verification
  latency, because only the incumbent owns fresh evidence of that kind.
  Non-interactive resolutions keep the incumbent exit unless a challenger
  clears the hysteresis margin, so noise cannot flap successive connect-time
  resolutions. A deliberate tap on the automatic row is different in kind:
  it is an explicit command, so it resolves the strict fastest (zero margin)
  and that strictness rides into the restart's connect-time re-resolution,
  which would otherwise re-apply the margin against the still-active tunnel
  and silently undo the switch. Exact ties still keep the incumbent even for
  manual taps — switching for zero measured gain only costs a reconnect.

## Direct-update channel

- Only the `full` flavor may self-update. It polls `/downloads/latest.json` on
  the DNS-only machine hosts (`api.plexus.ing`, then `ru.api.plexus.ing`),
  validates the strict manifest schema and downloads the exact ABI artifact in
  the full-only foreground update-download service. Artifact transport is
  bounded parallel HTTP/1.1 byte ranges (four chunks for normal APK sizes):
  HTTP/1.1 is deliberate so parallel requests cannot collapse onto one
  HTTP/2 TCP congestion window. The user-initiated transfer holds a bounded
  partial wake lock while active: a foreground service protects process lifetime
  but does not by itself keep the CPU running with the screen off. Chunks are
  resumable, are assembled atomically, and the installed candidate is accepted
  only after exact byte size plus SHA-256 verification and staging into
  app-private storage. While the tunnel
  is verified `Connected`/`Degraded`, artifact download prefers the direct edge
  host `api.plexus.ing` even when the manifest winner was `ru.api.plexus.ing`;
  the other first-party mirror remains the retry fallback. Outside a verified
  tunnel the manifest winner is tried first. A running download with no byte
  progress for two minutes (five minutes before the transfer has started) is
  cancelled, its partial artifact discarded and the user returned to the
  retryable failure state instead of an indefinite progress spinner.
  Pre-parallel-update platform `DownloadManager` rows are migration input only:
  a completed legacy artifact may still be verified, while unrecoverable rows
  are cancelled/discarded; new artifact downloads must not be delegated to that
  separate system process.
- The `play` flavor must never gain the update check, `REQUEST_INSTALL_PACKAGES`
  or the update provider; store distribution owns updates there.
- Update discoveries are shared state, not tied to the path that fetched the
  manifest: a successful in-app or service-loop check persists the newest
  compatible version, and the service loop may post the one-per-version system
  notification for that persisted discovery without another network fetch. The
  shared rate limiter paces manifest fetches only; it must not gate posting an
  already discovered update.

## Diagnostics

- The diagnostic log is a local-only ring buffer in private app storage. Basic
  operational events may always be written; verbose detail is opt-in from the
  Settings diagnostics page. Export is user-initiated through the system share
  sheet, or as an explicitly checked attachment to a user-written feedback
  submission — the zero-telemetry invariant means the log must never leave the
  device automatically.
- Diagnostic entries carry event types, error classes, timings, sizes,
  versions and non-credential route taxonomy (route id, route class, protocol)
  only. They must never contain subscription URLs, endpoint ids or UUIDs,
  endpoint hosts, tokens, account identifiers, SSIDs, network names, user
  traffic or content.
  Throwable messages are not logged; use exception classes so unexpected
  credential-bearing messages cannot leak into exports.

## Releases

- Version bumps and published releases are cut only for substantial
  increments: small fixes and additive tweaks batch in `main` and ride the
  next meaningful release (user-mandated 2026-12-09 after two same-evening
  releases). The exception is verification demand: when a change needs
  real-device confirmation, the user tests through the official update
  channel rather than sideloads, so a release cut for testability is
  legitimate — but deliberate, never automatic per merge.


## Opt-in availability reporting

- `androidApp/telemetry/` is the only first-party data that ever leaves the device
  automatically, and only when the user explicitly enables "Availability statistics"
  (default off). `AvailabilityReporter` records coarse cohort outcomes at the
  connect/passive-verification seams of `PlexusVpnService` - operator PLMN (reduced
  to a group server-side), country, network type, route class/protocol, outcome and
  failure class, minute-precision timestamps, client-side aggregated
  verified/degraded/outage seconds inside 15-minute buckets, and the coarse
  direct-internet baseline state (global/ru-only/none/unknown). Operator/country
  telephony reads are pinned to `SubscriptionManager.getDefaultDataSubscriptionId()`;
  when Android cannot name a usable data subscription they degrade to unknown rather
  than borrowing the voice SIM's registration on dual-SIM devices. Never: account,
  device, endpoint addresses or ids, route ids, network names, baseline probe
  targets, traffic content.
- `AvailabilityQueue` is the durable honest-delivery store: measurements taken while
  the API is unreachable upload later with their original measurement minute,
  `uploadAttempts` counts every try (1 = first-try delivery) and `blockedWhileOnline`
  stickies the "internet existed but our host did not answer" evidence. The queue is
  bounded in count (400, FIFO) and age (30 days). Revoking consent wipes it.
- User-cancelled attempts and local interface noise never record (same
  `isEndpointHealthRelevant` filter as the health journal); offline devices record
  nothing; ephemeral measurement tunnels are excluded.
- Heartbeat evidence merges into wall-clock 15-minute buckets per cohort, so passive
  verification volume stays small before it ever reaches the server. Usage time is
  accrued client-side into those buckets; exact connect/disconnect transition times
  stay in memory and never leave the device. Negative degraded/outage chunks stay
  memory-only until their direct-internet baseline is classified: `global`/`ru-only`
  publishes the buffered bucket seconds, while `none`/`unknown` discards them.
  Recovery or a successful connect does not by itself prove what the baseline was
  during the preceding negative interval.
- Direct Internet baseline probes run only to classify failures, use credential-free
  HTTPS outside the tunnel against compile-time mass-market references, and are
  asynchronous so they can never delay failover. Only their coarse outcome leaves
  the device; target hostnames do not. A connect failure enters the queue as
  `unknown` until classification completes; passive failures likewise backfill
  no-internet/unknown subset counters. Upload coordination is process-wide across
  the service/UI reporter instances and waits briefly for in-flight classifications,
  because legacy null would otherwise count as positive VPN evidence and a dead
  upstream could be misreported as a VPN failure.
- Any change to what leaves the device here must update the toggle copy, the privacy
  policy (mind `vpn/legal-privacy-policy.html`), the Play data-safety form and the
  vault page `vpn-availability-reporting` in the same session.

## Rules

- English only in code, comments, docs, commits and PR text.
- No analytics, telemetry, crash-reporting SaaS or advertising SDKs. The single
  deliberate exception is the opt-in first-party availability reporting in
  `androidApp/telemetry/` (see below) - first-party code over the authenticated
  API path, never an SDK.
- Never commit credentials, subscription tokens, peer configs or private keys.
- `design/` is a copied generated artifact tree from `plexus-design`; never hand-edit it.
- Feature branches -> PR -> squash merge; never commit directly to `main`.
