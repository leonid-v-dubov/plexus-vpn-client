// Package turnvkmobile is the gomobile-facing surface of the vkturn shim.
//
// The app supplies three callbacks: SocketProtector keeps every socket that
// leaves the device outside the VPN interface, CredentialSource hands out
// fresh TURN credentials for each allocation (harvest lives in the app), and
// EventListener receives lifecycle metadata. Configuration and credentials
// travel in memory as JSON; nothing here logs credential material.
package turnvkmobile

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strings"
	"syscall"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

// SocketProtector excludes a socket from the VPN interface, typically via
// VpnService.protect(fd). It must return false when protection failed.
type SocketProtector interface {
	Protect(fd int) bool
}

// CredentialSource returns a TURN credential as JSON, either the harvest
// shape {"username","credential"} or {"user","pass"}. It is called for every
// new allocation, including rotations, and may block while re-harvesting.
type CredentialSource interface {
	Credentials() (string, error)
}

// EventListener receives stream lifecycle metadata. Kind is one of
// "established", "died", "rotated", "rotation_failed".
type EventListener interface {
	OnEvent(kind string, slot int, generation int, established int, total int)
}

// ShimConfig is the JSON shape accepted by Start.
type ShimConfig struct {
	TURNServer string `json:"turn"`
	Username   string `json:"user"`
	Password   string `json:"pass"`
	// Secret is the application-level terminator secret. In protocol v2 (kid
	// present) it is the base64-encoded per-user secret exactly as the
	// subscription line publishes it; the raw 32 bytes key the hello proof.
	// In the legacy v1 measurement harness it is the raw secret string.
	Secret     string `json:"secret"`
	// Kid is the protocol-v2 key locator as 16 lowercase hex chars (8 bytes),
	// empty selects the legacy v1 measurement-harness hello.
	Kid string `json:"kid"`
	// CertFP pins the terminator media certificate: SHA-256 of the leaf DER
	// as lowercase hex, exactly as the subscription metadata publishes it.
	// Empty keeps the measurement harness unpinned; production configs built
	// from v2 subscription metadata always carry it.
	CertFP     string `json:"certfp"`
	Peer       string `json:"peer"`
	Streams    int    `json:"streams"`
	UseTLS     bool   `json:"turn_tls"`
	UseTCP     bool   `json:"turn_tcp"`
	TURNSNI    string `json:"turn_sni"`
	// Carrier selects the datagram carrier: empty/"turn" is the default TURN
	// relay carrier, "directudp" reaches the terminator directly without any
	// relay or credential. Anything else is a config error.
	Carrier string `json:"carrier"`
	// DebugLog routes engine lifecycle logs (relay addresses, pool health;
	// never credentials) to stderr, which gomobile forwards to logcat.
	DebugLog bool `json:"debug_log"`
}

// Shim is a running local UDP shim bound to 127.0.0.1.
type Shim struct {
	shim *client.Shim
	done chan struct{}
}

// StartShim starts a shim without callbacks (static credential, unprotected
// sockets). It is meant for self-tests run while no VPN is active.
func StartShim(configJSON string) (*Shim, error) {
	return Start(configJSON, nil, nil, nil)
}

// Start starts a shim and returns once the local listener is bound; streams
// are established asynchronously. Any callback may be nil.
func Start(configJSON string, protector SocketProtector, credentials CredentialSource, events EventListener) (*Shim, error) {
	var cfg ShimConfig
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return nil, fmt.Errorf("parse shim config: %w", err)
	}
	directUDP := cfg.Carrier == "directudp"
	if cfg.Carrier != "" && !directUDP && cfg.Carrier != "turn" {
		return nil, fmt.Errorf("unknown carrier %q", cfg.Carrier)
	}
	if cfg.Secret == "" || cfg.Peer == "" {
		return nil, errors.New("shim config requires secret and peer")
	}
	var kid [wire.KidSize]byte
	if cfg.Kid != "" {
		raw, err := hex.DecodeString(cfg.Kid)
		if err != nil || len(raw) != wire.KidSize {
			return nil, fmt.Errorf("kid must be %d lowercase hex chars", wire.KidSize*2)
		}
		copy(kid[:], raw)
	}
	secret := cfg.Secret
	if cfg.Kid != "" {
		// Protocol v2 publishes the per-user secret base64-encoded in the
		// subscription line (vkturn-config-delivery.md), while the hello
		// proof keys HMAC with the raw 32 bytes the terminator derives.
		rawSecret, err := base64.StdEncoding.DecodeString(cfg.Secret)
		if err != nil || len(rawSecret) != 32 {
			return nil, errors.New("v2 secret must be the base64 of the 32-byte per-user secret")
		}
		secret = string(rawSecret)
	}
	var certFP []byte
	if cfg.CertFP != "" {
		raw, err := hex.DecodeString(cfg.CertFP)
		if err != nil || len(raw) != 32 {
			return nil, errors.New("certfp must be 64 lowercase hex chars (SHA-256)")
		}
		certFP = raw
	}
	if !directUDP && cfg.TURNServer == "" {
		return nil, errors.New("shim config requires turn for the turn carrier")
	}
	if !directUDP && credentials == nil && (cfg.Username == "" || cfg.Password == "") {
		return nil, errors.New("shim config requires user and pass without a credential source")
	}
	serverAddr, err := net.ResolveUDPAddr("udp", cfg.Peer)
	if err != nil {
		return nil, fmt.Errorf("resolve peer: %w", err)
	}
	if cfg.Streams <= 0 {
		cfg.Streams = 2
	}
	logger := log.New(io.Discard, "", 0)
	if cfg.DebugLog {
		logger = log.New(os.Stderr, "turnvk ", log.Lmicroseconds)
	}
	clientCfg := client.Config{
		TURNServer:     strings.TrimPrefix(cfg.TURNServer, "turn:"),
		Username:       cfg.Username,
		Password:       cfg.Password,
		Secret:         secret,
		Kid:            kid,
		CertFP:         certFP,
		ServerAddr:     serverAddr,
		ListenAddr:     &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)},
		StreamCount:    cfg.Streams,
		UseTLS:         cfg.UseTLS,
		UseTCP:         cfg.UseTCP,
		TURNServerName: cfg.TURNSNI,
		TURNTimeout:    15 * time.Second,
		Logger:         logger,
	}
	if protector != nil {
		clientCfg.SocketControl = protectControl(protector)
	}
	if directUDP {
		clientCfg.Carrier = client.NewDirectUDPCarrier(clientCfg.SocketControl)
	}
	if credentials != nil {
		clientCfg.CredentialProvider = credentialAdapter{source: credentials}
	}
	var eventCh chan client.ShimEvent
	if events != nil {
		eventCh = make(chan client.ShimEvent, 32)
		clientCfg.Events = eventCh
	}
	shim, err := client.StartShim(context.Background(), clientCfg)
	if err != nil {
		return nil, err
	}
	s := &Shim{shim: shim, done: make(chan struct{})}
	if events != nil {
		go s.forwardEvents(eventCh, events)
	} else {
		close(s.done)
	}
	return s, nil
}

func protectControl(protector SocketProtector) func(network, address string, c syscall.RawConn) error {
	return func(network, address string, c syscall.RawConn) error {
		protected := false
		if err := c.Control(func(fd uintptr) { protected = protector.Protect(int(fd)) }); err != nil {
			return err
		}
		if !protected {
			return fmt.Errorf("socket protection refused for %s", network)
		}
		return nil
	}
}

type credentialAdapter struct {
	source CredentialSource
}

func (a credentialAdapter) Credentials(context.Context) (client.Credential, error) {
	raw, err := a.source.Credentials()
	if err != nil {
		return client.Credential{}, err
	}
	return parseCredential(raw)
}

func parseCredential(raw string) (client.Credential, error) {
	var c struct {
		Username   string `json:"username"`
		Credential string `json:"credential"`
		User       string `json:"user"`
		Pass       string `json:"pass"`
	}
	if err := json.Unmarshal([]byte(raw), &c); err != nil {
		return client.Credential{}, fmt.Errorf("parse credential: %w", err)
	}
	cred := client.Credential{Username: c.Username, Password: c.Credential}
	if cred.Username == "" {
		cred = client.Credential{Username: c.User, Password: c.Pass}
	}
	if cred.Username == "" || cred.Password == "" {
		return client.Credential{}, errors.New("credential requires username and password")
	}
	return cred, nil
}

func (s *Shim) forwardEvents(ch <-chan client.ShimEvent, listener EventListener) {
	defer close(s.done)
	for {
		select {
		case ev := <-ch:
			health := s.shim.PoolHealth()
			listener.OnEvent(eventKind(ev.Type), ev.Slot, ev.Generation, health.Established, health.Total)
		case <-s.shim.Done():
			return
		}
	}
}

func eventKind(t client.ShimEventType) string {
	switch t {
	case client.ShimEventStreamEstablished:
		return "established"
	case client.ShimEventStreamDied:
		return "died"
	case client.ShimEventRotationCutover:
		return "rotated"
	case client.ShimEventRotationFailed:
		return "rotation_failed"
	}
	return "unknown"
}

// LocalPort is the 127.0.0.1 UDP port the tunnel endpoint should target.
func (s *Shim) LocalPort() int {
	return s.shim.LocalAddr().(*net.UDPAddr).Port
}

// Established reports how many pool streams currently carry traffic.
func (s *Shim) Established() int { return s.shim.PoolHealth().Established }

// Total reports the configured pool size.
func (s *Shim) Total() int { return s.shim.PoolHealth().Total }

// WaitEstablished blocks until at least one stream is up or the timeout
// elapses, and reports whether the pool became usable.
func (s *Shim) WaitEstablished(timeoutMs int) bool {
	deadline := time.Now().Add(time.Duration(timeoutMs) * time.Millisecond)
	for time.Now().Before(deadline) {
		if s.Established() > 0 {
			return true
		}
		select {
		case <-s.shim.Done():
			return false
		case <-time.After(100 * time.Millisecond):
		}
	}
	return s.Established() > 0
}

// Stop closes the shim and waits for its goroutines, including event delivery.
func (s *Shim) Stop() {
	s.shim.Close()
	s.shim.Wait()
	<-s.done
}
