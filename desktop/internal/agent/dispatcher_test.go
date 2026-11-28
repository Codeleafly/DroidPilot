package agent

import (
	"context"
	"encoding/json"
	"testing"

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
	lastKey   string
	lastClick protocol.ClickParams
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
func (m *mockDriver) Tap(ctx context.Context, p protocol.TapParams) error       { return nil }
func (m *mockDriver) Click(ctx context.Context, p protocol.ClickParams) error   { m.lastClick = p; return nil }
func (m *mockDriver) Move(ctx context.Context, p protocol.MoveParams) error     { return nil }
func (m *mockDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error { return nil }
func (m *mockDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error   { return nil }
func (m *mockDriver) Pinch(ctx context.Context, p protocol.PinchParams) error   { return nil }
func (m *mockDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error { return nil }
func (m *mockDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error { return nil }
func (m *mockDriver) Rotate(ctx context.Context, p protocol.RotateParams) error { return nil }
func (m *mockDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error { return nil }
func (m *mockDriver) Gesture(ctx context.Context, p protocol.GestureParams) error { return nil }
func (m *mockDriver) TypeText(ctx context.Context, p protocol.TypeParams) error { return nil }
func (m *mockDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error  { m.lastKey = p.Key; return nil }
func (m *mockDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) { return p.App, nil }
func (m *mockDriver) OpenURL(ctx context.Context, url string) error             { return nil }
func (m *mockDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) { return nil, nil }
func (m *mockDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	return protocol.WindowInfoDto{Title: "Mock"}, nil
}
func (m *mockDriver) GetClipboard(ctx context.Context) (string, error) { return "clip", nil }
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
}
