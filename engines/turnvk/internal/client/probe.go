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
	DefaultProbeCount    = 32
	DefaultProbeSize     = 256
	DefaultProbeInterval = 20 * time.Millisecond
	DefaultProbeTimeout  = 2 * time.Second
	DefaultProbeWindow   = 16
)

type ProbeSettings struct {
	Count    int
	Size     int
	Interval time.Duration
	Timeout  time.Duration
	Window   int
}

type ProbeSummary struct {
	Sent          int
	Received      int
	Lost          int
	MinRTT        time.Duration
	AvgRTT        time.Duration
	MaxRTT        time.Duration
	EchoBitRate   float64
	TotalDuration time.Duration
}

func RunProbe(ctx context.Context, cfg Config, settings ProbeSettings) (ProbeSummary, error) {
	if cfg.ServerAddr == nil {
		return ProbeSummary{}, errors.New("server address is required")
	}
	if cfg.ServerAddr.IP != nil && cfg.ServerAddr.IP.To4() == nil {
		return ProbeSummary{}, errors.New("server address must be IPv4 in the phase 1 prototype")
	}
	if settings.Count == 0 {
		settings.Count = DefaultProbeCount
	}
	if settings.Size == 0 {
		settings.Size = DefaultProbeSize
	}
	if settings.Interval == 0 {
		settings.Interval = DefaultProbeInterval
	}
	if settings.Timeout == 0 {
		settings.Timeout = DefaultProbeTimeout
	}
	if settings.Window == 0 {
		settings.Window = DefaultProbeWindow
	}
	if settings.Count < 0 || settings.Size < 18 || settings.Size > wire.MaxFragmentPayload || settings.Window < 0 {
		return ProbeSummary{}, fmt.Errorf("invalid probe settings: count=%d size=%d window=%d", settings.Count, settings.Size, settings.Window)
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
			return ProbeSummary{}, fmt.Errorf("generate media certificate: %w", err)
		}
		cfg.Certificate = cert
	}

	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	shim := &Shim{cfg: cfg, ctx: runCtx, cancel: cancel, done: make(chan struct{})}
	stream, err := shim.connectStream(0, 1)
	if err != nil {
		return ProbeSummary{}, err
	}
	defer stream.Close()

	summary, err := runProbeWindow(runCtx, stream, settings)
	if err != nil {
		return summary, err
	}
	cfg.Logger.Printf(
		"probe complete sent=%d received=%d lost=%d rtt min/avg/max=%s/%s/%s echo-rate=%.2f mbit/s duration=%s",
		summary.Sent, summary.Received, summary.Lost,
		summary.MinRTT, summary.AvgRTT, summary.MaxRTT,
		summary.EchoBitRate/1_000_000, summary.TotalDuration,
	)
	return summary, nil
}

func runProbeWindow(ctx context.Context, stream *stream, settings ProbeSettings) (ProbeSummary, error) {
	var summary ProbeSummary
	sendTimes := make(map[uint64]time.Time)
	nextSeq := uint64(1)
	inflight := 0
	var firstSend time.Time
	var lastReceive time.Time
	var rttTotal time.Duration

	expireTicker := time.NewTicker(50 * time.Millisecond)
	defer expireTicker.Stop()
	for summary.Received+summary.Lost < settings.Count {
		for inflight < settings.Window && nextSeq <= uint64(settings.Count) {
			payload, err := wire.NewProbePayload(nextSeq, time.Now(), settings.Size)
			if err != nil {
				return summary, err
			}
			if err := stream.sendFrame(wire.FrameProbe, payload); err != nil {
				return summary, fmt.Errorf("send probe %d: %w", nextSeq, err)
			}
			now := time.Now()
			if firstSend.IsZero() {
				firstSend = now
			}
			sendTimes[nextSeq] = now
			nextSeq++
			inflight++
			summary.Sent++
			if settings.Interval > 0 {
				timer := time.NewTimer(settings.Interval)
				select {
				case <-timer.C:
				case <-ctx.Done():
					timer.Stop()
					return summary, ctx.Err()
				}
			}
		}

		if inflight == 0 {
			break
		}
		select {
		case echo := <-stream.probeEchoes:
			sentAt, ok := sendTimes[echo.seq]
			if !ok {
				continue
			}
			delete(sendTimes, echo.seq)
			inflight--
			now := time.Now()
			lastReceive = now
			rtt := now.Sub(sentAt)
			if summary.Received == 0 || rtt < summary.MinRTT {
				summary.MinRTT = rtt
			}
			if rtt > summary.MaxRTT {
				summary.MaxRTT = rtt
			}
			rttTotal += rtt
			summary.Received++
		case <-expireTicker.C:
			now := time.Now()
			for seq, sentAt := range sendTimes {
				if now.Sub(sentAt) > settings.Timeout {
					delete(sendTimes, seq)
					inflight--
					summary.Lost++
				}
			}
			if inflight == 0 && nextSeq > uint64(settings.Count) {
				continue
			}
		case <-ctx.Done():
			return summary, ctx.Err()
		}
	}

	if summary.Received > 0 {
		summary.AvgRTT = rttTotal / time.Duration(summary.Received)
		if !firstSend.IsZero() && !lastReceive.IsZero() && lastReceive.After(firstSend) {
			duration := lastReceive.Sub(firstSend)
			summary.TotalDuration = duration
			// Count both directions because this is a terminator echo measurement;
			// it is a comparable media-path lower bound, not a clean one-way
			// capacity estimate.
			summary.EchoBitRate = float64(summary.Received*settings.Size*2*8) / duration.Seconds()
		}
	}
	return summary, nil
}
