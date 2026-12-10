# gocore — combined Go runtime (spike)

Only one Go runtime may live in the Android app process. `gocore` binds
libXray (xray-core), amneziawg-go and the vkturn shim with a single
`gomobile bind` into one `libgojni.so`. The `libXray` Java API is identical
to the official `XTLS/libXray` artifact, so `engines/xray` is unchanged.

## Pins

- libXray `v1.261109.0` = tag `v26.11.9`, commit `5a0f7d8d` (xray-core `676eaf66`)
- amneziawg-go `v1.0.4` — v1.0.3 drops obfuscated replies after a single
  IPC apply; v1.0.4 is verified against the production AWG server
- golang.org/x/mobile as pinned by libXray (`gomobile`/`gobind` installed
  at the same version)
- Go 1.27.5 (libXray requires >= 1.27.3), NDK 28.2.13676358
- No gvisor: `tun/netstack` is deliberately not imported (its gvisor pins do
  not build as plain modules); Android uses the VpnService TUN fd.

## Build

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
