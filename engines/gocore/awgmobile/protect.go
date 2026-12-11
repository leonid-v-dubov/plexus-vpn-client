package awgmobile

import (
	"errors"

	"github.com/amnezia-vpn/amneziawg-go/conn"
)

// SocketProtector excludes a socket from the VPN interface, typically via
// VpnService.protect(fd). It must return false when protection failed.
type SocketProtector interface {
	Protect(fd int) bool
}

// protectBoundSockets hands every UDP socket the bind opened to the
// protector. A nil protector is a no-op; callers are responsible for only
// allowing that when the endpoint is on loopback (the vkturn shim), which
// the VPN interface never captures.
func protectBoundSockets(bind conn.Bind, protector SocketProtector) error {
	if protector == nil {
		return nil
	}
	peek, ok := bind.(conn.PeekLookAtSocketFd)
	if !ok {
		return errors.New("bind does not expose its sockets")
	}
	for _, get := range []func() (int, error){peek.PeekLookAtSocketFd4, peek.PeekLookAtSocketFd6} {
		fd, err := get()
		if err != nil {
			continue // that address family is not bound
		}
		if !protector.Protect(fd) {
			return errors.New("socket protection refused")
		}
	}
	return nil
}
