package client

import (
	"context"
	"errors"
	"fmt"
	"net"
	"sync"
	"time"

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
	NetworkLost int
	CutoverLost int
	SendFailure int
	Outstanding int

	MinRTT   time.Duration
	AvgRTT   time.Duration
	MaxRTT   time.Duration
	Duration time.Duration

	RotationCutovers int
	RotationFailures int
	StreamDeaths     int

	MinEstablished   int
	FinalEstablished int
	TotalStreams     int
	PoolEmpty        time.Duration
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
	cfg, err := normalizeConfig(cfg)
	if err != nil {
		return summary, err
	}

	events := make(chan ShimEvent, 1024)
	cfg.Events = events
	shim, err := StartShim(ctx, cfg)
	if err != nil {
		return summary, err
	}
	defer func() {
		shim.Close()
		shim.Wait()
	}()

	if err := waitForPool(ctx, shim, cfg.StreamCount, cfg.TURNTimeout+defaultHandshakeTimeout+defaultHelloTimeout+5*time.Second); err != nil {
		return summary, err
	}

	shimAddr, ok := shim.LocalAddr().(*net.UDPAddr)
	if !ok {
		return summary, fmt.Errorf("shim listen address is %T, not UDP", shim.LocalAddr())
	}
	echoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		return summary, fmt.Errorf("listen soak udp echo socket: %w", err)
	}
	udpEchoes := make(chan probeEcho, 1024)
	udpReadErr := make(chan error, 1)
	var echoWG sync.WaitGroup
	echoWG.Add(1)
	go func() {
		defer echoWG.Done()
		buf := make([]byte, wire.MaxDatagramSize)
		for {
			n, _, err := echoConn.ReadFromUDP(buf)
			if err != nil {
				select {
				case udpReadErr <- err:
				default:
				}
				return
			}
			if seq, sentAt, ok := wire.ParseProbePayload(buf[:n]); ok {
				select {
				case udpEchoes <- probeEcho{seq: seq, sentAt: sentAt}:
				default:
				}
			}
		}
	}()
	defer func() {
		_ = echoConn.Close()
		echoWG.Wait()
	}()

	started := time.Now()
	outstanding := make(map[uint64]time.Time)
	cutovers := make([]time.Time, 0, 16)
	var nextSeq uint64
	var rttTotal time.Duration

	recordEvent := func(event ShimEvent) {
		switch event.Type {
		case ShimEventRotationCutover:
			cutovers = append(cutovers, event.Time)
			summary.RotationCutovers++
		case ShimEventRotationFailed:
			summary.RotationFailures++
		case ShimEventStreamDied:
			summary.StreamDeaths++
		}
	}
	drainEvents := func() {
		for {
			select {
			case event := <-events:
				recordEvent(event)
			default:
				return
			}
		}
	}

	summary.MinEstablished = -1
	lastHealthSample := time.Now()
	sampleHealth := func(now time.Time) {
		health := shim.PoolHealth()
		if health.Established == 0 {
			summary.PoolEmpty += now.Sub(lastHealthSample)
		}
		lastHealthSample = now
		if summary.MinEstablished < 0 || health.Established < summary.MinEstablished {
			summary.MinEstablished = health.Established
		}
		summary.FinalEstablished = health.Established
		summary.TotalStreams = health.Total
	}
	sampleHealth(started)

	sendProbe := func() error {
		seq := nextSeq + 1
		payload, err := wire.NewProbePayload(seq, time.Now(), settings.Size)
		if err != nil {
			return err
		}
		if _, err := echoConn.WriteToUDP(payload, shimAddr); err != nil {
			return err
		}
		nextSeq = seq
		outstanding[seq] = time.Now()
		summary.Sent++
		return nil
	}
	trySendProbe := func() {
		if err := sendProbe(); err != nil {
			summary.SendFailure++
			cfg.Logger.Printf("soak probe send failed: %v", err)
		}
	}
	trySendProbe()

	pacing := time.NewTicker(settings.Interval)
	defer pacing.Stop()
	expiry := time.NewTicker(100 * time.Millisecond)
	defer expiry.Stop()
	deadline := time.NewTimer(settings.Duration)
	defer deadline.Stop()

	finish := func() SoakSummary {
		drainEvents()
		sampleHealth(time.Now())
		summary.Outstanding = len(outstanding)
		summary.Duration = time.Since(started)
		if summary.Received > 0 {
			summary.AvgRTT = rttTotal / time.Duration(summary.Received)
		}
		return summary
	}

	for {
		select {
		case event := <-events:
			recordEvent(event)
		case echo := <-udpEchoes:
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
			trySendProbe()
		case <-expiry.C:
			drainEvents()
			now := time.Now()
			sampleHealth(now)
			for seq, sentAt := range outstanding {
				if now.Sub(sentAt) > settings.ProbeTimeout {
					delete(outstanding, seq)
					summary.Lost++
					if cutoverBetween(cutovers, sentAt, now) {
						summary.CutoverLost++
						cfg.Logger.Printf("soak probe %d lost across a cutover after %s", seq, settings.ProbeTimeout)
					} else {
						summary.NetworkLost++
						cfg.Logger.Printf("soak probe %d lost after %s", seq, settings.ProbeTimeout)
					}
				}
			}
		case err := <-udpReadErr:
			return finish(), fmt.Errorf("soak udp echo reader stopped: %w", err)
		case <-deadline.C:
			return finish(), nil
		case <-ctx.Done():
			return finish(), ctx.Err()
		}
	}
}

func waitForPool(ctx context.Context, shim *Shim, target int, timeout time.Duration) error {
	if timeout <= 0 {
		timeout = 30 * time.Second
	}
	ticker := time.NewTicker(20 * time.Millisecond)
	defer ticker.Stop()
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	for {
		if shim.PoolHealth().Established >= target {
			return nil
		}
		select {
		case <-ticker.C:
		case <-timer.C:
			health := shim.PoolHealth()
			return fmt.Errorf("pool did not reach %d/%d established streams within %s", health.Established, target, timeout)
		case <-ctx.Done():
			return ctx.Err()
		}
	}
}

func cutoverBetween(cutovers []time.Time, sentAt, expiredAt time.Time) bool {
	for _, cutover := range cutovers {
		if !cutover.Before(sentAt) && !cutover.After(expiredAt) {
			return true
		}
	}
	return false
}
