package platform

import (
	"context"
	"errors"
	"math"
	"math/rand"
	"sync"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/human"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func sleepCtx(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return ctx.Err()
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

// planJoystickTrajectory computes the clamped stick anchor, smooth movement
// points following start, and movement duration in milliseconds.
func planJoystickTrajectory(p protocol.JoystickParams, w, h int, rng *rand.Rand) (human.Vec2, []human.Vec2, int) {
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	jitter := human.EffectiveJitter(p.Human, 0, 3)
	start := human.JitterPoint(float64(p.X), float64(p.Y), jitter, w, h, rng)
	moveMs := 120
	if len(p.Waypoints) > 0 && len(p.Waypoints)*80 > moveMs {
		moveMs = len(p.Waypoints) * 80
	}
	if p.MoveMs != nil {
		moveMs = *p.MoveMs
	}
	switch {
	case p.Angle != nil && p.Distance != nil:
		rad := (*p.Angle) * math.Pi / 180.0
		target := human.JitterPoint(
			float64(p.X)+float64(*p.Distance)*math.Cos(rad),
			float64(p.Y)-float64(*p.Distance)*math.Sin(rad),
			jitter, w, h, rng,
		)
		steps := max(6, min(32, moveMs/15))
		pts := human.ComputeMoveTrajectory(start, target, nil, p.Human, w, h, steps, rng)
		if len(pts) > 1 {
			return start, pts[1:], moveMs
		}
		return start, []human.Vec2{target}, moveMs
	case p.Dx != nil && p.Dy != nil:
		target := human.JitterPoint(float64(p.X+*p.Dx), float64(p.Y+*p.Dy), jitter, w, h, rng)
		steps := max(6, min(32, moveMs/15))
		pts := human.ComputeMoveTrajectory(start, target, nil, p.Human, w, h, steps, rng)
		if len(pts) > 1 {
			return start, pts[1:], moveMs
		}
		return start, []human.Vec2{target}, moveMs
	default:
		raw := make([]human.Vec2, 0, len(p.Waypoints)+1)
		raw = append(raw, start)
		for _, wp := range p.Waypoints {
			raw = append(raw, human.JitterPoint(wp[0], wp[1], jitter, w, h, rng))
		}
		if len(raw) <= 1 {
			return start, []human.Vec2{start}, moveMs
		}
		cat := human.SampleCatmullRom(raw, 4, w, h)
		if len(cat) > 1 {
			return start, cat[1:], moveMs
		}
		return start, raw[1:], moveMs
	}
}

type scheduledJoystickButton struct {
	idx   int
	x     int
	y     int
	atMs  int
	durMs int
}

// runJoystickWithButtons runs stickFn concurrently with all scheduled button
// presses, cancelling all goroutines immediately if ctx is canceled or any
// operation returns an error.
func runJoystickWithButtons(
	ctx context.Context,
	buttons []protocol.JoystickButton,
	humanMode bool,
	w, h int,
	rng *rand.Rand,
	stickFn func(stickCtx context.Context) error,
	buttonFn func(btnCtx context.Context, idx, x, y, durMs int) error,
) error {
	if rng == nil {
		rng = rand.New(rand.NewSource(time.Now().UnixNano()))
	}
	// Precompute jittered coordinates/offsets before spawning goroutines so rng
	// is never accessed concurrently.
	planned := make([]scheduledJoystickButton, len(buttons))
	jitter := human.EffectiveJitter(humanMode, 0, 3)
	for i, b := range buttons {
		pt := human.JitterPoint(float64(b.X), float64(b.Y), jitter, w, h, rng)
		atMs := b.AtMs
		if humanMode && atMs > 0 {
			delta := rng.Intn(min(9, max(2, atMs/4)+1)) - min(4, atMs/8)
			atMs = max(0, atMs+delta)
		}
		durMs := human.HumanDuration(max(1, b.DurationMs), humanMode, rng)
		planned[i] = scheduledJoystickButton{
			idx:   i,
			x:     int(math.Round(pt.X)),
			y:     int(math.Round(pt.Y)),
			atMs:  atMs,
			durMs: durMs,
		}
	}

	grpCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	var (
		wg       sync.WaitGroup
		errOnce  sync.Once
		firstErr error
	)
	recordErr := func(err error) {
		if err == nil || errors.Is(err, context.Canceled) {
			return
		}
		errOnce.Do(func() {
			firstErr = err
			cancel()
		})
	}

	if stickFn != nil {
		wg.Add(1)
		go func() {
			defer wg.Done()
			recordErr(stickFn(grpCtx))
		}()
	}

	for _, sb := range planned {
		btn := sb
		wg.Add(1)
		go func() {
			defer wg.Done()
			if err := sleepCtx(grpCtx, time.Duration(btn.atMs)*time.Millisecond); err != nil {
				return
			}
			if buttonFn != nil {
				recordErr(buttonFn(grpCtx, btn.idx, btn.x, btn.y, btn.durMs))
			}
		}()
	}

	wg.Wait()
	if firstErr != nil {
		return firstErr
	}
	return ctx.Err()
}
