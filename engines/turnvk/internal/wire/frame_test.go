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

func TestHelloV2RoundTrip(t *testing.T) {
	var kid [KidSize]byte
	var sessionID [16]byte
	if _, err := rand.Read(kid[:]); err != nil {
		t.Fatal(err)
	}
	if _, err := rand.Read(sessionID[:]); err != nil {
		t.Fatal(err)
	}
	secret := []byte("per-user-secret")
	export := []byte("dtls-export")

	payload := HelloPayloadV2(kid, sessionID, secret, export)
	gotKid, gotSession, ok := ParseHelloV2(payload)
	if !ok {
		t.Fatal("v2 hello did not parse")
	}
	if gotKid != kid || gotSession != sessionID {
		t.Fatalf("v2 hello mismatch: kid %x != %x session %x != %x", gotKid, kid, gotSession, sessionID)
	}
	if !VerifyHelloV2(payload, secret, export) {
		t.Fatal("v2 hello did not verify")
	}
	if VerifyHelloV2(payload, []byte("wrong"), export) {
		t.Fatal("v2 hello verified with wrong secret")
	}
	if VerifyHelloV2(payload, secret, []byte("wrong-export")) {
		t.Fatal("v2 hello verified with wrong dtls export")
	}
	// A v1 payload must never verify as v2 and vice versa.
	v1 := HelloPayload(sessionID, secret, export)
	if VerifyHelloV2(v1, secret, export) {
		t.Fatal("v1 hello verified as v2")
	}
	if _, ok := VerifyHello(payload, secret, export); ok {
		t.Fatal("v2 hello verified as v1")
	}
}

func TestHelloAckV2RoundTrip(t *testing.T) {
	var kid [KidSize]byte
	var sessionID [16]byte
	if _, err := rand.Read(kid[:]); err != nil {
		t.Fatal(err)
	}
	if _, err := rand.Read(sessionID[:]); err != nil {
		t.Fatal(err)
	}
	secret := []byte("per-user-secret")
	export := []byte("dtls-export")

	payload := HelloAckPayloadV2(kid, sessionID, secret, export)
	if !VerifyHelloAckV2(payload, kid, sessionID, secret, export) {
		t.Fatal("v2 hello ack did not verify")
	}
	if VerifyHelloAckV2(payload, kid, sessionID, []byte("wrong"), export) {
		t.Fatal("v2 hello ack verified with wrong secret")
	}
	if VerifyHelloAckV2(payload, kid, sessionID, secret, []byte("wrong-export")) {
		t.Fatal("v2 hello ack verified with wrong dtls export")
	}
	var otherKid [KidSize]byte
	copy(otherKid[:], kid[:])
	otherKid[0] ^= 0xff
	if VerifyHelloAckV2(payload, otherKid, sessionID, secret, export) {
		t.Fatal("v2 hello ack verified with wrong kid")
	}
}

func TestDerivationChain(t *testing.T) {
	master := []byte("0123456789abcdef0123456789abcdef")
	kidA := DeriveKeyID(master, []byte("token-a"))
	kidB := DeriveKeyID(master, []byte("token-b"))
	if kidA == kidB {
		t.Fatal("distinct tokens derived the same kid")
	}
	secretA := DeriveUserSecret(master, kidA[:])
	if len(secretA) != 32 {
		t.Fatalf("user secret length %d", len(secretA))
	}
	// Both ends derive identically: renderer from the token, terminator from
	// the wire kid.
	rederived := DeriveKeyID(master, []byte("token-a"))
	if got := DeriveUserSecret(master, rederived[:]); !bytes.Equal(got, secretA) {
		t.Fatal("derivation chain mismatch between token-side and kid-side")
	}
	otherMaster := []byte("abcdef0123456789abcdef0123456789")
	if bytes.Equal(DeriveUserSecret(otherMaster, kidA[:]), secretA) {
		t.Fatal("master key does not influence the derived secret")
	}
}
