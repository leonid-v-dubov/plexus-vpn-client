package media

import (
	"errors"
	"net"
	"os"
	"sync"
	"sync/atomic"
	"time"
)

var errFilteredConnClosed = errors.New("filtered packet conn closed")

type inboundPacket struct {
	data []byte
	from net.Addr
}

// filteredPacketConn is a fixed-peer datagram view over a shared PacketConn.
// It deliberately does not close the base connection: the mux owner retains
// that lifecycle. Read deadlines are real because pion/dtls depends on them
// for handshake retransmission timing.
type filteredPacketConn struct {
	base net.PacketConn
	peer net.Addr

	inbound chan inboundPacket

	mu           sync.Mutex
	readDeadline time.Time
	wake         chan struct{}
	closed       bool
	closeCh      chan struct{}

	dropped atomic.Uint64
}

func newFilteredPacketConn(base net.PacketConn, peer net.Addr) *filteredPacketConn {
	return &filteredPacketConn{
		base:    base,
		peer:    peer,
		inbound: make(chan inboundPacket, 1024),
		wake:    make(chan struct{}),
		closeCh: make(chan struct{}),
	}
}

func (c *filteredPacketConn) deliver(data []byte, from net.Addr) {
	copied := append([]byte(nil), data...)
	select {
	case c.inbound <- inboundPacket{data: copied, from: from}:
	default:
		c.dropped.Add(1)
	}
}

// Deliver injects a packet that was demultiplexed by an outer dispatcher.
// Terminator sessions use this because one UDP socket serves many media peers;
// client-side muxes use the internal deliver path instead.
func (c *filteredPacketConn) Deliver(data []byte, from net.Addr) {
	c.deliver(data, from)
}

func (c *filteredPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	for {
		c.mu.Lock()
		if c.closed {
			c.mu.Unlock()
			return 0, nil, errFilteredConnClosed
		}
		deadline := c.readDeadline
		wake := c.wake
		c.mu.Unlock()

		var timeout <-chan time.Time
		var timer *time.Timer
		if !deadline.IsZero() {
			d := time.Until(deadline)
			if d <= 0 {
				return 0, nil, &net.OpError{Op: "read", Net: c.base.LocalAddr().Network(), Addr: c.base.LocalAddr(), Err: os.ErrDeadlineExceeded}
			}
			timer = time.NewTimer(d)
			timeout = timer.C
		}

		select {
		case pkt := <-c.inbound:
			if timer != nil {
				timer.Stop()
			}
			n := copy(p, pkt.data)
			if n < len(pkt.data) {
				return 0, nil, &net.OpError{Op: "read", Net: c.base.LocalAddr().Network(), Addr: c.base.LocalAddr(), Err: errors.New("short buffer")}
			}
			return n, pkt.from, nil
		case <-wake:
			if timer != nil {
				timer.Stop()
			}
			continue
		case <-c.closeCh:
			if timer != nil {
				timer.Stop()
			}
			return 0, nil, errFilteredConnClosed
		case <-timeout:
			return 0, nil, &net.OpError{Op: "read", Net: c.base.LocalAddr().Network(), Addr: c.base.LocalAddr(), Err: os.ErrDeadlineExceeded}
		}
	}
}

func (c *filteredPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
	if addr != nil && addr.String() != c.peer.String() {
		return 0, errors.New("fixed-peer packet conn received a different destination")
	}
	return c.base.WriteTo(p, c.peer)
}

func (c *filteredPacketConn) Close() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return nil
	}
	c.closed = true
	close(c.closeCh)
	close(c.wake)
	return nil
}

func (c *filteredPacketConn) LocalAddr() net.Addr { return c.base.LocalAddr() }

func (c *filteredPacketConn) SetDeadline(t time.Time) error {
	_ = c.SetWriteDeadline(t)
	return c.SetReadDeadline(t)
}

func (c *filteredPacketConn) SetReadDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return errFilteredConnClosed
	}
	c.readDeadline = t
	close(c.wake)
	c.wake = make(chan struct{})
	return nil
}

func (c *filteredPacketConn) SetWriteDeadline(time.Time) error { return nil }
