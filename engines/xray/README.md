# xray engine adapter

xray-core is the generation-1 universal engine for the current Plexus production routes because it covers VLESS+Reality and VLESS+XHTTP without a fork.

## Binary provenance

`libs/libXray.aar` is currently a local rebuild of the `XTLS/libXray` `v26.11.9` wrapper against pristine xray-core `v26.11.9` plus the TLS ClientHello reassembly patch in `patches/` — the upstream release cannot sniff post-quantum ClientHellos split across TCP reads (XTLS/Xray-core#7286/#7540), which silently broke domain bypass routing for Chrome traffic. Provenance, hashes and reproduction steps are pinned in `libs/UPSTREAM.json` and `patches/BUILD.md`; return to the official artifact once an upstream release contains both fixes.

- libXray wrapper license: MIT (`licenses/LIBXRAY-MIT.txt`)
- xray-core license: MPL-2.0
- No GPL-licensed sing-box artifact is linked.

Only one Go runtime may be loaded in a process. This adapter is therefore the sole Go runtime in the Android app process; a future AWG integration must not load an independently built gomobile runtime beside it.

## Android tunnel model

The adapter uses xray-core's native `tun` inbound. Android `VpnService` owns interface creation and passes the TUN file descriptor through the Xray config root `env` value `xray.tun.fd`. No tun2socks hop or extra Go runtime is used. Outbound xray sockets are protected through libXray's Android dialer controller so they cannot loop back into the VPN interface.

Android per-app exclusion only changes the app's default network; it does not prevent a hostile or bundled probing library from explicitly binding a socket to the TUN interface. The adapter therefore registers libXray's Android connection-owner callback, and the generated Android config keeps sniffing in `routeOnly` mode and routes `INVALID_UID` (`-1`) to a blackhole before every bypass or proxy rule. That first rule is part of the split-tunnel security boundary: it stops excluded apps and other Android users from forcing traffic into the tunnel just to learn the exit IP, and it must not be reordered behind domain or IP bypass rules.
