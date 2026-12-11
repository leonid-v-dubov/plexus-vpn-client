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
		duration    = flag.Duration("duration", client.DefaultSoakDuration, "allocation soak duration")
		interval    = flag.Duration("interval", client.DefaultSoakInterval, "interval between allocation probes")
		timeout     = flag.Duration("timeout", client.DefaultSoakProbeTimeout, "per-probe loss timeout")
		size        = flag.Int("size", client.DefaultSoakSize, "probe payload size in bytes")
		streams     = flag.Int("streams", 1, "number of parallel TURN allocation streams")
		rotateMin   = flag.Duration("rotate-min", client.DefaultRotationMin, "minimum randomized stream rotation age")
		rotateMax   = flag.Duration("rotate-max", client.DefaultRotationMax, "maximum randomized stream rotation age")
		rotateDrain = flag.Duration("rotate-drain", client.DefaultRotationDrain, "overlap drain interval for replaced streams")
		rebind      = flag.Duration("rebind", 0, "legacy fixed rotation age override; set long for allocation survival measurements")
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
	logger := log.New(os.Stderr, "turnvk-soak ", log.LstdFlags|log.Lmicroseconds)
	summary, err := client.RunAllocationSoak(ctx, client.Config{
		TURNServer:         *turnServer,
		Username:           *username,
		Password:           *password,
		Secret:             *secret,
		Realm:              *realm,
		ServerAddr:         serverAddr,
		StreamCount:        *streams,
		UseTLS:             *turnTLS,
		UseTCP:             *turnTCP,
		TURNServerName:     *turnSNI,
		CredentialProvider: credentialProvider,
		RotationMin:        *rotateMin,
		RotationMax:        *rotateMax,
		RotationDrain:      *rotateDrain,
		RebindInterval:     *rebind,
		TURNTimeout:        15 * time.Second,
		Logger:             logger,
	}, client.SoakSettings{
		Duration:     *duration,
		Interval:     *interval,
		ProbeTimeout: *timeout,
		Size:         *size,
	})
	if err != nil {
		logger.Printf("fatal: %v", err)
		os.Exit(1)
	}
	fmt.Printf(
		"sent=%d received=%d lost=%d network_lost=%d cutover_lost=%d send_failures=%d outstanding=%d loss=%.1f%% rtt_min_ms=%.2f rtt_avg_ms=%.2f rtt_max_ms=%.2f duration_s=%.0f rotations=%d rotation_failures=%d stream_deaths=%d min_pool=%d final_pool=%d total_pool=%d pool_empty_ms=%.0f\n",
		summary.Sent,
		summary.Received,
		summary.Lost,
		summary.NetworkLost,
		summary.CutoverLost,
		summary.SendFailure,
		summary.Outstanding,
		100*float64(summary.Lost)/float64(max(summary.Sent, 1)),
		float64(summary.MinRTT)/float64(time.Millisecond),
		float64(summary.AvgRTT)/float64(time.Millisecond),
		float64(summary.MaxRTT)/float64(time.Millisecond),
		summary.Duration.Seconds(),
		summary.RotationCutovers,
		summary.RotationFailures,
		summary.StreamDeaths,
		summary.MinEstablished,
		summary.FinalEstablished,
		summary.TotalStreams,
		float64(summary.PoolEmpty)/float64(time.Millisecond),
	)
}
