# vkturnharvest

Standalone Android VK WorkSpace TURN credential harvesters. The module is
intentionally **not wired into the Plexus VPN app**. It provides an HTTP-only
harvester, a browser-shaped WebView harvester, a fallback composite and a small
in-memory cache so a future transport owner can choose one integration point.

## Public API

```kotlin
val harvester: VkTurnHarvester = FallbackVkTurnHarvester(
    primary = HttpVkTurnHarvester(),
    fallback = WebViewVkTurnHarvester(),
)
val cache = VkTurnCredentialCache(harvester)
val outcome = cache.credential(context, timeoutMs = 30_000)
when (outcome) {
    is HarvestOutcome.Success -> {
        val credential = outcome.credential
        // credential.urls / username / credential / expiresAtEpochSec
    }
    is HarvestOutcome.Failure.AntiBot -> Unit
    is HarvestOutcome.Failure.ChainBroken -> Unit
    is HarvestOutcome.Failure.Network -> Unit
    is HarvestOutcome.Failure.Timeout -> Unit
}
```

## HTTP harvester

`HttpVkTurnHarvester` replays the documented five-request chain directly over
HTTPS: guest authorization, WIM session start, okcalls authorization,
anonymous login and conversation creation. It uses strict platform TLS, does
not follow redirects, accepts only `calls.okcdn.ru` or a subdomain of
`okcdn.ru` as the API server returned by okcalls, and sends no request to a
rejected API server. `UrlConnectionHarvestTransport` exposes its connection
factory so the VPN service can later pass `Network::openConnection` and keep
harvests outside the tunnel.

## Fallback policy

`FallbackVkTurnHarvester` is intended to wire the HTTP harvester as primary
and the WebView harvester as fallback. Only `AntiBot` and `ChainBroken`
outcomes invoke the fallback, using the remaining time budget. `Network` and
`Timeout` outcomes are returned directly because browser automation does not
repair dead connectivity.

## Credential cache

`VkTurnCredentialCache` serializes concurrent harvests, reuses unexpired
credentials for a bounded refresh window, backs off after failures (longer
after anti-bot challenges) and can invalidate a credential after a TURN
allocation failure. Credentials remain in memory only and are never persisted.
`toShimCredentialJson()` converts a credential to the small JSON shape used by
the local TURN shim interface.

## How the WebView harvester works

WebView work is marshalled to the main thread internally. Calls are
process-wide serialized because all instances share the isolated WebView data
directory.

1. Creates an offscreen 1x1 WebView with JavaScript and DOM storage enabled.
2. Isolates WebView data on API 28+ with the process-wide data-directory suffix
   `vkturnharvest`. On API 26/27 Android does not expose that isolation API;
   cookies and WebStorage are still cleared before and after every harvest.
3. Loads the genuine `https://myteam.mail.ru/webim/vkcalls.html?saas=1` webapp
   shell, so the requests are made from a real browser WebView environment.
4. Injects a document-start fetch/XHR mirror where supported by the installed
   WebView (with an `onPageStarted` fallback on older WebView builds).
5. Executes the recon-documented guest chain inside the page context:
   `rapi/auth/guest` → `wim/aim/startSession` →
   `rapi/okcalls/getAuthToken` → `auth.anonymLogin` →
   `vchat.startConversation(createJoinLink=true)`.
6. Parses the `turn_server` object out of the mirrored response and destroys the
   WebView in `finally` on every outcome.

The module never logs TURN URLs, usernames, credentials, tokens, cookies or
response bodies. Failure details deliberately use stage names, status classes,
response lengths and stable error classifications only.

## Integration checklist for the future app wiring step

- Add `implementation(project(":vkturnharvest"))` only in the component that
  owns the future credential fallback policy; do not expose the module to UI.
- The host app must already hold `android.permission.INTERNET`; this library
  deliberately declares no new permissions.
- Initialize no other WebView in the process before the first harvest. Android
  allows `WebView.setDataDirectorySuffix` only before the first WebView/Cookie
  use in that process. If another WebView was already initialized, harvest
  fails closed with `ChainBroken("webview-init", "isolated-datadir-unavailable")`.
- Treat the returned object as credential material: keep it in memory, never log
  it, and hand it only to the transport component that needs it.
- Plan transport-side validation: a harvest success proves API shape only;
  the TURN credential still needs an allocation probe before use.
- If `Failure.AntiBot` appears, disable automatic retries and surface the
  future interactive/user-visible fallback instead of amplifying the challenge.

## Validation harness

The committed instrumentation test performs two live harvests on an emulator or
device, verifies that the second run does not depend on retained cookie state,
and writes a local result JSON for the TURN-allocation validator:

```sh
./gradlew :vkturnharvest:connectedDebugAndroidTest
adb -s <device> shell run-as ing.plexus.vpn.vkturnharvest.test \
  cat files/vkturn-harvest-result.json > /path/to/vkturn-webview-cred.json
```

Depending on the device image, `run-as` may not be available for a test APK.
The fallback is `adb exec-out run-as ...` on debuggable images or reading the
file through a rooted emulator shell. Treat the pulled JSON as credential
material, use it only for the local `engines/turnvk` `alloctest`, then delete it
from both the workstation and device. Do not paste it into logs, tickets or
chat.

Example validator shape (from the repository root, with the Go toolchain used
by `engines/turnvk`):

```sh
cd engines/turnvk
go run ./cmd/alloctest /path/to/vkturn-webview-cred.json
```

The exact JSON file produced by the instrumentation harness stores both runs;
select one object's `credential` fields into the small `{urls, username,
credential}` shape expected by `alloctest` without printing those values.

## Anti-bot tripwires to monitor

- captcha/challenge elements in the loaded webapp DOM;
- captcha/challenge markers in `auth/guest`, WIM or okcdn responses;
- new non-20000 workspace status envelopes or okcdn `error_code` values;
- CORS rejection of the real webapp origin;
- `getAuthToken` returning an API server outside `*.okcdn.ru`;
- disappearance or rename of `turn_server` in `startConversation` answers;
- a sudden move from creation-answer credentials to join-only credentials.

Any of these should surface as `AntiBot` or `ChainBroken`, not as a retry storm.
