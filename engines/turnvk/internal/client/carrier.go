package client

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"sync"
	"syscall"
	"time"

	"github.com/pion/turn/v5"
)

// CarrierLink is one datagram path toward the terminator. net.PacketConn is
// the deliberate common denominator for UDP, TURN relay allocations and future
// message-oriented carrier adapters. Describe is lifecycle metadata only; it
// must not include credentials or payload material.
type CarrierLink interface {
	net.PacketConn
	Describe() string
}

// CarrierOpenRequest describes one supervised stream establishment attempt.
// Slot is stable for the pool position; Generation increments for respawns and
// rotations. Composite carriers can use that metadata for deterministic
// pinning or rotation experiments without inferring state from call order.
type CarrierOpenRequest struct {
	Terminator *net.UDPAddr
	Slot       int
	Generation int
}

// Carrier opens one datagram path toward the terminator. The path is still
// shaped by the common DTLS/SRTP media layer above it; the carrier owns only
// how those datagrams reach the terminator address.
type Carrier interface {
	OpenLink(ctx context.Context, request CarrierOpenRequest) (CarrierLink, error)
}

// TURNCarrierConfig configures the VK-compatible TURN carrier. Credentials
// are resolved for every OpenLink call so rotations can observe fresh harvest
// results instead of pinning one allocation credential.
type TURNCarrierConfig struct {
	Server             string
	Username           string
	Password           string
	Realm              string
	Timeout            time.Duration
	UseTLS             bool
	UseTCP             bool
	ServerName         string
	CredentialProvider CredentialProvider
	SocketControl      func(network, address string, c syscall.RawConn) error
}

// NewTURNCarrier returns the standard TURN carrier used by the shim when
// Config.Carrier is nil.
func NewTURNCarrier(cfg TURNCarrierConfig) Carrier {
	if cfg.Timeout == 0 {
		cfg.Timeout = DefaultTURNTimeout
	}
	return &turnCarrier{cfg: cfg}
}

type turnCarrier struct {
	cfg TURNCarrierConfig
}

func (c *turnCarrier) OpenLink(ctx context.Context, _ CarrierOpenRequest) (CarrierLink, error) {
	credentialCtx, stopCredential := context.WithTimeout(ctx, c.cfg.Timeout)
	credential, err := c.credentials(credentialCtx)
	stopCredential()
	if err != nil {
		return nil, err
	}

	allocateCtx, stopAllocate := context.WithTimeout(ctx, c.cfg.Timeout)
	defer stopAllocate()

	base, err := openTURNBaseConn(ctx, c.cfg.Server, c.cfg.UseTLS, c.cfg.UseTCP, c.cfg.ServerName, c.cfg.SocketControl)
	if err != nil {
		return nil, err
	}
	client, err := turn.NewClient(&turn.ClientConfig{
		STUNServerAddr: c.cfg.Server,
		TURNServerAddr: c.cfg.Server,
		Username:       credential.Username,
		Password:       credential.Password,
		Realm:          c.cfg.Realm,
		Conn:           base,
		// The prototype carries IPv4 UDP peers only. Pinning the family
		// avoids a dual-stack Windows socket being inferred as an IPv6
		// allocation request, which a minimal IPv4 relay cannot satisfy.
		RequestedAddressFamily: turn.RequestedAddressFamilyIPv4,
	})
	if err != nil {
		_ = base.Close()
		return nil, err
	}
	if err := client.Listen(); err != nil {
		client.Close()
		_ = base.Close()
		return nil, err
	}
	relay, err := client.AllocateWithContext(allocateCtx)
	if err != nil {
		client.Close()
		_ = base.Close()
		return nil, err
	}
	return &turnLink{relay: relay, client: client, base: base}, nil
}

func (c *turnCarrier) credentials(ctx context.Context) (Credential, error) {
	if c.cfg.CredentialProvider == nil {
		if c.cfg.Username == "" || c.cfg.Password == "" {
			return Credential{}, errors.New("static TURN credential is incomplete")
		}
		return Credential{Username: c.cfg.Username, Password: c.cfg.Password}, nil
	}
	credential, err := c.cfg.CredentialProvider.Credentials(ctx)
	if err != nil {
		return Credential{}, fmt.Errorf("obtain TURN credential: %w", err)
	}
	if credential.Username == "" || credential.Password == "" {
		return Credential{}, errors.New("credential provider returned an incomplete TURN credential")
	}
	return credential, nil
}

func openTURNBaseConn(ctx context.Context, server string, useTLS, useTCP bool, serverName string, control func(network, address string, c syscall.RawConn) error) (net.PacketConn, error) {
	netDialer := &net.Dialer{Timeout: defaultDialTimeout, Control: control}
	if useTLS {
		dialer := &tls.Dialer{
			NetDialer: netDialer,
			Config:    &tls.Config{MinVersion: tls.VersionTLS12, ServerName: serverName},
		}
		conn, err := dialer.DialContext(ctx, "tcp", server)
		if err != nil {
			return nil, fmt.Errorf("dial tls turn: %w", err)
		}
		return turn.NewSTUNConn(conn), nil
	}
	if useTCP {
		conn, err := netDialer.DialContext(ctx, "tcp", server)
		if err != nil {
			return nil, fmt.Errorf("dial tcp turn: %w", err)
		}
		return turn.NewSTUNConn(conn), nil
	}
	return (&net.ListenConfig{Control: control}).ListenPacket(ctx, "udp", ":0")
}

// turnLink presents the TURN relay allocation as the single PacketConn owned
// by a media stream while keeping the control client and base transport alive
// for exactly the same lifetime.
type turnLink struct {
	relay  net.PacketConn
	client *turn.Client
	base   net.PacketConn

	closeOnce sync.Once
	closeErr  error
}

func (l *turnLink) ReadFrom(p []byte) (int, net.Addr, error)     { return l.relay.ReadFrom(p) }
func (l *turnLink) WriteTo(p []byte, addr net.Addr) (int, error) { return l.relay.WriteTo(p, addr) }
func (l *turnLink) LocalAddr() net.Addr                          { return l.relay.LocalAddr() }
func (l *turnLink) SetDeadline(t time.Time) error                { return l.relay.SetDeadline(t) }
func (l *turnLink) SetReadDeadline(t time.Time) error            { return l.relay.SetReadDeadline(t) }
func (l *turnLink) SetWriteDeadline(t time.Time) error           { return l.relay.SetWriteDeadline(t) }

func (l *turnLink) Close() error {
	l.closeOnce.Do(func() {
		if err := l.relay.Close(); err != nil {
			l.closeErr = err
		}
		l.client.Close()
		if err := l.base.Close(); err != nil && l.closeErr == nil {
			l.closeErr = err
		}
	})
	return l.closeErr
}

func (l *turnLink) Describe() string {
	if l.relay == nil || l.relay.LocalAddr() == nil {
		return "turn relay unknown"
	}
	return "turn relay " + l.relay.LocalAddr().String()
}

// NewDirectUDPCarrier returns a controlled carrier that sends the same media
// datagrams directly to the terminator without a TURN relay. It is primarily
// a test/control carrier; in a whitelist end-state a direct foreign path is
// not assumed to survive. Socket protection still applies because the direct
// socket leaves the device outside the tunnel.
func NewDirectUDPCarrier(control func(network, address string, c syscall.RawConn) error) Carrier {
	return directUDPCarrier{control: control}
}

type directUDPCarrier struct {
	control func(network, address string, c syscall.RawConn) error
}

func (c directUDPCarrier) OpenLink(ctx context.Context, request CarrierOpenRequest) (CarrierLink, error) {
	conn, err := (&net.ListenConfig{Control: c.control}).ListenPacket(ctx, "udp", ":0")
	if err != nil {
		return nil, err
	}
	return &directUDPLink{PacketConn: conn, terminator: request.Terminator}, nil
}

type directUDPLink struct {
	net.PacketConn
	terminator *net.UDPAddr
}

func (l *directUDPLink) Describe() string {
	local := "unknown"
	if l.PacketConn != nil && l.PacketConn.LocalAddr() != nil {
		local = l.PacketConn.LocalAddr().String()
	}
	remote := "unknown"
	if l.terminator != nil {
		remote = l.terminator.String()
	}
	return "direct udp " + local + "->" + remote
}
