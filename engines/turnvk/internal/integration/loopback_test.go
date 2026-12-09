package integration

import (
	"bytes"
	"context"
	"crypto/rand"
	"io"
	"log"
	"net"
	"strconv"
	"testing"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
)

func freeUDPPort(t *testing.T) int {
	t.Helper()
	conn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	port := conn.LocalAddr().(*net.UDPAddr).Port
	if err := conn.Close(); err != nil {
		t.Fatal(err)
	}
	return port
}

func waitForEcho(t *testing.T, conn *net.UDPConn, destination *net.UDPAddr, payload []byte, timeout time.Duration) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	buf := make([]byte, 8192)
	for time.Now().Before(deadline) {
		if _, err := conn.WriteToUDP(payload, destination); err != nil {
			t.Fatal(err)
		}
		_ = conn.SetReadDeadline(time.Now().Add(250 * time.Millisecond))
		n, _, err := conn.ReadFromUDP(buf)
		if err == nil && bytes.Equal(buf[:n], payload) {
			return
		}
	}
	t.Fatalf("no echo for %d-byte payload within %s", len(payload), timeout)
}

func TestLoopbackTURNMediaEcho(t *testing.T) {
	secret := "turnvk-loopback-secret"
	turnSecret := "turnvk-ephemeral-turn-password"
	turnPort := freeUDPPort(t)
	terminatorPort := freeUDPPort(t)
	shimPort := freeUDPPort(t)
	upstreamPort := freeUDPPort(t)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	upstreamConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: upstreamPort})
	if err != nil {
		t.Fatal(err)
	}
	defer upstreamConn.Close()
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

	serverErr := make(chan error, 1)
	go func() {
		serverErr <- server.Run(ctx, server.Config{
			ListenAddr:     &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			Secret:         secret,
			ForwardAddr:    &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: upstreamPort},
			TURNListenAddr: &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: turnPort},
			TURNRealm:      "turnvk.test",
			TURNUsername:   "turnvk",
			TURNPassword:   turnSecret,
			Logger:         log.New(io.Discard, "", 0),
		})
	}()

	clientErr := make(chan error, 1)
	go func() {
		clientErr <- client.RunShim(ctx, client.Config{
			TURNServer:  net.JoinHostPort("127.0.0.1", strconv.Itoa(turnPort)),
			Username:    "turnvk",
			Password:    turnSecret,
			Secret:      secret,
			Realm:       "turnvk.test",
			ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
			ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort},
			StreamCount: 1,
			Logger:      log.New(io.Discard, "", 0),
		})
	}()

	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer echoConn.Close()
	shimAddr := &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort}

	small := []byte("wireguard-like-small-datagram")
	waitForEcho(t, echoConn, shimAddr, small, 8*time.Second)

	large := make([]byte, 2500)
	if _, err := rand.Read(large); err != nil {
		t.Fatal(err)
	}
	waitForEcho(t, echoConn, shimAddr, large, 5*time.Second)

	probeSummary, err := client.RunProbe(ctx, client.Config{
		TURNServer:  net.JoinHostPort("127.0.0.1", strconv.Itoa(turnPort)),
		Username:    "turnvk",
		Password:    turnSecret,
		Secret:      secret,
		Realm:       "turnvk.test",
		ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		StreamCount: 1,
		Logger:      log.New(io.Discard, "", 0),
	}, client.ProbeSettings{Count: 8, Size: 128, Interval: time.Millisecond, Timeout: time.Second, Window: 3})
	if err != nil {
		t.Fatalf("probe failed: %v", err)
	}
	if probeSummary.Received == 0 || probeSummary.Lost == probeSummary.Sent {
		t.Fatalf("probe received no echoes: %+v", probeSummary)
	}

	downstreamSummary, err := client.RunDownstreamProbe(ctx, client.Config{
		TURNServer:  net.JoinHostPort("127.0.0.1", strconv.Itoa(turnPort)),
		Username:    "turnvk",
		Password:    turnSecret,
		Secret:      secret,
		Realm:       "turnvk.test",
		ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		StreamCount: 1,
		Logger:      log.New(io.Discard, "", 0),
	}, client.DownstreamSettings{Count: 32, Size: 128, Interval: time.Millisecond, Timeout: time.Second})
	if err != nil {
		t.Fatalf("downstream probe failed: %v", err)
	}
	if downstreamSummary.Received == 0 || downstreamSummary.Lost == downstreamSummary.Requested {
		t.Fatalf("downstream probe received no payloads: %+v", downstreamSummary)
	}

	soakSummary, err := client.RunAllocationSoak(ctx, client.Config{
		TURNServer:     net.JoinHostPort("127.0.0.1", strconv.Itoa(turnPort)),
		Username:       "turnvk",
		Password:       turnSecret,
		Secret:         secret,
		Realm:          "turnvk.test",
		ServerAddr:     &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		StreamCount:    1,
		RebindInterval: time.Minute,
		Logger:         log.New(io.Discard, "", 0),
	}, client.SoakSettings{Duration: 1200 * time.Millisecond, Interval: 50 * time.Millisecond, ProbeTimeout: 300 * time.Millisecond, Size: 64})
	if err != nil {
		t.Fatalf("allocation soak failed: %v", err)
	}
	if soakSummary.Received == 0 {
		t.Fatalf("allocation soak received no echoes: %+v", soakSummary)
	}

	cancel()
	select {
	case err := <-serverErr:
		if err != nil {
			t.Fatalf("server returned error: %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("server did not stop")
	}
	select {
	case err := <-clientErr:
		if err != nil {
			t.Fatalf("client returned error: %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("client did not stop")
	}
}
