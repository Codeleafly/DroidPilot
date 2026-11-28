package protocol

import (
	"encoding/json"
	"fmt"
	"math"
	"strings"
)

const (
	MaxDurationMs     = 60_000
	MaxComboSteps     = 50
	MaxGestureStrokes = 10
)

var modifierKeys = map[string]bool{
	"CTRL": true, "LCTRL": true, "RCTRL": true,
	"ALT": true, "LALT": true, "RALT": true,
	"SHIFT": true, "LSHIFT": true, "RSHIFT": true,
	"META": true, "LWIN": true, "RWIN": true,
}

var keyAliases = map[string]string{
	"CONTROL": "CTRL",
	"OPTION":  "ALT",
	"WIN":     "META",
	"SUPER":   "META",
	"CMD":     "META",
	"COMMAND": "META",
	"ESC":     "ESCAPE",
	"RETURN":  "ENTER",
	"DEL":     "DELETE",
	"INS":     "INSERT",
	"PGUP":    "PAGE_UP",
	"PGDN":    "PAGE_DOWN",
	"PRTSC":   "PRINT_SCREEN",
	"PRINTSCREEN": "PRINT_SCREEN",
	"-":       "MINUS",
	"=":       "EQUALS",
	"[":       "LEFT_BRACKET",
	"]":       "RIGHT_BRACKET",
	"\\":      "BACKSLASH",
	";":       "SEMICOLON",
	"'":       "APOSTROPHE",
	"`":       "GRAVE",
	",":       "COMMA",
	".":       "PERIOD",
	"/":       "SLASH",
}

var allowedKeys = buildAllowedKeys()

func buildAllowedKeys() map[string]bool {
	m := map[string]bool{
		"HOME": true, "BACK": true, "RECENTS": true, "NOTIFICATIONS": true,
		"QUICK_SETTINGS": true, "POWER_DIALOG": true, "ENTER": true, "LOCK_SCREEN": true,
		"TAKE_SCREENSHOT": true, "DPAD_UP": true, "DPAD_DOWN": true, "DPAD_LEFT": true,
		"DPAD_RIGHT": true, "DPAD_CENTER": true, "TAB": true, "ESCAPE": true,
		"UP": true, "DOWN": true, "LEFT": true, "RIGHT": true,
		"SPACE": true, "BACKSPACE": true, "DELETE": true, "INSERT": true,
		"END": true, "PAGE_UP": true, "PAGE_DOWN": true,
		"CAPS_LOCK": true, "NUM_LOCK": true, "SCROLL_LOCK": true,
		"PRINT_SCREEN": true, "PAUSE": true, "MENU": true, "APPS": true,
		"NUMPAD_ADD": true, "NUMPAD_SUB": true, "NUMPAD_MUL": true,
		"NUMPAD_DIV": true, "NUMPAD_DECIMAL": true, "NUMPAD_ENTER": true,
		"MINUS": true, "EQUALS": true, "PLUS": true,
		"LEFT_BRACKET": true, "RIGHT_BRACKET": true, "BACKSLASH": true,
		"SEMICOLON": true, "APOSTROPHE": true, "GRAVE": true,
		"COMMA": true, "PERIOD": true, "SLASH": true,
		"VOLUME_UP": true, "VOLUME_DOWN": true, "VOLUME_MUTE": true,
		"MEDIA_PLAY_PAUSE": true, "MEDIA_NEXT": true, "MEDIA_PREV": true, "MEDIA_STOP": true,
	}
	for k := range modifierKeys {
		m[k] = true
	}
	for i := 1; i <= 24; i++ {
		m[fmt.Sprintf("F%d", i)] = true
	}
	for c := 'A'; c <= 'Z'; c++ {
		m[string(c)] = true
	}
	for c := '0'; c <= '9'; c++ {
		m[string(c)] = true
		m["NUMPAD_"+string(c)] = true
	}
	return m
}

func IsModifierKey(tok string) bool {
	return modifierKeys[tok]
}

func ParseKeyCombo(raw string) ([]string, string, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return nil, "", fmt.Errorf("key must be a non-empty string")
	}
	parts := strings.Split(trimmed, "+")
	if len(parts) > 5 {
		return nil, "", fmt.Errorf("key combination supports at most 5 keys")
	}

	seenMods := make(map[string]bool)
	var mods []string
	var primary []string

	for _, part := range parts {
		p := strings.TrimSpace(part)
		if p == "" {
			return nil, "", fmt.Errorf("invalid key syntax %q", raw)
		}
		upper := strings.ToUpper(p)
		if alias, ok := keyAliases[upper]; ok {
			upper = alias
		}
		if !allowedKeys[upper] {
			return nil, "", fmt.Errorf("unknown key token %q in %q", p, raw)
		}
		if modifierKeys[upper] {
			if !seenMods[upper] {
				seenMods[upper] = true
				mods = append(mods, upper)
			}
		} else {
			primary = append(primary, upper)
		}
	}

	if len(primary) > 1 {
		return nil, "", fmt.Errorf("invalid key combo %q: at most one non-modifier key allowed", raw)
	}
	ordered := append(mods, primary...)
	return ordered, strings.Join(ordered, "+"), nil
}

type TapParams struct {
	X          int  `json:"x"`
	Y          int  `json:"y"`
	DurationMs int  `json:"durationMs"`
	Human      bool `json:"human"`
	Jitter     int  `json:"jitter"`
}

type ClickParams struct {
	X          int    `json:"x"`
	Y          int    `json:"y"`
	Button     string `json:"button"`
	Clicks     int    `json:"clicks"`
	DurationMs int    `json:"durationMs"`
	Human      bool   `json:"human"`
	Jitter     int    `json:"jitter"`
}

type MoveParams struct {
	X          *int         `json:"x,omitempty"`
	Y          *int         `json:"y,omitempty"`
	Waypoints  [][2]float64 `json:"waypoints,omitempty"`
	DurationMs int          `json:"durationMs"`
	Curve      *int         `json:"curve,omitempty"`
	Human      bool         `json:"human"`
	Jitter     int          `json:"jitter"`
}

type ScrollParams struct {
	X          *int   `json:"x,omitempty"`
	Y          *int   `json:"y,omitempty"`
	Direction  string `json:"direction,omitempty"`
	Amount     int    `json:"amount"`
	Dx         *int   `json:"dx,omitempty"`
	Dy         *int   `json:"dy,omitempty"`
	DurationMs int    `json:"durationMs"`
	Human      bool   `json:"human"`
}

type SwipeParams struct {
	X1         int  `json:"x1"`
	Y1         int  `json:"y1"`
	X2         int  `json:"x2"`
	Y2         int  `json:"y2"`
	DurationMs int  `json:"durationMs"`
	Curve      *int `json:"curve,omitempty"`
	Human      bool `json:"human"`
	Jitter     int  `json:"jitter"`
}

type PinchParams struct {
	X          int     `json:"x"`
	Y          int     `json:"y"`
	Scale      float64 `json:"scale"`
	Spread     int     `json:"spread"`
	DurationMs int     `json:"durationMs"`
}

type MultiTapParams struct {
	Points     [][2]float64 `json:"points"`
	DurationMs int          `json:"durationMs"`
	StaggerMs  int          `json:"staggerMs"`
	Human      bool         `json:"human"`
	Jitter     int          `json:"jitter"`
}

type TwoFingerSwipeParams struct {
	X1         int  `json:"x1"`
	Y1         int  `json:"y1"`
	X2         int  `json:"x2"`
	Y2         int  `json:"y2"`
	Spacing    int  `json:"spacing"`
	DurationMs int  `json:"durationMs"`
	Human      bool `json:"human"`
	Jitter     int  `json:"jitter"`
}

type RotateParams struct {
	X          int     `json:"x"`
	Y          int     `json:"y"`
	Angle      float64 `json:"angle"`
	Radius     int     `json:"radius"`
	StartAngle float64 `json:"startAngle"`
	DurationMs int     `json:"durationMs"`
	Human      bool    `json:"human"`
}

type JoystickButton struct {
	X          int `json:"x"`
	Y          int `json:"y"`
	AtMs       int `json:"atMs"`
	DurationMs int `json:"durationMs"`
}

type JoystickParams struct {
	X         int              `json:"x"`
	Y         int              `json:"y"`
	Angle     *float64         `json:"angle,omitempty"`
	Distance  *int             `json:"distance,omitempty"`
	Dx        *int             `json:"dx,omitempty"`
	Dy        *int             `json:"dy,omitempty"`
	Waypoints [][2]float64     `json:"waypoints,omitempty"`
	MoveMs    *int             `json:"moveMs,omitempty"`
	HoldMs    int              `json:"holdMs"`
	Buttons   []JoystickButton `json:"buttons,omitempty"`
	Human     bool             `json:"human"`
	Jitter    int              `json:"jitter"`
}

type GestureStroke struct {
	ID            string       `json:"id,omitempty"`
	ContinuesFrom string       `json:"continuesFrom,omitempty"`
	Points        [][2]float64 `json:"points"`
	StartMs       int          `json:"startMs"`
	DurationMs    int          `json:"durationMs"`
	Smooth        bool         `json:"smooth"`
	WillContinue  bool         `json:"willContinue"`
}

type GestureSegment struct {
	Strokes []GestureStroke `json:"strokes"`
}

type GestureParams struct {
	Strokes  []GestureStroke  `json:"strokes,omitempty"`
	Segments []GestureSegment `json:"segments,omitempty"`
}

type ComboStep struct {
	Type       string           `json:"type"`
	X          *int             `json:"x,omitempty"`
	Y          *int             `json:"y,omitempty"`
	X1         *int             `json:"x1,omitempty"`
	Y1         *int             `json:"y1,omitempty"`
	X2         *int             `json:"x2,omitempty"`
	Y2         *int             `json:"y2,omitempty"`
	Button     string           `json:"button,omitempty"`
	Clicks     *int             `json:"clicks,omitempty"`
	Waypoints  [][2]float64     `json:"waypoints,omitempty"`
	Direction  string           `json:"direction,omitempty"`
	Amount     *int             `json:"amount,omitempty"`
	Dx         *int             `json:"dx,omitempty"`
	Dy         *int             `json:"dy,omitempty"`
	DurationMs *int             `json:"durationMs,omitempty"`
	Curve      *int             `json:"curve,omitempty"`
	Human      bool             `json:"human"`
	Jitter     *int             `json:"jitter,omitempty"`
	Points     [][2]float64     `json:"points,omitempty"`
	StaggerMs  int              `json:"staggerMs"`
	Key        string           `json:"key,omitempty"`
	Action     string           `json:"action,omitempty"`
	Repeat     *int             `json:"repeat,omitempty"`
	Angle      *float64         `json:"angle,omitempty"`
	Distance   *int             `json:"distance,omitempty"`
	MoveMs     *int             `json:"moveMs,omitempty"`
	HoldMs     *int             `json:"holdMs,omitempty"`
	Buttons    []JoystickButton `json:"buttons,omitempty"`
}

type ComboParams struct {
	Steps      []ComboStep `json:"steps,omitempty"`
	X          *int        `json:"x,omitempty"`
	Y          *int        `json:"y,omitempty"`
	Count      *int        `json:"count,omitempty"`
	IntervalMs *int        `json:"intervalMs,omitempty"`
	DurationMs *int        `json:"durationMs,omitempty"`
	Jitter     *int        `json:"jitter,omitempty"`
	Human      bool        `json:"human"`
}

type TypeParams struct {
	Text    string `json:"text"`
	Clear   bool   `json:"clear"`
	Submit  bool   `json:"submit"`
	Mode    string `json:"mode"`
	DelayMs int    `json:"delayMs"`
}

type KeyParams struct {
	Key    string   `json:"key"`
	Keys   []string `json:"keys,omitempty"`
	Action string   `json:"action"`
	Repeat int      `json:"repeat"`
	Human  bool     `json:"human"`
}

type LaunchParams struct {
	PackageName string   `json:"packageName,omitempty"`
	Component   string   `json:"component,omitempty"`
	App         string   `json:"app,omitempty"`
	Args        []string `json:"args,omitempty"`
}

type ClipboardParams struct {
	Action string `json:"action"`
	Text   string `json:"text,omitempty"`
}

type WindowsParams struct {
	Action string `json:"action"`
	ID     string `json:"id,omitempty"`
	Title  string `json:"title,omitempty"`
	PID    int    `json:"pid,omitempty"`
}

type ShellParams struct {
	Command   string `json:"command"`
	Cwd       string `json:"cwd,omitempty"`
	Shell     string `json:"shell,omitempty"`
	TimeoutMs int    `json:"timeoutMs"`
}

type ScreenshotParams struct {
	IncludeUi bool   `json:"includeUi"`
	Method    string `json:"method"`
}

type UiTreeParams struct {
	IncludeAll *bool `json:"includeAll,omitempty"`
}

type AudioParams struct {
	DurationSec int    `json:"durationSec"`
	Source      string `json:"source"`
}

type FilesParams struct {
	Path   string `json:"path"`
	Sha256 string `json:"sha256,omitempty"`
}

func decodeRaw(raw json.RawMessage, dst any) error {
	if len(raw) == 0 || string(raw) == "null" {
		raw = []byte("{}")
	}
	return json.Unmarshal(raw, dst)
}

func checkCoord(v int, name string) error {
	if v < 0 || v > 100_000 {
		return fmt.Errorf("%s (%d) must be in [0, 100000]", name, v)
	}
	return nil
}

func checkPoint(pt [2]float64, name string) error {
	if math.IsNaN(pt[0]) || math.IsInf(pt[0], 0) || math.IsNaN(pt[1]) || math.IsInf(pt[1], 0) {
		return fmt.Errorf("%s contains non-finite coordinate", name)
	}
	if pt[0] < 0 || pt[0] > 100_000 || pt[1] < 0 || pt[1] > 100_000 {
		return fmt.Errorf("%s point out of [0, 100000]", name)
	}
	return nil
}

func ParseTap(raw json.RawMessage, isLongPress bool) (TapParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return TapParams{}, err
	}
	if _, ok := m["x"]; !ok {
		return TapParams{}, fmt.Errorf("missing required parameter x")
	}
	if _, ok := m["y"]; !ok {
		return TapParams{}, fmt.Errorf("missing required parameter y")
	}
	p := TapParams{DurationMs: 50}
	if isLongPress {
		p.DurationMs = 600
	}
	if err := decodeRaw(raw, &p); err != nil {
		return TapParams{}, err
	}
	if err := checkCoord(p.X, "x"); err != nil {
		return TapParams{}, err
	}
	if err := checkCoord(p.Y, "y"); err != nil {
		return TapParams{}, err
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return TapParams{}, fmt.Errorf("durationMs must be in 1..%d", MaxDurationMs)
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return TapParams{}, fmt.Errorf("jitter must be in 0..200")
	}
	return p, nil
}

func ParseClick(raw json.RawMessage) (ClickParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return ClickParams{}, err
	}
	if _, ok := m["x"]; !ok {
		return ClickParams{}, fmt.Errorf("missing required parameter x")
	}
	if _, ok := m["y"]; !ok {
		return ClickParams{}, fmt.Errorf("missing required parameter y")
	}
	p := ClickParams{Button: "left", Clicks: 1, DurationMs: 50}
	if err := decodeRaw(raw, &p); err != nil {
		return ClickParams{}, err
	}
	if err := checkCoord(p.X, "x"); err != nil {
		return ClickParams{}, err
	}
	if err := checkCoord(p.Y, "y"); err != nil {
		return ClickParams{}, err
	}
	switch p.Button {
	case "left", "right", "middle":
	default:
		return ClickParams{}, fmt.Errorf("invalid button %q", p.Button)
	}
	if p.Clicks < 1 || p.Clicks > 5 {
		return ClickParams{}, fmt.Errorf("clicks must be in 1..5")
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return ClickParams{}, fmt.Errorf("durationMs must be in 1..%d", MaxDurationMs)
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return ClickParams{}, fmt.Errorf("jitter must be in 0..200")
	}
	return p, nil
}

func ParseMove(raw json.RawMessage) (MoveParams, error) {
	p := MoveParams{DurationMs: 250}
	if err := decodeRaw(raw, &p); err != nil {
		return MoveParams{}, err
	}
	hasXY := p.X != nil && p.Y != nil
	hasWay := len(p.Waypoints) > 0
	if hasXY == hasWay {
		return MoveParams{}, fmt.Errorf("move requires either (x, y) or waypoints")
	}
	if hasXY {
		if err := checkCoord(*p.X, "x"); err != nil {
			return MoveParams{}, err
		}
		if err := checkCoord(*p.Y, "y"); err != nil {
			return MoveParams{}, err
		}
	} else {
		if len(p.Waypoints) > 100 {
			return MoveParams{}, fmt.Errorf("waypoints max 100")
		}
		for i, pt := range p.Waypoints {
			if err := checkPoint(pt, fmt.Sprintf("waypoints[%d]", i)); err != nil {
				return MoveParams{}, err
			}
		}
	}
	if p.DurationMs < 0 || p.DurationMs > MaxDurationMs {
		return MoveParams{}, fmt.Errorf("durationMs out of range")
	}
	if p.Curve != nil && (*p.Curve < -2000 || *p.Curve > 2000) {
		return MoveParams{}, fmt.Errorf("curve must be in -2000..2000")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return MoveParams{}, fmt.Errorf("jitter must be in 0..200")
	}
	return p, nil
}

func ParseScroll(raw json.RawMessage) (ScrollParams, error) {
	p := ScrollParams{Amount: 3, DurationMs: 200}
	if err := decodeRaw(raw, &p); err != nil {
		return ScrollParams{}, err
	}
	if (p.X == nil) != (p.Y == nil) {
		return ScrollParams{}, fmt.Errorf("scroll requires both x and y when positioning")
	}
	if p.X != nil {
		if err := checkCoord(*p.X, "x"); err != nil {
			return ScrollParams{}, err
		}
		if err := checkCoord(*p.Y, "y"); err != nil {
			return ScrollParams{}, err
		}
	}
	if p.Direction == "" && p.Dx == nil && p.Dy == nil {
		return ScrollParams{}, fmt.Errorf("scroll requires direction or dx/dy")
	}
	if p.Direction != "" {
		switch p.Direction {
		case "up", "down", "left", "right":
		default:
			return ScrollParams{}, fmt.Errorf("invalid scroll direction %q", p.Direction)
		}
		if p.Amount < 1 || p.Amount > 100 {
			return ScrollParams{}, fmt.Errorf("amount must be in 1..100")
		}
	}
	if p.Dx != nil && (*p.Dx < -100 || *p.Dx > 100) {
		return ScrollParams{}, fmt.Errorf("dx must be in -100..100")
	}
	if p.Dy != nil && (*p.Dy < -100 || *p.Dy > 100) {
		return ScrollParams{}, fmt.Errorf("dy must be in -100..100")
	}
	if p.DurationMs < 0 || p.DurationMs > MaxDurationMs {
		return ScrollParams{}, fmt.Errorf("durationMs out of range")
	}
	return p, nil
}

func ParseSwipe(raw json.RawMessage) (SwipeParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return SwipeParams{}, err
	}
	for _, k := range []string{"x1", "y1", "x2", "y2"} {
		if _, ok := m[k]; !ok {
			return SwipeParams{}, fmt.Errorf("missing required %s", k)
		}
	}
	p := SwipeParams{DurationMs: 300}
	if err := decodeRaw(raw, &p); err != nil {
		return SwipeParams{}, err
	}
	for _, c := range []struct {
		v int
		n string
	}{{p.X1, "x1"}, {p.Y1, "y1"}, {p.X2, "x2"}, {p.Y2, "y2"}} {
		if err := checkCoord(c.v, c.n); err != nil {
			return SwipeParams{}, err
		}
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return SwipeParams{}, fmt.Errorf("durationMs out of range")
	}
	if p.Curve != nil && (*p.Curve < -2000 || *p.Curve > 2000) {
		return SwipeParams{}, fmt.Errorf("curve out of range")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return SwipeParams{}, fmt.Errorf("jitter out of range")
	}
	return p, nil
}

func ParsePinch(raw json.RawMessage) (PinchParams, error) {
	p := PinchParams{Spread: 250, DurationMs: 350}
	if err := decodeRaw(raw, &p); err != nil {
		return PinchParams{}, err
	}
	if err := checkCoord(p.X, "x"); err != nil {
		return PinchParams{}, err
	}
	if err := checkCoord(p.Y, "y"); err != nil {
		return PinchParams{}, err
	}
	if math.IsNaN(p.Scale) || p.Scale < 0.05 || p.Scale > 20.0 {
		return PinchParams{}, fmt.Errorf("scale must be in 0.05..20")
	}
	if p.Spread < 10 || p.Spread > 10_000 {
		return PinchParams{}, fmt.Errorf("spread out of range")
	}
	if p.DurationMs < 10 || p.DurationMs > MaxDurationMs {
		return PinchParams{}, fmt.Errorf("durationMs out of range")
	}
	return p, nil
}

func ParseMultiTap(raw json.RawMessage) (MultiTapParams, error) {
	p := MultiTapParams{DurationMs: 50}
	if err := decodeRaw(raw, &p); err != nil {
		return MultiTapParams{}, err
	}
	if len(p.Points) < 2 || len(p.Points) > MaxGestureStrokes {
		return MultiTapParams{}, fmt.Errorf("multi_tap requires 2..%d points", MaxGestureStrokes)
	}
	for i, pt := range p.Points {
		if err := checkPoint(pt, fmt.Sprintf("points[%d]", i)); err != nil {
			return MultiTapParams{}, err
		}
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return MultiTapParams{}, fmt.Errorf("durationMs out of range")
	}
	if p.StaggerMs < 0 || p.StaggerMs > 5000 {
		return MultiTapParams{}, fmt.Errorf("staggerMs out of range")
	}
	return p, nil
}

func ParseTwoFingerSwipe(raw json.RawMessage) (TwoFingerSwipeParams, error) {
	p := TwoFingerSwipeParams{Spacing: 140, DurationMs: 350}
	if err := decodeRaw(raw, &p); err != nil {
		return TwoFingerSwipeParams{}, err
	}
	for _, c := range []struct {
		v int
		n string
	}{{p.X1, "x1"}, {p.Y1, "y1"}, {p.X2, "x2"}, {p.Y2, "y2"}} {
		if err := checkCoord(c.v, c.n); err != nil {
			return TwoFingerSwipeParams{}, err
		}
	}
	if p.Spacing < 10 || p.Spacing > 2000 {
		return TwoFingerSwipeParams{}, fmt.Errorf("spacing must be in 10..2000")
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return TwoFingerSwipeParams{}, fmt.Errorf("durationMs out of range")
	}
	return p, nil
}

func ParseRotate(raw json.RawMessage) (RotateParams, error) {
	p := RotateParams{Radius: 200, DurationMs: 400}
	if err := decodeRaw(raw, &p); err != nil {
		return RotateParams{}, err
	}
	if err := checkCoord(p.X, "x"); err != nil {
		return RotateParams{}, err
	}
	if err := checkCoord(p.Y, "y"); err != nil {
		return RotateParams{}, err
	}
	if math.IsNaN(p.Angle) || p.Angle == 0 || p.Angle < -720 || p.Angle > 720 {
		return RotateParams{}, fmt.Errorf("angle must be non-zero in [-720, 720]")
	}
	if p.Radius < 10 || p.Radius > 5000 {
		return RotateParams{}, fmt.Errorf("radius must be in 10..5000")
	}
	if p.DurationMs < 10 || p.DurationMs > MaxDurationMs {
		return RotateParams{}, fmt.Errorf("durationMs out of range")
	}
	return p, nil
}

func ParseJoystick(raw json.RawMessage) (JoystickParams, error) {
	p := JoystickParams{HoldMs: 500}
	if err := decodeRaw(raw, &p); err != nil {
		return JoystickParams{}, err
	}
	if err := checkCoord(p.X, "x"); err != nil {
		return JoystickParams{}, err
	}
	if err := checkCoord(p.Y, "y"); err != nil {
		return JoystickParams{}, err
	}
	hasPolar := p.Angle != nil || p.Distance != nil
	hasDelta := p.Dx != nil || p.Dy != nil
	hasWays := len(p.Waypoints) > 0
	modes := 0
	if hasPolar {
		modes++
	}
	if hasDelta {
		modes++
	}
	if hasWays {
		modes++
	}
	if modes != 1 {
		return JoystickParams{}, fmt.Errorf("joystick requires exactly one target mode")
	}
	if hasPolar && (p.Angle == nil || p.Distance == nil || *p.Distance < 1 || *p.Distance > 5000) {
		return JoystickParams{}, fmt.Errorf("invalid polar joystick parameters")
	}
	if hasDelta && (p.Dx == nil || p.Dy == nil) {
		return JoystickParams{}, fmt.Errorf("invalid delta joystick parameters")
	}
	if len(p.Buttons) > 9 {
		return JoystickParams{}, fmt.Errorf("max 9 buttons supported")
	}
	return p, nil
}

func ParseGesture(raw json.RawMessage) (GestureParams, error) {
	var p GestureParams
	if err := decodeRaw(raw, &p); err != nil {
		return GestureParams{}, err
	}
	hasStrokes := len(p.Strokes) > 0
	hasSegs := len(p.Segments) > 0
	if hasStrokes == hasSegs {
		return GestureParams{}, fmt.Errorf("gesture requires either strokes or segments")
	}
	return p, nil
}

func ParseCombo(raw json.RawMessage) (ComboParams, error) {
	var p ComboParams
	if err := decodeRaw(raw, &p); err != nil {
		return ComboParams{}, err
	}
	hasSteps := len(p.Steps) > 0
	hasBurst := p.X != nil || p.Y != nil || p.Count != nil
	if hasSteps == hasBurst {
		return ComboParams{}, fmt.Errorf("combo requires either steps or burst (x, y, count)")
	}
	if hasSteps && len(p.Steps) > MaxComboSteps {
		return ComboParams{}, fmt.Errorf("combo max %d steps", MaxComboSteps)
	}
	if hasBurst {
		if p.X == nil || p.Y == nil || p.Count == nil {
			return ComboParams{}, fmt.Errorf("combo burst requires x, y, count")
		}
		if *p.Count < 1 || *p.Count > MaxComboSteps {
			return ComboParams{}, fmt.Errorf("combo count must be in 1..%d", MaxComboSteps)
		}
	}
	return p, nil
}

func ParseType(raw json.RawMessage) (TypeParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return TypeParams{}, err
	}
	if _, ok := m["text"]; !ok {
		return TypeParams{}, fmt.Errorf("missing required parameter text")
	}
	p := TypeParams{Mode: "auto"}
	if err := decodeRaw(raw, &p); err != nil {
		return TypeParams{}, err
	}
	switch p.Mode {
	case "auto", "paste", "step":
	default:
		return TypeParams{}, fmt.Errorf("invalid type mode %q", p.Mode)
	}
	if p.Mode == "step" && m["delayMs"] == nil {
		p.DelayMs = 35
	}
	if p.DelayMs < 0 || p.DelayMs > 2000 {
		return TypeParams{}, fmt.Errorf("delayMs must be in 0..2000")
	}
	return p, nil
}

func ParseKey(raw json.RawMessage) (KeyParams, error) {
	p := KeyParams{Action: "press", Repeat: 1}
	if err := decodeRaw(raw, &p); err != nil {
		return KeyParams{}, err
	}
	tokens, canonical, err := ParseKeyCombo(p.Key)
	if err != nil {
		return KeyParams{}, err
	}
	p.Key = canonical
	p.Keys = tokens
	switch p.Action {
	case "press", "down", "up":
	default:
		return KeyParams{}, fmt.Errorf("invalid key action %q", p.Action)
	}
	if p.Repeat < 1 || p.Repeat > 50 {
		return KeyParams{}, fmt.Errorf("repeat must be in 1..50")
	}
	return p, nil
}

func ParseLaunch(raw json.RawMessage) (LaunchParams, error) {
	var p LaunchParams
	if err := decodeRaw(raw, &p); err != nil {
		return LaunchParams{}, err
	}
	if strings.TrimSpace(p.App) == "" && strings.TrimSpace(p.PackageName) == "" && strings.TrimSpace(p.Component) == "" {
		return LaunchParams{}, fmt.Errorf("launch requires app, packageName, or component")
	}
	return p, nil
}

func ParseOpenURL(raw json.RawMessage) (string, error) {
	var p struct {
		URL string `json:"url"`
	}
	if err := decodeRaw(raw, &p); err != nil {
		return "", err
	}
	trimmed := strings.TrimSpace(p.URL)
	if trimmed == "" || !strings.Contains(trimmed, "://") {
		return "", fmt.Errorf("invalid URL %q", p.URL)
	}
	return trimmed, nil
}

func ParseClipboard(raw json.RawMessage) (ClipboardParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return ClipboardParams{}, err
	}
	var p ClipboardParams
	if err := decodeRaw(raw, &p); err != nil {
		return ClipboardParams{}, err
	}
	if p.Action != "get" && p.Action != "set" {
		return ClipboardParams{}, fmt.Errorf("clipboard action must be get or set")
	}
	if p.Action == "set" && m["text"] == nil {
		return ClipboardParams{}, fmt.Errorf("clipboard set requires text")
	}
	return p, nil
}

func ParseWindows(raw json.RawMessage) (WindowsParams, error) {
	var p WindowsParams
	if err := decodeRaw(raw, &p); err != nil {
		return WindowsParams{}, err
	}
	if p.Action != "list" && p.Action != "focus" {
		return WindowsParams{}, fmt.Errorf("windows action must be list or focus")
	}
	if p.Action == "focus" && strings.TrimSpace(p.ID) == "" && strings.TrimSpace(p.Title) == "" && p.PID <= 0 {
		return WindowsParams{}, fmt.Errorf("windows focus requires id, title, or pid")
	}
	return p, nil
}

func ParseShell(raw json.RawMessage) (ShellParams, error) {
	p := ShellParams{TimeoutMs: 30_000}
	if err := decodeRaw(raw, &p); err != nil {
		return ShellParams{}, err
	}
	if strings.TrimSpace(p.Command) == "" {
		return ShellParams{}, fmt.Errorf("shell requires non-empty command")
	}
	if p.TimeoutMs < 100 || p.TimeoutMs > 300_000 {
		return ShellParams{}, fmt.Errorf("shell timeoutMs must be in 100..300000")
	}
	return p, nil
}

func ParseScreenshot(raw json.RawMessage) (ScreenshotParams, error) {
	p := ScreenshotParams{IncludeUi: true, Method: "auto"}
	if err := decodeRaw(raw, &p); err != nil {
		return ScreenshotParams{}, err
	}
	switch p.Method {
	case "auto", "accessibility", "projection", "desktop":
	default:
		return ScreenshotParams{}, fmt.Errorf("invalid screenshot method %q", p.Method)
	}
	return p, nil
}

func ParseUiTree(raw json.RawMessage) (UiTreeParams, error) {
	var p UiTreeParams
	if err := decodeRaw(raw, &p); err != nil {
		return UiTreeParams{}, err
	}
	return p, nil
}

func ParseAudio(raw json.RawMessage) (AudioParams, error) {
	p := AudioParams{DurationSec: 5, Source: "internal"}
	if err := decodeRaw(raw, &p); err != nil {
		return AudioParams{}, err
	}
	if p.DurationSec < 1 || p.DurationSec > 60 {
		return AudioParams{}, fmt.Errorf("durationSec must be in 1..60")
	}
	if p.Source != "internal" && p.Source != "mic" {
		return AudioParams{}, fmt.Errorf("invalid audio source %q", p.Source)
	}
	return p, nil
}

func ParseFiles(raw json.RawMessage, allowEmptyPath bool) (FilesParams, error) {
	var p FilesParams
	if err := decodeRaw(raw, &p); err != nil {
		return FilesParams{}, err
	}
	if strings.ContainsRune(p.Path, '\x00') {
		return FilesParams{}, fmt.Errorf("invalid NUL byte in path")
	}
	if !allowEmptyPath && strings.TrimSpace(p.Path) == "" {
		return FilesParams{}, fmt.Errorf("path must not be empty")
	}
	return p, nil
}
