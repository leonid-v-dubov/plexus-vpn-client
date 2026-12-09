# VK-TURN-riding VPN transport — behavioral protocol notes

Clean-room reference for a Go/pion reimplementation of the "TURN-riding"
VPN transport popularized by WDTT/CSQTT/TARVIS: IP traffic tunneled through
VK.ru's WebRTC-call TURN relays so the wire shows only call-shaped
STUN/DTLS/RTP traffic.

**License constraint.** The analyzed sources (`amurcanov/csqtt`, PolyForm
Noncommercial) and the sibling project (`Ivan4537/WDTT-Plus` a.k.a. TARVIS,
GPLv3) may not be copied. This document records *observed behavior and wire
facts only*, restated in our own words. Every fact cites the source file it
was derived from so the implementing session can verify; anything not
directly provable from code is marked **UNCERTAIN**.

Primary evidence: `rust-client/` (client core), `rust-server/`
(terminator), `shared/` (common code) of a read-only `csqtt` checkout
(`commit: depth-1 clone, ~Dec 2025/2026 codebase`). Secondary: WDTT-Plus
public READMEs (deployment shape only — its Go transport sources were not
read).

---

## 1. End-to-end wire flow

### 1.1 Roles

| Role | What it is |
|---|---|
| Client device | Runs the tunnel client: local TUN/proxy ingress, N parallel "worker" streams, one TURN allocation each (`rust-client/worker.rs`, `dispatcher.rs`, `session.rs`, `turn.rs`). |
| VK TURN relay fleet | Operated by VK for VK Calls. Issues per-call TURN credentials through VK/OK HTTP APIs; each allocation yields a relayed UDP address that forwards datagrams to/from a single peer address (`rust-client/auth.rs`, `turn_core.rs`). |
| Terminator server | A plain UDP socket (default `:46000`) + host TUN device + NAT. It is *not* part of the VK call — it is just the TURN "peer" (`rust-server/main.rs`, `protocol.rs`, `tun_device.rs`). |
| Credential harvester | VK account (auto_js mode) or anonymous call-join (vkcalls/legacy modes) used only to mint TURN credentials (`rust-client/vk_js_calls.rs`, `auth.rs`). |

### 1.2 Session establishment, step by step

1. **Credential harvest** (section 2): client obtains `{turn username,
   credential, urls[]}` — one set per ~10 workers (`WORKERS_PER_CREDENTIAL`,
   `worker.rs`).
2. **TURN endpoint selection**: the credential carries one or more
   `turn:`/`turns:` URIs; the client picks one per worker by round-robin
   cursor (`turn_endpoint_cursor`, `session.rs::select_turn_address`) and
   may override host/port via CLI (`--turn`, `--port`, `--custom-turn-ips`
   → `TurnIpPool`, `main.rs`, `turn_ip_pool.rs`).
3. **Transport connect**: UDP socket (default) or TCP/TLS stream
   (`--turn_transport udp|tcp`; `turns:` scheme ⇒ TLS with real WebPKI
   validation and SNI = endpoint hostname; `turn:...?transport=tcp` ⇒ raw
   TCP) (`turn_endpoint.rs`, `turn_stream.rs`, `turn.rs::connect_transport`).
4. **TURN Allocate** (long-term creds, REQUESTED-TRANSPORT=UDP,
   REQUESTED-ADDRESS-FAMILY matching the peer's address family,
   LIFETIME=600) → server returns XOR-RELAYED-ADDRESS = the client's
   relayed endpoint (`turn_core.rs::build_request/complete_success`).
5. **CreatePermission + ChannelBind** to the terminator's `peer` address on
   channel `0x4000`. ChannelBind is mandatory — Send/Data indications are
   never used (`session.rs` "ChannelBind обязателен",
   `turn_core.rs::Operation::Permission/Channel`).
6. **Optional DTLS handshake** (srtp_mode `dtls`/`auto`): a real DTLS 1.2
   ECDHE-ECDSA (P-256 self-signed certs both directions) handshake with the
   `use_srtp` extension (profile `SRTP_AES128_CM_SHA1_80`), run *inside* the
   bound channel — i.e. the wire between TURN and terminator carries a
   genuine DTLS handshake, exactly like WebRTC (`session.rs::run_dtls_handshake`,
   `shared/dtls.rs`, `rust-server/protocol.rs::handle_dtls`). Client retransmits
   its last flight every 500 ms; handshake deadline 8 s.
7. **GETCONF registration**: client sends `GETCONF:<localport>|<password>|<generation>|<salt>|<worker_id>|<desired_count>` as an RTP-wrapped payload; the terminator answers `TUNCONF:<tunnel_ip>:<dns>:<client_port>:stream-v1:workers=<n>` (or `NOCONF` / `DENIED:<reason>`); client replies `READY`, server answers `READY_OK` and registers the route (`protocol.rs` both sides; `rust-server/protocol.rs::handle_getconf/handle_existing`).
8. **Steady state**: each worker stream is an independent
   `allocate → channel-bind → [DTLS] → GETCONF/READY` pipeline.

### 1.3 Data-plane flow

**Uplink (client → server)**
`TUN → Dispatcher → worker selection → RTP-wrap → ChannelData → VK TURN →
plain UDP datagram → terminator :46000`.

- The dispatcher keeps a per-worker token bucket (~247 KB/s nominal per
  stream, adaptive 150–247 KB/s on congestion, bucket 10.5 KB) and a
  flow table: small-UDP flows (≤300 B, voice/game-like) are pinned to one
  worker; other flows move in ≤16 KiB bursts before migrating to the
  least-deficit healthy worker (`dispatcher.rs::select_deficit_waterfall`,
  `choose_stream`). That per-stream ~247 KB/s ceiling implies the design
  assumption that one VK allocation sustains roughly 2 Mbit/s — bandwidth
  is multiplied by adding streams, not by pushing one stream harder.
- One plaintext payload = one IP packet, or one custom fragment of an IP
  packet >1280 B (`shared/wire_protocol.rs::fragment_packet`). Note the
  server-side parser also tolerates *several concatenated* IP packets per
  payload (`rust-server/protocol.rs::write_ingress_packet`), so a
  reimplementation should accept coalesced payloads too.
- IP packets longer than 1280 B are split into fragments: 8-byte header
  `0xCF | frag_idx | total_frags | 0 | packet_id:u16 | total_len:u16`
  followed by ≤1272 B of payload; ≤32 fragments, total ≤2048 B;
  reassembly window 300 ms, 512-slot hash table keyed by
  (peer, packet_id) (`shared/wire_protocol.rs`).

**Downlink (server → client)**
`internet reply → conntrack → csqtt1 TUN → destination tunnel-IP route
lookup → RTP-wrap → UDP to the client's TURN-relayed address → VK TURN →
ChannelData on channel 0x4000 → client unwraps → local TUN`.

- The terminator replies to `session.peer`, i.e. the *relayed* address of
  the client's allocation. From VK TURN's point of view the terminator is
  just "the peer" that was ChannelBind'd (`rust-server/protocol.rs::send_down_*`).
- Server→client datagrams carry the same RTP-wrap. Replies to a
  ChannelData-framed DTLS datagram are themselves ChannelData-framed with
  channel `0x4000` (see §5.4).

**Keepalives.** Two nested keepalives: TURN-level ChannelData on channel
`0x4000` every 10 s with the exact 8-byte datagram `40 00 00 01 ff 00 00 00`
— declared length 1 but 4 payload bytes appended, a deliberate quirk
matching VK's own keepalive shape (`turn_core.rs::queue_keepalive`); and
an application-level 4-byte
`ff ff ff ff` RTP-wrapped payload every 10 s per worker
(`session.rs::writer_loop`). All-`0xff` payloads and ≤9-byte payloads
starting with `0xff` are treated as idle keepalives server-side
(`rust-server/protocol.rs::is_idle_keepalive`).

### 1.4 Teardown

- Graceful: client sends `DISCONNECT:<password>|<salt>` (up to 3 attempts,
  300 ms send timeout, waits 600 ms for `OK:disconnected`)
  (`session.rs::ShutdownCoordinator`, `protocol.rs::disconnect_request`).
- TURN-side: Refresh with LIFETIME=0 deallocates (`turn_core.rs::Deallocate`).
- VK-call-side (auto_js): `vchat.hangupConversation` (reason `HUNGUP`)
  once workers are ready (the *creator* leaves but the call survives via
  join link), `calls.forceFinish` to kill the call entirely
  (`vk_js_calls.rs::ActiveCalls`).

---

## 2. Credential lifecycle

### 2.1 What a credential is

`TurnCredentials { username, password(credential), server_addresses[] }`
parsed from `turn_server` / `turn_servers[0]` / `iceServers[0]` in the API
JSON; `urls` may be a string or array, filtered to `turn:`/`turns:` URIs
(`auth.rs::parse_turn_credentials`). Username/password capped at 512 B
(`turn.rs`). **No TTL is ever parsed or tracked** — the client treats
credentials as valid until the TURN server says otherwise (§2.4).

### 2.2 Harvest modes (`auth.rs`, `vk_js_calls.rs`)

Three modes exist; all end in the same `turn_server` JSON shape.

**`vkcalls` (anonymous join-link, default).** Five HTTP(S) POSTs, all
browser-impersonated (primp fingerprint profiles, `profiles.rs`):

1. `POST https://api.vk.me/method/auth.getAnonymToken` — params: `v=5.276`,
   `client_id=8093730` (VK Connect), `link=https://vk.ru/call/join/<hash>`,
   `device_id=<uuid>`, `anonymName=<random human name>` (`namegen.rs`), `lang=en`.
   → `response.token` (anonymous token).
2. `POST …/messages.getCallPreview` — `anonymous_token`, `device_id`,
   `extended=1`, `fields=first_name,last_name,photo_200`, `link=…`.
   → `response.user_id`, `response.secret`.
3. `POST …/messages.getAnonymCallToken` — + `user_id`, `secret`, `name`.
   → `response.token` (OK anonymous token).
4. `POST https://calls.okcdn.ru/fb.do` — `method=auth.anonymLogin`,
   `application_key=CGMMEJLGDIHBABABA`, `session_data` JSON
   `{version:2, device_id:<uuid>, client_version:"1.0.1"}`.
   → `session_key`.
5. `POST …/fb.do` — `method=vchat.joinConversationByLink`,
   `joinLink=<hash>`, `isVideo=false`, `protocolVersion=5`,
   `anonymToken=<ok token>`, `session_key`.
   → response contains `turn_server`.

`check_vk_hash` runs steps 1–2 only, to pre-validate hashes without
consuming them (`auth.rs::check_vk_hashes`).

**`auto_js` (VK-account mode).** Bootstrap = a user VK access token on
stdin (`main.rs::read_vk_js_bootstrap`). Per account session:

1. `POST https://api.vk.ru/method/messages.getCallToken` — `v=5.285`,
   `client_id=6287487`, `env=production`, `access_token`.
2. `POST <api_base_url>` (default `https://calls.okcdn.ru/fb.do`, validated
   to be `*.okcdn.ru`/`api.ok.ru` + `/fb.do` only) —
   `method=auth.anonymLogin`, `session_data` `{auth_token, version:3,
   device_id, client_version:"1.0.1"}`, `device_id`,
   `verification_supported`, `gen_token=true`, `application_key=…`.
   → `session_key`.
3. `system.getInfo` sanity check (must return `serverTime`).
4. `vchat.startConversation` — fresh `conversationId` UUID,
   `isVideo=true`, `protocolVersion=6` if multi-device else `5`,
   `createJoinLink=true`, JSON `payload` `{is_video:true, with_join_link,
   join_by_link, community_user_id:0, caller_app_id:6287487}`.
   → `join_link` whose last path segment is the **hash**.
5. Per credential set (≤15 = `MAX_ACCOUNT_CREDENTIALS`): a **fresh**
   getCallToken→anonymLogin session, then `vchat.getConversationParams`
   with the shared `conversationId` → `turn_server`. Each returned set is
   fingerprinted (SHA-256 over username+password+addresses) and duplicates
   are rejected (`vk_js_calls.rs::CredentialBroker`).

**`legacy` mode.** Older flow through `login.vk.ru/?act=get_anonym_token`
with embedded VK app client_id/client_secret pairs (two built-ins:
`8202606`, `6287487`), `calls.getCallPreview`, `calls.getAnonymousToken`
(with a ≤3-attempt captcha loop via `captcha.rs`), then the same OK
`anonymLogin` + `vchat.joinConversationByLink` with `capabilities=2F7F`
(`auth.rs::legacy_path`).

HTTP hygiene in all modes: browser TLS/header impersonation, `Origin/
Referer: https://vk.ru`, sec-fetch-* headers, ≤512 KiB response cap,
`api_base_url` strictly allow-listed (`vk_js_calls.rs::post_form/headers/
validated_api_url`).

### 2.3 Hash pooling

- Up to 6 join-link hashes (`MAX_VK_HASHES`, `main.rs`); WDTT-Plus caps at 4.
- Workers are organized in groups of 10 (`WORKERS_PER_GROUP`); group *g*
  uses hash `g % hash_count`; each (hash, cohort) gets its own credential
  slot (`worker.rs::group_hash_index/credential_cohort_index`).
- One credential set feeds up to `WORKERS_PER_CREDENTIAL = 10` concurrent
  allocations (several allocations per TURN username are accepted by VK).
  When exhausted, a fresh credential is fetched (`CredentialCache::reserve`).
- A dead hash is marked permanently unavailable for the run
  (`HashAvailability`), not retried.
- Failed fetches back off on a ladder 2s→30s (after 5 failures fixed 30 s),
  fetch timeout 240 s (`worker.rs::credential_failure_delay`,
  `CREDENTIAL_FETCH_TIMEOUT`).

### 2.4 Expiry / invalidation signals

VK API error codes (`auth.rs::is_fatal_call_code`, `classify_vk_hash_error`):

| Code | Meaning in this codebase |
|---|---|
| `951` | "Call not found" — join-link/call dead → `CallUnavailable`, hash retired. |
| `954` | Same class — call no longer joinable → `CallUnavailable`. |
| `9000–9999` | Call/join-link errors (e.g. 9008 "invalid call join link") → `CallUnavailable`. Also matched by message text "call not found" / "invalid call join link" regardless of code. |
| `14` | Captcha demanded — hash check treats as "link still valid"; auth path solves or backs off 60 s. |
| `6`, `29` | Rate limit → `VkRateLimitError`, 60 s global lockout. |
| `7`, `9` (or "flood control" text) | Flood control → 60 s lockout. |

TURN-layer invalidation (`worker.rs::should_invalidate_turn_credentials`,
`is_turn_allocation_quota`, `is_turn_allocation_mismatch`):

- STUN `401`/`438`/`441` on any request → credential considered dead →
  cohort re-harvest (`GroupCredentials::invalidate`).
- STUN `486` (Allocation Quota) on Allocate → rotate to a fresh credential;
  if VK hands back the *same* fingerprint, re-request after a growing
  delay (100/300/500/800/1500 ms ladder, up to 2 tries)
  (`worker.rs::rotate_after_quota`, `quota_rotation_delay`).
- STUN `437` (Allocation Mismatch) or ChannelBind `400` → destroy the
  allocation locally and re-Allocate from scratch; one in-place retry,
  then credential rotation (`turn_core.rs::requires_allocation_recreate`,
  `worker.rs::retry_after_mismatch`).

So: **credential lifetime is reactive, never scheduled.** There is no
proactive re-harvest timer anywhere in the client. **UNCERTAIN:** actual
VK-side credential TTL distribution — must be measured live (§7).

---

## 3. Allocation management (`turn_core.rs` — a sans-IO TURN core)

Timers/constants, per allocation:

| Parameter | Value |
|---|---|
| Requested LIFETIME | 600 s (Allocate and every Refresh) |
| Refresh sent at | `min(300 s, lifetime/2)`, floor 500 ms after each (re)grant |
| Permission+ChannelBind maintenance | every 175 s (`MAINTENANCE_REFRESH`) |
| ChannelData keepalive | every 10 s (see §1.3) |
| Channel number | fixed `0x4000` |
| UDP retransmit | initial RTO 200 ms, doubling to max 1600 ms, ≤7 transmissions |
| TCP/TLS retransmit | none — single flight, 12 s transaction timeout |
| Stale nonce (`401`/`438`) | re-mint key `MD5(user:realm:pass)`, retry ≤3× |
| Maintenance retry | exponential 1 s → 30 s; ChannelBind exhausted after 4 failures → `CHANNEL_REBIND_EXHAUSTED` → allocation destroyed, worker recreates |
| Allocation expiry | if `allocation_expires_at` passes with no successful Refresh → destroy |
| Local hard deadlines | Allocate ≤25 s, control request ≤12 s |

Message details worth copying behaviorally:

- **Every request** carries a non-standard attribute `0x8021` with the
  4-byte constant `fc 09 b4 6f` — a VK-specific STUN marker
  (`turn_core.rs::ATTR_VK_STUN_CUSTOM`). Whether VK *requires* it is
  **UNCERTAIN** — it is always sent, so emit it.
- Long-term credentials: key `MD5(username:realm:password)`;
  MESSAGE-INTEGRITY = HMAC-SHA1 over the message with length field fixed
  to include the attribute; FINGERPRINT = CRC32 ^ `0x5354554e`
  (`MessageBuilder::finish_authenticated/finish`).
- Responses verified: success always requires integrity; error responses
  skip integrity check only for codes `400/401/420/438`
  (`response_requires_integrity`).
- Error `437` → whole-allocation recreate; ChannelBind `400` → same.
- Allocate requests `REQUESTED-TRANSPORT=17` (UDP) and
  `REQUESTED-ADDRESS-FAMILY` 1/2 matching the peer's v4/v6 family.
- The relayed address is validated (same AF as peer, port ≠ 0).
- Refresh LIFETIME=0 ⇒ deallocate; deallocate response must carry
  LIFETIME=0.

Concurrency model: one allocation per worker; typical 10–100 workers
(`-n`, normalized to multiples of 10, min 5, max 100 = `MAX_WORKERS`;
default 18 → normalized 10). Each new allocation is a fresh 5-tuple on the
same or round-robin'd TURN endpoints. Server-side per-password worker cap
is negotiated via GETCONF/TUNWORKERS (§5.2).

Stream transport (`turn_stream.rs`): TURN-over-TCP/TLS uses RFC 5766
framing — STUN messages by their own length field, ChannelData padded to
4 B. TCP_NODELAY, 32 KiB send buffer, TCP keepalive 120 s/30 s. On TCP
reset/abort/broken-pipe the worker reconnects with the quota-rotation
delay ladder (`worker.rs::is_remote_tcp_stream_reset`,
`tcp_stream_retry_delay`).

---

## 4. Media shaping (`obfs.rs`, `wrap.rs`, `shared/dtls.rs`)

### 4.1 The wrap format (custom "SRTP-lookalike")

Every inner payload (IP packet, fragment, or control string) is wrapped in
an RTPv2 packet:

```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|V=2|P|X| CC=0  |M|     PT      |       sequence number         |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                           timestamp                           |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|              synchronization source (SSRC)                    |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
| 0xBEDE        |  ext. len = 2 | 0x32  | abs-send-time (3 B)   |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
| 0x51  | transport-wide-cc seq (2 B) | 0x00    |  ciphertext …
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
… payload+padding (AES-128-CTR) …        | HMAC-SHA1-80 (10 B)  |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

- First byte `0xB0` when padding present, `0x90` otherwise (V=2, P, X=1).
- Extension profile `0xBEDE`, len 2; elements encoded as RFC 8285 one-byte
  form: `0x32` = id 3, 3-byte abs-send-time; `0x51` = id 5, 2-byte
  transport-wide-cc sequence; one trailing zero pad byte.
- `abs-send-time` = initial + elapsed × 2^18 ticks/s (the RFC 6464
  24-bit fixed-point), masked to 24 bits.
- SSRC random per session; initial seq/timestamp/twcc-seq random.
- **This is not RFC 3711 SRTP**: the IV is a bespoke 16-byte block
  `ssrc(4) | seq(2) | 0x0000 | timestamp(4) | 0x00000000` fed to
  AES-128-CTR — the master salt is *not* XORed in, and the auth key is
  `PRF(salt,"SRTP auth key",master_key)`-derived in DTLS mode or taken
  from the HKDF wrap key in legacy mode (`obfs.rs::srtp_iv`,
  `shared/dtls.rs::derive_cipher_key`). Auth tag = HMAC-SHA1-80 over
  header||ciphertext.
- Padding: random bytes, last byte = total padding count (RTP semantics),
  always ≥1 byte when P=1.
- Keys: WRAP mode derives the 32-byte cipher key by HKDF-SHA256
  (salt `CSQTT-WRAP-v1`, info `rtp-obfs/chacha20poly1305`) from the
  connection password, then TLS-PRF "EXTRACTOR-dtls_srtp"-style expansion
  into deterministic client/server 32-byte keys
  (`wrap.rs`, `shared/dtls.rs::derive_dtls_srtp_deterministic`). In DTLS
  mode the real exported `EXTRACTOR-dtls_srtp` key block (60 B:
  client_key 16 | server_key 16 | client_salt 14 | server_salt 14) feeds
  `derive_cipher_key` → `[master_key ‖ derived_hmac_key]` per direction.
  So: real DTLS on the wire, custom SRTP on the wire.

### 4.2 Payload types and sizing

Two RTP "moods", picked per-packet by payload size; three config modes
`audio`/`video`/`unified` (`--obfs`, default unified). Rules
(`obfs.rs::wrap_internal`, mirrored server-side in
`rust-server/protocol.rs::wrap_legacy_into`):

| Mode | Rule | PT | Padding | Marker |
|---|---|---|---|---|
| audio | wire_min = len+34 < 100 → pad to random 100–150 B wire | 111 | variable | never |
| audio | len < 1000 | 111 | 1–(4..24) | never |
| audio | len ≥ 1000 | 111 | 1 | never |
| video | len < 1000 | 96 | 1–(8..48) | ~20% |
| video | len ≥ 1000 | 96 | jitter up to wire ≤1280 | ~20% |
| unified | wire_min < 100 → pad to 100–150 | 111 | variable | no |
| unified | len ≤ 350 | 111 | 1–2 | no |
| unified | projected ≤ 1050 | 96 | 1–4 (to ~1050) | always |
| unified | larger | 96 | 1–4 to wire ≤1350 | ~25% |

(`wire_min`/`projected` account for 24 B header + 10 B tag + transport
overheads ≈ 34–66 B. Overheads: ChannelData 4 B + UDP 8 + IP 20 + VPN
~34 — i.e., the sizing logic keeps the *outer* datagram ≲1350 B.)

### 4.3 Timing / RTP clock cadence

- PT 111 (audio): clock 48 000 Hz; timestamp advances in **960-tick
  steps per 20 ms** wall time — i.e. quantized Opus-style frame timing,
  not free-running (`initial + (elapsed_ms/20)*960`).
- PT 96 (video): clock 90 000 Hz, free-running from elapsed.
- Sequence = random base + packet index; twcc seq = random base + index.
- Replay protection both directions: 64-bit sliding window on the RTP
  sequence (`session.rs::ReplayProtection`, `rust-server/protocol.rs::ReplayState`).
- Getconf redundancy: the GETCONF request is emitted *twice* on the wire
  (two independently wrapped packets) for loss tolerance
  (`session.rs::send_bytes_duplicate`).

### 4.4 Packet-type sniffing used by both ends

`shared/dtls.rs`: byte 0 in `20..=63` → DTLS record; `128..=191` → SRTP;
`≤3` or `0x40` → STUN/ChannelData. `is_rtp_packet` additionally requires
PT ∈ {96, 111, 6} (`obfs.rs`). Inbound packets failing auth are dropped
silently (no error frame on the wire).

---

## 5. Server terminator behavior (`rust-server/`)

### 5.1 Sockets and routing

- One UDP socket on `--listen` (default `0.0.0.0:46000`); per-datagram
  source = client relayed addr; optional `local_ip` disambiguation for
  multi-homed listeners (`EndpointKey{peer, local_ip}`).
- Host TUN `csqtt1` @ `10.66.67.1`, subnet `10.66.67.0/24`; iptables:
  FORWARD in/out on the TUN + MASQUERADE for the subnet; sysctls enable
  forwarding, BBR, fq, loose rp_filter (`net_setup.rs`, `tun_device.rs`,
  `tokio_io.rs::managed_firewall_rules`, `KERNEL_PARAMETERS`).
- Tunnel IPs: `10.66.67.2` for the main password, sequential `10.66.67.x`
  per client password slot (`model.rs::OWNER_TUNNEL_IP`, `get_next_ip`,
  `resolve_session_ip`). WDTT-Plus uses `10.66.66.0/24` for the same role
  (installer README — confirms the family convention, different octet).
- Uplink anti-spoof: inner source IP must equal the session's tunnel IP
  (`uplink_source_matches`).
- Downlink path selection: dst tunnel IP → registration table → a worker
  stream of that client; dead streams fall over to the newest live
  registration of the same (password, generation, salt, worker_id)
  (`protocol.rs::RouteTable::select_packet`, `remove_slot_with_reason`).

### 5.2 Session model and client identity

- A *session* is keyed by `(relayed addr, local_ip)`; created only after a
  datagram decrypts under a credential's client-write key AND the plaintext
  parses as `GETCONF:…` containing that credential's password
  (`protocol.rs::handle_unknown_legacy` — trial-decrypt against each
  configured credential, DTLS-negotiated keys first, then per-password
  deterministic keys). This is the **auth model: the wrap key *is* the
  credential** — no per-session login beyond the password inside GETCONF.
- `(generation_id, session_salt)` form an epoch: a GETCONF with a newer or
  same epoch from the same password replaces older sessions
  (`PasswordEpochState::admit`, `getconf_reconnect_action_hot`,
  `purge_stale_password_sessions`); workers 1..=desired_count are
  carriers; extra workers get `DENIED:invalid_worker_count`.
- Control vocabulary on the wire (plaintext inside RTP-wrap):
  `GETCONF:`, `TUNCONF:`, `NOCONF`, `DENIED:<wrong_password|expired|
  deactivated|protocol_mismatch|invalid_worker_count|…>`, `READY` /
  `READY_OK`, `GETWORKERS:` → `TUNWORKERS:agreed:limit` (legacy `WORKERS:n`),
  `DISCONNECT:` → `OK:disconnected`, `ROUTING:{START:n|seq:n:chunk|FINISH:n}`
  (gzip+base64 chunked JSON routing rules), binary notices
  `\xffCSQTT_LEASE`, `\xffCSQTT_STREAM_REPAIR_V1` / `_ALIVE_V1` (server can
  push worker-restart commands: seq u64, desired u16, count u8, ids u16[]),
  `\xffCSQTT_PATH_PROBE_V1`/`PATH_ECHO` nonce probe, panel-restart beacon
  (`protocol.rs`, `wire_protocol.rs`).
- Budgets: ≤3072 sessions, ≤1024 new setups per 100 ms tick, setup-idle
  sweep 15 s, authenticated idle TTL 10 h (`protocol.rs` constants).
- Stream reconcile every 3 s: server may push `STREAM_REPAIR`/`ALIVE`
  frames to up to 3 carrier sessions telling the client which worker ids
  must be torn down/kept; client restarts the listed workers and may
  invalidate their credentials (`reconcile_streams`, `repair.rs`).

### 5.3 DTLS termination

- The terminator answers ClientHellos with its own self-signed P-256 cert
  and negotiates `use_srtp` profile `AES128_CM_SHA1_80` only
  (`shared/dtls.rs::DtlsServerHandshake`, `decode_use_srtp`). No client-cert
  pinning — authentication still happens at GETCONF level. After
  `Connected`, SRTP key material is cached per endpoint; a retransmitted
  flight is replayed on duplicate inbound datagrams, and a fresh
  ClientHello evicts the cached keys (handle_dtls).
- If the DTLS flight carries application data, it is parsed as GETCONF
  immediately (early-data shortcut); otherwise GETCONF is expected as the
  next SRTP packet.

### 5.4 Transport variants accepted

- Plain UDP payload datagrams (normal VK TURN path).
- ChannelData-framed datagrams on the UDP socket: if the first byte is in
  the `0x40–0x7F` range the server strips a ChannelData header and answers
  *in the same framing* with channel `0x4000`
  (`protocol.rs::handle_dtls` is_channel branch). This exists to tolerate
  deployments where the terminator itself sits behind a TURN relay (a
  second TURN hop delivers ChannelData/Data-indication-shaped payloads).
  **UNCERTAIN** whether any csqtt deployment uses that — the code is
  there, and mirroring the inbound framing on replies is the safe rule.
- TPROXY: a *separate* spawned child (`--tproxy-child`,
  IP_TRANSPARENT sockets, policy-routing table `30001` mark `0x7531`) —
  but it implements the server's own **local SOCKS5 proxy feature**, not
  the tunnel dataplane. The VPN dataplane is pure TUN+NAT
  (`proxy_route.rs`, `tproxy.rs`, `main.rs::local_proxy_monitor_loop`).
  Do not mistake it for a termination path.

### 5.5 WDTT-Plus deployment shape (README evidence only)

- Single static Go binary `wdtt-server`, systemd unit, `/etc/wdtt`,
  subnet `10.66.66.0/24`; profile needs: public VPS address, **DTLS port**,
  main password, VK-hash(es). Confirms the same architecture in the Go
  lineage, with subnet `10.66.66.x` instead of csqtt's `10.66.67.x`.
- TARVIS markets the same tunnel as "WireGuard over TURN/DTLS" — i.e. its
  inner payload can be WireGuard rather than raw IP; csqtt carries raw IP.
  For our purposes only the outer envelope matters; inner framing is our
  own choice.

---

## 6. Operator-specific adaptations

### 6.1 Rostelecom mode — **mostly absent from csqtt**

The task-brief "Rostelecom mode (TURN/TLS with custom SNI, fragmented first
STUN)" is **not implemented in the csqtt Rust core**:

- TLS transport exists (`turns:` URIs ⇒ rustls + WebPKI + SNI =
  endpoint hostname; `turn:`+`?transport=tcp` ⇒ raw TCP), but there is no
  SNI override knob in the native client and no first-STUN fragmentation —
  the stream writer flushes whole frames (`turn_stream.rs::writer_loop`,
  `turn_endpoint.rs::tls_server_name` requires a real hostname).
- The Android app still carries an `sni` profile field
  (`SettingsStore.kt`/`TunnelParams.sni`) that is never passed into the
  Rust core — a vestige of the Go lineage where TURN-over-TLS SNI
  masquerading existed. UNCERTAIN: exact original semantics (presumably
  "connect to IP X, present SNI of an allowed-domain decoy").
- "Rostelecom" appears in code only as a DNS resolver tier
  (`dns.rs::ROSTELECOM_DNS_SERVERS` — Yandex/НСДИ/Ростелеком UDP-53 tiers,
  900 ms timeout, 900 s cache).
- Implementer note: if DPI kills long TLS-to-TURN sessions, splitting the
  first STUN Allocate across several small TCP writes (so the first
  segment is under ~50–100 B) is the classic WDTT-era trick the brief
  alludes to; treat it as a design hint, not verified csqtt behavior.
- UDP-vs-TCP "fallback": there is **no automatic cross-transport
  fallback**. `--turn_transport` is a global mode flag; within one mode,
  endpoint list is iterated in order (round-robin cursor across workers,
  `connect_transport` tries each resolved endpoint once, 10 s connect
  timeout). TCP-stream resets trigger same-mode reconnect
  (`worker.rs::tcp_stream_reset` path). Operators switch UDP↔TCP
  manually/via profile.

### 6.2 Other network adaptations

- Custom TURN IP pools (`--custom-turn-ips`/`--turn`/`--port`): pinned
  host:port targets with per-host failure cooldown 60 s and health marks
  (`turn_ip_pool.rs`). Useful to pin specific VK relay subnets per operator.
- Domain/IP routing around the tunnel (direct-domain bypass for RU
  services) — client-side only (`sni.rs`, `direct_relay.rs`).

---

## 7. Open questions — needs live measurement

1. **VK credential TTL & invalidation cadence** — no TTL fields are
   consumed anywhere; expiry is only observed reactively (401/438/441).
   Measure real lifetime under sustained use, and whether TTL differs per
   harvest mode (account vs anonymous).
2. **`MAX_ACCOUNT_CREDENTIALS=15` bound** — is the 15-set limit per call,
   per account, per device, or per day? Also whether the `15`-cap and the
   "fingerprint must be unique" rule are client assumptions or VK-enforced.
3. **Per-allocation bandwidth ceiling** — the 247 KB/s token bucket is a
   *chosen* cap; measure where VK actually throttles/drops (rate, burst
   tolerance, fairness across allocations on one relay).
4. **VK-side rate limits** — join-link creation, getConversationParams,
   anonymLogin QPS ceilings; 951/954 hysteresis (how long after hangup do
   credentials stay valid?); captcha triggers for the anonymous path.
5. **Attribute `0x8021` necessity** — sent on every request; test whether
   VK TURN answers requests without it (likely yes) and whether its
   absence affects QoS or fingerprinting.
6. **ChannelBind vs Send-indication viability** — csqtt mandates
   ChannelBind; test whether Send/Data indications work on VK relays
   (lower overhead for sporadic traffic) and whether Data-indication
   payloads survive to the peer.
7. **TURN/TLS (`turns:`) availability** — do harvested `urls` actually
   include `turns:` endpoints, on which ports, and does VK TLS TURN
   tolerate arbitrary SNI? csqtt filters `urls` to supported URIs, so the
   URI inventory VK emits is itself an empirical question.
8. **ChannelData-on-peer-path** (§5.4) — confirm whether any VK relay
   configuration delivers framed payloads to the peer, i.e. whether a
   second TURN hop in front of the terminator is a real deployment shape.
9. **DTLS fingerprinting cost/benefit** — AUTO mode falls back to WRAP on
   handshake failure; measure how often VK/DPI kills the DTLS handshake
   and whether a real pion DTLS (different cipher/cert fingerprint) is
   accepted by the terminator-side expectations (it only needs
   AES128_CM_SHA1_80 in use_srtp).
10. **Concurrent allocations per username** — the 10-per-credential and
    15-per-call numbers are client policies; find the real VK caps and the
    486-quota trigger conditions (per IP? per user? per call?).

---

## Appendix A — wire vocabulary quick reference

| Layer | Fact | Source |
|---|---|---|
| STUN | magic cookie `0x2112A442`; VK marker attr `0x8021`=`FC09B46F` | `turn_core.rs` |
| TURN | Allocate LT=600, refresh ≤300s; perm/bind every 175 s; ch 0x4000; keepalive 10 s (len1 `ff000000`) | `turn_core.rs` |
| STUN errors | 400(chbind)/437→realloc, 401/438→nonce retry ×3, 401/438/441→cred invalid, 486→cred rotate, 420→integrity-exempt | `turn_core.rs`, `worker.rs` |
| DTLS | 1.2, ECDHE-ECDSA P-256 self-signed, use_srtp `AES128_CM_SHA1_80`, EMS | `shared/dtls.rs` |
| RTP | V=2, X=1, ext `0xBEDE`{abs-send-time id3, twcc id5}, PT 111/96 | `obfs.rs` |
| Wrap | AES-128-CTR IV=`ssrc‖seq‖0‖ts‖0`, HMAC-SHA1-80 | `obfs.rs`, `protocol.rs` |
| Keys | HKDF-SHA256(pwd, "CSQTT-WRAP-v1", "rtp-obfs/chacha20poly1305") or real dtls_srtp exporter | `wrap.rs`, `shared/dtls.rs` |
| Frag | `0xCF` hdr 8 B, ≤1272 B/frag, ≤32 frags, ≤2048 B, 300 ms | `shared/wire_protocol.rs` |
| Control | `GETCONF/TUNCONF/NOCONF/DENIED/READY/READY_OK/GETWORKERS/TUNWORKERS/DISCONNECT/OK:disconnected/ROUTING` + `\xff` binary frames | `protocol.rs` |
| VK APIs | `api.vk.me` (anon, client_id 8093730), `api.vk.ru` (account, 6287487), `calls.okcdn.ru/fb.do` (OK app `CGMMEJLGDIHBABABA`) | `auth.rs`, `vk_js_calls.rs` |
| VK errors | 951/954/9xxx=dead call; 14=captcha; 6/29=rate; 7/9=flood | `auth.rs` |
| Server | UDP :46000, TUN `10.66.67.1/24`, owner `10.66.67.2`, NAT masquerade | `rust-server` |
