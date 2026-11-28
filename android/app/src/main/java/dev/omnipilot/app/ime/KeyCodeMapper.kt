package dev.omnipilot.app.ime

import android.view.KeyEvent

/**
 * Cross-platform key & modifier combo parser and Android KeyEvent mapper,
 * kept 1:1 with cli/src/protocol/schema.js.
 */
object KeyCodeMapper {

    // Added in Android 16 (API 36); inlined numerically to stay compatible with compileSdk 35.
    private const val KEYCODE_F13 = 326

    val MODIFIER_KEYS: Set<String> = setOf(
        "CTRL",
        "LCTRL",
        "RCTRL",
        "ALT",
        "LALT",
        "RALT",
        "SHIFT",
        "LSHIFT",
        "RSHIFT",
        "META",
        "LWIN",
        "RWIN",
    )

    val KEY_ALIASES: Map<String, String> = mapOf(
        "CONTROL" to "CTRL",
        "OPTION" to "ALT",
        "WIN" to "META",
        "SUPER" to "META",
        "CMD" to "META",
        "COMMAND" to "META",
        "ESC" to "ESCAPE",
        "RETURN" to "ENTER",
        "DEL" to "DELETE",
        "INS" to "INSERT",
        "PGUP" to "PAGE_UP",
        "PGDN" to "PAGE_DOWN",
        "PRTSC" to "PRINT_SCREEN",
        "PRINTSCREEN" to "PRINT_SCREEN",
        "-" to "MINUS",
        "=" to "EQUALS",
        "[" to "LEFT_BRACKET",
        "]" to "RIGHT_BRACKET",
        "\\" to "BACKSLASH",
        ";" to "SEMICOLON",
        "'" to "APOSTROPHE",
        "`" to "GRAVE",
        "," to "COMMA",
        "." to "PERIOD",
        "/" to "SLASH",
    )

    val GLOBAL_ACTION_KEYS: Set<String> = setOf(
        "HOME",
        "BACK",
        "RECENTS",
        "NOTIFICATIONS",
        "QUICK_SETTINGS",
        "POWER_DIALOG",
        "LOCK_SCREEN",
        "TAKE_SCREENSHOT",
    )

    val MEDIA_KEYS: Set<String> = setOf(
        "VOLUME_UP",
        "VOLUME_DOWN",
        "VOLUME_MUTE",
        "MEDIA_PLAY_PAUSE",
        "MEDIA_NEXT",
        "MEDIA_PREV",
        "MEDIA_STOP",
    )

    val ALLOWED_KEYS: Set<String> = buildSet {
        // Android & OS navigation/global keys
        addAll(
            listOf(
                "HOME",
                "BACK",
                "RECENTS",
                "NOTIFICATIONS",
                "QUICK_SETTINGS",
                "POWER_DIALOG",
                "ENTER",
                "LOCK_SCREEN",
                "TAKE_SCREENSHOT",
                "DPAD_UP",
                "DPAD_DOWN",
                "DPAD_LEFT",
                "DPAD_RIGHT",
                "DPAD_CENTER",
                "TAB",
                "ESCAPE",
            ),
        )
        // Standard keyboard navigation, editing & locks
        addAll(
            listOf(
                "UP",
                "DOWN",
                "LEFT",
                "RIGHT",
                "SPACE",
                "BACKSPACE",
                "DELETE",
                "INSERT",
                "END",
                "PAGE_UP",
                "PAGE_DOWN",
                "CAPS_LOCK",
                "NUM_LOCK",
                "SCROLL_LOCK",
                "PRINT_SCREEN",
                "PAUSE",
                "MENU",
                "APPS",
            ),
        )
        // Modifiers
        addAll(MODIFIER_KEYS)
        // Function keys F1..F24
        for (i in 1..24) add("F$i")
        // Letters A..Z
        for (c in 'A'..'Z') add(c.toString())
        // Digits 0..9 & Numpad 0..9
        for (c in '0'..'9') {
            add(c.toString())
            add("NUMPAD_$c")
        }
        // Numpad operators
        addAll(
            listOf(
                "NUMPAD_ADD",
                "NUMPAD_SUB",
                "NUMPAD_MUL",
                "NUMPAD_DIV",
                "NUMPAD_DECIMAL",
                "NUMPAD_ENTER",
            ),
        )
        // Punctuation
        addAll(
            listOf(
                "MINUS",
                "EQUALS",
                "PLUS",
                "LEFT_BRACKET",
                "RIGHT_BRACKET",
                "BACKSLASH",
                "SEMICOLON",
                "APOSTROPHE",
                "GRAVE",
                "COMMA",
                "PERIOD",
                "SLASH",
            ),
        )
        // Media keys
        addAll(MEDIA_KEYS)
    }

    data class ParsedKeyCombo(
        val canonical: String,
        val tokens: List<String>,
        val modifiers: List<String>,
        val primaryKey: String?,
    )

    data class PlannedKeyEvent(
        val action: Int,
        val keyCode: Int,
        val metaState: Int,
    )

    fun normalizeToken(rawToken: String): String {
        val upper = rawToken.trim().uppercase()
        return KEY_ALIASES[upper] ?: upper
    }

    fun parseKeyCombo(rawKey: String): ParsedKeyCombo {
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "key must be a non-empty string." }

        val rawParts = trimmed.split('+')
        require(rawParts.none { it.trim().isEmpty() }) { "Invalid key syntax '$rawKey'." }
        require(rawParts.size <= 5) { "key combination supports at most 5 keys." }

        val tokens = rawParts.map { part ->
            val mapped = normalizeToken(part)
            require(mapped in ALLOWED_KEYS) {
                "Invalid key '$rawKey' (unknown token '${part.trim()}')."
            }
            mapped
        }

        val nonModifiers = tokens.filter { it !in MODIFIER_KEYS }
        require(nonModifiers.size <= 1) {
            "Invalid key combination '$rawKey': combine modifiers (CTRL/ALT/SHIFT/META) with at most one primary key."
        }

        val seenMods = LinkedHashSet<String>()
        for (t in tokens) {
            if (t in MODIFIER_KEYS) {
                seenMods.add(t)
            }
        }
        val orderedMods = seenMods.toList()
        val primary = nonModifiers.firstOrNull()
        val ordered = if (primary != null) orderedMods + primary else orderedMods

        return ParsedKeyCombo(
            canonical = ordered.joinToString("+"),
            tokens = ordered,
            modifiers = orderedMods,
            primaryKey = primary,
        )
    }

    fun modifierMetaMask(token: String): Int {
        return when (normalizeToken(token)) {
            "CTRL", "LCTRL" -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            "RCTRL" -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_RIGHT_ON
            "ALT", "LALT" -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            "RALT" -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
            "SHIFT", "LSHIFT" -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            "RSHIFT" -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_RIGHT_ON
            "META", "LWIN" -> KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
            "RWIN" -> KeyEvent.META_META_ON or KeyEvent.META_META_RIGHT_ON
            else -> 0
        }
    }

    fun mapMetaState(modifiers: List<String>): Int {
        var mask = 0
        for (mod in modifiers) {
            mask = mask or modifierMetaMask(mod)
        }
        return mask
    }

    fun mapKeyCode(token: String): Int? {
        val norm = normalizeToken(token)
        if (norm.length == 1) {
            val ch = norm[0]
            if (ch in 'A'..'Z') return KeyEvent.KEYCODE_A + (ch - 'A')
            if (ch in '0'..'9') return KeyEvent.KEYCODE_0 + (ch - '0')
        }
        if (norm.startsWith("F")) {
            val num = norm.substring(1).toIntOrNull()
            if (num != null && num in 1..12) {
                return KeyEvent.KEYCODE_F1 + (num - 1)
            }
            if (num != null && num in 13..24) {
                return KEYCODE_F13 + (num - 13)
            }
        }
        if (norm.startsWith("NUMPAD_") && norm.length == 8) {
            val ch = norm[7]
            if (ch in '0'..'9') return KeyEvent.KEYCODE_NUMPAD_0 + (ch - '0')
        }
        return when (norm) {
            // Modifiers
            "CTRL", "LCTRL" -> KeyEvent.KEYCODE_CTRL_LEFT
            "RCTRL" -> KeyEvent.KEYCODE_CTRL_RIGHT
            "ALT", "LALT" -> KeyEvent.KEYCODE_ALT_LEFT
            "RALT" -> KeyEvent.KEYCODE_ALT_RIGHT
            "SHIFT", "LSHIFT" -> KeyEvent.KEYCODE_SHIFT_LEFT
            "RSHIFT" -> KeyEvent.KEYCODE_SHIFT_RIGHT
            "META", "LWIN" -> KeyEvent.KEYCODE_META_LEFT
            "RWIN" -> KeyEvent.KEYCODE_META_RIGHT

            // Navigation, editing & locks
            "UP", "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
            "DOWN", "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
            "LEFT", "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
            "RIGHT", "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "DPAD_CENTER" -> KeyEvent.KEYCODE_DPAD_CENTER
            "HOME" -> KeyEvent.KEYCODE_MOVE_HOME
            "END" -> KeyEvent.KEYCODE_MOVE_END
            "PAGE_UP" -> KeyEvent.KEYCODE_PAGE_UP
            "PAGE_DOWN" -> KeyEvent.KEYCODE_PAGE_DOWN
            "INSERT" -> KeyEvent.KEYCODE_INSERT
            "DELETE" -> KeyEvent.KEYCODE_FORWARD_DEL
            "BACKSPACE" -> KeyEvent.KEYCODE_DEL
            "TAB" -> KeyEvent.KEYCODE_TAB
            "ENTER" -> KeyEvent.KEYCODE_ENTER
            "ESCAPE" -> KeyEvent.KEYCODE_ESCAPE
            "SPACE" -> KeyEvent.KEYCODE_SPACE
            "CAPS_LOCK" -> KeyEvent.KEYCODE_CAPS_LOCK
            "NUM_LOCK" -> KeyEvent.KEYCODE_NUM_LOCK
            "SCROLL_LOCK" -> KeyEvent.KEYCODE_SCROLL_LOCK
            "PRINT_SCREEN", "TAKE_SCREENSHOT" -> KeyEvent.KEYCODE_SYSRQ
            "PAUSE" -> KeyEvent.KEYCODE_BREAK
            "MENU", "APPS" -> KeyEvent.KEYCODE_MENU

            // Android global keys (when combined or down/up)
            "BACK" -> KeyEvent.KEYCODE_BACK
            "RECENTS" -> KeyEvent.KEYCODE_APP_SWITCH
            "POWER_DIALOG" -> KeyEvent.KEYCODE_POWER
            "LOCK_SCREEN" -> KeyEvent.KEYCODE_SLEEP
            "NOTIFICATIONS", "QUICK_SETTINGS" -> null

            // Numpad operators
            "NUMPAD_ADD" -> KeyEvent.KEYCODE_NUMPAD_ADD
            "NUMPAD_SUB" -> KeyEvent.KEYCODE_NUMPAD_SUBTRACT
            "NUMPAD_MUL" -> KeyEvent.KEYCODE_NUMPAD_MULTIPLY
            "NUMPAD_DIV" -> KeyEvent.KEYCODE_NUMPAD_DIVIDE
            "NUMPAD_DECIMAL" -> KeyEvent.KEYCODE_NUMPAD_DOT
            "NUMPAD_ENTER" -> KeyEvent.KEYCODE_NUMPAD_ENTER

            // Punctuation
            "MINUS" -> KeyEvent.KEYCODE_MINUS
            "EQUALS" -> KeyEvent.KEYCODE_EQUALS
            "PLUS" -> KeyEvent.KEYCODE_PLUS
            "LEFT_BRACKET" -> KeyEvent.KEYCODE_LEFT_BRACKET
            "RIGHT_BRACKET" -> KeyEvent.KEYCODE_RIGHT_BRACKET
            "BACKSLASH" -> KeyEvent.KEYCODE_BACKSLASH
            "SEMICOLON" -> KeyEvent.KEYCODE_SEMICOLON
            "APOSTROPHE" -> KeyEvent.KEYCODE_APOSTROPHE
            "GRAVE" -> KeyEvent.KEYCODE_GRAVE
            "COMMA" -> KeyEvent.KEYCODE_COMMA
            "PERIOD" -> KeyEvent.KEYCODE_PERIOD
            "SLASH" -> KeyEvent.KEYCODE_SLASH

            // Media & volume
            "VOLUME_UP" -> KeyEvent.KEYCODE_VOLUME_UP
            "VOLUME_DOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
            "VOLUME_MUTE" -> KeyEvent.KEYCODE_VOLUME_MUTE
            "MEDIA_PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "MEDIA_NEXT" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "MEDIA_PREV" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "MEDIA_STOP" -> KeyEvent.KEYCODE_MEDIA_STOP

            else -> null
        }
    }

    fun buildKeyEventSequence(
        combo: ParsedKeyCombo,
        action: String = "press",
    ): List<PlannedKeyEvent> {
        require(action in setOf("press", "down", "up")) {
            "Invalid key action '$action'. Allowed: press, down, up."
        }
        val modCodes = combo.modifiers.map { mod ->
            mapKeyCode(mod) ?: throw IllegalArgumentException("Modifier '$mod' has no Android KeyEvent mapping.")
        }
        val primaryCode = combo.primaryKey?.let { key ->
            mapKeyCode(key)
                ?: throw IllegalArgumentException("Key '$key' in '${combo.canonical}' has no hardware KeyEvent mapping; use single-key press.")
        }

        val out = ArrayList<PlannedKeyEvent>(combo.tokens.size * 2)
        val heldMods = ArrayList<String>(combo.modifiers.size)

        when (action) {
            "press" -> {
                for (i in combo.modifiers.indices) {
                    heldMods.add(combo.modifiers[i])
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_DOWN, modCodes[i], mapMetaState(heldMods)))
                }
                if (primaryCode != null) {
                    val fullMeta = mapMetaState(heldMods)
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_DOWN, primaryCode, fullMeta))
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_UP, primaryCode, fullMeta))
                }
                for (i in combo.modifiers.indices.reversed()) {
                    heldMods.removeAt(heldMods.lastIndex)
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_UP, modCodes[i], mapMetaState(heldMods)))
                }
            }
            "down" -> {
                for (i in combo.modifiers.indices) {
                    heldMods.add(combo.modifiers[i])
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_DOWN, modCodes[i], mapMetaState(heldMods)))
                }
                if (primaryCode != null) {
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_DOWN, primaryCode, mapMetaState(heldMods)))
                }
            }
            "up" -> {
                heldMods.addAll(combo.modifiers)
                if (primaryCode != null) {
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_UP, primaryCode, mapMetaState(heldMods)))
                }
                for (i in combo.modifiers.indices.reversed()) {
                    heldMods.removeAt(heldMods.lastIndex)
                    out.add(PlannedKeyEvent(KeyEvent.ACTION_UP, modCodes[i], mapMetaState(heldMods)))
                }
            }
        }
        return out
    }
}
