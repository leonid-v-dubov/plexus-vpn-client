# vkturn config delivery contract (P3 design)

Status: approved-in-progress design record, 2026-12-10. Implementation lands in
three repositories (`mind`, `plexus-vpn`, `plexus-vpn-client`) plus the
architecture vault before any merge/deploy. Nothing here is live yet.

## Problem

The vkturn fallback transport needs per-device AmneziaWG credentials and
fleet terminator metadata on the client. Today:

- AWG peers can only be minted through the owner-authenticated
  `POST /api/vpn/configs` path, which requires the `USE_VPN_AWG` opt-in grant
  (raw AWG is deliberately not a distributable protocol) and returns the
  private key generated server-side.
- The client subscription document carries vless links only; there is no
  channel for terminator endpoints or shim metadata.
- The vkturn chain on the client additionally needs fresh VK TURN
  credentials, which are harvested on-device (P4) and need no server contract.

## Decisions

### D1 — vkturn device peers are ordinary AWG peers on the existing interface

No new wireguard interface, subnet, NAT or edge-filter work: the terminator
forwards UDP to the same edge `51820` socket the direct AWG peers use, and a
relayed peer is indistinguishable from a direct one once the packet arrives.
This keeps the whole server-side data plane unchanged. The differences live
entirely in how the peer is minted, delivered and accounted.

### D2 — zero-knowledge device keys

The device generates its own X25519 keypair (inside the combined Go runtime,
`awgmobile.GenerateKey` — no new Android crypto dependency). The private key
never leaves the device's encrypted storage. `WgManager.addPeer` already
supports caller-supplied public keys with ensure/restore semantics, so the
executor needs no key-material change.

### D3 — minting is keyed by the subscription token, not the account session

`POST /api/vpn/sub/{token}/vkturn-peer` with body
`{"deviceId": "<uuid>", "publicKey": "<base64 x25519>"}`.

Rationale:

- The subscription token is already a bearer credential for full VPN usage;
  minting a device peer grants nothing beyond what the token holder can
  already do. There is no privilege escalation.
- Devices that only hold the subscription (signed-out app state, expired
  session) can still provision the fallback transport — exactly the hostile
  network situation vkturn exists for.
- The path family `/api/vpn/sub/**` is already anonymous in `SecurityConfig`
  and already routed on the machine host family at the edge, so no edge or
  security-config surface changes.
- Peers are owned by the user, not by the token: rotating/resetting the
  subscription does not kill existing device peers.

Semantics:

- Same `deviceId` + same `publicKey` -> the existing peer is returned
  (idempotent re-provision, e.g. after a server-side restore).
- Same `deviceId` + new `publicKey` -> the old peer is revoked and replaced
  (re-key).
- Cap: at most 8 live device peers per user; minting beyond the cap evicts
  the oldest vkturn device peer of that user. 8 covers phone/tablet/
  reinstall churn without offering an amplification vector.
- `deviceId` is a random UUID generated once per install and stored in
  `EncryptedSubscriptionStore`; it is not stable hardware identification and
  is reset by clearing app data.

### D4 — peer kind, not a new proto

`vpn_peers` gains `peer_kind` (`config` default | `device`), proto stays
honestly `awg`:

- Traffic accounting (`vpn_traffic_meter` awg split, quota, enforcements)
  keeps working unchanged because it keys on proto.
- The `USE_VPN_AWG` grant gate (mint rejection, export gate, reconcile-sweep
  revocation) applies only to `peer_kind = 'config'`. Device peers are part
  of the normal service every `USE_VPN` holder gets, because the material
  delivered never includes the direct server endpoint (D5) — possessing it
  does not grant raw-AWG capability, which is what the grant protects.
- Raw-config export is impossible for device peers (there is no private key
  server-side anyway).
- The owner device list can later surface in the account UI reading the same
  column; no contract change needed for that.

### D5 — the client never learns the direct AWG endpoint

The mint response carries structured server parameters
(`serverPublicKey`, `Jc/Jmin/Jmax/S1/S2/H1..H4`, tunnel `address`, `mtu`,
`persistentKeepalive`) but deliberately not the edge endpoint host/port.
The client assembles the AWG configuration locally, inserting its own
private key and `Endpoint = 127.0.0.1:<shim-port>`. Flexibility is not lost:
if direct-AWG probing ever becomes useful, a later contract version can add
the endpoint field; omitting it now keeps the abuse surface minimal.

MTU and keepalive are server-supplied hints so the data-plane tuning
(TURN+DTLS+framing overhead lands near MTU 880-900) stays adjustable
per-fleet without client releases.

Executor support: new `GET /internal/vpn/awg-params` returns the public
server parameters (rendered from `wg0.conf` + endpoint config minus the
endpoint itself). The core fetches it live per mint; minting is a
once-per-device operation, so caching would buy nothing while risking
stale parameters after a server key rotation. It is not per-peer data.

### D6 — terminator metadata rides the subscription document

The plaintext subscription document gains one metadata comment line before
the links, in the existing `#plexus-bypass-v2` style:

```
#plexus-vkturn: v=2|term=msk1:198.51.100.23:46001@<certfp-hex>|kid=<16hex>|usec=<base64>|streams=2
```

- `term` entries are `<id>:<host>:<port>@<certfp>`; several are
  comma-separated. Each terminator forwards to its upstream server-side;
  clients pick by policy. `certfp` is the SHA-256 of that terminator's
  stable media certificate (DER, lowercase hex) — the client pins it during
  the media handshake, so a relay-path attacker cannot terminate the session
  even while holding a leaked user secret.
- `kid`/`usec` replace the v1 fleet-wide `secret` — see D8 below. A leaked
  document now compromises exactly its own owner.
- Third-party clients ignore `#` lines by construction, so the metadata is
  served unconditionally — no UA negotiation.
- The line is absent when the fleet has no terminator configured, which
  cleanly disables the feature client-side.
- v=1 lines are hard-rejected by v2 parsers: the fleet-secret shape must
  never be enabled again. The cutover is hard because the only v1 consumers
  were pre-release dogfood builds.

### D8 — per-user terminator secrets derived from a fleet master key (protocol v2, supersedes the v1 fleet secret)

The v1 design shipped one fleet-wide shared secret in every subscription:
any single leaked document authorized transport-layer session establishment
(and termination) for the entire fleet. v2 replaces it with a derivation
chain:

- `master` — one fleet master key (32 random bytes), provisioned to the
  subscription renderer (mind) and to every terminator. It never appears in
  any subscription document.
- `kid = HMAC-SHA256(master, "turnvk-kid-v1"  ‖ subscription-token)[:8]` —
  the key locator, hex-encoded in the line. Stable per subscription token,
  so resetting the token re-keys the user.
- `usecret = HMAC-SHA256(master, "turnvk-usec-v1" ‖ kid)` — the per-user
  secret the client proves with, base64-encoded in the line.

The terminator holds only the master key: a v2 hello carries the kid in the
clear, the terminator re-derives the user secret locally and verifies the
HMAC proof exactly as before — no per-user state is ever synchronized to the
fleet. Derivation is one-way, so a leaked document yields nothing about
other users or the master key.

Cryptographic authentication of the terminator itself no longer depends on
any shared secret at all: the provisioned stable media certificate is pinned
by fingerprint (`certfp`), so the media session cannot be terminated by a
replayed or MITM'd endpoint lacking the certificate private key. The
symmetric HELLO/ACK proofs remain as the client-authorization layer
(anti-abuse) and session binding.

Rotation: subscription-token rotation re-keys one user; master-key rotation
re-keys the fleet (a deliberate ops event, terminators and the renderer
updated together). Certificate rotation invalidates published fingerprints
and therefore rides a subscription refresh cycle. Legacy v1 acceptance on
the terminator is a transition-only configuration and is removed once the
fleet speaks v2.

### D7 — harvested TURN credentials stay client-side

VK TURN urls/username/credential are harvested on-device (P4) and never
cross our API. The subscription metadata may carry a transport preference
hint later (`turntransport=tls` etc.); v1 clients use their own policy.

## Failure modes

- Mint endpoint unreachable / 404 (dead token): the client keeps any
  previously stored device peer; the fallback simply stays unavailable.
- Terminator down: shim stream establishment fails; failover evidence
  records it like any other transport failure. Multiple `term` entries allow
  client-side failover.
- Server restore: ensure-semantics — a client re-posting its deviceId+publicKey
  gets the same tunnel address back, so its stored configuration keeps working.
- Grant loss (`USE_VPN`): the subscription itself 404s and the reconcile sweep
  revokes all rows including device peers — uniform with vless.

## Security notes

- The device private key exists only in memory and in
  `EncryptedSubscriptionStore` on the device.
- No endpoint, token, key or secret values in logs or diagnostics — client
  and server log peer ids / device ids / lengths only.
- The per-user terminator secret in the subscription document is bearer
  material exactly like the vless UUIDs beside it; document handling rules
  (`no-store`, encrypted storage, no log) already cover it. Unlike the v1
  fleet secret, its blast radius is exactly one subscription.
- The fleet master key never appears in any document or client artifact: it
  lives only in the renderer environment and the terminator secret files.

## Out of scope here

- Terminator production hardening/systemd/secret rotation runbook (P6).
- `amneziawg-go` watchdog on the edge (P6).
- `PlexusVpnService` runtime integration (P5), failover evidence wiring (P5).
- Terminator-side per-user revocation beyond ban/token-rotation (a kid
  denylist is an optional later ops feature).
