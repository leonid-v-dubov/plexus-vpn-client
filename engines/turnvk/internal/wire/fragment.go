package wire

import (
	"encoding/binary"
	"errors"
	"fmt"
	"sync"
	"time"
)

const (
	// MaxFragmentPayload is deliberately conservative. It leaves room for the
	// RTP header/extensions, SRTP authentication tag, UDP/IP headers and TURN
	// framing while staying below the small MTU we want on relay paths.
	MaxFragmentPayload = 1000
	MaxDatagramSize    = 8192

	fragmentHeaderLen = 8
	fragmentFlagLast  = 0x01
	maxAssemblies     = 16
	assemblyTTL       = 750 * time.Millisecond
)

var (
	ErrDatagramTooLarge = errors.New("datagram too large")
	ErrShortFragment    = errors.New("short fragment")
	ErrBadFragment      = errors.New("invalid fragment")
)

type fragmentHeader struct {
	id       uint16
	totalLen uint16
	offset   uint16
	last     bool
}

func FragmentDatagram(data []byte, datagramID uint16) ([][]byte, error) {
	if len(data) > MaxDatagramSize {
		return nil, fmt.Errorf("%w: %d", ErrDatagramTooLarge, len(data))
	}
	if len(data) <= MaxFragmentPayload {
		return nil, errors.New("datagram does not require fragmentation")
	}

	count := (len(data) + MaxFragmentPayload - 1) / MaxFragmentPayload
	out := make([][]byte, 0, count)
	for offset := 0; offset < len(data); offset += MaxFragmentPayload {
		end := offset + MaxFragmentPayload
		if end > len(data) {
			end = len(data)
		}
		h := fragmentHeader{
			id:       datagramID,
			totalLen: uint16(len(data)),
			offset:   uint16(offset),
			last:     end == len(data),
		}
		part := encodeFragment(h, data[offset:end])
		out = append(out, part)
	}
	return out, nil
}

func encodeFragment(h fragmentHeader, payload []byte) []byte {
	out := make([]byte, fragmentHeaderLen+len(payload))
	out[0] = 1
	binary.BigEndian.PutUint16(out[1:3], h.id)
	binary.BigEndian.PutUint16(out[3:5], h.totalLen)
	binary.BigEndian.PutUint16(out[5:7], h.offset)
	if h.last {
		out[7] = fragmentFlagLast
	}
	copy(out[fragmentHeaderLen:], payload)
	return out
}

func decodeFragment(raw []byte) (fragmentHeader, []byte, error) {
	var h fragmentHeader
	if len(raw) < fragmentHeaderLen+1 {
		return h, nil, ErrShortFragment
	}
	if raw[0] != 1 {
		return h, nil, ErrBadFragment
	}
	h.id = binary.BigEndian.Uint16(raw[1:3])
	h.totalLen = binary.BigEndian.Uint16(raw[3:5])
	h.offset = binary.BigEndian.Uint16(raw[5:7])
	h.last = raw[7]&fragmentFlagLast != 0
	payload := raw[fragmentHeaderLen:]
	if h.totalLen == 0 || h.totalLen > MaxDatagramSize || len(payload) > MaxFragmentPayload {
		return h, nil, ErrBadFragment
	}
	if int(h.offset)+len(payload) > int(h.totalLen) {
		return h, nil, ErrBadFragment
	}
	if h.last && int(h.offset)+len(payload) != int(h.totalLen) {
		return h, nil, ErrBadFragment
	}
	return h, payload, nil
}

type assembly struct {
	total    int
	data     []byte
	received []byte
	count    int
	updated  time.Time
}

type Reassembler struct {
	mu      sync.Mutex
	entries map[uint16]*assembly
}

func NewReassembler() *Reassembler {
	return &Reassembler{entries: make(map[uint16]*assembly)}
}

func (r *Reassembler) Push(raw []byte, now time.Time) ([]byte, bool, error) {
	h, payload, err := decodeFragment(raw)
	if err != nil {
		return nil, false, err
	}

	r.mu.Lock()
	defer r.mu.Unlock()
	r.expireLocked(now)

	entry, ok := r.entries[h.id]
	if !ok || entry.total != int(h.totalLen) {
		if len(r.entries) >= maxAssemblies {
			r.evictOldestLocked()
		}
		entry = &assembly{
			total:    int(h.totalLen),
			data:     make([]byte, int(h.totalLen)),
			received: make([]byte, int(h.totalLen)),
		}
		r.entries[h.id] = entry
	}

	start := int(h.offset)
	for i, b := range payload {
		pos := start + i
		if entry.received[pos] == 0 {
			entry.data[pos] = b
			entry.received[pos] = 1
			entry.count++
		}
	}
	entry.updated = now
	if entry.count != entry.total {
		return nil, false, nil
	}

	complete := append([]byte(nil), entry.data...)
	delete(r.entries, h.id)
	return complete, true, nil
}

func (r *Reassembler) expireLocked(now time.Time) {
	for id, entry := range r.entries {
		if now.Sub(entry.updated) > assemblyTTL {
			delete(r.entries, id)
		}
	}
}

func (r *Reassembler) evictOldestLocked() {
	var oldestID uint16
	var oldest time.Time
	first := true
	for id, entry := range r.entries {
		if first || entry.updated.Before(oldest) {
			first = false
			oldestID = id
			oldest = entry.updated
		}
	}
	if !first {
		delete(r.entries, oldestID)
	}
}
