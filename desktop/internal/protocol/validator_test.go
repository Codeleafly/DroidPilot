package protocol

import (
	"encoding/json"
	"errors"
	"testing"
)

func TestParseKeyCombo(t *testing.T) {
	toks, canon, err := ParseKeyCombo("ctrl+shift+w")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if canon != "CTRL+SHIFT+W" || len(toks) != 3 {
		t.Fatalf("got %q (%v)", canon, toks)
	}

	toks2, canon2, err := ParseKeyCombo("cmd+space")
	if err != nil || canon2 != "META+SPACE" || toks2[0] != "META" {
		t.Fatalf("unexpected cmd+space parse: %v %q %v", err, canon2, toks2)
	}

	for _, bad := range []string{"", "ALT_F4", "CTRL+", "CTRL+A+B"} {
		if _, _, err := ParseKeyCombo(bad); err == nil {
			t.Fatalf("expected error for %q", bad)
		}
	}
}

func TestParseDesktopCommands(t *testing.T) {
	click, err := ParseClick(json.RawMessage(`{"x":100,"y":200,"button":"right","clicks":2}`))
	if err != nil || click.Button != "right" || click.Clicks != 2 {
		t.Fatalf("unexpected click parse: %+v err=%v", click, err)
	}
	if _, err := ParseClick(json.RawMessage(`{"x":-1,"y":10}`)); err == nil {
		t.Fatal("expected negative x failure")
	}
	if _, err := ParseScroll(json.RawMessage(`{"direction":"down","amount":5}`)); err != nil {
		t.Fatalf("unexpected scroll failure: %v", err)
	}
	if _, err := ParseWindows(json.RawMessage(`{"action":"focus"}`)); err == nil {
		t.Fatal("expected focus without target failure")
	}
	if _, err := ParseShell(json.RawMessage(`{"command":"echo hi"}`)); err != nil {
		t.Fatalf("unexpected shell parse failure: %v", err)
	}
	if _, err := ParseMove(json.RawMessage(`{"x":10,"waypoints":[[10,20]]}`)); err == nil || !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected move conflict error with CauseInvalidPayload, got %v", err)
	}
}

func TestParseAdvancedInputs(t *testing.T) {
	if _, err := ParsePinch(json.RawMessage(`{"scale":1.5}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected pinch missing coords error, got %v", err)
	}
	if _, err := ParseMultiTap(json.RawMessage(`{"points":[[10,20],[30,40]],"staggerMs":5000,"durationMs":56000}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected multi_tap span overflow error, got %v", err)
	}
	if _, err := ParseTwoFingerSwipe(json.RawMessage(`{"x1":10,"y1":20,"x2":30,"y2":40,"jitter":250}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected two_finger_swipe jitter error, got %v", err)
	}
	if _, err := ParseRotate(json.RawMessage(`{"x":100,"y":100,"angle":90,"startAngle":9999}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected rotate startAngle range error, got %v", err)
	}

	joy, err := ParseJoystick(json.RawMessage(`{"x":100,"y":200,"angle":45,"distance":50,"buttons":[{"x":300,"y":400,"atMs":100}]}`))
	if err != nil {
		t.Fatalf("unexpected joystick parse failure: %v", err)
	}
	if len(joy.Buttons) != 1 || joy.Buttons[0].DurationMs != 50 {
		t.Fatalf("expected default button durationMs=50, got %+v", joy.Buttons)
	}
	if _, err := ParseJoystick(json.RawMessage(`{"x":100,"y":200,"angle":45,"distance":50,"buttons":[{"x":300,"y":400,"atMs":600,"durationMs":100}]}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected button overflow error, got %v", err)
	}

	if _, err := ParseGesture(json.RawMessage(`{"strokes":[{"points":[[1,2],[3,4]],"willContinue":true}]}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected non-segment willContinue error, got %v", err)
	}
	g, err := ParseGesture(json.RawMessage(`{"segments":[{"strokes":[{"id":"s1","points":[[0,0],[10,10]],"willContinue":true}]},{"strokes":[{"continuesFrom":"s1","points":[[10,10],[20,20]]}]}]}`))
	if err != nil {
		t.Fatalf("unexpected valid segmented gesture failure: %v", err)
	}
	if g.Segments[0].Strokes[0].DurationMs != 300 || g.Segments[1].Strokes[0].DurationMs != 300 {
		t.Fatalf("expected default durationMs=300 on gesture strokes, got %+v", g.Segments)
	}
	if _, err := ParseGesture(json.RawMessage(`{"segments":[{"strokes":[{"id":"s1","points":[[0,0],[10,10]],"willContinue":true}]},{"strokes":[{"points":[[10,10],[20,20]]}]}]}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected uncontinued named stroke error, got %v", err)
	}

	if _, err := ParseCombo(json.RawMessage(`{"steps":[{"type":"tap","x":10,"y":20},{"type":"wait"}]}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected upfront combo step wait missing durationMs error, got %v", err)
	}
	if _, err := ParseCombo(json.RawMessage(`{"x":10,"y":20,"count":50,"durationMs":1000,"intervalMs":500}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected combo burst duration overflow error, got %v", err)
	}

	sw, err := ParseSwipe(json.RawMessage(`{"x1":10,"y1":20,"x2":200,"y2":300,"durationMs":300,"holdStartMs":150,"holdEndMs":100,"human":true}`))
	if err != nil || sw.HoldStartMs != 150 || sw.HoldEndMs != 100 || !sw.Human {
		t.Fatalf("unexpected swipe hold parse: %+v err=%v", sw, err)
	}
	if _, err := ParseSwipe(json.RawMessage(`{"x1":10,"y1":20,"x2":200,"y2":300,"durationMs":20000,"holdStartMs":25000,"holdEndMs":20000}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected swipe hold sum overflow error, got %v", err)
	}

	pi, err := ParsePinch(json.RawMessage(`{"x":200,"y":300,"scale":1.5,"human":true}`))
	if err != nil || !pi.Human {
		t.Fatalf("expected pinch human=true, got %+v err=%v", pi, err)
	}

	ty, err := ParseType(json.RawMessage(`{"text":"hello","human":true}`))
	if err != nil || !ty.Human || ty.Mode != "auto" {
		t.Fatalf("expected type human=true auto mode, got %+v err=%v", ty, err)
	}

	cmb, err := ParseCombo(json.RawMessage(`{"steps":[{"type":"tap","x":10,"y":20},{"type":"type","text":"hi","human":true,"submit":true},{"type":"wait","durationMs":100}],"repeat":3}`))
	if err != nil || cmb.Repeat == nil || *cmb.Repeat != 3 || len(cmb.Steps) != 3 {
		t.Fatalf("unexpected combo type/repeat parse: %+v err=%v", cmb, err)
	}
	if _, err := ParseCombo(json.RawMessage(`{"steps":[{"type":"wait","durationMs":100}],"repeat":21}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected combo repeat > 20 error, got %v", err)
	}
	if _, err := ParseCombo(json.RawMessage(`{"steps":[{"type":"wait","durationMs":20000}],"repeat":4}`)); !errors.Is(err, CauseInvalidPayload) {
		t.Fatalf("expected combo repeated duration overflow error, got %v", err)
	}
}
