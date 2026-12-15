# Plexus VPN client

Privacy-first Android VPN client of the Plexus family — Kotlin, Jetpack Compose,
a self-hosted update channel and a zero-telemetry posture. The repository is a
Compose Multiplatform monorepo: the Android app is the shipping product, while
the shared product core and the Windows shells keep the platform boundaries
ready for the desktop workstreams.

## What it does

- **Logical exits, not transport mechanics** — the user picks an exit geography
  (or lets the client choose); direct paths, country relays and the xhttp
  reserve of the same exit collapse into one row. Failover never silently
  changes the egress geography.
- **Direct-first connectivity** — a fresh network first tries the direct
  REALITY path to the exit; if it cannot connect or fails tunnel verification,
  the client automatically falls back through in-country relays to the
  Cloudflare-fronted reserve. Failure memory is per-network (hashed Wi-Fi
  SSID / operator, plus country): crossing a border resets to a fresh direct
  attempt, a network that never connects directly goes straight to a relay.
- **Decoy collapse** — alternative REALITY decoys (same edge, different SNI
  fronting) share one direct candidate slot: a TCP-level failure moves on to
  relays immediately, a verification failure retries once with the other
  decoy. Relay candidates are never crowded out of the failover window.
- **Passive liveness** — the tunnel monitor skips synthetic probes whenever
  real user traffic proves the tunnel alive, saving radio wakeups and metered
  bytes; idle tunnels keep their probes.
- **Honest speed measurement** — speedtest payloads stream from the
  first-party machine host (never a third-party speedtest network), the
  provider baseline is a direct comparison measurement to the same host, and
  endpoint ping is reported as TCP-connect RTT rather than fake ICMP.
- **Native account lifecycle** — in-app registration with ALTCHA proof-of-work
  solved on-device, live per-condition password-policy feedback and explicit
  Terms consent; sign-in via Google Credential Manager or email/password.
  Sessions persist as sliding bearer tokens that renew on use, so active
  users are never logged out by a fixed expiry wall.
- **Self-hosted updates** — the `full` flavor polls a size+SHA-256-verified
  manifest on the first-party hosts and installs exact ABI artifacts through
  the system installer, staged inside the app-private sandbox so verified
  bytes cannot be substituted before the installer reads them; the `play`
  flavor carries no update machinery at all.

## Modules

```text
shared/domain          pure product/control-plane models
shared/subscription    subscription parsing and validation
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

The normative module boundaries are enforced by `scripts/check_module_boundaries.py`;
the consumed design artifacts are protected by `scripts/check_design_drift.py`.

## Build and verify

Requirements: JDK 21, Android SDK with the API 37.1 minor platform. The Android
NDK is not required because the pinned libXray artifact is prebuilt.

```sh
./gradlew :androidApp:assembleFullDebug          # debug APK
./gradlew :androidApp:assembleFullRelease        # signed release APKs (ABI splits)
./gradlew :shared:config:jvmTest :shared:control:jvmTest :shared:subscription:jvmTest
./gradlew :androidApp:lintFullDebug
python scripts/check_module_boundaries.py
python scripts/check_design_drift.py
```

## Distribution

Production builds are published to the first-party download host family
(`api.plexus.ing`, mirrored by `ru.api.plexus.ing`) as per-ABI APK artifacts
plus a strict `latest.json` manifest; the in-app updater verifies byte size
and SHA-256 before handing the artifact to the system installer.

## Privacy posture

No analytics, crash-reporting SaaS or advertising SDKs — enforced by
`scripts/check_zero_telemetry.py`. Diagnostics are local-only and must never
contain credential material, subscription URLs, endpoint secrets or user
traffic metadata. Session cookies, bearer tokens and subscription snapshots are
credential material and live exclusively in Android-Keystore-backed encrypted
stores.

The single deliberate exception is the strictly opt-in (default-off)
availability statistics toggle: coarse first-party cohort reports — carrier
group, network type, route class, connect/verify outcome — that power the
public "which carriers does the VPN work on" matrix. They carry no account,
device, endpoint or network identifiers; revoking the toggle deletes every
queued report on the device. Details are disclosed in the toggle copy itself
and in the service privacy policy.

## License

GPL-3.0-only — see [LICENSE](LICENSE). Bundled third-party components keep
their own licenses: libXray/xray-core is MPL-2.0 (xtls).
