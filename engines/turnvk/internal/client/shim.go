package client

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"errors"
	"fmt"
	"log"
	"net"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/dtls/v3"
	"github.com/pion/stun/v4"
	"github.com/pion/turn/v5"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

const (
	ChannelNumber            = 0x4000
	DefaultRebindInterval    = 175 * time.Second
	DefaultHeartbeatInterval = 10 * time.Second
	DefaultHeartbeatTimeout  = 45 * time.Second
	DefaultTURNTimeout       = 15 * time.Second
	defaultHandshakeTimeout  = 10 * time.Second
	defaultHelloTimeout      = 6 * time.Second
	defaultStreamCount       = 2
	defaultDialTimeout       = 10 * time.Second
)

type Config struct {
	TURNServer string
	Username   string
	Password   string
	// Secret is the application-level terminator shared secret. It is
	// deliberately independent from the ephemeral TURN credential.
	Secret            string
	Realm             string
	ServerAddr        *net.UDPAddr
	ListenAddr        *net.UDPAddr
	StreamCount       int
	UseTLS            bool
	UseTCP            bool
	TURNServerName    string
	RebindInterval    time.Duration
	HeartbeatInterval time.Duration
	HeartbeatTimeout  time.Duration
	TURNTimeout       time.Duration

	Certificate tls.Certificate
	Logger      *log.Logger
}

type Shim struct {
	cfg Config

	ctx    context.Context
	cancel context.CancelFunc

	udpMu sync.Mutex
	udp   *net.UDPConn

	streamMu sync.Mutex
	streams  []*stream
	next     atomic.Uint32

	// lastPeer is the most recent local UDP sender. The Phase 1 shim is a
	// single-client dumb datagram mover, so inbound terminator datagrams are
	// returned there; multi-client NAT behavior is explicitly out of scope.
	lastPeer atomic.Value

	closed atomic.Bool
	done   chan struct{}
	wg     sync.WaitGroup
}

func RunShim(ctx context.Context, cfg Config) error {
	if cfg.ListenAddr == nil {
		cfg.ListenAddr = &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0}
	}
	if cfg.ServerAddr == nil {
		return errors.New("server address is required")
	}
	if cfg.ServerAddr.IP != nil && cfg.ServerAddr.IP.To4() == nil {
		return errors.New("server address must be IPv4 in the phase 1 prototype")
	}
	if cfg.StreamCount == 0 {
		cfg.StreamCount = defaultStreamCount
	}
	if cfg.StreamCount < 0 {
		return errors.New("stream count cannot be negative")
	}
	if cfg.RebindInterval == 0 {
		cfg.RebindInterval = DefaultRebindInterval
	}
	if cfg.HeartbeatInterval == 0 {
		cfg.HeartbeatInterval = DefaultHeartbeatInterval
	}
	if cfg.HeartbeatTimeout == 0 {
		cfg.HeartbeatTimeout = DefaultHeartbeatTimeout
	}
	if cfg.TURNTimeout == 0 {
		cfg.TURNTimeout = DefaultTURNTimeout
	}
	if cfg.Logger == nil {
		cfg.Logger = log.Default()
	}
	if cfg.Certificate.Certificate == nil {
		cert, err := media.GenerateSelfSignedCertificate()
		if err != nil {
			return fmt.Errorf("generate media certificate: %w", err)
		}
		cfg.Certificate = cert
	}

	udp, err := net.ListenUDP("udp", cfg.ListenAddr)
	if err != nil {
		return fmt.Errorf("listen udp: %w", err)
	}

	runCtx, cancel := context.WithCancel(ctx)
	shim := &Shim{
		cfg:    cfg,
		ctx:    runCtx,
		cancel: cancel,
		udp:    udp,
		done:   make(chan struct{}),
	}
	shim.logf("turnvk shim listening on %s, terminator %s, streams=%d tls=%v", udp.LocalAddr(), cfg.ServerAddr, cfg.StreamCount, cfg.UseTLS)

	if cfg.StreamCount > 0 {
		for i := 0; i < cfg.StreamCount; i++ {
			shim.wg.Add(1)
			go shim.streamSupervisor(i)
		}
	}
	shim.wg.Add(1)
	go shim.udpReadLoop()

	<-runCtx.Done()
	shim.close()
	shim.wg.Wait()
	close(shim.done)
	return nil
}

func (s *Shim) LocalAddr() net.Addr   { return s.udp.LocalAddr() }
func (s *Shim) Done() <-chan struct{} { return s.done }

func (s *Shim) logf(format string, args ...any) { s.cfg.Logger.Printf(format, args...) }

func (s *Shim) close() {
	if s.closed.CompareAndSwap(false, true) {
		_ = s.udp.Close()
		s.streamMu.Lock()
		for _, stream := range s.streams {
			stream.Close()
		}
		s.streamMu.Unlock()
	}
}

func (s *Shim) udpReadLoop() {
	defer s.wg.Done()
	buf := make([]byte, wire.MaxDatagramSize)
	for {
		n, addr, err := s.udp.ReadFromUDP(buf)
		if err != nil {
			if s.closed.Load() {
				return
			}
			s.logf("udp ingress stopped: %v", err)
			s.cancel()
			return
		}
		payload := append([]byte(nil), buf[:n]...)
		s.lastPeer.Store(addr)
		stream := s.selectStream()
		if stream == nil {
			s.logf("dropped %d-byte datagram from %s: no established stream", n, addr)
			continue
		}
		if err := stream.SendDatagram(payload); err != nil {
			s.logf("stream %d send failed: %v", stream.id, err)
		}
	}
}

func (s *Shim) selectStream() *stream {
	s.streamMu.Lock()
	defer s.streamMu.Unlock()
	var established []*stream
	for _, stream := range s.streams {
		if stream.IsEstablished() {
			established = append(established, stream)
		}
	}
	if len(established) == 0 {
		return nil
	}
	idx := int(s.next.Add(1)-1) % len(established)
	return established[idx]
}

func (s *Shim) removeStream(target *stream) {
	s.streamMu.Lock()
	defer s.streamMu.Unlock()
	for i, stream := range s.streams {
		if stream == target {
			s.streams = append(s.streams[:i], s.streams[i+1:]...)
			return
		}
	}
}

func (s *Shim) streamSupervisor(index int) {
	defer s.wg.Done()
	attempt := 0
	backoff := 200 * time.Millisecond
	for {
		select {
		case <-s.ctx.Done():
			return
		default:
		}
		attempt++
		stream, err := s.connectStream(index, attempt)
		if err != nil {
			select {
			case <-s.ctx.Done():
				return
			default:
			}
			s.logf("stream %d connect attempt %d failed: %v (%s)", index, attempt, err, describeTURNError(err))
			if sleepContext(s.ctx, backoff) {
				return
			}
			backoff *= 2
			if backoff > 5*time.Second {
				backoff = 5 * time.Second
			}
			continue
		}
		backoff = 200 * time.Millisecond
		s.logf("stream %d established relay=%s", index, stream.relayAddr())
		<-stream.Done()
		s.removeStream(stream)
		stream.Close()
		select {
		case <-s.ctx.Done():
			return
		default:
		}
		s.logf("stream %d closed; reconnecting", index)
		if sleepContext(s.ctx, backoff) {
			return
		}
	}
}

func (s *Shim) connectStream(index, attempt int) (*stream, error) {
	streamCtx, cancel := context.WithCancel(s.ctx)
	// Small deterministic staggering prevents pooled streams from rotating in
	// lockstep. The interval is deliberately shorter than the observed VK-side
	// permission/channel lifetime behavior until the measurement matrix gives
	// us a server-confirmed value.
	rebindAfter := s.cfg.RebindInterval + time.Duration(index*13)*time.Second
	stream := &stream{
		id:               index,
		shim:             s,
		serverAddr:       s.cfg.ServerAddr,
		ctx:              streamCtx,
		cancel:           cancel,
		done:             make(chan struct{}),
		helloAck:         make(chan struct{}),
		reasm:            wire.NewReassembler(),
		probeEchoes:      make(chan probeEcho, 256),
		downstreamEvents: make(chan downstreamDataEvent, 4096),
		createdAt:        time.Now(),
		rebindAfter:      rebindAfter,
	}

	base, turnClient, relay, err := s.allocateTURN()
	if err != nil {
		cancel()
		return nil, err
	}
	stream.base = base
	stream.turnClient = turnClient
	stream.relay = relay

	if err := stream.handshakeMedia(); err != nil {
		stream.Close()
		return nil, err
	}

	// The media reader must already be running before HELLO is transmitted:
	// the acknowledgement arrives on the same SRTP queue that readLoop owns.
	stream.wg.Add(1)
	go stream.readLoop()
	if err := stream.performHello(); err != nil {
		stream.Close()
		return nil, err
	}
	stream.established.Store(true)
	stream.lastAck.Store(time.Now().UnixNano())

	s.streamMu.Lock()
	s.streams = append(s.streams, stream)
	s.streamMu.Unlock()

	stream.wg.Add(1)
	go stream.heartbeatLoop()
	return stream, nil
}

func describeTURNError(err error) string {
	var turnErr *stun.TurnError
	if !errors.As(err, &turnErr) {
		return "transport/local-error"
	}
	code := int(turnErr.ErrorCodeAttr.Code)
	switch code {
	case 400:
		return "stun-400-bad-request/reallocate"
	case 401:
		return "stun-401-unauthorized/nonce-or-credential"
	case 437:
		return "stun-437-allocation-mismatch/reallocate"
	case 438:
		return "stun-438-stale-nonce/retry-then-credential-invalid"
	case 441:
		return "stun-441-credential-invalid"
	case 486:
		return "stun-486-allocation-quota/credential-rotation-needed"
	case 508:
		return "stun-508-insufficient-capacity"
	default:
		return fmt.Sprintf("stun-%d", code)
	}
}

func (s *Shim) allocateTURN() (net.PacketConn, *turn.Client, net.PacketConn, error) {
	tctx, cancel := context.WithTimeout(s.ctx, s.cfg.TURNTimeout)
	defer cancel()

	base, err := openTURNBaseConn(s.ctx, s.cfg.TURNServer, s.cfg.UseTLS, s.cfg.UseTCP, s.cfg.TURNServerName)
	if err != nil {
		return nil, nil, nil, err
	}
	client, err := turn.NewClient(&turn.ClientConfig{
		STUNServerAddr: s.cfg.TURNServer,
		TURNServerAddr: s.cfg.TURNServer,
		Username:       s.cfg.Username,
		Password:       s.cfg.Password,
		Realm:          s.cfg.Realm,
		Conn:           base,
		// The prototype carries IPv4 UDP peers only. Pinning the family
		// avoids a dual-stack Windows socket being inferred as an IPv6
		// allocation request, which a minimal IPv4 relay cannot satisfy.
		RequestedAddressFamily: turn.RequestedAddressFamilyIPv4,
	})
	if err != nil {
		_ = base.Close()
		return nil, nil, nil, err
	}
	if err := client.Listen(); err != nil {
		client.Close()
		_ = base.Close()
		return nil, nil, nil, err
	}
	relay, err := client.AllocateWithContext(tctx)
	if err != nil {
		client.Close()
		_ = base.Close()
		return nil, nil, nil, err
	}
	return base, client, relay, nil
}

func openTURNBaseConn(ctx context.Context, server string, useTLS, useTCP bool, serverName string) (net.PacketConn, error) {
	if useTLS {
		dialer := &tls.Dialer{
			NetDialer: &net.Dialer{Timeout: defaultDialTimeout},
			Config:    &tls.Config{MinVersion: tls.VersionTLS12, ServerName: serverName},
		}
		conn, err := dialer.DialContext(ctx, "tcp", server)
		if err != nil {
			return nil, fmt.Errorf("dial tls turn: %w", err)
		}
		return turn.NewSTUNConn(conn), nil
	}
	if useTCP {
		conn, err := (&net.Dialer{Timeout: defaultDialTimeout}).DialContext(ctx, "tcp", server)
		if err != nil {
			return nil, fmt.Errorf("dial tcp turn: %w", err)
		}
		return turn.NewSTUNConn(conn), nil
	}
	conn, err := net.ListenUDP("udp", nil)
	if err != nil {
		return nil, err
	}
	return conn, nil
}

type probeEcho struct {
	seq    uint64
	sentAt time.Time
}

type downstreamDataEvent struct {
	seq        uint64
	sentAt     time.Time
	receivedAt time.Time
	size       int
}

type stream struct {
	id         int
	shim       *Shim
	serverAddr *net.UDPAddr

	base       net.PacketConn
	turnClient *turn.Client
	relay      net.PacketConn
	mux        *media.Mux
	dtlsConn   *dtls.Conn
	endpoint   *media.Endpoint
	authExport []byte
	sessionID  [16]byte

	ctx    context.Context
	cancel context.CancelFunc
	done   chan struct{}
	wg     sync.WaitGroup

	closeOnce sync.Once
	ackOnce   sync.Once
	helloAck  chan struct{}

	established      atomic.Bool
	lastAck          atomic.Int64
	fragmentID       atomic.Uint32
	heartbeatSq      atomic.Uint64
	reasm            *wire.Reassembler
	probeEchoes      chan probeEcho
	downstreamEvents chan downstreamDataEvent
	createdAt        time.Time
	rebindAfter      time.Duration
}

func (s *stream) relayAddr() string {
	if s.relay == nil || s.relay.LocalAddr() == nil {
		return "unknown"
	}
	return s.relay.LocalAddr().String()
}

// pion's UDP allocation creates the permission and lazily performs
// ChannelBind for the peer inside WriteTo. There is no exported imperative
// Bind API in turn/v5; the first DTLS datagrams warm that binding up, and
// later datagrams use ChannelData once pion marks the binding ready.
func (s *stream) handshakeMedia() error {
	if _, err := rand.Read(s.sessionID[:]); err != nil {
		return err
	}
	s.mux = media.NewMux(s.relay, s.serverAddr)
	s.mux.Start()

	handshakeDone := make(chan error, 1)
	go func() {
		conn, err := dtls.ClientWithOptions(
			s.mux.DTLS,
			s.serverAddr,
			dtls.WithCertificates(s.shim.cfg.Certificate),
			// Media certificates are ephemeral WebRTC-style self-signed
			// identities rather than a PKI trust decision. The application
			// HELLO proof binds the shared secret to this exact handshake via
			// the DTLS keying-material exporter.
			dtls.WithInsecureSkipVerify(true),
			dtls.WithSRTPProtectionProfiles(dtls.SRTP_AES128_CM_HMAC_SHA1_80),
			dtls.WithExtendedMasterSecret(dtls.RequireExtendedMasterSecret),
		)
		if err == nil {
			err = conn.HandshakeContext(s.ctx)
		}
		if err == nil {
			s.dtlsConn = conn
		} else if conn != nil {
			_ = conn.Close()
		}
		handshakeDone <- err
	}()

	var err error
	select {
	case err = <-handshakeDone:
	case <-time.After(defaultHandshakeTimeout):
		err = errors.New("dtls handshake timeout")
	case <-s.ctx.Done():
		err = s.ctx.Err()
	}
	if err != nil {
		return fmt.Errorf("dtls handshake: %w", err)
	}

	state, ok := s.dtlsConn.ConnectionState()
	if !ok {
		return errors.New("dtls connection state is not complete")
	}
	keys, err := media.SessionKeysFromDTLS(&state, true)
	if err != nil {
		return fmt.Errorf("extract srtp keys: %w", err)
	}
	s.endpoint, err = media.NewEndpoint(keys)
	if err != nil {
		return fmt.Errorf("create srtp endpoint: %w", err)
	}
	s.authExport, err = state.ExportKeyingMaterial(wire.HelloExportLabel, nil, 32)
	if err != nil {
		return fmt.Errorf("export hello binding: %w", err)
	}
	return nil
}

func (s *stream) performHello() error {
	hello := wire.HelloPayload(s.sessionID, []byte(s.shim.cfg.Secret), s.authExport)
	deadline := time.Now().Add(defaultHelloTimeout)
	for {
		if err := s.sendFrame(wire.FrameHello, hello); err != nil {
			return fmt.Errorf("send hello: %w", err)
		}
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return errors.New("hello acknowledgement timeout")
		}
		wait := 400 * time.Millisecond
		if remaining < wait {
			wait = remaining
		}
		timer := time.NewTimer(wait)
		select {
		case <-s.helloAck:
			timer.Stop()
			return nil
		case <-timer.C:
		case <-s.ctx.Done():
			timer.Stop()
			return s.ctx.Err()
		}
	}
}

func (s *stream) SendDatagram(data []byte) error {
	if len(data) <= wire.MaxFragmentPayload {
		return s.sendFrame(wire.FrameData, data)
	}
	fragments, err := wire.FragmentDatagram(data, uint16(s.fragmentID.Add(1)))
	if err != nil {
		return err
	}
	for _, fragment := range fragments {
		if err := s.sendFrame(wire.FrameFragment, fragment); err != nil {
			return err
		}
	}
	return nil
}

func (s *stream) sendFrame(kind byte, payload []byte) error {
	if s.endpoint == nil {
		return errors.New("media endpoint is not established")
	}
	encrypted, err := s.endpoint.EncryptFrame(wire.EncodeFrame(kind, payload))
	if err != nil {
		return err
	}
	_, err = s.mux.SRTP.WriteTo(encrypted, s.serverAddr)
	return err
}

func (s *stream) IsEstablished() bool   { return s.established.Load() }
func (s *stream) Done() <-chan struct{} { return s.done }

func (s *stream) heartbeatLoop() {
	defer s.wg.Done()
	ticker := time.NewTicker(s.shim.cfg.HeartbeatInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			if !s.IsEstablished() {
				continue
			}
			if time.Since(s.createdAt) > s.rebindAfter {
				s.shim.logf("stream %d proactive rebind after %s", s.id, time.Since(s.createdAt).Round(time.Second))
				s.Close()
				return
			}
			last := time.Unix(0, s.lastAck.Load())
			if time.Since(last) > s.shim.cfg.HeartbeatTimeout {
				s.shim.logf("stream %d heartbeat timeout", s.id)
				s.Close()
				return
			}
			seq := s.heartbeatSq.Add(1)
			if err := s.sendFrame(wire.FrameKeepalive, wire.NewHeartbeatPayload(seq, time.Now())); err != nil {
				s.shim.logf("stream %d heartbeat send failed: %v", s.id, err)
				s.Close()
				return
			}
		case <-s.ctx.Done():
			return
		case <-s.done:
			return
		}
	}
}

func (s *stream) readLoop() {
	defer s.wg.Done()
	defer close(s.done)
	buf := make([]byte, 65535)
	for {
		n, _, err := s.mux.SRTP.ReadFrom(buf)
		if err != nil {
			if !s.closed() {
				s.shim.logf("stream %d media read stopped: %v", s.id, err)
				s.Close()
			}
			return
		}
		frame, err := s.endpoint.DecryptFrame(buf[:n])
		if err != nil {
			continue
		}
		kind, payload, err := wire.DecodeFrame(frame)
		if err != nil {
			continue
		}
		switch kind {
		case wire.FrameHelloAck:
			if wire.VerifyHelloAck(payload, s.sessionID, []byte(s.shim.cfg.Secret), s.authExport) {
				s.ackOnce.Do(func() { close(s.helloAck) })
			}
		case wire.FrameKeepalive:
			if wire.IsHeartbeatPayload(payload) {
				s.lastAck.Store(time.Now().UnixNano())
			}
		case wire.FrameProbe:
			if seq, sentAt, ok := wire.ParseProbePayload(payload); ok {
				select {
				case s.probeEchoes <- probeEcho{seq: seq, sentAt: sentAt}:
				default:
				}
			}
		case wire.FrameDownstreamData:
			if seq, sentAt, ok := wire.ParseDownstreamDataPayload(payload); ok {
				select {
				case s.downstreamEvents <- downstreamDataEvent{seq: seq, sentAt: sentAt, receivedAt: time.Now(), size: len(payload)}:
				default:
				}
			}
		case wire.FrameData:
			s.deliverToLocal(payload)
		case wire.FrameFragment:
			complete, ok, err := s.reasm.Push(payload, time.Now())
			if err != nil {
				s.shim.logf("stream %d fragment rejected: %v", s.id, err)
			} else if ok {
				s.deliverToLocal(complete)
			}
		}
	}
}

func (s *stream) deliverToLocal(payload []byte) {
	value := s.shim.lastPeer.Load()
	if value == nil {
		return
	}
	addr, ok := value.(*net.UDPAddr)
	if !ok || addr == nil {
		return
	}
	_, _ = s.udpWrite(payload, addr)
}

func (s *stream) udpWrite(payload []byte, addr *net.UDPAddr) (int, error) {
	s.shim.udpMu.Lock()
	defer s.shim.udpMu.Unlock()
	return s.shim.udp.WriteToUDP(payload, addr)
}

func (s *stream) closed() bool {
	select {
	case <-s.done:
		return true
	default:
		return false
	}
}

func (s *stream) Close() {
	s.closeOnce.Do(func() {
		s.cancel()
		s.closeResources()
	})
}

func (s *stream) closeResources() {
	if s.mux != nil {
		s.mux.Close()
	}
	if s.dtlsConn != nil {
		_ = s.dtlsConn.Close()
	}
	if s.relay != nil {
		_ = s.relay.Close()
	}
	if s.turnClient != nil {
		s.turnClient.Close()
	}
	if s.base != nil {
		_ = s.base.Close()
	}
}

func sleepContext(ctx context.Context, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return true
	case <-timer.C:
		return false
	}
}
