package awgmobile

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"golang.org/x/net/dns/dnsmessage"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

// The loopback e2e stands up a full in-process AWG "server": a second
// netstack device reachable only through the encrypted tunnel, carrying a
// TCP echo, a UDP echo and a minimal DNS responder at the resolver address.
// The client path is StartSocks exactly as the app runs it; assertions go
// through the socks5 wire protocol on 127.0.0.1.

const (
	testClientIP   = "10.9.0.1"
	testServerIP   = "10.9.0.2"
	testResolverIP = "9.9.9.9" // deliberately not the default: proves dns_resolver is honored
	testTCPPort    = 8080
	testUDPPort    = 8081
)

type testKeypair struct {
	priv string
	pub  string
}

func genKeypair(t *testing.T) testKeypair {
	t.Helper()
	raw, err := GenerateKey()
	if err != nil {
		t.Fatal(err)
	}
	var pair struct {
		Private string `json:"private"`
		Public  string `json:"public"`
	}
	if err := json.Unmarshal([]byte(raw), &pair); err != nil {
		t.Fatal(err)
	}
	return testKeypair{priv: pair.Private, pub: pair.Public}
}

// startAwgServer runs an in-process AWG peer bound to an OS UDP port on
// loopback, with TCP/UDP echo and a DNS responder living on its netstack.
func startAwgServer(t *testing.T, clientPub, serverPriv string) int {
	t.Helper()
	serverIP := netip.MustParseAddr(testServerIP)
	resolverIP := netip.MustParseAddr(testResolverIP)
	tunDev, nsNet, err := netstack.CreateNetTUN([]netip.Addr{serverIP, resolverIP}, nil, defaultSocksMTU)
	if err != nil {
		t.Fatal(err)
	}
	dev := device.NewDevice(wrapNetstackDevice(tunDev), conn.NewStdNetBind(), device.NewLogger(device.LogLevelError, "awgsrv "))

	port := freeUDPPort(t)
	srvPrivHex, err := hexKey(serverPriv)
	if err != nil {
		t.Fatal(err)
	}
	cliPubHex, err := hexKey(clientPub)
	if err != nil {
		t.Fatal(err)
	}
	uapi := strings.Join([]string{
		"private_key=" + srvPrivHex,
		fmt.Sprintf("listen_port=%d", port),
		"jc=8", "jmin=47", "jmax=295", "s1=96", "s2=17",
		"h1=406609121", "h2=1052012325", "h3=1026978903", "h4=564094504",
		"public_key=" + cliPubHex,
		"allowed_ip=" + testClientIP + "/32",
		"",
	}, "\n")
	if err := dev.IpcSet(uapi); err != nil {
		t.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(dev.Close)

	tcpLn, err := nsNet.ListenTCPAddrPort(netip.AddrPortFrom(serverIP, testTCPPort))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			c, err := tcpLn.Accept()
			if err != nil {
				return
			}
			go func() {
				io.Copy(c, c)
				c.Close()
			}()
		}
	}()

	udpEcho, err := nsNet.ListenUDPAddrPort(netip.AddrPortFrom(serverIP, testUDPPort))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		buf := make([]byte, 64*1024)
		for {
			n, raddr, err := udpEcho.ReadFrom(buf)
			if err != nil {
				return
			}
			udpEcho.WriteTo(buf[:n], raddr)
		}
	}()

	dnsLn, err := nsNet.ListenUDPAddrPort(netip.AddrPortFrom(resolverIP, 53))
	if err != nil {
		t.Fatal(err)
	}
	go serveLoopbackDNS(dnsLn, serverIP)
	return port
}

// serveLoopbackDNS answers every A query with the server tunnel IP and
// every other type with an empty NOERROR, enough for LookupContextHost.
func serveLoopbackDNS(conn net.PacketConn, answer netip.Addr) {
	buf := make([]byte, 4096)
	for {
		n, raddr, err := conn.ReadFrom(buf)
		if err != nil {
			return
		}
		var parser dnsmessage.Parser
		hdr, err := parser.Start(buf[:n])
		if err != nil {
			continue
		}
		resp := dnsmessage.Message{
			Header: dnsmessage.Header{ID: hdr.ID, Response: true, RecursionAvailable: true},
		}
		for {
			q, err := parser.Question()
			if err != nil {
				break
			}
			resp.Questions = append(resp.Questions, q)
			if q.Type != dnsmessage.TypeA {
				continue
			}
			resp.Answers = append(resp.Answers, dnsmessage.Resource{
				Header: dnsmessage.ResourceHeader{Name: q.Name, Type: dnsmessage.TypeA, Class: q.Class, TTL: 60},
				Body:   &dnsmessage.AResource{A: answer.As4()},
			})
		}
		raw, err := resp.Pack()
		if err != nil {
			continue
		}
		conn.WriteTo(raw, raddr)
	}
}

func freeUDPPort(t *testing.T) int {
	t.Helper()
	c, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1")})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	return c.LocalAddr().(*net.UDPAddr).Port
}

// socksClient is a minimal socks5 client driving the wire protocol by hand
// so the test asserts on bytes, not on a library's interpretation.
type socksClient struct {
	conn net.Conn
}

func dialSocks(t *testing.T, port int) *socksClient {
	t.Helper()
	c, err := net.DialTimeout("tcp4", fmt.Sprintf("127.0.0.1:%d", port), 5*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := c.Write([]byte{0x05, 0x01, 0x00}); err != nil {
		t.Fatal(err)
	}
	var resp [2]byte
	if _, err := io.ReadFull(c, resp[:]); err != nil {
		t.Fatal(err)
	}
	if resp != [2]byte{0x05, 0x00} {
		t.Fatalf("greeting rejected: %v", resp)
	}
	return &socksClient{conn: c}
}

// request sends a CONNECT/UDP-ASSOCIATE request for an IPv4, domain or IPv6
// target and returns the REP byte plus the bound port.
func (c *socksClient) request(t *testing.T, cmd byte, atyp byte, dst string, port uint16) (byte, uint16) {
	t.Helper()
	req := []byte{0x05, cmd, 0x00, atyp}
	switch atyp {
	case socksAtypV4:
		req = append(req, netip.MustParseAddr(dst).AsSlice()...)
	case socksAtypV6:
		req = append(req, netip.MustParseAddr(dst).AsSlice()...)
	case socksAtypDomain:
		req = append(req, byte(len(dst)))
		req = append(req, dst...)
	}
	var portRaw [2]byte
	binary.BigEndian.PutUint16(portRaw[:], port)
	req = append(req, portRaw[:]...)
	if _, err := c.conn.Write(req); err != nil {
		t.Fatal(err)
	}
	var head [4]byte
	if _, err := io.ReadFull(c.conn, head[:]); err != nil {
		t.Fatal(err)
	}
	if head[0] != 0x05 {
		t.Fatalf("bad reply version %d", head[0])
	}
	var bound uint16
	switch head[3] {
	case socksAtypV4:
		var rest [6]byte
		if _, err := io.ReadFull(c.conn, rest[:]); err != nil {
			t.Fatal(err)
		}
		bound = binary.BigEndian.Uint16(rest[4:6])
	case socksAtypV6:
		var rest [18]byte
		if _, err := io.ReadFull(c.conn, rest[:]); err != nil {
			t.Fatal(err)
		}
		bound = binary.BigEndian.Uint16(rest[16:18])
	default:
		t.Fatalf("bad reply atyp %d", head[3])
	}
	return head[1], bound
}

func (c *socksClient) connectV4(t *testing.T, dst string, port uint16) {
	t.Helper()
	if rep, _ := c.request(t, socksCmdConnect, socksAtypV4, dst, port); rep != socksRepOK {
		t.Fatalf("connect rep=%d", rep)
	}
}

func (c *socksClient) echo(t *testing.T, payload []byte) {
	t.Helper()
	if _, err := c.conn.Write(payload); err != nil {
		t.Fatal(err)
	}
	got := make([]byte, len(payload))
	if _, err := io.ReadFull(c.conn, got); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got, payload) {
		t.Fatalf("echo mismatch: got %d bytes", len(got))
	}
}

func TestSocksTunnelEndToEnd(t *testing.T) {
	client := genKeypair(t)
	server := genKeypair(t)
	serverPort := startAwgServer(t, client.pub, server.priv)

	cfg := Config{
		PrivateKey: client.priv,
		Address:    testClientIP + "/24", // exercises the ip/prefix lenient parse
		ServerPub:  server.pub,
		Endpoint:   fmt.Sprintf("127.0.0.1:%d", serverPort),
		Jc:         8,
		Jmin:       47,
		Jmax:       295,
		S1:         96,
		S2:         17,
		H1:         406609121,
		H2:         1052012325,
		H3:         1026978903,
		H4:         564094504,
		DNSResolver: testResolverIP,
	}
	raw, err := json.Marshal(cfg)
	if err != nil {
		t.Fatal(err)
	}
	h, err := StartSocks(string(raw), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer h.Stop()
	if h.Port() <= 0 {
		t.Fatalf("bad socks port %d", h.Port())
	}

	// TCP CONNECT to an IPv4 literal through the tunnel.
	c := dialSocks(t, h.Port())
	c.connectV4(t, testServerIP, testTCPPort)
	c.echo(t, []byte("tunnel-tcp-echo"))
	c.conn.Close()

	// TCP CONNECT to a domain resolved by the in-tunnel DNS responder.
	c = dialSocks(t, h.Port())
	if rep, _ := c.request(t, socksCmdConnect, socksAtypDomain, "anything.test", testTCPPort); rep != socksRepOK {
		t.Fatalf("domain connect rep=%d", rep)
	}
	c.echo(t, []byte("domain-via-tunnel-dns"))
	c.conn.Close()

	// UDP ASSOCIATE to an IPv4 literal.
	c = dialSocks(t, h.Port())
	rep, udpPort := c.request(t, socksCmdUDP, socksAtypV4, "0.0.0.0", 0)
	if rep != socksRepOK || udpPort == 0 {
		t.Fatalf("associate rep=%d port=%d", rep, udpPort)
	}
	udp, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP("127.0.0.1")})
	if err != nil {
		t.Fatal(err)
	}
	defer udp.Close()
	payload := []byte("udp-through-tunnel")
	dgram := []byte{0, 0, 0, socksAtypV4}
	dgram = append(dgram, netip.MustParseAddr(testServerIP).AsSlice()...)
	var dport [2]byte
	binary.BigEndian.PutUint16(dport[:], testUDPPort)
	dgram = append(dgram, dport[:]...)
	dgram = append(dgram, payload...)
	relayAddr := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: int(udpPort)}
	deadline := time.Now().Add(15 * time.Second)
	for {
		if _, err := udp.WriteToUDP(dgram, relayAddr); err != nil {
			t.Fatal(err)
		}
		udp.SetReadDeadline(time.Now().Add(3 * time.Second))
		rbuf := make([]byte, 2048)
		n, _, err := udp.ReadFromUDP(rbuf)
		if err == nil {
			// {rsv,rsv,frag,atyp,addr,port}+payload
			if n < 10 || !bytes.Equal(rbuf[10:n], payload) {
				t.Fatalf("bad udp reply: %d bytes", n)
			}
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("no udp echo reply within deadline")
		}
	}
	c.conn.Close()

	// UDP ASSOCIATE with a domain destination resolved in-tunnel.
	c = dialSocks(t, h.Port())
	rep, udpPort = c.request(t, socksCmdUDP, socksAtypV4, "0.0.0.0", 0)
	if rep != socksRepOK {
		t.Fatalf("associate rep=%d", rep)
	}
	dgram = []byte{0, 0, 0, socksAtypDomain, byte(len("anything.test"))}
	dgram = append(dgram, "anything.test"...)
	dgram = append(dgram, dport[:]...)
	dgram = append(dgram, payload...)
	relayAddr = &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: int(udpPort)}
	deadline = time.Now().Add(15 * time.Second)
	for {
		if _, err := udp.WriteToUDP(dgram, relayAddr); err != nil {
			t.Fatal(err)
		}
		udp.SetReadDeadline(time.Now().Add(3 * time.Second))
		rbuf := make([]byte, 2048)
		n, _, err := udp.ReadFromUDP(rbuf)
		if err == nil {
			if n < 10 || !bytes.Equal(rbuf[10:n], payload) {
				t.Fatalf("bad udp domain reply: %d bytes", n)
			}
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("no udp domain echo reply within deadline")
		}
	}
	c.conn.Close()

	// IPv6 ATYP is declined cleanly: the netstack is IPv4-only in v1.
	c = dialSocks(t, h.Port())
	if rep, _ := c.request(t, socksCmdConnect, socksAtypV6, "2001:db8::1", 443); rep != socksRepAtypUnsupported {
		t.Fatalf("v6 connect rep=%d, want %d", rep, socksRepAtypUnsupported)
	}
	c.conn.Close()

	if err := h.Rebind(); err != nil {
		t.Fatalf("rebind: %v", err)
	}

	stats, err := h.Stats()
	if err != nil {
		t.Fatal(err)
	}
	var counters struct {
		RxBytes          int64 `json:"rx_bytes"`
		TxBytes          int64 `json:"tx_bytes"`
		LastHandshakeSec int64 `json:"last_handshake_sec"`
	}
	if err := json.Unmarshal([]byte(stats), &counters); err != nil {
		t.Fatalf("stats not json: %v", err)
	}
	if counters.TxBytes == 0 || counters.RxBytes == 0 {
		t.Fatalf("expected nonzero counters, got %s", stats)
	}
	if strings.Contains(stats, "private") || strings.Contains(stats, "key") {
		t.Fatalf("key material leaked into stats: %s", stats)
	}
}

func TestStartSocksRejectsUnsafeConfig(t *testing.T) {
	pair := genKeypair(t)
	base := Config{
		PrivateKey: pair.priv,
		Address:    testClientIP,
		ServerPub:  pair.pub,
	}
	for name, mutate := range map[string]func(*Config){
		"non-loopback endpoint without protector": func(c *Config) {
			c.Endpoint = "192.0.2.1:51820"
		},
		"bad tunnel address": func(c *Config) {
			c.Endpoint = "127.0.0.1:1"
			c.Address = "not-an-ip"
		},
		"ipv6 tunnel address": func(c *Config) {
			c.Endpoint = "127.0.0.1:1"
			c.Address = "fd00::1"
		},
		"bad resolver": func(c *Config) {
			c.Endpoint = "127.0.0.1:1"
			c.DNSResolver = "::1"
		},
	} {
		cfg := base
		mutate(&cfg)
		raw, _ := json.Marshal(cfg)
		if h, err := StartSocks(string(raw), nil); err == nil {
			h.Stop()
			t.Errorf("%s: expected error, got port %d", name, h.Port())
		}
	}
}
