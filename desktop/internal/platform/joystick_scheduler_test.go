package platform

import (
	"context"
	"errors"
	"math/rand"
	"sync"
	"testing"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func TestPlanJoystickTrajectoryAndConcurrentButtons(t *testing.T) {
	angle := 45.0
	dist := 120
	moveMs := 180
	jp := protocol.JoystickParams{
		X:        300,
		Y:        600,
		Angle:    &angle,
		Distance: &dist,
		MoveMs:   &moveMs,
		HoldMs:   200,
		Human:    true,
	}
	start, path, plannedMs := planJoystickTrajectory(jp, 1920, 1080, rand.New(rand.NewSource(7)))
	if plannedMs != 180 || len(path) < 6 {
		t.Fatalf("expected plannedMs=180 and >=6 smooth points, got ms=%d len=%d", plannedMs, len(path))
	}
	if start.X < 0 || start.X > 1919 || start.Y < 0 || start.Y > 1079 {
		t.Fatalf("start out of bounds: %+v", start)
	}
	for _, pt := range path {
		if pt.X < 0 || pt.X > 1919 || pt.Y < 0 || pt.Y > 1079 {
			t.Fatalf("path point out of bounds: %+v", pt)
		}
	}

	buttons := []protocol.JoystickButton{
		{X: 1200, Y: 700, AtMs: 15, DurationMs: 25},
		{X: 1400, Y: 650, AtMs: 35, DurationMs: 25},
	}
	var (
		mu         sync.Mutex
		events     []int
		stickRan   bool
	)
	err := runJoystickWithButtons(
		context.Background(),
		buttons,
		false,
		1920,
		1080,
		rand.New(rand.NewSource(1)),
		func(stickCtx context.Context) error {
			stickRan = true
			return sleepCtx(stickCtx, 80*time.Millisecond)
		},
		func(btnCtx context.Context, idx, x, y, durMs int) error {
			mu.Lock()
			events = append(events, idx)
			mu.Unlock()
			return sleepCtx(btnCtx, time.Duration(durMs)*time.Millisecond)
		},
	)
	if err != nil {
		t.Fatalf("concurrent joystick failed: %v", err)
	}
	if !stickRan || len(events) != 2 {
		t.Fatalf("expected stick + 2 buttons to run, got stick=%v events=%v", stickRan, events)
	}
}

func TestJoystickSchedulerCancelAndErrorAbort(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	buttons := []protocol.JoystickButton{{X: 900, Y: 500, AtMs: 200, DurationMs: 100}}
	buttonCalled := false
	go func() {
		time.Sleep(25 * time.Millisecond)
		cancel()
	}()
	err := runJoystickWithButtons(
		ctx,
		buttons,
		true,
		1920,
		1080,
		rand.New(rand.NewSource(3)),
		func(stickCtx context.Context) error {
			<-stickCtx.Done()
			return stickCtx.Err()
		},
		func(btnCtx context.Context, idx, x, y, durMs int) error {
			buttonCalled = true
			return nil
		},
	)
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context.Canceled, got %v", err)
	}
	if buttonCalled {
		t.Fatal("expected delayed button to not run after context cancellation")
	}

	boom := errors.New("button boom")
	err2 := runJoystickWithButtons(
		context.Background(),
		[]protocol.JoystickButton{{X: 500, Y: 500, AtMs: 5, DurationMs: 10}},
		false,
		1920,
		1080,
		nil,
		func(stickCtx context.Context) error {
			select {
			case <-stickCtx.Done():
				return stickCtx.Err()
			case <-time.After(500 * time.Millisecond):
				return nil
			}
		},
		func(btnCtx context.Context, idx, x, y, durMs int) error {
			return boom
		},
	)
	if !errors.Is(err2, boom) {
		t.Fatalf("expected boom error from button to abort stick promptly, got %v", err2)
	}
}

func TestNormalizeAndMatchWindow(t *testing.T) {
	if got := normalizeWindowID(" 0x004A "); got != "0x4a" {
		t.Fatalf("expected 0x4a, got %q", got)
	}
	if got := normalizeWindowID("74"); got != "0x4a" {
		t.Fatalf("expected decimal 74 -> 0x4a, got %q", got)
	}
	wins := []protocol.WindowInfoDto{
		{ID: "0x0010", PID: 1001, Title: "Terminal - bash", AppName: "kitty"},
		{ID: "0x002a", PID: 2002, Title: "Inbox", AppName: "Thunderbird"},
	}
	if w, ok := matchWindow(wins, protocol.WindowsParams{ID: "42"}); !ok || w.PID != 2002 {
		t.Fatalf("expected decimal ID 42 to match 0x002a, got ok=%v %+v", ok, w)
	}
	if w, ok := matchWindow(wins, protocol.WindowsParams{Title: "thunderbird"}); !ok || w.ID != "0x002a" {
		t.Fatalf("expected AppName fallback match, got ok=%v %+v", ok, w)
	}
}
