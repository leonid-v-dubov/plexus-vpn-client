// Package cmdutil holds small shared helpers for the turnvk measurement
// command-line tools.
package cmdutil

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"strings"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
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

// FileCredentialProvider adapts a harvested credential JSON file to the
// engine credential-provider interface. Every rotation re-reads the file so
// an external harvester can replace it out of band.
type FileCredentialProvider struct {
	Path string
}

func (p FileCredentialProvider) Credentials(ctx context.Context) (client.Credential, error) {
	if err := ctx.Err(); err != nil {
		return client.Credential{}, err
	}
	credential, err := LoadCredential(p.Path)
	if err != nil {
		return client.Credential{}, err
	}
	if err := ctx.Err(); err != nil {
		return client.Credential{}, err
	}
	return client.Credential{Username: credential.Username, Password: credential.Credential}, nil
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
