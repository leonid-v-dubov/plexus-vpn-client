# Traffic-cost groundwork audit

Date: 2026-12-18. This note is stage-1 scaffolding for the foreign-traffic
metering response program. It documents local evidence surfaces and an audit
of the current split-tunnel bypass coverage; it does not enable any
user-visible cost mode.

## Dormant selection-policy surface

`AndroidNetworkIdentityProvider` already encodes the physical network in the
health/selection network key:

- `wifi:<hashed-ssid>;cc=<registered-network-country>`
- `cellular:<hashed-operator>;cc=<registered-network-country>`
- `ethernet;cc=<country>` and `other;cc=<country>`
- `offline` / `unknown` when no physical network or transport is available

`NetworkKeyFacts` in `shared/control` is the typed boundary model for that
string (`transport` + `country`). Country parsing intentionally keeps the
legacy inline-regex semantics byte-for-byte. `EndpointSelectionPolicy.rank`
accepts `TrafficCostProfile`, whose default is `ConnectivityFirst`; the
connect path carries the same default in `ConnectPlan`. No settings or UI
surface writes the saving profile in stage 1.

The dormant `ForeignTrafficSaving` policy currently means:

1. while a usable RU-entry relay exists, foreign-visible direct entries and
   the Cloudflare xhttp reserve are filtered out of the candidate universe;
2. RU-entry relay groups receive a strong static preference, still below
   connect-level health evidence in the ordering pipeline;
3. domestically consistent decoys are preferred inside a relay group:
   explicit selfsteal route metadata first, then the vk family;
4. if only foreign-visible entries are usable or present, ranking falls back
   to connectivity and every scored candidate carries
   `TrafficCostWarning.OnlyForeignEntriesHealthy` for a future internal/UI
   consumer.

"Usable" is deliberately conservative: a relay counts unless it is hard-down
under the existing connect-evidence rules. Fresh/unmeasured relays therefore
remain eligible, and a degraded-but-not-hard-down relay does not collapse the
fallback posture.

## Byte-accounting inventory

| Surface | What exists today | Boundary and error class | Stage-2 usefulness |
| --- | --- | --- | --- |
| xray outbound counters | Compiled `stats`/`policy`/`metrics`; loopback-only expvar listener on a random ephemeral port. Tags split `proxy` (through VPN exit) from `direct` (domain bypass that entered TUN but exited direct). | Cumulative per engine process. `TrafficSampler` is rebase-aware; bytes between the last sample and an engine restart can be lost, bounded roughly by one sampling interval of traffic. | Best local signal for tunnel-vs-domain-bypass byte volume. Does not identify foreign versus domestic destinations. |
| Android per-UID `TrafficStats` | Per-app split-tunnel exclusions that never enter TUN are folded into one aggregate `excluded` class. | Boot-cumulative platform counters; first sight of a UID is only a baseline. No per-app breakdown is persisted. | Needed for total bypass volume, but too coarse for cost attribution beyond "excluded applications". |
| `TrafficStatsStore` | App-private SQLite `traffic-stats.db`: quarter-hour rows for the recent month, compacted to days and months. Fields are proxy/direct/excluded up/down. Local-only, erasable, never logged or uploaded. | Coarse time buckets only; no destination, endpoint, network-key or transport dimension. | Already consumable by a stage-2 estimator UI for total VPN/bypass trends. It is insufficient for mobile-foreign accounting without a transport dimension. |
| Session stats | Memory-only foreground uptime and proxy byte totals. | Count only xray `proxy` bytes; disappear with process/session state. | Useful live display input, not an estimator store. |
| Endpoint throughput evidence | Fixed 60-second passive windows with a >=6 MiB floor, explicit speedtest attribution, sibling/provider references, three-sample hysteresis and three-day demotion expiry. | Quality evidence, not byte accounting. Samples are endpoint/network scoped but deliberately do not persist volume by traffic class. | Can explain why a relay was preferred; must not be repurposed as metering evidence. |

Minimal scaffolding a stage-2 estimator can consume without redesign:

1. keep the existing local-only coarse bucket model and privacy boundary;
2. add a network-transport dimension (or a separate transport-keyed bucket
   series) before claiming mobile-foreign volume: the current time-only
   schema cannot distinguish cellular from Wi-Fi consumption;
3. treat `proxy` as the conservative foreign-cost upper bound and
   `direct`+`excluded` as bypass volume only while the saving policy actually
   routes domestic traffic direct. In `ConnectivityFirst` this is merely a
   tunnel/bypass split, not a foreign/domestic split;
4. do not add per-domain or per-destination logs. If false-positive correction
   is needed, add coarse class counters at routing decision time, not domain
   labels;
5. retain endpoint ids out of the estimator unless a separate diagnostics
   need appears. Route-class granularity (`direct`/`relay`/`reserve`) is
   enough for cost debugging and carries less correlation surface.

## Split-tunnel audit

### Routing behavior being measured

In exclusion mode the effective Russian catalog currently contains 26 atoms:
four zone atoms (`ru`, `xn--p1ai`, `moscow`, `xn--80adxhks`) plus 22 explicit
service atoms for VK, Yandex, Avito, major banks, Wildberries and Ozon. The
compiler renders them as domain rules to `direct`; unlisted traffic continues
to `proxy`. Inclusion mode is the inverse user-controlled shape and is not
what this audit estimates.

The zone atoms dominate coverage: `domain:ru` and the `.рф`/Moscow-zone atoms
match far more domestic services than the explicit service list. This is good
for cost reduction but is also the main false-positive mechanism, because a
Russian-service or Russian-language domain name does not prove Russian
hosting.

### External volume inputs

There is no population measurement inside the client: destination-level
telemetry would violate the product privacy boundary, and the existing byte
store intentionally has no domains. The audit therefore combines routing
coverage with operator-published anonymized traffic shares:

- MegaFon, 2024-10-04: VK 15.3% of mobile traffic, Telegram 11.0%,
  TikTok 6.3%, Kinopoisk 5.6%, WhatsApp 2.8%, browser traffic 25.6%.
  Source: `https://www.megafon-com.ru/news/2024/10/04/103448/`.
- MegaFon, 2025-08-21: VK about 23% of mobile traffic, RUTUBE 4.5%.
  Source: `https://corp.megafon.ru/press/news/federalnye_novosti/federal/20250821-1018.html`.

VK is explicitly in the catalog; Kinopoisk (`kinopoisk.ru`) and RUTUBE
(`rutube.ru`) are covered by the `ru` zone atom. On the internally consistent
2024 breakdown, those two covered services alone account for 20.9% of total
mobile volume before any domestic browser traffic is counted. The 2025 video
snapshot puts VK+RUTUBE at 27.5%, again before domestic browser traffic,
banking, marketplaces, government services and other `.ru` sites. Browser
traffic is 25.6% of the 2024 total but cannot be split into domestic and
foreign shares from the public source.

Conclusion: for a typical domestic-service-heavy Russian mobile user, the
current atoms plausibly move at least one fifth and plausibly around one
third of total byte volume outside the tunnel. This is a bounded coverage
estimate from operator measurements, not a fleet measurement and not a
guarantee for any individual user. A user dominated by YouTube, Telegram,
foreign video or foreign web browsing will be far below it; a user dominated
by VK/RUTUBE/Kinopoisk and domestic web can be above it.

### Hosting snapshot, 2026-12-18

Representative apex resolution from the development machine was classified
with public BGP/whois data (host.pink dossier). This is not a claim about
every CDN subdomain or every resolver vantage; it is a false-positive probe
of the routing atoms.

| Domain/IP sample | Result | Interpretation |
| --- | --- | --- |
| `vk.com` -> `87.240.129.133` | AS47541 LLC VK, RU | intended domestic bypass |
| `yandex.com` -> `5.255.255.77` | Yandex enterprise network, RU whois/geo; prefix also visible from a Yandex-linked foreign edge ASN | mostly intended, but shows multinational edge ambiguity |
| `ozon.com` -> `185.73.193.68` | AS44386 OZON, Moscow RU | intended domestic bypass |
| `rutube.ru` -> `109.238.90.239` | AS201706 Servicepipe, RU | intended domestic bypass |
| `hh.ru` -> `94.124.200.0` | AS47724 HeadHunter, RU | intended domestic bypass |
| `tbank.ru` -> `132.243.177.54` | AS51115 HLL, RU | current T-Bank apex is domestic even after rebrand |
| `megogo.ru` -> `3.96.23.237` | AS16509 Amazon EC2, Montreal Canada | concrete `.ru` false positive: a bypassed Russian-market service can resolve to foreign cloud infrastructure |
| `tinkoff.net` -> `216.222.197.63` | AS40092 HostPapa, US | concrete explicit-atom false positive; likely a legacy/low-volume apex rather than the mobile app's hot path, but the atom itself does not distinguish that |

### False-positive categories

1. **Russian-market services on foreign cloud/CDN.** `megogo.ru` is the
   measured example. Video/static subdomains are the highest-risk version of
   this category because they dominate bytes even when an apex is domestic.
2. **Legacy or low-value service apexes inside broad explicit atoms.**
   `tinkoff.net` demonstrates that an explicit domestic-service atom can
   include foreign-hosted names. Removing the whole atom would overcorrect;
   stage 2 needs measured hot-path data before list surgery.
3. **Zone-atom overbreadth.** `domain:ru` covers every `.ru` site regardless
   of hosting. Foreign companies, parked domains and Cloudflare/AWS-fronted
   Russian sites all bypass.
4. **CDN localization ambiguity.** A CDN can be foreign-owned while serving
   from a Russian PoP, or Russian-owned while announcing through foreign edge
   entities. Domain atoms cannot express that distinction; IP/ASN evidence is
   resolver- and time-dependent.
5. **False negatives.** Domestic services on non-Russian TLDs not present in
   the explicit list stay inside the tunnel even when domestically hosted.
   The explicit list is necessarily incomplete.

### Audit outcome

The current split tunnel is already a meaningful cost-reduction surface, but
it is not an accurate foreign-traffic estimator input by itself. Before a
stage-2 estimator makes claims, it needs either (a) coarse routing-class byte
counters plus the transport dimension described above, or (b) a controlled
bench measuring hot-path domains/CDNs from Russian residential operators.
Both can preserve the no-destination-logging invariant. Any future atom
cleanup should be driven by measured byte-heavy false positives, not by apex
ownership alone.
