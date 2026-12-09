package client

import (
	"context"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"fmt"
	"log"
	"time"

	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/media"
	"github.com/leonid-v-dubov/plexus-vpn-client/engines/turnvk/internal/wire"
)

const (
	DefaultDownstreamCount    = 3000
	DefaultDownstreamSize     = 1000
	DefaultDownstreamInterval = time.Millisecond
	DefaultDownstreamTimeout  = 3 * time.Second
)

type DownstreamSettings struct {
	Count    int
	Size     int
	Interval time.Duration
	Timeout  time.Duration
}

type DownstreamSummary struct {
	Requested    int
	Received     int
	Lost         int
	PayloadBytes int64
	Duration     time.Duration
	BitRate      float64
	TimedOut     bool
}

func RunDownstreamProbe(ctx context.Context, cfg Config, settings DownstreamSettings) (DownstreamSummary, error) {
	var summary DownstreamSummary
	if cfg.ServerAddr == nil {
		return summary, errors.New("server address is required")
	}
	if cfg.ServerAddr.IP != nil && cfg.ServerAddr.IP.To4() == nil {
		return summary, errors.New("server address must be IPv4 in the phase 1 prototype")
	}
	if settings.Count == 0 {
		settings.Count = DefaultDownstreamCount
	}
	if settings.Size == 0 {
		settings.Size = DefaultDownstreamSize
	}
	if settings.Interval == 0 {
		settings.Interval = DefaultDownstreamInterval
	}
	if settings.Timeout == 0 {
		settings.Timeout = DefaultDownstreamTimeout
	}
	if settings.Count < 0 || settings.Count > wire.MaxDownstreamTestCount ||
		settings.Size < 18 || settings.Size > wire.MaxFragmentPayload ||
		settings.Interval < 0 || settings.Interval > wire.MaxDownstreamTestInterval ||
		time.Duration(settings.Count)*settings.Interval > wire.MaxDownstreamTestDuration {
		return summary, fmt.Errorf("invalid downstream settings: count=%d size=%d interval=%s", settings.Count, settings.Size, settings.Interval)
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

	var idRaw [8]byte
	if _, err := rand.Read(idRaw[:]); err != nil {
		return summary, err
	}
	requestID := binary.BigEndian.Uint64(idRaw[:])
	if requestID == 0 {
		requestID = 1
	}
	request := wire.DownstreamRequest{
		ID:       requestID,
		Count:    uint32(settings.Count),
		Size:     uint32(settings.Size),
		Interval: settings.Interval,
	}
	requestPayload, err := wire.NewDownstreamRequestPayload(request)
	if err != nil {
		return summary, err
	}

	summary.Requested = settings.Count
	seen := make(map[uint64]struct{}, settings.Count)
	var firstReceive time.Time
	var lastReceive time.Time
	lastProgress := time.Now()
	nextControl := time.Time{}
	controlResend := 400 * time.Millisecond

	expected := time.Duration(settings.Count) * settings.Interval
	overallLimit := expected + 4*settings.Timeout + 5*time.Second
	if overallLimit < 10*time.Second {
		overallLimit = 10 * time.Second
	}
	overall := time.NewTimer(overallLimit)
	defer overall.Stop()
	ticker := time.NewTicker(25 * time.Millisecond)
	defer ticker.Stop()

measurement:
	for summary.Received < summary.Requested {
		if firstReceive.IsZero() && time.Now().After(nextControl) {
			if err := stream.sendFrame(wire.FrameDownstreamRequest, requestPayload); err != nil {
				return summary, fmt.Errorf("send downstream request: %w", err)
			}
			nextControl = time.Now().Add(controlResend)
		}
		select {
		case event := <-stream.downstreamEvents:
			if event.seq == 0 || event.seq > uint64(settings.Count) {
				continue
			}
			if _, duplicate := seen[event.seq]; duplicate {
				continue
			}
			seen[event.seq] = struct{}{}
			summary.Received++
			summary.PayloadBytes += int64(event.size)
			if firstReceive.IsZero() {
				firstReceive = event.receivedAt
			}
			lastReceive = event.receivedAt
			lastProgress = time.Now()
		case <-ticker.C:
			if time.Since(lastProgress) > settings.Timeout {
				break measurement
			}
		case <-overall.C:
			summary.TimedOut = true
			break measurement
		case <-ctx.Done():
			return summary, ctx.Err()
		}
	}

	summary.Lost = summary.Requested - summary.Received
	if summary.Received > 1 && lastReceive.After(firstReceive) {
		summary.Duration = lastReceive.Sub(firstReceive)
		summary.BitRate = float64(summary.PayloadBytes*8) / summary.Duration.Seconds()
	}
	return summary, nil
}
