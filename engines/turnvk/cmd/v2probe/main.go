// v2probe verifies a live protocol-v2 terminator end-to-end from the
// operator machine over direct UDP: it performs the cert-pinned handshake
// with exactly the material a subscription document carries (kid, per-user
// secret, certificate fingerprint) and measures echo roundtrips through the
// shim's loopback socket. Negative modes corrupt one input and require the
// session to fail — a success there means the isolation or the pin is broken.
package main

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"strings"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
)

func main() {
	var (
		terminator = flag.String("terminator", "", "terminator UDP ip:port")
		kidHex     = flag.String("kid", "", "16-hex key locator from the subscription line")
		usecretB64 = flag.String("usecret", "", "base64 per-user secret from the subscription line")
		usecretFile = flag.String("usecret-file", "", "path to a file holding the base64 per-user secret (avoids shell quoting)")
		certfpHex  = flag.String("certfp", "", "64-hex certificate fingerprint pin")
		corruptFP  = flag.Bool("corrupt-fp", false, "negative test: corrupt the fingerprint pin — the session must fail")
		corruptSec = flag.Bool("corrupt-secret", false, "negative test: corrupt the secret — the session must fail")
		window     = flag.Duration("window", 12*time.Second, "overall verification window")
	)
	flag.Parse()

	if *terminator == "" || *kidHex == "" || (*usecretB64 == "" && *usecretFile == "") || *certfpHex == "" {
		fmt.Fprintln(os.Stderr, "required: -terminator -kid -usecret -certfp")
		os.Exit(2)
	}
	kidRaw, err := hex.DecodeString(*kidHex)
	if err != nil || len(kidRaw) != 8 {
		fmt.Fprintln(os.Stderr, "kid must decode to 8 bytes")
		os.Exit(2)
	}
	usecretB64Val := *usecretB64
	if v := os.Getenv("V2PROBE_USECRET"); v != "" {
		usecretB64Val = v
	}
	if *usecretFile != "" {
		raw, ferr := os.ReadFile(*usecretFile)
		if ferr != nil {
			fmt.Fprintf(os.Stderr, "read usecret file: %v\n", ferr)
			os.Exit(2)
		}
		usecretB64Val = string(raw)
	}
	usecretB64Val = strings.TrimSpace(usecretB64Val)
	usecret, err := base64.StdEncoding.DecodeString(usecretB64Val)
	if err != nil || len(usecret) < 16 {
		fmt.Fprintln(os.Stderr, "usecret must be valid base64 of 16+ bytes")
		os.Exit(2)
	}
	certfp, err := hex.DecodeString(*certfpHex)
	if err != nil || len(certfp) != 32 {
		fmt.Fprintln(os.Stderr, "certfp must decode to 32 bytes")
		os.Exit(2)
	}
	if *corruptFP {
		certfp[0] ^= 0xff
	}
	if *corruptSec {
		usecret[0] ^= 0xff
	}

	addr, err := net.ResolveUDPAddr("udp", *terminator)
	if err != nil {
		fmt.Fprintf(os.Stderr, "resolve terminator: %v\n", err)
		os.Exit(2)
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	shim, err := client.StartShim(ctx, client.Config{
		Secret:      string(usecret),
		Kid:         [8]byte(kidRaw),
		CertFP:      certfp,
		ServerAddr:  addr,
		ListenAddr:  &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0},
		StreamCount: 1,
		Carrier:     client.NewDirectUDPCarrier(nil),
		Logger:      log.New(os.Stderr, "v2probe-shim ", log.LstdFlags|log.Lmicroseconds),
	})
	if err != nil {
		fmt.Fprintf(os.Stderr, "start shim: %v\n", err)
		os.Exit(1)
	}
	defer shim.Close()

	shimAddr, ok := shim.LocalAddr().(*net.UDPAddr)
	if !ok {
		fmt.Fprintln(os.Stderr, "shim local address is not UDP")
		os.Exit(1)
	}

	probeConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		fmt.Fprintf(os.Stderr, "probe socket: %v\n", err)
		os.Exit(1)
	}
	defer probeConn.Close()

	negative := *corruptFP || *corruptSec
	deadline := time.Now().Add(*window)
	payload := []byte("v2probe-echo-datagram")
	echoed := 0
	sent := 0
	buf := make([]byte, 8192)
	for time.Now().Before(deadline) {
		sent++
		_, _ = probeConn.WriteToUDP(payload, shimAddr)
		_ = probeConn.SetReadDeadline(time.Now().Add(700 * time.Millisecond))
		n, _, err := probeConn.ReadFromUDP(buf)
		if err == nil && n == len(payload) {
			echoed++
			if echoed >= 3 {
				break
			}
		}
		select {
		case <-shim.Done():
			fmt.Fprintln(os.Stderr, "shim exited during the window")
		default:
		}
		time.Sleep(200 * time.Millisecond)
	}

	if negative {
		if echoed > 0 {
			fmt.Printf("FAIL: echo succeeded %d times with corrupted material — isolation or pinning broken\n", echoed)
			os.Exit(1)
		}
		fmt.Printf("OK: negative control — no echo with corrupted material across %d attempts (window %s)\n", sent, *window)
		return
	}
	if echoed == 0 {
		fmt.Printf("FAIL: no echo across %d attempts in %s — v2 chain broken\n", sent, *window)
		os.Exit(1)
	}
	fmt.Printf("OK: %d echo roundtrips through the v2 cert-pinned chain (terminator %s)\n", echoed, *terminator)
}
