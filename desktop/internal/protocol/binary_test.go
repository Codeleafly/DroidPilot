package protocol

import (
	"bytes"
	"testing"
)

func TestBinaryFrameCodecRoundTrip(t *testing.T) {
	raw := []byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}
	meta := BinaryFrameMetadata{
		ID:          "req-1",
		Kind:        "screenshot",
		Mime:        "image/png",
		ChunkIndex:  0,
		TotalChunks: 1,
		Sha256:      "abcd",
	}
	encoded, err := EncodeBinaryFrame(meta, raw)
	if err != nil {
		t.Fatalf("EncodeBinaryFrame failed: %v", err)
	}
	decMeta, decPayload, err := DecodeBinaryFrame(encoded)
	if err != nil {
		t.Fatalf("DecodeBinaryFrame failed: %v", err)
	}
	if decMeta != meta {
		t.Fatalf("metadata mismatch: got %+v want %+v", decMeta, meta)
	}
	if !bytes.Equal(decPayload, raw) {
		t.Fatalf("payload mismatch")
	}
}

func TestBinaryFrameCodecRejectsInvalid(t *testing.T) {
	if _, _, err := DecodeBinaryFrame([]byte{0x00, 0x01}); err == nil {
		t.Fatal("expected short frame error")
	}
	badLen := []byte{0x00, 0x00, 0x03, 0xE7, '{', '}'}
	if _, _, err := DecodeBinaryFrame(badLen); err == nil {
		t.Fatal("expected invalid length error")
	}
}
