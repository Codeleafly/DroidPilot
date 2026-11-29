//go:build linux

package platform

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"image/png"
	"math"
	"math/rand"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/human"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

type linuxDisplaySession int

const (
	linuxSessionNone linuxDisplaySession = iota
	linuxSessionX11
	linuxSessionWayland
)

type LinuxDriver struct {
	mu  sync.Mutex
	rng *rand.Rand
}

func NewDriver() Driver {
	return &LinuxDriver{
		rng: rand.New(rand.NewSource(time.Now().UnixNano())),
	}
}

func (d *LinuxDriver) Platform() string { return "linux" }

func (d *LinuxDriver) OsVersion() string {
	if data, err := os.ReadFile("/etc/os-release"); err == nil {
		if name := parseOSRelease(string(data)); name != "" {
			return name
		}
	}
	if out, err := exec.Command("uname", "-sr").Output(); err == nil {
		if s := strings.TrimSpace(string(out)); s != "" {
			return s
		}
	}
	return "Linux"
}

func parseOSRelease(raw string) string {
	var pretty, name, ver string
	for _, line := range strings.Split(raw, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		v = strings.Trim(strings.TrimSpace(v), `"'`)
		switch k {
		case "PRETTY_NAME":
			pretty = v
		case "NAME":
			name = v
		case "VERSION_ID":
			ver = v
		}
	}
	if pretty != "" {
		return pretty
	}
	if name != "" && ver != "" {
		return name + " " + ver
	}
	return name
}

func detectLinuxSession() linuxDisplaySession {
	xdg := strings.ToLower(strings.TrimSpace(os.Getenv("XDG_SESSION_TYPE")))
	wayland := strings.TrimSpace(os.Getenv("WAYLAND_DISPLAY"))
	x11 := strings.TrimSpace(os.Getenv("DISPLAY"))

	if xdg == "wayland" || (wayland != "" && xdg != "x11") {
		return linuxSessionWayland
	}
	if x11 != "" || xdg == "x11" {
		return linuxSessionX11
	}
	return linuxSessionNone
}

func hasAnyTool(names ...string) bool {
	for _, n := range names {
		if _, err := exec.LookPath(n); err == nil {
			return true
		}
	}
	return false
}

func (d *LinuxDriver) Capabilities() []string {
	return desktopCapabilities()
}

func (d *LinuxDriver) Permissions(shellAllowed bool) protocol.PermissionsState {
	hasDisp := detectLinuxSession() != linuxSessionNone
	hasShot := hasDisp && hasAnyTool("grim", "scrot", "import", "maim", "gnome-screenshot", "spectacle")
	hasInput := hasDisp && hasAnyTool("xdotool", "ydotool", "wtype")
	hasAudio := hasAnyTool("parec", "pw-record", "arecord", "ffmpeg")
	return protocol.PermissionsState{
		Accessibility:   hasInput,
		MediaProjection: hasShot,
		Storage:         true,
		AudioRecord:     hasAudio,
		Notification:    true,
		ShellAllowed:    shellAllowed,
	}
}

func (d *LinuxDriver) ensureDisplay() (linuxDisplaySession, error) {
	sess := detectLinuxSession()
	if sess == linuxSessionNone {
		return sess, errors.New("no Linux graphical display detected ($DISPLAY and $WAYLAND_DISPLAY are unset)")
	}
	return sess, nil
}

func runQuickCmd(timeout time.Duration, name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	out, err := exec.CommandContext(ctx, name, args...).Output()
	return string(out), err
}

func (d *LinuxDriver) GetScreenInfo() (protocol.ScreenInfo, error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return protocol.ScreenInfo{}, err
	}

	if sess == linuxSessionWayland {
		if hasAnyTool("wlr-randr") {
			if out, err := runQuickCmd(2*time.Second, "wlr-randr"); err == nil {
				if sc, ok := parseWlrRandrOutput(out); ok {
					return sc, nil
				}
			}
		}
		if hasAnyTool("swaymsg") {
			if out, err := runQuickCmd(2*time.Second, "swaymsg", "-t", "get_outputs"); err == nil {
				if sc, ok := parseSwayOutputs(out); ok {
					return sc, nil
				}
			}
		}
	}

	if hasAnyTool("xrandr") && os.Getenv("DISPLAY") != "" {
		if out, err := runQuickCmd(2*time.Second, "xrandr", "--current"); err == nil {
			if sc, ok := parseXrandrOutput(out); ok {
				return sc, nil
			}
		}
	}

	if hasAnyTool("xdpyinfo") && os.Getenv("DISPLAY") != "" {
		if out, err := runQuickCmd(2*time.Second, "xdpyinfo"); err == nil {
			if sc, ok := parseXdpyinfoOutput(out); ok {
				return sc, nil
			}
		}
	}

	if hasAnyTool("xdotool") && os.Getenv("DISPLAY") != "" {
		if out, err := runQuickCmd(2*time.Second, "xdotool", "getdisplaygeometry"); err == nil {
			if sc, ok := parseXdotoolGeometry(out); ok {
				return sc, nil
			}
		}
	}

	if raw, err := os.ReadFile("/sys/class/graphics/fb0/virtual_size"); err == nil {
		parts := strings.Split(strings.TrimSpace(string(raw)), ",")
		if len(parts) == 2 {
			w, err1 := strconv.Atoi(strings.TrimSpace(parts[0]))
			h, err2 := strconv.Atoi(strings.TrimSpace(parts[1]))
			if err1 == nil && err2 == nil && w > 0 && h > 0 {
				return protocol.ScreenInfo{Width: w, Height: h, DensityDpi: 96, Rotation: 0}, nil
			}
		}
	}

	return protocol.ScreenInfo{}, errors.New("unable to query Linux screen dimensions (install xrandr, xdpyinfo, xdotool, or wlr-randr)")
}

var (
	reXrandrPrimary = regexp.MustCompile(`\bconnected\s+(?:primary\s+)?(\d+)x(\d+)\+\d+\+\d+(?:.*?(\d+)mm\s+x\s+(\d+)mm)?`)
	reXrandrCurrent = regexp.MustCompile(`current\s+(\d+)\s*x\s*(\d+)`)
	reXdpyDims      = regexp.MustCompile(`dimensions:\s+(\d+)x(\d+)\s+pixels`)
	reXdpyRes       = regexp.MustCompile(`resolution:\s+(\d+)x(\d+)\s+dots per inch`)
	reWlrMode       = regexp.MustCompile(`(\d+)x(\d+)\s+px\b.*\bcurrent\b`)
)

func parseXrandrOutput(raw string) (protocol.ScreenInfo, bool) {
	var best protocol.ScreenInfo
	for _, line := range strings.Split(raw, "\n") {
		if strings.Contains(line, " connected ") {
			if m := reXrandrPrimary.FindStringSubmatch(line); len(m) >= 3 {
				w, _ := strconv.Atoi(m[1])
				h, _ := strconv.Atoi(m[2])
				if w > 0 && h > 0 {
					dpi := 96
					if len(m) >= 4 && m[3] != "" {
						if mmW, err := strconv.Atoi(m[3]); err == nil && mmW > 0 {
							dpi = max(72, int(math.Round(float64(w)*25.4/float64(mmW))))
						}
					}
					cand := protocol.ScreenInfo{Width: w, Height: h, DensityDpi: dpi, Rotation: 0}
					if strings.Contains(line, " primary ") {
						return cand, true
					}
					if best.Width == 0 {
						best = cand
					}
				}
			}
		}
	}
	if best.Width > 0 {
		return best, true
	}
	if m := reXrandrCurrent.FindStringSubmatch(raw); len(m) == 3 {
		w, _ := strconv.Atoi(m[1])
		h, _ := strconv.Atoi(m[2])
		if w > 0 && h > 0 {
			return protocol.ScreenInfo{Width: w, Height: h, DensityDpi: 96, Rotation: 0}, true
		}
	}
	return protocol.ScreenInfo{}, false
}

func parseXdpyinfoOutput(raw string) (protocol.ScreenInfo, bool) {
	m := reXdpyDims.FindStringSubmatch(raw)
	if len(m) != 3 {
		return protocol.ScreenInfo{}, false
	}
	w, _ := strconv.Atoi(m[1])
	h, _ := strconv.Atoi(m[2])
	if w <= 0 || h <= 0 {
		return protocol.ScreenInfo{}, false
	}
	dpi := 96
	if rm := reXdpyRes.FindStringSubmatch(raw); len(rm) == 3 {
		if d, err := strconv.Atoi(rm[1]); err == nil && d > 0 {
			dpi = d
		}
	}
	return protocol.ScreenInfo{Width: w, Height: h, DensityDpi: dpi, Rotation: 0}, true
}

func parseWlrRandrOutput(raw string) (protocol.ScreenInfo, bool) {
	m := reWlrMode.FindStringSubmatch(raw)
	if len(m) != 3 {
		return protocol.ScreenInfo{}, false
	}
	w, _ := strconv.Atoi(m[1])
	h, _ := strconv.Atoi(m[2])
	if w <= 0 || h <= 0 {
		return protocol.ScreenInfo{}, false
	}
	return protocol.ScreenInfo{Width: w, Height: h, DensityDpi: 96, Rotation: 0}, true
}

func parseSwayOutputs(raw string) (protocol.ScreenInfo, bool) {
	var outs []struct {
		Active bool `json:"active"`
		Rect   struct {
			Width  int `json:"width"`
			Height int `json:"height"`
		} `json:"rect"`
		Scale float64 `json:"scale"`
	}
	if err := json.Unmarshal([]byte(raw), &outs); err != nil {
		return protocol.ScreenInfo{}, false
	}
	for _, o := range outs {
		if o.Active && o.Rect.Width > 0 && o.Rect.Height > 0 {
			dpi := 96
			if o.Scale > 0 {
				dpi = int(math.Round(96 * o.Scale))
			}
			return protocol.ScreenInfo{Width: o.Rect.Width, Height: o.Rect.Height, DensityDpi: dpi}, true
		}
	}
	return protocol.ScreenInfo{}, false
}

func parseXdotoolGeometry(raw string) (protocol.ScreenInfo, bool) {
	fields := strings.Fields(strings.TrimSpace(raw))
	if len(fields) < 2 {
		return protocol.ScreenInfo{}, false
	}
	w, err1 := strconv.Atoi(fields[0])
	h, err2 := strconv.Atoi(fields[1])
	if err1 != nil || err2 != nil || w <= 0 || h <= 0 {
		return protocol.ScreenInfo{}, false
	}
	return protocol.ScreenInfo{Width: w, Height: h, DensityDpi: 96}, true
}

func parseXdotoolMouseLocation(raw string) (human.Vec2, bool) {
	var x, y float64
	var gotX, gotY bool
	for _, line := range strings.Split(raw, "\n") {
		k, v, ok := strings.Cut(strings.TrimSpace(line), "=")
		if !ok {
			continue
		}
		switch k {
		case "X":
			if val, err := strconv.ParseFloat(v, 64); err == nil {
				x, gotX = val, true
			}
		case "Y":
			if val, err := strconv.ParseFloat(v, 64); err == nil {
				y, gotY = val, true
			}
		}
	}
	if !gotX || !gotY {
		return human.Vec2{}, false
	}
	return human.Vec2{X: x, Y: y}, true
}

func (d *LinuxDriver) ActiveWindowTitle() string {
	sess := detectLinuxSession()
	if sess == linuxSessionNone {
		return ""
	}
	if sess == linuxSessionWayland {
		if hasAnyTool("swaymsg") {
			if out, err := runQuickCmd(1500*time.Millisecond, "swaymsg", "-t", "get_tree"); err == nil {
				if _, _, active := parseSwayTree([]byte(out), false); active != "" {
					return active
				}
			}
		}
		if hasAnyTool("hyprctl") {
			if out, err := runQuickCmd(1500*time.Millisecond, "hyprctl", "activewindow", "-j"); err == nil {
				var aw struct {
					Title string `json:"title"`
				}
				if json.Unmarshal([]byte(out), &aw) == nil && aw.Title != "" {
					return aw.Title
				}
			}
		}
	}

	if os.Getenv("DISPLAY") != "" {
		if hasAnyTool("xdotool") {
			if out, err := runQuickCmd(1500*time.Millisecond, "xdotool", "getactivewindow", "getwindowname"); err == nil {
				if t := strings.TrimSpace(out); t != "" {
					return t
				}
			}
		}
		if id := getX11ActiveWindowID(); id != "" && hasAnyTool("xprop") {
			if out, err := runQuickCmd(1500*time.Millisecond, "xprop", "-id", id, "_NET_WM_NAME", "WM_NAME"); err == nil {
				if t := parseXpropWindowName(out); t != "" {
					return t
				}
			}
		}
	}
	return ""
}

func getX11ActiveWindowID() string {
	if os.Getenv("DISPLAY") == "" {
		return ""
	}
	if hasAnyTool("xprop") {
		if out, err := runQuickCmd(1200*time.Millisecond, "xprop", "-root", "_NET_ACTIVE_WINDOW"); err == nil {
			if idx := strings.LastIndex(out, "0x"); idx >= 0 {
				tok := strings.TrimSpace(strings.Fields(out[idx:])[0])
				if tok != "0x0" && tok != "0x" {
					return normalizeWindowID(tok)
				}
			}
		}
	}
	if hasAnyTool("xdotool") {
		if out, err := runQuickCmd(1200*time.Millisecond, "xdotool", "getactivewindow"); err == nil {
			if norm := normalizeWindowID(out); norm != "" && norm != "0x0" {
				return norm
			}
		}
	}
	return ""
}

func parseXpropWindowName(raw string) string {
	for _, line := range strings.Split(raw, "\n") {
		if _, rhs, ok := strings.Cut(line, "="); ok {
			rhs = strings.TrimSpace(rhs)
			if strings.HasPrefix(rhs, `"`) && strings.HasSuffix(rhs, `"`) && len(rhs) >= 2 {
				return rhs[1 : len(rhs)-1]
			}
		}
	}
	return ""
}

func (d *LinuxDriver) CaptureScreenshotPNG(ctx context.Context, method string) (protocol.CapturedScreen, error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return protocol.CapturedScreen{}, err
	}

	tmpDir, err := os.MkdirTemp("", "omnipilot-shot-*")
	if err != nil {
		return protocol.CapturedScreen{}, err
	}
	defer os.RemoveAll(tmpDir)
	outPath := filepath.Join(tmpDir, "shot.png")

	var candidates [][]string
	if sess == linuxSessionWayland {
		candidates = append(candidates,
			[]string{"grim", outPath},
			[]string{"gnome-screenshot", "-f", outPath},
			[]string{"spectacle", "-b", "-n", "-o", outPath},
		)
	}
	if os.Getenv("DISPLAY") != "" || sess == linuxSessionX11 {
		candidates = append(candidates,
			[]string{"scrot", outPath},
			[]string{"import", "-window", "root", outPath},
			[]string{"maim", outPath},
			[]string{"gnome-screenshot", "-f", outPath},
			[]string{"spectacle", "-b", "-n", "-o", outPath},
		)
	}

	var tried []string
	var lastErr error
	var pngBytes []byte
	for _, args := range candidates {
		if !hasAnyTool(args[0]) {
			continue
		}
		tried = append(tried, args[0])
		_ = os.Remove(outPath)
		cmd := exec.CommandContext(ctx, args[0], args[1:]...)
		if out, cerr := cmd.CombinedOutput(); cerr != nil {
			lastErr = fmt.Errorf("%s failed: %w (%s)", args[0], cerr, strings.TrimSpace(string(out)))
			continue
		}
		data, rerr := os.ReadFile(outPath)
		if rerr != nil || len(data) == 0 {
			lastErr = fmt.Errorf("%s produced empty screenshot file", args[0])
			continue
		}
		pngBytes = data
		break
	}

	if len(pngBytes) == 0 {
		if len(tried) == 0 {
			return protocol.CapturedScreen{}, errors.New("no Linux screenshot tool found (install grim for Wayland or scrot/import/maim for X11)")
		}
		return protocol.CapturedScreen{}, fmt.Errorf("screenshot capture failed (%s): %v", strings.Join(tried, ", "), lastErr)
	}

	screen, serr := d.GetScreenInfo()
	if serr != nil {
		if cfg, derr := png.DecodeConfig(bytes.NewReader(pngBytes)); derr == nil {
			screen = protocol.ScreenInfo{Width: cfg.Width, Height: cfg.Height, DensityDpi: 96}
		}
	}

	return protocol.CapturedScreen{
		PngBytes:     pngBytes,
		Method:       "desktop",
		Screen:       screen,
		ActiveWindow: d.ActiveWindowTitle(),
	}, nil
}

func (d *LinuxDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return nil, "", err
	}

	activeTitle := d.ActiveWindowTitle()

	// 1. Prefer AT-SPI2 accessibility tree via gdbus (pure Go + gdbus, zero Python)
	if hasAnyTool("gdbus") {
		atspiCtx, cancel := context.WithTimeout(ctx, 2200*time.Millisecond)
		elems := collectGdbusAtspiTree(atspiCtx, includeAll)
		cancel()
		if len(elems) > 0 {
			return elems, activeTitle, nil
		}
	}

	// 2. Wayland compositor native window trees
	if sess == linuxSessionWayland {
		if hasAnyTool("swaymsg") {
			if out, err := runQuickCmd(1500*time.Millisecond, "swaymsg", "-t", "get_tree"); err == nil {
				elems, _, aw := parseSwayTree([]byte(out), includeAll)
				if aw != "" && activeTitle == "" {
					activeTitle = aw
				}
				if len(elems) > 0 {
					return elems, activeTitle, nil
				}
			}
		}
		if hasAnyTool("hyprctl") {
			if out, err := runQuickCmd(1500*time.Millisecond, "hyprctl", "clients", "-j"); err == nil {
				if elems := hyprClientsToUiElements([]byte(out)); len(elems) > 0 {
					return elems, activeTitle, nil
				}
			}
		}
	}

	// 3. X11 hierarchy via xwininfo + wmctrl
	var out []protocol.UiElementDto
	if os.Getenv("DISPLAY") != "" && hasAnyTool("xwininfo") {
		if activeID := getX11ActiveWindowID(); activeID != "" {
			if raw, err := runQuickCmd(1500*time.Millisecond, "xwininfo", "-id", activeID, "-tree"); err == nil {
				out = append(out, parseXwininfoTree(raw, includeAll)...)
			}
		}
		if len(out) == 0 {
			if raw, err := runQuickCmd(1500*time.Millisecond, "xwininfo", "-root", "-tree"); err == nil {
				out = append(out, parseXwininfoTree(raw, includeAll)...)
			}
		}
	}

	if len(out) == 0 && os.Getenv("DISPLAY") != "" && hasAnyTool("wmctrl") {
		if wins, werr := d.ListWindows(ctx); werr == nil {
			for _, w := range wins {
				if w.Minimized {
					continue
				}
				if w.Bounds.Right <= w.Bounds.Left || w.Bounds.Bottom <= w.Bounds.Top {
					continue
				}
				out = append(out, protocol.UiElementDto{
					Index:      len(out),
					Text:       w.Title,
					ResourceID: w.ID,
					ClassName:  "Window",
					Bounds:     w.Bounds,
					Center:     protocol.PointDto{X: (w.Bounds.Left + w.Bounds.Right) / 2, Y: (w.Bounds.Top + w.Bounds.Bottom) / 2},
					Clickable:  true,
					Focused:    w.Focused,
					Enabled:    true,
				})
			}
		}
	}

	return out, activeTitle, nil
}

type atspiRef struct {
	Dest string
	Path string
}

var (
	reGdbusRef     = regexp.MustCompile(`\('([^']+)',\s*(?:objectpath\s+)?'([^']+)'\)`)
	reGdbusString  = regexp.MustCompile(`^\('(.*)',?\)$`)
	reGdbusExtents = regexp.MustCompile(`\(\((-?\d+),\s*(-?\d+),\s*(-?\d+),\s*(-?\d+)\),?\)`)
	reGdbusState   = regexp.MustCompile(`\[(?:uint32\s+)?(\d+)`)
)

func parseGdbusAddress(raw string) string {
	s := strings.TrimSpace(raw)
	if m := reGdbusString.FindStringSubmatch(s); len(m) == 2 {
		return m[1]
	}
	return ""
}

func parseGdbusAtspiChildren(raw string) []atspiRef {
	matches := reGdbusRef.FindAllStringSubmatch(raw, -1)
	if len(matches) == 0 {
		return nil
	}
	out := make([]atspiRef, 0, len(matches))
	for _, m := range matches {
		if len(m) == 3 {
			out = append(out, atspiRef{Dest: m[1], Path: m[2]})
		}
	}
	return out
}

func parseGdbusStringResult(raw string) string {
	s := strings.TrimSpace(raw)
	s = strings.TrimPrefix(s, "(")
	s = strings.TrimSuffix(s, ")")
	s = strings.TrimSuffix(strings.TrimSpace(s), ",")
	s = strings.TrimSpace(s)
	if len(s) >= 2 && s[0] == '\'' && s[len(s)-1] == '\'' {
		val := s[1 : len(s)-1]
		val = strings.ReplaceAll(val, `\'`, `'`)
		val = strings.ReplaceAll(val, `\\`, `\`)
		return val
	}
	return ""
}

func parseGdbusExtents(raw string) (protocol.BoundsDto, bool) {
	m := reGdbusExtents.FindStringSubmatch(strings.TrimSpace(raw))
	if len(m) != 5 {
		return protocol.BoundsDto{}, false
	}
	x, _ := strconv.Atoi(m[1])
	y, _ := strconv.Atoi(m[2])
	w, _ := strconv.Atoi(m[3])
	h, _ := strconv.Atoi(m[4])
	if w <= 0 || h <= 0 {
		return protocol.BoundsDto{}, false
	}
	return protocol.BoundsDto{Left: x, Top: y, Right: x + w, Bottom: y + h}, true
}

func parseGdbusStateMask(raw string) uint32 {
	m := reGdbusState.FindStringSubmatch(raw)
	if len(m) != 2 {
		return 0
	}
	v, err := strconv.ParseUint(m[1], 10, 32)
	if err != nil {
		return 0
	}
	return uint32(v)
}

func gdbusAtspiCall(ctx context.Context, busAddr, dest, path, method string, extra ...string) (string, error) {
	args := []string{"call", "--session", "--dest", dest, "--object-path", path, "--method", method}
	args = append(args, extra...)
	cmd := exec.CommandContext(ctx, "gdbus", args...)
	if busAddr != "" {
		cmd.Env = append(os.Environ(), "DBUS_SESSION_BUS_ADDRESS="+busAddr)
	}
	out, err := cmd.Output()
	return string(out), err
}

func collectGdbusAtspiTree(ctx context.Context, includeAll bool) []protocol.UiElementDto {
	busAddr := strings.TrimSpace(os.Getenv("AT_SPI_BUS_ADDRESS"))
	if busAddr == "" {
		raw, err := gdbusAtspiCall(ctx, "", "org.a11y.Bus", "/org/a11y/bus", "org.a11y.Bus.GetAddress")
		if err != nil {
			return nil
		}
		busAddr = parseGdbusAddress(raw)
	}
	if busAddr == "" {
		return nil
	}

	rootRaw, err := gdbusAtspiCall(ctx, busAddr, "org.a11y.atspi.Registry", "/org/a11y/atspi/accessible/root", "org.a11y.atspi.Accessible.GetChildren")
	if err != nil {
		return nil
	}
	apps := parseGdbusAtspiChildren(rootRaw)
	if len(apps) == 0 {
		return nil
	}

	var out []protocol.UiElementDto
	var walk func(ref atspiRef, depth int)
	walk = func(ref atspiRef, depth int) {
		if ctx.Err() != nil || depth > 5 || len(out) >= 120 {
			return
		}
		roleRaw, err := gdbusAtspiCall(ctx, busAddr, ref.Dest, ref.Path, "org.a11y.atspi.Accessible.GetRoleName")
		if err != nil {
			return
		}
		role := strings.ToLower(strings.TrimSpace(parseGdbusStringResult(roleRaw)))

		stateRaw, _ := gdbusAtspiCall(ctx, busAddr, ref.Dest, ref.Path, "org.a11y.atspi.Accessible.GetState")
		mask := parseGdbusStateMask(stateRaw)
		// ATSPI_STATE_SHOWING=24, VISIBLE=28, ENABLED=8, EDITABLE=7, FOCUSED=11, CHECKED=4
		if mask != 0 && (mask&(1<<24) == 0 || mask&(1<<28) == 0) && depth >= 2 {
			return
		}

		nameRaw, _ := gdbusAtspiCall(ctx, busAddr, ref.Dest, ref.Path, "org.a11y.atspi.Accessible.GetName")
		name := strings.TrimSpace(parseGdbusStringResult(nameRaw))

		var bounds protocol.BoundsDto
		var hasBounds bool
		if depth >= 1 {
			if extRaw, eerr := gdbusAtspiCall(ctx, busAddr, ref.Dest, ref.Path, "org.a11y.atspi.Component.GetExtents", "0"); eerr == nil {
				bounds, hasBounds = parseGdbusExtents(extRaw)
			}
		}

		if hasBounds {
			clickable := strings.Contains(role, "button") || strings.Contains(role, "menu") || strings.Contains(role, "link") ||
				strings.Contains(role, "tab") || strings.Contains(role, "check") || strings.Contains(role, "radio") || strings.Contains(role, "item")
			editable := strings.Contains(role, "text") || strings.Contains(role, "entry") || (mask&(1<<7) != 0)
			scrollable := strings.Contains(role, "scroll")
			checkable := strings.Contains(role, "check") || strings.Contains(role, "radio") || strings.Contains(role, "toggle")
			if includeAll || name != "" || clickable || editable {
				out = append(out, protocol.UiElementDto{
					Index:      len(out),
					Text:       name,
					ResourceID: ref.Path,
					ClassName:  role,
					Bounds:     bounds,
					Center:     protocol.PointDto{X: (bounds.Left + bounds.Right) / 2, Y: (bounds.Top + bounds.Bottom) / 2},
					Clickable:  clickable,
					Editable:   editable,
					Scrollable: scrollable,
					Checkable:  checkable,
					Checked:    mask&(1<<4) != 0,
					Focused:    mask&(1<<11) != 0,
					Enabled:    mask == 0 || (mask&(1<<8) != 0),
				})
			}
		}

		if depth < 5 && len(out) < 120 {
			chRaw, cerr := gdbusAtspiCall(ctx, busAddr, ref.Dest, ref.Path, "org.a11y.atspi.Accessible.GetChildren")
			if cerr != nil {
				return
			}
			for _, ch := range parseGdbusAtspiChildren(chRaw) {
				if ctx.Err() != nil || len(out) >= 120 {
					return
				}
				walk(ch, depth+1)
			}
		}
	}

	for _, app := range apps {
		if ctx.Err() != nil || len(out) >= 120 {
			break
		}
		// Only inspect application children (top-level windows) first so we focus on active/visible windows
		winRaw, err := gdbusAtspiCall(ctx, busAddr, app.Dest, app.Path, "org.a11y.atspi.Accessible.GetChildren")
		if err != nil {
			continue
		}
		for _, win := range parseGdbusAtspiChildren(winRaw) {
			if ctx.Err() != nil || len(out) >= 120 {
				break
			}
			stRaw, _ := gdbusAtspiCall(ctx, busAddr, win.Dest, win.Path, "org.a11y.atspi.Accessible.GetState")
			stMask := parseGdbusStateMask(stRaw)
			// ATSPI_STATE_ACTIVE = 1
			if stMask != 0 && stMask&(1<<1) == 0 && len(apps) > 1 {
				continue
			}
			walk(win, 1)
		}
	}
	return out
}

var reXwininfoNode = regexp.MustCompile(`^\s*(0x[0-9a-fA-F]+)\s+(?:"([^"]*)"|\(has no name\)):\s+\(([^)]*)\)\s+(\d+)x(\d+)\+(-?\d+)\+(-?\d+)(?:\s+\+(-?\d+)\+(-?\d+))?`)

func parseXwininfoTree(raw string, includeAll bool) []protocol.UiElementDto {
	var out []protocol.UiElementDto
	for _, line := range strings.Split(raw, "\n") {
		m := reXwininfoNode.FindStringSubmatch(line)
		if len(m) < 8 {
			continue
		}
		id := normalizeWindowID(m[1])
		title := strings.TrimSpace(m[2])
		cls := strings.TrimSpace(strings.ReplaceAll(m[3], `"`, ""))
		w, _ := strconv.Atoi(m[4])
		h, _ := strconv.Atoi(m[5])
		x, _ := strconv.Atoi(m[6])
		y, _ := strconv.Atoi(m[7])
		if len(m) >= 10 && m[8] != "" && m[9] != "" {
			x, _ = strconv.Atoi(m[8])
			y, _ = strconv.Atoi(m[9])
		}
		if w <= 1 || h <= 1 {
			continue
		}
		if !includeAll && title == "" {
			continue
		}
		bounds := protocol.BoundsDto{Left: x, Top: y, Right: x + w, Bottom: y + h}
		out = append(out, protocol.UiElementDto{
			Index:      len(out),
			Text:       title,
			ResourceID: id,
			ClassName:  cls,
			Bounds:     bounds,
			Center:     protocol.PointDto{X: x + w/2, Y: y + h/2},
			Clickable:  true,
			Enabled:    true,
		})
		if len(out) >= 400 {
			break
		}
	}
	return out
}

type swayTreeNode struct {
	ID      int64          `json:"id"`
	Name    string         `json:"name"`
	Type    string         `json:"type"`
	AppID   string         `json:"app_id"`
	PID     int            `json:"pid"`
	Focused bool           `json:"focused"`
	Visible bool           `json:"visible"`
	Rect    swayRect       `json:"rect"`
	Nodes   []swayTreeNode `json:"nodes"`
	Float   []swayTreeNode `json:"floating_nodes"`
}

type swayRect struct {
	X      int `json:"x"`
	Y      int `json:"y"`
	Width  int `json:"width"`
	Height int `json:"height"`
}

func parseSwayTree(raw []byte, includeAll bool) ([]protocol.UiElementDto, []protocol.WindowInfoDto, string) {
	var root swayTreeNode
	if err := json.Unmarshal(raw, &root); err != nil {
		return nil, nil, ""
	}
	var elems []protocol.UiElementDto
	var wins []protocol.WindowInfoDto
	var active string

	var walk func(n swayTreeNode)
	walk = func(n swayTreeNode) {
		isLeafCon := (n.Type == "con" || n.Type == "floating_con") && len(n.Nodes) == 0 && len(n.Float) == 0 && n.Rect.Width > 0 && n.Rect.Height > 0
		if isLeafCon && n.Focused && n.Name != "" {
			active = n.Name
		} else if active == "" && n.Focused && n.Name != "" && (n.Type == "con" || n.Type == "floating_con") {
			active = n.Name
		}
		if isLeafCon {
			b := protocol.BoundsDto{Left: n.Rect.X, Top: n.Rect.Y, Right: n.Rect.X + n.Rect.Width, Bottom: n.Rect.Y + n.Rect.Height}
			wins = append(wins, protocol.WindowInfoDto{
				ID:        strconv.FormatInt(n.ID, 10),
				PID:       n.PID,
				Title:     n.Name,
				AppName:   n.AppID,
				Bounds:    b,
				Focused:   n.Focused,
				Minimized: !n.Visible,
			})
			if includeAll || n.Name != "" {
				elems = append(elems, protocol.UiElementDto{
					Index:      len(elems),
					Text:       n.Name,
					ResourceID: strconv.FormatInt(n.ID, 10),
					ClassName:  n.AppID,
					Bounds:     b,
					Center:     protocol.PointDto{X: (b.Left + b.Right) / 2, Y: (b.Top + b.Bottom) / 2},
					Clickable:  true,
					Focused:    n.Focused,
					Enabled:    true,
				})
			}
		}
		for _, ch := range n.Nodes {
			walk(ch)
		}
		for _, ch := range n.Float {
			walk(ch)
		}
	}
	walk(root)
	return elems, wins, active
}

type hyprClient struct {
	Address string `json:"address"`
	Title   string `json:"title"`
	Class   string `json:"class"`
	PID     int    `json:"pid"`
	At      [2]int `json:"at"`
	Size    [2]int `json:"size"`
	FocusID int    `json:"focusHistoryID"`
	Hidden  bool   `json:"hidden"`
}

func parseHyprClients(raw []byte) []protocol.WindowInfoDto {
	var clients []hyprClient
	if err := json.Unmarshal(raw, &clients); err != nil {
		return nil
	}
	out := make([]protocol.WindowInfoDto, 0, len(clients))
	for _, c := range clients {
		b := protocol.BoundsDto{
			Left:   c.At[0],
			Top:    c.At[1],
			Right:  c.At[0] + c.Size[0],
			Bottom: c.At[1] + c.Size[1],
		}
		out = append(out, protocol.WindowInfoDto{
			ID:        c.Address,
			PID:       c.PID,
			Title:     c.Title,
			AppName:   c.Class,
			Bounds:    b,
			Focused:   c.FocusID == 0,
			Minimized: c.Hidden,
		})
	}
	return out
}

func hyprClientsToUiElements(raw []byte) []protocol.UiElementDto {
	wins := parseHyprClients(raw)
	out := make([]protocol.UiElementDto, 0, len(wins))
	for _, w := range wins {
		if w.Minimized || w.Bounds.Right <= w.Bounds.Left || w.Bounds.Bottom <= w.Bounds.Top {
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
	return out
}

func (d *LinuxDriver) inputBackend() (useYdotool bool, useXdotool bool, err error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return false, false, err
	}
	hasX := os.Getenv("DISPLAY") != "" && hasAnyTool("xdotool")
	hasY := hasAnyTool("ydotool")
	if sess == linuxSessionWayland {
		if hasY {
			return true, hasX, nil
		}
		if hasX {
			return false, true, nil
		}
		return false, false, errors.New("Wayland input requires ydotool (with ydotoold running) or XWayland with xdotool")
	}
	if hasX {
		return false, true, nil
	}
	if hasY {
		return true, false, nil
	}
	return false, false, errors.New("X11 input requires xdotool or ydotool")
}

func (d *LinuxDriver) currentCursorPos(fallback human.Vec2) human.Vec2 {
	if os.Getenv("DISPLAY") != "" && hasAnyTool("xdotool") {
		if out, err := runQuickCmd(800*time.Millisecond, "xdotool", "getmouselocation", "--shell"); err == nil {
			if pos, ok := parseXdotoolMouseLocation(out); ok {
				return pos
			}
		}
	}
	return fallback
}

func (d *LinuxDriver) moveAbsolute(ctx context.Context, pt human.Vec2) error {
	useY, useX, err := d.inputBackend()
	if err != nil {
		return err
	}
	x := int(math.Round(pt.X))
	y := int(math.Round(pt.Y))

	if useY {
		cmd := exec.CommandContext(ctx, "ydotool", "mousemove", "--absolute", "-x", strconv.Itoa(x), "-y", strconv.Itoa(y))
		if err := cmd.Run(); err == nil {
			return nil
		} else if !useX {
			return fmt.Errorf("ydotool mousemove failed (ensure ydotoold is running): %w", err)
		}
	}
	return exec.CommandContext(ctx, "xdotool", "mousemove", "--sync", strconv.Itoa(x), strconv.Itoa(y)).Run()
}

func (d *LinuxDriver) movePath(ctx context.Context, pts []human.Vec2, stepDurs []time.Duration) error {
	if len(pts) == 0 {
		return nil
	}
	if len(pts) == 1 || len(stepDurs) == 0 {
		return d.moveAbsolute(ctx, pts[len(pts)-1])
	}

	useY, useX, err := d.inputBackend()
	if err != nil {
		return err
	}

	if !useY && useX {
		// Batch smooth cursor path into a single xdotool stdin stream
		var script strings.Builder
		for i, pt := range pts {
			fmt.Fprintf(&script, "mousemove %d %d\n", int(math.Round(pt.X)), int(math.Round(pt.Y)))
			if i < len(pts)-1 && i < len(stepDurs) && stepDurs[i] >= time.Millisecond {
				fmt.Fprintf(&script, "sleep %.4f\n", stepDurs[i].Seconds())
			}
		}
		cmd := exec.CommandContext(ctx, "xdotool", "-")
		cmd.Stdin = strings.NewReader(script.String())
		if out, rerr := cmd.CombinedOutput(); rerr != nil {
			return fmt.Errorf("xdotool move path failed: %w (%s)", rerr, strings.TrimSpace(string(out)))
		}
		return nil
	}

	for i, pt := range pts {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err := d.moveAbsolute(ctx, pt); err != nil {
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

func x11MouseButton(button string) int {
	switch button {
	case "right":
		return 3
	case "middle":
		return 2
	default:
		return 1
	}
}

func ydotoolButtonCode(button string) int {
	switch button {
	case "right":
		return 1
	case "middle":
		return 2
	default:
		return 0
	}
}

func (d *LinuxDriver) mouseButtonAction(ctx context.Context, button string, down bool) error {
	useY, useX, err := d.inputBackend()
	if err != nil {
		return err
	}
	if useY {
		code := ydotoolButtonCode(button)
		if down {
			code |= 0x40
		} else {
			code |= 0x80
		}
		cmd := exec.CommandContext(ctx, "ydotool", "click", fmt.Sprintf("0x%x", code))
		if err := cmd.Run(); err == nil {
			return nil
		} else if !useX {
			return err
		}
	}
	action := "mouseup"
	if down {
		action = "mousedown"
	}
	return exec.CommandContext(ctx, "xdotool", action, strconv.Itoa(x11MouseButton(button))).Run()
}

func (d *LinuxDriver) Tap(ctx context.Context, p protocol.TapParams) error {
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

func (d *LinuxDriver) Click(ctx context.Context, p protocol.ClickParams) error {
	s, err := d.GetScreenInfo()
	if err != nil {
		s = protocol.ScreenInfo{Width: max(1, p.X+1), Height: max(1, p.Y+1)}
	}
	w, h := clampScreenBounds(s)

	d.mu.Lock()
	jitter := human.EffectiveJitter(p.Human, p.Jitter, 4)
	target := human.JitterPoint(float64(p.X), float64(p.Y), jitter, w, h, d.rng)
	dur := human.HumanDuration(p.DurationMs, p.Human, d.rng)
	start := d.currentCursorPos(target)
	var movePts []human.Vec2
	var moveDurs []time.Duration
	if p.Human {
		movePts = human.ComputeMoveTrajectory(start, target, nil, true, w, h, 12, d.rng)
		moveDurs = human.ComputeMoveStepDurations(len(movePts)-1, min(140, max(40, dur)), true, d.rng)
	}
	d.mu.Unlock()

	if len(movePts) > 1 {
		if err := d.movePath(ctx, movePts, moveDurs); err != nil {
			return err
		}
	} else if err := d.moveAbsolute(ctx, target); err != nil {
		return err
	}

	clicks := max(1, p.Clicks)
	for i := 0; i < clicks; i++ {
		if err := d.mouseButtonAction(ctx, p.Button, true); err != nil {
			return err
		}
		if err := sleepCtx(ctx, time.Duration(dur)*time.Millisecond); err != nil {
			_ = d.mouseButtonAction(context.Background(), p.Button, false)
			return err
		}
		if err := d.mouseButtonAction(ctx, p.Button, false); err != nil {
			return err
		}
		if i < clicks-1 {
			if err := sleepCtx(ctx, 65*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *LinuxDriver) Move(ctx context.Context, p protocol.MoveParams) error {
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
	start := d.currentCursorPos(fallbackStart)
	path, dur := planMovePath(start, p, w, h, d.rng)
	stepDurs := human.ComputeMoveStepDurations(max(0, len(path)-1), dur, p.Human, d.rng)
	d.mu.Unlock()

	return d.movePath(ctx, path, stepDurs)
}

func (d *LinuxDriver) Scroll(ctx context.Context, p protocol.ScrollParams) error {
	if p.X != nil && p.Y != nil {
		s, _ := d.GetScreenInfo()
		w, h := clampScreenBounds(s)
		if s.Width <= 0 || s.Height <= 0 {
			w, h = 100_000, 100_000
		}
		d.mu.Lock()
		target := human.JitterPoint(float64(*p.X), float64(*p.Y), human.EffectiveJitter(p.Human, 0, 4), w, h, d.rng)
		d.mu.Unlock()
		if err := d.moveAbsolute(ctx, target); err != nil {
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

	useY, useX, err := d.inputBackend()
	if err != nil {
		return err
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

	if useY && !useX {
		if len(stepDurs) == 0 {
			// ydotool v1.x: positive y scrolls up, positive x scrolls right
			cmd := exec.CommandContext(ctx, "ydotool", ydotoolScrollArgs(dx, dy)...)
			return cmd.Run()
		}
		remY, remX := dy, dx
		for i := 0; i < steps; i++ {
			stepX, stepY := 0, 0
			if remY < 0 {
				stepY = -1
				remY++
			} else if remY > 0 {
				stepY = 1
				remY--
			}
			if remX < 0 {
				stepX = -1
				remX++
			} else if remX > 0 {
				stepX = 1
				remX--
			}
			if rerr := exec.CommandContext(ctx, "ydotool", ydotoolScrollArgs(stepX, stepY)...).Run(); rerr != nil {
				return rerr
			}
			if i < len(stepDurs) && stepDurs[i] > 0 {
				if serr := sleepCtx(ctx, stepDurs[i]); serr != nil {
					return serr
				}
			}
		}
		return nil
	}

	var script strings.Builder
	remY, remX := dy, dx
	for i := 0; i < steps; i++ {
		if remY != 0 {
			btn := 5 // scroll down
			if remY < 0 {
				btn = 4 // scroll up
				remY++
			} else {
				remY--
			}
			fmt.Fprintf(&script, "click %d\n", btn)
		}
		if remX != 0 {
			btn := 7 // scroll right
			if remX < 0 {
				btn = 6 // scroll left
				remX++
			} else {
				remX--
			}
			fmt.Fprintf(&script, "click %d\n", btn)
		}
		if i < len(stepDurs) && stepDurs[i] >= time.Millisecond {
			fmt.Fprintf(&script, "sleep %.4f\n", stepDurs[i].Seconds())
		}
	}
	cmd := exec.CommandContext(ctx, "xdotool", "-")
	cmd.Stdin = strings.NewReader(script.String())
	return cmd.Run()
}

func ydotoolScrollArgs(dx, dy int) []string {
	return []string{"mousemove", "-w", "-x", strconv.Itoa(dx), "-y", strconv.Itoa(-dy)}
}

func (d *LinuxDriver) Swipe(ctx context.Context, p protocol.SwipeParams) error {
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

	if err := d.moveAbsolute(ctx, pts[0]); err != nil {
		return err
	}
	if err := d.mouseButtonAction(ctx, "left", true); err != nil {
		return err
	}
	defer func() { _ = d.mouseButtonAction(context.Background(), "left", false) }()
	if holdStartMs > 0 {
		if err := sleepCtx(ctx, time.Duration(holdStartMs)*time.Millisecond); err != nil {
			return err
		}
	}
	if err := d.movePath(ctx, pts[1:], stepDurs); err != nil {
		return err
	}
	if holdEndMs > 0 {
		return sleepCtx(ctx, time.Duration(holdEndMs)*time.Millisecond)
	}
	return nil
}

func (d *LinuxDriver) Pinch(ctx context.Context, p protocol.PinchParams) error {
	s, _ := d.GetScreenInfo()
	w, h := clampScreenBounds(s)
	if s.Width <= 0 || s.Height <= 0 {
		w, h = 100_000, 100_000
	}
	d.mu.Lock()
	target := human.JitterPoint(float64(p.X), float64(p.Y), human.EffectiveJitter(p.Human, 0, 4), w, h, d.rng)
	dur := human.HumanDuration(p.DurationMs, p.Human, d.rng)
	d.mu.Unlock()

	if err := d.moveAbsolute(ctx, target); err != nil {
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

func (d *LinuxDriver) MultiTap(ctx context.Context, p protocol.MultiTapParams) error {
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

func (d *LinuxDriver) TwoFingerSwipe(ctx context.Context, p protocol.TwoFingerSwipeParams) error {
	return d.Swipe(ctx, protocol.SwipeParams{
		X1: p.X1, Y1: p.Y1, X2: p.X2, Y2: p.Y2,
		DurationMs: p.DurationMs, Human: p.Human, Jitter: p.Jitter,
	})
}

func (d *LinuxDriver) Rotate(ctx context.Context, p protocol.RotateParams) error {
	return d.Gesture(ctx, rotateToGesture(p))
}

func (d *LinuxDriver) Joystick(ctx context.Context, p protocol.JoystickParams) error {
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
			_ = d.mouseButtonAction(context.Background(), "left", false)
			stickHeld = false
		}
		cursorMu.Unlock()
	}()

	stickFn := func(stickCtx context.Context) error {
		cursorMu.Lock()
		if err := d.moveAbsolute(stickCtx, start); err != nil {
			cursorMu.Unlock()
			return err
		}
		if err := d.mouseButtonAction(stickCtx, "left", true); err != nil {
			cursorMu.Unlock()
			return err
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
				if err := d.moveAbsolute(stickCtx, pt); err != nil {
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
			_ = d.mouseButtonAction(context.Background(), "left", false)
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
			_ = d.mouseButtonAction(context.Background(), "left", false)
			stickHeld = false
		}
		if err := d.moveAbsolute(btnCtx, human.Vec2{X: float64(bx), Y: float64(by)}); err != nil {
			return err
		}
		if err := d.mouseButtonAction(btnCtx, "left", true); err != nil {
			return err
		}
		err := sleepCtx(btnCtx, time.Duration(min(durMs, 80))*time.Millisecond)
		_ = d.mouseButtonAction(context.Background(), "left", false)
		if wasHeld && btnCtx.Err() == nil {
			if d.moveAbsolute(context.Background(), curPos) == nil {
				if d.mouseButtonAction(context.Background(), "left", true) == nil {
					stickHeld = true
				}
			}
		}
		return err
	}

	return runJoystickWithButtons(ctx, p.Buttons, p.Human, w, h, btnRng, stickFn, buttonFn)
}

func (d *LinuxDriver) Gesture(ctx context.Context, p protocol.GestureParams) error {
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
	if err := d.moveAbsolute(ctx, pts[0]); err != nil {
		return err
	}
	if err := d.mouseButtonAction(ctx, "left", true); err != nil {
		return err
	}
	defer func() { _ = d.mouseButtonAction(context.Background(), "left", false) }()
	return d.movePath(ctx, pts[1:], stepDurs)
}

func (d *LinuxDriver) typeSingleText(ctx context.Context, sess linuxDisplaySession, text string, delay int) error {
	if sess == linuxSessionWayland {
		if hasAnyTool("wtype") {
			args := []string{}
			if delay > 0 {
				args = append(args, "-d", strconv.Itoa(delay))
			}
			args = append(args, "--", text)
			if err := exec.CommandContext(ctx, "wtype", args...).Run(); err == nil {
				return nil
			}
		}
		if hasAnyTool("ydotool") {
			args := []string{"type"}
			if delay > 0 {
				args = append(args, "--key-delay", strconv.Itoa(delay))
			}
			args = append(args, "--", text)
			if err := exec.CommandContext(ctx, "ydotool", args...).Run(); err == nil {
				return nil
			}
		}
	}
	if os.Getenv("DISPLAY") != "" && hasAnyTool("xdotool") {
		args := []string{"type", "--clearmodifiers"}
		if delay > 0 {
			args = append(args, "--delay", strconv.Itoa(delay))
		}
		args = append(args, "--", text)
		cmd := exec.CommandContext(ctx, "xdotool", args...)
		if out, cerr := cmd.CombinedOutput(); cerr != nil {
			return fmt.Errorf("xdotool type failed: %w (%s)", cerr, strings.TrimSpace(string(out)))
		}
		return nil
	}
	if hasAnyTool("ydotool") {
		args := []string{"type"}
		if delay > 0 {
			args = append(args, "--key-delay", strconv.Itoa(delay))
		}
		args = append(args, "--", text)
		if err := exec.CommandContext(ctx, "ydotool", args...).Run(); err == nil {
			return nil
		}
	}
	return errors.New("no text typing backend available (install xdotool for X11 or wtype/ydotool for Wayland)")
}

func (d *LinuxDriver) TypeText(ctx context.Context, p protocol.TypeParams) error {
	sess, err := d.ensureDisplay()
	if err != nil {
		return err
	}
	if p.Clear {
		_ = d.KeyCombo(ctx, protocol.KeyParams{Key: "CTRL+A", Keys: []string{"CTRL", "A"}, Action: "press", Repeat: 1})
		_ = d.KeyCombo(ctx, protocol.KeyParams{Key: "BACKSPACE", Keys: []string{"BACKSPACE"}, Action: "press", Repeat: 1})
		if err := sleepCtx(ctx, 25*time.Millisecond); err != nil {
			return err
		}
	}

	if p.Mode == "paste" {
		if err := d.SetClipboard(ctx, p.Text); err != nil {
			return err
		}
		if err := d.KeyCombo(ctx, protocol.KeyParams{Key: "CTRL+V", Keys: []string{"CTRL", "V"}, Action: "press", Repeat: 1}); err != nil {
			return err
		}
	} else if p.Text != "" {
		if p.Human {
			d.mu.Lock()
			typeRng := rand.New(rand.NewSource(d.rng.Int63()))
			d.mu.Unlock()
			runes := []rune(p.Text)
			for i, r := range runes {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				t0 := time.Now()
				if err := d.typeSingleText(ctx, sess, string(r), 0); err != nil {
					return err
				}
				if i < len(runes)-1 {
					targetMs := human.ComputeTypeCharDelayMs(p.DelayMs, r, runes[i+1], true, typeRng)
					rem := time.Duration(targetMs)*time.Millisecond - time.Since(t0)
					if rem > 0 {
						if err := sleepCtx(ctx, rem); err != nil {
							return err
						}
					}
				}
			}
		} else {
			delay := p.DelayMs
			if p.Mode != "step" && delay == 0 {
				delay = 12
			}
			if err := d.typeSingleText(ctx, sess, p.Text, delay); err != nil {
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

func (d *LinuxDriver) KeyCombo(ctx context.Context, p protocol.KeyParams) error {
	sess, err := d.ensureDisplay()
	if err != nil {
		return err
	}
	tokens := p.Keys
	if len(tokens) == 0 {
		tokens, _, err = protocol.ParseKeyCombo(p.Key)
		if err != nil {
			return err
		}
	}

	xSyms := make([]string, 0, len(tokens))
	evCodes := make([]int, 0, len(tokens))
	for _, tok := range tokens {
		sym, ok := linuxX11KeySym(tok)
		if !ok {
			return fmt.Errorf("unsupported Linux X11 key %q", tok)
		}
		xSyms = append(xSyms, sym)
		if code, ok := linuxEvdevCode(tok); ok {
			evCodes = append(evCodes, code)
		}
	}

	repeat := max(1, p.Repeat)

	// Wayland: wtype (for press) or ydotool (press/down/up)
	if sess == linuxSessionWayland {
		if p.Action == "press" && hasAnyTool("wtype") && len(xSyms) > 0 {
			var args []string
			allMods := true
			for _, tok := range tokens {
				if mod, isMod := linuxWtypeModifier(tok); isMod {
					args = append(args, "-M", mod)
				} else {
					allMods = false
					sym, _ := linuxX11KeySym(tok)
					args = append(args, "-k", sym)
				}
			}
			if !allMods {
				ok := true
				for r := 0; r < repeat; r++ {
					if err := exec.CommandContext(ctx, "wtype", args...).Run(); err != nil {
						ok = false
						break
					}
					if r < repeat-1 {
						if err := sleepCtx(ctx, 35*time.Millisecond); err != nil {
							return err
						}
					}
				}
				if ok {
					return nil
				}
			}
		}
		if hasAnyTool("ydotool") && len(evCodes) == len(tokens) {
			if err := runYdotoolKey(ctx, evCodes, p.Action, repeat); err == nil {
				return nil
			}
		}
	}

	if os.Getenv("DISPLAY") != "" && hasAnyTool("xdotool") {
		return runXdotoolKey(ctx, xSyms, p.Action, repeat)
	}
	if hasAnyTool("ydotool") && len(evCodes) == len(tokens) {
		return runYdotoolKey(ctx, evCodes, p.Action, repeat)
	}
	return errors.New("no keyboard backend available (install xdotool for X11 or wtype/ydotool for Wayland)")
}

func runXdotoolKey(ctx context.Context, syms []string, action string, repeat int) error {
	combo := strings.Join(syms, "+")
	for r := 0; r < repeat; r++ {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		var cmd *exec.Cmd
		switch action {
		case "down":
			args := append([]string{"keydown"}, syms...)
			cmd = exec.CommandContext(ctx, "xdotool", args...)
		case "up":
			rev := make([]string, 0, len(syms))
			for i := len(syms) - 1; i >= 0; i-- {
				rev = append(rev, syms[i])
			}
			args := append([]string{"keyup"}, rev...)
			cmd = exec.CommandContext(ctx, "xdotool", args...)
		default:
			cmd = exec.CommandContext(ctx, "xdotool", "key", combo)
		}
		if out, err := cmd.CombinedOutput(); err != nil {
			return fmt.Errorf("xdotool key %q failed: %w (%s)", combo, err, strings.TrimSpace(string(out)))
		}
		if r < repeat-1 {
			if err := sleepCtx(ctx, 35*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func runYdotoolKey(ctx context.Context, codes []int, action string, repeat int) error {
	for r := 0; r < repeat; r++ {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		var args []string
		args = append(args, "key")
		switch action {
		case "down":
			for _, c := range codes {
				args = append(args, fmt.Sprintf("%d:1", c))
			}
		case "up":
			for i := len(codes) - 1; i >= 0; i-- {
				args = append(args, fmt.Sprintf("%d:0", codes[i]))
			}
		default:
			for _, c := range codes {
				args = append(args, fmt.Sprintf("%d:1", c))
			}
			for i := len(codes) - 1; i >= 0; i-- {
				args = append(args, fmt.Sprintf("%d:0", codes[i]))
			}
		}
		if out, err := exec.CommandContext(ctx, "ydotool", args...).CombinedOutput(); err != nil {
			return fmt.Errorf("ydotool key failed: %w (%s)", err, strings.TrimSpace(string(out)))
		}
		if r < repeat-1 {
			if err := sleepCtx(ctx, 35*time.Millisecond); err != nil {
				return err
			}
		}
	}
	return nil
}

func (d *LinuxDriver) Launch(ctx context.Context, p protocol.LaunchParams) (string, error) {
	target := strings.TrimSpace(p.App)
	if target == "" {
		target = strings.TrimSpace(p.PackageName)
	}
	if target == "" {
		target = strings.TrimSpace(p.Component)
	}
	if target == "" {
		return "", errors.New("launch requires app")
	}

	if filepath.IsAbs(target) || len(p.Args) > 0 || hasAnyTool(target) {
		cmd := exec.Command(target, p.Args...)
		cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
		if err := cmd.Start(); err == nil {
			go func() { _ = cmd.Wait() }()
			return target, nil
		}
	}

	if hasAnyTool("gtk-launch") {
		desktopID := target
		if !strings.HasSuffix(desktopID, ".desktop") {
			desktopID += ".desktop"
		}
		if err := exec.CommandContext(ctx, "gtk-launch", desktopID).Run(); err == nil {
			return target, nil
		}
	}

	if hasAnyTool("xdg-open") && (strings.Contains(target, "://") || strings.HasPrefix(target, "/")) {
		if err := exec.CommandContext(ctx, "xdg-open", target).Run(); err == nil {
			return target, nil
		}
	}

	return "", fmt.Errorf("failed to launch %q", target)
}

func (d *LinuxDriver) OpenURL(ctx context.Context, url string) error {
	for _, tool := range []string{"xdg-open", "gio"} {
		if !hasAnyTool(tool) {
			continue
		}
		var cmd *exec.Cmd
		if tool == "gio" {
			cmd = exec.CommandContext(ctx, "gio", "open", url)
		} else {
			cmd = exec.CommandContext(ctx, "xdg-open", url)
		}
		if out, err := cmd.CombinedOutput(); err == nil {
			return nil
		} else if !hasAnyTool("gio") || tool == "gio" {
			return fmt.Errorf("%s failed: %w (%s)", tool, err, strings.TrimSpace(string(out)))
		}
	}
	return errors.New("cannot open URL: missing xdg-open or gio")
}

func splitFieldsKeepTail(line string, n int) []string {
	var fields []string
	i := 0
	for len(fields) < n-1 {
		for i < len(line) && (line[i] == ' ' || line[i] == '\t') {
			i++
		}
		if i >= len(line) {
			break
		}
		start := i
		for i < len(line) && line[i] != ' ' && line[i] != '\t' {
			i++
		}
		fields = append(fields, line[start:i])
	}
	for i < len(line) && (line[i] == ' ' || line[i] == '\t') {
		i++
	}
	if i < len(line) {
		fields = append(fields, line[i:])
	}
	return fields
}

func parseWmctrlList(raw, activeID string, hiddenIDs map[string]bool) []protocol.WindowInfoDto {
	var out []protocol.WindowInfoDto
	normActive := normalizeWindowID(activeID)
	for _, line := range strings.Split(raw, "\n") {
		if strings.TrimSpace(line) == "" {
			continue
		}
		// wmctrl -l -G -p: ID desktop PID x y w h host title...
		cols := splitFieldsKeepTail(line, 9)
		if len(cols) < 8 {
			continue
		}
		id := normalizeWindowID(cols[0])
		pid, _ := strconv.Atoi(cols[2])
		x, _ := strconv.Atoi(cols[3])
		y, _ := strconv.Atoi(cols[4])
		w, _ := strconv.Atoi(cols[5])
		h, _ := strconv.Atoi(cols[6])
		title := ""
		if len(cols) >= 9 {
			title = strings.TrimSpace(cols[8])
		}
		out = append(out, protocol.WindowInfoDto{
			ID:        id,
			PID:       pid,
			Title:     title,
			Bounds:    protocol.BoundsDto{Left: x, Top: y, Right: x + w, Bottom: y + h},
			Focused:   normActive != "" && id == normActive,
			Minimized: hiddenIDs[id],
		})
	}
	return out
}

func (d *LinuxDriver) ListWindows(ctx context.Context) ([]protocol.WindowInfoDto, error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return nil, err
	}

	if sess == linuxSessionWayland {
		if hasAnyTool("swaymsg") {
			if out, err := runQuickCmd(2*time.Second, "swaymsg", "-t", "get_tree"); err == nil {
				_, wins, _ := parseSwayTree([]byte(out), true)
				if len(wins) > 0 {
					return wins, nil
				}
			}
		}
		if hasAnyTool("hyprctl") {
			if out, err := runQuickCmd(2*time.Second, "hyprctl", "clients", "-j"); err == nil {
				wins := parseHyprClients([]byte(out))
				if len(wins) > 0 {
					return wins, nil
				}
			}
		}
	}

	activeID := getX11ActiveWindowID()
	if os.Getenv("DISPLAY") != "" && hasAnyTool("wmctrl") {
		out, err := exec.CommandContext(ctx, "wmctrl", "-l", "-G", "-p").Output()
		if err == nil {
			hidden := make(map[string]bool)
			wins := parseWmctrlList(string(out), activeID, hidden)
			if hasAnyTool("xprop") {
				for i := range wins {
					if propOut, perr := runQuickCmd(500*time.Millisecond, "xprop", "-id", wins[i].ID, "_NET_WM_STATE"); perr == nil {
						if strings.Contains(propOut, "_NET_WM_STATE_HIDDEN") {
							wins[i].Minimized = true
						}
					}
				}
			}
			return wins, nil
		}
	}

	if os.Getenv("DISPLAY") != "" && hasAnyTool("xdotool") {
		out, err := exec.CommandContext(ctx, "xdotool", "search", "--onlyvisible", "--name", ".").Output()
		if err == nil {
			wins := make([]protocol.WindowInfoDto, 0)
			for _, idRaw := range strings.Fields(string(out)) {
				id := normalizeWindowID(idRaw)
				titleBytes, _ := exec.CommandContext(ctx, "xdotool", "getwindowname", idRaw).Output()
				title := strings.TrimSpace(string(titleBytes))
				if title == "" {
					continue
				}
				pidBytes, _ := exec.CommandContext(ctx, "xdotool", "getwindowpid", idRaw).Output()
				pid, _ := strconv.Atoi(strings.TrimSpace(string(pidBytes)))
				geomBytes, _ := exec.CommandContext(ctx, "xdotool", "getwindowgeometry", "--shell", idRaw).Output()
				b := parseXdotoolWindowGeom(string(geomBytes))
				wins = append(wins, protocol.WindowInfoDto{
					ID:      id,
					PID:     pid,
					Title:   title,
					Bounds:  b,
					Focused: activeID != "" && id == activeID,
				})
			}
			return wins, nil
		}
	}

	return nil, errors.New("window listing unavailable (install wmctrl or xdotool on X11, or use Sway/Hyprland on Wayland)")
}

func parseXdotoolWindowGeom(raw string) protocol.BoundsDto {
	var x, y, w, h int
	for _, line := range strings.Split(raw, "\n") {
		k, v, ok := strings.Cut(strings.TrimSpace(line), "=")
		if !ok {
			continue
		}
		n, _ := strconv.Atoi(v)
		switch k {
		case "X":
			x = n
		case "Y":
			y = n
		case "WIDTH":
			w = n
		case "HEIGHT":
			h = n
		}
	}
	return protocol.BoundsDto{Left: x, Top: y, Right: x + w, Bottom: y + h}
}

func (d *LinuxDriver) FocusWindow(ctx context.Context, p protocol.WindowsParams) (protocol.WindowInfoDto, error) {
	wins, err := d.ListWindows(ctx)
	if err != nil {
		return protocol.WindowInfoDto{}, err
	}
	match, ok := matchWindow(wins, p)
	if !ok {
		return protocol.WindowInfoDto{}, fmt.Errorf("%w: matching window not found", protocol.CauseTargetNotFound)
	}

	sess := detectLinuxSession()
	if sess == linuxSessionWayland {
		if hasAnyTool("swaymsg") {
			if err := exec.CommandContext(ctx, "swaymsg", fmt.Sprintf("[con_id=%s]", match.ID), "focus").Run(); err == nil {
				match.Focused = true
				return match, nil
			}
		}
		if hasAnyTool("hyprctl") && strings.HasPrefix(match.ID, "0x") {
			if err := exec.CommandContext(ctx, "hyprctl", "dispatch", "focuswindow", "address:"+match.ID).Run(); err == nil {
				match.Focused = true
				return match, nil
			}
		}
	}

	if hasAnyTool("wmctrl") {
		if err := exec.CommandContext(ctx, "wmctrl", "-i", "-a", match.ID).Run(); err == nil {
			match.Focused = true
			return match, nil
		}
	}
	if hasAnyTool("xdotool") {
		if err := exec.CommandContext(ctx, "xdotool", "windowactivate", "--sync", match.ID).Run(); err == nil {
			match.Focused = true
			return match, nil
		}
	}
	return protocol.WindowInfoDto{}, errors.New("unable to focus window (install wmctrl or xdotool)")
}

func (d *LinuxDriver) GetClipboard(ctx context.Context) (string, error) {
	sess, err := d.ensureDisplay()
	if err != nil {
		return "", err
	}
	if sess == linuxSessionWayland && hasAnyTool("wl-paste") {
		out, err := exec.CommandContext(ctx, "wl-paste", "--no-newline").CombinedOutput()
		if err == nil {
			return string(out), nil
		}
		if strings.Contains(string(out), "Nothing is copied") || strings.Contains(string(out), "No selection") {
			return "", nil
		}
	}
	if hasAnyTool("xclip") {
		out, err := exec.CommandContext(ctx, "xclip", "-o", "-selection", "clipboard").CombinedOutput()
		if err == nil {
			return string(out), nil
		}
		if strings.Contains(string(out), "target STRING not available") || strings.Contains(string(out), "Error: target") {
			return "", nil
		}
	}
	if hasAnyTool("xsel") {
		out, err := exec.CommandContext(ctx, "xsel", "-ob").Output()
		if err == nil {
			return string(out), nil
		}
	}
	return "", errors.New("clipboard read unavailable (install wl-clipboard for Wayland or xclip/xsel for X11)")
}

func (d *LinuxDriver) SetClipboard(ctx context.Context, text string) error {
	sess, err := d.ensureDisplay()
	if err != nil {
		return err
	}
	// Do not capture stdout/stderr on clipboard owners (wl-copy/xclip fork background owners).
	if sess == linuxSessionWayland && hasAnyTool("wl-copy") {
		cmd := exec.CommandContext(ctx, "wl-copy")
		cmd.Stdin = strings.NewReader(text)
		if err := cmd.Run(); err == nil {
			return nil
		}
	}
	if hasAnyTool("xclip") {
		cmd := exec.CommandContext(ctx, "xclip", "-i", "-selection", "clipboard")
		cmd.Stdin = strings.NewReader(text)
		if err := cmd.Run(); err == nil {
			return nil
		}
	}
	if hasAnyTool("xsel") {
		cmd := exec.CommandContext(ctx, "xsel", "-ib")
		cmd.Stdin = strings.NewReader(text)
		if err := cmd.Run(); err == nil {
			return nil
		}
	}
	return errors.New("clipboard write unavailable (install wl-clipboard for Wayland or xclip/xsel for X11)")
}

func parsePactlMonitor(sourcesOut, defaultSink string) string {
	sink := strings.TrimSpace(defaultSink)
	if sink != "" {
		want := sink + ".monitor"
		for _, line := range strings.Split(sourcesOut, "\n") {
			fields := strings.Fields(line)
			if len(fields) >= 2 && fields[1] == want {
				return want
			}
		}
	}
	for _, line := range strings.Split(sourcesOut, "\n") {
		fields := strings.Fields(line)
		if len(fields) >= 2 && strings.HasSuffix(fields[1], ".monitor") {
			return fields[1]
		}
	}
	if sink != "" {
		return sink + ".monitor"
	}
	return ""
}

func findPulseMonitorSource() string {
	if !hasAnyTool("pactl") {
		return ""
	}
	defSink, _ := runQuickCmd(1200*time.Millisecond, "pactl", "get-default-sink")
	sources, _ := runQuickCmd(1200*time.Millisecond, "pactl", "list", "short", "sources")
	return parsePactlMonitor(sources, defSink)
}

func (d *LinuxDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	if durationSec < 1 {
		durationSec = 1
	}
	if durationSec > 60 {
		durationSec = 60
	}

	if source == "internal" {
		monitor := findPulseMonitorSource()
		if hasAnyTool("parec") && monitor != "" {
			if pcm, err := recordParecPCM(ctx, monitor, durationSec); err == nil {
				wav, mono := pcm16ToWav44100(pcm, 44100, 1)
				return makeAudioResult("internal", durationSec, wav, mono), nil
			}
		}
		if hasAnyTool("pw-record") {
			args := []string{"-P", "{ stream.capture.sink=true }", "--rate=44100", "--channels=1", "--format=s16"}
			if wav, mono, err := recordFileTimed(ctx, durationSec, "pw-record", args...); err == nil {
				return makeAudioResult("internal", durationSec, wav, mono), nil
			}
		}
		if hasAnyTool("ffmpeg") && monitor != "" {
			if wav, mono, err := recordFfmpegToWav(ctx, "pulse", monitor, durationSec); err == nil {
				return makeAudioResult("internal", durationSec, wav, mono), nil
			}
		}
		return protocol.AudioCaptureResult{}, errors.New("internal desktop audio capture unavailable (requires PulseAudio/PipeWire monitor with parec/pactl, pw-record, or ffmpeg)")
	}

	// Microphone capture
	if hasAnyTool("parec") {
		if pcm, err := recordParecPCM(ctx, "", durationSec); err == nil {
			wav, mono := pcm16ToWav44100(pcm, 44100, 1)
			return makeAudioResult("mic", durationSec, wav, mono), nil
		}
	}
	if hasAnyTool("pw-record") {
		if wav, mono, err := recordFileTimed(ctx, durationSec, "pw-record", "--rate=44100", "--channels=1", "--format=s16"); err == nil {
			return makeAudioResult("mic", durationSec, wav, mono), nil
		}
	}
	if hasAnyTool("arecord") {
		tmpFile, err := os.CreateTemp("", "omnipilot-mic-*.wav")
		if err == nil {
			tmpPath := tmpFile.Name()
			_ = tmpFile.Close()
			defer os.Remove(tmpPath)
			rctx, cancel := context.WithTimeout(ctx, time.Duration(durationSec+3)*time.Second)
			defer cancel()
			cmd := exec.CommandContext(rctx, "arecord", "-q", "-f", "S16_LE", "-r", "44100", "-c", "1", "-d", strconv.Itoa(durationSec), "-t", "wav", tmpPath)
			if err := cmd.Run(); err == nil {
				if raw, rerr := os.ReadFile(tmpPath); rerr == nil {
					if wav, mono, nerr := normalizeWavTo44100Mono16(raw); nerr == nil {
						return makeAudioResult("mic", durationSec, wav, mono), nil
					}
				}
			}
		}
	}
	if hasAnyTool("ffmpeg") {
		if wav, mono, err := recordFfmpegToWav(ctx, "pulse", "default", durationSec); err == nil {
			return makeAudioResult("mic", durationSec, wav, mono), nil
		}
	}
	return protocol.AudioCaptureResult{}, errors.New("microphone audio capture unavailable (install parec, pw-record, arecord, or ffmpeg)")
}

func recordParecPCM(ctx context.Context, device string, durationSec int) ([]byte, error) {
	args := []string{"--rate=44100", "--channels=1", "--format=s16le", "--raw"}
	if device != "" {
		args = append(args, "-d", device)
	}
	rctx, cancel := context.WithTimeout(ctx, time.Duration(durationSec)*time.Second+300*time.Millisecond)
	defer cancel()

	cmd := exec.CommandContext(rctx, "parec", args...)
	var buf bytes.Buffer
	cmd.Stdout = &buf
	_ = cmd.Run()

	targetBytes := 44100 * 2 * durationSec
	pcm := buf.Bytes()
	if len(pcm) > targetBytes {
		pcm = pcm[:targetBytes]
	}
	if len(pcm) < 4 {
		return nil, errors.New("parec produced no audio data")
	}
	return pcm, nil
}

func recordFileTimed(ctx context.Context, durationSec int, bin string, baseArgs ...string) ([]byte, []byte, error) {
	tmpFile, err := os.CreateTemp("", "omnipilot-rec-*.wav")
	if err != nil {
		return nil, nil, err
	}
	tmpPath := tmpFile.Name()
	_ = tmpFile.Close()
	defer os.Remove(tmpPath)

	args := append(append([]string{}, baseArgs...), tmpPath)
	rctx, cancel := context.WithTimeout(ctx, time.Duration(durationSec)*time.Second)
	defer cancel()
	cmd := exec.CommandContext(rctx, bin, args...)
	cmd.Cancel = func() error {
		if cmd.Process != nil {
			return cmd.Process.Signal(syscall.SIGINT)
		}
		return nil
	}
	cmd.WaitDelay = 800 * time.Millisecond
	_ = cmd.Run()

	raw, err := os.ReadFile(tmpPath)
	if err != nil {
		return nil, nil, err
	}
	return normalizeWavTo44100Mono16(raw)
}

func (d *LinuxDriver) RunShell(ctx context.Context, p protocol.ShellParams) (protocol.ShellResult, error) {
	return runPosixShell(ctx, p, "sh")
}

func ShowConfirmDialog(ctx context.Context, title, description string) bool {
	if detectLinuxSession() == linuxSessionNone {
		return false
	}
	fullTitle := "OmniPilot Approval — " + title
	if hasAnyTool("zenity") {
		err := exec.CommandContext(ctx, "zenity", "--question", "--title="+fullTitle, "--text="+description, "--no-markup", "--timeout=25").Run()
		return err == nil
	}
	if hasAnyTool("kdialog") {
		err := exec.CommandContext(ctx, "kdialog", "--title", fullTitle, "--yesno", description).Run()
		return err == nil
	}
	if hasAnyTool("yad") {
		err := exec.CommandContext(ctx, "yad", "--question", "--title="+fullTitle, "--text="+description, "--timeout=25").Run()
		return err == nil
	}
	return false
}

func StartGlobalHotkeyMonitor(ctx context.Context, onTogglePause func(), onDisconnect func()) {
	// Interactive terminal safety controls ('p' / 'q' / Ctrl+C in main.go) remain active on Linux.
}
