package awgmobile

import (
	"encoding/base64"
	"encoding/json"
	"testing"

	"golang.org/x/crypto/curve25519"
)

func TestGenerateKeyShapeAndConsistency(t *testing.T) {
	raw, err := GenerateKey()
	if err != nil {
		t.Fatalf("generate: %v", err)
	}
	var pair struct {
		Private string `json:"private"`
		Public  string `json:"public"`
	}
	if err := json.Unmarshal([]byte(raw), &pair); err != nil {
		t.Fatalf("json: %v", err)
	}
	priv, err := base64.StdEncoding.DecodeString(pair.Private)
	if err != nil || len(priv) != 32 {
		t.Fatalf("private key must decode to 32 bytes: len=%d err=%v", len(priv), err)
	}
	pub, err := base64.StdEncoding.DecodeString(pair.Public)
	if err != nil || len(pub) != 32 {
		t.Fatalf("public key must decode to 32 bytes: len=%d err=%v", len(pub), err)
	}
	want, err := curve25519.X25519(priv, curve25519.Basepoint)
	if err != nil {
		t.Fatalf("x25519: %v", err)
	}
	if string(want) != string(pub) {
		t.Fatal("public key must be the x25519 basepoint multiplication of the private key")
	}
}

func TestGenerateKeyIsRandom(t *testing.T) {
	a, errA := GenerateKey()
	b, errB := GenerateKey()
	if errA != nil || errB != nil {
		t.Fatalf("generate: %v %v", errA, errB)
	}
	if a == b {
		t.Fatal("two consecutive keypairs must differ")
	}
}

// RFC 7748 section 5.2: Alice's keypair guards against a byte-order or
// input misuse of the curve API.
func TestX25519Rfc7748Vector(t *testing.T) {
	scalar := [32]byte{0x77, 0x07, 0x6d, 0x0a, 0x73, 0x18, 0xa5, 0x7d, 0x3c, 0x16, 0xc1, 0x72, 0x51, 0xb2, 0x66, 0x45, 0xdf, 0x4c, 0x2f, 0x87, 0xeb, 0xc0, 0x99, 0x2a, 0xb1, 0x77, 0xfb, 0xa5, 0x1d, 0xb9, 0x2c, 0x2a}
	pub, err := curve25519.X25519(scalar[:], curve25519.Basepoint)
	if err != nil {
		t.Fatalf("x25519: %v", err)
	}
	want := [32]byte{0x85, 0x20, 0xf0, 0x09, 0x89, 0x30, 0xa7, 0x54, 0x74, 0x8b, 0x7d, 0xdc, 0xb4, 0x3e, 0xf7, 0x5a, 0x0d, 0xbf, 0x3a, 0x0d, 0x26, 0x38, 0x1a, 0xf4, 0xeb, 0xa4, 0xa9, 0x8e, 0xaa, 0x9b, 0x4e, 0x6a}
	if string(pub) != string(want[:]) {
		t.Fatal("x25519 basepoint multiplication does not match RFC 7748")
	}
}
