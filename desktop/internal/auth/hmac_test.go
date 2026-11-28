package auth

import (
	"path/filepath"
	"testing"
)

func TestParseSmartUrlAndHmacVectors(t *testing.T) {
	parsed, err := ParseSmartUrl("wss://pilot.example.com?code=K9M4-P2X7&region=eu")
	if err != nil {
		t.Fatalf("ParseSmartUrl failed: %v", err)
	}
	if parsed.WsEndpointURL != "wss://pilot.example.com/ws?region=eu" {
		t.Fatalf("unexpected endpoint: %q", parsed.WsEndpointURL)
	}
	if parsed.PairingCode != "K9M4-P2X7" || parsed.IsInsecureWs || parsed.Host != "pilot.example.com" {
		t.Fatalf("unexpected parsed struct: %+v", parsed)
	}

	wsParsed, err := ParseSmartUrl("ws://[::1]:8765/?code=ABCD-2345")
	if err != nil {
		t.Fatalf("ipv6 parse failed: %v", err)
	}
	if wsParsed.WsEndpointURL != "ws://[::1]:8765/ws" || !wsParsed.IsInsecureWs {
		t.Fatalf("unexpected ipv6 result: %+v", wsParsed)
	}

	// RFC 4231 Test Case 2
	got := HmacSha256Hex("Jefe", "what do ya want for nothing?")
	want := "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
	if got != want {
		t.Fatalf("RFC 4231 mismatch: got %s want %s", got, want)
	}

	dir := t.TempDir()
	id1, err := LoadOrCreateDeviceID(filepath.Join(dir, "state"))
	if err != nil || len(id1) != 36 {
		t.Fatalf("invalid device id: %q err=%v", id1, err)
	}
	id2, err := LoadOrCreateDeviceID(filepath.Join(dir, "state"))
	if err != nil || id1 != id2 {
		t.Fatalf("device id not persisted: %q vs %q", id1, id2)
	}
}
