package integration

import (
	"context"
	"io"
	"log"
	"net"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
)

func startTestTerminator(t *testing.T, ctx context.Context, cfg server.Config) *server.Terminator {
	t.Helper()
	if cfg.Logger == nil {
		cfg.Logger = log.New(io.Discard, "", 0)
	}
	terminator, err := server.Start(ctx, cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		terminator.Close()
		terminator.Wait()
	})
	return terminator
}

func waitForShimStream(t *testing.T, shim *client.Shim, timeout time.Duration) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if shim.PoolHealth().Established > 0 {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("shim did not establish a stream within %s", timeout)
}

func TestDirectUDPCarrierLoopbackEcho(t *testing.T) {
	secret := "turnvk-direct-carrier-secret"
	terminatorPort := freeUDPPort(t)
	shimPort := freeUDPPort(t)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	startTestTerminator(t, ctx, server.Config{
		ListenAddr: &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		Secret:     secret,
	})

	var controlCalls atomic.Int32
	directCarrier := client.NewDirectUDPCarrier(func(network, address string, c syscall.RawConn) error {
		controlCalls.Add(1)
		return nil
	})
	shim, err := client.StartShim(ctx, client.Config{
		Secret:      secret,
		ServerAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort},
		StreamCount: 1,
		Carrier:     directCarrier,
		Logger:      log.New(io.Discard, "", 0),
	})
	if err != nil {
		t.Fatal(err)
	}
	defer func() {
		shim.Close()
		shim.Wait()
	}()

	waitForShimStream(t, shim, 5*time.Second)
	if controlCalls.Load() == 0 {
		t.Fatal("direct carrier did not apply socket control")
	}

	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer echoConn.Close()
	waitForEcho(t, echoConn, &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: shimPort}, []byte("direct-carrier-echo"), 3*time.Second)
}

type roundRobinCarrier struct {
	mu       sync.Mutex
	carriers []client.Carrier
	next     int
	uses     []int
}

func newRoundRobinCarrier(carriers ...client.Carrier) *roundRobinCarrier {
	return &roundRobinCarrier{carriers: carriers, uses: make([]int, len(carriers))}
}

func (c *roundRobinCarrier) OpenLink(ctx context.Context, request client.CarrierOpenRequest) (client.CarrierLink, error) {
	c.mu.Lock()
	idx := c.next % len(c.carriers)
	c.next++
	c.uses[idx]++
	carrier := c.carriers[idx]
	c.mu.Unlock()
	return carrier.OpenLink(ctx, request)
}

func (c *roundRobinCarrier) carrierUses() []int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]int(nil), c.uses...)
}

func TestHeterogeneousCarrierRotationKeepsEchoContinuity(t *testing.T) {
	secret := "turnvk-heterogeneous-carrier-secret"
	turnSecret := "turnvk-heterogeneous-turn-secret"
	turnPort := freeUDPPort(t)
	terminatorPort := freeUDPPort(t)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	startTestTerminator(t, ctx, server.Config{
		ListenAddr:     &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		Secret:         secret,
		TURNListenAddr: &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: turnPort},
		TURNRealm:      "turnvk.test",
		TURNUsername:   "turnvk",
		TURNPassword:   turnSecret,
	})

	turnCarrier := client.NewTURNCarrier(client.TURNCarrierConfig{
		Server:   net.JoinHostPort("127.0.0.1", strconv.Itoa(turnPort)),
		Username: "turnvk",
		Password: turnSecret,
		Realm:    "turnvk.test",
		Timeout:  2 * time.Second,
	})
	scripted := newRoundRobinCarrier(turnCarrier, client.NewDirectUDPCarrier(nil))

	summary, err := client.RunAllocationSoak(ctx, client.Config{
		Secret:        secret,
		ServerAddr:    &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: terminatorPort},
		StreamCount:   1,
		Carrier:       scripted,
		TURNTimeout:   2 * time.Second,
		RotationMin:   250 * time.Millisecond,
		RotationMax:   400 * time.Millisecond,
		RotationDrain: 150 * time.Millisecond,
		Logger:        log.New(io.Discard, "", 0),
	}, client.SoakSettings{Duration: 4 * time.Second, Interval: 20 * time.Millisecond, ProbeTimeout: 500 * time.Millisecond, Size: 64})
	if err != nil {
		t.Fatalf("heterogeneous carrier soak failed: %v", err)
	}
	uses := scripted.carrierUses()
	t.Logf("heterogeneous carrier soak: uses=%v cutovers=%d received=%d network_lost=%d cutover_lost=%d rotation_failures=%d stream_deaths=%d min_rtt=%s max_rtt=%s", uses, summary.RotationCutovers, summary.Received, summary.NetworkLost, summary.CutoverLost, summary.RotationFailures, summary.StreamDeaths, summary.MinRTT, summary.MaxRTT)
	if len(uses) != 2 || uses[0] == 0 || uses[1] == 0 {
		t.Fatalf("soak did not exercise both carriers: uses=%v summary=%+v", uses, summary)
	}
	if summary.RotationCutovers == 0 {
		t.Fatalf("soak did not rotate: %+v", summary)
	}
	if summary.RotationFailures != 0 || summary.StreamDeaths != 0 {
		t.Fatalf("heterogeneous carrier rotation had unscripted failures: %+v", summary)
	}
	if summary.Received == 0 {
		t.Fatalf("soak received no echoes: %+v", summary)
	}
	if summary.CutoverLost != 0 || summary.NetworkLost != 0 {
		t.Fatalf("heterogeneous carrier rotation lost probes on loopback: %+v", summary)
	}
	if summary.MinEstablished < 1 || summary.FinalEstablished != 1 || summary.TotalStreams != 1 {
		t.Fatalf("heterogeneous carrier pool health collapsed: %+v", summary)
	}
}
