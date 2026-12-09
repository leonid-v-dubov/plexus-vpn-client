package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
)

func main() {
	var (
		turnServer = flag.String("turn", "", "TURN server host:port")
		turnTLS    = flag.Bool("turn-tls", false, "use TCP/TLS for the TURN control connection")
		turnTCP    = flag.Bool("turn-tcp", false, "use plain TCP for the TURN control connection")
		turnSNI    = flag.String("turn-sni", "", "TLS server name override for the TURN control connection")
		username   = flag.String("user", "", "TURN username")
		password   = flag.String("pass", "", "TURN password")
		secret     = flag.String("secret", "", "terminator shared secret")
		realm      = flag.String("realm", "", "optional TURN realm override")
		peer       = flag.String("peer", "", "terminator UDP ip:port")
		listen     = flag.String("listen", "127.0.0.1:0", "local UDP listen address")
		streams    = flag.Int("streams", 2, "number of parallel TURN allocation streams")
	)
	flag.Parse()

	if *turnServer == "" || *username == "" || *password == "" || *secret == "" || *peer == "" {
		fmt.Fprintf(os.Stderr, "required flags: -turn, -user, -pass, -secret, -peer\n")
		os.Exit(2)
	}
	serverAddr, err := net.ResolveUDPAddr("udp", *peer)
	if err != nil {
		fmt.Fprintf(os.Stderr, "resolve -peer: %v\n", err)
		os.Exit(2)
	}
	listenAddr, err := net.ResolveUDPAddr("udp", *listen)
	if err != nil {
		fmt.Fprintf(os.Stderr, "resolve -listen: %v\n", err)
		os.Exit(2)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	logger := log.New(os.Stderr, "turnvk-client ", log.LstdFlags|log.Lmicroseconds)
	err = client.RunShim(ctx, client.Config{
		TURNServer:     *turnServer,
		Username:       *username,
		Password:       *password,
		Secret:         *secret,
		Realm:          *realm,
		ServerAddr:     serverAddr,
		ListenAddr:     listenAddr,
		StreamCount:    *streams,
		UseTLS:         *turnTLS,
		UseTCP:         *turnTCP,
		TURNServerName: *turnSNI,
		TURNTimeout:    15 * time.Second,
		Logger:         logger,
	})
	if err != nil {
		logger.Printf("fatal: %v", err)
		os.Exit(1)
	}
}
