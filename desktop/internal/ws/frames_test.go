package ws

import (
	"bytes"
	"testing"
)

func TestFrameParserRoundTripAndFragmentation(t *testing.T) {
	p1, err := EncodeFrame(OpcodeText, []byte("hello "), false, true, nil)
	if err != nil {
		t.Fatal(err)
	}
	ping, err := EncodePingFrame([]byte("hb"), true)
	if err != nil {
		t.Fatal(err)
	}
	p2, err := EncodeFrame(OpcodeContinuation, []byte("omnipilot"), true, true, nil)
	if err != nil {
		t.Fatal(err)
	}

	parser := NewFrameParser(true, DefaultMaxPayload)
	combined := append(append(p1, ping...), p2...)
	var got []Frame
	for i := 0; i < len(combined); i += 5 {
		end := i + 5
		if end > len(combined) {
			end = len(combined)
		}
		frames, err := parser.Push(combined[i:end])
		if err != nil {
			t.Fatalf("Push failed: %v", err)
		}
		got = append(got, frames...)
	}

	if len(got) != 2 || got[0].Type != "ping" || got[1].Type != "text" || got[1].Text != "hello omnipilot" {
		t.Fatalf("unexpected frames: %+v", got)
	}

	binPayload := bytes.Repeat([]byte{0x42}, 70_000)
	binFrame, err := EncodeBinaryFrame(binPayload, false)
	if err != nil {
		t.Fatal(err)
	}
	pUnmasked := NewFrameParser(false, DefaultMaxPayload)
	frames, err := pUnmasked.Push(binFrame)
	if err != nil || len(frames) != 1 || !bytes.Equal(frames[0].Data, binPayload) {
		t.Fatalf("large binary parse failed: err=%v len=%d", err, len(frames))
	}
}
