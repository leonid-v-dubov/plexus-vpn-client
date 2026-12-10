//go:build linux

package awgmobile

import (
	"encoding/json"
	"errors"
	"fmt"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"github.com/amnezia-vpn/amneziawg-go/tun"
)

// SocketProtector excludes a socket from the VPN interface, typically via
// VpnService.protect(fd). It must return false when protection failed.
type SocketProtector interface {
	Protect(fd int) bool
}

// Tunnel is a running AWG device on a VpnService TUN file descriptor.
type Tunnel struct {
	dev       *device.Device
	bind      conn.Bind
	protector SocketProtector
}

// StartTunnel takes ownership of tunFd (a detached VpnService descriptor),
// configures the device from a JSON Config and brings it up. The UDP sockets
// are passed to protector; a nil protector is only valid when the endpoint is
// on loopback (the vkturn shim), which the VPN interface never captures.
func StartTunnel(tunFd int, configJSON string, protector SocketProtector) (*Tunnel, error) {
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
	tunDev, _, err := tun.CreateUnmonitoredTUNFromFD(tunFd)
	if err != nil {
		return nil, fmt.Errorf("tun from fd: %w", err)
	}
	bind := conn.NewStdNetBind()
	t := &Tunnel{
		dev:       device.NewDevice(tunDev, bind, device.NewLogger(device.LogLevelError, "awg ")),
		bind:      bind,
		protector: protector,
	}
	if err := t.dev.IpcSet(uapi); err != nil {
		t.dev.Close()
		return nil, fmt.Errorf("ipc: %w", err)
	}
	if err := t.dev.Up(); err != nil {
		t.dev.Close()
		return nil, fmt.Errorf("up: %w", err)
	}
	if err := t.protectSockets(); err != nil {
		t.dev.Close()
		return nil, err
	}
	return t, nil
}

func (t *Tunnel) protectSockets() error {
	if t.protector == nil {
		return nil
	}
	peek, ok := t.bind.(conn.PeekLookAtSocketFd)
	if !ok {
		return errors.New("bind does not expose its sockets")
	}
	for _, get := range []func() (int, error){peek.PeekLookAtSocketFd4, peek.PeekLookAtSocketFd6} {
		fd, err := get()
		if err != nil {
			continue // that address family is not bound
		}
		if !t.protector.Protect(fd) {
			return errors.New("socket protection refused")
		}
	}
	return nil
}

// Rebind recreates the UDP sockets after an underlying network change and
// protects the new ones.
func (t *Tunnel) Rebind() error {
	if err := t.dev.BindUpdate(); err != nil {
		return err
	}
	return t.protectSockets()
}

// Stats returns {"rx_bytes","tx_bytes","last_handshake_sec"} as JSON. Key
// material from the device state never leaves this function.
func (t *Tunnel) Stats() (string, error) {
	state, err := t.dev.IpcGet()
	if err != nil {
		return "", err
	}
	return parseStats(state), nil
}

// Stop shuts the device down and closes the TUN descriptor.
func (t *Tunnel) Stop() {
	t.dev.Close()
}
