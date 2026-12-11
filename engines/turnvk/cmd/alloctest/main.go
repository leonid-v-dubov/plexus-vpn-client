// Command alloctest is a throwaway recon harness: it performs one or more
// concurrent TURN allocations against a harvested endpoint pair and reports
// the result.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"net"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/pion/stun/v4"
	"github.com/pion/turn/v5"
)

type cred struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username"`
	Credential string   `json:"credential"`
}

type allocationResult struct {
	index     int
	relayAddr string
	elapsed   time.Duration
	err       error

	conn   net.PacketConn
	client *turn.Client
	relay  net.PacketConn
}

func main() {
	var (
		credPath = flag.String("cred", `C:\temp\vkturn-cred.json`, "harvested credential JSON path")
		count    = flag.Int("count", 1, "concurrent allocation count")
		hold     = flag.Duration("hold", 2*time.Second, "how long successful allocations are held open")
		timeout  = flag.Duration("timeout", 10*time.Second, "per-allocation timeout")
	)
	flag.Parse()
	if *count < 1 || *count > 32 {
		fmt.Println("count must be between 1 and 32")
		os.Exit(2)
	}
	if *hold < 0 || *hold > 30*time.Second {
		fmt.Println("hold must be between 0s and 30s")
		os.Exit(2)
	}

	raw, err := os.ReadFile(*credPath)
	if err != nil {
		fmt.Println("read cred:", err)
		os.Exit(1)
	}
	var c cred
	if err := json.Unmarshal(raw, &c); err != nil {
		fmt.Println("parse cred:", err)
		os.Exit(1)
	}
	if len(c.URLs) == 0 {
		fmt.Println("credential contains no urls")
		os.Exit(1)
	}
	hostport := strings.TrimPrefix(c.URLs[0], "turn:")
	host, port, err := net.SplitHostPort(hostport)
	if err != nil {
		fmt.Println("bad url:", err)
		os.Exit(1)
	}
	serverAddr := host + ":" + port
	fmt.Printf("allocating count=%d on %s user len=%d cred len=%d\n", *count, serverAddr, len(c.Username), len(c.Credential))

	results := make(chan allocationResult, *count)
	var wg sync.WaitGroup
	for i := 0; i < *count; i++ {
		wg.Add(1)
		go func(index int) {
			defer wg.Done()
			results <- allocate(index, serverAddr, c, *timeout)
		}(i)
	}
	wg.Wait()
	close(results)

	var successes []allocationResult
	failed := 0
	for result := range results {
		if result.err != nil {
			failed++
			fmt.Printf("alloc %d FAILED in %v: %v (%s)\n", result.index, result.elapsed.Round(time.Millisecond), result.err, errorClass(result.err))
			continue
		}
		fmt.Printf("alloc %d OK in %v — relayed address: %s\n", result.index, result.elapsed.Round(time.Millisecond), result.relayAddr)
		successes = append(successes, result)
	}
	fmt.Printf("summary: ok=%d failed=%d hold=%s\n", len(successes), failed, hold.String())
	if *hold > 0 && len(successes) > 0 {
		time.Sleep(*hold)
	}
	for _, result := range successes {
		_ = result.relay.Close()
		result.client.Close()
		_ = result.conn.Close()
	}
	if failed > 0 {
		os.Exit(1)
	}
}

func allocate(index int, serverAddr string, c cred, timeout time.Duration) allocationResult {
	start := time.Now()
	result := allocationResult{index: index}
	conn, err := net.ListenPacket("udp4", "0.0.0.0:0")
	if err != nil {
		result.err = fmt.Errorf("listen: %w", err)
		result.elapsed = time.Since(start)
		return result
	}
	result.conn = conn
	client, err := turn.NewClient(&turn.ClientConfig{
		STUNServerAddr:         serverAddr,
		TURNServerAddr:         serverAddr,
		Conn:                   conn,
		Username:               c.Username,
		Password:               c.Credential,
		Realm:                  "",
		RequestedAddressFamily: turn.RequestedAddressFamilyIPv4,
	})
	if err != nil {
		result.err = fmt.Errorf("new client: %w", err)
		result.elapsed = time.Since(start)
		_ = conn.Close()
		return result
	}
	result.client = client
	if err := client.Listen(); err != nil {
		result.err = fmt.Errorf("listen client: %w", err)
		result.elapsed = time.Since(start)
		client.Close()
		_ = conn.Close()
		return result
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	relay, err := client.AllocateWithContext(ctx)
	result.elapsed = time.Since(start)
	if err != nil {
		result.err = fmt.Errorf("allocate: %w", err)
		client.Close()
		_ = conn.Close()
		return result
	}
	result.relay = relay
	result.relayAddr = relay.LocalAddr().String()
	return result
}

func errorClass(err error) string {
	var turnErr *stun.TurnError
	if !errors.As(err, &turnErr) {
		return "transport/local-error"
	}
	return fmt.Sprintf("stun-%d", int(turnErr.ErrorCodeAttr.Code))
}
