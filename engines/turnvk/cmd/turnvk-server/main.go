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

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/cmdutil"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
)

func main() {
	var (
		listen       = flag.String("listen", ":46000", "terminator UDP listen address")
		secret       = flag.String("secret", "", "shared hello/terminator secret")
		secretFile   = flag.String("secret-file", "", "path to file with the terminator shared secret")
		forward      = flag.String("forward", "", "optional upstream UDP ip:port (for example an AWG endpoint); empty echoes data")
		embeddedTURN = flag.String("embedded-turn", "", "optional loopback TURN listen address for the local harness")
		turnRealm    = flag.String("turn-realm", "turnvk.test", "embedded TURN realm")
		turnUser     = flag.String("turn-user", "turnvk", "embedded TURN username")
		turnPass     = flag.String("turn-pass", "turnvk", "embedded TURN password")
	)
	flag.Parse()
	if resolved, err := cmdutil.ResolveSecret(*secret, *secretFile); err != nil {
		fmt.Fprintf(os.Stderr, "resolve -secret-file: %v\n", err)
		os.Exit(2)
	} else {
		*secret = resolved
	}
	if *secret == "" {
		fmt.Fprintf(os.Stderr, "required flag: -secret\n")
		os.Exit(2)
	}
	addr, err := net.ResolveUDPAddr("udp", *listen)
	if err != nil {
		fmt.Fprintf(os.Stderr, "resolve -listen: %v\n", err)
		os.Exit(2)
	}
	cfg := server.Config{
		ListenAddr:   addr,
		Secret:       *secret,
		TURNRealm:    *turnRealm,
		TURNUsername: *turnUser,
		TURNPassword: *turnPass,
		Logger:       log.New(os.Stderr, "turnvk-server ", log.LstdFlags|log.Lmicroseconds),
	}
	if *forward != "" {
		forwardAddr, err := net.ResolveUDPAddr("udp", *forward)
		if err != nil {
			fmt.Fprintf(os.Stderr, "resolve -forward: %v\n", err)
			os.Exit(2)
		}
		cfg.ForwardAddr = forwardAddr
	}
	if *embeddedTURN != "" {
		turnAddr, err := net.ResolveUDPAddr("udp", *embeddedTURN)
		if err != nil {
			fmt.Fprintf(os.Stderr, "resolve -embedded-turn: %v\n", err)
			os.Exit(2)
		}
		cfg.TURNListenAddr = turnAddr
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := server.Run(ctx, cfg); err != nil {
		cfg.Logger.Printf("fatal: %v", err)
		os.Exit(1)
	}
}
