package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/client"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/cmdutil"
)

func main() {
	var (
		turnServer  = flag.String("turn", "", "TURN server host:port")
		turnTLS     = flag.Bool("turn-tls", false, "use TCP/TLS for the TURN control connection")
		turnTCP     = flag.Bool("turn-tcp", false, "use plain TCP for the TURN control connection")
		turnSNI     = flag.String("turn-sni", "", "TLS server name override for the TURN control connection")
		username    = flag.String("user", "", "TURN username")
		password    = flag.String("pass", "", "TURN password")
		secret      = flag.String("secret", "", "terminator shared secret")
		secretFile  = flag.String("secret-file", "", "path to file with the terminator shared secret")
		credFile    = flag.String("cred", "", "harvested credential JSON file (supplies -turn/-user/-pass)")
		realm       = flag.String("realm", "", "optional TURN realm override")
		peer        = flag.String("peer", "", "terminator UDP ip:port")
		listen      = flag.String("listen", "127.0.0.1:0", "local UDP listen address")
		streams     = flag.Int("streams", 2, "number of parallel TURN allocation streams")
		rotateMin   = flag.Duration("rotate-min", client.DefaultRotationMin, "minimum randomized stream rotation age")
		rotateMax   = flag.Duration("rotate-max", client.DefaultRotationMax, "maximum randomized stream rotation age")
		rotateDrain = flag.Duration("rotate-drain", client.DefaultRotationDrain, "overlap drain interval for replaced streams")
	)
	flag.Parse()
	var credentialProvider client.CredentialProvider
	if *credFile != "" {
		credentialProvider = cmdutil.FileCredentialProvider{Path: *credFile}
		c, err := cmdutil.LoadCredential(*credFile)
		if err != nil {
			fmt.Fprintf(os.Stderr, "load -cred: %v\n", err)
			os.Exit(2)
		}
		if *turnServer == "" {
			*turnServer = strings.TrimPrefix(c.URLs[0], "turn:")
		}
		if *username == "" {
			*username = c.Username
		}
		if *password == "" {
			*password = c.Credential
		}
	}
	if resolved, err := cmdutil.ResolveSecret(*secret, *secretFile); err != nil {
		fmt.Fprintf(os.Stderr, "resolve -secret-file: %v\n", err)
		os.Exit(2)
	} else {
		*secret = resolved
	}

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
		TURNServer:         *turnServer,
		Username:           *username,
		Password:           *password,
		Secret:             *secret,
		Realm:              *realm,
		ServerAddr:         serverAddr,
		ListenAddr:         listenAddr,
		StreamCount:        *streams,
		UseTLS:             *turnTLS,
		UseTCP:             *turnTCP,
		TURNServerName:     *turnSNI,
		TURNTimeout:        15 * time.Second,
		CredentialProvider: credentialProvider,
		RotationMin:        *rotateMin,
		RotationMax:        *rotateMax,
		RotationDrain:      *rotateDrain,
		Logger:             logger,
	})
	if err != nil {
		logger.Printf("fatal: %v", err)
		os.Exit(1)
	}
}
