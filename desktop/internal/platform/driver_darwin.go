//go:build darwin && cgo

package platform

/*
#cgo LDFLAGS: -framework ApplicationServices -framework CoreGraphics -framework CoreFoundation -framework AudioToolbox
#include "darwin_bridge.h"
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"errors"
	"fmt"
	"math"
	"math/rand"
	"os/exec"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf16"
	"unsafe"

	"github.com/Codeleafly/OmniPilot/desktop/internal/human"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

type DarwinDriver struct {
	mu       sync.Mutex
	rng      *rand.Rand
	heldMods uint64
}

func NewDriver() Driver {
	return &DarwinDriver{
		rng: rand.New(rand.NewSource(time.Now().UnixNano())),
	}
}

func (d *DarwinDriver) Platform() string      { return "macos" }
func (d *DarwinDriver) OsVersion() string     { return macOSVersion() }
func (d *DarwinDriver) Capabilities() []string { return desktopCapabilities() }

func (d *DarwinDriver) Permissions(shellAllowed bool) protocol.PermissionsState {
	axTrusted := C.omni_darwin_is_ax_trusted() != 0
	return protocol.PermissionsState{
		Accessibility:   axTrusted,
		MediaProjection: true,
		Storage:         true,
		AudioRecord:     true,
		Notification:    true,
		ShellAllowed:    shellAllowed,
	}
}

func (d *DarwinDriver) GetScreenInfo() (protocol.ScreenInfo, error) {
	var w, h, dpi C.int
	if C.omni_darwin_get_screen_info(&w, &h, &dpi) == 0 || w <= 0 || h <= 0 {
		return protocol.ScreenInfo{}, errors.New("CGDisplayBounds failed to report macOS screen dimensions")
	}
	return protocol.ScreenInfo{
		Width:      int(w),
		Height:     int(h),
		DensityDpi: int(dpi),
		Rotation:   0,
	}, nil
}

func (d *DarwinDriver) ActiveWindowTitle() string {
	wins, err := d.ListWindows(context.Background())
	if err != nil || len(wins) == 0 {
		return ""
	}
	for _, w := range wins {
		if w.Focused {
			return w.Title
		}
	}
	return wins[0].Title
}

func (d *DarwinDriver) CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error) {
	screen, _ := d.GetScreenInfo()
	return captureMacOSScreenshot(ctx, screen, d.ActiveWindowTitle())
}

func (d *DarwinDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	wins, _ := d.ListWindows(ctx)
	activeTitle := ""
	frontPID := 0
	for _, w := range wins {
		if w.Focused {
			activeTitle = w.Title
			frontPID = w.PID
			break
		}
	}
	if frontPID == 0 && len(wins) > 0 {
		activeTitle = wins[0].Title
		frontPID = wins[0].PID
	}

	if frontPID > 0 {
		inc := C.int(0)
		if includeAll {
			inc = 1
		}
		var nodesPtr *C.OmniDarwinUiNode
		var count C.int
		if C.omni_darwin_dump_ax_tree(C.int(frontPID), inc, &nodesPtr, &count) != 0 && nodesPtr != nil && count > 0 {
			defer C.omni_darwin_free_ax_tree(nodesPtr, count)
			cNodes := unsafe.Slice(nodesPtr, int(count))
			out := make([]protocol.UiElementDto, 0, len(cNodes))
			for i, n := range cNodes {
				b := protocol.BoundsDto{Left: int(n.left), Top: int(n.top), Right: int(n.right), Bottom: int(n.bottom)}
				out = append(out, protocol.UiElementDto{
					Index:       i,
					Text:        strings.TrimSpace(C.GoString(n.text)),
					ContentDesc: strings.TrimSpace(C.GoString(n.desc)),
					ResourceID:  strings.TrimSpace(C.GoString(n.resid)),
					ClassName:   strings.TrimSpace(C.GoString(n.cls)),
					Bounds:      b,
					Center:      protocol.PointDto{X: (b.Left + b.Right) / 2, Y: (b.Top + b.Bottom) / 2},
					Clickable:   n.clickable != 0,
					Editable:    n.editable != 0,
					Scrollable:  n.scrollable != 0,
					Checkable:   n.checkable != 0,
					Checked:     n.checked != 0,
					Focused:     n.focused != 0,
					Enabled:     n.enabled != 0,
				})
			}
			if len(out) > 0 {
				return out, activeTitle, nil
			}
		}
	}

	// Fallback to visible window bounding boxes if Accessibility is unavailable/empty
	out := make([]protocol.UiElementDto, 0, len(wins))
	for _, w := range wins {
		if w.Bounds.Right <= w.Bounds.Left || w.Bounds.Bottom <= w.Bounds.Top {
			continue
		}
		out = append(out, protocol.UiElementDto{
			Index:      len(out),
			Text:       w.Title,
			ResourceID: w.ID,
			ClassName:  w.AppName,
			Bounds:     w.Bounds,
			Center:     protocol.PointDto{X: (w.Bounds.Left + w.Bounds.Right) / 2, Y: (w.Bounds.Top + w.Bounds.Bottom) / 2},
			Clickable:  true,
			Focused:    w.Focused,
			Enabled:    true,
		})
	}
	return out, activeTitle, nil
}

func currentMacCursorPos(fallback human.Vec2) human.Vec2 {
	var x, y C.double
	if C.omni_darwin_get_cursor_pos(&x, &y) != 0 {
		return human.Vec2{X: float64(x), Y: float64(y)}
	}
	return fallback
}

func moveMacAbsolute(pt human.Vec2, draggedBtn int) error {
	if C.omni_darwin_move_mouse(C.double(pt.X), C.double(pt.Y), C.int(draggedBtn)) == 0 {
		return errors.New("CGEventCreateMouseEvent move failed (check macOS Accessibility permission)")
	}
	return nil
}

func moveMacPath(ctx context.Context, pts []human.Vec2, stepDurs []time.Duration, draggedBtn int) error {
	if len(pts) == 0 {
		return nil
	}
	if len(pts) == 1 || len(stepDurs) == 0 {
		return moveMacAbsolute(pts[len(pts)-1], draggedBtn)
	}
	for i, pt := range pts {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err := moveMacAbsolute(pt, draggedBtn); err != nil {
			return err
		}
		if i < len(pts)-1 && i < len(stepDurs) && stepDurs[i] > 0 {
			if err := sleepCtx(ctx, stepDurs[i]); err != nil {
				return err
			}
		}
	}
	return nil
}

func macMouseButtonCode(button string) int {
	switch button {
	case "right":
		return 2
	case "middle":
		return 3
	default:
		return 1
	}
}

func (d *DarwinDriver) Tap(ctx context.Context, p protocol.TapParams) error {
	return d.Click(ctx, protocol.ClickParams{
		X:          p.X,
		Y:          p.Y,
		Button:     "left",
		Clicks:     1,
		DurationMs: p.DurationMs,
		Human:      p.Human,
		Jitter:     p.Jitter,
	})
}

func (d *DarwinDriver) Click(ctx context.Context, p protocol.ClickParams) error {
	s, err := d.GetScreenInfo()
	if err != nil {
		s = protocol.ScreenInfo{Width: max(1, p.X+1), Height: max(1, p.Y+1)}
	}
	w, h := clampScreenBounds(s)

	d.mu.Lock()
	jitter := human.EffectiveJitter(p.Human, p.Jitter, 4)
	target := human.JitterPoint(float64(p.X), float64(p.Y), jitter, w, h, d.rng)
	dur := human.HumanDuration(p.DurationMs, p.Human, d.rng)
	start := currentMacCursorPos(target)
	var movePts []human.Vec2
	var moveDurs []time.Duration
	if p.Human {
		movePts = human.ComputeMoveTrajectory(start, target, nil, true, w, h, 12, d.rng)
		moveDurs = human.ComputeMoveStepDurations(len(movePts)-1, min(140, max(40, dur)), true, d.rng)
	}
	d.mu.Unlock()

	if len(movePts) > 1 {
		if err := moveMacPath(ctx, movePts, moveDurs, 0); err != nil {
			return err
		}
	} else if err := moveMacAbsolute(target, 0); err != nil {
		return err
	}

	btn := macMouseButtonCode(p.Button)
	clicks := max(1, p.Clicks)
	for i := 0; i < clicks; i++ {
		clickState := i + 1
		if C.omni_darwin_mouse_button(C.double(target.X), C.double(target.Y), C.int(btn), 1, C.int(clickState)) == 0 {
			return errors.New("CGEvent mouse down failed")
		}
		if err := sleepCtx(ctx, time.Duration(dur)*time.Millisecond); err != nil {
			C.omni_darwin_mouse_button(C.double(target.X), C.double(target.Y), C.int(btn), 0, C.int(clickState))
			return err
		}
		if C.omni_darwin_mouse_button(C.double(target.X), C.double(target.Y), C.int(btn), 0, C.int(clickState)) == 0 {
			return errors.New("CGEvent mouse up failed")
		}
		if i < clicks-1 {
			if err := sleepCtx(ctx, 65*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *DarwinDriver) Move(ctx context.Context, p protocol.MoveParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}

	d.mu.Lock()
	fallbackStart := human.Vec2{}
	if p.X != nil && p.Y != nil {
		fallbackStart = human.Vec2{X: float64(*p.X), Y: float64(*p.Y)}
	} else if len(p.Waypoints) > 0 {
		fallbackStart = human.Vec2{X: p.Waypoints[0][0], Y: p.Waypoints[0][1]}
	}
	start := currentMacCursorPos(fallbackStart)
	path, dur := planMovePath(start, p, w, h, d.rng)
	stepDurs := human.ComputeMoveStepDurations(max(0, len(path)-1), dur, p.Human, d.rng)
	d.mu.Unlock()

	return moveMacPath(ctx, path, stepDurs, 0)
}

func (d *DarwinDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error {
	if p.X != nil && p.Y != nil {
		s, _ := d.GetScreenInfo()
		w, h := clampScreenBounds(s)
		if s.Width <= 0 || s.Height <= 0 {
			w, h = 100_000, 100_000
		}
		d.mu.Lock()
		target := human.JitterPoint(float64(*p.X), float64(*p.Y), human.EffectiveJitter(p.Human, 0, 4), w, h, d.rng)
		d.mu.Unlock()
		if err := moveMacAbsolute(target, 0); err != nil {
			return err
		}
	}
	dx, dy := 0, 0
	if p.Dx != nil {
		dx = *p.Dx
	}
	if p.Dy != nil {
		dy = *p.Dy
	}
	switch p.Direction {
	case "up":
		dy = -max(1, p.Amount)
	case "down":
		dy = max(1, p.Amount)
	case "left":
		dx = -max(1, p.Amount)
	case "right":
		dx = max(1, p.Amount)
	}

	steps := max(absInt(dy), absInt(dx))
	if steps == 0 {
		return nil
	}
	var stepDurs []time.Duration
	if steps > 1 && (p.DurationMs > 0 || p.Human) {
		d.mu.Lock()
		dur := 0
		if p.DurationMs > 0 {
			dur = human.HumanDuration(p.DurationMs, p.Human, d.rng)
		}
		stepDurs = human.ComputeScrollStepDurations(steps-1, dur, p.Human, d.rng)
		d.mu.Unlock()
	}

	remY, remX := dy, dx
	for i := 0; i < steps; i++ {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		wy, wx := 0, 0
		// Quartz CGEventCreateScrollWheelEvent: positive scrolls up/left, negative scrolls down/right
		if remY < 0 {
			wy = 1
			remY++
		} else if remY > 0 {
			wy = -1
			remY--
		}
		if remX < 0 {
			wx = 1
			remX++
		} else if remX > 0 {
			wx = -1
			remX--
		}
		if C.omni_darwin_scroll(C.int(wy), C.int(wx)) == 0 {
			return errors.New("CGEventCreateScrollWheelEvent failed")
		}
		if i < len(stepDurs) && stepDurs[i] > 0 {
			if err := sleepCtx(ctx, stepDurs[i]); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *DarwinDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}

	d.mu.Lock()
	pts, dur := planSwipePath(p, w, h, d.rng)
	stepDurs := human.ComputeMoveStepDurations(max(0, len(pts)-2), dur, p.Human, d.rng)
	var holdStartMs, holdEndMs int
	if p.HoldStartMs > 0 {
		holdStartMs = human.HumanDuration(p.HoldStartMs, p.Human, d.rng)
	}
	if p.HoldEndMs > 0 {
		holdEndMs = human.HumanDuration(p.HoldEndMs, p.Human, d.rng)
	}
	d.mu.Unlock()

	if err := moveMacAbsolute(pts[0], 0); err != nil {
		return err
	}
	if C.omni_darwin_mouse_button(C.double(pts[0].X), C.double(pts[0].Y), 1, 1, 1) == 0 {
		return errors.New("CGEvent swipe mouse down failed")
	}
	last := pts[len(pts)-1]
	defer func() {
		C.omni_darwin_mouse_button(C.double(last.X), C.double(last.Y), 1, 0, 1)
	}()
	if holdStartMs > 0 {
		if err := sleepCtx(ctx, time.Duration(holdStartMs)*time.Millisecond); err != nil {
			return err
		}
	}
	if err := moveMacPath(ctx, pts[1:], stepDurs, 1); err != nil {
		return err
	}
	if holdEndMs > 0 {
		return sleepCtx(ctx, time.Duration(holdEndMs)*time.Millisecond)
	}
	return nil
}

func (d *DarwinDriver) Pinch(ctx context.Context, p protocol.PinchParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}
	d.mu.Lock()
	target := human.JitterPoint(float64(p.X), float64(p.Y), human.EffectiveJitter(p.Human, 0, 4), w, h, d.rng)
	dur := human.HumanDuration(p.DurationMs, p.Human, d.rng)
	d.mu.Unlock()

	if err := moveMacAbsolute(target, 0); err != nil {
		return err
	}
	ticks := int(math.Round(math.Abs(p.Scale-1.0) * 4))
	if ticks < 1 {
		ticks = 1
	}
	if ticks > 12 {
		ticks = 12
	}
	dir := "up"
	if p.Scale < 1.0 {
		dir = "down"
	}
	if err := d.KeyCombo(ctx, protocol.KeyParams{Key: "CTRL", Keys: []string{"CTRL"}, Action: "down", Repeat: 1}); err != nil {
		return err
	}
	defer func() {
		_ = d.KeyCombo(context.Background(), protocol.KeyParams{Key: "CTRL", Keys: []string{"CTRL"}, Action: "up", Repeat: 1})
	}()
	return d.Scroll(ctx, protocol.ScrollParams{Direction: dir, Amount: ticks, DurationMs: dur, Human: p.Human})
}

func (d *DarwinDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error {
	for i, pt := range p.Points {
		if err := d.Click(ctx, protocol.ClickParams{
			X: int(pt[0]), Y: int(pt[1]), Button: "left", Clicks: 1,
			DurationMs: p.DurationMs, Human: p.Human, Jitter: p.Jitter,
		}); err != nil {
			return err
		}
		if i < len(p.Points)-1 && p.StaggerMs > 0 {
			if err := sleepCtx(ctx, time.Duration(p.StaggerMs)*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *DarwinDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error {
	return d.Swipe(ctx, protocol.SwipeParams{
		X1: p.X1, Y1: p.Y1, X2: p.X2, Y2: p.Y2,
		DurationMs: p.DurationMs, Human: p.Human, Jitter: p.Jitter,
	})
}

func (d *DarwinDriver) Rotate(ctx context.Context, p protocol.RotateParams) error {
	return d.Gesture(ctx, rotateToGesture(p))
}

func (d *DarwinDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}
	d.mu.Lock()
	start, pts, moveMs := planJoystickTrajectory(p, w, h, d.rng)
	stepDurs := human.ComputeMoveStepDurations(len(pts), moveMs, p.Human, d.rng)
	btnRng := rand.New(rand.NewSource(d.rng.Int63()))
	d.mu.Unlock()

	var (
		cursorMu  sync.Mutex
		curPos    = start
		stickHeld bool
	)
	defer func() {
		cursorMu.Lock()
		if stickHeld {
			C.omni_darwin_mouse_button(C.double(curPos.X), C.double(curPos.Y), 1, 0, 1)
			stickHeld = false
		}
		cursorMu.Unlock()
	}()

	stickFn := func(stickCtx context.Context) error {
		cursorMu.Lock()
		if err := moveMacAbsolute(start, 0); err != nil {
			cursorMu.Unlock()
			return err
		}
		if C.omni_darwin_mouse_button(C.double(start.X), C.double(start.Y), 1, 1, 1) == 0 {
			cursorMu.Unlock()
			return errors.New("CGEvent joystick mouse down failed")
		}
		stickHeld = true
		curPos = start
		cursorMu.Unlock()

		for i, pt := range pts {
			if i < len(stepDurs) && stepDurs[i] > 0 {
				if err := sleepCtx(stickCtx, stepDurs[i]); err != nil {
					return err
				}
			}
			cursorMu.Lock()
			if stickCtx.Err() == nil && stickHeld {
				if err := moveMacAbsolute(pt, 1); err != nil {
					cursorMu.Unlock()
					return err
				}
				curPos = pt
			}
			cursorMu.Unlock()
		}
		if err := sleepCtx(stickCtx, time.Duration(p.HoldMs)*time.Millisecond); err != nil {
			return err
		}
		cursorMu.Lock()
		if stickHeld {
			C.omni_darwin_mouse_button(C.double(curPos.X), C.double(curPos.Y), 1, 0, 1)
			stickHeld = false
		}
		cursorMu.Unlock()
		return nil
	}

	buttonFn := func(btnCtx context.Context, _ int, bx, by, durMs int) error {
		cursorMu.Lock()
		defer cursorMu.Unlock()
		if btnCtx.Err() != nil {
			return btnCtx.Err()
		}
		wasHeld := stickHeld
		if wasHeld {
			C.omni_darwin_mouse_button(C.double(curPos.X), C.double(curPos.Y), 1, 0, 1)
			stickHeld = false
		}
		if err := moveMacAbsolute(human.Vec2{X: float64(bx), Y: float64(by)}, 0); err != nil {
			return err
		}
		if C.omni_darwin_mouse_button(C.double(bx), C.double(by), 1, 1, 1) == 0 {
			return errors.New("CGEvent joystick button down failed")
		}
		err := sleepCtx(btnCtx, time.Duration(min(durMs, 80))*time.Millisecond)
		C.omni_darwin_mouse_button(C.double(bx), C.double(by), 1, 0, 1)
		if wasHeld && btnCtx.Err() == nil {
			_ = moveMacAbsolute(curPos, 0)
			if C.omni_darwin_mouse_button(C.double(curPos.X), C.double(curPos.Y), 1, 1, 1) != 0 {
				stickHeld = true
			}
		}
		return err
	}

	return runJoystickWithButtons(ctx, p.Buttons, p.Human, w, h, btnRng, stickFn, buttonFn)
}

func (d *DarwinDriver) Gesture(ctx context.Context, p protocol.GestureParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}
	pts, durMs, ok := planGesturePrimary(p, w, h)
	if !ok {
		return nil
	}
	d.mu.Lock()
	stepDurs := human.ComputeMoveStepDurations(max(0, len(pts)-2), durMs, false, d.rng)
	d.mu.Unlock()
	if err := moveMacAbsolute(pts[0], 0); err != nil {
		return err
	}
	if C.omni_darwin_mouse_button(C.double(pts[0].X), C.double(pts[0].Y), 1, 1, 1) == 0 {
		return errors.New("CGEvent gesture mouse down failed")
	}
	last := pts[len(pts)-1]
	defer func() {
		C.omni_darwin_mouse_button(C.double(last.X), C.double(last.Y), 1, 0, 1)
	}()
	return moveMacPath(ctx, pts[1:], stepDurs, 1)
}

func (d *DarwinDriver) TypeText(ctx context.Context, p protocol.TypeParams) error {
	if p.Clear {
		_ = d.KeyCombo(ctx, protocol.KeyParams{Key: "META+A", Keys: []string{"META", "A"}, Action: "press", Repeat: 1})
		_ = d.KeyCombo(ctx, protocol.KeyParams{Key: "BACKSPACE", Keys: []string{"BACKSPACE"}, Action: "press", Repeat: 1})
		if err := sleepCtx(ctx, 25*time.Millisecond); err != nil {
			return err
		}
	}

	if p.Mode == "paste" {
		if err := d.SetClipboard(ctx, p.Text); err != nil {
			return err
		}
		if err := d.KeyCombo(ctx, protocol.KeyParams{Key: "META+V", Keys: []string{"META", "V"}, Action: "press", Repeat: 1}); err != nil {
			return err
		}
	} else if p.Text != "" {
		runes := []rune(p.Text)
		if (p.Mode == "step" && (p.DelayMs > 0 || p.Human)) || (p.Mode != "paste" && p.Human) {
			d.mu.Lock()
			typeRng := rand.New(rand.NewSource(d.rng.Int63()))
			d.mu.Unlock()
			for i, r := range runes {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				if err := d.typeRuneChunk(ctx, []rune{r}); err != nil {
					return err
				}
				if i < len(runes)-1 {
					nextR := runes[i+1]
					delayMs := human.ComputeTypeCharDelayMs(p.DelayMs, r, nextR, p.Human, typeRng)
					if delayMs > 0 {
						if err := sleepCtx(ctx, time.Duration(delayMs)*time.Millisecond); err != nil {
							return err
						}
					}
				}
			}
		} else {
			if err := d.typeRuneChunk(ctx, runes); err != nil {
				return err
			}
		}
	}

	if p.Submit {
		if err := sleepCtx(ctx, 25*time.Millisecond); err != nil {
			return err
		}
		return d.KeyCombo(ctx, protocol.KeyParams{Key: "ENTER", Keys: []string{"ENTER"}, Action: "press", Repeat: 1})
	}
	return nil
}

func (d *DarwinDriver) typeRuneChunk(ctx context.Context, runes []rune) error {
	var seg []rune
	flush := func() error {
		if len(seg) == 0 {
			return nil
		}
		units := utf16.Encode(seg)
		if len(units) > 0 {
			if C.omni_darwin_type_utf16((*C.uint16_t)(unsafe.Pointer(&units[0])), C.int(len(units))) == 0 {
				return errors.New("CGEventKeyboardSetUnicodeString failed")
			}
		}
		seg = seg[:0]
		return nil
	}

	for _, r := range runes {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		switch r {
		case '\n', '\r':
			if err := flush(); err != nil {
				return err
			}
			if err := d.KeyCombo(ctx, protocol.KeyParams{Key: "ENTER", Keys: []string{"ENTER"}, Action: "press", Repeat: 1}); err != nil {
				return err
			}
		case '\t':
			if err := flush(); err != nil {
				return err
			}
			if err := d.KeyCombo(ctx, protocol.KeyParams{Key: "TAB", Keys: []string{"TAB"}, Action: "press", Repeat: 1}); err != nil {
				return err
			}
		default:
			seg = append(seg, r)
		}
	}
	return flush()
}

func (d *DarwinDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error {
	tokens := p.Keys
	if len(tokens) == 0 {
		var err error
		tokens, _, err = protocol.ParseKeyCombo(p.Key)
		if err != nil {
			return err
		}
	}

	type kcSpec struct {
		code uint16
		mod  uint64
	}
	specs := make([]kcSpec, 0, len(tokens))
	var comboMask uint64
	for _, tok := range tokens {
		code, mod, ok := darwinKeyCode(tok)
		if !ok {
			return fmt.Errorf("unsupported macOS key %q", tok)
		}
		specs = append(specs, kcSpec{code: code, mod: mod})
		comboMask |= mod
	}

	repeat := max(1, p.Repeat)
	for r := 0; r < repeat; r++ {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		switch p.Action {
		case "down":
			d.mu.Lock()
			for _, sp := range specs {
				d.heldMods |= sp.mod
				flags := d.heldMods | comboMask
				if C.omni_darwin_key_event(C.uint16_t(sp.code), C.uint64_t(flags), 1) == 0 {
					d.mu.Unlock()
					return errors.New("CGEvent key down failed")
				}
			}
			d.mu.Unlock()
		case "up":
			d.mu.Lock()
			for i := len(specs) - 1; i >= 0; i-- {
				sp := specs[i]
				d.heldMods &^= sp.mod
				if C.omni_darwin_key_event(C.uint16_t(sp.code), C.uint64_t(d.heldMods), 0) == 0 {
					d.mu.Unlock()
					return errors.New("CGEvent key up failed")
				}
			}
			d.mu.Unlock()
		default: // "press"
			d.mu.Lock()
			baseHeld := d.heldMods
			d.mu.Unlock()
			activeFlags := baseHeld | comboMask
			for _, sp := range specs {
				if C.omni_darwin_key_event(C.uint16_t(sp.code), C.uint64_t(activeFlags), 1) == 0 {
					return errors.New("CGEvent key down failed")
				}
			}
			if err := sleepCtx(ctx, 20*time.Millisecond); err != nil {
				return err
			}
			for i := len(specs) - 1; i >= 0; i-- {
				sp := specs[i]
				if sp.mod != 0 {
					activeFlags &^= sp.mod
				}
				if C.omni_darwin_key_event(C.uint16_t(sp.code), C.uint64_t(activeFlags|baseHeld), 0) == 0 {
					return errors.New("CGEvent key up failed")
				}
			}
		}
		if r < repeat-1 {
			if err := sleepCtx(ctx, 35*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *DarwinDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) {
	return macOSLaunch(ctx, p)
}

func (d *DarwinDriver) OpenURL(ctx context.Context, url string) error {
	return macOSOpenURL(ctx, url)
}

func (d *DarwinDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) {
	var winsPtr *C.OmniDarwinWindow
	var count C.int
	if C.omni_darwin_list_windows(&winsPtr, &count) == 0 {
		return nil, errors.New("CGWindowListCopyWindowInfo failed")
	}
	if winsPtr == nil || count <= 0 {
		return []protocol.WindowInfoDto{}, nil
	}
	defer C.omni_darwin_free_windows(winsPtr, count)

	cWins := unsafe.Slice(winsPtr, int(count))
	out := make([]protocol.WindowInfoDto, 0, len(cWins))
	for _, w := range cWins {
		out = append(out, protocol.WindowInfoDto{
			ID:      strconv.FormatInt(int64(w.id), 10),
			PID:     int(w.pid),
			Title:   strings.TrimSpace(C.GoString(w.title)),
			AppName: strings.TrimSpace(C.GoString(w.owner)),
			Bounds: protocol.BoundsDto{
				Left:   int(w.x),
				Top:    int(w.y),
				Right:  int(w.x + w.w),
				Bottom: int(w.y + w.h),
			},
			Focused:   w.focused != 0,
			Minimized: false,
		})
	}
	return out, nil
}

func (d *DarwinDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	wins, err := d.ListWindows(ctx)
	if err != nil {
		return protocol.WindowInfoDto{}, err
	}
	match, ok := matchWindow(wins, p)
	if !ok {
		return protocol.WindowInfoDto{}, fmt.Errorf("%w: matching window not found", protocol.CauseTargetNotFound)
	}

	var cTitle *C.char
	if p.Title != "" {
		cTitle = C.CString(p.Title)
		defer C.free(unsafe.Pointer(cTitle))
	}
	if C.omni_darwin_focus_window_ax(C.int(match.PID), cTitle) != 0 {
		match.Focused = true
		return match, nil
	}

	if match.PID > 0 {
		script := fmt.Sprintf(`tell application "System Events" to set frontmost of first process whose unix id is %d to true`, match.PID)
		if err := exec.CommandContext(ctx, "osascript", "-e", script).Run(); err == nil {
			match.Focused = true
			return match, nil
		}
	}
	if match.AppName != "" {
		if err := exec.CommandContext(ctx, "open", "-a", match.AppName).Run(); err == nil {
			match.Focused = true
			return match, nil
		}
	}
	return protocol.WindowInfoDto{}, errors.New("unable to focus macOS window (grant Accessibility permission)")
}

func (d *DarwinDriver) GetClipboard(ctx context.Context) (string, error) {
	return macOSGetClipboard(ctx)
}

func (d *DarwinDriver) SetClipboard(ctx context.Context, text string) error {
	return macOSSetClipboard(ctx, text)
}

func (d *DarwinDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	if durationSec < 1 {
		durationSec = 1
	}
	if durationSec > 60 {
		durationSec = 60
	}
	if source == "mic" {
		var pcmPtr *C.uchar
		var pcmLen C.int
		if C.omni_darwin_record_mic_pcm16(C.int(durationSec), &pcmPtr, &pcmLen) != 0 && pcmPtr != nil && pcmLen > 0 {
			defer C.omni_darwin_free_bytes(pcmPtr)
			pcm := C.GoBytes(unsafe.Pointer(pcmPtr), pcmLen)
			wav, mono := pcm16ToWav44100(pcm, 44100, 1)
			return makeAudioResult("mic", durationSec, wav, mono), nil
		}
	}
	return macOSRecordCliAudio(ctx, durationSec, source)
}

func (d *DarwinDriver) RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error) {
	return runPosixShell(ctx, p, "zsh")
}

var (
	darwinHotkeyMu       sync.Mutex
	darwinHotkeyOnPause  func()
	darwinHotkeyOnDiscon func()
)

//export omniDarwinOnHotkey
func omniDarwinOnHotkey(id C.int) {
	darwinHotkeyMu.Lock()
	onPause := darwinHotkeyOnPause
	onDisc := darwinHotkeyOnDiscon
	darwinHotkeyMu.Unlock()

	if id == 1 && onPause != nil {
		go onPause()
	} else if id == 2 && onDisc != nil {
		go onDisc()
	}
}

func StartGlobalHotkeyMonitor(ctx context.Context, onTogglePause func(), onDisconnect func()) {
	darwinHotkeyMu.Lock()
	darwinHotkeyOnPause = onTogglePause
	darwinHotkeyOnDiscon = onDisconnect
	darwinHotkeyMu.Unlock()

	go func() {
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()

		done := make(chan struct{})
		go func() {
			select {
			case <-ctx.Done():
				C.omni_darwin_stop_hotkey_monitor()
			case <-done:
			}
		}()

		_ = C.omni_darwin_run_hotkey_monitor()
		close(done)
	}()
}
