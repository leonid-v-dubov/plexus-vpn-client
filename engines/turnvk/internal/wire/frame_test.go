package wire

import (
	"bytes"
	"crypto/rand"
	"testing"
	"time"
)

func TestHelloRoundTrip(t *testing.T) {
	var sessionID [16]byte
	if _, err := rand.Read(sessionID[:]); err != nil {
		t.Fatal(err)
	}
	secret := []byte("secret")
	export := []byte("dtls-export")
	payload := HelloPayload(sessionID, secret, export)
	got, ok := VerifyHello(payload, secret, export)
	if !ok {
		t.Fatal("hello did not verify")
	}
	if got != sessionID {
		t.Fatalf("session id mismatch: %x != %x", got, sessionID)
	}
	if _, ok := VerifyHello(payload, []byte("wrong"), export); ok {
		t.Fatal("hello verified with wrong secret")
	}
	if _, ok := VerifyHello(payload, secret, []byte("wrong-export")); ok {
		t.Fatal("hello verified with wrong dtls export")
	}
}

func TestHelloAckRoundTrip(t *testing.T) {
	var sessionID [16]byte
	if _, err := rand.Read(sessionID[:]); err != nil {
		t.Fatal(err)
	}
	secret := []byte("secret")
	export := []byte("dtls-export")
	payload := HelloAckPayload(sessionID, secret, export)
	if !VerifyHelloAck(payload, sessionID, secret, export) {
		t.Fatal("hello ack did not verify")
	}
	if VerifyHelloAck(payload, sessionID, []byte("wrong"), export) {
		t.Fatal("hello ack verified with wrong secret")
	}
	if VerifyHelloAck(payload, sessionID, secret, []byte("wrong-export")) {
		t.Fatal("hello ack verified with wrong dtls export")
	}
}

func TestProbeRoundTrip(t *testing.T) {
	sent := time.Unix(1700000000, 123456789)
	payload, err := NewProbePayload(42, sent, 128)
	if err != nil {
		t.Fatal(err)
	}
	seq, gotSent, ok := ParseProbePayload(payload)
	if !ok {
		t.Fatal("probe did not parse")
	}
	if seq != 42 || !gotSent.Equal(sent) {
		t.Fatalf("probe mismatch: seq=%d sent=%s", seq, gotSent)
	}
}

func TestDownstreamRequestRoundTrip(t *testing.T) {
	req := DownstreamRequest{ID: 77, Count: 3000, Size: 1000, Interval: time.Millisecond}
	payload, err := NewDownstreamRequestPayload(req)
	if err != nil {
		t.Fatal(err)
	}
	got, ok := ParseDownstreamRequestPayload(payload)
	if !ok {
		t.Fatal("downstream request did not parse")
	}
	if got != req {
		t.Fatalf("downstream request mismatch: %+v != %+v", got, req)
	}
	if _, err := NewDownstreamRequestPayload(DownstreamRequest{ID: 77, Count: MaxDownstreamTestCount + 1, Size: 1000}); err == nil {
		t.Fatal("oversize downstream request accepted")
	}
	if _, err := NewDownstreamRequestPayload(DownstreamRequest{ID: 77, Count: MaxDownstreamTestCount, Size: 1000, Interval: MaxDownstreamTestInterval}); err == nil {
		t.Fatal("overlong downstream request accepted")
	}
}

func TestDownstreamDataRoundTrip(t *testing.T) {
	sent := time.Unix(1700000000, 123456789)
	payload, err := NewDownstreamDataPayload(42, sent, 128)
	if err != nil {
		t.Fatal(err)
	}
	seq, gotSent, ok := ParseDownstreamDataPayload(payload)
	if !ok {
		t.Fatal("downstream data did not parse")
	}
	if seq != 42 || !gotSent.Equal(sent) {
		t.Fatalf("downstream data mismatch: seq=%d sent=%s", seq, gotSent)
	}
}

func TestFragmentReassembly(t *testing.T) {
	original := make([]byte, 2500)
	if _, err := rand.Read(original); err != nil {
		t.Fatal(err)
	}
	fragments, err := FragmentDatagram(original, 77)
	if err != nil {
		t.Fatal(err)
	}
	if len(fragments) != 3 {
		t.Fatalf("unexpected fragment count %d", len(fragments))
	}

	reasm := NewReassembler()
	now := time.Now()
	var complete []byte
	var done bool
	for _, idx := range []int{2, 0, 1} {
		complete, done, err = reasm.Push(fragments[idx], now)
		if err != nil {
			t.Fatal(err)
		}
	}
	if !done {
		t.Fatal("datagram was not reassembled")
	}
	if !bytes.Equal(original, complete) {
		t.Fatal("reassembled payload mismatch")
	}
}

func TestRejectOversizeDatagram(t *testing.T) {
	if _, err := FragmentDatagram(make([]byte, MaxDatagramSize+1), 1); err == nil {
		t.Fatal("oversize datagram accepted")
	}
}
