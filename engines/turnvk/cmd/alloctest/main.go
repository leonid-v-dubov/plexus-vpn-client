// Command alloctest is a throwaway recon harness: it performs a single TURN
// allocation against a harvested endpoint pair and reports the result.
package main

import (
	"encoding/json"
	"fmt"
	"net"
	"os"
	"strings"
	"time"

	"github.com/pion/turn/v5"
)

type cred struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username"`
	Credential string   `json:"credential"`
}

func main() {
	raw, err := os.ReadFile(`C:\temp\vkturn-cred.json`)
	if err != nil {
		fmt.Println("read cred:", err)
		os.Exit(1)
	}
	var c cred
	if err := json.Unmarshal(raw, &c); err != nil {
		fmt.Println("parse cred:", err)
		os.Exit(1)
	}
	u := c.URLs[0]
	hostport := strings.TrimPrefix(u, "turn:")
	host, port, err := net.SplitHostPort(hostport)
	if err != nil {
		fmt.Println("bad url:", err)
		os.Exit(1)
	}
	fmt.Printf("allocating on %s user len=%d cred len=%d\n", hostport, len(c.Username), len(c.Credential))
	conn, err := net.ListenPacket("udp4", "0.0.0.0:0")
	if err != nil {
		fmt.Println("listen:", err)
		os.Exit(1)
	}
	defer conn.Close()
	client, err := turn.NewClient(&turn.ClientConfig{
		STUNServerAddr: host + ":" + port,
		TURNServerAddr: host + ":" + port,
		Conn:           conn,
		Username:       c.Username,
		Password:       c.Credential,
		Realm:          "",
		RequestedAddressFamily: turn.RequestedAddressFamilyIPv4,
	})
	if err != nil {
		fmt.Println("new client:", err)
		os.Exit(1)
	}
	defer client.Close()
	if err := client.Listen(); err != nil {
		fmt.Println("listen client:", err)
		os.Exit(1)
	}
	start := time.Now()
	relay, err := client.Allocate()
	if err != nil {
		fmt.Println("ALLOCATE FAILED:", err)
		os.Exit(1)
	}
	fmt.Printf("ALLOCATE OK in %v — relayed address: %v\n", time.Since(start).Round(time.Millisecond), relay.LocalAddr())
	_ = relay.Close()
}
