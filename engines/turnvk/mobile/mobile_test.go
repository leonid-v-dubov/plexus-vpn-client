package turnvkmobile

import (
	"context"
	"encoding/json"
	"io"
	"log"
	"net"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
)

const (
	testSecret     = "turnvk-mobile-secret"
	testTURNUser   = "turnvk"
	testTURNSecret = "turnvk-mobile-turn-password"
)

func freeUDPPort(t *testing.T) int {
	t.Helper()
	conn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1")})
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	return conn.LocalAddr().(*net.UDPAddr).Port
}

// startTerminator runs an in-process TURN server plus terminator in echo
// mode and returns the shim config pointing at it.
func startTerminator(t *testing.T) ShimConfig {
	t.Helper()
	turnPort, terminatorPort := freeUDPPort(t), freeUDPPort(t)
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	go func() {
		_ = server.Run(ctx, server.Config{
			ListenAddr:     &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			Secret:         testSecret,
			TURNListenAddr: &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: turnPort},
			TURNRealm:      "turnvk.test",
			TURNUsername:   testTURNUser,
			TURNPassword:   testTURNSecret,
			Logger:         log.New(io.Discard, "", 0),
		})
	}()
	return ShimConfig{
		TURNServer: "turn:127.0.0.1:" + strconv.Itoa(turnPort),
		Secret:     testSecret,
		Peer:       "127.0.0.1:" + strconv.Itoa(terminatorPort),
		Streams:    1,
	}
}

func configJSON(t *testing.T, cfg ShimConfig) string {
	t.Helper()
	raw, err := json.Marshal(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return string(raw)
}

type countingProtector struct {
	calls atomic.Int32
	allow bool
}

func (p *countingProtector) Protect(fd int) bool {
	p.calls.Add(1)
	return p.allow
}

type staticCredentials struct {
	calls atomic.Int32
	json  string
}

func (c *staticCredentials) Credentials() (string, error) {
	c.calls.Add(1)
	return c.json, nil
}

type recordingListener struct {
	mu    sync.Mutex
	kinds []string
}

func (l *recordingListener) OnEvent(kind string, slot, generation, established, total int) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.kinds = append(l.kinds, kind)
}

func (l *recordingListener) has(kind string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range l.kinds {
		if k == kind {
			return true
		}
	}
	return false
}

func TestStartWithCallbacksCarriesDatagrams(t *testing.T) {
	cfg := startTerminator(t)
	protector := &countingProtector{allow: true}
	credentials := &staticCredentials{json: `{"username":"` + testTURNUser + `","credential":"` + testTURNSecret + `","urls":["turn:ignored"]}`}
	listener := &recordingListener{}

	shim, err := Start(configJSON(t, cfg), protector, credentials, listener)
	if err != nil {
		t.Fatal(err)
	}
	defer shim.Stop()
	if !shim.WaitEstablished(10000) {
		t.Fatal("pool did not establish")
	}

	conn, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shim.LocalPort()})
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	payload := []byte("awg-shaped-datagram")
	buf := make([]byte, 2048)
	deadline := time.Now().Add(8 * time.Second)
	for {
		if time.Now().After(deadline) {
			t.Fatal("no echo through shim")
		}
		if _, err := conn.Write(payload); err != nil {
			t.Fatal(err)
		}
		_ = conn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		n, err := conn.Read(buf)
		if err == nil && string(buf[:n]) == string(payload) {
			break
		}
	}

	if protector.calls.Load() == 0 {
		t.Error("TURN base socket was not passed to the protector")
	}
	if credentials.calls.Load() == 0 {
		t.Error("credential source was not consulted")
	}
	deadline = time.Now().Add(2 * time.Second)
	for !listener.has("established") && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if !listener.has("established") {
		t.Error("no established event delivered")
	}
}

func TestStartDirectUDPCarrierCarriesDatagrams(t *testing.T) {
	cfg := startTerminator(t)
	cfg.Carrier = "directudp"
	cfg.TURNServer = ""
	protector := &countingProtector{allow: true}
	credentials := &staticCredentials{json: `{"username":"unused","credential":"unused"}`}

	shim, err := Start(configJSON(t, cfg), protector, credentials, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer shim.Stop()
	if !shim.WaitEstablished(10000) {
		t.Fatal("pool did not establish over the direct carrier")
	}

	conn, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shim.LocalPort()})
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	payload := []byte("awg-shaped-datagram")
	buf := make([]byte, 2048)
	deadline := time.Now().Add(8 * time.Second)
	for {
		if time.Now().After(deadline) {
			t.Fatal("no echo through the direct carrier")
		}
		if _, err := conn.Write(payload); err != nil {
			t.Fatal(err)
		}
		_ = conn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		n, err := conn.Read(buf)
		if err == nil && string(buf[:n]) == string(payload) {
			break
		}
	}

	if protector.calls.Load() == 0 {
		t.Error("direct socket was not passed to the protector")
	}
	if credentials.calls.Load() != 0 {
		t.Error("direct carrier must never consult the credential source")
	}
}

func TestStartDirectUDPCarrierNeedsNoCredential(t *testing.T) {
	cfg := ShimConfig{Carrier: "directudp", Secret: "s", Peer: "127.0.0.1:1"}
	if _, err := Start(configJSON(t, cfg), nil, nil, nil); err != nil {
		// No user/pass and no credential source is valid for the direct
		// carrier; startup itself may proceed asynchronously.
		t.Fatalf("unexpected validation error: %v", err)
	}
}

func TestStartRejectsUnknownCarrier(t *testing.T) {
	cfg := ShimConfig{Carrier: "carrierpigeon", TURNServer: "127.0.0.1:3478", Secret: "s", Peer: "127.0.0.1:1", Username: "u", Password: "p"}
	if _, err := Start(configJSON(t, cfg), nil, nil, nil); err == nil {
		t.Fatal("expected an error for an unknown carrier")
	}
}

func TestRefusedProtectionPreventsStreams(t *testing.T) {
	cfg := startTerminator(t)
	cfg.Username, cfg.Password = testTURNUser, testTURNSecret
	protector := &countingProtector{allow: false}

	shim, err := Start(configJSON(t, cfg), protector, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer shim.Stop()
	if shim.WaitEstablished(1500) {
		t.Fatal("stream established over an unprotected socket")
	}
	if protector.calls.Load() == 0 {
		t.Fatal("protector was never asked")
	}
}

func TestStartRequiresCredentialWithoutSource(t *testing.T) {
	cfg := ShimConfig{TURNServer: "127.0.0.1:3478", Secret: "s", Peer: "127.0.0.1:1"}
	if _, err := Start(configJSON(t, cfg), nil, nil, nil); err == nil {
		t.Fatal("expected an error without user/pass and without a credential source")
	}
}

func TestParseCredential(t *testing.T) {
	cases := []struct {
		raw        string
		user, pass string
		ok         bool
	}{
		{`{"username":"u","credential":"p","urls":["turn:x"]}`, "u", "p", true},
		{`{"user":"u2","pass":"p2"}`, "u2", "p2", true},
		{`{"username":"u"}`, "", "", false},
		{`not json`, "", "", false},
	}
	for _, c := range cases {
		cred, err := parseCredential(c.raw)
		if (err == nil) != c.ok {
			t.Errorf("%q: err=%v, want ok=%v", c.raw, err, c.ok)
			continue
		}
		if c.ok && (cred.Username != c.user || cred.Password != c.pass) {
			t.Errorf("%q: got %q/%q", c.raw, cred.Username, cred.Password)
		}
	}
}
