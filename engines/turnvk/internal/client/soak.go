package client

import (
	"context"
	"errors"
	"fmt"
	"log"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

const (
	DefaultSoakDuration     = 30 * time.Minute
	DefaultSoakInterval     = 10 * time.Second
	DefaultSoakProbeTimeout = 3 * time.Second
	DefaultSoakSize         = 64
)

type SoakSettings struct {
	Duration     time.Duration
	Interval     time.Duration
	ProbeTimeout time.Duration
	Size         int
}

type SoakSummary struct {
	Sent        int
	Received    int
	Lost        int
	Outstanding int
	MinRTT      time.Duration
	AvgRTT      time.Duration
	MaxRTT      time.Duration
	Duration    time.Duration
	StreamDied  bool
}

func RunAllocationSoak(ctx context.Context, cfg Config, settings SoakSettings) (SoakSummary, error) {
	var summary SoakSummary
	if cfg.ServerAddr == nil {
		return summary, errors.New("server address is required")
	}
	if cfg.ServerAddr.IP != nil && cfg.ServerAddr.IP.To4() == nil {
		return summary, errors.New("server address must be IPv4 in the phase 1 prototype")
	}
	if settings.Duration == 0 {
		settings.Duration = DefaultSoakDuration
	}
	if settings.Interval == 0 {
		settings.Interval = DefaultSoakInterval
	}
	if settings.ProbeTimeout == 0 {
		settings.ProbeTimeout = DefaultSoakProbeTimeout
	}
	if settings.Size == 0 {
		settings.Size = DefaultSoakSize
	}
	if settings.Duration < time.Second || settings.Interval < 10*time.Millisecond ||
		settings.ProbeTimeout < 100*time.Millisecond || settings.Size < 18 || settings.Size > wire.MaxFragmentPayload {
		return summary, fmt.Errorf("invalid soak settings: duration=%s interval=%s timeout=%s size=%d", settings.Duration, settings.Interval, settings.ProbeTimeout, settings.Size)
	}
	if cfg.RebindInterval == 0 {
		cfg.RebindInterval = DefaultRebindInterval
	}
	if cfg.HeartbeatInterval == 0 {
		cfg.HeartbeatInterval = DefaultHeartbeatInterval
	}
	if cfg.HeartbeatTimeout == 0 {
		cfg.HeartbeatTimeout = DefaultHeartbeatTimeout
	}
	if cfg.TURNTimeout == 0 {
		cfg.TURNTimeout = DefaultTURNTimeout
	}
	if cfg.Logger == nil {
		cfg.Logger = log.Default()
	}
	if cfg.Certificate.Certificate == nil {
		cert, err := media.GenerateSelfSignedCertificate()
		if err != nil {
			return summary, fmt.Errorf("generate media certificate: %w", err)
		}
		cfg.Certificate = cert
	}

	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	shim := &Shim{cfg: cfg, ctx: runCtx, cancel: cancel, done: make(chan struct{})}
	stream, err := shim.connectStream(0, 1)
	if err != nil {
		return summary, err
	}
	defer stream.Close()

	started := time.Now()
	outstanding := make(map[uint64]time.Time)
	var nextSeq uint64
	var rttTotal time.Duration

	sendProbe := func() error {
		nextSeq++
		payload, err := wire.NewProbePayload(nextSeq, time.Now(), settings.Size)
		if err != nil {
			return err
		}
		if err := stream.sendFrame(wire.FrameProbe, payload); err != nil {
			return err
		}
		outstanding[nextSeq] = time.Now()
		summary.Sent++
		return nil
	}
	if err := sendProbe(); err != nil {
		return summary, fmt.Errorf("send initial soak probe: %w", err)
	}

	pacing := time.NewTicker(settings.Interval)
	defer pacing.Stop()
	expiry := time.NewTicker(100 * time.Millisecond)
	defer expiry.Stop()
	deadline := time.NewTimer(settings.Duration)
	defer deadline.Stop()

	finish := func(streamDied bool) SoakSummary {
		summary.StreamDied = streamDied
		summary.Outstanding = len(outstanding)
		summary.Duration = time.Since(started)
		if summary.Received > 0 {
			summary.AvgRTT = rttTotal / time.Duration(summary.Received)
		}
		return summary
	}

	for {
		select {
		case echo := <-stream.probeEchoes:
			sentAt, ok := outstanding[echo.seq]
			if !ok {
				continue
			}
			delete(outstanding, echo.seq)
			rtt := time.Since(sentAt)
			if echo.sentAt.After(started) {
				rtt = time.Since(echo.sentAt)
			}
			if summary.Received == 0 || rtt < summary.MinRTT {
				summary.MinRTT = rtt
			}
			if rtt > summary.MaxRTT {
				summary.MaxRTT = rtt
			}
			rttTotal += rtt
			summary.Received++
		case <-pacing.C:
			if err := sendProbe(); err != nil {
				cfg.Logger.Printf("soak probe send failed: %v", err)
				return finish(true), nil
			}
		case <-expiry.C:
			now := time.Now()
			for seq, sentAt := range outstanding {
				if now.Sub(sentAt) > settings.ProbeTimeout {
					delete(outstanding, seq)
					summary.Lost++
					cfg.Logger.Printf("soak probe %d lost after %s", seq, settings.ProbeTimeout)
				}
			}
		case <-deadline.C:
			return finish(false), nil
		case <-stream.Done():
			return finish(true), nil
		case <-ctx.Done():
			return summary, ctx.Err()
		}
	}
}
