package cmdutil

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

func TestFileCredentialProviderRereadsCredentialFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "credential.json")
	writeCredential := func(username, credential string) {
		t.Helper()
		body := []byte(`{"urls":["turn:127.0.0.1:3478"],"username":"` + username + `","credential":"` + credential + `"}`)
		if err := os.WriteFile(path, body, 0o600); err != nil {
			t.Fatal(err)
		}
	}

	writeCredential("first-user", "first-pass")
	provider := FileCredentialProvider{Path: path}
	first, err := provider.Credentials(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if first.Username != "first-user" || first.Password != "first-pass" {
		t.Fatalf("unexpected first credential: %+v", first)
	}

	writeCredential("second-user", "second-pass")
	second, err := provider.Credentials(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if second.Username != "second-user" || second.Password != "second-pass" {
		t.Fatalf("provider did not re-read credential file: %+v", second)
	}
}
