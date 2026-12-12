package main

import (
	"context"
	"encoding/base64"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"strings"
	"syscall"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/cmdutil"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/server"
)

func main() {
	var (
		listen        = flag.String("listen", ":46000", "terminator UDP listen address")
		secret        = flag.String("secret", "", "legacy v1 shared hello/terminator secret (transition/measurement only)")
		secretFile    = flag.String("secret-file", "", "path to file with the legacy v1 terminator shared secret")
		masterKeyFile = flag.String("master-key-file", "", "path to the fleet master key file enabling protocol v2 (base64 or raw, trimmed)")
		certFile      = flag.String("cert-file", "", "provisioned terminator certificate PEM (required in master-key mode)")
		keyFile       = flag.String("key-file", "", "provisioned terminator private key PEM (required in master-key mode)")
		forward       = flag.String("forward", "", "optional upstream UDP ip:port (for example an AWG endpoint); empty echoes data")
		embeddedTURN  = flag.String("embedded-turn", "", "optional loopback TURN listen address for the local harness")
		turnRealm     = flag.String("turn-realm", "turnvk.test", "embedded TURN realm")
		turnUser      = flag.String("turn-user", "turnvk", "embedded TURN username")
		turnPass      = flag.String("turn-pass", "turnvk", "embedded TURN password")
	)
	flag.Parse()
	if resolved, err := cmdutil.ResolveSecret(*secret, *secretFile); err != nil {
		fmt.Fprintf(os.Stderr, "resolve -secret-file: %v\n", err)
		os.Exit(2)
	} else {
		*secret = resolved
	}
	if *secret == "" && *masterKeyFile == "" {
		fmt.Fprintf(os.Stderr, "required flag: -secret or -master-key-file\n")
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
	if *masterKeyFile != "" {
		raw, err := os.ReadFile(*masterKeyFile)
		if err != nil {
			fmt.Fprintf(os.Stderr, "read -master-key-file: %v\n", err)
			os.Exit(2)
		}
		master := []byte(strings.TrimSpace(string(raw)))
		if decoded, err := base64.StdEncoding.DecodeString(string(master)); err == nil && len(decoded) >= 16 {
			master = decoded
		}
		cfg.MasterKey = master
		if *certFile == "" || *keyFile == "" {
			fmt.Fprintf(os.Stderr, "master-key mode requires -cert-file and -key-file: v2 clients pin the terminator certificate fingerprint\n")
			os.Exit(2)
		}
		cert, err := media.LoadCertificatePEM(*certFile, *keyFile)
		if err != nil {
			fmt.Fprintf(os.Stderr, "load certificate: %v\n", err)
			os.Exit(2)
		}
		cfg.Certificate = cert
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
