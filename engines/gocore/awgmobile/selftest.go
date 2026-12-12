// Package awgmobile exposes the AmneziaWG engine to the app.
//
// Spike scope: an in-memory TUN self-test that needs no VpnService, used to prove that amneziawg-go, the vkturn shim and libXray share
// one Go runtime on the device. Reports carry timings and sizes only.
package awgmobile

import (
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/netip"
	"strings"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"github.com/amnezia-vpn/amneziawg-go/tun/tuntest"
)

// Config is the JSON shape accepted by SelfTest. Obfuscation parameters must
// match the server interface exactly.
type Config struct {
	PrivateKey string `json:"private_key"`
	Address    string `json:"address"`
	ServerPub  string `json:"server_pub"`
	Endpoint   string `json:"endpoint"`
	Jc         int    `json:"jc"`
	Jmin       int    `json:"jmin"`
	Jmax       int    `json:"jmax"`
	S1         int    `json:"s1"`
	S2         int    `json:"s2"`
	H1         uint32 `json:"h1"`
	H2         uint32 `json:"h2"`
	H3         uint32 `json:"h3"`
	H4         uint32 `json:"h4"`
	// KeepaliveSeconds overrides the persistent keepalive interval; nil keeps
	// the legacy default of 21 seconds. Zero disables keepalives.
	KeepaliveSeconds *int `json:"persistent_keepalive"`
	// Mtu overrides the netstack link MTU used by StartSocks; zero keeps the
	// vkturn default of 880. Ignored by tunnel mode and SelfTest.
	Mtu int `json:"mtu"`
	// DNSResolver is the resolver queried through the tunnel (UDP/53 via
	// netstack) for socks5 domain targets; empty keeps the 1.1.1.1
	// default. IPv4 only. Ignored by tunnel mode and SelfTest.
	DNSResolver string `json:"dns_resolver"`
}

func hexKey(b64 string) (string, error) {
	raw, err := base64.StdEncoding.DecodeString(b64)
	if err != nil {
		return "", err
	}
	if len(raw) != 32 {
		return "", fmt.Errorf("key length %d", len(raw))
	}
	return hex.EncodeToString(raw), nil
}

func uapiConfig(cfg Config) (string, error) {
	priv, err := hexKey(cfg.PrivateKey)
	if err != nil {
		return "", fmt.Errorf("private key: %w", err)
	}
	pub, err := hexKey(cfg.ServerPub)
	if err != nil {
		return "", fmt.Errorf("server key: %w", err)
	}
	return strings.Join([]string{
		"private_key=" + priv,
		fmt.Sprintf("jc=%d", cfg.Jc),
		fmt.Sprintf("jmin=%d", cfg.Jmin),
		fmt.Sprintf("jmax=%d", cfg.Jmax),
		fmt.Sprintf("s1=%d", cfg.S1),
		fmt.Sprintf("s2=%d", cfg.S2),
		fmt.Sprintf("h1=%d", cfg.H1),
		fmt.Sprintf("h2=%d", cfg.H2),
		fmt.Sprintf("h3=%d", cfg.H3),
		fmt.Sprintf("h4=%d", cfg.H4),
		"public_key=" + pub,
		"endpoint=" + cfg.Endpoint,
		"allowed_ip=0.0.0.0/0",
		fmt.Sprintf("persistent_keepalive_interval=%d", keepalive(cfg)),
		"",
	}, "\n"), nil
}

func keepalive(cfg Config) int {
	if cfg.KeepaliveSeconds == nil {
		return 21
	}
	if *cfg.KeepaliveSeconds < 0 || *cfg.KeepaliveSeconds > 600 {
		return 21
	}
	return *cfg.KeepaliveSeconds
}

// SelfTest brings up an AWG device on an in-memory TUN towards cfg.Endpoint
// and sends ICMP echo requests to target (an IPv4 address) through the
// tunnel. The first reply proves handshake plus data plane end to end; the
// following samples measure in-tunnel RTT. Failures are part of the report so
// the caller can display them verbatim; the report carries timings only.
func SelfTest(configJSON, target string, timeoutMs int) string {
	var cfg Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return "FAIL parse config: " + err.Error()
	}
	// The minted device state carries the CIDR shape ("ip/prefix") exactly
	// like the production tunnel config, so the selftest must accept it too —
	// otherwise the harness rejects the very input the production path takes.
	src, err := socksTunnelAddr(cfg.Address)
	if err != nil {
		return "FAIL " + err.Error()
	}
	dst, err := netip.ParseAddr(target)
	if err != nil || !dst.Is4() {
		return fmt.Sprintf("FAIL target must be IPv4: %v", err)
	}
	uapi, err := uapiConfig(cfg)
	if err != nil {
		return "FAIL " + err.Error()
	}

	ch := tuntest.NewChannelTUN()
	dev := device.NewDevice(ch.TUN(), conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "awg "))
	replies := make(chan time.Time, 16)
	stop := make(chan struct{})
	go func() {
		for {
			select {
			case <-stop:
				return
			case pkt, ok := <-ch.Inbound:
				if !ok {
					return
				}
				if isEchoReplyFrom(pkt, dst) {
					select {
					case replies <- time.Now():
					default:
					}
				}
			}
		}
	}()
	defer func() {
		dev.Close()
		close(stop)
	}()
	if err := dev.IpcSet(uapi); err != nil {
		return "FAIL ipc: " + err.Error()
	}
	if err := dev.Up(); err != nil {
		return "FAIL up: " + err.Error()
	}

	var seq uint16
	send := func() bool {
		seq++
		select {
		case ch.Outbound <- echoRequest(dst, src, seq):
			return true
		case <-time.After(2 * time.Second):
			return false
		}
	}
	var report strings.Builder
	start := time.Now()
	deadline := time.After(time.Duration(timeoutMs) * time.Millisecond)
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	send()
first:
	for {
		select {
		case <-replies:
			break first
		case <-ticker.C:
			send()
		case <-deadline:
			return fmt.Sprintf("FAIL no ICMP reply from %s within %dms", dst, timeoutMs)
		}
	}
	fmt.Fprintf(&report, "first reply (incl. handshake): %dms\n", time.Since(start).Milliseconds())

	const samples = 5
	var rtts []time.Duration
	for i := 0; i < samples; i++ {
		sent := time.Now()
		if !send() {
			continue
		}
		select {
		case at := <-replies:
			rtts = append(rtts, at.Sub(sent))
		case <-time.After(3 * time.Second):
		}
	}
	if len(rtts) == 0 {
		return report.String() + "FAIL no RTT samples after first reply"
	}
	minRTT, sum := rtts[0], time.Duration(0)
	for _, r := range rtts {
		sum += r
		if r < minRTT {
			minRTT = r
		}
	}
	fmt.Fprintf(&report, "rtt min/avg: %dms/%dms, %d/%d replies\n", minRTT.Milliseconds(), (sum / time.Duration(len(rtts))).Milliseconds(), len(rtts), samples)
	report.WriteString("PASS")
	return report.String()
}

// echoRequest builds an IPv4 ICMP echo request. tuntest.Ping is not used: it
// complements its checksums twice, which only a loopback WireGuard peer
// tolerates — a real kernel drops those packets as header errors.
func echoRequest(dst, src netip.Addr, seq uint16) []byte {
	pkt := make([]byte, 20+8+8)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:], uint16(len(pkt)))
	pkt[8] = 64
	pkt[9] = 1
	copy(pkt[12:16], src.AsSlice())
	copy(pkt[16:20], dst.AsSlice())
	binary.BigEndian.PutUint16(pkt[10:], inetChecksum(pkt[:20]))
	icmp := pkt[20:]
	icmp[0] = 8
	binary.BigEndian.PutUint16(icmp[4:], 0x504c)
	binary.BigEndian.PutUint16(icmp[6:], seq)
	binary.BigEndian.PutUint16(icmp[2:], inetChecksum(icmp))
	return pkt
}

func inetChecksum(b []byte) uint16 {
	var sum uint32
	for i := 0; i+1 < len(b); i += 2 {
		sum += uint32(binary.BigEndian.Uint16(b[i:]))
	}
	if len(b)%2 == 1 {
		sum += uint32(b[len(b)-1]) << 8
	}
	for sum > 0xffff {
		sum = sum>>16 + sum&0xffff
	}
	return ^uint16(sum)
}

func isEchoReplyFrom(pkt []byte, from netip.Addr) bool {
	if len(pkt) < 20 || pkt[0]>>4 != 4 || pkt[9] != 1 {
		return false
	}
	ihl := int(pkt[0]&0x0f) * 4
	if len(pkt) < ihl+8 {
		return false
	}
	src, _ := netip.AddrFromSlice(pkt[12:16])
	return src == from && pkt[ihl] == 0
}
