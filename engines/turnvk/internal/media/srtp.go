package media

import (
	"crypto/rand"
	"encoding/binary"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/pion/dtls/v3"
	"github.com/pion/rtp"
	"github.com/pion/srtp/v3"
)

const (
	payloadTypeAudio = 111
	payloadTypeVideo = 96
)

var ErrUnexpectedPayloadType = errors.New("unexpected RTP payload type")

type Endpoint struct {
	enc *srtp.Context
	dec *srtp.Context

	writeMu sync.Mutex
	readMu  sync.Mutex

	seq       uint16
	twccSeq   uint16
	ssrc      uint32
	baseAudio uint32
	baseVideo uint32
	started   time.Time
}

func SessionKeysFromDTLS(state *dtls.State, isClient bool) (srtp.SessionKeys, error) {
	cfg := &srtp.Config{Profile: srtp.ProtectionProfileAes128CmHmacSha1_80}
	if err := cfg.ExtractSessionKeysFromDTLS(state, isClient); err != nil {
		return srtp.SessionKeys{}, err
	}
	return cfg.Keys, nil
}

func NewEndpoint(keys srtp.SessionKeys) (*Endpoint, error) {
	profile := srtp.ProtectionProfileAes128CmHmacSha1_80
	enc, err := srtp.CreateContext(keys.LocalMasterKey, keys.LocalMasterSalt, profile)
	if err != nil {
		return nil, err
	}
	dec, err := srtp.CreateContext(keys.RemoteMasterKey, keys.RemoteMasterSalt, profile, srtp.SRTPReplayProtection(256))
	if err != nil {
		return nil, err
	}

	var random [16]byte
	if _, err := rand.Read(random[:]); err != nil {
		return nil, err
	}
	return &Endpoint{
		enc:       enc,
		dec:       dec,
		seq:       binary.BigEndian.Uint16(random[0:2]),
		twccSeq:   binary.BigEndian.Uint16(random[2:4]),
		ssrc:      binary.BigEndian.Uint32(random[4:8]),
		baseAudio: binary.BigEndian.Uint32(random[8:12]),
		baseVideo: binary.BigEndian.Uint32(random[12:16]),
		started:   time.Now(),
	}, nil
}

func (e *Endpoint) EncryptFrame(frame []byte) ([]byte, error) {
	e.writeMu.Lock()
	defer e.writeMu.Unlock()

	e.seq++
	e.twccSeq++
	payloadType, marker := e.shape(len(frame))
	padding := paddingFor(len(frame), e.seq)
	absSendTime, err := rtp.NewAbsSendTimeExtension(time.Now()).Marshal()
	if err != nil {
		return nil, err
	}
	transportCC, err := (&rtp.TransportCCExtension{TransportSequence: e.twccSeq}).Marshal()
	if err != nil {
		return nil, err
	}

	header := rtp.Header{
		Version:          2,
		Padding:          padding > 0,
		Extension:        true,
		Marker:           marker,
		PayloadType:      uint8(payloadType),
		SequenceNumber:   e.seq,
		Timestamp:        e.timestamp(payloadType),
		SSRC:             e.ssrc,
		ExtensionProfile: rtp.ExtensionProfileOneByte,
		PaddingSize:      byte(padding),
	}
	if err := header.SetExtension(3, absSendTime); err != nil {
		return nil, err
	}
	if err := header.SetExtension(5, transportCC); err != nil {
		return nil, err
	}
	pkt := &rtp.Packet{Header: header, Payload: frame}
	raw, err := pkt.Marshal()
	if err != nil {
		return nil, err
	}
	return e.enc.EncryptRTP(nil, raw, nil)
}

func (e *Endpoint) DecryptFrame(encrypted []byte) ([]byte, error) {
	e.readMu.Lock()
	defer e.readMu.Unlock()

	raw, err := e.dec.DecryptRTP(nil, encrypted, nil)
	if err != nil {
		return nil, err
	}
	pkt := &rtp.Packet{}
	if err := pkt.Unmarshal(raw); err != nil {
		return nil, err
	}
	if pkt.PayloadType != payloadTypeAudio && pkt.PayloadType != payloadTypeVideo {
		return nil, fmt.Errorf("%w: %d", ErrUnexpectedPayloadType, pkt.PayloadType)
	}
	return append([]byte(nil), pkt.Payload...), nil
}

func (e *Endpoint) shape(frameLen int) (int, bool) {
	if frameLen <= 350 {
		return payloadTypeAudio, false
	}
	return payloadTypeVideo, e.seq%5 == 0
}

func (e *Endpoint) timestamp(payloadType int) uint32 {
	elapsed := time.Since(e.started)
	if payloadType == payloadTypeAudio {
		frames := elapsed / (20 * time.Millisecond)
		return e.baseAudio + uint32(frames)*960
	}
	return e.baseVideo + uint32(elapsed.Milliseconds()*90)
}

func paddingFor(frameLen int, seq uint16) int {
	var padding int
	switch {
	case frameLen < 121:
		padding = 121 - frameLen
	case frameLen < 600:
		padding = 1 + int(seq%16)
	default:
		padding = 1 + int(seq%4)
	}
	if padding > 255 {
		return 255
	}
	return padding
}
