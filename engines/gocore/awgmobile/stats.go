package awgmobile

import (
	"encoding/json"
	"net"
	"strconv"
	"strings"
)

// parseStats extracts transfer counters and the latest handshake from a UAPI
// state dump. It deliberately allowlists keys so private keys never escape.
func parseStats(state string) string {
	var stats struct {
		RxBytes          int64 `json:"rx_bytes"`
		TxBytes          int64 `json:"tx_bytes"`
		LastHandshakeSec int64 `json:"last_handshake_sec"`
	}
	for _, line := range strings.Split(state, "\n") {
		key, value, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		n, err := strconv.ParseInt(value, 10, 64)
		if err != nil {
			continue
		}
		switch key {
		case "rx_bytes":
			stats.RxBytes += n
		case "tx_bytes":
			stats.TxBytes += n
		case "last_handshake_time_sec":
			if n > stats.LastHandshakeSec {
				stats.LastHandshakeSec = n
			}
		}
	}
	raw, _ := json.Marshal(stats)
	return string(raw)
}

func loopbackEndpoint(endpoint string) bool {
	host, _, err := net.SplitHostPort(endpoint)
	if err != nil {
		return false
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}
