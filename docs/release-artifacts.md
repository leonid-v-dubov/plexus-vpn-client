# Release artifact layout (direct distribution)

The `full` flavor is the direct-distribution channel: signed APKs are built
locally and uploaded to the website (vpn.plexus.ing) out-of-band — they are
never committed to git. The `play` flavor ships as an AAB to Google Play,
which performs its own ABI delivery, so the split configuration below only
matters for `full`.

## What a release build produces

`./gradlew :androidApp:assembleFullRelease` writes to
`androidApp/build/outputs/apk/full/release/`:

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
update flow (when it lands) picks artifacts by exact ABI anyway.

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
    "arm64-v8a": { "file": "plexus-vpn-0.2.0-full-arm64-v8a.apk", "sha256": "..." },
    "armeabi-v7a": { "file": "plexus-vpn-0.2.0-full-armeabi-v7a.apk", "sha256": "..." },
    "x86_64": { "file": "plexus-vpn-0.2.0-full-x86_64.apk", "sha256": "..." },
    "universal": { "file": "plexus-vpn-0.2.0-full-universal.apk", "sha256": "..." }
  }
}
```

`sha256sum` is computed at upload time on the exact bytes being served.
The APK files themselves live outside any git repository (see the landing
runbook in the `mind` repository for the serving layout).
