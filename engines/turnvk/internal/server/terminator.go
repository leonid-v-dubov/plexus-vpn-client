package server

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log"
	"net"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/dtls/v3"
	"github.com/pion/turn/v5"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

const (
	defaultSessionIdleTimeout = 60 * time.Second
	maxSessions               = 256
)

type Config struct {
	ListenAddr *net.UDPAddr
	// Secret is the legacy fleet-wide static secret accepting v1 hellos. It
	// exists for the measurement harness and the transition window only —
	// production terminators run with MasterKey and drop this once every
	// client speaks v2.
	Secret string
	// MasterKey is the fleet master key the per-user secrets are derived
	// from (protocol v2). The terminator never stores per-user material: the
	// hello's key locator drives wire.DeriveUserSecret locally.
	MasterKey []byte
	// Certificate, when its leaf is present, is the stable terminator media
	// identity every session shares — v2 clients pin its fingerprint out of
	// the subscription metadata, so production terminators must provision
	// one. Empty keeps the legacy per-session ephemeral certificates of the
	// measurement harness.
	Certificate tls.Certificate
	// ForwardAddr, when set, makes the terminator a real UDP datagram proxy:
	// each media session gets one upstream UDP socket connected to this fixed
	// peer (for example an AWG/WireGuard endpoint). When nil, plaintext data is
	// echoed for the loopback measurement harness.
	ForwardAddr *net.UDPAddr
	Logger      *log.Logger

	TURNListenAddr *net.UDPAddr
	TURNRealm      string
	TURNUsername   string
	TURNPassword   string
}

type Terminator struct {
	cfg Config

	conn *net.UDPConn

	ctx    context.Context
	cancel context.CancelFunc

	mu       sync.Mutex
	sessions map[string]*session

	turnServer *turn.Server
	turnConn   *net.UDPConn

	wg   sync.WaitGroup
	done chan struct{}
}

type downstreamTestState struct {
	mu       sync.Mutex
	activeID uint64
}

type session struct {
	key        string
	addr       *net.UDPAddr
	mux        *media.Mux
	dtlsConn   *dtls.Conn
	cryptoMu   sync.RWMutex
	endpoint   *media.Endpoint
	authExport []byte
	secret     string
	upstream   *net.UDPConn
	downstream downstreamTestState

	server *Terminator

	fragmentID uint16
	reasm      *wire.Reassembler

	lastActivityMu sync.Mutex
	lastActivity   time.Time

	closeOnce  sync.Once
	done       chan struct{}
	wg         sync.WaitGroup
	authorized atomic.Bool
}

func Run(ctx context.Context, cfg Config) error {
	term, err := Start(ctx, cfg)
	if err != nil {
		return err
	}
	<-ctx.Done()
	term.Close()
	term.Wait()
	return nil
}

func Start(ctx context.Context, cfg Config) (*Terminator, error) {
	if cfg.ListenAddr == nil {
		cfg.ListenAddr = &net.UDPAddr{IP: net.IPv4zero, Port: 46000}
	}
	if cfg.Logger == nil {
		cfg.Logger = log.Default()
	}
	if cfg.Secret == "" && len(cfg.MasterKey) == 0 {
		return nil, errors.New("terminator secret or master key is required")
	}
	if len(cfg.MasterKey) > 0 && len(cfg.MasterKey) < 16 {
		return nil, errors.New("terminator master key must be at least 16 bytes")
	}
	if len(cfg.MasterKey) > 0 && cfg.Certificate.Leaf == nil {
		return nil, errors.New("master-key mode requires a stable provisioned certificate: v2 clients pin its fingerprint")
	}
	conn, err := net.ListenUDP("udp", cfg.ListenAddr)
	if err != nil {
		return nil, fmt.Errorf("listen terminator udp: %w", err)
	}
	runCtx, cancel := context.WithCancel(ctx)
	term := &Terminator{
		cfg:      cfg,
		conn:     conn,
		ctx:      runCtx,
		cancel:   cancel,
		sessions: make(map[string]*session),
		done:     make(chan struct{}),
	}

	if cfg.TURNListenAddr != nil {
		if err := term.startTURNServer(); err != nil {
			cancel()
			_ = conn.Close()
			return nil, err
		}
	}

	term.wg.Add(2)
	go term.readLoop()
	go term.janitorLoop()
	term.logf("terminator listening on %s", conn.LocalAddr())
	return term, nil
}

func (t *Terminator) LocalAddr() net.Addr             { return t.conn.LocalAddr() }
func (t *Terminator) Done() <-chan struct{}           { return t.done }
func (t *Terminator) logf(format string, args ...any) { t.cfg.Logger.Printf(format, args...) }

func (t *Terminator) Wait() {
	t.wg.Wait()
	t.mu.Lock()
	sessions := make([]*session, 0, len(t.sessions))
	for _, sess := range t.sessions {
		sessions = append(sessions, sess)
	}
	t.sessions = make(map[string]*session)
	t.mu.Unlock()
	for _, sess := range sessions {
		sess.Close()
	}
	close(t.done)
}

func (t *Terminator) Close() {
	t.cancel()
	_ = t.conn.Close()
	if t.turnServer != nil {
		_ = t.turnServer.Close()
	}
	if t.turnConn != nil {
		_ = t.turnConn.Close()
	}
}

func (t *Terminator) startTURNServer() error {
	conn, err := net.ListenUDP("udp", t.cfg.TURNListenAddr)
	if err != nil {
		return fmt.Errorf("listen embedded turn udp: %w", err)
	}
	realm := t.cfg.TURNRealm
	if realm == "" {
		realm = "turnvk.test"
	}
	username := t.cfg.TURNUsername
	password := t.cfg.TURNPassword
	if username == "" {
		username = "turnvk"
	}
	if password == "" {
		password = "turnvk"
	}
	server, err := turn.NewServer(turn.ServerConfig{
		Realm: realm,
		AuthHandler: func(ra *turn.RequestAttributes) (string, []byte, bool) {
			if ra.Username == username {
				return ra.Username, turn.GenerateAuthKey(ra.Username, realm, password), true
			}
			return "", nil, false
		},
		PacketConnConfigs: []turn.PacketConnConfig{{
			PacketConn: conn,
			RelayAddressGenerator: &turn.RelayAddressGeneratorStatic{
				RelayAddress: net.ParseIP("127.0.0.1"),
				Address:      "0.0.0.0",
			},
		}},
	})
	if err != nil {
		_ = conn.Close()
		return fmt.Errorf("start embedded turn server: %w", err)
	}
	t.turnConn = conn
	t.turnServer = server
	t.logf("embedded test turn listening on %s realm=%s", conn.LocalAddr(), realm)
	return nil
}

func (t *Terminator) readLoop() {
	defer t.wg.Done()
	buf := make([]byte, 65535)
	for {
		n, addr, err := t.conn.ReadFromUDP(buf)
		if err != nil {
			if t.ctx.Err() != nil {
				return
			}
			t.logf("terminator read stopped: %v", err)
			t.cancel()
			return
		}
		key := addr.String()
		t.mu.Lock()
		sess := t.sessions[key]
		if sess == nil {
			if len(t.sessions) >= maxSessions {
				t.mu.Unlock()
				continue
			}
			sess, err = newSession(t, key, addr)
			if err != nil {
				t.mu.Unlock()
				t.logf("session %s creation failed: %v", key, err)
				continue
			}
			t.sessions[key] = sess
			sess.start()
			t.logf("session %s created", key)
		}
		t.mu.Unlock()
		sess.deliverRaw(append([]byte(nil), buf[:n]...))
	}
}

func (t *Terminator) janitorLoop() {
	defer t.wg.Done()
	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			t.expireSessions()
		case <-t.ctx.Done():
			return
		}
	}
}

func (t *Terminator) expireSessions() {
	now := time.Now()
	var expired []*session
	t.mu.Lock()
	for key, sess := range t.sessions {
		if now.Sub(sess.activity()) > defaultSessionIdleTimeout {
			expired = append(expired, sess)
			delete(t.sessions, key)
		}
	}
	t.mu.Unlock()
	for _, sess := range expired {
		t.logf("session %s expired", sess.key)
		sess.Close()
	}
}

func (t *Terminator) removeSession(sess *session) {
	t.mu.Lock()
	if current := t.sessions[sess.key]; current == sess {
		delete(t.sessions, sess.key)
	}
	t.mu.Unlock()
}

func newSession(t *Terminator, key string, addr *net.UDPAddr) (*session, error) {
	sess := &session{
		key:          key,
		addr:         addr,
		server:       t,
		secret:       t.cfg.Secret,
		reasm:        wire.NewReassembler(),
		lastActivity: time.Now(),
		done:         make(chan struct{}),
	}
	sess.mux = media.NewMux(packetConnShim{PacketConn: t.conn, peer: addr}, addr)
	if t.cfg.ForwardAddr != nil {
		upstream, err := net.DialUDP("udp", nil, t.cfg.ForwardAddr)
		if err != nil {
			return nil, err
		}
		sess.upstream = upstream
	}
	return sess, nil
}

func (s *session) start() {
	// The terminator owns the shared UDP read loop and manually feeds the two
	// filtered packet queues. Starting the mux read loop would steal packets
	// from that dispatcher, so it intentionally remains stopped here.
	s.wg.Add(2)
	go s.acceptDTLS()
	go s.readMedia()
	if s.upstream != nil {
		s.wg.Add(1)
		go s.readUpstream()
	}
}

func (s *session) deliverRaw(data []byte) {
	s.touch()
	switch classify(data) {
	case 1:
		s.mux.DTLS.Deliver(data, s.addr)
	case 2:
		s.mux.SRTP.Deliver(data, s.addr)
	}
}

func classify(data []byte) int {
	if len(data) == 0 {
		return 0
	}
	b := data[0]
	if b >= 20 && b <= 63 {
		return 1
	}
	if b >= 128 && b <= 191 {
		return 2
	}
	return 0
}

func (s *session) acceptDTLS() {
	defer s.wg.Done()
	cert := s.server.cfg.Certificate
	if cert.Leaf == nil {
		generated, err := media.GenerateSelfSignedCertificate()
		if err != nil {
			s.server.logf("session %s certificate error: %v", s.key, err)
			s.Close()
			return
		}
		cert = generated
	}
	conn, err := dtls.ServerWithOptions(
		s.mux.DTLS,
		s.addr,
		dtls.WithCertificates(cert),
		dtls.WithClientAuth(dtls.RequireAnyClientCert),
		dtls.WithSRTPProtectionProfiles(dtls.SRTP_AES128_CM_HMAC_SHA1_80),
		dtls.WithExtendedMasterSecret(dtls.RequireExtendedMasterSecret),
	)
	if err == nil {
		err = conn.HandshakeContext(context.Background())
	}
	if err != nil {
		if conn != nil {
			_ = conn.Close()
		}
		select {
		case <-s.done:
			return
		default:
		}
		s.server.logf("session %s dtls handshake failed: %v", s.key, err)
		s.Close()
		return
	}
	s.dtlsConn = conn
	state, ok := conn.ConnectionState()
	if !ok {
		s.server.logf("session %s dtls state incomplete", s.key)
		s.Close()
		return
	}
	keys, err := media.SessionKeysFromDTLS(&state, false)
	if err != nil {
		s.server.logf("session %s key extraction failed: %v", s.key, err)
		s.Close()
		return
	}
	endpoint, err := media.NewEndpoint(keys)
	if err != nil {
		s.server.logf("session %s endpoint creation failed: %v", s.key, err)
		s.Close()
		return
	}
	authExport, err := state.ExportKeyingMaterial(wire.HelloExportLabel, nil, 32)
	if err != nil {
		s.server.logf("session %s hello binding export failed: %v", s.key, err)
		s.Close()
		return
	}
	s.cryptoMu.Lock()
	s.endpoint = endpoint
	s.authExport = authExport
	s.cryptoMu.Unlock()
}

func (s *session) cryptoState() (*media.Endpoint, []byte) {
	s.cryptoMu.RLock()
	defer s.cryptoMu.RUnlock()
	return s.endpoint, s.authExport
}

func (s *session) readMedia() {
	defer s.wg.Done()
	defer close(s.done)
	buf := make([]byte, 65535)
	for {
		n, _, err := s.mux.SRTP.ReadFrom(buf)
		if err != nil {
			if s.ctxDone() {
				return
			}
			s.Close()
			return
		}
		s.touch()
		endpoint, _ := s.cryptoState()
		if endpoint == nil {
			continue
		}
		frame, err := endpoint.DecryptFrame(buf[:n])
		if err != nil {
			continue
		}
		kind, payload, err := wire.DecodeFrame(frame)
		if err != nil {
			continue
		}
		s.handleFrame(kind, payload)
	}
}

func (s *session) handleFrame(kind byte, payload []byte) {
	if kind != wire.FrameHello && !s.authorized.Load() {
		return
	}
	switch kind {
	case wire.FrameHello:
		_, authExport := s.cryptoState()
		if len(payload) >= 4 && string(payload[:4]) == "TVK2" {
			s.handleHelloV2(payload, authExport)
			return
		}
		if s.server.cfg.Secret == "" {
			s.server.logf("session %s rejected v1 hello: legacy mode disabled", s.key)
			s.Close()
			return
		}
		sessionID, ok := wire.VerifyHello(payload, []byte(s.secret), authExport)
		if !ok {
			s.server.logf("session %s rejected invalid hello", s.key)
			s.Close()
			return
		}
		s.authorized.Store(true)
		_ = s.sendFrame(wire.FrameHelloAck, wire.HelloAckPayload(sessionID, []byte(s.secret), authExport))
	case wire.FrameProbe:
		_ = s.sendFrame(wire.FrameProbe, payload)
	case wire.FrameData:
		s.forwardOrEcho(payload)
	case wire.FrameFragment:
		complete, ok, err := s.reasm.Push(payload, time.Now())
		if err != nil {
			s.server.logf("session %s fragment rejected: %v", s.key, err)
		} else if ok {
			s.server.logf("session %s reassembled %d bytes", s.key, len(complete))
			s.forwardOrEcho(complete)
		}
	case wire.FrameKeepalive:
		if wire.IsHeartbeatPayload(payload) {
			_ = s.sendFrame(wire.FrameKeepalive, payload)
		}
	case wire.FrameDownstreamRequest:
		req, ok := wire.ParseDownstreamRequestPayload(payload)
		if !ok {
			s.server.logf("session %s rejected invalid downstream request", s.key)
			return
		}
		s.startDownstreamTest(req)
	}
}

func (s *session) startDownstreamTest(req wire.DownstreamRequest) {
	s.downstream.mu.Lock()
	if s.downstream.activeID != 0 {
		active := s.downstream.activeID
		s.downstream.mu.Unlock()
		if active != req.ID {
			s.server.logf("session %s rejected concurrent downstream request", s.key)
		}
		return
	}
	s.downstream.activeID = req.ID
	s.downstream.mu.Unlock()

	s.wg.Add(1)
	go s.runDownstreamTest(req)
}

func (s *session) finishDownstreamTest(id uint64) {
	s.downstream.mu.Lock()
	if s.downstream.activeID == id {
		s.downstream.activeID = 0
	}
	s.downstream.mu.Unlock()
}

func (s *session) runDownstreamTest(req wire.DownstreamRequest) {
	defer s.wg.Done()
	defer s.finishDownstreamTest(req.ID)
	for seq := uint64(1); seq <= uint64(req.Count); seq++ {
		payload, err := wire.NewDownstreamDataPayload(seq, time.Now(), int(req.Size))
		if err != nil {
			s.server.logf("session %s downstream payload error: %v", s.key, err)
			return
		}
		if err := s.sendFrame(wire.FrameDownstreamData, payload); err != nil {
			s.server.logf("session %s downstream send failed: %v", s.key, err)
			return
		}
		if req.Interval > 0 && seq < uint64(req.Count) {
			timer := time.NewTimer(req.Interval)
			select {
			case <-timer.C:
			case <-s.done:
				timer.Stop()
				return
			}
		}
	}
}

// handleHelloV2 verifies a protocol-v2 hello: the key locator selects the
// per-user secret derived from the fleet master key, so a leaked document
// never authorizes anyone beyond its own owner. Sessions stay reject-closed
// when master-key mode is not configured.
func (s *session) handleHelloV2(payload, authExport []byte) {
	if len(s.server.cfg.MasterKey) == 0 {
		s.server.logf("session %s rejected v2 hello: master-key mode disabled", s.key)
		s.Close()
		return
	}
	kid, sessionID, ok := wire.ParseHelloV2(payload)
	if !ok {
		s.server.logf("session %s rejected malformed v2 hello", s.key)
		s.Close()
		return
	}
	userSecret := wire.DeriveUserSecret(s.server.cfg.MasterKey, kid[:])
	if !wire.VerifyHelloV2(payload, userSecret, authExport) {
		s.server.logf("session %s rejected invalid v2 hello proof", s.key)
		s.Close()
		return
	}
	s.authorized.Store(true)
	_ = s.sendFrame(wire.FrameHelloAck, wire.HelloAckPayloadV2(kid, sessionID, userSecret, authExport))
}

func (s *session) forwardOrEcho(payload []byte) {
	if s.upstream == nil {
		if err := s.sendDatagram(payload); err != nil {
			s.server.logf("session %s echo send failed: %v", s.key, err)
		}
		return
	}
	if _, err := s.upstream.Write(payload); err != nil {
		s.server.logf("session %s upstream write failed: %v", s.key, err)
	}
}

func (s *session) readUpstream() {
	defer s.wg.Done()
	buf := make([]byte, wire.MaxDatagramSize)
	for {
		n, err := s.upstream.Read(buf)
		if err != nil {
			return
		}
		if err := s.sendDatagram(append([]byte(nil), buf[:n]...)); err != nil {
			return
		}
	}
}

func (s *session) sendDatagram(data []byte) error {
	if len(data) <= wire.MaxFragmentPayload {
		return s.sendFrame(wire.FrameData, data)
	}
	s.fragmentID++
	fragments, err := wire.FragmentDatagram(data, s.fragmentID)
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

func (s *session) sendFrame(kind byte, payload []byte) error {
	endpoint, _ := s.cryptoState()
	if endpoint == nil {
		return errors.New("media endpoint not ready")
	}
	encrypted, err := endpoint.EncryptFrame(wire.EncodeFrame(kind, payload))
	if err != nil {
		return err
	}
	_, err = s.mux.SRTP.WriteTo(encrypted, s.addr)
	if err == nil {
		s.touch()
	}
	return err
}

func (s *session) touch() {
	s.lastActivityMu.Lock()
	s.lastActivity = time.Now()
	s.lastActivityMu.Unlock()
}

func (s *session) activity() time.Time {
	s.lastActivityMu.Lock()
	defer s.lastActivityMu.Unlock()
	return s.lastActivity
}

func (s *session) ctxDone() bool {
	select {
	case <-s.done:
		return true
	default:
		return false
	}
}

func (s *session) Close() {
	s.closeOnce.Do(func() {
		s.server.removeSession(s)
		s.mux.Close()
		if s.upstream != nil {
			_ = s.upstream.Close()
		}
		if s.dtlsConn != nil {
			_ = s.dtlsConn.Close()
		}
	})
}

// packetConnShim gives the media mux the fixed-peer write view while inbound
// packets are fed by the terminator's single UDP socket dispatcher.
type packetConnShim struct {
	net.PacketConn
	peer *net.UDPAddr
}

func (p packetConnShim) ReadFrom([]byte) (int, net.Addr, error) {
	return 0, nil, errors.New("packetConnShim does not perform reads")
}

func (p packetConnShim) WriteTo(b []byte, addr net.Addr) (int, error) {
	if addr != nil && addr.String() != p.peer.String() {
		return 0, errors.New("packetConnShim fixed peer mismatch")
	}
	return p.PacketConn.WriteTo(b, p.peer)
}
