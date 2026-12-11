# TZ: WebView VK-TURN credential harvester (pluggable library)

Implementation spec for a fresh session. Read first:
`docs/vkturn-harvest-recon.md` (full API chain evidence) and
`docs/vkturn-phase2-design-sketch.md` §7 (user decisions).

## Goal

A **standalone, pluggable Android library** that harvests VK WorkSpace TURN
credentials by driving the genuine VK calls webapp inside a real Android
WebView — indistinguishable from a real user's browser for VK-side anti-bot.
The library is built and tested **ahead of need** but NOT integrated into the
app: it must be droppable into the client quickly if the automated HTTP-only
harvest chain (currently working, cost 0.4-1.6s) breaks under VK
countermeasures (captcha, fingerprinting, account requirements).

## Why

The automated chain replays API calls with hardcoded client parameters.
Any server-side bot detection (behavioral fingerprint, missing browser
telemetry, captcha on `auth/guest` or `startConversation`) kills it. A
WebView executing the real webapp inherits genuine browser fingerprints,
TLS/HTTP2 stack, cookie/storage behavior — the strongest available shape
short of manual user interaction.

## Deliverable

New Gradle module `:shared:vkturnharvest` (or top-level `vkturnharvest/`
android-library module — match monorepo conventions, respect
`scripts/check_module_boundaries.py`; if the boundary scanner needs a
whitelist entry, extend it minimally and document why).

Public API surface (Kotlin, coroutines):

```kotlin
data class VkTurnCredential(
    val urls: List<String>,      // turn: host:port candidates
    val username: String,        // embeds unix-expiry prefix
    val credential: String,
    val expiresAtEpochSec: Long, // parsed from username prefix
    val harvestedAtEpochSec: Long,
)

sealed interface HarvestOutcome {
    data class Success(val credential: VkTurnCredential, val elapsedMs: Long) : HarvestOutcome
    sealed interface Failure : HarvestOutcome {
        data class AntiBot(val detail: String) : Failure        // captcha/challenge detected
        data class ChainBroken(val stage: String, val detail: String) : Failure // API shape changed
        data class Network(val cause: String) : Failure
        data class Timeout(val stage: String) : Failure
    }
}

interface VkTurnHarvester {
    /**
     * Runs the full webapp-driven harvest. MUST be called with a foreground-
     * capable Context (Activity or application context able to host an
     * offscreen WebView on the main thread). Implementations own WebView
     * lifecycle and must not leak it across calls.
     */
    suspend fun harvest(context: Context, timeoutMs: Long = 30_000): HarvestOutcome
}
```

## Implementation approach (recommended, evidence-backed)

1. Offscreen WebView (1x1 px, not attached to a visible hierarchy —
   verify this renders/executes JS on target API levels; fall back to
   attached-but-invisible if needed). JavaScript enabled, DOM storage
   enabled, no cache sharing with the app.
2. Load the genuine calls webapp entry (evidence: `vkcalls.html` shell,
   see recon doc §webapp). Let the real bundle execute — it performs its
   own session bootstrap with genuine fingerprints.
3. **Extraction via JS bridge injected before page scripts**: use
   `WebView.addJavascriptInterface` plus a `document_start` hook (on API
   levels requiring it, inject via `WebViewClient.onPageStarted`/
   `evaluateJavascript` racing the bundle) that wraps
   `XMLHttpRequest.prototype.open/send` and `window.fetch`, mirroring
   response bodies of the API endpoints (`fb.do`, `rapi/*`) to the bridge.
   NOTE: `shouldInterceptRequest` does NOT expose POST bodies on Android —
   do not rely on it for request capture; response capture via JS hooking
   is the reliable path.
4. Watch for the `startConversation` (or equivalent) response carrying
   `turn_server{urls,username,credential}` — capture, parse, emit Success.
5. If the webapp does not autonomously create a conversation, drive it:
   either navigate the join flow (`/join/<link>` requires a pre-existing
   link — NOT available in the harvest scenario, see recon) or execute the
   recon-documented API chain *inside the page context* via
   `evaluateJavascript` (requests then originate from the genuine
   webview/JS environment, inheriting cookies and fingerprint surface).
   This in-page chain execution is the expected primary mode: the recon
   doc has exact method names, parameter shapes and ordering.
6. Anti-bot detection heuristics: captcha iframes/elements in DOM,
   challenge responses in API answers, error codes — surface as
   `Failure.AntiBot` so the caller can fall back to interactive mode.

## Hard requirements

- Zero credential material in logs: the library must not log URLs,
  usernames or credentials — stage names, timings, lengths only.
- No analytics/telemetry dependencies (repo zero-telemetry invariant).
- WebView instance strictly confined: own cookie store cleared after each
  harvest (`CookieManager.removeAllCookies`), no shared WebView data
  directories with the app (`dataDir` isolation on API 28+).
- Timeout discipline: every stage bounded; overall harvest bounded by
  caller timeout; WebView destroyed in `finally` on any outcome.
- minSdk match the client app; no new permissions in the library manifest.

## Acceptance criteria

1. `harvest()` on a physical device (or emulator with network) returns
   `Success` with a credential that passes a real TURN allocation against
   the VK relay (use the Go `alloctest` binary from `engines/turnvk` as the
   validator via a small test harness — desktop JVM bridge or adb-exec).
2. Harvest latency measured and reported (target: single-digit seconds).
3. A second consecutive harvest in the same process does not reuse
   cookies/session state (fresh-guest invariant).
4. `check_module_boundaries.py` / `check_design_drift.py` green; unit
   tests for parsing/outcome mapping; the module compiles standalone.
5. README in the module: usage snippet, integration checklist for the
   future wiring step, known anti-bot tripwires to monitor.

## Explicitly out of scope

- Integration into the client app / failover matrix.
- Interactive (user-visible) fallback UX — design only if trivial notes.
- Reversing the webapp's separate main-surface apiKey (see recon blocker
  on `getAnonymTokenByLink`): not needed — the creation-answer harvest
  shape is the spec target.
