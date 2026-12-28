# Control-plane certificate pinning

The client pins the TLS roots it trusts for the whole `plexus.ing` tree
(`androidApp/src/main/res/xml/network_security_config.xml`). This document is
the rotation runbook — read it fully before touching the pin-set or the
server-side certificate authority choice.

## Why pinning exists here

The subscription/auth/feedback API is the one channel whose compromise hands
an attacker the entire fleet configuration. Any of the hundreds of
publicly-trusted CAs can mint a certificate for `plexus.ing` that every stock
Android device accepts; a state-level adversary coercing or compromising one
of them can serve poisoned subscriptions and redirect users to interceptor
servers. Pinning shrinks the trust surface from "any CA in the system store"
to exactly the roots listed in the pin-set.

The VPN tunnel itself never depends on these pins — reality carries its own
cryptography — so a client whose control plane is pinned out keeps its
existing tunnel and cached configuration. Only subscription refresh, auth and
feedback die. That asymmetry is deliberate: pinning can never strand a user
without a working VPN, only without control-plane updates.

## Current pin-set

| Pin | Root | Role |
|---|---|---|
| `C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=` | ISRG Root X1 (Let's Encrypt, RSA) | production |
| `diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=` | ISRG Root X2 (Let's Encrypt, ECDSA) | production chain failover |
| `hxqRlPTu1bMS/0DITB1SSu0vd4u/8l8TjPgfaAp63Gc=` | GTS Root R1 (Google Trust Services) | disaster backup |

Pins are root SPKI hashes, not leaf or intermediate pins: Let's Encrypt
rotates intermediates (YE1/YE2/… ) without notice, and leafs rotate every
90 days. Any chain terminating at a pinned root is accepted.

## Server-side contract

- Every TLS endpoint under `*.plexus.ing` that the client can talk to MUST
  serve a chain terminating at ISRG Root X1 or X2. Today Caddy/Let's Encrypt
  does exactly that; any move of a host behind a CDN or a different CA is a
  pinning incident, not a configuration detail.
- The GTS backup root is the pre-agreed failover: if Let's Encrypt ever
  becomes unusable for us (mass revocation, policy change, blocking of the
  ACME path), the server reissues under Google Trust Services (ACME, GTSR1)
  and **installed clients keep working with no app update**. For that to
  stay true, the backup pin must never be removed and the GTS ACME account
  must stay warm enough to issue within hours.

## Rotation procedure

Rotating means changing which roots the server chains to, or replacing a
pinned root in the client. The rules are ordering constraints, not
suggestions:

1. **Add before use.** A root the server does not yet chain to is added to
   the client pin-set first, in a released app version. Only after that
   version is the oldest still-supported release may the server start
   chaining to the new root.
2. **Overlap a full certificate lifetime.** Before removing a pin, every
   supported client version must have carried the replacement pin-set for at
   least 90 days (one full Let's Encrypt certificate lifetime), so no live
   install depends on the retiring root.
3. **Never drop the backup.** The pin-set always carries at least one root
   the server is *not* currently using. A pin-set of exactly the production
   chain turns every CA incident into an out-of-band-update incident.
4. **Removing the last pin of a root is a release-notes item.** Users on
   versions older than the removal lose control-plane access the moment the
   server chain no longer matches their pins; they keep their tunnels but
   must update the app out of band.

## What pinning deliberately does not cover

- The reality tunnel: independent cryptography, unaffected by CA compromise.
- Non-`plexus.ing` endpoints (there are none in the control plane today;
  adding one is a design decision that must revisit this document).
- Compromise of ISRG *and* GTS simultaneously — at that point the public CA
  system is the least of the fleet's problems.

## Verification after any change

1. Install a build with the new pin-set.
2. Confirm subscription refresh, sign-in and feedback all succeed (they all
   ride `api.plexus.ing` / `vpn.plexus.ing`).
3. Negative test: point the device at a mitmproxy-style intercepting proxy
   with its own CA trusted in the system store — control-plane requests must
   fail. If they succeed, the pin-set is not in effect.
