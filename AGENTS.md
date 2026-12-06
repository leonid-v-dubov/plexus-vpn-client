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

- First-run sign-in lives in `androidApp/auth`: Google Credential Manager plus
  email/password against the same-origin `vpn.*`/`ru.vpn.*` auth rows, then the
  server-side `/api/vpn/provision` bootstrap. The UI must require explicit Terms
  acceptance before either path because provisioning sends `{"aup":true}` as
  abuse-handling evidence. Session cookies are credential material: only
  `EncryptedAuthStore` may persist them, with the same Android Keystore AES-GCM
  discipline as subscription snapshots. A total tunnel failure triggers the
  rate-limited subscription refresh loop in `MainActivity` because throttle-lane
  changes invalidate cached endpoint ports.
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

## Direct-update channel

- Only the `full` flavor may self-update. It polls `/downloads/latest.json` on
  the DNS-only machine hosts (`api.plexus.ing`, then `ru.api.plexus.ing`),
  validates the strict manifest schema, downloads the exact ABI artifact with
  Android `DownloadManager`, verifies byte size plus SHA-256 and only then
  opens the system installer through the full-only `FileProvider`.
- The `play` flavor must never gain the update check, `REQUEST_INSTALL_PACKAGES`
  or the update provider; store distribution owns updates there.

## Rules

- English only in code, comments, docs, commits and PR text.
- No analytics, telemetry, crash-reporting SaaS or advertising SDKs.
- Never commit credentials, subscription tokens, peer configs or private keys.
- `design/` is a copied generated artifact tree from `plexus-design`; never hand-edit it.
- Feature branches -> PR -> squash merge; never commit directly to `main`.
