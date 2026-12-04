# xray engine adapter

xray-core is the generation-1 universal engine for the current Plexus production routes because it covers VLESS+Reality and VLESS+XHTTP without a fork.

## Binary provenance

`libs/libXray.aar` is the official `XTLS/libXray` Android artifact from release `v26.11.9`, extracted from `libxray-android.zip` and pinned by SHA-256 in `libs/UPSTREAM.json`.

- libXray wrapper license: MIT (`licenses/LIBXRAY-MIT.txt`)
- xray-core license: MPL-2.0
- No GPL-licensed sing-box artifact is linked.

Only one Go runtime may be loaded in a process. This adapter is therefore the sole Go runtime in the Android app process; a future AWG integration must not load an independently built gomobile runtime beside it.

## Android tunnel model

The adapter uses xray-core's native `tun` inbound. Android `VpnService` owns interface creation and passes the TUN file descriptor through the Xray config root `env` value `xray.tun.fd`. No tun2socks hop or extra Go runtime is used. Outbound xray sockets are protected through libXray's Android dialer controller so they cannot loop back into the VPN interface.
