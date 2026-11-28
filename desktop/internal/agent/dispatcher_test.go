package agent

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/auth"
	"github.com/Codeleafly/OmniPilot/desktop/internal/files"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
	"github.com/Codeleafly/OmniPilot/desktop/internal/safety"
)

type mockSender struct {
	ok      bool
	errDto  *protocol.CmdErrorDto
	data    any
	binKind string
	binData []byte
}

func (m *mockSender) SendCommandResponse(id string, ok bool, data any, cmdErr *protocol.CmdErrorDto) error {
	m.ok = ok
	m.data = data
	m.errDto = cmdErr
	return nil
}

func (m *mockSender) SendBinaryPayload(id, kind, mime string, data []byte, sha256Hex string) (int, error) {
	m.binKind = kind
	m.binData = data
	return 1, nil
}

type mockDriver struct {
	lastKey    string
	lastClick  protocol.ClickParams
	lastSwipe  protocol.SwipeParams
	typedCalls []protocol.TypeParams
	tapCount   int
	blockTapFn func(ctx context.Context) error
	focusErr   error
	clipErr    error
}

func (m *mockDriver) Platform() string      { return "windows" }
func (m *mockDriver) OsVersion() string     { return "Windows 11" }
func (m *mockDriver) Capabilities() []string { return []string{"screenshot", "mouse", "keyboard", "shell"} }
func (m *mockDriver) Permissions(shellAllowed bool) protocol.PermissionsState {
	return protocol.PermissionsState{Accessibility: true, Storage: true, ShellAllowed: shellAllowed}
}
func (m *mockDriver) GetScreenInfo() (protocol.ScreenInfo, error) {
	return protocol.ScreenInfo{Width: 1920, Height: 1080, DensityDpi: 96}, nil
}
func (m *mockDriver) ActiveWindowTitle() string { return "MockWindow" }
func (m *mockDriver) CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error) {
	return protocol.CapturedScreen{PngBytes: []byte("png"), Method: "desktop"}, nil
}
func (m *mockDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	return nil, "MockWindow", nil
}
func (m *mockDriver) Tap(ctx context.Context, p protocol.TapParams) error {
	m.tapCount++
	if m.blockTapFn != nil {
		return m.blockTapFn(ctx)
	}
	return nil
}
func (m *mockDriver) Click(ctx context.Context, p protocol.ClickParams) error { m.lastClick = p; return nil }
func (m *mockDriver) Move(ctx context.Context, p protocol.MoveParams) error   { return nil }
func (m *mockDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error { return nil }
func (m *mockDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error { m.lastSwipe = p; return nil }
func (m *mockDriver) Pinch(ctx context.Context, p protocol.PinchParams) error   { return nil }
func (m *mockDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error { return nil }
func (m *mockDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error { return nil }
func (m *mockDriver) Rotate(ctx context.Context, p protocol.RotateParams) error { return nil }
func (m *mockDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error { return nil }
func (m *mockDriver) Gesture(ctx context.Context, p protocol.GestureParams) error { return nil }
func (m *mockDriver) TypeText(ctx context.Context, p protocol.TypeParams) error {
	m.typedCalls = append(m.typedCalls, p)
	return nil
}
func (m *mockDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error  { m.lastKey = p.Key; return nil }
func (m *mockDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) { return p.App, nil }
func (m *mockDriver) OpenURL(ctx context.Context, url string) error             { return nil }
func (m *mockDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) { return nil, nil }
func (m *mockDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	if m.focusErr != nil {
		return protocol.WindowInfoDto{}, m.focusErr
	}
	return protocol.WindowInfoDto{Title: "Mock"}, nil
}
func (m *mockDriver) GetClipboard(ctx context.Context) (string, error) {
	if m.clipErr != nil {
		return "", m.clipErr
	}
	return "clip", nil
}
func (m *mockDriver) SetClipboard(ctx context.Context, text string) error { return nil }
func (m *mockDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	return protocol.AudioCaptureResult{WavBytes: []byte("RIFF"), DurationSec: durationSec, Source: source, SampleRate: 44100, Channels: 1}, nil
}
func (m *mockDriver) RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error) {
	return protocol.ShellResult{ExitCode: 0, Stdout: "ok"}, nil
}

func TestDispatcherSafetyPauseShellAndRouting(t *testing.T) {
	fb, err := files.NewBridge(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	gate := safety.NewGate(true, false)
	gate.SetPromptFunc(func(ctx context.Context, title, desc string) bool { return true })
	drv := &mockDriver{}
	disp := &Dispatcher{Driver: drv, Gate: gate, Files: fb, DeviceName: "TestPC"}

	// Shell disabled by default
	s1 := &mockSender{}
	disp.Handle(context.Background(), s1, "1", "shell", json.RawMessage(`{"command":"whoami"}`), nil)
	if s1.ok || s1.errDto == nil || s1.errDto.Code != protocol.ErrUserDenied {
		t.Fatalf("expected ERR_USER_DENIED when shell disabled, got ok=%v err=%+v", s1.ok, s1.errDto)
	}

	// Enable shell -> runs cleanly
	gate.SetAllowShell(true)
	s2 := &mockSender{}
	disp.Handle(context.Background(), s2, "2", "shell", json.RawMessage(`{"command":"whoami"}`), nil)
	if !s2.ok {
		t.Fatalf("expected shell success, got err=%+v", s2.errDto)
	}

	// Key combo & click dispatch
	s3 := &mockSender{}
	disp.Handle(context.Background(), s3, "3", "key", json.RawMessage(`{"key":"ctrl+w"}`), nil)
	if !s3.ok || drv.lastKey != "CTRL+W" {
		t.Fatalf("expected CTRL+W, got ok=%v key=%q", s3.ok, drv.lastKey)
	}

	// Pause blocks commands except device_info
	gate.SetPaused(true)
	s4 := &mockSender{}
	disp.Handle(context.Background(), s4, "4", "click", json.RawMessage(`{"x":10,"y":20}`), nil)
	if s4.ok || s4.errDto.Code != protocol.ErrPausedByUser {
		t.Fatalf("expected pause block, got ok=%v err=%+v", s4.ok, s4.errDto)
	}
	s5 := &mockSender{}
	disp.Handle(context.Background(), s5, "5", "device_info", json.RawMessage(`{}`), nil)
	if !s5.ok {
		t.Fatalf("expected device_info while paused, got err=%+v", s5.errDto)
	}
	gate.SetPaused(false)

	// Error mapping & empty slice non-null JSON checks
	s6 := &mockSender{}
	disp.Handle(context.Background(), s6, "6", "nonexistent_cmd", json.RawMessage(`{}`), nil)
	if s6.ok || s6.errDto == nil || s6.errDto.Code != protocol.ErrUnknownCommand {
		t.Fatalf("expected ERR_UNKNOWN_COMMAND, got ok=%v err=%+v", s6.ok, s6.errDto)
	}

	s7 := &mockSender{}
	disp.Handle(context.Background(), s7, "7", "click", json.RawMessage(`{"x":-5,"y":10}`), nil)
	if s7.ok || s7.errDto == nil || s7.errDto.Code != protocol.ErrInvalidPayload {
		t.Fatalf("expected ERR_INVALID_PAYLOAD, got ok=%v err=%+v", s7.ok, s7.errDto)
	}

	drv.focusErr = fmt.Errorf("%w: no match", protocol.CauseTargetNotFound)
	s8 := &mockSender{}
	disp.Handle(context.Background(), s8, "8", "windows", json.RawMessage(`{"action":"focus","title":"Missing"}`), nil)
	if s8.ok || s8.errDto == nil || s8.errDto.Code != protocol.ErrTargetNotFound {
		t.Fatalf("expected ERR_TARGET_NOT_FOUND, got ok=%v err=%+v", s8.ok, s8.errDto)
	}

	drv.clipErr = errors.New("clipboard locked")
	s9 := &mockSender{}
	disp.Handle(context.Background(), s9, "9", "clipboard", json.RawMessage(`{"action":"get"}`), nil)
	if s9.ok || s9.errDto == nil || s9.errDto.Code != protocol.ErrInternal {
		t.Fatalf("expected ERR_INTERNAL, got ok=%v err=%+v", s9.ok, s9.errDto)
	}

	s10 := &mockSender{}
	disp.Handle(context.Background(), s10, "10", "windows", json.RawMessage(`{"action":"list"}`), nil)
	if !s10.ok {
		t.Fatalf("windows list failed: %+v", s10.errDto)
	}
	rawWin, _ := json.Marshal(s10.data)
	if !strings.Contains(string(rawWin), `"windows":[]`) {
		t.Fatalf("expected empty non-null windows slice, got %s", rawWin)
	}

	payload := []byte("hello-omnipilot")
	upperSha := strings.ToUpper(auth.Sha256Hex(payload))
	s11 := &mockSender{}
	disp.Handle(context.Background(), s11, "11", "files.write", json.RawMessage(fmt.Sprintf(`{"path":"note.txt","sha256":%q}`, upperSha)), payload)
	if !s11.ok {
		t.Fatalf("expected case-insensitive sha256 match on files.write, got err=%+v", s11.errDto)
	}
}

func TestDispatcherComboTypeRepeatSwipeHoldAndMidPause(t *testing.T) {
	fb, err := files.NewBridge(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	gate := safety.NewGate(false, false)
	drv := &mockDriver{}
	disp := &Dispatcher{Driver: drv, Gate: gate, Files: fb, DeviceName: "TestPC"}

	s1 := &mockSender{}
	disp.Handle(context.Background(), s1, "c1", "combo", json.RawMessage(`{"steps":[{"type":"tap","x":50,"y":60},{"type":"type","text":"gg","human":true,"submit":true},{"type":"key","key":"ctrl+w"}],"repeat":3}`), nil)
	if !s1.ok {
		t.Fatalf("combo steps with type+repeat failed: %+v", s1.errDto)
	}
	if len(drv.typedCalls) != 3 || !drv.typedCalls[0].Human || !drv.typedCalls[0].Submit || drv.tapCount != 3 || drv.lastKey != "CTRL+W" {
		t.Fatalf("unexpected combo step execution: typed=%+v tapCount=%d lastKey=%q", drv.typedCalls, drv.tapCount, drv.lastKey)
	}
	mRes, _ := json.Marshal(s1.data)
	if !strings.Contains(string(mRes), `"completedSteps":9`) || !strings.Contains(string(mRes), `"repeat":3`) {
		t.Fatalf("expected completedSteps=9 and repeat=3, got %s", mRes)
	}

	drv.tapCount = 0
	s2 := &mockSender{}
	disp.Handle(context.Background(), s2, "c2", "combo", json.RawMessage(`{"x":10,"y":20,"count":2,"intervalMs":1,"repeat":2}`), nil)
	if !s2.ok || drv.tapCount != 4 {
		t.Fatalf("expected burst 2x2=4 taps, got ok=%v tapCount=%d err=%+v", s2.ok, drv.tapCount, s2.errDto)
	}

	s3 := &mockSender{}
	disp.Handle(context.Background(), s3, "c3", "swipe", json.RawMessage(`{"x1":10,"y1":20,"x2":100,"y2":200,"durationMs":250,"holdStartMs":150,"holdEndMs":100,"human":true}`), nil)
	if !s3.ok || drv.lastSwipe.HoldStartMs != 150 || drv.lastSwipe.HoldEndMs != 100 || !drv.lastSwipe.Human {
		t.Fatalf("expected swipe hold params passed to driver, got %+v ok=%v err=%+v", drv.lastSwipe, s3.ok, s3.errDto)
	}

	// Verify mid-command pause cancels command ctx immediately and maps to ERR_PAUSED_BY_USER.
	started := make(chan struct{})
	drv.blockTapFn = func(ctx context.Context) error {
		close(started)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(2 * time.Second):
			return nil
		}
	}
	s4 := &mockSender{}
	done := make(chan struct{})
	go func() {
		disp.Handle(context.Background(), s4, "c4", "tap", json.RawMessage(`{"x":10,"y":20}`), nil)
		close(done)
	}()
	<-started
	gate.SetPaused(true)
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("expected mid-command pause to abort Handle quickly")
	}
	if s4.ok || s4.errDto == nil || s4.errDto.Code != protocol.ErrPausedByUser {
		t.Fatalf("expected ERR_PAUSED_BY_USER on mid-command pause, got ok=%v err=%+v", s4.ok, s4.errDto)
	}
}
