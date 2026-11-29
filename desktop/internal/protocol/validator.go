package protocol

import (
	"encoding/json"
	"fmt"
	"math"
	"strings"
	"unicode/utf8"
)

const (
	MaxDurationMs      = 60_000
	MaxComboSteps      = 50
	MaxGestureStrokes  = 10
	MaxGestureSegments = 20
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

func invalidPayload(format string, args ...any) error {
	allArgs := make([]any, 0, len(args)+1)
	allArgs = append(allArgs, CauseInvalidPayload)
	allArgs = append(allArgs, args...)
	return fmt.Errorf("%w: "+format, allArgs...)
}

func IsModifierKey(tok string) bool {
	return modifierKeys[tok]
}

func ParseKeyCombo(raw string) ([]string, string, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return nil, "", invalidPayload("key must be a non-empty string")
	}
	parts := strings.Split(trimmed, "+")
	if len(parts) > 5 {
		return nil, "", invalidPayload("key combination supports at most 5 keys")
	}

	seenMods := make(map[string]bool)
	var mods []string
	var primary []string

	for _, part := range parts {
		p := strings.TrimSpace(part)
		if p == "" {
			return nil, "", invalidPayload("invalid key syntax %q", raw)
		}
		upper := strings.ToUpper(p)
		if alias, ok := keyAliases[upper]; ok {
			upper = alias
		}
		if !allowedKeys[upper] {
			return nil, "", invalidPayload("unknown key token %q in %q", p, raw)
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
		return nil, "", invalidPayload("invalid key combo %q: at most one non-modifier key allowed", raw)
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
	X1          int  `json:"x1"`
	Y1          int  `json:"y1"`
	X2          int  `json:"x2"`
	Y2          int  `json:"y2"`
	DurationMs  int  `json:"durationMs"`
	HoldStartMs int  `json:"holdStartMs"`
	HoldEndMs   int  `json:"holdEndMs"`
	Curve       *int `json:"curve,omitempty"`
	Human       bool `json:"human"`
	Jitter      int  `json:"jitter"`
}

type PinchParams struct {
	X          int     `json:"x"`
	Y          int     `json:"y"`
	Scale      float64 `json:"scale"`
	Spread     int     `json:"spread"`
	DurationMs int     `json:"durationMs"`
	Human      bool    `json:"human"`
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
	Type        string           `json:"type"`
	X           *int             `json:"x,omitempty"`
	Y           *int             `json:"y,omitempty"`
	X1          *int             `json:"x1,omitempty"`
	Y1          *int             `json:"y1,omitempty"`
	X2          *int             `json:"x2,omitempty"`
	Y2          *int             `json:"y2,omitempty"`
	Button      string           `json:"button,omitempty"`
	Clicks      *int             `json:"clicks,omitempty"`
	Waypoints   [][2]float64     `json:"waypoints,omitempty"`
	Direction   string           `json:"direction,omitempty"`
	Amount      *int             `json:"amount,omitempty"`
	Dx          *int             `json:"dx,omitempty"`
	Dy          *int             `json:"dy,omitempty"`
	DurationMs  *int             `json:"durationMs,omitempty"`
	HoldStartMs *int             `json:"holdStartMs,omitempty"`
	HoldEndMs   *int             `json:"holdEndMs,omitempty"`
	Curve       *int             `json:"curve,omitempty"`
	Human       bool             `json:"human"`
	Jitter      *int             `json:"jitter,omitempty"`
	Points      [][2]float64     `json:"points,omitempty"`
	StaggerMs   int              `json:"staggerMs"`
	Key         string           `json:"key,omitempty"`
	Action      string           `json:"action,omitempty"`
	Repeat      *int             `json:"repeat,omitempty"`
	Text        string           `json:"text,omitempty"`
	Clear       bool             `json:"clear,omitempty"`
	Submit      bool             `json:"submit,omitempty"`
	Mode        string           `json:"mode,omitempty"`
	DelayMs     *int             `json:"delayMs,omitempty"`
	Angle       *float64         `json:"angle,omitempty"`
	Distance    *int             `json:"distance,omitempty"`
	MoveMs      *int             `json:"moveMs,omitempty"`
	HoldMs      *int             `json:"holdMs,omitempty"`
	Buttons     []JoystickButton `json:"buttons,omitempty"`
}

type ComboParams struct {
	Steps      []ComboStep       `json:"steps,omitempty"`
	RawSteps   []json.RawMessage `json:"-"`
	X          *int              `json:"x,omitempty"`
	Y          *int              `json:"y,omitempty"`
	Count      *int              `json:"count,omitempty"`
	IntervalMs *int              `json:"intervalMs,omitempty"`
	DurationMs *int              `json:"durationMs,omitempty"`
	Jitter     *int              `json:"jitter,omitempty"`
	Human      bool              `json:"human"`
	Repeat     *int              `json:"repeat,omitempty"`
}

type TypeParams struct {
	Text    string `json:"text"`
	Clear   bool   `json:"clear"`
	Submit  bool   `json:"submit"`
	Mode    string `json:"mode"`
	DelayMs int    `json:"delayMs"`
	Human   bool   `json:"human"`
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
	if err := json.Unmarshal(raw, dst); err != nil {
		return fmt.Errorf("%w: %w", CauseInvalidPayload, err)
	}
	return nil
}

func hasJSONKey(m map[string]json.RawMessage, key string) bool {
	val, ok := m[key]
	if !ok {
		return false
	}
	trimmed := strings.TrimSpace(string(val))
	return trimmed != "" && trimmed != "null"
}

func requireKeys(raw json.RawMessage, keys ...string) (map[string]json.RawMessage, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return nil, err
	}
	for _, k := range keys {
		if !hasJSONKey(m, k) {
			return nil, invalidPayload("missing required parameter %s", k)
		}
	}
	return m, nil
}

func checkCoord(v int, name string) error {
	if v < 0 || v > 100_000 {
		return invalidPayload("%s (%d) must be in [0, 100000]", name, v)
	}
	return nil
}

func checkPoint(pt [2]float64, name string) error {
	if math.IsNaN(pt[0]) || math.IsInf(pt[0], 0) || math.IsNaN(pt[1]) || math.IsInf(pt[1], 0) {
		return invalidPayload("%s contains non-finite coordinate", name)
	}
	if pt[0] < 0 || pt[0] > 100_000 || pt[1] < 0 || pt[1] > 100_000 {
		return invalidPayload("%s point out of [0, 100000]", name)
	}
	return nil
}

func ParseTap(raw json.RawMessage, isLongPress bool) (TapParams, error) {
	if _, err := requireKeys(raw, "x", "y"); err != nil {
		return TapParams{}, err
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
		return TapParams{}, invalidPayload("durationMs must be in 1..%d", MaxDurationMs)
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return TapParams{}, invalidPayload("jitter must be in 0..200")
	}
	return p, nil
}

func ParseClick(raw json.RawMessage) (ClickParams, error) {
	if _, err := requireKeys(raw, "x", "y"); err != nil {
		return ClickParams{}, err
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
		return ClickParams{}, invalidPayload("invalid button %q", p.Button)
	}
	if p.Clicks < 1 || p.Clicks > 5 {
		return ClickParams{}, invalidPayload("clicks must be in 1..5")
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return ClickParams{}, invalidPayload("durationMs must be in 1..%d", MaxDurationMs)
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return ClickParams{}, invalidPayload("jitter must be in 0..200")
	}
	return p, nil
}

func ParseMove(raw json.RawMessage) (MoveParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return MoveParams{}, err
	}
	p := MoveParams{DurationMs: 250}
	if err := decodeRaw(raw, &p); err != nil {
		return MoveParams{}, err
	}
	hasXY := p.X != nil || p.Y != nil
	hasWay := hasJSONKey(m, "waypoints") || len(p.Waypoints) > 0
	if hasXY == hasWay {
		return MoveParams{}, invalidPayload("move requires either (x, y) or waypoints")
	}
	if hasXY {
		if p.X == nil || p.Y == nil {
			return MoveParams{}, invalidPayload("move requires both x and y")
		}
		if err := checkCoord(*p.X, "x"); err != nil {
			return MoveParams{}, err
		}
		if err := checkCoord(*p.Y, "y"); err != nil {
			return MoveParams{}, err
		}
	} else {
		if len(p.Waypoints) < 1 || len(p.Waypoints) > 100 {
			return MoveParams{}, invalidPayload("waypoints must have 1..100 points")
		}
		for i, pt := range p.Waypoints {
			if err := checkPoint(pt, fmt.Sprintf("waypoints[%d]", i)); err != nil {
				return MoveParams{}, err
			}
		}
	}
	if p.DurationMs < 0 || p.DurationMs > MaxDurationMs {
		return MoveParams{}, invalidPayload("durationMs out of range")
	}
	if p.Curve != nil && (*p.Curve < -2000 || *p.Curve > 2000) {
		return MoveParams{}, invalidPayload("curve must be in -2000..2000")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return MoveParams{}, invalidPayload("jitter must be in 0..200")
	}
	return p, nil
}

func ParseScroll(raw json.RawMessage) (ScrollParams, error) {
	p := ScrollParams{Amount: 3, DurationMs: 200}
	if err := decodeRaw(raw, &p); err != nil {
		return ScrollParams{}, err
	}
	if (p.X == nil) != (p.Y == nil) {
		return ScrollParams{}, invalidPayload("scroll requires both x and y when positioning")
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
		return ScrollParams{}, invalidPayload("scroll requires direction or dx/dy")
	}
	if p.Direction != "" {
		switch p.Direction {
		case "up", "down", "left", "right":
		default:
			return ScrollParams{}, invalidPayload("invalid scroll direction %q", p.Direction)
		}
		if p.Amount < 1 || p.Amount > 100 {
			return ScrollParams{}, invalidPayload("amount must be in 1..100")
		}
	}
	if p.Dx != nil && (*p.Dx < -100 || *p.Dx > 100) {
		return ScrollParams{}, invalidPayload("dx must be in -100..100")
	}
	if p.Dy != nil && (*p.Dy < -100 || *p.Dy > 100) {
		return ScrollParams{}, invalidPayload("dy must be in -100..100")
	}
	if p.DurationMs < 0 || p.DurationMs > MaxDurationMs {
		return ScrollParams{}, invalidPayload("durationMs out of range")
	}
	return p, nil
}

func ParseSwipe(raw json.RawMessage) (SwipeParams, error) {
	if _, err := requireKeys(raw, "x1", "y1", "x2", "y2"); err != nil {
		return SwipeParams{}, err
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
		return SwipeParams{}, invalidPayload("durationMs out of range")
	}
	if p.HoldStartMs < 0 || p.HoldStartMs > 30_000 {
		return SwipeParams{}, invalidPayload("holdStartMs out of range")
	}
	if p.HoldEndMs < 0 || p.HoldEndMs > 30_000 {
		return SwipeParams{}, invalidPayload("holdEndMs out of range")
	}
	if p.HoldStartMs+p.DurationMs+p.HoldEndMs > MaxDurationMs {
		return SwipeParams{}, invalidPayload("swipe holdStartMs+durationMs+holdEndMs exceeds %dms", MaxDurationMs)
	}
	if p.Curve != nil && (*p.Curve < -2000 || *p.Curve > 2000) {
		return SwipeParams{}, invalidPayload("curve out of range")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return SwipeParams{}, invalidPayload("jitter out of range")
	}
	return p, nil
}

func ParsePinch(raw json.RawMessage) (PinchParams, error) {
	if _, err := requireKeys(raw, "x", "y", "scale"); err != nil {
		return PinchParams{}, err
	}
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
	if math.IsNaN(p.Scale) || math.IsInf(p.Scale, 0) || p.Scale < 0.05 || p.Scale > 20.0 {
		return PinchParams{}, invalidPayload("scale must be in 0.05..20")
	}
	if p.Spread < 10 || p.Spread > 10_000 {
		return PinchParams{}, invalidPayload("spread out of range")
	}
	if p.DurationMs < 10 || p.DurationMs > MaxDurationMs {
		return PinchParams{}, invalidPayload("durationMs out of range")
	}
	return p, nil
}

func ParseMultiTap(raw json.RawMessage) (MultiTapParams, error) {
	p := MultiTapParams{DurationMs: 50}
	if err := decodeRaw(raw, &p); err != nil {
		return MultiTapParams{}, err
	}
	if len(p.Points) < 2 || len(p.Points) > MaxGestureStrokes {
		return MultiTapParams{}, invalidPayload("multi_tap requires 2..%d points", MaxGestureStrokes)
	}
	for i, pt := range p.Points {
		if err := checkPoint(pt, fmt.Sprintf("points[%d]", i)); err != nil {
			return MultiTapParams{}, err
		}
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return MultiTapParams{}, invalidPayload("durationMs out of range")
	}
	if p.StaggerMs < 0 || p.StaggerMs > 5000 {
		return MultiTapParams{}, invalidPayload("staggerMs out of range")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return MultiTapParams{}, invalidPayload("jitter must be in 0..200")
	}
	if (len(p.Points)-1)*p.StaggerMs+p.DurationMs > MaxDurationMs {
		return MultiTapParams{}, invalidPayload("multi_tap total span exceeds %dms", MaxDurationMs)
	}
	return p, nil
}

func ParseTwoFingerSwipe(raw json.RawMessage) (TwoFingerSwipeParams, error) {
	if _, err := requireKeys(raw, "x1", "y1", "x2", "y2"); err != nil {
		return TwoFingerSwipeParams{}, err
	}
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
		return TwoFingerSwipeParams{}, invalidPayload("spacing must be in 10..2000")
	}
	if p.DurationMs < 1 || p.DurationMs > MaxDurationMs {
		return TwoFingerSwipeParams{}, invalidPayload("durationMs out of range")
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return TwoFingerSwipeParams{}, invalidPayload("jitter must be in 0..200")
	}
	return p, nil
}

func ParseRotate(raw json.RawMessage) (RotateParams, error) {
	if _, err := requireKeys(raw, "x", "y", "angle"); err != nil {
		return RotateParams{}, err
	}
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
	if math.IsNaN(p.Angle) || math.IsInf(p.Angle, 0) || p.Angle == 0 || p.Angle < -720 || p.Angle > 720 {
		return RotateParams{}, invalidPayload("angle must be non-zero in [-720, 720]")
	}
	if math.IsNaN(p.StartAngle) || math.IsInf(p.StartAngle, 0) || p.StartAngle < -3600 || p.StartAngle > 3600 {
		return RotateParams{}, invalidPayload("startAngle must be in [-3600, 3600]")
	}
	if p.Radius < 10 || p.Radius > 5000 {
		return RotateParams{}, invalidPayload("radius must be in 10..5000")
	}
	if p.DurationMs < 10 || p.DurationMs > MaxDurationMs {
		return RotateParams{}, invalidPayload("durationMs out of range")
	}
	return p, nil
}

func ParseJoystick(raw json.RawMessage) (JoystickParams, error) {
	m, err := requireKeys(raw, "x", "y")
	if err != nil {
		return JoystickParams{}, err
	}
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
	hasWays := hasJSONKey(m, "waypoints") || len(p.Waypoints) > 0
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
		return JoystickParams{}, invalidPayload("joystick requires exactly one target mode")
	}
	if hasPolar {
		if p.Angle == nil || p.Distance == nil ||
			math.IsNaN(*p.Angle) || math.IsInf(*p.Angle, 0) || *p.Angle < -3600 || *p.Angle > 3600 ||
			*p.Distance < 1 || *p.Distance > 5000 {
			return JoystickParams{}, invalidPayload("invalid polar joystick parameters")
		}
	}
	if hasDelta {
		if p.Dx == nil || p.Dy == nil || *p.Dx < -5000 || *p.Dx > 5000 || *p.Dy < -5000 || *p.Dy > 5000 {
			return JoystickParams{}, invalidPayload("invalid delta joystick parameters")
		}
	}
	if hasWays {
		if len(p.Waypoints) < 1 || len(p.Waypoints) > 20 {
			return JoystickParams{}, invalidPayload("joystick waypoints must have 1..20 points")
		}
		for i, pt := range p.Waypoints {
			if err := checkPoint(pt, fmt.Sprintf("waypoints[%d]", i)); err != nil {
				return JoystickParams{}, err
			}
		}
	}
	moveMs := 120
	if hasWays && len(p.Waypoints)*80 > moveMs {
		moveMs = len(p.Waypoints) * 80
	}
	if p.MoveMs != nil {
		if *p.MoveMs < 1 || *p.MoveMs > 30_000 {
			return JoystickParams{}, invalidPayload("moveMs must be in 1..30000")
		}
		moveMs = *p.MoveMs
	}
	if p.HoldMs < 0 || p.HoldMs > 55_000 {
		return JoystickParams{}, invalidPayload("holdMs must be in 0..55000")
	}
	totalMs := moveMs + p.HoldMs
	if totalMs > MaxDurationMs {
		return JoystickParams{}, invalidPayload("joystick moveMs + holdMs exceeds %dms", MaxDurationMs)
	}
	if p.Jitter < 0 || p.Jitter > 200 {
		return JoystickParams{}, invalidPayload("jitter must be in 0..200")
	}

	var rawHolder struct {
		Buttons []json.RawMessage `json:"buttons"`
	}
	if err := decodeRaw(raw, &rawHolder); err != nil {
		return JoystickParams{}, err
	}
	if len(rawHolder.Buttons) > 9 {
		return JoystickParams{}, invalidPayload("max 9 buttons supported")
	}
	for i, rawBtn := range rawHolder.Buttons {
		if _, err := requireKeys(rawBtn, "x", "y"); err != nil {
			return JoystickParams{}, invalidPayload("buttons[%d]: %v", i, err)
		}
		btn := JoystickButton{DurationMs: 50}
		if err := decodeRaw(rawBtn, &btn); err != nil {
			return JoystickParams{}, err
		}
		if err := checkCoord(btn.X, fmt.Sprintf("buttons[%d].x", i)); err != nil {
			return JoystickParams{}, err
		}
		if err := checkCoord(btn.Y, fmt.Sprintf("buttons[%d].y", i)); err != nil {
			return JoystickParams{}, err
		}
		if btn.AtMs < 0 || btn.AtMs >= MaxDurationMs {
			return JoystickParams{}, invalidPayload("buttons[%d].atMs out of range", i)
		}
		if btn.DurationMs < 1 || btn.DurationMs > 10_000 {
			return JoystickParams{}, invalidPayload("buttons[%d].durationMs must be in 1..10000", i)
		}
		if btn.AtMs+btn.DurationMs > totalMs {
			return JoystickParams{}, invalidPayload("buttons[%d] atMs + durationMs exceeds joystick duration (%dms)", i, totalMs)
		}
		p.Buttons[i] = btn
	}
	return p, nil
}

func validateGestureStroke(
	rawStroke json.RawMessage,
	label string,
	allowContinuations bool,
	prevContinuedIds map[string]bool,
	usedContinuations map[string]bool,
) (GestureStroke, int, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(rawStroke, &m); err != nil {
		return GestureStroke{}, 0, err
	}
	s := GestureStroke{DurationMs: 300}
	if err := decodeRaw(rawStroke, &s); err != nil {
		return GestureStroke{}, 0, err
	}
	if len(s.Points) < 1 || len(s.Points) > 500 {
		return GestureStroke{}, 0, invalidPayload("%s.points must have 1..500 points", label)
	}
	for i, pt := range s.Points {
		if err := checkPoint(pt, fmt.Sprintf("%s.points[%d]", label, i)); err != nil {
			return GestureStroke{}, 0, err
		}
	}
	if s.StartMs < 0 || s.StartMs >= MaxDurationMs {
		return GestureStroke{}, 0, invalidPayload("%s.startMs out of range", label)
	}
	if s.DurationMs < 1 || s.DurationMs > MaxDurationMs {
		return GestureStroke{}, 0, invalidPayload("%s.durationMs must be in 1..%d", label, MaxDurationMs)
	}
	if s.StartMs+s.DurationMs > MaxDurationMs {
		return GestureStroke{}, 0, invalidPayload("%s startMs + durationMs exceeds %dms", label, MaxDurationMs)
	}
	if _, hasID := m["id"]; hasID {
		if strings.TrimSpace(s.ID) == "" || len(s.ID) > 64 || s.ID == "__anonymous__" {
			return GestureStroke{}, 0, invalidPayload("%s.id must be a non-empty string (<= 64 chars)", label)
		}
	}
	_, hasCont := m["continuesFrom"]
	if hasCont {
		if strings.TrimSpace(s.ContinuesFrom) == "" || len(s.ContinuesFrom) > 64 || s.ContinuesFrom == "__anonymous__" {
			return GestureStroke{}, 0, invalidPayload("%s.continuesFrom must be a non-empty string", label)
		}
	}
	if !allowContinuations {
		if s.WillContinue || hasCont {
			return GestureStroke{}, 0, invalidPayload("%s cannot use willContinue or continuesFrom outside segments", label)
		}
	} else if hasCont {
		if !prevContinuedIds[s.ContinuesFrom] {
			return GestureStroke{}, 0, invalidPayload("%s.continuesFrom (%q) does not match a previous willContinue stroke", label, s.ContinuesFrom)
		}
		if usedContinuations[s.ContinuesFrom] {
			return GestureStroke{}, 0, invalidPayload("%s.continuesFrom (%q) cannot be continued multiple times", label, s.ContinuesFrom)
		}
		usedContinuations[s.ContinuesFrom] = true
		if hasJSONKey(m, "startMs") && s.StartMs != 0 {
			return GestureStroke{}, 0, invalidPayload("%s.startMs must be 0 when continuing a previous stroke", label)
		}
	}
	return s, s.StartMs + s.DurationMs, nil
}

func ParseGesture(raw json.RawMessage) (GestureParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return GestureParams{}, err
	}
	var rawHolder struct {
		Strokes  []json.RawMessage `json:"strokes"`
		Segments []struct {
			Strokes []json.RawMessage `json:"strokes"`
		} `json:"segments"`
	}
	if err := decodeRaw(raw, &rawHolder); err != nil {
		return GestureParams{}, err
	}
	var p GestureParams
	if err := decodeRaw(raw, &p); err != nil {
		return GestureParams{}, err
	}
	hasStrokes := hasJSONKey(m, "strokes") || len(p.Strokes) > 0
	hasSegs := hasJSONKey(m, "segments") || len(p.Segments) > 0
	if hasStrokes == hasSegs {
		return GestureParams{}, invalidPayload("gesture requires either strokes or segments")
	}
	if hasStrokes {
		if len(rawHolder.Strokes) < 1 || len(rawHolder.Strokes) > MaxGestureStrokes {
			return GestureParams{}, invalidPayload("strokes must have 1..%d items", MaxGestureStrokes)
		}
		for i, rawStroke := range rawHolder.Strokes {
			s, _, err := validateGestureStroke(rawStroke, fmt.Sprintf("strokes[%d]", i), false, nil, nil)
			if err != nil {
				return GestureParams{}, err
			}
			p.Strokes[i] = s
		}
		return p, nil
	}
	if len(rawHolder.Segments) < 1 || len(rawHolder.Segments) > MaxGestureSegments {
		return GestureParams{}, invalidPayload("segments must have 1..%d items", MaxGestureSegments)
	}
	prevContinuedIds := make(map[string]bool)
	totalDurationMs := 0
	for sIdx, seg := range rawHolder.Segments {
		if len(seg.Strokes) < 1 || len(seg.Strokes) > MaxGestureStrokes {
			return GestureParams{}, invalidPayload("segments[%d].strokes must have 1..%d items", sIdx, MaxGestureStrokes)
		}
		segIds := make(map[string]bool)
		nextContinuedIds := make(map[string]bool)
		usedContinuations := make(map[string]bool)
		segMaxEnd := 0
		isLast := sIdx == len(rawHolder.Segments)-1

		for i, rawStroke := range seg.Strokes {
			label := fmt.Sprintf("segments[%d].strokes[%d]", sIdx, i)
			s, endMs, err := validateGestureStroke(rawStroke, label, true, prevContinuedIds, usedContinuations)
			if err != nil {
				return GestureParams{}, err
			}
			if endMs > segMaxEnd {
				segMaxEnd = endMs
			}
			if sIdx > 0 && prevContinuedIds["__anonymous__"] && s.ContinuesFrom == "" && len(seg.Strokes) == 1 && s.StartMs == 0 {
				usedContinuations["__anonymous__"] = true
			}
			if s.ID != "" {
				if segIds[s.ID] {
					return GestureParams{}, invalidPayload("segments[%d] has duplicate stroke id %q", sIdx, s.ID)
				}
				segIds[s.ID] = true
			}
			if s.WillContinue {
				if isLast {
					return GestureParams{}, invalidPayload("%s cannot set willContinue on the final segment", label)
				}
				if s.ID != "" {
					nextContinuedIds[s.ID] = true
				} else {
					if nextContinuedIds["__anonymous__"] {
						return GestureParams{}, invalidPayload("segments[%d] has multiple willContinue strokes; assign unique ids", sIdx)
					}
					nextContinuedIds["__anonymous__"] = true
				}
			}
			p.Segments[sIdx].Strokes[i] = s
		}
		if sIdx > 0 && len(usedContinuations) != len(prevContinuedIds) {
			return GestureParams{}, invalidPayload("segments[%d] must continue all willContinue strokes from previous segment", sIdx)
		}
		totalDurationMs += segMaxEnd
		if totalDurationMs > MaxDurationMs {
			return GestureParams{}, invalidPayload("gesture total duration exceeds %dms", MaxDurationMs)
		}
		prevContinuedIds = nextContinuedIds
	}
	return p, nil
}

func ParseCombo(raw json.RawMessage) (ComboParams, error) {
	var m map[string]json.RawMessage
	if err := decodeRaw(raw, &m); err != nil {
		return ComboParams{}, err
	}
	var rawHolder struct {
		Steps []json.RawMessage `json:"steps"`
	}
	if err := decodeRaw(raw, &rawHolder); err != nil {
		return ComboParams{}, err
	}
	var p ComboParams
	if err := decodeRaw(raw, &p); err != nil {
		return ComboParams{}, err
	}
	repeat := 1
	if p.Repeat != nil {
		if *p.Repeat < 1 || *p.Repeat > 20 {
			return ComboParams{}, invalidPayload("combo repeat must be in 1..20")
		}
		repeat = *p.Repeat
	}
	p.Repeat = &repeat
	hasSteps := hasJSONKey(m, "steps") || len(p.Steps) > 0
	hasBurst := p.X != nil || p.Y != nil || p.Count != nil
	if hasSteps == hasBurst {
		return ComboParams{}, invalidPayload("combo requires either steps or burst (x, y, count)")
	}
	if hasSteps {
		if len(rawHolder.Steps) < 1 || len(rawHolder.Steps) > MaxComboSteps {
			return ComboParams{}, invalidPayload("combo steps must have 1..%d items", MaxComboSteps)
		}
		totalDurationMs := 0
		for i, rawStep := range rawHolder.Steps {
			st := p.Steps[i]
			switch st.Type {
			case "tap":
				tp, err := ParseTap(rawStep, false)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += tp.DurationMs
			case "click":
				cp, err := ParseClick(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += cp.DurationMs
			case "move":
				mp, err := ParseMove(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += mp.DurationMs
			case "scroll":
				sp, err := ParseScroll(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += sp.DurationMs
			case "swipe":
				sw, err := ParseSwipe(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += sw.HoldStartMs + sw.DurationMs + sw.HoldEndMs
			case "multi_tap":
				mt, err := ParseMultiTap(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				totalDurationMs += (len(mt.Points)-1)*mt.StaggerMs + mt.DurationMs
			case "joystick":
				jp, err := ParseJoystick(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				p.Steps[i].Buttons = jp.Buttons
				moveMs := 120
				if len(jp.Waypoints) > 0 && len(jp.Waypoints)*80 > moveMs {
					moveMs = len(jp.Waypoints) * 80
				}
				if jp.MoveMs != nil {
					moveMs = *jp.MoveMs
				}
				totalDurationMs += moveMs + jp.HoldMs
			case "key":
				if _, err := ParseKey(rawStep); err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
			case "type":
				tp, err := ParseType(rawStep)
				if err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				effDelay := tp.DelayMs
				if tp.Mode != "paste" && tp.Human && effDelay == 0 {
					effDelay = 42
				}
				if tp.Mode != "paste" && effDelay > 0 {
					totalDurationMs += utf8.RuneCountInString(tp.Text) * effDelay
				}
			case "wait":
				if _, err := requireKeys(rawStep, "durationMs"); err != nil {
					return ComboParams{}, invalidPayload("steps[%d]: %v", i, err)
				}
				if st.DurationMs == nil || *st.DurationMs < 1 || *st.DurationMs > 30_000 {
					return ComboParams{}, invalidPayload("steps[%d].durationMs must be in 1..30000", i)
				}
				totalDurationMs += *st.DurationMs
			default:
				return ComboParams{}, invalidPayload("steps[%d].type %q is invalid", i, st.Type)
			}
			if totalDurationMs > MaxDurationMs {
				return ComboParams{}, invalidPayload("combo total estimated duration exceeds %dms", MaxDurationMs)
			}
		}
		if totalDurationMs*repeat > MaxDurationMs {
			return ComboParams{}, invalidPayload("combo total repeated duration (%dms) exceeds %dms", totalDurationMs*repeat, MaxDurationMs)
		}
		p.RawSteps = append([]json.RawMessage(nil), rawHolder.Steps...)
		return p, nil
	}
	if p.X == nil || p.Y == nil || p.Count == nil {
		return ComboParams{}, invalidPayload("combo burst requires x, y, count")
	}
	if err := checkCoord(*p.X, "x"); err != nil {
		return ComboParams{}, err
	}
	if err := checkCoord(*p.Y, "y"); err != nil {
		return ComboParams{}, err
	}
	if *p.Count < 1 || *p.Count > MaxComboSteps {
		return ComboParams{}, invalidPayload("combo count must be in 1..%d", MaxComboSteps)
	}
	intervalMs := 40
	if p.IntervalMs != nil {
		if *p.IntervalMs < 0 || *p.IntervalMs > 10_000 {
			return ComboParams{}, invalidPayload("intervalMs must be in 0..10000")
		}
		intervalMs = *p.IntervalMs
	}
	durMs := 30
	if p.DurationMs != nil {
		if *p.DurationMs < 1 || *p.DurationMs > 5_000 {
			return ComboParams{}, invalidPayload("durationMs must be in 1..5000")
		}
		durMs = *p.DurationMs
	}
	if p.Jitter != nil && (*p.Jitter < 0 || *p.Jitter > 200) {
		return ComboParams{}, invalidPayload("jitter must be in 0..200")
	}
	singleBurstMs := *p.Count*durMs + (*p.Count-1)*intervalMs
	totalBurstMs := singleBurstMs*repeat + (repeat-1)*intervalMs
	if totalBurstMs > MaxDurationMs {
		return ComboParams{}, invalidPayload("combo burst total duration (%dms) exceeds %dms", totalBurstMs, MaxDurationMs)
	}
	return p, nil
}

func ParseType(raw json.RawMessage) (TypeParams, error) {
	m, err := requireKeys(raw, "text")
	if err != nil {
		return TypeParams{}, err
	}
	p := TypeParams{Mode: "auto"}
	if err := decodeRaw(raw, &p); err != nil {
		return TypeParams{}, err
	}
	switch p.Mode {
	case "auto", "paste", "step":
	default:
		return TypeParams{}, invalidPayload("invalid type mode %q", p.Mode)
	}
	if p.Mode == "step" && !hasJSONKey(m, "delayMs") {
		p.DelayMs = 35
	}
	if p.DelayMs < 0 || p.DelayMs > 2000 {
		return TypeParams{}, invalidPayload("delayMs must be in 0..2000")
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
		return KeyParams{}, invalidPayload("invalid key action %q", p.Action)
	}
	if p.Repeat < 1 || p.Repeat > 50 {
		return KeyParams{}, invalidPayload("repeat must be in 1..50")
	}
	return p, nil
}

func ParseLaunch(raw json.RawMessage) (LaunchParams, error) {
	var p LaunchParams
	if err := decodeRaw(raw, &p); err != nil {
		return LaunchParams{}, err
	}
	if strings.TrimSpace(p.App) == "" && strings.TrimSpace(p.PackageName) == "" && strings.TrimSpace(p.Component) == "" {
		return LaunchParams{}, invalidPayload("launch requires app, packageName, or component")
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
		return "", invalidPayload("invalid URL %q", p.URL)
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
		return ClipboardParams{}, invalidPayload("clipboard action must be get or set")
	}
	if p.Action == "set" && !hasJSONKey(m, "text") {
		return ClipboardParams{}, invalidPayload("clipboard set requires text")
	}
	return p, nil
}

func ParseWindows(raw json.RawMessage) (WindowsParams, error) {
	var p WindowsParams
	if err := decodeRaw(raw, &p); err != nil {
		return WindowsParams{}, err
	}
	if p.Action != "list" && p.Action != "focus" {
		return WindowsParams{}, invalidPayload("windows action must be list or focus")
	}
	if p.Action == "focus" && strings.TrimSpace(p.ID) == "" && strings.TrimSpace(p.Title) == "" && p.PID <= 0 {
		return WindowsParams{}, invalidPayload("windows focus requires id, title, or pid")
	}
	return p, nil
}

func ParseShell(raw json.RawMessage) (ShellParams, error) {
	p := ShellParams{TimeoutMs: 30_000}
	if err := decodeRaw(raw, &p); err != nil {
		return ShellParams{}, err
	}
	if strings.TrimSpace(p.Command) == "" {
		return ShellParams{}, invalidPayload("shell requires non-empty command")
	}
	if p.TimeoutMs < 100 || p.TimeoutMs > 300_000 {
		return ShellParams{}, invalidPayload("shell timeoutMs must be in 100..300000")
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
		return ScreenshotParams{}, invalidPayload("invalid screenshot method %q", p.Method)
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
		return AudioParams{}, invalidPayload("durationSec must be in 1..60")
	}
	if p.Source != "internal" && p.Source != "mic" {
		return AudioParams{}, invalidPayload("invalid audio source %q", p.Source)
	}
	return p, nil
}

func ParseFiles(raw json.RawMessage, allowEmptyPath bool) (FilesParams, error) {
	var p FilesParams
	if err := decodeRaw(raw, &p); err != nil {
		return FilesParams{}, err
	}
	if strings.ContainsRune(p.Path, '\x00') {
		return FilesParams{}, invalidPayload("invalid NUL byte in path")
	}
	if !allowEmptyPath && strings.TrimSpace(p.Path) == "" {
		return FilesParams{}, invalidPayload("path must not be empty")
	}
	return p, nil
}
