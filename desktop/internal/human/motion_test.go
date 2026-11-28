package human

import (
	"math/rand"
	"testing"
)

func TestBezierCatmullRomAndWavHelpers(t *testing.T) {
	curve := 80
	pts := ComputeMoveTrajectory(Vec2{100, 1000}, Vec2{100, 100}, &curve, true, 1920, 1080, 16, rand.New(rand.NewSource(1)))
	if len(pts) != 17 {
		t.Fatalf("expected 17 trajectory points, got %d", len(pts))
	}
	for _, p := range pts {
		if p.X < 0 || p.X > 1919 || p.Y < 0 || p.Y > 1079 {
			t.Fatalf("point out of bounds: %+v", p)
		}
	}

	cat := SampleCatmullRom([]Vec2{{10, 10}, {200, 300}, {500, 200}}, 6, 1920, 1080)
	if len(cat) != 13 || cat[0].X != 10 || cat[len(cat)-1].X != 500 {
		t.Fatalf("unexpected catmull-rom result: len=%d", len(cat))
	}

	hdr := BuildWavHeader(88200, 44100, 1, 16)
	if len(hdr) != 44 || string(hdr[:4]) != "RIFF" || string(hdr[8:12]) != "WAVE" {
		t.Fatalf("invalid wav header")
	}
	if !IsPcm16Silent(make([]byte, 64)) {
		t.Fatal("expected zero buffer to be silent")
	}
	if IsPcm16Silent([]byte{0x00, 0x20}) {
		t.Fatal("expected non-zero buffer to not be silent")
	}
}
