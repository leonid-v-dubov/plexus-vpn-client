package media

import (
	"bytes"
	"testing"

	"github.com/pion/srtp/v3"
)

func TestEndpointRoundTripAndRTPShape(t *testing.T) {
	clientKeys := srtp.SessionKeys{
		LocalMasterKey:   bytes.Repeat([]byte{1}, 16),
		LocalMasterSalt:  bytes.Repeat([]byte{2}, 14),
		RemoteMasterKey:  bytes.Repeat([]byte{3}, 16),
		RemoteMasterSalt: bytes.Repeat([]byte{4}, 14),
	}
	serverKeys := srtp.SessionKeys{
		LocalMasterKey:   clientKeys.RemoteMasterKey,
		LocalMasterSalt:  clientKeys.RemoteMasterSalt,
		RemoteMasterKey:  clientKeys.LocalMasterKey,
		RemoteMasterSalt: clientKeys.LocalMasterSalt,
	}
	a, err := NewEndpoint(clientKeys)
	if err != nil {
		t.Fatal(err)
	}
	b, err := NewEndpoint(serverKeys)
	if err != nil {
		t.Fatal(err)
	}

	frame := []byte{2, 1, 2, 3, 4, 5}
	wirePacket, err := a.EncryptFrame(frame)
	if err != nil {
		t.Fatal(err)
	}
	if len(wirePacket) < 12+10 {
		t.Fatalf("srtp packet implausibly short: %d", len(wirePacket))
	}
	if wirePacket[0]>>6 != 2 {
		t.Fatalf("not an RTP v2 packet: first byte %02x", wirePacket[0])
	}
	payloadType := wirePacket[1] & 0x7f
	if payloadType != payloadTypeAudio && payloadType != payloadTypeVideo {
		t.Fatalf("unexpected payload type %d", payloadType)
	}

	plain, err := b.DecryptFrame(wirePacket)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(frame, plain) {
		t.Fatalf("round trip mismatch: %x != %x", frame, plain)
	}
}

func TestReplayRejected(t *testing.T) {
	keys := srtp.SessionKeys{
		LocalMasterKey:   bytes.Repeat([]byte{1}, 16),
		LocalMasterSalt:  bytes.Repeat([]byte{2}, 14),
		RemoteMasterKey:  bytes.Repeat([]byte{3}, 16),
		RemoteMasterSalt: bytes.Repeat([]byte{4}, 14),
	}
	mirror := srtp.SessionKeys{
		LocalMasterKey:   keys.RemoteMasterKey,
		LocalMasterSalt:  keys.RemoteMasterSalt,
		RemoteMasterKey:  keys.LocalMasterKey,
		RemoteMasterSalt: keys.LocalMasterSalt,
	}
	a, err := NewEndpoint(keys)
	if err != nil {
		t.Fatal(err)
	}
	b, err := NewEndpoint(mirror)
	if err != nil {
		t.Fatal(err)
	}
	packet, err := a.EncryptFrame([]byte{1, 2, 3})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := b.DecryptFrame(append([]byte(nil), packet...)); err != nil {
		t.Fatal(err)
	}
	if _, err := b.DecryptFrame(append([]byte(nil), packet...)); err == nil {
		t.Fatal("replayed SRTP packet accepted")
	}
}

func TestPaddingCreatesMediaLikeSizes(t *testing.T) {
	keys := srtp.SessionKeys{
		LocalMasterKey:   bytes.Repeat([]byte{1}, 16),
		LocalMasterSalt:  bytes.Repeat([]byte{2}, 14),
		RemoteMasterKey:  bytes.Repeat([]byte{3}, 16),
		RemoteMasterSalt: bytes.Repeat([]byte{4}, 14),
	}
	endpoint, err := NewEndpoint(keys)
	if err != nil {
		t.Fatal(err)
	}
	packet, err := endpoint.EncryptFrame([]byte{1, 2, 3})
	if err != nil {
		t.Fatal(err)
	}
	if packet[0]&0x20 == 0 {
		t.Fatal("expected padding bit on a small audio-shaped frame")
	}
}
