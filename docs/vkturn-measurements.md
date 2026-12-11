# VK-TURN Phase 1 measurement log

Measurements are dated because VK-side behavior can change quickly. No
credentials, terminator secrets or payload contents are recorded here.

## 2026-12-09 — transport path proven end to end

Terminator: experimental echo-mode `turnvk.service` on the main Hetzner VPS,
UDP `:46000`, binary built from commit `d0a3e6e` (`feat: add bounded
downstream throughput probe`). Client: Windows dev machine on a non-RU access
network unless noted otherwise.

The earlier "relay forwards but terminator never answers" smoke failure was
not a DTLS/media bug. `ufw` on the VPS denied inbound UDP 46000 while
`tcpdump` still saw the packets before netfilter. Opening only `46000/udp`
made the terminator create sessions immediately; a fresh VK WorkSpace TURN
credential then completed the full path:

```text
harvested WorkSpace credential
  -> pion TURN allocation
  -> DTLS handshake through the VK relay
  -> exporter-bound HELLO/ACK
  -> SRTP-shaped probe echo both ways
```

Initial smoke: 32/32 probes, 0% loss, RTT min/avg/max
97.66/106.63/113.19 ms.

## 2026-12-09 — echo-path sustained full-duplex measurement

`turnvk-probe`, 1000-byte probe payloads, window 24, 1 ms send spacing:

```text
sent=15000 received=14975 lost=25 loss=0.2%
rtt min/avg/max=71.05/101.99/399.41 ms
duration=66.0 s
echo aggregate=3.63 mbit/s
```

The echo metric counts both directions and is not a one-way payload-rate
estimate. Short-window calibration showed that fixed windows above roughly
32 caused burst loss; that is a probe artifact/queue-pressure signal, not by
itself a hard VK capacity cap. Rate-paced downstream measurements below are
the better capacity evidence.

## 2026-12-09 — downstream-only capacity, one allocation

`turnvk-downprobe`, 1000-byte application payloads from terminator to
client. The nominal rate is controlled by send spacing; measured goodput
excludes RTP/SRTP/TURN/IP overhead.

Non-RU dev network, one allocation:

| spacing | requested | received | loss | measured downstream goodput |
|---|---:|---:|---:|---:|
| 4 ms | 3000 | 3000 | 0.0% | 1.79 mbit/s |
| 3 ms | 3000 | 2611 | 13.0% | 2.02 mbit/s |
| 2 ms | 3000 | 1936 | 35.5% | 2.11 mbit/s |
| 1 ms | 6000 | 2033 | 66.1% | 2.21 mbit/s |

Interpretation: one allocation saturated around 2.1 mbit/s downstream
payload in this measurement. A paced stream around 1.8 mbit/s was clean;
pushing harder mostly increased loss rather than goodput.

## 2026-12-09 — two-stream pooling reaches the gate floor

Two concurrent `turnvk-downprobe` processes, same credential, same TURN
endpoint, 4000 payloads each, 4 ms spacing:

```text
stream A: 4000/4000, 0.0% loss, 1.77 mbit/s, 18.095 s
stream B: 4000/4000, 0.0% loss, 1.77 mbit/s, 18.095 s
aggregate: 3.54 mbit/s downstream payload, zero observed loss
```

This is preliminary pass evidence for the lower end of the 3-5 mbit/s gate
in the intended 1-2 allocation pooling shape. Overhead means user-visible
VPN throughput will be lower than payload goodput.

A longer same-day repeat used two concurrent streams of 12000 payloads each
at 4 ms spacing:

```text
stream A: 12000/12000, 0.0% loss, 1.75 mbit/s, 54.718 s
stream B: 12000/12000, 0.0% loss, 1.75 mbit/s, 54.712 s
aggregate: 3.50 mbit/s downstream payload, zero observed loss over ~55 s
```

This strengthens the bandwidth gate evidence, though relay families and
time-of-day behavior still need repeated measurements.

## 2026-12-09 — RU vantage measurement

A fresh WorkSpace credential was harvested on the firstbyte MSK relay
(`157.228.138.103`) using the same guest creation chain. Observed TURN
endpoint pair: `91.231.135.146:19302` and `193.203.43.33:19302`.

Single downstream stream, 3000 payloads, 4 ms spacing:

```text
3000/3000, 0.0% loss, 1.79 mbit/s, 13.423 s
```

Two concurrent downstream streams, 4000 payloads each, 4 ms spacing:

```text
stream A: 4000/4000, 0.0% loss, 1.77 mbit/s, 18.088 s
stream B: 4000/4000, 0.0% loss, 1.77 mbit/s, 18.082 s
aggregate: 3.54 mbit/s downstream payload, zero observed loss
```

This confirms UDP reachability and usable throughput from one Russian
datacenter vantage on 2026-12-09. It does **not** prove residential-ISP or
active-whitelist-mode survival: firstbyte is a datacenter network, and the
measurement was not taken during a documented shutdown event.

## 2026-12-09 — concurrent allocation quota

`alloctest -count 12` against a fresh credential on `91.231.135.91:19302`:

```text
10 concurrent allocations succeeded
2 concurrent allocations failed with STUN 486 Allocation Quota Reached
```

Directly confirms the sibling-reported pool sizing fact for this date and
endpoint family: one credential supports at least the intended two concurrent
media streams, with a hard observed concurrent-allocation ceiling of 10.
This test does not distinguish cumulative versus concurrent quota beyond the
simultaneous-hold case.

## 2026-12-09 — harvest cost benchmark

Six consecutive harvests of the full WorkSpace guest chain
(`auth/guest → wim startSession → okcalls getAuthToken → anonymLogin →
startConversation`), 20 s apart:

```text
6/6 successful, total wall time 1440-1621 ms each
per-step: guest ~300-375 ms, wim ~258-280 ms, okcalls ~322-339 ms,
          anonymLogin ~256-339 ms, startConversation ~293-349 ms
```

Re-harvest cost is therefore ~1.5 s of HTTPS requests — negligible against
any plausible credential lifetime. No rate limiting or captcha triggered by
six consecutive guest sessions from the same IP.

Endpoint diversity observed across 6 harvests: `193.203.43.0/10/12/17`,
`90.156.236.71/80`, `95.163.34.136/143/184`, `185.180.202.15` — at least
four distinct relay families. Username/credential lengths stable at 27/28.

## 2026-12-09 — credential TTL predicted analytically: 8 hours

The TURN username prefix decodes as a Unix timestamp exactly 8 hours after
the harvest moment on both inspected credentials:

```text
harvested 08:22:28 UTC -> username prefix 1796833348 -> 16:22:28 UTC
harvested 08:42:36 UTC -> username prefix 1796833378 -> 16:42:36 UTC
```

This is the standard TURN REST API time-limited credential shape
(`expiry:userid`). Predicted usable credential lifetime: **8 hours from
harvest**. Caveat: TURN allocation REFRESHes also authenticate — whether an
established allocation dies at credential expiry or lives on is exactly what
the allocation soak tests. The recorder will confirm the new-allocation
failure moment empirically (first failure expected ~16:22 UTC).

## 2026-12-09 — credential TTL measurement in progress

A local recorder was started at 2026-12-09 08:24:39 UTC against the fresh
credential harvested at 08:22 UTC. It performs one short allocation every
15 minutes for 10 hours and appends only outcome classes/relay addresses to
`C:\temp\vkturn-ttl.log`. Rounds 1-2 (0h, 15min) succeeded in 213/500 ms.
The recorder re-reads the credential file each round — do not overwrite
`C:\temp\vkturn-cred.json` while it runs.

## 2026-12-09 — relay-family bandwidth variance

Two-stream zero-loss measurement repeated on a second relay family
(`193.203.43.x`, credential harvested 08:42 UTC):

```text
12000/12000 each stream, 0.0% loss, 1.76 mbit/s per stream
aggregate 3.52 mbit/s over ~54.4 s
RTT family probe: min/avg/max 90.2/101.5/113.0 ms — same ballpark as 91.231.135.x
```

Bandwidth behavior is consistent across the two tested families.

## 2026-12-09 — two-stream saturation probe

Two streams paced at 3 ms spacing (nominal 2.67 mbit/s each, above the
per-stream ceiling), 9000 payloads each on `193.203.43.x`:

```text
stream A: 7932/9000, 11.9% loss, 2.02 mbit/s goodput
stream B: 7946/9000, 11.7% loss, 2.02 mbit/s goodput
aggregate goodput: 4.04 mbit/s at ~12% loss
```

Aggregate goodput exceeded 4 mbit/s but at unusable loss. The practical
operating envelope for two streams is therefore ~3.5 mbit/s clean, with
headroom somewhere between 3.5 and 4.0 depending on loss tolerance. VPN
inner traffic (TCP-in-tunnel) tolerates small loss, so the honest gate
figure is the zero-loss 3.5 with an optimistic bound near 4.

## 2026-12-09 — three-stream scaling reaches the top of the gate

Three concurrent streams, 12000 payloads each at 4 ms spacing, same
credential on `193.203.43.x`:

```text
stream A: 11998/12000, 2 lost,  1.74 mbit/s
stream B: 11991/12000, 9 lost,  1.74 mbit/s
stream C: 11992/12000, 8 lost,  1.74 mbit/s
aggregate: 5.22 mbit/s downstream payload at <=0.1% loss over ~55 s
```

Scaling is linear in allocation count within the tested range: each
allocation sustains ~1.74-1.79 mbit/s clean regardless of whether 1, 2 or
3 concurrent allocations are active. Combined with the observed quota of
10 concurrent allocations per credential, the bandwidth ceiling of this
transport class is allocation-pool size times ~1.75 mbit/s — the 3-5 mbit/s
gate range is reachable with 2-3 streams, and 3 streams already exceed the
top of the gate. Production pooling of 2-4 allocations is the right shape;
more streams mostly add VK-side load and abuse surface.

## 2026-12-09 — credential scope and quota semantics

- Credentials are **fleet-wide, not endpoint-bound**: a credential harvested
  with `193.203.43.x` urls allocates successfully on `91.231.135.91` — the
  client may choose/rotate endpoints freely without re-harvesting.
- Quota is **per-credential, not per-IP**: two credentials allocating
  concurrently against the SAME relay ip (`91.231.135.91`) achieved 8+8 = 16
  simultaneous allocations with zero failures. The earlier 10-of-12 ceiling
  therefore limits each credential independently, and multi-credential
  pooling is possible in principle (not needed at the 2-3 stream operating
  point).

## pion/turn refresh behavior (source inspection, v5.1.4)

- Allocation refresh (`internal/client/allocation.go`) re-authenticates with
  the ORIGINAL username+integrity on every Refresh request — when the
  credential expires server-side, refreshes will fail.
- Permission refresh (every 120 s by default) authenticates the same way and
  will fail first after expiry; permissions die within minutes and traffic
  stops even before the allocation lifetime runs out.
- pion only LOGS refresh failures (`Warn`); it never closes or signals the
  allocation. The client-side symptom of server-side expiry is silent media
  starvation — exactly what the soak's probe loss detects.
- Consequence for production design: reconnect must be driven by media-path
  health (heartbeat timeout), not by allocation-handle state.

## 2026-12-09 — terminator migrated to firstbyte MSK (parallel)

Per user decision the terminator was deployed to the RF host
`157.228.138.103:46000` (firstbyte MSK, systemd `turnvk.service`,
`-secret-file` mode — no secrets in process args). Verified end-to-end:
16/16 echo, rtt_min 73 ms. The Finnish VPS terminator stays up until the
running measurements complete, then is retired per the conditional-close
decision. The RF media path (VK relay → RF terminator) removes the
cross-border leg from the production shape.

## 2026-12-09 — sustained series (cumulative ~4 minutes continuous)

Three consecutive two-stream rounds without pause, 20000 payloads per
stream per round (~80 s each), same credential on `193.203.43.x`:

```text
round 1: aggregate 3.52 mbit/s, per-stream 1.76/1.76, loss 0.0%/0.0%
round 2: aggregate 3.52 mbit/s, per-stream 1.76/1.76, loss 0.0%/0.0%
round 3: aggregate 3.52 mbit/s, per-stream 1.76/1.76, loss 0.0%/0.1%
```

~4 minutes of continuous two-stream traffic at the gate operating point
with essentially zero loss. Throughput is stable across consecutive rounds
— no throttle ramp-up or token-bucket decay observed within this horizon.

## 2026-12-09 — TURN control transport multiplexing: UDP, TCP and TLS on one port

Port scans and live probe validation against two relay families
(`91.231.135.x`, `193.203.43.x`):

```text
udp/19302  open  — primary transport (all measurements above)
tcp/19302  open  — plain TURN-over-TCP allocation + echo verified: 32/32, 0% loss,
                   RTT avg ~152 ms (vs ~101 ms over UDP; TCP control overhead)
tcp/5349   closed
tcp/443    open (unrelated service, not TURN)
tls/19302  TLS 1.3 handshake succeeds — valid certificate:
           CN=*.mycdn.me, SANs: *.mycdn.me, mycdn.me, *.okcdn.ru, okcdn.ru
           issuer HARICA DV TLS RSA
```

**TURNS works end-to-end**: probe with `-turn-tls -turn-sni mycdn.me`
achieved 32/32 echoes, 0% loss, RTT 94-166 ms. The same VK wildcard
certificate is served on both tested relay IPs. The relays multiplex
UDP, plaintext TCP and TLS on a single port — first-byte protocol
detection, standard for multi-transport TURN servers.

This materially improves the whitelist-survival assessment:

1. UDP filtering alone no longer kills the transport — TCP/TLS fallback
   exists on the same IP:port.
2. TLS mode makes the control channel opaque to DPI; the outer traffic
   shape is TLS 1.3 to a VK IP presenting a valid VK-owned certificate —
   the strongest camouflage shape available in this transport class.
3. RTT cost of TCP/TLS control is ~50 ms additional latency. Whether the
   fallback transports cap throughput differently is being measured.

Caveat: the cert is shared VK CDN infrastructure (`mycdn.me` itself
resolves to different addresses — 217.20.x.x); connecting with SNI
`mycdn.me` validates cryptographically, but the harvested response itself
only ever carries IP literals. A real VK client likely uses the same
multiplexed endpoint shape.

Fallback-transport throughput at the two-stream operating point
(`193.203.43.x`, 4000 payloads per stream, 4 ms spacing):

```text
plain TCP control: single 1.79 mbit/s, two-stream aggregate 3.49 mbit/s, 0% loss
TLS control:       two-stream aggregate 3.50 mbit/s, 0% loss
UDP control:       two-stream aggregate 3.50-3.54 mbit/s, 0% loss (earlier runs)
```

All three control transports deliver identical throughput at the gate
operating point — the per-allocation ceiling (~1.75-1.8 mbit/s) sits below
what even the TCP control channel carries comfortably. The fallback cost is
therefore only latency (+~50 ms RTT) and TCP-in-TCP loss coupling under
pathological network conditions, not capacity.

## 2026-12-10 — accelerated overlap-rotation soak

Terminator: RF MSK echo-mode `turnvk.service` at `157.228.138.103:46000`.
Client: Windows dev machine on the non-RU access network. Fresh externally
harvested credential supplied through `-cred`; terminator secret supplied
through `-secret-file`. Pool shape: 2 streams, randomized rotation window
2-4 minutes, 2 second drain, 64-byte datagram probes every 5 seconds with a
2 second loss timeout. The soak harness sent those probes through the shim's
real UDP ingress and followed whichever pool stream was currently usable.

```text
duration: 1800 s
sent/received/lost/outstanding: 361/359/1/1
network_lost=1, cutover_lost=0, send_failures=0
rtt min/avg/max: 81.19/109.15/240.94 ms
rotations=20, rotation_failures=0, stream_deaths=0
pool health min/final/total: 2/2/2, pool_empty=0 ms
```

The lone expired probe occurred at 17:05:14 local, outside any cutover
window, and is therefore ordinary network/path loss rather than rotation
loss. Twenty successful overlap cutovers included one near-simultaneous
two-stream rotation at 17:26:08/17:26:09; neither that event nor any other
rotation produced a cutover-attributed probe loss. Minimum and final pool
health stayed 2/2, so there was no stream-count collapse. This is the
required accelerated zero-loss-cutover evidence for the rotation mechanics;
it does not change the separate capacity numbers above because the probe
rate was deliberately small.

## Wire-overhead accounting (analytical, this prototype)

Per 1000 bytes of measured downstream payload, bytes on the VK relay path:

```text
1000  downstream payload (18 bytes of it are the DD test header — measurement only)
   1  wire frame kind byte
  24  RTP header + one-byte extension block (abs-send-time + transport-cc)
~2.5  RTP padding average (shaped, seq-dependent)
  10  SRTP HMAC-SHA1-80 auth tag
   4  TURN ChannelData header
   8  UDP
  20  IPv4
= ~1069.5 wire bytes -> wire rate = measured payload rate x 1.07
```

The measured 3.5 mbit/s two-stream payload therefore cost ~3.75 mbit/s of
VK-path wire rate. Production VPN efficiency is slightly different: the
18-byte test header disappears, but WireGuard encapsulation adds ~36 bytes
per inner packet (AWG junk adds more depending on parameters). For a
1280-byte inner IP packet: `(1280+36+1+68.5)/1280 ~ 1.082` — about 8% of
VK-path capacity is lost to encapsulation, so 3.75 mbit/s of VK wire rate
yields ~3.45 mbit/s of user-visible IP throughput before the inner TCP's
own overhead (which is identical for any VPN).

## Gate assessment (updated after the completed expiry experiment)

Phase 1 gate criteria vs measured evidence:

| Criterion | Status | Evidence |
|---|---|---|
| Harvest path viability | **PASS** | guest chain 6/6 local + 4/4 MSK, no captcha, no rate limiting |
| Re-harvest cost | **PASS** | 1.4-1.6 s non-RU vantage, 0.33-0.39 s RF vantage — negligible even at daily re-minting |
| Credential lifetime | **PASS** | confirmed exactly 8h: round 32 last OK at 7h47m, round 33 first 401 at 8h02m, no resurrection through round 40 |
| Allocation survival | **PASS** | allocation survived credential expiry with zero probe losses 38+ minutes past death; 401 gates only new allocations |
| Sustained bandwidth | **PASS** | 3.50 mbit/s zero-loss over 55 s (2 streams); 5.22 mbit/s at 3 streams; linear scaling |
| Bandwidth target 3-5 mbit/s | **PASS** | 2 streams hit the floor, 3 streams exceed the top; pool quota (10) is ample |
| Relay-family variance | low | two families tested, identical behavior; RTT stable ~100 ms |
| Whitelist survivability | partially de-risked | UDP+TCP+TLS multiplex on one port; TLS carries valid VK cert; total IP de-whitelisting still fatal |
| Join-link stealth shape | open, non-blocking | creation-per-mint works; join chain mapped but blocked at app-key permission boundary |

Bottom line after the completed expiry experiment: **bandwidth, harvest
mechanics, credential lifetime and allocation survival pass the gate**.
Rotation is therefore a stealth-duration policy, not a survival requirement;
a failed rotation must never cost a working stream.

## Remaining gate unknowns

1. End-state whitelist survival: partially de-risked — TCP and TLS
   fallback transports confirmed live on the same relay port. If the relay
   IPs themselves are de-whitelisted entirely, the transport class still
   dies regardless of protocol.
2. Join-link credential minting remains unsolved (`join_link.decode_error`);
   creation-answer harvesting is enough for measurements but is not the
   stealthiest production shape.

## 2026-12-10 — end-to-end forward-leg validation (production path)

First validation of the real production chain, executed from the Windows dev
machine (Europe-side client position):

```
userspace amneziawg client (netstack harness)
  -> 127.0.0.1:19305 vkturn shim (2 streams, harvested VK credential)
  -> VK TURN relay 91.231.135.92
  -> MSK terminator in -forward mode (157.228.138.103:46001, new turnvk-forward.service)
  -> production AWG server amneziawg-go (2.29.27.127:51820, Hetzner Finland)
  -> container NAT masquerade -> internet
```

Result: **PASS** — full AWG handshake with junk obfuscation end-to-end, real
internet traffic through the tunnel.

| Measurement | Value | Notes |
|---|---|---|
| First TCP connect (incl. handshake) | 313-422 ms | 1.1.1.1:80 through tunnel |
| TCP-connect RTT through tunnel | min 148-157 ms, avg 186-385 ms | includes shim+TURN+terminator+AWG layers |
| TLS handshake through tunnel | 277 ms | speed.cloudflare.com |
| Single-flow throughput | 2.55 mbit/s | 3 MB Cloudflare speedtest download, first byte 194 ms |

### Harness discoveries that matter for Phase 2 mobile integration

1. **amneziawg-go v1.0.3 single-pass IPC apply bug**: `packetSizeToMsgType` /
   `msgTypeToJunkSize` are built BEFORE the magic-header variables
   (`MessageInitiationType` etc.) are reassigned within the same apply pass,
   so a single `IpcSet` leaves the receive-side size map keyed to default
   types 1-4 — every valid junk-obfuscated response is dropped with
   "transport packet lined up with another msg type" / "unknown type".
   Workaround: apply the same config twice; the second pass rebuilds the maps
   with final values. Sending is unaffected (reads live variables), which made
   this nasty to diagnose: initiations went out fine, replies were dropped
   locally. Fixed upstream in v1.0.4 (2025-07-04): the magic-header
   assignment now precedes the map construction (code-level check, not yet
   exercised against the server). Mobile integration pins v1.0.4 and needs
   no double-apply.
   Note: `tun/netstack` is the only amneziawg-go package importing gvisor;
   `device`/`conn` do not, so the gvisor issue below affects the desktop
   netstack harness, not a TUN-fd Android build.
2. **gvisor pin broken for pure Go module builds**: the pinned
   `gvisor.dev/gvisor@v0.0.0-20250606233247` relies on Bazel-generated symbols
   (`pkg/bits` MaskOf64, `pkg/waiter` list types) that are not committed, so
   `tun/netstack` cannot compile as a plain module dependency at that pin.
   Working combination: `replace` to `v0.0.0-20250503011706-39ed1f5ac29c`
   (the upstream wireguard-go pin) plus a one-line netstack patch
   (`pkt.IsNil()` -> `pkt == nil`, an API rename between the two versions).
3. AmneziaWG wire-shape confirmed on the real server: initiation = 148+s1
   (244 B), response = 92+s2 (109 B), junk packets random in jmin..jmax
   (47-295 B) — matched byte-for-byte in tcpdump.
4. The vkturn media path is byte-transparent in both directions at these
   sizes: forward-mode demux validated over the real cross-border path (the
   loopback integration test already covered mechanics; this removes the
   network-reality doubt).

### Production footprint left behind

- `turnvk-forward.service` on MSK (:46001, `-forward 2.29.27.127:51820`) —
  left active intentionally as the standing forward endpoint for further
  e2e/mobile testing; echo terminator :46000 untouched.
- AWG test peer on the production server was runtime-only and removed after
  the run (`awg show wg0 peers` back to zero). No config files changed
  anywhere; the peer would not survive a container restart anyway.
- The awgprobe harness lives in `C:\temp\awg-probe` (scratch, not committed).

## 2026-12-10 — combined gocore runtime on device (spike P1)

Physical phone (Motorola Edge 60 Neo, arm64, home Wi-Fi in Europe), debug
package `ing.plexus.vpn.gocore` beside the production app.

- Self-test (libXray + vkturn shim + amneziawg-go v1.0.4 in one Go runtime):
  libXray reports 26.11.9, shim pool 2/2, AWG over shim -> VK TURN -> MSK
  :46001 -> production AWG -> ICMP 1.1.1.1: first reply 410 ms (incl.
  handshake), RTT 166/171 ms min/avg, 5/5. Note: the production Plexus VPN
  was active at that moment, so this self-test path also traversed the
  Reality tunnel; the emulator and desktop runs (no VPN) gave the same PASS.
- Reality regression: the gocore build connects (Xray 26.11.9 started,
  connect verification HTTPS 200/204).
- Throughput A/B, single HTTP flow from `speed.cloudflare.com`, MB moved in
  12 s, same spike app code (0.3.18 base), Finland exit:
  - official libXray.aar: 3 / 57 / 13 / 18 / 8
  - gocore runtime:       57 / 49 / 10 / 44
  - production app 0.3.24 (official runtime, newer app code): 80 / 80
  The runtime swap shows no regression; samples are very noisy. The gap to
  production comes with the 0.3.18-vs-0.3.24 app code difference (or
  timing), not with the runtime — to be re-checked once the gocore work is
  rebased onto current main.

## 2026-12-11 — unified xray-path desktop e2e (pre-merge, hand-minted peer)

Chain: xray 26.11.9 desktop binary (loopback socks inbound, official
routing rules shape) -> socks5 outbound -> awgmobile StartSocks (upstream
wireguard netstack, mtu 880) -> shim (2 streams, fresh VK credential) ->
VK TURN -> MSK forward :46001 -> production AWG -> NAT internet.

| check | result |
|---|---|
| xray routing: non-bypass fetch api.ipify.org | 2.29.27.127 (Finland exit — full chain) |
| xray routing: bypass-listed ifconfig.me | real home ip (direct — routing before encapsulation proven) |
| udp associate: dns query through xray socks udp -> upstream socks -> netstack -> tunnel | PASS (75-byte reply) |
| remote hostname resolution through tunnel | PASS (Finland exit) |
| throughput, single-flow 3MB cloudflare through the whole chain | 2.12 mbit/s in 11.3s (spike tunnel-mode measured 2.55 — double userspace hop within noise) |
| icmp selftest same chain | 5/5 replies, first reply incl. handshake 4313ms |

Operational notes: shim pool shows 1/2 in long-running instances but 2/2
on fresh starts (both streams on the same relay ip) — transient/vk-side,
rotation covers it; watch in soak. The awg handshake through the chain
completes (server-side transfer counters grow with real traffic). Test
peer ZJMG removed afterwards; MSK forward terminator untouched.
