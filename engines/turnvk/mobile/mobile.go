// Package turnvkmobile is the gomobile-facing surface of the vkturn shim.
//
// Spike scope: a static credential and a JSON config passed in memory. Socket
// protection, credential-provider callbacks and event delivery are added by
// the mobile API surface work; nothing here logs credential material.
package turnvkmobile

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strings"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
)

// ShimConfig is the JSON shape accepted by StartShim.
type ShimConfig struct {
	TURNServer string `json:"turn"`
	Username   string `json:"user"`
	Password   string `json:"pass"`
	Secret     string `json:"secret"`
	Peer       string `json:"peer"`
	Streams    int    `json:"streams"`
	UseTLS     bool   `json:"turn_tls"`
	UseTCP     bool   `json:"turn_tcp"`
	// DebugLog routes engine lifecycle logs (relay addresses, pool health;
	// never credentials) to stderr, which gomobile forwards to logcat.
	DebugLog bool `json:"debug_log"`
}

// Shim is a running local UDP shim bound to 127.0.0.1.
type Shim struct {
	shim *client.Shim
}

// StartShim starts a shim from a JSON ShimConfig and returns once the local
// listener is bound; streams are established asynchronously.
func StartShim(configJSON string) (*Shim, error) {
	var cfg ShimConfig
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return nil, fmt.Errorf("parse shim config: %w", err)
	}
	if cfg.TURNServer == "" || cfg.Username == "" || cfg.Password == "" || cfg.Secret == "" || cfg.Peer == "" {
		return nil, errors.New("shim config requires turn, user, pass, secret and peer")
	}
	serverAddr, err := net.ResolveUDPAddr("udp", cfg.Peer)
	if err != nil {
		return nil, fmt.Errorf("resolve peer: %w", err)
	}
	logger := log.New(io.Discard, "", 0)
	if cfg.DebugLog {
		logger = log.New(os.Stderr, "turnvk ", log.Lmicroseconds)
	}
	if cfg.Streams <= 0 {
		cfg.Streams = 2
	}
	shim, err := client.StartShim(context.Background(), client.Config{
		TURNServer:  strings.TrimPrefix(cfg.TURNServer, "turn:"),
		Username:    cfg.Username,
		Password:    cfg.Password,
		Secret:      cfg.Secret,
		ServerAddr:  serverAddr,
		ListenAddr:  &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)},
		StreamCount: cfg.Streams,
		UseTLS:      cfg.UseTLS,
		UseTCP:      cfg.UseTCP,
		TURNTimeout: 15 * time.Second,
		Logger:      logger,
	})
	if err != nil {
		return nil, err
	}
	return &Shim{shim: shim}, nil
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

// Stop closes the shim and waits for its goroutines.
func (s *Shim) Stop() {
	s.shim.Close()
	s.shim.Wait()
}
