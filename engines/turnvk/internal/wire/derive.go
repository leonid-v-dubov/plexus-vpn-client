package wire

import (
	"crypto/hmac"
	"crypto/sha256"
)

// Per-user secret derivation chain (protocol v2):
//
//	master  — fleet master key, provisioned to the subscription renderer and
//	          the terminators only; never appears in subscription documents.
//	kid     — key locator: HMAC(master, "turnvk-kid-v1"  ‖ subscription-token)[:8]
//	usecret — user secret: HMAC(master, "turnvk-usec-v1" ‖ kid)
//
// The terminator only ever sees the kid inside a v2 hello and re-derives the
// user secret locally, so no per-user state needs synchronizing to the fleet.
// Rotating a subscription token re-keys that user; rotating the master key
// re-keys the fleet. A leaked document compromises exactly one user because
// the derivation is one-way.
const (
	keyIDDerivationLabel     = "turnvk-kid-v1"
	userSecretDerivationLabel = "turnvk-usec-v1"
)

// DeriveKeyID locates the per-user key for one subscription token. Only the
// subscription renderer calls this; terminators read the kid off the wire.
func DeriveKeyID(master, token []byte) [KidSize]byte {
	var kid [KidSize]byte
	mac := hmac.New(sha256.New, master)
	mac.Write([]byte(keyIDDerivationLabel))
	mac.Write(token)
	copy(kid[:], mac.Sum(nil))
	return kid
}

// DeriveUserSecret derives the per-user terminator secret from the master key
// and the key locator. Both the subscription renderer and the terminator run
// this same derivation.
func DeriveUserSecret(master, kid []byte) []byte {
	mac := hmac.New(sha256.New, master)
	mac.Write([]byte(userSecretDerivationLabel))
	mac.Write(kid)
	return mac.Sum(nil)
}
