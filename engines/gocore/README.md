# gocore — combined Go runtime (spike)

Only one Go runtime may live in the Android app process. `gocore` binds
libXray (xray-core), amneziawg-go and the vkturn shim with a single
`gomobile bind` into one `libgojni.so`. The `libXray` Java API is identical
to the official `XTLS/libXray` artifact, so `engines/xray` is unchanged.

## Pins

- libXray `v1.261109.0` = tag `v26.11.9`, commit `5a0f7d8d` (xray-core `676eaf66`),
  but xray-core itself is `replace`d with pristine `v26.11.9` plus
  `engines/xray/patches/tls-sniff-multirecord.patch` — the same TLS ClientHello
  reassembly fix the rebuilt official artifact carries, so fragmented
  post-quantum ClientHellos sniff correctly in the combined runtime too.
  Run `python provision-xray.py` once before building or testing this module;
  it downloads the pristine tree, applies the patch and fetches the upstream
  PR verification tests into the gitignored `build/xray-patched`.
- amneziawg-go `v1.0.4` — v1.0.3 drops obfuscated replies after a single
  IPC apply; v1.0.4 is verified against the production AWG server
- golang.org/x/mobile as pinned by libXray (`gomobile`/`gobind` installed
  at the same version)
- Go 1.27.5 (libXray requires >= 1.27.3), NDK 28.2.13676358
- gvisor is `replace`d down to `v0.0.0-20250503011706-39ed1f5ac29c`: the
  pseudo-versions required by libXray/amneziawg-go do not build as plain
  modules (e.g. a misplaced `bridge_test.go` in `pkg/tcpip/stack`). The
  AWG socks mode uses upstream `golang.zx2c4.com/wireguard/tun/netstack`
  (already in the graph via xray's wireguard outbound), whose copy
  compiles against that pin unchanged — the amneziawg-go fork's copy does
  not (`pkt.IsNil` exists in no module-visible gvisor). Nothing else in
  the build imports gvisor, so the replace is risk-free for libXray.
- The VpnService TUN fd remains the primary path (`startTunnel`); the
  netstack powers only the loopback socks5 mode (`startSocks`).

## Build

Provision the patched xray-core tree first (idempotent, one-time per
checkout): `python provision-xray.py`. Then:

```sh
GOTOOLCHAIN=local gomobile bind -target android/arm64,android/amd64 -androidapi 26 -trimpath \
  -ldflags='-checklinkname=0 -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,--pack-dyn-relocs=android' \
  -o build/gocore.aar \
  github.com/xtls/libxray \
  github.com/leonid-v-dubov/plexus-vpn-client/engines/gocore/awgmobile \
  github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/mobile
```

Use it in the app with
`./gradlew :androidApp:assembleFullDebug -Pplexus.gocoreAar=<abs path>/build/gocore.aar`.
Without the property the official `libXray.aar` is used.

## Self-test

`cmd/gocore-selftest` (desktop) and the debug-only
`GocoreSelfTestActivity` make the same calls: start the shim, bring AWG up on
an in-memory TUN through it, ICMP-ping a target. Configs are JSON files kept
outside the repository; the AWG endpoint placeholder `__SHIM_ENDPOINT__` is
replaced with the live shim port.

## Mobile API

- `turnvkmobile.Start(configJSON, SocketProtector, CredentialSource, EventListener)`
  starts the shim on `127.0.0.1:<LocalPort()>`. Every socket that leaves the
  device (TURN base connection over UDP, TCP or TLS) is handed to
  `SocketProtector.protect(fd)` before use; a refusal aborts that attempt.
  `CredentialSource.credentials()` returns harvest JSON
  (`{"username","credential"}`) for every allocation and rotation.
  `EventListener.onEvent(kind, slot, generation, established, total)` gets
  `established` / `died` / `rotated` / `rotation_failed`. Any callback may
  be null; `startShim(json)` is the callback-free self-test variant.
- `awgmobile.startTunnel(tunFd, configJSON, SocketProtector)` runs AWG on a
  detached VpnService descriptor. The protector may be null only for a
  loopback endpoint (the shim). `rebind()` recreates and re-protects the UDP
  sockets after a network change; `stats()` returns
  `{"rx_bytes","tx_bytes","last_handshake_sec"}` and never key material.
- `awgmobile.startSocks(configJSON, SocketProtector)` runs AWG on a
  gvisor-netstack channel TUN and serves auth-less socks5 on
  `127.0.0.1:<SocksHandle.getPort()>` — the egress for xray's socks5
  outbound in vkturn mode. CONNECT egresses TCP, UDP ASSOCIATE egresses
  UDP and domain targets resolve via UDP/53 to `dns_resolver` in the
  config (default `1.1.1.1`) inside the tunnel. Loopback binding is the
  security invariant. `rebind()`, `stats()` and `stop()` mirror the tunnel
  handle; protector discipline is identical. IPv4 only: ATYP=0x04 and v6
  tunnel addresses are rejected.
