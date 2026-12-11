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
		turnServer = flag.String("turn", "", "TURN server host:port")
		turnTLS    = flag.Bool("turn-tls", false, "use TCP/TLS for the TURN control connection")
		turnTCP    = flag.Bool("turn-tcp", false, "use plain TCP for the TURN control connection")
		turnSNI    = flag.String("turn-sni", "", "TLS server name override for the TURN control connection")
		username   = flag.String("user", "", "TURN username")
		password   = flag.String("pass", "", "TURN password")
		secret     = flag.String("secret", "", "terminator shared secret")
		secretFile = flag.String("secret-file", "", "path to file with the terminator shared secret")
		credFile   = flag.String("cred", "", "harvested credential JSON file (supplies -turn/-user/-pass)")
		realm      = flag.String("realm", "", "optional TURN realm override")
		peer       = flag.String("peer", "", "terminator UDP ip:port")
		count      = flag.Int("count", client.DefaultDownstreamCount, "downstream payload count")
		size       = flag.Int("size", client.DefaultDownstreamSize, "downstream payload size in bytes")
		interval   = flag.Duration("interval", client.DefaultDownstreamInterval, "interval between downstream payloads")
		timeout    = flag.Duration("timeout", client.DefaultDownstreamTimeout, "no-progress timeout")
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
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	logger := log.New(os.Stderr, "turnvk-downprobe ", log.LstdFlags|log.Lmicroseconds)
	summary, err := client.RunDownstreamProbe(ctx, client.Config{
		TURNServer:         *turnServer,
		Username:           *username,
		Password:           *password,
		Secret:             *secret,
		Realm:              *realm,
		ServerAddr:         serverAddr,
		StreamCount:        1,
		UseTLS:             *turnTLS,
		UseTCP:             *turnTCP,
		TURNServerName:     *turnSNI,
		CredentialProvider: credentialProvider,
		TURNTimeout:        15 * time.Second,
		Logger:             logger,
	}, client.DownstreamSettings{
		Count:    *count,
		Size:     *size,
		Interval: *interval,
		Timeout:  *timeout,
	})
	if err != nil {
		logger.Printf("fatal: %v", err)
		os.Exit(1)
	}
	fmt.Printf(
		"requested=%d received=%d lost=%d loss=%.1f%% downstream_mbps=%.2f duration_ms=%.0f timed_out=%v\n",
		summary.Requested,
		summary.Received,
		summary.Lost,
		100*float64(summary.Lost)/float64(max(summary.Requested, 1)),
		summary.BitRate/1_000_000,
		float64(summary.Duration)/float64(time.Millisecond),
		summary.TimedOut,
	)
}
