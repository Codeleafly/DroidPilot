//go:build darwin

package platform

import (
	"testing"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func TestDarwinKeyMappings(t *testing.T) {
	required := []string{
		"CTRL", "LCTRL", "RCTRL", "ALT", "LALT", "RALT", "SHIFT", "LSHIFT", "RSHIFT",
		"META", "LWIN", "RWIN", "A", "W", "Z", "0", "9",
		"F1", "F12", "F20", "NUMPAD_0", "NUMPAD_ENTER", "NUMPAD_ADD",
		"ENTER", "TAB", "ESCAPE", "SPACE", "BACKSPACE", "DELETE", "INSERT",
		"HOME", "END", "PAGE_UP", "PAGE_DOWN", "UP", "DOWN", "LEFT", "RIGHT",
		"CAPS_LOCK", "MINUS", "EQUALS", "LEFT_BRACKET", "SLASH",
		"VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE",
	}
	for _, tok := range required {
		if _, _, ok := darwinKeyCode(tok); !ok {
			t.Fatalf("missing CGKeyCode mapping for %q", tok)
		}
	}

	code, mod, ok := darwinKeyCode("META")
	if !ok || code != 0x37 || mod != darwinModCommand {
		t.Fatalf("unexpected META mapping: code=0x%x mod=0x%x ok=%v", code, mod, ok)
	}
	codeW, modW, okW := darwinKeyCode("W")
	if !okW || codeW != 0x0D || modW != 0 {
		t.Fatalf("unexpected W mapping: code=0x%x mod=0x%x ok=%v", codeW, modW, okW)
	}
}

func TestDarwinHelpersAndParsers(t *testing.T) {
	sw := "ProductName:\t\tmacOS\nProductVersion:\t\t15.3.1\nBuildVersion:\t\t24D70\n"
	if ver := parseMacOSVersion(sw); ver != "macOS 15.3.1" {
		t.Fatalf("unexpected sw_vers parse: %q", ver)
	}

	script := buildMacOSConfirmScript(`Run "rm"`, "Line 1\nLine 2 \\ check")
	if script == "" || !isMacOSConfirmApproved("button returned:Allow") {
		t.Fatalf("unexpected confirm script or approval parse: %q", script)
	}
	if isMacOSConfirmApproved("button returned:Allow, gave up:true") {
		t.Fatal("timed-out confirm dialog should not be approved")
	}

	ffOut := `[AVFoundation indev @ 0x1] AVFoundation video devices:
[AVFoundation indev @ 0x1] [0] FaceTime HD Camera
[AVFoundation indev @ 0x1] AVFoundation audio devices:
[AVFoundation indev @ 0x1] [0] MacBook Pro Microphone
[AVFoundation indev @ 0x1] [1] BlackHole 2ch`
	if dev, ok := parseAvfoundationLoopbackDevice(ffOut); !ok || dev != ":1" {
		t.Fatalf("expected loopback device ':1', got ok=%v dev=%q", ok, dev)
	}

	wins := []protocol.WindowInfoDto{
		{ID: "101", PID: 500, Title: "Untitled", AppName: "TextEdit", Focused: true},
		{ID: "202", PID: 612, Title: "OmniPilot — Code", AppName: "Visual Studio Code"},
	}
	m, ok := matchWindow(wins, protocol.WindowsParams{Action: "focus", Title: "visual studio"})
	if !ok || m.PID != 612 {
		t.Fatalf("expected AppName fallback matchWindow, got ok=%v %+v", ok, m)
	}

	drv := NewDriver()
	if drv.Platform() != "macos" {
		t.Fatalf("expected macOS platform handshake string 'macos', got %q", drv.Platform())
	}
}
