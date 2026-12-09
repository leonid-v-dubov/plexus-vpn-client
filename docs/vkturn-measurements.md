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

## Remaining gate unknowns

1. Credential TTL: predicted 8h analytically; recorder confirms empirically
   (runs until ~18:24 UTC).
2. Allocation survival under pion refresh: soak running since 08:37 UTC
   (90 min, rebind 3h). One early probe loss at minute 2, stable afterwards
   as of minute 8.
3. Three-stream scaling: measurement in progress.
4. End-state whitelist survival: no `turns:`/TLS endpoint has been observed;
   if UDP to the VK relay fleet is filtered, this transport class dies.
5. Join-link credential minting remains unsolved (`join_link.decode_error`);
   creation-answer harvesting is enough for measurements but is not the
   stealthiest production shape.
