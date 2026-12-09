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
   — guest token issuance. **LIVE-CONFIRMED 2026-12-09**: exact envelope
   `{"reqId": "<uuid4>", "params": {"name": "<display name>",
   "scopes": ["calls/<join-link-code>"]}}` answers
   `{"status": {"code": 20000}, "results": {"sn": "<hex>@guest",
   "token": "<base64>", "ts": <unix>}}` with a working guest token.
   `application_key=workspace` and `format=json` travel as query params.
   `scopes` must be a non-empty array; the scope names the target call as
   `calls/<code>` where `<code>` is the join-link code. A dummy code value
   is accepted at this step (validation of the call happens later), which
   means the creation flow can obtain a guest token without any pre-existing
   call. Schema probing order that led here: `params` object required →
   `params.name` required → `params.scopes` required → top-level `reqId`
   required ("Required parameter not found") → success.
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

Exact step chain restated from behavioral reference (vk-turn-proxy-ios
release line — read-only behavioral use):

1. `rapi/auth/guest` `{name, scopes: ["calls/<code>"]}` → guest token, sn, ts
   (live-confirmed, see above).
2. `wim/aim/startSession` — **LIVE-CONFIRMED 2026-12-09**: form-encoded POST
   to `https://u.myteam.vmailru.net/wim/aim/startSession` (note: NOT under
   the `/api/v150/` prefix). The guest token travels as the `a` parameter
   alongside `ts` (the ts value returned by step 1), `k` (WIM dev key),
   `view=online`, `clientName=webVKTeams`, `language=en-US`,
   `sessionTimeout=2592000`, `assertCaps` (four capability GUIDs),
   `events=myInfo,presence,buddylist,typing,hist,webrtcMsg`. Answer:
   `{"response": {"statusCode": 200, "data": {"ts": ..., "aimsid":
   "001.<digits>:<hex>@guest", "fetchBaseURL": "https://u.myteam.vmailru.net/
   bos/<node>/aim/fetchEvents?aimsid=…", "myInfo": {"aimId": "<hex>@guest"}}}}`.
3. `rapi/okcalls/getAuthToken` — **LIVE-CONFIRMED 2026-12-09**: JSON body
   `{"reqId": "<uuid4>", "aimsid": "<aimsid>"}` — NOTE the aimsid is a
   TOP-LEVEL field, not inside `params` (a `params`-wrapped attempt is
   rejected with `40200 "No token specified"`). Answer:
   `{"status": {"code": 20000}, "results": {"token": "<call token>",
   "apiServer": "https://calls.okcdn.ru"}}` — the call token and the okcdn
   API host for the tail steps.
4. okcdn `auth.anonymLogin` — `session_data` version 3 carrying the call
   token → session_key.
5. okcdn `vchat.joinConversationByLink` → `turn_server` host, username,
   credential (harvest target).
6. okcdn `vchat.hangupConversation` — guest leaves; relay keeps accepting
   the credential afterwards (sibling measurement).

Observed constant facts (behavioral): WIM dev key `ic1zmlWFTdkiTnkL`;
`assertCaps` is a comma list of four capability GUIDs; `protocolVersion` 6
for the workspace client; deviceId is a uuid with dashes stripped.

## 3.5 End-to-end live confirmation (2026-12-09, autonomous probes)

The full chain was executed live against production endpoints with plain
Python urllib (no TLS spoofing, stock fingerprint — notable in itself):

1. `rapi/auth/guest` — guest token minted (scope `calls/dummycode` accepted
   even though no such call exists; the scope is validated late or never for
   the creation flow).
2. `wim/aim/startSession` — aimsid minted.
3. `rapi/okcalls/getAuthToken` — call token + `apiServer` =
   `https://calls.okcdn.ru`; the okcdn method gateway is
   `<apiServer>/fb.do` with form-encoded `method`/`format=JSON`/
   `application_key`/`session_key`/`anonymToken` parameters.
4. `auth.anonymLogin` — session_data is a JSON string of
   `{"auth_token": <call token>, "device_id": <32-hex>, "version": 3,
   "client_version": 1.1, "client_type": "SDK_JS"}` → `session_key` (140
   chars).
5. `vchat.startConversation` with `conversationId` = client-generated
   string, `isVideo=false`, `protocolVersion=6`, `createJoinLink=true` —
   **a call was created with no account**, answer keys: `client_type`,
   `device_idx`, `endpoint` (wss://videowebrtc.okcdn.ru/ws2…), `id`,
   `is_concurrent`, `join_link` (96 chars), `p2p_forbidden`, `stun_server`,
   `token`, `turn_server` (`credential`/`urls`/`username`),
   `ws_ip_addresses` (observed 155.212.204.x), `wt_endpoint`,
   `wt_ip_addresses`. The creation answer ALREADY carries TURN credentials.
6. `vchat.joinConversationByLink` — rejected the raw 96-char `join_link`
   value with `error_code 1114 join_link.decode_error`: the join expects a
   different encoding/shape of the code than the creation answer's
   `join_link` field verbatim. Unresolved; candidates: full join URL, a
   decoded/transformed form, or a shorter code embedded in the value.

Reference-implementation constant facts used: okcdn `application_key`
`CIAPPDKGDIHBABABA`; join form carries `capabilities=253F`,
`protocolVersion=6`.

The harvest path is therefore **proven live in practice** for the creation
half; what remains is the exact join-link encoding (one parameter shape) —
or, alternatively, harvesting directly from creation answers, which the
reference implementation deliberately avoids (a fresh call per mint is the
abuse pattern VK is most likely to notice; a long-lived call with rotating
guest joins blends in).

## 3.6 TURN allocation proof (2026-12-09) — HARVEST PATH VIABLE

Freshly harvested creation-answer credentials were fed to a stock pion
`turn/v5` client (`engines/turnvk/cmd/alloctest`):

```
ALLOCATE OK in 157ms — relayed address: 95.163.34.140:45050
```

The complete chain — guest creation of a WorkSpace call with no account,
no captcha, stock TLS fingerprint — yields working TURN credentials that a
standard TURN client allocates against within ~160ms. **The harvest path is
viable as of 2026-12-09.**

Observed endpoint facts:

- TURN urls are IP literals on port **19302** (no DNS hostnames, no TLS
  `turns:` endpoints observed): two per answer, e.g.
  `turn:95.163.34.140:19302` + `turn:95.163.34.145:19302` in one mint,
  `turn:193.203.43.0:19302` + `turn:91.231.135.188:19302` in another —
  the relay fleet varies per call.
- STUN urls accompany them (`stun:…:19302`).
- Media/websocket infrastructure: `wss://videowebrtc.okcdn.ru/ws2`,
  `ws_ip_addresses`/`wt_ip_addresses` in 155.212.204.0/155.212.205.x.
- Credential shape: username 27 chars, credential 28 chars.
- `pion` needs `RequestedAddressFamilyIPv4` pinned (known prototype fact).

Measurement implications for the Phase 2 gate:

- Port 19302 is the vk-quic-adjacent UDP port family — consistent with the
  whitelist-survival hypothesis; direct confirmation of UDP reachability
  through throttled RF lanes is itself a gate measurement.
- No `turns:` TLS fallback observed so far — if RF whitelist end-state
  kills UDP, this transport dies with it. That risk was already priced
  into the plan; it is now concretely confirmed as the primary survivability
  question.
- Creation-answer harvesting (one call per mint) is sufficient for the
  measurement campaign. The join-by-link mint path (one long-lived call,
  rotating guests — the stealthier production shape) still has one
  unresolved parameter shape: `join_link.decode_error` on the raw 96-char
  creation-side join code. Not a gate blocker.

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

1. ~~Exact envelope of `rapi/auth/guest`~~ — SOLVED 2026-12-09
   (live-confirmed, section 3 step 1).
2. ~~`wim/aim/startSession` host + schema~~ — SOLVED 2026-12-09
   (live-confirmed, section 3 step 2). ~~`rapi/okcalls/getAuthToken`
   carriage~~ — SOLVED 2026-12-09 (top-level aimsid, section 3 step 3).
   Remaining: `auth.anonymLogin` session_data v3 layout, then the
   joinConversationByLink answer schema (the actual TURN creds).
   Recon driver scripts used for live probing: `/tmp/wsrecon*.py` on the
   dev machine (ephemeral — regenerate from this document if gone).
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

## 3.7 Join-link minting recon (2026-12-09) — chain mapped, blocked at app-key boundary

Motivation: reusing one long-lived call with rotating guest joins is the
stealthier production shape compared to creating a fresh empty call per
credential mint. Systematic probing results:

1. The creation answer's `join_link` is a 96-char urlsafe-base64 token
   (decodes to 72 binary bytes — opaque, presumably encrypted/structured
   server-side). No shorter public code exists in the creation response;
   response fields are `client_type, device_idx, endpoint, id, is_concurrent,
   join_link, p2p_forbidden, stun_server, token, turn_server, ws_ip_addresses,
   wt_endpoint, wt_ip_addresses`.
2. The public URL form `https://calls.myteam.mail.ru/join/<token>` exists:
   it 301-redirects to `https://myteam.mail.ru/webim/vkcalls.html?saas=1&call_id=<token>`.
   So the creation answer's `join_link` IS the public join token verbatim.
3. The webapp JS (`vkcalls.20261201150025.js`) reveals the real join chain:
   - `vchat.getAnonymTokenByLink {joinLink, anonymName?}` → `{uid, token}` —
     mints a **link-scoped** anonym token;
   - `vchat.joinConversationByLink {joinLink, isVideo, protocolVersion,
     capabilities, anonymToken=<link-scoped token>}` → full descriptor
     including `turn_server`.
   The joinLink value travels verbatim in both calls — no alphabet/encoding
   transformation. The `join_link.decode_error` we saw was therefore not a
   token-format problem but a missing/incorrect anonym token context (the
   creation-scoped `anonymToken` is the wrong one for joining).
4. **Blocker**: `vchat.getAnonymTokenByLink` answers
   `error 10 PERMISSION_DENIED: Method vchat.getAnonymTokenByLink is blocked`
   when called under the okcdn SDK application key `CIAPPDKGDIHBABABA` with
   a guest/anonymous session. The webapp itself uses a separate `apiKey` for
   its main API surface (distinct from the embedded calls-SDK key);
   reversing that identity or using an authenticated account session is
   unexplored and deliberately left as a Phase-2 decision — it crosses from
   anonymous-guest recon into webapp-impersonation or account-bound
   territory, a different abuse/visibility profile.
5. Interim verdict: creation-answer harvesting (one fresh empty call per
   mint, ~3 mints/day at the 8h credential lifetime) is the working shape.
   The VK-side noise of a few empty calls per day is acceptable for a
   personal plan-Z transport; multi-user scale would need the join-link
   shape or a different answer anyway.

Schema-probe facts worth keeping: `joinConversationByLink` expects camelCase
`joinLink` plus required `isVideo`; the server enumerates missing parameters
one at a time in plain text (`Missing required parameter X`), which makes
schema probing trivial.
