//go:build !windows && !linux && !darwin

package platform

import (
	"context"
	"errors"
	"runtime"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

var errDriverNotImplemented = errors.New("platform driver not implemented for host OS: " + runtime.GOOS)

type StubDriver struct{}

func NewDriver() Driver { return &StubDriver{} }

func (s *StubDriver) Platform() string      { return runtime.GOOS }
func (s *StubDriver) OsVersion() string     { return runtime.GOOS + "/" + runtime.GOARCH }
func (s *StubDriver) Capabilities() []string { return []string{"files"} }
func (s *StubDriver) Permissions(shellAllowed bool) protocol.PermissionsState {
	return protocol.PermissionsState{Storage: true, ShellAllowed: shellAllowed}
}
func (s *StubDriver) GetScreenInfo() (protocol.ScreenInfo, error) {
	return protocol.ScreenInfo{}, errDriverNotImplemented
}
func (s *StubDriver) ActiveWindowTitle() string { return "" }
func (s *StubDriver) CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error) {
	return protocol.CapturedScreen{}, errDriverNotImplemented
}
func (s *StubDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	return nil, "", errDriverNotImplemented
}
func (s *StubDriver) Tap(ctx context.Context, p protocol.TapParams) error          { return errDriverNotImplemented }
func (s *StubDriver) Click(ctx context.Context, p protocol.ClickParams) error      { return errDriverNotImplemented }
func (s *StubDriver) Move(ctx context.Context, p protocol.MoveParams) error        { return errDriverNotImplemented }
func (s *StubDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error    { return errDriverNotImplemented }
func (s *StubDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error      { return errDriverNotImplemented }
func (s *StubDriver) Pinch(ctx context.Context, p protocol.PinchParams) error      { return errDriverNotImplemented }
func (s *StubDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error { return errDriverNotImplemented }
func (s *StubDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error {
	return errDriverNotImplemented
}
func (s *StubDriver) Rotate(ctx context.Context, p protocol.RotateParams) error     { return errDriverNotImplemented }
func (s *StubDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error { return errDriverNotImplemented }
func (s *StubDriver) Gesture(ctx context.Context, p protocol.GestureParams) error   { return errDriverNotImplemented }
func (s *StubDriver) TypeText(ctx context.Context, p protocol.TypeParams) error     { return errDriverNotImplemented }
func (s *StubDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error      { return errDriverNotImplemented }
func (s *StubDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) {
	return "", errDriverNotImplemented
}
func (s *StubDriver) OpenURL(ctx context.Context, url string) error { return errDriverNotImplemented }
func (s *StubDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) {
	return nil, errDriverNotImplemented
}
func (s *StubDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	return protocol.WindowInfoDto{}, errDriverNotImplemented
}
func (s *StubDriver) GetClipboard(ctx context.Context) (string, error) { return "", errDriverNotImplemented }
func (s *StubDriver) SetClipboard(ctx context.Context, text string) error {
	return errDriverNotImplemented
}
func (s *StubDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	return protocol.AudioCaptureResult{}, errDriverNotImplemented
}
func (s *StubDriver) RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error) {
	return protocol.ShellResult{}, errDriverNotImplemented
}

func ShowConfirmDialog(ctx context.Context, title, description string) bool {
	return false
}

func StartGlobalHotkeyMonitor(ctx context.Context, onTogglePause func(), onDisconnect func()) {}
