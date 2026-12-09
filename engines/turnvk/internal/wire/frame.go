package wire

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"time"
)

const (
	FrameHello     byte = 0x01
	FrameData      byte = 0x02
	FrameProbe     byte = 0x03
	FrameKeepalive byte = 0x04
	FrameHelloAck  byte = 0x05
	FrameFragment  byte = 0x06
)

const (
	helloMagic       = "TVK1"
	helloPayloadSize = len(helloMagic) + 16 + sha256.Size
	probeMagic       = "PV"
	heartbeatMagic   = "HB"

	// HelloExportLabel is the RFC 5705 label binding the application-level
	// shared-secret proof to this exact DTLS association.
	HelloExportLabel = "EXPORTER-turnvk-hello-v1"
)

var (
	ErrEmptyFrame      = errors.New("empty wire frame")
	ErrShortHello      = errors.New("short hello payload")
	ErrBadHelloMagic   = errors.New("bad hello magic")
	ErrBadHelloProof   = errors.New("bad hello proof")
	ErrShortProbe      = errors.New("short probe payload")
	ErrInvalidProbeLen = errors.New("invalid probe payload length")
)

func EncodeFrame(kind byte, payload []byte) []byte {
	out := make([]byte, len(payload)+1)
	out[0] = kind
	copy(out[1:], payload)
	return out
}

func DecodeFrame(raw []byte) (byte, []byte, error) {
	if len(raw) == 0 {
		return 0, nil, ErrEmptyFrame
	}
	return raw[0], raw[1:], nil
}

func HelloPayload(sessionID [16]byte, secret, authExport []byte) []byte {
	proof := helloProof(sessionID, secret, authExport)
	out := make([]byte, 0, helloPayloadSize)
	out = append(out, helloMagic...)
	out = append(out, sessionID[:]...)
	out = append(out, proof...)
	return out
}

func VerifyHello(payload, secret, authExport []byte) ([16]byte, bool) {
	var sessionID [16]byte
	if len(payload) != helloPayloadSize {
		return sessionID, false
	}
	if string(payload[:len(helloMagic)]) != helloMagic {
		return sessionID, false
	}
	copy(sessionID[:], payload[len(helloMagic):len(helloMagic)+16])
	expected := helloProof(sessionID, secret, authExport)
	if !hmac.Equal(expected, payload[len(helloMagic)+16:]) {
		return sessionID, false
	}
	return sessionID, true
}

func HelloAckPayload(sessionID [16]byte, secret, authExport []byte) []byte {
	proof := helloAckProof(sessionID, secret, authExport)
	out := make([]byte, 0, len(helloMagic)+16+sha256.Size)
	out = append(out, helloMagic...)
	out = append(out, sessionID[:]...)
	out = append(out, proof...)
	return out
}

func VerifyHelloAck(payload []byte, sessionID [16]byte, secret, authExport []byte) bool {
	if len(payload) != len(helloMagic)+16+sha256.Size || string(payload[:len(helloMagic)]) != helloMagic {
		return false
	}
	if !hmac.Equal(payload[len(helloMagic):len(helloMagic)+16], sessionID[:]) {
		return false
	}
	expected := helloAckProof(sessionID, secret, authExport)
	return hmac.Equal(expected, payload[len(helloMagic)+16:])
}

func helloProof(sessionID [16]byte, secret, authExport []byte) []byte {
	return keyedHelloProof("turnvk-hello-v1", sessionID, secret, authExport)
}

func helloAckProof(sessionID [16]byte, secret, authExport []byte) []byte {
	return keyedHelloProof("turnvk-hello-ack-v1", sessionID, secret, authExport)
}

func keyedHelloProof(label string, sessionID [16]byte, secret, authExport []byte) []byte {
	mac := hmac.New(sha256.New, secret)
	mac.Write([]byte(label))
	mac.Write(sessionID[:])
	mac.Write(authExport)
	return mac.Sum(nil)
}

func NewProbePayload(seq uint64, sentAt time.Time, size int) ([]byte, error) {
	if size < 18 || size > MaxFragmentPayload {
		return nil, fmt.Errorf("%w: %d", ErrInvalidProbeLen, size)
	}
	out := make([]byte, size)
	copy(out[0:2], probeMagic)
	binary.BigEndian.PutUint64(out[2:10], seq)
	binary.BigEndian.PutUint64(out[10:18], uint64(sentAt.UnixNano()))
	return out, nil
}

func ParseProbePayload(payload []byte) (seq uint64, sentAt time.Time, ok bool) {
	if len(payload) < 18 || string(payload[:2]) != probeMagic {
		return 0, time.Time{}, false
	}
	seq = binary.BigEndian.Uint64(payload[2:10])
	nanos := int64(binary.BigEndian.Uint64(payload[10:18]))
	return seq, time.Unix(0, nanos), true
}

func NewHeartbeatPayload(seq uint64, now time.Time) []byte {
	out := make([]byte, 18)
	copy(out[0:2], heartbeatMagic)
	binary.BigEndian.PutUint64(out[2:10], seq)
	binary.BigEndian.PutUint64(out[10:18], uint64(now.UnixNano()))
	return out
}

func IsHeartbeatPayload(payload []byte) bool {
	return len(payload) >= 2 && string(payload[:2]) == heartbeatMagic
}
