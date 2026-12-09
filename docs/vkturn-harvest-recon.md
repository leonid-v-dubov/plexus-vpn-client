# VK-TURN credential harvest recon — 2026-12-09

Behavioral reconnaissance for the credential-harvest path. Clean-room rules:
everything here is observed behavior of public services or behavioral facts
restated from public release notes/commit messages. No code is copied from
csqtt (PolyForm-NC), WDTT-Plus/TARVIS (GPLv3) or any sibling implementation.

## 1. The 2026-12-02 landscape change

**On 2026-12-02 VK disabled anonymous joins for vk.ru calls.** `api.vk.me`
and legacy `api.vk.ru` now answer `960/9005` with
"Call requires auth: anonymous calls are disabled".

Evidence:
- Independent browser verification (this project, 2026-12-09): creating a
  call link on calls.vk.ru shows "Анонимный вход запрещён"; the join link in
  an unauthenticated browser renders "Please sign in to join this call".
  Both room creation AND joining require a VK account now.
- Corroborated by four independent projects: WireTurn/FreeTurn release
  notes (2026-12-05), turnplus commit 69d79b0 (2026-12-02),
  vk-turn-proxy-ios release v1.0-build508 (2026-12-07), olcRTC carrier
  docs ("VK Calls is closed since 2 December 2026").

Adjacent carrier landscape (olcRTC docs, same week): SaluteJazz (Sber)
refuses anonymous rooms since 2026-11-29/30, WB Stream closed to outside
users, Yandex Telemost throttles call streams "to a trickle". VK Group
infrastructure is effectively the last fat RTC carrier for whitelist
threat-model purposes.

## 2. Surviving guest paths (same VK Group TURN relay fleet)

### 2.1 VK WorkSpace / VK Teams — primary

- Join links look like `https://calls.myteam.mail.ru/join/<code>`.
- Guests join with **no account at all**; every guest joins with a random
  name and can leave immediately after receiving credentials.
- Guests can also **create** calls with no account (`vchat.startConversation`
  with a client-generated conversation id + `createJoinLink=true`). A call
  outlives its creator leaving; day-old empty calls still accept guests.
- Credentials live **~8 hours**; sibling implementations renew them ~30 min
  before expiry. Observed pool sizing: ~10 connections per credential.
- One call link == one relay. Relay diversity requires multiple links.
- Captcha on this path: none observed by siblings so far, but possible in
  principle. No implementation solves it — it is treated as a hard stop.

### 2.2 OK.ru guest calls — backup

- Landing `https://ok.ru/joincall/`; the guest flow POSTs `anonymJoinCall`
  and the page/answer carries iceServers in `data-conversation-by-link`
  (gzip/deflate/br/zstd-compressed variants handled by siblings).
- API variant string seen: `rapi/okcalls/getAuthToken`.

## 3. WorkSpace harvest flow skeleton

Behavioral skeleton restated from reference reading plus live probing:

1. `POST https://u.myteam.vmailru.net/api/v150/rapi/auth/guest`
   — guest token issuance. JSON body shape `{"params": {...}}`; schema
   validation (live-probed 2026-12-09) requires, in order: `params` object,
   `params.name` (display name string), `params.scopes` (array), and a
   query-level parameter still undetermined ("Required parameter not found"
   after supplying name/deviceId/scopes). `application_key=workspace` and
   `format=json` travel as query params.
2. `auth.anonymLogin` — exchanges the anonymous token for a session
   (`session_key` / `aimsid`).
3. `wim/aim/startSession` — WIM protocol session bootstrap.
4. `vchat.startConversation` with `createJoinLink=true` — creates a call as
   a guest (no account), answer carries the join code. Link form:
   `https://calls.myteam.mail.ru/join/<code>`.
5. `vchat.joinConversationByLink` — joining a link; the answer carries the
   TURN endpoint (`turn_server`), `username`, `credential` — the harvest
   target.
6. `vchat.hangupConversation` — guest leaves; the call stays usable.

Other observed protocol vocabulary: `client_type`/`clientName` =
`webVKTeams`, `SDK_JS`, `deviceId`, `protocolVersion`, `method` passed as a
parameter into a `fb.do`-style gateway on `https://myteam.mail.ru`,
`assertCaps`/`capabilities` negotiation, `events` long-polling,
`sessionTimeout`.

## 4. TLS fingerprinting pressure

Multiple sibling implementations drive this flow through a TLS-fingerprint-
spoofing HTTP client (Chrome-like ClientHello). Behavioral implication:
VK Group frontends fingerprint TLS clients at least heuristically, and a
stock Go TLS client is a distinguishable minority fingerprint. This
**validates the locked interactive-WebView harvest decision**: a real
browser WebView presents a genuine browser fingerprint end-to-end, and any
pure-Go harvest implementation must expect fingerprint scrutiny and
possible captcha escalation.

## 5. Open recon questions (next session)

1. Exact remaining query/body parameters of `rapi/auth/guest` (the
   "Required parameter not found" after name/deviceId/scopes — candidate:
   a `method`/`sig`/`ts` style envelope parameter or exact scopes values).
2. Exact `auth.anonymLogin` + `wim/aim/startSession` envelopes.
3. Exact `vchat.joinConversationByLink` answer schema: field names for
   TURN host list, ports, transports (udp/tcp/tls), TTL hints.
4. Whether iceServers carry `turns:` (TLS) endpoints at all — affects the
   whitelist end-state where UDP may be filtered.
5. Captcha triggers: request rate, IP reputation, missing browser entropy.
6. Credential TTL direct confirmation (the ~8h figure is secondhand).
7. Per-credential allocation quota direct confirmation (~10 connections).
8. Whether one guest session can mint repeatedly or one join == one cred.

## 6. Devtools cross-check (human task, shrunk)

The manual browser pass is now a *confirmation* step rather than the primary
recon: open `https://calls.myteam.mail.ru/join/<any-valid-link>` in devtools,
watch the XHR chain, confirm it matches section 3. Only needed if the
autonomous probes hit a wall. Link creation as a guest can be probed
autonomously once step 1 is cracked.

## 7. VPS decision record (2026-12-09)

User preference: reuse existing infrastructure if possible, otherwise create
inside the existing hoster account — explicitly does not want a new hoster
signup.

Analysis of existing hosts:
- `2.29.27.127` (main Plexus Hetzner VPS) is **disqualified**: the VPN edge
  entry lives on the same IP (`/opt/edge`, VPN-вход на том же IP). The plan
  forbids measurement traffic on edge IPs because VK relay-facing
  rate-limit/flag fallout must not touch production VPN ingress.
- MSK relay boxes (5.188.166.133 legacy, 157.228.138.103 current) are
  Russian-fronting — wrong direction for a foreign terminator.

Resolution path: a Hetzner API token already exists on the VPS in
`/opt/plexus/ops-dashboard.env` (`hetzner-api` — read it there when needed,
never copy into git). A throwaway CX22 (~€4/mo) in the existing account can
be created and destroyed without any human signup. Decision: create it
lazily — right before live measurements, since creation takes minutes and
there is no reason to burn euros while harvest recon is unfinished.
