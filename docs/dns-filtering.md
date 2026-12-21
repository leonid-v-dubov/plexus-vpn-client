# DNS filtering

Status: Android MVP design and implementation contract. DNS filtering is a
local, default-on client feature in the direct-distribution `full` flavor. It
is not a server-side filtering policy and it is not an antivirus product. The
user can disable it or add local exceptions, but no setup step is required.

Distribution boundary: the feature is available only in the direct-distribution
`full` flavor. Google Play's Device and Network Abuse policy prohibits apps
that block or interfere with another app displaying ads, so the `play` flavor
must not expose the controls, enforce migrated local preferences or bundle the
filter artifact. A threat-only Play variant is a separate future policy/product
decision, not part of this MVP.

## Goals and non-goals

The feature blocks resolution of known advertising/tracking and malicious
domains for applications whose traffic enters the Android VPN interface. It is
intended to reduce unwanted third-party requests and common malware/phishing
infrastructure without moving DNS trust to a third-party filtering resolver.

It does not:

- inspect TLS or application payloads;
- remove ads served from the same domain as the wanted service (YouTube,
  Instagram and most in-app feed ads therefore remain);
- catch applications that use their own encrypted DNS resolver or hard-code
  resolver IP behavior outside system DNS;
- protect traffic of applications excluded from the VPN at Android level;
- replace browser isolation, patching or malware scanning.

The UI must state these limits honestly. In particular, "blocked" means a DNS
answer was refused at the client resolver layer, not that the destination was
proved malicious in the current connection context.

## Runtime architecture

The implementation uses stock xray-core mechanisms; no custom xray patch and
no separate DNS daemon are required.

1. Android continues to advertise the existing VPN DNS addresses. Applications
   therefore keep sending plaintext UDP/TCP DNS into the TUN interface.
2. When filtering is enabled, xray receives a root `dns` configuration whose
   upstream resolvers are the existing Cloudflare resolvers reached as
   TCP/53 (`tcp://1.1.1.1`, then `tcp://1.0.0.1`). Those internal queries
   carry the dedicated inbound tag `dns-vpn`. TCP is deliberate: resolution
   must share the transport plane the tunnel verifier already proves instead
   of depending on independently fragile UDP-over-tunnel forwarding.
3. The routing table sends `inboundTag: dns-vpn` to the `proxy` outbound. This
   rule is required in both split-tunnel modes: internal resolver traffic must
   stay inside the selected tunnel even when inclusion mode otherwise ends in
   a direct catch-all.
4. A second routing rule sends all TUN `tcp,udp` traffic with destination port
   53 to the `dns-filter` outbound — except queries already addressed at private
   resolver IPs, which never reach the filter (see below). The rule is
   deliberately separate from the internal-resolver rule.
5. `dns-filter` evaluates its rules in order:
   1. user allowlist domains: `direct`;
   2. `ext:plexus-filter.dat:ADTRACK`, when the ads/trackers category is
      enabled: `return` with RCODE 3 (NXDOMAIN);
   3. `ext:plexus-filter.dat:THREAT`, when the security category is enabled:
      `return` with RCODE 3 (NXDOMAIN);
   4. `ext:plexus-filter.dat:ADEX`, when the ads/trackers category is enabled:
      `direct`;
   5. `ext:plexus-filter.dat:ADWILD`, when the ads/trackers category is
      enabled: `return` with RCODE 3 (NXDOMAIN);
   6. A/AAAA (`qType` 1 and 28): `hijack` into the xray internal DNS client;
   7. every other query: `direct`.
6. `direct` in the DNS outbound rewrites the upstream destination to
   TCP `1.1.1.1:53` and has `streamSettings.sockopt.dialerProxy: proxy`. This
   is a leak invariant, not an optimization: forwarded non-A/AAAA, allowlisted
   and wildcard-exception queries must be chained through the already selected
   proxy handler rather than dialed on the physical network. `rewriteNetwork:
   tcp` also converts plaintext UDP input into DNS-over-TCP upstream, removing
   the independent UDP-forwarding failure class while preserving ordinary DNS
   semantics toward the application.
7. `hijack` resolves through the internal client. Because that client's
   queries are tagged `dns-vpn` and routed to `proxy`, resolution remains in
   the tunnel for both vless transports and the vkturn loopback-socks path.

NXDOMAIN is deliberate. Dropping blocked queries causes application retry
storms, while REFUSED can encourage resolver failover. NXDOMAIN is false in a
strict DNS-semantics sense, but it is the least surprising failure signal for
client applications and is already widely used by DNS filtering products.

When filtering is disabled, steps 2-7 are absent but plaintext application DNS
still must not fall through inclusion mode's terminal direct rule. The compiler
therefore emits a simpler system rule at the same position: `network: tcp,udp`
+ `port: 53 -> dns-forward`. That filtering-independent xray DNS outbound has
no address rewrite, so hard-coded application resolver choices survive, but it
still uses `rewriteNetwork: tcp` plus `dialerProxy: proxy`: upstream resolution
rides the tunnel's TCP plane rather than either physical-network direct traffic
or UDP-over-tunnel forwarding. The rule is redundant-but-harmless in the
historical exclusion shape (the first outbound already proxies it) and
essential in inclusion mode or under broad user bypass atoms. Private-resolver
DNS still matches the local-network head rule first.

## Routing-order invariant

`androidTunConfig` prepends the forced-TUN ownership rules before the base
client rules. The effective order must remain:

1. `INVALID_UID` (`-1`) blackhole;
2. night-saver blocked application UID blackhole, when active;
3. `network: tcp,udp` + local-network destination CIDRs -> `direct` for all
   ports (the base-config head rule, compiled ahead of the interception pair);
4. `inboundTag: dns-vpn -> proxy` when filtering is enabled;
5. `network: tcp,udp` + `port: 53 -> dns-filter` when filtering is enabled,
   or the same destination shape -> `dns-forward` when filtering is disabled;
6. inclusion-mode proxied application UID rule, when present;
7. split-tunnel domain/ip rules;
8. inclusion-mode terminal `tcp,udp -> direct` catch-all, when present.

The local-network head rule is a deliberate system carve-out: a consumer VPN
exit is not attached to the user's LAN, so proxying local destinations only
breaks device discovery, casting, printers, routers and private-resolver DNS
without a privacy benefit. The rule matches explicit CIDRs (`10.0.0.0/8`,
`172.16.0.0/12`, `192.168.0.0/16`, `100.64.0.0/10`, loopback, link-local,
multicast/limited broadcast, v6 ULA/link-local/multicast) rather than
`geoip:private` so it does not depend on a bundled geoip database.

This head rule also covers applications that bypass the tunnel resolver and
address carrier-internal or home private resolvers directly (observed
blackholed in edge warning logs as `udp:10.219.250.x:53` and
`udp:192.168.1.254:53`). Those queries can only be answered by the chosen
resolver — the tunnel blackholes private-IP UDP by design and the filter's
1.1.1.1 rewrite cannot resolve carrier-internal names either. Sending them
direct is privacy-neutral because the application itself chose a resolver its
own network operator already operates. Unlike user-controlled Internet bypass
rules, the local carve-out is retained in vkturn whitelist suppress-bypass
mode: suppression exists to stop Internet bypasses that would blackhole, not
to break local network reachability.

Do not move the DNS interception rule behind the inclusion UID rule, behind
bypass rules or behind the terminal direct rule: non-blocked DNS still exits
through `proxy`, so interception does not change the intended route, while
putting the UID rule first would let inclusion-mode applications bypass the
filter entirely. Do not move interception in front of the two blackhole rules;
that would weaken the forced-TUN/night-saver boundary. The internal-resolver
rule must stay immediately before the port-53 rule because those upstream
queries themselves target port 53.

## Filter artifact

`plexus-filter.dat` is a standard xray geosite protobuf file with four
Plexus-owned category codes:

- `ADTRACK` — exact-host advertising, tracking and telemetry domains;
- `ADWILD` — wildcard host families extracted from the AdGuard DNS filter;
- `ADEX` — exact-host and wildcard exceptions declared by the same AdGuard
  filter;
- `THREAT` — malware, phishing, scam and unwanted-software domains.

`ADEX` is deliberately scoped by rule order: it is evaluated after `ADTRACK`
and `THREAT`, so it cannot cancel independent exact-host or security blocklist
coverage, but before `ADWILD`, so it prevents the added wildcard families from
overblocking hosts that upstream explicitly exempts. This ordering expresses
exceptions without relying on negative regex constructs that xray/RE2 does not
support.

The APK carries `plexus-filter.datgz` plus a small line-oriented manifest in
`androidApp/src/full/assets/dns-filter/`. The suffix is deliberately not `.gz`:
AAPT silently decompresses `.gz` assets and strips that extension while
packaging, which would remove the exact compressed bytes whose hash the manifest
authenticates. At tunnel start the app verifies the
manifest hash, decompresses the asset into private storage, structurally
validates the protobuf and required non-empty categories, and only then passes
the asset directory to xray through `xray.location.asset`. Extraction uses a
temporary file and same-directory rename; a missing, corrupt, truncated or
semantically invalid artifact disables filtering for that connect attempt and
the tunnel continues without it. Filtering must fail open for connectivity,
never crash or prevent the VPN from starting.

The bundled artifact is the MVP distribution channel. It updates with client
releases. A later first-party artifact endpoint should add signed manifests,
incremental/conditional download and rollback; xray's built-in geodata
downloader is useful evidence for the hot-reload design but is not sufficient
as the production update contract by itself.

### Current sources

The build tool is `scripts/build_dns_filter.py`. It downloads pinned-at-build
inputs and emits a deterministic gzip payload plus hashes and attribution:

- Loyalsoldier `v2ray-rules-dat` `geosite.dat`, extracting
  `CATEGORY-ADS-ALL` into `ADTRACK` (upstream license: GPL-3.0);
- the AdGuard DNS filter at a resolved `gh-pages` commit, extracting wildcard
  host rules into `ADWILD` as xray regex entries and host-level exceptions
  into `ADEX` (upstream license: GPL-3.0). This fills a representation gap in
  the exact-host geosite input: `Domain` and `Full` cannot express families
  such as `lt*.tritondigital.com`, so those audio/mobile ad-delivery rules
  otherwise disappear silently. Candidates already covered by a base parent
  domain are dropped as redundant coverage, modifier-scoped rules are skipped
  rather than broadened, malformed host shapes are rejected, and wildcard
  shapes without a minimum fixed host-family anchor are rejected as an
  upstream-mistake blast-radius guard;
- ShadowWhisperer BlockLists `Lists/Malware` and `Lists/Scam` at a resolved
  commit, merged into `THREAT` (upstream license: Unlicense).

The application itself is GPL-3.0-only. Attribution must stay bundled in
`NOTICE.txt` and the exact source versions/hashes must stay in the generated
manifest/provenance data. Do not replace these inputs with a license-incompatible
or unattributed list.

To update the artifact deliberately, run `python scripts/build_dns_filter.py`
and review the new manifest/hashes as part of the client change. To reproduce
the currently bundled inputs, pass the manifest's versions explicitly:
`--adtrack-release-tag <adTrackSourceVersion>`,
`--adguard-commit <adGuardSourceVersion>` and
`--shadowwhisperer-commit <threatSourceVersion>`. Unpinned runs intentionally
track the current upstream inputs and are therefore update operations, not
reproducibility checks. `python -m unittest scripts.test_build_dns_filter`
covers the encoder/parser, normalization, wildcard conversion, exception
extraction and broad-shape guard contract.

Artifact entries preserve the upstream xray semantics: `Domain` entries cover
their subdomains, `Full` entries remain exact-host matches, and `Regex` entries
are generated boundary-aware expressions for upstream wildcard or deliberately
unterminated host rules. Exact terminated exceptions are stored as `Domain`
entries because upstream `@@||host^` also exempts subdomains. The user
allowlist always uses parent-domain behavior and is evaluated before all
filter categories.

## Settings ownership

The MVP is device-local only:

- master enable, defaulting on in `full` Android builds so filtering works
  without a settings visit while an explicit off choice persists as the local
  opt-out;
- ads/trackers category enable, defaulting on;
- security-threat category enable, defaulting on;
- user allowlist.

These values are not part of split-tunnel account synchronization and must not
be encoded into existing subscription metadata. Account synchronization, if
wanted later, is a separate settings model and server contract.

Changing any filtering value restarts an active tunnel through the existing
debounced settings restart path. There are no per-domain logs and no blocked
query counters in the MVP: even aggregate counters can become a sensitive
usage signal and are not required for the first release.

## Split tunneling and transport interactions

- Exclusion-mode application bypass is handled by Android before TUN. A fully
  excluded application's DNS never enters xray and is not filtered.
- Inclusion-mode app capture remains a union with domain inclusion. DNS
  filtering does not widen the set of applications entering the tunnel, but it
  does apply to port-53 traffic of included applications before their broader
  proxy UID rule.
- Domain bypass/inclusion still depends on SNI/Host sniffing. DNS filtering is
  different: it acts at the resolution step and therefore also affects
  connections that would otherwise arrive as bare IPs.
- vkturn keeps xray in charge of TUN. The `proxy` outbound is the loopback
  socks hop into the AmneziaWG netstack, so the same DNS rules apply. Upstream
  DNS is deliberately TCP/53 rather than UDP forwarding, which is also the
  safer transport shape through the socks/netstack hop; end-to-end resolution
  through that path remains a mandatory dynamic test.
- Night-saver blocked UIDs are evaluated before DNS interception, so blocked
  applications must not receive filtered or proxied DNS service.
- Android Private DNS is outside system plaintext DNS and can bypass this
  feature. This is a limitation to document, not something the VPN should
  attack or break.

## Dynamic verification gate

Before release, prove at minimum:

1. no plaintext DNS leaves the physical network when A/AAAA, allowlisted and
   non-A/AAAA queries are made through vless reality/xhttp, and upstream
   resolver traffic is TCP/53 rather than UDP/53;
2. the same proof on a vkturn carrier, or an explicit documented carrier
   limitation;
3. Exclude and Include split modes, including the terminal direct catch-all;
4. night-saver blocked applications remain blackholed;
5. hard-coded resolver IPs still get intercepted at port 53;
6. `A`, `AAAA`, `HTTPS/SVCB`, `TXT` and at least one less common query type;
7. RU bypass services still resolve and connect (bank/government/payment
   smoke set);
8. missing/corrupt artifact starts the tunnel unfiltered;
9. startup latency, retained memory and battery cost on a physical phone with
   the full bundled list;
10. hot settings changes restart the tunnel once and do not flap;
11. distribution: the `full` build enables filtering without a settings visit
    unless the user explicitly opted out, while the `play` build has no
    DNS-filter row, does not enforce a migrated enabled preference and does not
    package `assets/dns-filter/`.

Static compiler tests are necessary but not sufficient for items involving
`dialerProxy`, DNS-over-TCP conversion and Android owner-UID resolution.
