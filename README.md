# Plexus VPN client

Cross-platform privacy-first Plexus VPN client monorepo. The first scaffold targets Android while keeping the shared product core and platform boundaries ready for the Windows workstreams.

## Modules

```text
shared/domain          pure product/control-plane models
shared/subscription    subscription parsing and validation skeleton
shared/api             Plexus backend client boundary
shared/control         connection state machine and transport-engine contract
shared/config          profile -> engine configuration compiler
shared/ui              Compose Multiplatform product UI
design                 consumed generated artifacts from plexus-design
androidApp             Android application and VpnService integration
engines/xray           xray-core engine adapter
engines/awg            AmneziaWG adapter shell
platform-drivers       platform capability/adapter contracts
tunnel-contract        versioned UI <-> tunnel service contract
windowsApp             unprivileged Windows UI shell
windowsService         privileged Windows service shell
```

## Build

Requirements: JDK 21, Android SDK with the API 37.1 minor platform. The Android NDK is not required for the scaffold because the pinned libXray artifact is prebuilt.

```sh
./gradlew :androidApp:assembleDebug
```

## Privacy posture

No analytics or telemetry dependencies are permitted. Diagnostics are local-only and must never contain credential material, subscription URLs, endpoint secrets or user traffic metadata.

## License

GPL-3.0-only — see [LICENSE](LICENSE). Bundled third-party components keep
their own licenses: libXray/xray-core is MPL-2.0 (xtls).
