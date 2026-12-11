// gocore-selftest drives the exact gomobile-facing calls the Android debug
// self-test makes (vkturn shim, then AWG over it), for desktop verification.
package main

import (
	"flag"
	"fmt"
	"os"
	"strings"

	turnvkmobile "github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/mobile"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/gocore/awgmobile"
)

func main() {
	shimPath := flag.String("shim", "", "shim config JSON file")
	awgPath := flag.String("awg", "", "AWG config JSON file (endpoint is overridden with the shim port)")
	target := flag.String("target", "1.1.1.1", "IPv4 ICMP target through the tunnel")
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
	report := awgmobile.SelfTest(cfg, *target, 30000)
	fmt.Println(report)
	if !strings.HasSuffix(report, "PASS") {
		os.Exit(1)
	}
}
