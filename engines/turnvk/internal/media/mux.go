package media

import "net"

type packetClass int

const (
	classUnknown packetClass = iota
	classDTLS
	classSRTP
)

func classifyPacket(data []byte) packetClass {
	if len(data) == 0 {
		return classUnknown
	}
	switch b := data[0]; {
	case b >= 20 && b <= 63:
		return classDTLS
	case b >= 128 && b <= 191:
		return classSRTP
	default:
		return classUnknown
	}
}

// Mux separates the two media-plane protocols sharing one datagram channel.
// RFC 7983-style first-byte discrimination is sufficient here because this
// channel carries only DTLS records and RTP packets.
type Mux struct {
	base net.PacketConn
	DTLS *filteredPacketConn
	SRTP *filteredPacketConn
	done chan struct{}
}

func NewMux(base net.PacketConn, peer net.Addr) *Mux {
	return &Mux{
		base: base,
		DTLS: newFilteredPacketConn(base, peer),
		SRTP: newFilteredPacketConn(base, peer),
		done: make(chan struct{}),
	}
}

func (m *Mux) Start() {
	go m.readLoop()
}

func (m *Mux) Done() <-chan struct{} { return m.done }

func (m *Mux) Close() {
	_ = m.DTLS.Close()
	_ = m.SRTP.Close()
}

func (m *Mux) readLoop() {
	defer close(m.done)
	buf := make([]byte, 65535)
	for {
		n, from, err := m.base.ReadFrom(buf)
		if err != nil {
			_ = m.DTLS.Close()
			_ = m.SRTP.Close()
			return
		}
		data := buf[:n]
		switch classifyPacket(data) {
		case classDTLS:
			m.DTLS.deliver(data, from)
		case classSRTP:
			m.SRTP.deliver(data, from)
		}
	}
}
