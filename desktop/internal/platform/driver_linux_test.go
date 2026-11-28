//go:build linux

package platform

import (
	"context"
	"encoding/binary"
	"testing"

	"github.com/Codeleafly/OmniPilot/desktop/internal/human"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func TestLinuxKeyMappings(t *testing.T) {
	required := []string{
		"CTRL", "LCTRL", "RCTRL", "ALT", "LALT", "RALT", "SHIFT", "LSHIFT", "RSHIFT",
		"META", "LWIN", "RWIN", "A", "W", "Z", "0", "9",
		"F1", "F12", "F24", "NUMPAD_0", "NUMPAD_ENTER", "NUMPAD_ADD",
		"ENTER", "TAB", "ESCAPE", "SPACE", "BACKSPACE", "DELETE", "INSERT",
		"HOME", "END", "PAGE_UP", "PAGE_DOWN", "UP", "DOWN", "LEFT", "RIGHT",
		"PRINT_SCREEN", "CAPS_LOCK", "MINUS", "EQUALS", "LEFT_BRACKET", "SLASH",
		"VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE", "MEDIA_PLAY_PAUSE",
	}
	for _, tok := range required {
		sym, ok := linuxX11KeySym(tok)
		if !ok || sym == "" {
			t.Fatalf("missing X11 keysym mapping for %q", tok)
		}
		code, ok := linuxEvdevCode(tok)
		if !ok || code <= 0 {
			t.Fatalf("missing evdev keycode mapping for %q", tok)
		}
	}

	if sym, ok := linuxX11KeySym("W"); !ok || sym != "w" {
		t.Fatalf("expected lowercase xdotool keysym 'w' for W, got %q", sym)
	}
	if mod, ok := linuxWtypeModifier("META"); !ok || mod != "logo" {
		t.Fatalf("expected wtype modifier 'logo' for META, got %q", mod)
	}
}

func TestLinuxScreenAndMouseParsers(t *testing.T) {
	xrandrOut := `Screen 0: minimum 320 x 200, current 3840 x 1080, maximum 16384 x 16384
DP-1 connected primary 2560x1440+0+0 (normal left inverted right x axis y axis) 597mm x 336mm
   2560x1440     59.95*+
HDMI-1 connected 1920x1080+2560+0 (normal) 527mm x 296mm`
	sc, ok := parseXrandrOutput(xrandrOut)
	if !ok || sc.Width != 2560 || sc.Height != 1440 || sc.DensityDpi < 100 {
		t.Fatalf("unexpected xrandr parse: ok=%v %+v", ok, sc)
	}

	xdpyOut := `screen #0:
  dimensions:    1920x1080 pixels (508x285 millimeters)
  resolution:    96x96 dots per inch`
	sc2, ok := parseXdpyinfoOutput(xdpyOut)
	if !ok || sc2.Width != 1920 || sc2.Height != 1080 || sc2.DensityDpi != 96 {
		t.Fatalf("unexpected xdpyinfo parse: ok=%v %+v", ok, sc2)
	}

	wlrOut := `eDP-1 "Sharp"
  Modes:
    1920x1200 px, 60.000000 Hz (preferred, current)`
	sc3, ok := parseWlrRandrOutput(wlrOut)
	if !ok || sc3.Width != 1920 || sc3.Height != 1200 {
		t.Fatalf("unexpected wlr-randr parse: ok=%v %+v", ok, sc3)
	}

	pos, ok := parseXdotoolMouseLocation("X=420\nY=715\nSCREEN=0\nWINDOW=12345\n")
	if !ok || pos.X != 420 || pos.Y != 715 {
		t.Fatalf("unexpected mouse location parse: ok=%v %+v", ok, pos)
	}

	if got := parseOSRelease("NAME=\"Ubuntu\"\nVERSION_ID=\"24.04\"\nPRETTY_NAME=\"Ubuntu 24.04 LTS\"\n"); got != "Ubuntu 24.04 LTS" {
		t.Fatalf("unexpected os-release parse: %q", got)
	}
}

func TestLinuxWindowAndUiTreeParsers(t *testing.T) {
	wmctrlOut := `0x03800003  0 1422   100  120  1280 720  host Mozilla Firefox — OmniPilot
0x04200007  0 2180   200  200  800  600  host Terminal`
	wins := parseWmctrlList(wmctrlOut, "0x3800003", map[string]bool{"0x4200007": true})
	if len(wins) != 2 {
		t.Fatalf("expected 2 windows, got %d", len(wins))
	}
	if !wins[0].Focused || wins[0].PID != 1422 || wins[0].Title != "Mozilla Firefox — OmniPilot" {
		t.Fatalf("unexpected first window: %+v", wins[0])
	}
	if wins[0].Bounds.Right != 1380 || wins[0].Bounds.Bottom != 840 {
		t.Fatalf("unexpected window bounds: %+v", wins[0].Bounds)
	}
	if !wins[1].Minimized || wins[1].Focused {
		t.Fatalf("unexpected second window flags: %+v", wins[1])
	}

	matched, ok := matchWindow(wins, protocol.WindowsParams{Action: "focus", Title: "terminal"})
	if !ok || matched.PID != 2180 {
		t.Fatalf("expected matchWindow to find Terminal, got ok=%v %+v", ok, matched)
	}

	xwinOut := `  Root window id: 0x1a0 (the root window) (has no name)
     2 children:
     0x1a00003 "Editor": ("code" "Code")  1200x800+10+20  +10+20
        0x1a00010 (has no name): ("panel" "Panel")  200x40+0+0  +10+20
        0x1a00011 "Run Button": ("button" "Button")  100x32+50+100  +60+120`
	elems := parseXwininfoTree(xwinOut, false)
	if len(elems) != 2 {
		t.Fatalf("expected 2 named xwininfo elements, got %d (%+v)", len(elems), elems)
	}
	if elems[1].Text != "Run Button" || elems[1].Center.X != 110 || elems[1].Center.Y != 136 {
		t.Fatalf("unexpected xwininfo element: %+v", elems[1])
	}
	if all := parseXwininfoTree(xwinOut, true); len(all) != 3 {
		t.Fatalf("expected 3 elements with includeAll=true, got %d", len(all))
	}

	refs := parseGdbusAtspiChildren(`([(':1.22', objectpath '/org/a11y/atspi/accessible/10'), (':1.22', '/org/a11y/atspi/accessible/11')],)`)
	if len(refs) != 2 || refs[0].Dest != ":1.22" || refs[1].Path != "/org/a11y/atspi/accessible/11" {
		t.Fatalf("unexpected gdbus children parse: %+v", refs)
	}
	if s := parseGdbusStringResult(`('Save \'File\'',)`); s != "Save 'File'" {
		t.Fatalf("unexpected gdbus string parse: %q", s)
	}
	if b, ok := parseGdbusExtents(`((100, 200, 80, 30),)`); !ok || b.Left != 100 || b.Right != 180 || b.Bottom != 230 {
		t.Fatalf("unexpected gdbus extents parse: ok=%v %+v", ok, b)
	}
	if m := parseGdbusStateMask(`([uint32 16777472, 0],)`); m != 16777472 {
		t.Fatalf("unexpected gdbus state mask: %d", m)
	}

	swayJSON := []byte(`{"id":1,"type":"root","nodes":[{"id":2,"type":"output","nodes":[{"id":3,"type":"con","name":"SplitContainer","focused":true,"visible":true,"rect":{"x":0,"y":0,"width":1920,"height":1080},"nodes":[{"id":4,"type":"con","name":"Firefox","app_id":"firefox","pid":99,"focused":true,"visible":true,"rect":{"x":0,"y":0,"width":1920,"height":1080}}]}]}]}`)
	sElems, sWins, active := parseSwayTree(swayJSON, false)
	if active != "Firefox" || len(sElems) != 1 || len(sWins) != 1 || sWins[0].AppName != "firefox" {
		t.Fatalf("unexpected sway tree parse: active=%q elems=%+v wins=%+v", active, sElems, sWins)
	}

	yArgs := ydotoolScrollArgs(2, -3)
	if len(yArgs) != 6 || yArgs[0] != "mousemove" || yArgs[1] != "-w" || yArgs[2] != "-x" || yArgs[3] != "2" || yArgs[4] != "-y" || yArgs[5] != "3" {
		t.Fatalf("unexpected ydotool scroll args: %v", yArgs)
	}

	pactlSources := "1\talsa_input.pci.mono\tpipewire\ts16le\n2\talsa_output.pci.analog-stereo.monitor\tpipewire\ts16le\n"
	if mon := parsePactlMonitor(pactlSources, "alsa_output.pci.analog-stereo"); mon != "alsa_output.pci.analog-stereo.monitor" {
		t.Fatalf("unexpected pactl monitor: %q", mon)
	}
}

func TestUnixWavNormalizerAndShell(t *testing.T) {
	// Build a 48kHz stereo 16-bit WAV and verify normalization to 44.1kHz mono 16-bit
	const srcRate = 48000
	const chans = 2
	const frames = 480
	pcm := make([]byte, frames*chans*2)
	for i := 0; i < frames; i++ {
		binary.LittleEndian.PutUint16(pcm[i*4:i*4+2], uint16(int16(1000)))
		binary.LittleEndian.PutUint16(pcm[i*4+2:i*4+4], uint16(int16(3000)))
	}
	srcWav := append(human.BuildWavHeader(len(pcm), srcRate, chans, 16), pcm...)
	outWav, outPcm, err := normalizeWavTo44100Mono16(srcWav)
	if err != nil {
		t.Fatalf("normalizeWavTo44100Mono16 failed: %v", err)
	}
	if string(outWav[:4]) != "RIFF" || binary.LittleEndian.Uint32(outWav[24:28]) != 44100 || binary.LittleEndian.Uint16(outWav[22:24]) != 1 {
		t.Fatalf("unexpected normalized wav header")
	}
	if human.IsPcm16Silent(outPcm) {
		t.Fatal("expected normalized audio to be non-silent")
	}

	drv := NewDriver()
	res, err := drv.RunShell(context.Background(), protocol.ShellParams{Command: "echo hello-linux", TimeoutMs: 5000})
	if err != nil {
		t.Fatalf("RunShell failed: %v", err)
	}
	if res.ExitCode != 0 || res.Stdout != "hello-linux\n" {
		t.Fatalf("unexpected shell result: %+v", res)
	}
}
