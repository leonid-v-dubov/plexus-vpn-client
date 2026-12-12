package integration

import (
	"context"
	"encoding/hex"
	"errors"
	"io"
	"log"
	"net"
	"testing"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

// startV2Loopback brings up a master-key terminator with a stable pinned
// certificate plus the echo upstream, mirroring the production shape.
func startV2Loopback(t *testing.T, ctx context.Context, master []byte) (terminatorPort, upstreamPort, shimPort int, certFP []byte) {
	t.Helper()
	cert, err := media.GeneratePersistentCertificate()
	if err != nil {
		t.Fatal(err)
	}
	fpHex, err := media.FingerprintHex(cert)
	if err != nil {
		t.Fatal(err)
	}
	certFP, err = hexDecode32(fpHex)
	if err != nil {
		t.Fatal(err)
	}

	upstreamPort = freeUDPPort(t)
	terminatorPort = freeUDPPort(t)
	shimPort = freeUDPPort(t)

	upstreamConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: upstreamPort})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { upstreamConn.Close() })
	go func() {
		buf := make([]byte, 8192)
		for {
			n, addr, err := upstreamConn.ReadFromUDP(buf)
			if err != nil {
				return
			}
			_, _ = upstreamConn.WriteToUDP(buf[:n], addr)
		}
	}()

	go func() {
		_ = server.Run(ctx, server.Config{
			ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			MasterKey:   master,
			Certificate: cert,
			ForwardAddr: &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: upstreamPort},
			Logger:      log.New(io.Discard, "", 0),
		})
	}()
	return terminatorPort, upstreamPort, shimPort, certFP
}

func hexDecode32(s string) ([]byte, error) {
	raw, err := hex.DecodeString(s)
	if err != nil {
		return nil, err
	}
	if len(raw) != 32 {
		return nil, errors.New("fingerprint hex must decode to 32 bytes")
	}
	return raw, nil
}

func TestLoopbackV2EndToEnd(t *testing.T) {
	master := []byte("0123456789abcdef0123456789abcdef")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	terminatorPort, _, shimPort, certFP := startV2Loopback(t, ctx, master)

	// The client knows only what the subscription document carries: the key
	// locator, the derived per-user secret and the certificate fingerprint.
	kid := wire.DeriveKeyID(master, []byte("subscription-token"))
	userSecret := wire.DeriveUserSecret(master, kid[:])

	clientErr := make(chan error, 1)
	go func() {
		clientErr <- client.RunShim(ctx, client.Config{
			Secret:      string(userSecret),
			Kid:         kid,
			CertFP:      certFP,
			ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort},
			StreamCount: 1,
			Carrier:     client.NewDirectUDPCarrier(nil),
			Logger:      log.New(io.Discard, "", 0),
		})
	}()

	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer echoConn.Close()
	shimAddr := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort}

	waitForEcho(t, echoConn, shimAddr, []byte("v2-echo-datagram"), 8*time.Second)
}

func TestLoopbackV2RejectsWrongSecret(t *testing.T) {
	master := []byte("0123456789abcdef0123456789abcdef")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	terminatorPort, _, shimPort, certFP := startV2Loopback(t, ctx, master)

	// A different user's derived secret must never authorize: the locator is
	// honestly correct but the proof comes from foreign material.
	kid := wire.DeriveKeyID(master, []byte("subscription-token"))
	foreignKid := wire.DeriveKeyID(master, []byte("other-token"))
	foreignSecret := wire.DeriveUserSecret(master, foreignKid[:])

	go func() {
		_ = client.RunShim(ctx, client.Config{
			Secret:      string(foreignSecret),
			Kid:         kid,
			CertFP:      certFP,
			ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort},
			StreamCount: 1,
			Carrier:     client.NewDirectUDPCarrier(nil),
			Logger:      log.New(io.Discard, "", 0),
		})
	}()

	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer echoConn.Close()
	shimAddr := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort}

	deadline := time.Now().Add(4 * time.Second)
	buf := make([]byte, 8192)
	payload := []byte("must-never-echo")
	for time.Now().Before(deadline) {
		_, _ = echoConn.WriteToUDP(payload, shimAddr)
		_ = echoConn.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
		n, _, err := echoConn.ReadFromUDP(buf)
		if err == nil && n > 0 {
			t.Fatal("echo received with a foreign per-user secret — derivation isolation broken")
		}
	}
}

func TestLoopbackV2RejectsWrongFingerprint(t *testing.T) {
	master := []byte("0123456789abcdef0123456789abcdef")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	terminatorPort, _, shimPort, certFP := startV2Loopback(t, ctx, master)

	// A relay-path attacker terminating the media session cannot present the
	// pinned certificate: even with the honestly correct per-user secret the
	// client must refuse before the first hello.
	corrupted := append([]byte(nil), certFP...)
	corrupted[0] ^= 0xff
	kid := wire.DeriveKeyID(master, []byte("subscription-token"))
	userSecret := wire.DeriveUserSecret(master, kid[:])

	go func() {
		_ = client.RunShim(ctx, client.Config{
			Secret:      string(userSecret),
			Kid:         kid,
			CertFP:      corrupted,
			ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort},
			StreamCount: 1,
			Carrier:     client.NewDirectUDPCarrier(nil),
			Logger:      log.New(io.Discard, "", 0),
		})
	}()

	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer echoConn.Close()
	shimAddr := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort}

	deadline := time.Now().Add(4 * time.Second)
	buf := make([]byte, 8192)
	payload := []byte("must-never-echo")
	for time.Now().Before(deadline) {
		_, _ = echoConn.WriteToUDP(payload, shimAddr)
		_ = echoConn.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
		n, _, err := echoConn.ReadFromUDP(buf)
		if err == nil && n > 0 {
			t.Fatal("echo received despite certificate fingerprint mismatch — pinning broken")
		}
	}
}
