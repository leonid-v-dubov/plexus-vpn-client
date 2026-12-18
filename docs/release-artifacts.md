# Release artifact layout (direct distribution)

The `full` flavor is the direct-distribution channel: unsigned APKs are built
by the manual `release` GitHub workflow, signed locally with the offline-held
upload key and uploaded to the website (vpn.plexus.ing) out-of-band — they are
never committed to git. The `play` flavor ships as an AAB to Google Play,
which performs its own ABI delivery, so the split configuration below only
matters for `full`.

## CI release build (canonical path)

Trigger the `release` workflow manually (`gh workflow run release.yml` or the
Actions UI). It produces one `release-apks-unsigned` artifact bundle:

- the four per-abi APKs below, built **against a CI-reproduced engine blob** —
  the workflow rebuilds `libXray.aar` from pristine xray-core v26.11.9 plus
  the in-repo TLS sniff patch on every run and compares the hash against
  `engines/xray/libs/UPSTREAM.json`. A match independently confirms the
  committed blob's provenance; a mismatch means toolchain drift, and the
  CI-built engine (transparent by construction) is authoritative. The verdict
  is recorded in `build-manifest.json` — inspect it before publishing.
- `SHA256SUMS.txt` and `build-manifest.json`. The manifest records the engine
  hash/match verdict and whether the vkturn harvester was included. The
  harvester requires the `VKTURN_DEPLOY_KEY` repository secret (the private
  half of the read-only deploy key registered on the private companion repo);
  without it the manifest says `vkturnAar: absent` and the artifacts **must
  not** be published as production releases.

Local builds remain possible exactly as before (the gradle invocation is
unchanged); the CI path exists so the published bytes carry transparent,
independently auditable provenance.

## Signing and publishing

The CI artifacts are unsigned because the upload signing key never leaves
offline owner custody. After downloading and verifying the bundle:

1. Verify the APK hashes against `SHA256SUMS.txt` and inspect
   `build-manifest.json` (engine verdict, vkturn presence).
2. Sign each APK locally (keystore parameters live in the owner's private
   notes, never in git):

   ```
   apksigner sign --ks <keystore> --ks-key-alias <alias>      --out plexus-vpn-<version>-full-<abi>.apk      androidApp-full-<abi>-release-unsigned.apk
   ```

   (AGP zipaligns release APKs even when unsigned, so plain `apksigner sign`
   is sufficient.) Alternatively a local `./gradlew assembleFullRelease` with
   the `upload*` gradle properties set still produces signed APKs directly.
3. Rename to the immutable versioned scheme below if not already named so,
   and follow the website publish runbook — the manifest signer there hashes
   the *signed* files.

## What a release build produces

`./gradlew :androidApp:assembleFullRelease` writes to
`androidApp/build/outputs/apk/full/release/` (CI-built files carry the
`-unsigned` suffix because no signing config is present there):

| File | Audience |
| --- | --- |
| `androidApp-full-arm64-v8a-release.apk` | default download — virtually every modern Android device (2018+) |
| `androidApp-full-armeabi-v7a-release.apk` | legacy 32-bit-only devices |
| `androidApp-full-x86_64-release.apk` | emulators, ChromeOS, x86 tablets |
| `androidApp-full-universal-release.apk` | fallback for exotic devices and for users unsure what to pick |

Sizes drift with every release and are therefore not part of this contract;
measure at build time (the 0.1.x line measured roughly 42/41/44 MB per-abi
versus 141 MB universal). The download page should read byte sizes and
checksums from the published files themselves, never from documentation.

x86 (32-bit) is intentionally not produced: emulators and ChromeOS devices
all run x86_64.

Each APK carries `versionName` with the `-full` suffix and the shared
`versionCode`. ABI splits do not get distinct version codes: direct
distribution has no store-side upgrade ordering across ABIs, and the in-app
updater picks artifacts by exact ABI in `Build.SUPPORTED_ABIS` preference
order, falling back to `universal` when nothing matches.

## In-app direct updates

Only the `full` flavor polls updates. At startup it GETs
`https://api.plexus.ing/downloads/latest.json` (falling back to
`https://ru.api.plexus.ing/downloads/latest.json`) with redirects disabled.
The `play` flavor never enables this flow and does not carry the install
permission or update `FileProvider` entries.

The manifest parser is strict because the file steers a binary install:
`version` and positive `versionCode` are required, artifact file names must
be bare versioned file names matching the published `-full-*.apk` shape;
every artifact must carry a 64-hex `sha256` and a positive `sizeBytes`.
Unknown extra fields are ignored so the manifest can grow without breaking older clients.

When `versionCode` is newer than the installed build the main page shows an
update card. A user-started download runs in the full-flavor foreground
update-download service so large artifacts can continue after the activity is
closed. The service fetches disjoint HTTP byte ranges in parallel (normally
four chunks), using HTTP/1.1 deliberately so the streams cannot be multiplexed
back onto one TCP congestion window, writes resumable chunk files under the
app-specific external download directory and assembles them atomically. The
user-initiated transfer also holds a bounded partial wake lock because a
foreground service alone does not keep the CPU running with the screen off.
While a verified tunnel is connected or degraded it prefers the direct `api` edge
host for artifact bytes even if the mirror won the manifest hedge; outside a
verified tunnel the manifest winner is tried first, with the other first-party
host as the retry fallback. After assembly the client checks exact byte size
and SHA-256 before enabling installation. The install action uses the
full-flavor-only `FileProvider` and first sends the user to Android's
unknown-apps permission screen when required. A stored interrupted download is
resumed/reconciled on the next launch; a failed or corrupted download can be
retried explicitly and never installs. Legacy downloads enqueued through the
platform `DownloadManager` by older clients are only reconciled during upgrade:
an already completed file may still be verified, while unfinished or
unrecoverable rows are discarded.

## Play Protect interstitial (expected, not an incident)

Sideloaded installs and updates of the `full` flavor pass Google Play Protect
scanning. Since 0.3.29 the capability profile — `BIND_VPN_SERVICE` capture,
`REQUEST_INSTALL_PACKAGES` self-update and `RECEIVE_BOOT_COMPLETED`
persistence — completes the capability triangle that Play Protect heuristics
score as stalkerware-shaped, and every fresh release binary restarts at zero
reputation. Expect the bypassable "potentially harmful app" interstitial on
essentially every install or update of a fresh build; this is the steady
state of the direct-distribution channel, not a regression of a specific
release. The bypass is safe because the updater verifies SHA-256 against
`latest.json` before the installer ever runs. Do not "fix" this by removing
capabilities — they are the restore feature and the updater. Re-evaluate only
if the distribution strategy itself changes (e.g. Play channel).

## Publishing contract for the website

The download page must default to `arm64-v8a` — browser JS cannot detect the
device ABI reliably, and arm64 covers the overwhelming majority of devices;
a wrong pick fails installation harmlessly (`INSTALL_FAILED_NO_MATCHING_ABIS`)
and the user falls back to the universal APK.

Recommended publishing scheme on the host:

- immutable versioned file names, e.g.
  `plexus-vpn-0.2.0-full-arm64-v8a.apk` (rename at upload time);
- a small `latest.json` manifest next to them so the landing does not need
  HTML edits per release:

```json
{
  "version": "0.2.0",
  "versionCode": 3,
  "publishedAt": "2026-12-05",
  "artifacts": {
    "arm64-v8a": { "file": "plexus-vpn-0.2.0-full-arm64-v8a.apk", "sha256": "...", "sizeBytes": 44100000 },
    "armeabi-v7a": { "file": "plexus-vpn-0.2.0-full-armeabi-v7a.apk", "sha256": "...", "sizeBytes": 43400000 },
    "x86_64": { "file": "plexus-vpn-0.2.0-full-x86_64.apk", "sha256": "...", "sizeBytes": 46500000 },
    "universal": { "file": "plexus-vpn-0.2.0-full-universal.apk", "sha256": "...", "sizeBytes": 148000000 }
  }
}
```

`sha256sum` and the exact byte size are computed at upload time on the exact
bytes being served. The APK files themselves live outside any git repository
(see the landing runbook in the `mind` repository for the serving layout).

## Release update discovery

Devices discover new versions without any push channel: the update manifest
is polled by the client itself — on app open, on manual version tap, and from
the service loop while a tunnel session runs, all rate-limited. There is no
server-side release fan-out and no device enrollment anywhere: publication
ends at uploading the versioned APKs plus the signed `latest.json` to the
download hosts.
