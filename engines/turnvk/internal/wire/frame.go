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
	FrameHello             byte = 0x01
	FrameData              byte = 0x02
	FrameProbe             byte = 0x03
	FrameKeepalive         byte = 0x04
	FrameHelloAck          byte = 0x05
	FrameFragment          byte = 0x06
	FrameDownstreamRequest byte = 0x07
	FrameDownstreamData    byte = 0x08
)

const (
	helloMagic                = "TVK1"
	helloMagicV2              = "TVK2"
	// KidSize is the byte length of the per-user key locator a v2 hello
	// carries so the terminator can derive the matching user secret.
	KidSize                   = 8
	helloPayloadSize          = len(helloMagic) + 16 + sha256.Size
	helloV2PayloadSize        = len(helloMagicV2) + KidSize + 16 + sha256.Size
	probeMagic                = "PV"
	heartbeatMagic            = "HB"
	downstreamRequestMagic    = "DR"
	downstreamRequestWireSize = 2 + 8 + 4 + 4 + 8
	downstreamDataMagic       = "DD"
	downstreamDataWireMinSize = 2 + 8 + 8
	MaxDownstreamTestCount    = 20000
	MaxDownstreamTestInterval = 100 * time.Millisecond
	MaxDownstreamTestDuration = 2 * time.Minute

	// HelloExportLabel is the RFC 5705 label binding the application-level
	// shared-secret proof to this exact DTLS association.
	HelloExportLabel = "EXPORTER-turnvk-hello-v1"
)

var (
	ErrEmptyFrame               = errors.New("empty wire frame")
	ErrShortHello               = errors.New("short hello payload")
	ErrBadHelloMagic            = errors.New("bad hello magic")
	ErrBadHelloProof            = errors.New("bad hello proof")
	ErrShortProbe               = errors.New("short probe payload")
	ErrInvalidProbeLen          = errors.New("invalid probe payload length")
	ErrInvalidDownstreamRequest = errors.New("invalid downstream request")
	ErrInvalidDownstreamLen     = errors.New("invalid downstream payload length")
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

// HelloPayloadV2 builds the v2 client hello: magic, key locator, session id
// and the proof. The proof binds the per-user secret to this exact DTLS
// association through the exporter input.
func HelloPayloadV2(kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) []byte {
	proof := helloProofV2(kid, sessionID, secret, authExport)
	out := make([]byte, 0, helloV2PayloadSize)
	out = append(out, helloMagicV2...)
	out = append(out, kid[:]...)
	out = append(out, sessionID[:]...)
	out = append(out, proof...)
	return out
}

// ParseHelloV2 structurally parses a v2 hello payload without verifying the
// proof. The terminator uses the key locator to derive the candidate secret
// and then calls VerifyHelloV2 with it.
func ParseHelloV2(payload []byte) (kid [KidSize]byte, sessionID [16]byte, ok bool) {
	if len(payload) != helloV2PayloadSize {
		return kid, sessionID, false
	}
	if string(payload[:len(helloMagicV2)]) != helloMagicV2 {
		return kid, sessionID, false
	}
	copy(kid[:], payload[len(helloMagicV2):len(helloMagicV2)+KidSize])
	copy(sessionID[:], payload[len(helloMagicV2)+KidSize:len(helloMagicV2)+KidSize+16])
	return kid, sessionID, true
}

// VerifyHelloV2 verifies the proof of a structurally valid v2 hello against
// the derived per-user secret in constant time.
func VerifyHelloV2(payload, secret, authExport []byte) bool {
	kid, sessionID, ok := ParseHelloV2(payload)
	if !ok {
		return false
	}
	expected := helloProofV2(kid, sessionID, secret, authExport)
	return hmac.Equal(expected, payload[len(helloMagicV2)+KidSize+16:])
}

// HelloAckPayloadV2 builds the v2 server acknowledgement, mirroring the
// client proof shape so both sides authenticate the session establishment.
func HelloAckPayloadV2(kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) []byte {
	proof := helloAckProofV2(kid, sessionID, secret, authExport)
	out := make([]byte, 0, helloV2PayloadSize)
	out = append(out, helloMagicV2...)
	out = append(out, kid[:]...)
	out = append(out, sessionID[:]...)
	out = append(out, proof...)
	return out
}

// VerifyHelloAckV2 verifies the v2 acknowledgement the client waits for.
func VerifyHelloAckV2(payload []byte, kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) bool {
	if len(payload) != helloV2PayloadSize || string(payload[:len(helloMagicV2)]) != helloMagicV2 {
		return false
	}
	if !hmac.Equal(payload[len(helloMagicV2):len(helloMagicV2)+KidSize], kid[:]) {
		return false
	}
	if !hmac.Equal(payload[len(helloMagicV2)+KidSize:len(helloMagicV2)+KidSize+16], sessionID[:]) {
		return false
	}
	expected := helloAckProofV2(kid, sessionID, secret, authExport)
	return hmac.Equal(expected, payload[len(helloMagicV2)+KidSize+16:])
}

func helloProofV2(kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) []byte {
	return keyedHelloProofV2("turnvk-hello-v2", kid, sessionID, secret, authExport)
}

func helloAckProofV2(kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) []byte {
	return keyedHelloProofV2("turnvk-hello-ack-v2", kid, sessionID, secret, authExport)
}

func keyedHelloProofV2(label string, kid [KidSize]byte, sessionID [16]byte, secret, authExport []byte) []byte {
	mac := hmac.New(sha256.New, secret)
	mac.Write([]byte(label))
	mac.Write(kid[:])
	mac.Write(sessionID[:])
	mac.Write(authExport)
	return mac.Sum(nil)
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

type DownstreamRequest struct {
	ID       uint64
	Count    uint32
	Size     uint32
	Interval time.Duration
}

func validDownstreamRequest(req DownstreamRequest) bool {
	return req.ID != 0 && req.Count > 0 && req.Count <= MaxDownstreamTestCount &&
		req.Size >= downstreamDataWireMinSize && req.Size <= MaxFragmentPayload &&
		req.Interval >= 0 && req.Interval <= MaxDownstreamTestInterval &&
		time.Duration(req.Count)*req.Interval <= MaxDownstreamTestDuration
}

func NewDownstreamRequestPayload(req DownstreamRequest) ([]byte, error) {
	if !validDownstreamRequest(req) {
		return nil, fmt.Errorf("%w: id=%d count=%d size=%d interval=%s", ErrInvalidDownstreamRequest, req.ID, req.Count, req.Size, req.Interval)
	}
	out := make([]byte, downstreamRequestWireSize)
	copy(out[0:2], downstreamRequestMagic)
	binary.BigEndian.PutUint64(out[2:10], req.ID)
	binary.BigEndian.PutUint32(out[10:14], req.Count)
	binary.BigEndian.PutUint32(out[14:18], req.Size)
	binary.BigEndian.PutUint64(out[18:26], uint64(req.Interval))
	return out, nil
}

func ParseDownstreamRequestPayload(payload []byte) (DownstreamRequest, bool) {
	var req DownstreamRequest
	if len(payload) != downstreamRequestWireSize || string(payload[:2]) != downstreamRequestMagic {
		return req, false
	}
	req.ID = binary.BigEndian.Uint64(payload[2:10])
	req.Count = binary.BigEndian.Uint32(payload[10:14])
	req.Size = binary.BigEndian.Uint32(payload[14:18])
	req.Interval = time.Duration(binary.BigEndian.Uint64(payload[18:26]))
	if !validDownstreamRequest(req) {
		return DownstreamRequest{}, false
	}
	return req, true
}

func NewDownstreamDataPayload(seq uint64, sentAt time.Time, size int) ([]byte, error) {
	if size < downstreamDataWireMinSize || size > MaxFragmentPayload {
		return nil, fmt.Errorf("%w: %d", ErrInvalidDownstreamLen, size)
	}
	out := make([]byte, size)
	copy(out[0:2], downstreamDataMagic)
	binary.BigEndian.PutUint64(out[2:10], seq)
	binary.BigEndian.PutUint64(out[10:18], uint64(sentAt.UnixNano()))
	return out, nil
}

func ParseDownstreamDataPayload(payload []byte) (seq uint64, sentAt time.Time, ok bool) {
	if len(payload) < downstreamDataWireMinSize || string(payload[:2]) != downstreamDataMagic {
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
