package awgmobile

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"

	"golang.org/x/crypto/curve25519"
)

// GenerateKey returns a fresh x25519 keypair as JSON
// {"private": "<base64>", "public": "<base64>"} in the exact encoding
// AmneziaWG/wireguard configuration files use. The device assembles its
// tunnel config around the private key locally; only the public half is
// ever meant to leave the device.
func GenerateKey() (string, error) {
	var priv [32]byte
	if _, err := rand.Read(priv[:]); err != nil {
		return "", fmt.Errorf("randomness: %w", err)
	}
	pub, err := curve25519.X25519(priv[:], curve25519.Basepoint)
	if err != nil {
		return "", fmt.Errorf("public key: %w", err)
	}
	out, err := json.Marshal(struct {
		Private string `json:"private"`
		Public  string `json:"public"`
	}{
		Private: base64.StdEncoding.EncodeToString(priv[:]),
		Public:  base64.StdEncoding.EncodeToString(pub),
	})
	if err != nil {
		return "", err
	}
	return string(out), nil
}
