//go:build windows

package platform

func winVirtualKey(token string) (vk uint16, extended bool, ok bool) {
	if len(token) == 1 {
		c := token[0]
		if (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') {
			return uint16(c), false, true
		}
	}

	switch token {
	case "CTRL", "LCTRL":
		return 0xA2, false, true // VK_LCONTROL
	case "RCTRL":
		return 0xA3, true, true
	case "ALT", "LALT":
		return 0xA4, false, true // VK_LMENU
	case "RALT":
		return 0xA5, true, true
	case "SHIFT", "LSHIFT":
		return 0xA0, false, true // VK_LSHIFT
	case "RSHIFT":
		return 0xA1, false, true
	case "META", "LWIN":
		return 0x5B, true, true // VK_LWIN
	case "RWIN":
		return 0x5C, true, true

	case "BACKSPACE":
		return 0x08, false, true
	case "TAB":
		return 0x09, false, true
	case "ENTER", "NUMPAD_ENTER":
		return 0x0D, token == "NUMPAD_ENTER", true
	case "PAUSE":
		return 0x13, false, true
	case "CAPS_LOCK":
		return 0x14, false, true
	case "ESCAPE":
		return 0x1B, false, true
	case "SPACE":
		return 0x20, false, true
	case "PAGE_UP":
		return 0x21, true, true
	case "PAGE_DOWN":
		return 0x22, true, true
	case "END":
		return 0x23, true, true
	case "HOME":
		return 0x24, true, true
	case "LEFT", "DPAD_LEFT":
		return 0x25, true, true
	case "UP", "DPAD_UP":
		return 0x26, true, true
	case "RIGHT", "DPAD_RIGHT":
		return 0x27, true, true
	case "DOWN", "DPAD_DOWN":
		return 0x28, true, true
	case "PRINT_SCREEN", "TAKE_SCREENSHOT":
		return 0x2C, true, true
	case "INSERT":
		return 0x2D, true, true
	case "DELETE":
		return 0x2E, true, true
	case "MENU", "APPS":
		return 0x5D, true, true
	case "NUM_LOCK":
		return 0x90, true, true
	case "SCROLL_LOCK":
		return 0x91, false, true

	case "NUMPAD_0":
		return 0x60, false, true
	case "NUMPAD_1":
		return 0x61, false, true
	case "NUMPAD_2":
		return 0x62, false, true
	case "NUMPAD_3":
		return 0x63, false, true
	case "NUMPAD_4":
		return 0x64, false, true
	case "NUMPAD_5":
		return 0x65, false, true
	case "NUMPAD_6":
		return 0x66, false, true
	case "NUMPAD_7":
		return 0x67, false, true
	case "NUMPAD_8":
		return 0x68, false, true
	case "NUMPAD_9":
		return 0x69, false, true
	case "NUMPAD_MUL":
		return 0x6A, false, true
	case "NUMPAD_ADD":
		return 0x6B, false, true
	case "NUMPAD_SUB":
		return 0x6D, false, true
	case "NUMPAD_DECIMAL":
		return 0x6E, false, true
	case "NUMPAD_DIV":
		return 0x6F, true, true

	case "F1":
		return 0x70, false, true
	case "F2":
		return 0x71, false, true
	case "F3":
		return 0x72, false, true
	case "F4":
		return 0x73, false, true
	case "F5":
		return 0x74, false, true
	case "F6":
		return 0x75, false, true
	case "F7":
		return 0x76, false, true
	case "F8":
		return 0x77, false, true
	case "F9":
		return 0x78, false, true
	case "F10":
		return 0x79, false, true
	case "F11":
		return 0x7A, false, true
	case "F12":
		return 0x7B, false, true
	case "F13":
		return 0x7C, false, true
	case "F14":
		return 0x7D, false, true
	case "F15":
		return 0x7E, false, true
	case "F16":
		return 0x7F, false, true
	case "F17":
		return 0x80, false, true
	case "F18":
		return 0x81, false, true
	case "F19":
		return 0x82, false, true
	case "F20":
		return 0x83, false, true
	case "F21":
		return 0x84, false, true
	case "F22":
		return 0x85, false, true
	case "F23":
		return 0x86, false, true
	case "F24":
		return 0x87, false, true

	case "SEMICOLON":
		return 0xBA, false, true
	case "EQUALS", "PLUS":
		return 0xBB, false, true
	case "COMMA":
		return 0xBC, false, true
	case "MINUS":
		return 0xBD, false, true
	case "PERIOD":
		return 0xBE, false, true
	case "SLASH":
		return 0xBF, false, true
	case "GRAVE":
		return 0xC0, false, true
	case "LEFT_BRACKET":
		return 0xDB, false, true
	case "BACKSLASH":
		return 0xDC, false, true
	case "RIGHT_BRACKET":
		return 0xDD, false, true
	case "APOSTROPHE":
		return 0xDE, false, true

	case "VOLUME_MUTE":
		return 0xAD, false, true
	case "VOLUME_DOWN":
		return 0xAE, false, true
	case "VOLUME_UP":
		return 0xAF, false, true
	case "MEDIA_NEXT":
		return 0xB0, false, true
	case "MEDIA_PREV":
		return 0xB1, false, true
	case "MEDIA_STOP":
		return 0xB2, false, true
	case "MEDIA_PLAY_PAUSE":
		return 0xB3, false, true
	case "BACK":
		return 0xA6, false, true // VK_BROWSER_BACK
	case "DPAD_CENTER":
		return 0x0D, false, true
	}
	return 0, false, false
}
