package awgmobile

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	wgtun "golang.zx2c4.com/wireguard/tun"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

const (
	// defaultSocksMTU matches the vkturn tunnel MTU: the outer path already
	// carries TURN+UDP overhead, so the netstack must not emit frames the
	// shim has to fragment.
	defaultSocksMTU = 880
	// defaultSocksResolver is queried over UDP/53 through the tunnel for
	// socks5 domain targets, so censored local DNS never decides routed
	// traffic.
	defaultSocksResolver = "1.1.1.1"
)

// netstackDevice adapts the upstream wireguard-go gvisor netstack device to
// the amneziawg-go tun.Device interface. Both modules ship identical Device
// contracts, but their Event types are distinct named types, so the event
// channel needs a translating goroutine. The upstream tun/netstack is used
// instead of the amneziawg-go fork because the fork's copy does not compile
// against any gvisor version obtainable as a plain module.
type netstackDevice struct {
	wgtun.Device
	events chan awgtun.Event
	done   chan struct{}
}

func wrapNetstackDevice(inner wgtun.Device) *netstackDevice {
	d := &netstackDevice{
		Device: inner,
		events: make(chan awgtun.Event, 10),
		done:   make(chan struct{}),
	}
	go func() {
		defer close(d.events)
		for {
			select {
			case ev, ok := <-inner.Events():
				if !ok {
					return
				}
				select {
				case d.events <- awgtun.Event(ev):
				case <-d.done:
					return
				}
			case <-d.done:
				return
			}
		}
	}()
	return d
}

func (d *netstackDevice) Events() <-chan awgtun.Event { return d.events }

func (d *netstackDevice) Close() error {
	select {
	case <-d.done:
	default:
		close(d.done)
	}
	return d.Device.Close()
}

// SocksHandle is a running AWG device serving an auth-less socks5 proxy on
// a loopback port, feeding xray's socks5 outbound in vkturn mode.
type SocksHandle struct {
	dev       *device.Device
	bind      conn.Bind
	protector SocketProtector
	server    *socksServer
	port      int
}

// StartSocks brings up an AWG device on an in-memory channel TUN backed by
// a gvisor netstack and serves socks5 on 127.0.0.1 with an OS-assigned
// port. CONNECT egresses as TCP and UDP ASSOCIATE as UDP through the
// tunnel; domain targets resolve via DNS/53 to the configured resolver
// inside the tunnel. Loopback binding is the security invariant: the proxy
// has no authentication and must never listen elsewhere. IPv4 tunnel
// addresses only for now — the netstack is created without a v6 address.
func StartSocks(configJSON string, protector SocketProtector) (*SocksHandle, error) {
	var cfg Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return nil, fmt.Errorf("parse config: %w", err)
	}
	uapi, err := uapiConfig(cfg)
	if err != nil {
		return nil, err
	}
	if protector == nil && !loopbackEndpoint(cfg.Endpoint) {
		return nil, errors.New("a socket protector is required for a non-loopback endpoint")
	}
	addr, err := socksTunnelAddr(cfg.Address)
	if err != nil {
		return nil, err
	}
	resolver := defaultSocksResolver
	if cfg.DNSResolver != "" {
		resolver = cfg.DNSResolver
	}
	resolverAddr, err := netip.ParseAddr(resolver)
	if err != nil || !resolverAddr.Is4() {
		return nil, fmt.Errorf("dns_resolver must be an IPv4 address: %s", resolver)
	}
	mtu := cfg.Mtu
	if mtu <= 0 {
		mtu = defaultSocksMTU
	}
	tunDev, nsNet, err := netstack.CreateNetTUN([]netip.Addr{addr}, []netip.Addr{resolverAddr}, mtu)
	if err != nil {
		return nil, fmt.Errorf("netstack tun: %w", err)
	}
	bind := conn.NewStdNetBind()
	dev := device.NewDevice(wrapNetstackDevice(tunDev), bind, device.NewLogger(device.LogLevelError, "awg "))
	if err := dev.IpcSet(uapi); err != nil {
		dev.Close()
		return nil, fmt.Errorf("ipc: %w", err)
	}
	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("up: %w", err)
	}
	if err := protectBoundSockets(bind, protector); err != nil {
		dev.Close()
		return nil, err
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		dev.Close()
		return nil, fmt.Errorf("socks listen: %w", err)
	}
	tcpAddr, ok := ln.Addr().(*net.TCPAddr)
	if !ok || !tcpAddr.IP.IsLoopback() {
		ln.Close()
		dev.Close()
		return nil, errors.New("socks listener is not bound to loopback")
	}
	server := newSocksServer(nsNet, ln)
	go server.serve()
	return &SocksHandle{
		dev:       dev,
		bind:      bind,
		protector: protector,
		server:    server,
		port:      tcpAddr.Port,
	}, nil
}

// socksTunnelAddr accepts the address field with or without a prefix
// length (the app emits "ip/prefix"). Only IPv4 is supported: the netstack
// is created with no v6 address and the proxy answers ATYP=0x04 with
// "address type not supported".
func socksTunnelAddr(raw string) (netip.Addr, error) {
	if addr, err := netip.ParseAddr(raw); err == nil {
		return ipv4Only(addr)
	}
	prefix, err := netip.ParsePrefix(raw)
	if err != nil {
		return netip.Addr{}, fmt.Errorf("tunnel address %q is not an IP or IP/prefix", raw)
	}
	return ipv4Only(prefix.Addr())
}

func ipv4Only(addr netip.Addr) (netip.Addr, error) {
	if !addr.Is4() {
		return netip.Addr{}, fmt.Errorf("tunnel address %s is not IPv4", addr)
	}
	return addr, nil
}

// Port is the loopback TCP port the socks5 proxy listens on.
func (h *SocksHandle) Port() int { return h.port }

// Rebind recreates the UDP sockets after an underlying network change and
// protects the new ones, same discipline as the tunnel mode.
func (h *SocksHandle) Rebind() error {
	if err := h.dev.BindUpdate(); err != nil {
		return err
	}
	return protectBoundSockets(h.bind, h.protector)
}

// Stats returns {"rx_bytes","tx_bytes","last_handshake_sec"} as JSON. Key
// material from the device state never leaves this function.
func (h *SocksHandle) Stats() (string, error) {
	state, err := h.dev.IpcGet()
	if err != nil {
		return "", err
	}
	return parseStats(state), nil
}

// Stop closes the socks listener and all in-flight proxy connections, then
// shuts the device and the netstack down.
func (h *SocksHandle) Stop() {
	h.server.close()
	h.dev.Close()
}
