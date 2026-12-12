package awgmobile

import (
	"strings"
	"testing"
)

func TestParseStatsAllowlistsCounters(t *testing.T) {
	state := strings.Join([]string{
		"private_key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
		"listen_port=51820",
		"public_key=fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210",
		"last_handshake_time_sec=1765400000",
		"rx_bytes=1200",
		"tx_bytes=3400",
		"",
	}, "\n")
	got := parseStats(state)
	want := `{"rx_bytes":1200,"tx_bytes":3400,"last_handshake_sec":1765400000}`
	if got != want {
		t.Fatalf("got %s, want %s", got, want)
	}
	if strings.Contains(got, "0123456789abcdef") {
		t.Fatal("key material leaked into stats")
	}
}

func TestLoopbackEndpoint(t *testing.T) {
	for endpoint, want := range map[string]bool{
		"127.0.0.1:19305":   true,
		"[::1]:19305":       true,
		"203.0.113.10:51820": false,
		"example.org:51820": false,
		"garbage":           false,
	} {
		if got := loopbackEndpoint(endpoint); got != want {
			t.Errorf("%s: got %v, want %v", endpoint, got, want)
		}
	}
}

func TestUAPIConfigConvertsKeysAndObfuscation(t *testing.T) {
	uapi, err := uapiConfig(Config{
		PrivateKey: "7dT3zMJpCnSy8qZzwP+FjOjGktAkGwokkr5Uog7oXPA=",
		ServerPub:  "l6rE6nnJiwflEVL3Z7pta85HHwDAf6MSVUihP5Z5SFI=",
		Endpoint:   "127.0.0.1:19305",
		Jc:         8, Jmin: 47, Jmax: 295, S1: 96, S2: 17,
		H1: 406609121, H2: 1052012325, H3: 1026978903, H4: 564094504,
	})
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"jc=8\n", "s1=96\n", "h4=564094504\n", "endpoint=127.0.0.1:19305\n", "allowed_ip=0.0.0.0/0\n"} {
		if !strings.Contains(uapi, want) {
			t.Errorf("uapi missing %q", want)
		}
	}
	if strings.Contains(uapi, "=") && strings.Contains(uapi, "+") {
		t.Error("base64 key was not converted to hex")
	}
	if _, err := uapiConfig(Config{PrivateKey: "short", ServerPub: "x"}); err == nil {
		t.Error("expected an error for malformed keys")
	}
}

// TestSelfTestAcceptsCIDRAddress pins the minted device-state shape: the
// address arrives as "ip/prefix" exactly like the production tunnel config,
// so the selftest must not reject it at parse time.
func TestSelfTestAcceptsCIDRAddress(t *testing.T) {
	cfg := `{"private_key":"7dT3zMJpCnSy8qZzwP+FjOjGktAkGwokkr5Uog7oXPA=",` +
		`"address":"10.9.9.4/32","server_pub":"l6rE6nnJiwflEVL3Z7pta85HHwDAf6MSVUihP5Z5SFI=",` +
		`"endpoint":"127.0.0.1:19305"}`
	report := SelfTest(cfg, "127.0.0.1", 300)
	if strings.Contains(report, "tunnel address") {
		t.Fatalf("cidr-shaped minted address rejected: %s", report)
	}
}
