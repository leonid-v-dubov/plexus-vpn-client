# turnvk Phase 1 prototype

`turnvk` is a standalone clean-room Go prototype for moving UDP datagrams
through a WebRTC-shaped TURN path. It is intentionally a separate Go module:
nothing here is linked into the Android app or the existing gomobile runtime
yet.

The current terminator is a UDP proxy/echo harness, not a production VPN
server. The intended Phase 1 shape is:

```text
local UDP datagram
  -> turnvk-client UDP listener
  -> pooled TURN allocations
  -> ChannelData plus DTLS/SRTP-shaped media payloads
  -> TURN relay
  -> turnvk-server UDP proxy
  -> fixed upstream UDP peer (for example an AWG endpoint)
```

## Deliberate interoperability boundary

This is not a byte-compatible csqtt/WDTT implementation. Those projects are
behavioral references only. In particular, this prototype uses standard
pion DTLS-SRTP key export (`EXTRACTOR-dtls_srtp`) and RFC 3711 SRTP rather
than the custom csqtt cipher construction. RTP headers are shaped to look
like WebRTC media, but the payload framing is our own small control/data
format.

Other deliberate Phase 1 deviations:

- pion/turn performs ChannelBind lazily inside the first peer `WriteTo`;
  its binding allocator starts at channel `0x4000`. There is no exported
  imperative bind API in `pion/turn/v5`.
- Streams are proactively closed and reallocated after 175 seconds plus a
  deterministic per-stream stagger. This is a conservative rebind ladder
  until live VK measurements establish actual permission/channel lifetimes.
- DTLS uses ephemeral self-signed certificates without PKI validation, in
  the WebRTC style. Trust is established by mutual HELLO/ACK proofs keyed
  with the terminator secret and bound to the exact DTLS association through
  the RFC 5705 exporter. This is not a substitute for a production credential
  design, but it prevents a passive or relay-only attacker from completing
  the application handshake without the secret.
- The terminator has no TUN device, NAT, conntrack or multi-client routing.
  It either echoes plaintext data (measurement mode) or forwards each media
  session to one fixed upstream UDP socket (`-forward`).
- There is no credential harvester, no VK API automation and no Android
  integration.

## Build and test

```powershell
cd engines/turnvk
go test ./...
go vet ./...
go build ./cmd/turnvk-client ./cmd/turnvk-server ./cmd/turnvk-probe ./cmd/turnvk-downprobe ./cmd/turnvk-soak
```

Race detector on this Windows host: a portable MinGW-w64 gcc lives at
`C:\tools\winlibs\mingw64\bin\gcc.exe` (winlibs 16.2.0 ucrt, installed
2026-12-09, not on PATH):

```powershell
$env:CGO_ENABLED=1; $env:CC="C:\tools\winlibs\mingw64\bin\gcc.exe"
go test -race ./...
```

The integration test starts a loopback pion TURN server, terminator, client
shim and upstream UDP echo endpoint. It verifies small datagrams,
fragmented 2500-byte datagrams and probe echoes over the full
TURN/DTLS/SRTP path.

## Local loopback harness

Terminal 1 — embedded TURN plus terminator:

```powershell
go run ./cmd/turnvk-server `
  -listen 127.0.0.1:46000 `
  -secret local-terminator-secret `
  -embedded-turn 127.0.0.1:3478 `
  -turn-user turnvk `
  -turn-pass local-turn-password
```

Terminal 2 — client shim:

```powershell
go run ./cmd/turnvk-client `
  -turn 127.0.0.1:3478 `
  -user turnvk `
  -pass local-turn-password `
  -secret local-terminator-secret `
  -peer 127.0.0.1:46000 `
  -listen 127.0.0.1:11888 `
  -streams 2
```

Then send UDP datagrams to `127.0.0.1:11888`. Without `-forward`, the
terminator echoes data payloads back. Add `-forward 127.0.0.1:51820` to the
server command to proxy plaintext datagrams to an upstream UDP service.

## Probe/measurement mode

`turnvk-probe` establishes one media stream and sends pipelined probe frames
through the same encrypted media path:

```powershell
go run ./cmd/turnvk-probe `
  -turn <turn-host:port> `
  -user <turn-username> `
  -pass <turn-credential> `
  -secret <terminator-secret> `
  -peer <terminator-ip:46000> `
  -count 64 -size 256 -interval 5ms -window 32
```

For TURN over TCP/TLS, add `-turn-tls`. The probe reports loss, RTT and an
echo-rate estimate. The window caps probe echoes in flight: at the default
16 the measurement is RTT-bound, so capacity probing uses larger windows
(32-128) and 1000-byte payloads. The echo rate remains a lower-bound
measurement of the media path, not a clean one-way capacity measurement;
sustained bandwidth still needs a dedicated test matrix against a throwaway
VPS.

`turnvk-downprobe` measures downstream-only payload goodput instead: after
the mutually authenticated media session is established, it asks the
terminator to generate a bounded sequence of 18-1000 byte payloads and
counts what arrives. The terminator caps requests at 20000 payloads, a
100 ms interval and two minutes of requested stream duration.

```powershell
go run ./cmd/turnvk-downprobe `
  -turn <turn-host:port> `
  -user <turn-username> `
  -pass <turn-credential> `
  -secret <terminator-secret> `
  -peer <terminator-ip:46000> `
  -count 6000 -size 1000 -interval 1ms
```

The reported `downstream_mbps` is application payload goodput, excluding
RTP/SRTP/TURN and IP overhead. Loss is downstream sequence loss after the
control request was accepted; clock skew is deliberately not used for
one-way latency.

All measurement binaries accept `-turn-tcp` / `-turn-tls` /
`-turn-sni <name>` to select the TURN control transport (UDP default, plain
TCP fallback, TLS fallback) and `-cred <file>` / `-secret-file <path>` so
credential material never appears in process command lines. VK relays
multiplex UDP+TCP+TLS on the same port 19302 — see
`../../docs/vkturn-measurements.md`.

`turnvk-soak` keeps one media stream open and sends small probe frames at a
slow cadence. Set `-rebind` high (for example `2h`) when measuring native
TURN allocation survival; the default client rebind ladder would otherwise
replace the allocation after 175 seconds and measure the rebind logic rather
than VK behavior.

```powershell
go run ./cmd/turnvk-soak `
  -turn <turn-host:port> `
  -user <turn-username> `
  -pass <turn-credential> `
  -secret <terminator-secret> `
  -peer <terminator-ip:46000> `
  -duration 2h -interval 30s -rebind 3h
```

## VK credential measurement notes

Manual credential injection is intentionally flag-based. Do not paste VK
credentials into source, tests, docs or committed files. Runtime logs record
stream lifecycle, allocation error classes and rebinding events so credential
TTL/quota behavior can be measured without logging payload contents.

Relevant error classes are surfaced in client logs:

- `401/438`: nonce or credential validity path;
- `441`: credential invalid;
- `486`: allocation quota / credential rotation signal;
- `400/437`: allocation state mismatch, reallocate;
- `508`: relay capacity/allocation failure.

The VK measurement matrix remains gated on the manual browser/devtools
credential observation and a throwaway foreign VPS decision.
