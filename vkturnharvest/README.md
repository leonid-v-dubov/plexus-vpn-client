# vkturnharvest

Standalone, pluggable Android WebView harvester for VK WorkSpace TURN
credentials. The module is intentionally **not wired into the Plexus VPN app**.
It exists so the automated HTTP-only harvest chain has a browser-shaped fallback
ready to integrate if VK starts challenging the plain API replay.

## Public API

```kotlin
val harvester: VkTurnHarvester = WebViewVkTurnHarvester()
val outcome = harvester.harvest(context, timeoutMs = 30_000)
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

`harvest()` is a coroutine and may be called from any dispatcher. WebView work
is marshalled to the main thread internally. Calls are process-wide serialized
because all instances share the isolated WebView data directory.

## How it works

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
