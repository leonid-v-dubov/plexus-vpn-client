package awgmobile

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"

	"golang.zx2c4.com/wireguard/tun/netstack"
)

const (
	// socksHandshakeTimeout bounds the greeting+request phase so an idle
	// loopback client cannot hold a handler slot forever.
	socksHandshakeTimeout = 30 * time.Second
	// socksDialTimeout bounds a tunnel CONNECT, including a cold AWG
	// handshake.
	socksDialTimeout = 30 * time.Second
	// udpSessionIdle retires a UDP ASSOCIATE NAT entry with no inbound
	// traffic for this long.
	udpSessionIdle = 2 * time.Minute
	// udpMaxSessions bounds the NAT entries one association may open.
	udpMaxSessions = 256
	udpBufSize     = 64 * 1024
)

const (
	socksVer5      = 0x05
	socksNoMethods = 0xff

	socksCmdConnect = 0x01
	socksCmdUDP     = 0x03

	socksAtypV4     = 0x01
	socksAtypDomain = 0x03
	socksAtypV6     = 0x04

	socksRepOK              = 0x00
	socksRepGeneral         = 0x01
	socksRepHostUnreachable = 0x04
	socksRepRefused         = 0x05
	socksRepCmdUnsupported  = 0x07
	socksRepAtypUnsupported = 0x08
)

// socksServer is a minimal RFC 1928 socks5 proxy whose egress dialer is a
// gvisor netstack living inside the AWG channel TUN. It has no
// authentication: the loopback listener is the security boundary.
type socksServer struct {
	ns       *netstack.Net
	listener net.Listener
	ctx      context.Context
	cancel   context.CancelFunc
	wg       sync.WaitGroup

	mu     sync.Mutex
	closed bool
	conns  map[net.Conn]struct{}
}

func newSocksServer(ns *netstack.Net, listener net.Listener) *socksServer {
	ctx, cancel := context.WithCancel(context.Background())
	return &socksServer{
		ns:       ns,
		listener: listener,
		ctx:      ctx,
		cancel:   cancel,
		conns:    make(map[net.Conn]struct{}),
	}
}

// close stops accepting, drops every tracked connection and waits for the
// handlers to unwind. Idempotent.
func (s *socksServer) close() {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return
	}
	s.closed = true
	conns := make([]net.Conn, 0, len(s.conns))
	for c := range s.conns {
		conns = append(conns, c)
	}
	s.mu.Unlock()
	s.cancel()
	s.listener.Close()
	for _, c := range conns {
		c.Close()
	}
	s.wg.Wait()
}

func (s *socksServer) serve() {
	for {
		c, err := s.listener.Accept()
		if err != nil {
			return
		}
		if !s.track(c) {
			c.Close()
			continue
		}
		s.wg.Add(1)
		go func() {
			defer s.wg.Done()
			s.serveConn(c)
		}()
	}
}

func (s *socksServer) track(c net.Conn) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed {
		return false
	}
	s.conns[c] = struct{}{}
	return true
}

func (s *socksServer) untrack(c net.Conn) {
	s.mu.Lock()
	delete(s.conns, c)
	s.mu.Unlock()
}

func (s *socksServer) serveConn(c net.Conn) {
	defer s.untrack(c)
	defer c.Close()
	if err := c.SetReadDeadline(time.Now().Add(socksHandshakeTimeout)); err != nil {
		return
	}
	cmd, dst, err := s.readRequest(c)
	if err != nil {
		return
	}
	if err := c.SetReadDeadline(time.Time{}); err != nil {
		return
	}
	switch cmd {
	case socksCmdConnect:
		s.handleConnect(c, dst)
	case socksCmdUDP:
		s.handleAssociate(c)
	default:
		writeSocksReply(c, socksRepCmdUnsupported, netip.AddrPort{})
	}
}

// socksTarget is the request destination: either a literal IP or a domain
// name to resolve through the tunnel.
type socksTarget struct {
	addr   netip.Addr // valid iff domain == ""
	domain string
	port   uint16
}

func (s *socksServer) readRequest(c net.Conn) (byte, socksTarget, error) {
	var head [2]byte
	if _, err := io.ReadFull(c, head[:]); err != nil {
		return 0, socksTarget{}, err
	}
	if head[0] != socksVer5 || head[1] == 0 {
		return 0, socksTarget{}, errors.New("bad socks greeting")
	}
	methods := make([]byte, int(head[1]))
	if _, err := io.ReadFull(c, methods); err != nil {
		return 0, socksTarget{}, err
	}
	ok := false
	for _, m := range methods {
		if m == 0x00 {
			ok = true
			break
		}
	}
	if !ok {
		c.Write([]byte{socksVer5, socksNoMethods})
		return 0, socksTarget{}, errors.New("client offers no acceptable auth method")
	}
	if _, err := c.Write([]byte{socksVer5, 0x00}); err != nil {
		return 0, socksTarget{}, err
	}

	var req [4]byte
	if _, err := io.ReadFull(c, req[:]); err != nil {
		return 0, socksTarget{}, err
	}
	if req[0] != socksVer5 {
		return 0, socksTarget{}, errors.New("bad socks request version")
	}
	var target socksTarget
	switch req[3] {
	case socksAtypV4:
		var raw [4]byte
		if _, err := io.ReadFull(c, raw[:]); err != nil {
			return 0, socksTarget{}, err
		}
		target.addr = netip.AddrFrom4(raw)
	case socksAtypV6:
		var raw [16]byte
		if _, err := io.ReadFull(c, raw[:]); err != nil {
			return 0, socksTarget{}, err
		}
		target.addr = netip.AddrFrom16(raw)
	case socksAtypDomain:
		var l [1]byte
		if _, err := io.ReadFull(c, l[:]); err != nil || l[0] == 0 {
			return 0, socksTarget{}, errors.New("bad domain length")
		}
		name := make([]byte, int(l[0]))
		if _, err := io.ReadFull(c, name); err != nil {
			return 0, socksTarget{}, err
		}
		target.domain = string(name)
	default:
		writeSocksReply(c, socksRepAtypUnsupported, netip.AddrPort{})
		return 0, socksTarget{}, errors.New("unsupported address type")
	}
	var portRaw [2]byte
	if _, err := io.ReadFull(c, portRaw[:]); err != nil {
		return 0, socksTarget{}, err
	}
	target.port = binary.BigEndian.Uint16(portRaw[:])
	return req[1], target, nil
}

// resolve turns a target into a tunnel address. Domain names go through
// DNS/53 inside the tunnel so censored local DNS never decides routed
// traffic.
func (s *socksServer) resolve(ctx context.Context, target socksTarget) (netip.AddrPort, byte) {
	if target.domain != "" {
		addrs, err := s.ns.LookupContextHost(ctx, target.domain)
		if err != nil {
			return netip.AddrPort{}, socksRepHostUnreachable
		}
		for _, a := range addrs {
			if ip, err := netip.ParseAddr(a); err == nil && ip.Is4() {
				return netip.AddrPortFrom(ip, target.port), socksRepOK
			}
		}
		return netip.AddrPort{}, socksRepHostUnreachable
	}
	if !target.addr.Is4() {
		return netip.AddrPort{}, socksRepAtypUnsupported
	}
	return netip.AddrPortFrom(target.addr, target.port), socksRepOK
}

func (s *socksServer) handleConnect(c net.Conn, target socksTarget) {
	dctx, cancel := context.WithTimeout(s.ctx, socksDialTimeout)
	defer cancel()
	ap, rep := s.resolve(dctx, target)
	if rep != socksRepOK {
		writeSocksReply(c, rep, netip.AddrPort{})
		return
	}
	remote, err := s.ns.DialContextTCPAddrPort(dctx, ap)
	if err != nil {
		writeSocksReply(c, socksRepRefused, netip.AddrPort{})
		return
	}
	if !s.track(remote) {
		remote.Close()
		return
	}
	defer s.untrack(remote)
	defer remote.Close()
	if err := writeSocksReply(c, socksRepOK, netip.AddrPort{}); err != nil {
		return
	}
	relayTCP(c, remote)
}

// relayTCP copies in both directions with half-close semantics: an EOF on
// one side propagates a write-close to the peer while the reverse copy
// keeps draining.
func relayTCP(a, b net.Conn) {
	done := make(chan struct{}, 2)
	cp := func(dst, src net.Conn) {
		io.Copy(dst, src)
		if w, ok := dst.(interface{ CloseWrite() error }); ok {
			w.CloseWrite()
		} else {
			dst.Close()
		}
		done <- struct{}{}
	}
	go cp(b, a)
	go cp(a, b)
	<-done
	<-done
}

// udpSession is one NAT entry of an association: a connected netstack UDP
// socket plus a goroutine that wraps replies back into socks datagrams.
// Idle retirement rides on conn read deadlines refreshed by both the
// client-facing write path and this pump.
type udpSession struct {
	dst  netip.AddrPort
	conn net.Conn
}

// handleAssociate runs UDP ASSOCIATE until the control connection closes
// (RFC 1928 teardown), the listener dies, or the server stops.
func (s *socksServer) handleAssociate(c net.Conn) {
	relay, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		writeSocksReply(c, socksRepGeneral, netip.AddrPort{})
		return
	}
	defer relay.Close()
	relayAddr, ok := relay.LocalAddr().(*net.UDPAddr)
	if !ok {
		writeSocksReply(c, socksRepGeneral, netip.AddrPort{})
		return
	}
	bnd, _ := netip.AddrFromSlice(relayAddr.IP)
	if err := writeSocksReply(c, socksRepOK, netip.AddrPortFrom(bnd, uint16(relayAddr.Port))); err != nil {
		return
	}

	var mu sync.Mutex
	sessions := make(map[netip.AddrPort]*udpSession)
	var assocWG sync.WaitGroup
	defer func() {
		mu.Lock()
		for _, sess := range sessions {
			sess.conn.Close()
		}
		mu.Unlock()
		assocWG.Wait()
	}()

	// RFC 1928: the association ends when the control TCP connection does.
	go func() {
		var scratch [64]byte
		for {
			if _, err := c.Read(scratch[:]); err != nil {
				relay.Close()
				return
			}
		}
	}()

	var clientAddr *net.UDPAddr
	buf := make([]byte, udpBufSize)
	for {
		n, src, err := relay.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if !src.IP.IsLoopback() {
			continue
		}
		if clientAddr == nil {
			clientAddr = src // pin the first sender; loopback-only by check above
		} else if src.Port != clientAddr.Port || !src.IP.Equal(clientAddr.IP) {
			continue
		}
		dst, payload, ok := s.parseUDPDatagram(buf[:n])
		if !ok {
			continue
		}
		mu.Lock()
		sess := sessions[dst]
		if sess == nil {
			if len(sessions) >= udpMaxSessions {
				mu.Unlock()
				continue
			}
			conn, err := s.ns.DialUDPAddrPort(netip.AddrPort{}, dst)
			if err != nil {
				mu.Unlock()
				continue
			}
			sess = &udpSession{dst: dst, conn: conn}
			sessions[dst] = sess
			assocWG.Add(1)
			go s.udpPump(sess, relay, clientAddr, &mu, sessions, &assocWG)
		}
		mu.Unlock()
		// Refresh the idle deadline for both directions.
		sess.conn.SetReadDeadline(time.Now().Add(udpSessionIdle))
		sess.conn.Write(payload)
	}
}

// udpPump reads replies from one NAT session and forwards them to the
// client wrapped in a socks UDP header. It retires the session on error or
// idle timeout.
func (s *socksServer) udpPump(sess *udpSession, relay *net.UDPConn, client *net.UDPAddr, mu *sync.Mutex, sessions map[netip.AddrPort]*udpSession, wg *sync.WaitGroup) {
	defer wg.Done()
	defer func() {
		mu.Lock()
		if sessions[sess.dst] == sess {
			delete(sessions, sess.dst)
		}
		mu.Unlock()
		sess.conn.Close()
	}()
	buf := make([]byte, udpBufSize)
	for {
		if err := sess.conn.SetReadDeadline(time.Now().Add(udpSessionIdle)); err != nil {
			return
		}
		n, err := sess.conn.Read(buf)
		if err != nil {
			return
		}
		pkt := marshalUDPDatagram(sess.dst, buf[:n])
		if client != nil {
			relay.WriteToUDP(pkt, client)
		}
	}
}

// parseUDPDatagram extracts the destination and payload from a socks UDP
// request header. Domain targets resolve through the tunnel synchronously.
func (s *socksServer) parseUDPDatagram(b []byte) (netip.AddrPort, []byte, bool) {
	if len(b) < 4 || b[0] != 0 || b[1] != 0 || b[2] != 0 {
		return netip.AddrPort{}, nil, false // RSV/FRAG must be zero
	}
	i := 4
	var target socksTarget
	switch b[3] {
	case socksAtypV4:
		if len(b) < i+4+2 {
			return netip.AddrPort{}, nil, false
		}
		var raw [4]byte
		copy(raw[:], b[i:i+4])
		target.addr = netip.AddrFrom4(raw)
		i += 4
	case socksAtypDomain:
		l := int(b[i])
		i++
		if l == 0 || len(b) < i+l+2 {
			return netip.AddrPort{}, nil, false
		}
		target.domain = string(b[i : i+l])
		i += l
	default:
		return netip.AddrPort{}, nil, false
	}
	target.port = binary.BigEndian.Uint16(b[i : i+2])
	i += 2
	ctx, cancel := context.WithTimeout(s.ctx, socksDialTimeout)
	defer cancel()
	ap, rep := s.resolve(ctx, target)
	if rep != socksRepOK {
		return netip.AddrPort{}, nil, false
	}
	return ap, b[i:], true
}

// marshalUDPDatagram wraps a tunnel reply payload with a socks UDP header
// carrying the answering endpoint.
func marshalUDPDatagram(src netip.AddrPort, payload []byte) []byte {
	pkt := make([]byte, 0, 10+len(payload))
	pkt = append(pkt, 0, 0, 0)
	if src.Addr().Is4() {
		pkt = append(pkt, socksAtypV4)
		pkt = append(pkt, src.Addr().AsSlice()...)
	} else {
		pkt = append(pkt, socksAtypV6)
		pkt = append(pkt, src.Addr().AsSlice()...)
	}
	var port [2]byte
	binary.BigEndian.PutUint16(port[:], src.Port())
	pkt = append(pkt, port[:]...)
	return append(pkt, payload...)
}

// writeSocksReply emits a socks5 reply. A zero bind renders as
// 0.0.0.0:0 — clients only inspect REP.
func writeSocksReply(w io.Writer, rep byte, bind netip.AddrPort) error {
	buf := []byte{socksVer5, rep, 0}
	if bind.IsValid() && !bind.Addr().Is4() {
		buf = append(buf, socksAtypV6)
		buf = append(buf, bind.Addr().AsSlice()...)
	} else {
		buf = append(buf, socksAtypV4)
		if bind.IsValid() {
			buf = append(buf, bind.Addr().AsSlice()...)
		} else {
			buf = append(buf, 0, 0, 0, 0)
		}
	}
	var port [2]byte
	if bind.IsValid() {
		binary.BigEndian.PutUint16(port[:], bind.Port())
	}
	buf = append(buf, port[:]...)
	_, err := w.Write(buf)
	return err
}
