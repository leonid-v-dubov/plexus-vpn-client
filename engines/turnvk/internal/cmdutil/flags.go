// Package cmdutil holds small shared helpers for the turnvk measurement
// command-line tools.
package cmdutil

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
)

// Credential is the harvested TURN credential JSON shape written by the
// harvest scripts.
type Credential struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username"`
	Credential string   `json:"credential"`
}

// LoadCredential reads a harvested credential JSON file.
func LoadCredential(path string) (Credential, error) {
	var c Credential
	raw, err := os.ReadFile(path)
	if err != nil {
		return c, fmt.Errorf("read credential file: %w", err)
	}
	if err := json.Unmarshal(raw, &c); err != nil {
		return c, fmt.Errorf("parse credential file: %w", err)
	}
	if len(c.URLs) == 0 || c.Username == "" || c.Credential == "" {
		return c, fmt.Errorf("credential file incomplete: urls=%d user=%t cred=%t", len(c.URLs), c.Username != "", c.Credential != "")
	}
	return c, nil
}

// ResolveSecret returns the shared secret from either the direct value or
// a file, preferring the file when both are set. File contents are trimmed
// of surrounding whitespace.
func ResolveSecret(secret, secretFile string) (string, error) {
	if secretFile == "" {
		return secret, nil
	}
	raw, err := os.ReadFile(secretFile)
	if err != nil {
		return "", fmt.Errorf("read secret file: %w", err)
	}
	return strings.TrimSpace(string(raw)), nil
}
