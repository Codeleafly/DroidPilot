package human

import (
	"math/rand"
	"testing"
	"time"
)

func TestBezierCatmullRomAndWavHelpers(t *testing.T) {
	curve := 80
	rng := rand.New(rand.NewSource(1))
	pts := ComputeMoveTrajectory(Vec2{100, 1000}, Vec2{100, 100}, &curve, true, 1920, 1080, 16, rng)
	if len(pts) < 17 {
		t.Fatalf("expected >= 17 trajectory points (with overshoot settle), got %d", len(pts))
	}
	if pts[len(pts)-1].X != 100 || pts[len(pts)-1].Y != 100 {
		t.Fatalf("expected final settle at target (100,100), got %+v", pts[len(pts)-1])
	}
	hasOvershoot := false
	for _, p := range pts {
		if p.X < 0 || p.X > 1919 || p.Y < 0 || p.Y > 1079 {
			t.Fatalf("point out of bounds: %+v", p)
		}
		if p.Y < 100 {
			hasOvershoot = true
		}
	}
	if !hasOvershoot {
		t.Fatalf("expected subtle human overshoot past y=100 before settling")
	}

	// Overshoot near screen edge must still stay clamped cleanly inside bounds.
	edgePts := ComputeMoveTrajectory(Vec2{200, 200}, Vec2{1919, 1079}, nil, true, 1920, 1080, 16, rand.New(rand.NewSource(7)))
	for _, p := range edgePts {
		if p.X < 0 || p.X > 1919 || p.Y < 0 || p.Y > 1079 {
			t.Fatalf("edge trajectory point out of bounds: %+v", p)
		}
	}
	if edgePts[len(edgePts)-1].X != 1919 || edgePts[len(edgePts)-1].Y != 1079 {
		t.Fatalf("expected exact final edge target (1919,1079), got %+v", edgePts[len(edgePts)-1])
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

func TestStepDurationsAndTypeCadence(t *testing.T) {
	rng := rand.New(rand.NewSource(42))
	uniform := ComputeMoveStepDurations(10, 200, false, rng)
	var sumU time.Duration
	for _, d := range uniform {
		sumU += d
		if d != 20*time.Millisecond {
			t.Fatalf("expected uniform 20ms, got %v", d)
		}
	}
	if sumU != 200*time.Millisecond {
		t.Fatalf("expected uniform sum 200ms, got %v", sumU)
	}

	humanSteps := ComputeMoveStepDurations(12, 300, true, rand.New(rand.NewSource(42)))
	var sumH time.Duration
	minD, maxD := humanSteps[0], humanSteps[0]
	for _, d := range humanSteps {
		sumH += d
		if d <= 0 {
			t.Fatalf("expected positive step duration, got %v", d)
		}
		if d < minD {
			minD = d
		}
		if d > maxD {
			maxD = d
		}
	}
	if sumH != 300*time.Millisecond {
		t.Fatalf("expected human move sum 300ms, got %v", sumH)
	}
	if maxD <= minD {
		t.Fatalf("expected non-uniform human move step durations, got min=%v max=%v", minD, maxD)
	}

	if d0 := ComputeScrollStepDurations(5, 0, false, nil); len(d0) != 5 || d0[0] != 0 || d0[4] != 0 {
		t.Fatalf("expected zero scroll delays when !human and totalMs=0, got %+v", d0)
	}
	scrollH := ComputeScrollStepDurations(8, 240, true, rand.New(rand.NewSource(99)))
	var sumS time.Duration
	for _, d := range scrollH {
		sumS += d
	}
	if sumS != 240*time.Millisecond {
		t.Fatalf("expected scroll sum 240ms, got %v", sumS)
	}
	// Trailing half of scroll should average slower (wheel inertia) than initial ticks.
	if scrollH[6]+scrollH[7] <= scrollH[0]+scrollH[1] {
		t.Fatalf("expected decelerating human scroll timing, got %+v", scrollH)
	}

	if got := ComputeTypeCharDelayMs(0, 'a', 'b', false, nil); got != 0 {
		t.Fatalf("expected 0 delay when !human and baseDelayMs=0, got %d", got)
	}
	if got := ComputeTypeCharDelayMs(25, 'a', 'b', false, nil); got != 25 {
		t.Fatalf("expected exact 25ms when !human, got %d", got)
	}
	rType := rand.New(rand.NewSource(123))
	spaceDelay := ComputeTypeCharDelayMs(40, ' ', 'W', true, rType)
	normDelay := ComputeTypeCharDelayMs(40, 'o', 'r', true, rand.New(rand.NewSource(123)))
	if spaceDelay <= normDelay {
		t.Fatalf("expected longer pause after space before uppercase (%d) vs regular char (%d)", spaceDelay, normDelay)
	}
	repDelay := ComputeTypeCharDelayMs(60, 'l', 'l', true, rand.New(rand.NewSource(55)))
	diffDelay := ComputeTypeCharDelayMs(60, 'l', 'o', true, rand.New(rand.NewSource(55)))
	if repDelay >= diffDelay {
		t.Fatalf("expected repeated char to be faster (%d) than non-repeated (%d)", repDelay, diffDelay)
	}
}
