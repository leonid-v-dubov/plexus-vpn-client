# plexus-vpn-client

Compose Multiplatform Plexus VPN client monorepo. The normative module
architecture lives in `C:/projects/plexus-vpn-project/module-architecture.md`;
do not erode those boundaries inside this repository.

## Commands

- `./gradlew :androidApp:assembleDebug` — Android debug APK
- `./gradlew :shared:config:jvmTest :shared:control:jvmTest :shared:subscription:jvmTest` — shared JVM tests
- `./gradlew :androidApp:lintDebug` — Android lint
- `python scripts/check_module_boundaries.py` — frozen module boundary scan
- `python scripts/check_design_drift.py` — consumed design artifact integrity check
- `python scripts/check_zero_telemetry.py <dependency-report>` — zero-telemetry dependency scan

## Android subscription flow

- Subscription URLs, endpoint UUIDs and cached transport parameters are credential
  material. Only `EncryptedSubscriptionStore` may persist subscription snapshots;
  it uses a non-exportable Android Keystore AES-GCM key with randomized encryption.
  Never write these values to plaintext files, logs or diagnostics.
- Subscription fetches must keep strict platform TLS validation and must not follow
  redirects. The legacy `Accept: text/plain, */*` header is deliberate: invalid
  tokens otherwise negotiate an empty 500 instead of the intended 404.
- Connect uses the persisted selected `Endpoint` through `XrayConfigCompiler`;
  never reintroduce positional subscription indexing as route selection.
- Subscription add/replace/delete management lives on the Settings subscription
  page. The main connect page only exposes subscription refresh and a no-profile
  entry point into Settings. Deleting the local subscription stops an active
  tunnel; replacing it while connected reconnects so the active tunnel matches
  the stored profile.
- Every xray config passed to the engine must keep the defensive log normalization
  (`logLevel`, `access:none`, `dnsLog:false`).

## Rules

- English only in code, comments, docs, commits and PR text.
- No analytics, telemetry, crash-reporting SaaS or advertising SDKs.
- Never commit credentials, subscription tokens, peer configs or private keys.
- `design/` is a copied generated artifact tree from `plexus-design`; never hand-edit it.
- Feature branches -> PR -> squash merge; never commit directly to `main`.
