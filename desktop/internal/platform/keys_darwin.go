//go:build darwin

package platform

import (
	"fmt"
	"regexp"
	"strings"
)

const (
	darwinModShift   uint64 = 0x00020000 // kCGEventFlagMaskShift
	darwinModControl uint64 = 0x00040000 // kCGEventFlagMaskControl
	darwinModAlt     uint64 = 0x00080000 // kCGEventFlagMaskAlternate
	darwinModCommand uint64 = 0x00100000 // kCGEventFlagMaskCommand
)

var darwinKeyCodes = map[string]uint16{
	// Modifiers
	"CTRL":   0x3B,
	"LCTRL":  0x3B,
	"RCTRL":  0x3E,
	"ALT":    0x3A,
	"LALT":   0x3A,
	"RALT":   0x3D,
	"SHIFT":  0x38,
	"LSHIFT": 0x38,
	"RSHIFT": 0x3C,
	"META":   0x37,
	"LWIN":   0x37,
	"RWIN":   0x36,

	// Letters (ANSI QWERTY CGKeyCode)
	"A": 0x00, "S": 0x01, "D": 0x02, "F": 0x03, "H": 0x04, "G": 0x05,
	"Z": 0x06, "X": 0x07, "C": 0x08, "V": 0x09, "B": 0x0B, "Q": 0x0C,
	"W": 0x0D, "E": 0x0E, "R": 0x0F, "Y": 0x10, "T": 0x11, "O": 0x1F,
	"U": 0x20, "I": 0x22, "P": 0x23, "L": 0x25, "J": 0x26, "K": 0x28,
	"N": 0x2D, "M": 0x2E,

	// Digits
	"1": 0x12, "2": 0x13, "3": 0x14, "4": 0x15, "6": 0x16,
	"5": 0x17, "9": 0x19, "7": 0x1A, "8": 0x1C, "0": 0x1D,

	// Punctuation
	"EQUALS":        0x18,
	"MINUS":         0x1B,
	"RIGHT_BRACKET": 0x1E,
	"LEFT_BRACKET":  0x21,
	"APOSTROPHE":    0x27,
	"SEMICOLON":     0x29,
	"BACKSLASH":     0x2A,
	"COMMA":         0x2B,
	"SLASH":         0x2C,
	"PERIOD":        0x2F,
	"GRAVE":         0x32,
	"PLUS":          0x45,

	// Control / Navigation
	"ENTER":           0x24,
	"DPAD_CENTER":     0x24,
	"TAB":             0x30,
	"SPACE":           0x31,
	"BACKSPACE":       0x33,
	"ESCAPE":          0x35,
	"CAPS_LOCK":       0x39,
	"INSERT":          0x72,
	"HOME":            0x73,
	"PAGE_UP":         0x74,
	"DELETE":          0x75,
	"END":             0x77,
	"PAGE_DOWN":       0x79,
	"LEFT":            0x7B,
	"DPAD_LEFT":       0x7B,
	"RIGHT":           0x7C,
	"DPAD_RIGHT":      0x7C,
	"DOWN":            0x7D,
	"DPAD_DOWN":       0x7D,
	"UP":              0x7E,
	"DPAD_UP":         0x7E,
	"NUM_LOCK":        0x47,
	"PRINT_SCREEN":    0x69,
	"TAKE_SCREENSHOT": 0x69,
	"SCROLL_LOCK":     0x6B,
	"PAUSE":           0x71,
	"MENU":            0x6E,
	"APPS":            0x6E,

	// Function keys
	"F1": 0x7A, "F2": 0x78, "F3": 0x63, "F4": 0x76, "F5": 0x60, "F6": 0x61,
	"F7": 0x62, "F8": 0x64, "F9": 0x65, "F10": 0x6D, "F11": 0x67, "F12": 0x6F,
	"F13": 0x69, "F14": 0x6B, "F15": 0x71, "F16": 0x6A, "F17": 0x40, "F18": 0x4F,
	"F19": 0x50, "F20": 0x5A,

	// Numpad
	"NUMPAD_DECIMAL": 0x41,
	"NUMPAD_MUL":     0x43,
	"NUMPAD_ADD":     0x45,
	"NUMPAD_DIV":     0x4B,
	"NUMPAD_ENTER":   0x4C,
	"NUMPAD_SUB":     0x4E,
	"NUMPAD_0":       0x52,
	"NUMPAD_1":       0x53,
	"NUMPAD_2":       0x54,
	"NUMPAD_3":       0x55,
	"NUMPAD_4":       0x56,
	"NUMPAD_5":       0x57,
	"NUMPAD_6":       0x58,
	"NUMPAD_7":       0x59,
	"NUMPAD_8":       0x5B,
	"NUMPAD_9":       0x5C,

	// Audio / System keys
	"VOLUME_UP":   0x48,
	"VOLUME_DOWN": 0x49,
	"VOLUME_MUTE": 0x4A,
}

func darwinModifierMask(token string) uint64 {
	switch token {
	case "CTRL", "LCTRL", "RCTRL":
		return darwinModControl
	case "ALT", "LALT", "RALT":
		return darwinModAlt
	case "SHIFT", "LSHIFT", "RSHIFT":
		return darwinModShift
	case "META", "LWIN", "RWIN":
		return darwinModCommand
	}
	return 0
}

func darwinKeyCode(token string) (code uint16, modMask uint64, ok bool) {
	code, ok = darwinKeyCodes[token]
	if !ok {
		return 0, 0, false
	}
	return code, darwinModifierMask(token), true
}

func escapeAppleScriptString(s string) string {
	var b strings.Builder
	b.Grow(len(s) + 8)
	for _, r := range s {
		switch r {
		case '\\':
			b.WriteString(`\\`)
		case '"':
			b.WriteString(`\"`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			b.WriteRune(r)
		}
	}
	return b.String()
}

func buildMacOSConfirmScript(title, description string) string {
	t := escapeAppleScriptString("OmniPilot Approval — " + title)
	d := escapeAppleScriptString(description)
	return fmt.Sprintf(`display dialog "%s" with title "%s" buttons {"Deny", "Allow"} default button "Allow" cancel button "Deny" with icon caution giving up after 25`, d, t)
}

func isMacOSConfirmApproved(stdout string) bool {
	return strings.Contains(stdout, "button returned:Allow") && !strings.Contains(stdout, "gave up:true")
}

func parseMacOSVersion(swVersOut string) string {
	var name, ver string
	for _, line := range strings.Split(swVersOut, "\n") {
		k, v, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		v = strings.TrimSpace(v)
		switch k {
		case "ProductName":
			name = v
		case "ProductVersion":
			ver = v
		}
	}
	if name != "" && ver != "" {
		return name + " " + ver
	}
	if ver != "" {
		return "macOS " + ver
	}
	return "macOS"
}

var reAvfoundationAudioDev = regexp.MustCompile(`\[(\d+)\]\s+(.+)$`)

func parseAvfoundationLoopbackDevice(ffmpegListOutput string) (string, bool) {
	inAudio := false
	for _, line := range strings.Split(ffmpegListOutput, "\n") {
		low := strings.ToLower(line)
		if strings.Contains(low, "avfoundation audio devices") {
			inAudio = true
			continue
		}
		if strings.Contains(low, "avfoundation video devices") {
			inAudio = false
			continue
		}
		if !inAudio {
			continue
		}
		m := reAvfoundationAudioDev.FindStringSubmatch(strings.TrimSpace(line))
		if len(m) != 3 {
			continue
		}
		devName := strings.ToLower(m[2])
		if strings.Contains(devName, "blackhole") ||
			strings.Contains(devName, "soundflower") ||
			strings.Contains(devName, "loopback") ||
			strings.Contains(devName, "virtual") ||
			strings.Contains(devName, "existential") {
			return ":" + m[1], true
		}
	}
	return "", false
}
