package platform

import (
	"context"
	"fmt"
	"strconv"
	"strings"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

type Driver interface {
	Platform() string
	OsVersion() string
	Capabilities() []string
	Permissions(shellAllowed bool) protocol.PermissionsState

	GetScreenInfo() (protocol.ScreenInfo, error)
	ActiveWindowTitle() string
	CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error)
	DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error)

	Tap(ctx context.Context, p protocol.TapParams) error
	Click(ctx context.Context, p protocol.ClickParams) error
	Move(ctx context.Context, p protocol.MoveParams) error
	Scroll(ctx context.Context, p protocol.ScrollParams) error
	Swipe(ctx context.Context, p protocol.SwipeParams) error
	Pinch(ctx context.Context, p protocol.PinchParams) error
	MultiTap(ctx context.Context, p protocol.MultiTapParams) error
	TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error
	Rotate(ctx context.Context, p protocol.RotateParams) error
	Joystick(ctx context.Context, p protocol.JoystickParams) error
	Gesture(ctx context.Context, p protocol.GestureParams) error

	TypeText(ctx context.Context, p protocol.TypeParams) error
	KeyCombo(ctx context.Context, p protocol.KeyParams) error

	Launch(ctx context.Context, p protocol.LaunchParams) (string, error)
	OpenURL(ctx context.Context, url string) error
	ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error)
	FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error)

	GetClipboard(ctx context.Context) (string, error)
	SetClipboard(ctx context.Context, text string) error

	RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error)
	RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error)
}

func normalizeWindowID(id string) string {
	s := strings.ToLower(strings.TrimSpace(id))
	if strings.HasPrefix(s, "0x") {
		if v, err := strconv.ParseUint(s[2:], 16, 64); err == nil {
			return fmt.Sprintf("0x%x", v)
		}
	} else if v, err := strconv.ParseUint(s, 10, 64); err == nil {
		return fmt.Sprintf("0x%x", v)
	}
	return s
}

func matchWindow(wins []protocol.WindowInfoDto, p protocol.WindowsParams) (protocol.WindowInfoDto, bool) {
	wantID := strings.TrimSpace(p.ID)
	wantNormID := normalizeWindowID(wantID)
	wantTitle := strings.ToLower(strings.TrimSpace(p.Title))

	for _, w := range wins {
		if wantID != "" && (strings.EqualFold(strings.TrimSpace(w.ID), wantID) || normalizeWindowID(w.ID) == wantNormID) {
			return w, true
		}
		if p.PID > 0 && w.PID == p.PID {
			return w, true
		}
		if wantTitle != "" && strings.Contains(strings.ToLower(w.Title), wantTitle) {
			return w, true
		}
	}
	if wantTitle != "" {
		for _, w := range wins {
			if w.AppName != "" && strings.Contains(strings.ToLower(w.AppName), wantTitle) {
				return w, true
			}
		}
	}
	return protocol.WindowInfoDto{}, false
}
