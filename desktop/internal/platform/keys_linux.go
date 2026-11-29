//go:build linux

package platform

var linuxEvdevLetters = map[byte]int{
	'Q': 16, 'W': 17, 'E': 18, 'R': 19, 'T': 20, 'Y': 21, 'U': 22, 'I': 23, 'O': 24, 'P': 25,
	'A': 30, 'S': 31, 'D': 32, 'F': 33, 'G': 34, 'H': 35, 'J': 36, 'K': 37, 'L': 38,
	'Z': 44, 'X': 45, 'C': 46, 'V': 47, 'B': 48, 'N': 49, 'M': 50,
}

var linuxEvdevDigits = map[byte]int{
	'1': 2, '2': 3, '3': 4, '4': 5, '5': 6, '6': 7, '7': 8, '8': 9, '9': 10, '0': 11,
}

func linuxX11KeySym(token string) (string, bool) {
	if len(token) == 1 {
		c := token[0]
		if c >= 'A' && c <= 'Z' {
			// Lowercase keysym avoids xdotool injecting an implicit Shift.
			return string(c + ('a' - 'A')), true
		}
		if c >= '0' && c <= '9' {
			return token, true
		}
	}

	switch token {
	case "CTRL", "LCTRL":
		return "Control_L", true
	case "RCTRL":
		return "Control_R", true
	case "ALT", "LALT":
		return "Alt_L", true
	case "RALT":
		return "Alt_R", true
	case "SHIFT", "LSHIFT":
		return "Shift_L", true
	case "RSHIFT":
		return "Shift_R", true
	case "META", "LWIN":
		return "Super_L", true
	case "RWIN":
		return "Super_R", true

	case "BACKSPACE":
		return "BackSpace", true
	case "TAB":
		return "Tab", true
	case "ENTER", "DPAD_CENTER":
		return "Return", true
	case "NUMPAD_ENTER":
		return "KP_Enter", true
	case "PAUSE":
		return "Pause", true
	case "CAPS_LOCK":
		return "Caps_Lock", true
	case "ESCAPE":
		return "Escape", true
	case "SPACE":
		return "space", true
	case "PAGE_UP":
		return "Prior", true
	case "PAGE_DOWN":
		return "Next", true
	case "END":
		return "End", true
	case "HOME":
		return "Home", true
	case "LEFT", "DPAD_LEFT":
		return "Left", true
	case "UP", "DPAD_UP":
		return "Up", true
	case "RIGHT", "DPAD_RIGHT":
		return "Right", true
	case "DOWN", "DPAD_DOWN":
		return "Down", true
	case "PRINT_SCREEN", "TAKE_SCREENSHOT":
		return "Print", true
	case "INSERT":
		return "Insert", true
	case "DELETE":
		return "Delete", true
	case "MENU", "APPS":
		return "Menu", true
	case "NUM_LOCK":
		return "Num_Lock", true
	case "SCROLL_LOCK":
		return "Scroll_Lock", true

	case "NUMPAD_0":
		return "KP_0", true
	case "NUMPAD_1":
		return "KP_1", true
	case "NUMPAD_2":
		return "KP_2", true
	case "NUMPAD_3":
		return "KP_3", true
	case "NUMPAD_4":
		return "KP_4", true
	case "NUMPAD_5":
		return "KP_5", true
	case "NUMPAD_6":
		return "KP_6", true
	case "NUMPAD_7":
		return "KP_7", true
	case "NUMPAD_8":
		return "KP_8", true
	case "NUMPAD_9":
		return "KP_9", true
	case "NUMPAD_MUL":
		return "KP_Multiply", true
	case "NUMPAD_ADD":
		return "KP_Add", true
	case "NUMPAD_SUB":
		return "KP_Subtract", true
	case "NUMPAD_DECIMAL":
		return "KP_Decimal", true
	case "NUMPAD_DIV":
		return "KP_Divide", true

	case "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
		"F13", "F14", "F15", "F16", "F17", "F18", "F19", "F20", "F21", "F22", "F23", "F24":
		return token, true

	case "SEMICOLON":
		return "semicolon", true
	case "EQUALS":
		return "equal", true
	case "PLUS":
		return "plus", true
	case "COMMA":
		return "comma", true
	case "MINUS":
		return "minus", true
	case "PERIOD":
		return "period", true
	case "SLASH":
		return "slash", true
	case "GRAVE":
		return "grave", true
	case "LEFT_BRACKET":
		return "bracketleft", true
	case "BACKSLASH":
		return "backslash", true
	case "RIGHT_BRACKET":
		return "bracketright", true
	case "APOSTROPHE":
		return "apostrophe", true

	case "VOLUME_MUTE":
		return "XF86AudioMute", true
	case "VOLUME_DOWN":
		return "XF86AudioLowerVolume", true
	case "VOLUME_UP":
		return "XF86AudioRaiseVolume", true
	case "MEDIA_NEXT":
		return "XF86AudioNext", true
	case "MEDIA_PREV":
		return "XF86AudioPrev", true
	case "MEDIA_STOP":
		return "XF86AudioStop", true
	case "MEDIA_PLAY_PAUSE":
		return "XF86AudioPlay", true
	case "BACK":
		return "XF86Back", true
	case "LOCK_SCREEN":
		return "XF86ScreenSaver", true
	case "POWER_DIALOG":
		return "XF86PowerOff", true
	case "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS":
		return "Super_L", true
	}
	return "", false
}

func linuxEvdevCode(token string) (int, bool) {
	if len(token) == 1 {
		c := token[0]
		if code, ok := linuxEvdevLetters[c]; ok {
			return code, true
		}
		if code, ok := linuxEvdevDigits[c]; ok {
			return code, true
		}
	}

	switch token {
	case "ESCAPE":
		return 1, true
	case "MINUS":
		return 12, true
	case "EQUALS":
		return 13, true
	case "BACKSPACE":
		return 14, true
	case "TAB":
		return 15, true
	case "LEFT_BRACKET":
		return 26, true
	case "RIGHT_BRACKET":
		return 27, true
	case "ENTER", "DPAD_CENTER":
		return 28, true
	case "CTRL", "LCTRL":
		return 29, true
	case "SEMICOLON":
		return 39, true
	case "APOSTROPHE":
		return 40, true
	case "GRAVE":
		return 41, true
	case "SHIFT", "LSHIFT":
		return 42, true
	case "BACKSLASH":
		return 43, true
	case "COMMA":
		return 51, true
	case "PERIOD":
		return 52, true
	case "SLASH":
		return 53, true
	case "RSHIFT":
		return 54, true
	case "NUMPAD_MUL":
		return 55, true
	case "ALT", "LALT":
		return 56, true
	case "SPACE":
		return 57, true
	case "CAPS_LOCK":
		return 58, true

	case "F1":
		return 59, true
	case "F2":
		return 60, true
	case "F3":
		return 61, true
	case "F4":
		return 62, true
	case "F5":
		return 63, true
	case "F6":
		return 64, true
	case "F7":
		return 65, true
	case "F8":
		return 66, true
	case "F9":
		return 67, true
	case "F10":
		return 68, true
	case "NUM_LOCK":
		return 69, true
	case "SCROLL_LOCK":
		return 70, true
	case "NUMPAD_7":
		return 71, true
	case "NUMPAD_8":
		return 72, true
	case "NUMPAD_9":
		return 73, true
	case "NUMPAD_SUB":
		return 74, true
	case "NUMPAD_4":
		return 75, true
	case "NUMPAD_5":
		return 76, true
	case "NUMPAD_6":
		return 77, true
	case "NUMPAD_ADD", "PLUS":
		return 78, true
	case "NUMPAD_1":
		return 79, true
	case "NUMPAD_2":
		return 80, true
	case "NUMPAD_3":
		return 81, true
	case "NUMPAD_0":
		return 82, true
	case "NUMPAD_DECIMAL":
		return 83, true
	case "F11":
		return 87, true
	case "F12":
		return 88, true
	case "NUMPAD_ENTER":
		return 96, true
	case "RCTRL":
		return 97, true
	case "NUMPAD_DIV":
		return 98, true
	case "PRINT_SCREEN", "TAKE_SCREENSHOT":
		return 99, true
	case "RALT":
		return 100, true
	case "HOME":
		return 102, true
	case "UP", "DPAD_UP":
		return 103, true
	case "PAGE_UP":
		return 104, true
	case "LEFT", "DPAD_LEFT":
		return 105, true
	case "RIGHT", "DPAD_RIGHT":
		return 106, true
	case "END":
		return 107, true
	case "DOWN", "DPAD_DOWN":
		return 108, true
	case "PAGE_DOWN":
		return 109, true
	case "INSERT":
		return 110, true
	case "DELETE":
		return 111, true
	case "VOLUME_MUTE":
		return 113, true
	case "VOLUME_DOWN":
		return 114, true
	case "VOLUME_UP":
		return 115, true
	case "POWER_DIALOG":
		return 116, true
	case "PAUSE":
		return 119, true
	case "META", "LWIN", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS":
		return 125, true
	case "RWIN":
		return 126, true
	case "MENU", "APPS":
		return 127, true
	case "LOCK_SCREEN":
		return 152, true
	case "BACK":
		return 158, true
	case "MEDIA_NEXT":
		return 163, true
	case "MEDIA_PLAY_PAUSE":
		return 164, true
	case "MEDIA_PREV":
		return 165, true
	case "MEDIA_STOP":
		return 166, true
	case "F13":
		return 183, true
	case "F14":
		return 184, true
	case "F15":
		return 185, true
	case "F16":
		return 186, true
	case "F17":
		return 187, true
	case "F18":
		return 188, true
	case "F19":
		return 189, true
	case "F20":
		return 190, true
	case "F21":
		return 191, true
	case "F22":
		return 192, true
	case "F23":
		return 193, true
	case "F24":
		return 194, true
	}
	return 0, false
}

func linuxWtypeModifier(token string) (string, bool) {
	switch token {
	case "CTRL", "LCTRL", "RCTRL":
		return "ctrl", true
	case "ALT", "LALT", "RALT":
		return "alt", true
	case "SHIFT", "LSHIFT", "RSHIFT":
		return "shift", true
	case "META", "LWIN", "RWIN":
		return "logo", true
	}
	return "", false
}
