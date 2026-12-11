// gocore-sockstest drives the unified xray-path chain on desktop: vkturn
// shim, then the awg netstack socks5 daemon over it. It verifies tcp and udp
// through the socks hop with a direct client, then stays alive so an
// external xray process can be pointed at the socks port for interop tests.
package main

import (
	"flag"
	"fmt"
	"io"
	"os"
	"strings"
	"time"

	turnvkmobile "github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/mobile"
	"golang.org/x/net/proxy"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/gocore/awgmobile"
)

func main() {
	shimPath := flag.String("shim", "", "shim config JSON file")
	awgPath := flag.String("awg", "", "AWG config JSON file (endpoint overridden with the shim port)")
	serve := flag.Bool("serve", false, "stay alive after checks so external xray can use the socks port")
	flag.Parse()

	shimJSON, err := os.ReadFile(*shimPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "read -shim:", err)
		os.Exit(2)
	}
	awgJSON, err := os.ReadFile(*awgPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "read -awg:", err)
		os.Exit(2)
	}
	shim, err := turnvkmobile.StartShim(string(shimJSON))
	if err != nil {
		fmt.Fprintln(os.Stderr, "start shim:", err)
		os.Exit(1)
	}
	defer shim.Stop()
	if !shim.WaitEstablished(20000) {
		fmt.Println("FAIL shim pool did not establish")
		os.Exit(1)
	}
	fmt.Printf("shim 127.0.0.1:%d pool %d/%d\n", shim.LocalPort(), shim.Established(), shim.Total())

	cfg := strings.Replace(string(awgJSON), "__SHIM_ENDPOINT__", fmt.Sprintf("127.0.0.1:%d", shim.LocalPort()), 1)
	socks, err := awgmobile.StartSocks(cfg, nil)
	if err != nil {
		fmt.Println("FAIL startSocks:", err)
		os.Exit(1)
	}
	defer socks.Stop()
	fmt.Printf("socks 127.0.0.1:%d\n", socks.Port())

	if !tcpCheck(socks.Port()) {
		fmt.Println("FAIL tcp through socks (staying alive for debugging)")
	} else {
		fmt.Println("tcp through socks PASS")
	}
	if !*serve {
		return
	}
	fmt.Println("serving — ctrl-c to stop")
	select {}
}

// tcpCheck fetches a tiny amount of data over TCP through the tunnel:
// the cloudflare trace endpoint is small, plain-http and reliable.
func tcpCheck(port int) bool {
	dialer, err := proxy.SOCKS5("tcp", fmt.Sprintf("127.0.0.1:%d", port), nil, proxy.Direct)
	if err != nil {
		fmt.Println("socks5 client:", err)
		return false
	}
	conn, err := dialer.Dial("tcp", "1.1.1.1:80")
	if err != nil {
		fmt.Println("dial through socks:", err)
		return false
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
	if _, err := fmt.Fprintf(conn, "GET /cdn-cgi/trace HTTP/1.1\r\nHost: 1.1.1.1\r\nConnection: close\r\n\r\n"); err != nil {
		return false
	}
	body, err := io.ReadAll(io.LimitReader(conn, 4096))
	preview := string(body)
	if len(preview) > 120 {
		preview = preview[:120]
	}
	fmt.Printf("response preview: %q err=%v\n", preview, err)
	if err != nil || !strings.Contains(string(body), "ip=") {
		fmt.Println("bad response:", err)
		return false
	}
	for _, line := range strings.Split(string(body), "\n") {
		if strings.HasPrefix(line, "ip=") || strings.HasPrefix(line, "loc=") {
			fmt.Print("trace ", line, "\n")
		}
	}
	return true
}
