//go:build darwin && !cgo

package platform

import (
	"context"
	"errors"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

var errDarwinRequiresCgo = errors.New("native macOS input/AX/window control requires a CGo-enabled darwin build")

type DarwinNoCgoDriver struct{}

func NewDriver() Driver { return &DarwinNoCgoDriver{} }

func (d *DarwinNoCgoDriver) Platform() string      { return "darwin" }
func (d *DarwinNoCgoDriver) OsVersion() string     { return macOSVersion() }
func (d *DarwinNoCgoDriver) Capabilities() []string { return desktopCapabilities() }
func (d *DarwinNoCgoDriver) Permissions(shellAllowed bool) protocol.PermissionsState {
	return protocol.PermissionsState{
		Accessibility:   false,
		MediaProjection: true,
		Storage:         true,
		AudioRecord:     true,
		Notification:    true,
		ShellAllowed:    shellAllowed,
	}
}

func (d *DarwinNoCgoDriver) GetScreenInfo() (protocol.ScreenInfo, error) {
	return protocol.ScreenInfo{}, errDarwinRequiresCgo
}

func (d *DarwinNoCgoDriver) ActiveWindowTitle() string { return "" }

func (d *DarwinNoCgoDriver) CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error) {
	return captureMacOSScreenshot(ctx, protocol.ScreenInfo{}, "")
}

func (d *DarwinNoCgoDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	return nil, "", errDarwinRequiresCgo
}

func (d *DarwinNoCgoDriver) Tap(ctx context.Context, p protocol.TapParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Click(ctx context.Context, p protocol.ClickParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Move(ctx context.Context, p protocol.MoveParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Pinch(ctx context.Context, p protocol.PinchParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Rotate(ctx context.Context, p protocol.RotateParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Gesture(ctx context.Context, p protocol.GestureParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) TypeText(ctx context.Context, p protocol.TypeParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error {
	return errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) {
	return macOSLaunch(ctx, p)
}
func (d *DarwinNoCgoDriver) OpenURL(ctx context.Context, url string) error {
	return macOSOpenURL(ctx, url)
}
func (d *DarwinNoCgoDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) {
	return nil, errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	return protocol.WindowInfoDto{}, errDarwinRequiresCgo
}
func (d *DarwinNoCgoDriver) GetClipboard(ctx context.Context) (string, error) {
	return macOSGetClipboard(ctx)
}
func (d *DarwinNoCgoDriver) SetClipboard(ctx context.Context, text string) error {
	return macOSSetClipboard(ctx, text)
}
func (d *DarwinNoCgoDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	return macOSRecordCliAudio(ctx, durationSec, source)
}
func (d *DarwinNoCgoDriver) RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error) {
	return runPosixShell(ctx, p, "zsh")
}

func StartGlobalHotkeyMonitor(ctx context.Context, onTogglePause func(), onDisconnect func()) {}
