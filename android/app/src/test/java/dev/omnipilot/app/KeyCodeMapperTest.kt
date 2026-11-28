package dev.omnipilot.app

import android.view.KeyEvent
import dev.omnipilot.app.ime.KeyCodeMapper
import dev.omnipilot.app.ime.OmniPilotImeService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCodeMapperTest {

    @Test
    fun parseKeyCombo_normalizesAliasesModifiersAndPrimaryKey() {
        val ctrlW = KeyCodeMapper.parseKeyCombo("ctrl+w")
        assertEquals("CTRL+W", ctrlW.canonical)
        assertEquals(listOf("CTRL", "W"), ctrlW.tokens)
        assertEquals(listOf("CTRL"), ctrlW.modifiers)
        assertEquals("W", ctrlW.primaryKey)

        val cmdSpace = KeyCodeMapper.parseKeyCombo("cmd+space")
        assertEquals("META+SPACE", cmdSpace.canonical)
        assertEquals(listOf("META", "SPACE"), cmdSpace.tokens)

        val dedup = KeyCodeMapper.parseKeyCombo("control+ctrl+shift+t")
        assertEquals("CTRL+SHIFT+T", dedup.canonical)
        assertEquals(listOf("CTRL", "SHIFT"), dedup.modifiers)
        assertEquals("T", dedup.primaryKey)

        val optionEsc = KeyCodeMapper.parseKeyCombo("option+esc")
        assertEquals("ALT+ESCAPE", optionEsc.canonical)

        assertEquals("PRINT_SCREEN", KeyCodeMapper.parseKeyCombo("prtsc").canonical)
        assertEquals("PAGE_UP", KeyCodeMapper.parseKeyCombo("pgup").canonical)
        assertEquals("PAGE_DOWN", KeyCodeMapper.parseKeyCombo("pgdn").canonical)
        assertEquals("MINUS", KeyCodeMapper.parseKeyCombo("-").canonical)
        assertEquals("EQUALS", KeyCodeMapper.parseKeyCombo("=").canonical)
        assertEquals("SLASH", KeyCodeMapper.parseKeyCombo("/").canonical)
    }

    @Test
    fun parseKeyCombo_rejectsInvalidSyntaxMultiplePrimaryOrUnknownTokens() {
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("   ") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("CTRL+") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("+W") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("A+B") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("CTRL+ALT+SHIFT+META+LWIN+A") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("ALT_F4") }
        assertThrows(IllegalArgumentException::class.java) { KeyCodeMapper.parseKeyCombo("CTRL+NOT_A_KEY") }
    }

    @Test
    fun mapKeyCode_coversAllCliSchemaKeysAndF24() {
        for (token in KeyCodeMapper.ALLOWED_KEYS) {
            if (token == "NOTIFICATIONS" || token == "QUICK_SETTINGS") {
                assertNull(KeyCodeMapper.mapKeyCode(token))
            } else {
                assertNotNull("Expected Android KeyCode for $token", KeyCodeMapper.mapKeyCode(token))
            }
        }
        assertEquals(KeyEvent.KEYCODE_F1, KeyCodeMapper.mapKeyCode("F1"))
        assertEquals(KeyEvent.KEYCODE_F12, KeyCodeMapper.mapKeyCode("F12"))
        assertEquals(326, KeyCodeMapper.mapKeyCode("F13"))
        assertEquals(337, KeyCodeMapper.mapKeyCode("F24"))
        assertEquals(KeyEvent.KEYCODE_FORWARD_DEL, KeyCodeMapper.mapKeyCode("DELETE"))
        assertEquals(KeyEvent.KEYCODE_DEL, KeyCodeMapper.mapKeyCode("BACKSPACE"))
        assertEquals(KeyEvent.KEYCODE_MOVE_HOME, KeyCodeMapper.mapKeyCode("HOME"))
        assertEquals(KeyEvent.KEYCODE_MOVE_END, KeyCodeMapper.mapKeyCode("END"))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyCodeMapper.mapKeyCode("MEDIA_PREV"))
        assertEquals(KeyEvent.KEYCODE_NUMPAD_DOT, KeyCodeMapper.mapKeyCode("NUMPAD_DECIMAL"))
    }

    @Test
    fun buildKeyEventSequence_buildsOrderedModifierPressDownUpSequences() {
        val ctrlW = KeyCodeMapper.parseKeyCombo("CTRL+W")
        val pressSeq = KeyCodeMapper.buildKeyEventSequence(ctrlW, "press")
        val ctrlMask = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        assertEquals(4, pressSeq.size)
        assertEquals(KeyCodeMapper.PlannedKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrlMask), pressSeq[0])
        assertEquals(KeyCodeMapper.PlannedKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W, ctrlMask), pressSeq[1])
        assertEquals(KeyCodeMapper.PlannedKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_W, ctrlMask), pressSeq[2])
        assertEquals(KeyCodeMapper.PlannedKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0), pressSeq[3])

        val multiMod = KeyCodeMapper.parseKeyCombo("CTRL+SHIFT+T")
        val downSeq = KeyCodeMapper.buildKeyEventSequence(multiMod, "down")
        val bothMask = ctrlMask or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        assertEquals(3, downSeq.size)
        assertEquals(KeyEvent.ACTION_DOWN, downSeq[0].action)
        assertEquals(ctrlMask, downSeq[0].metaState)
        assertEquals(KeyEvent.KEYCODE_SHIFT_LEFT, downSeq[1].keyCode)
        assertEquals(bothMask, downSeq[1].metaState)
        assertEquals(KeyEvent.KEYCODE_T, downSeq[2].keyCode)
        assertEquals(bothMask, downSeq[2].metaState)

        val upSeq = KeyCodeMapper.buildKeyEventSequence(multiMod, "up")
        assertEquals(3, upSeq.size)
        assertEquals(KeyEvent.ACTION_UP, upSeq[0].action)
        assertEquals(KeyEvent.KEYCODE_T, upSeq[0].keyCode)
        assertEquals(bothMask, upSeq[0].metaState)
        assertEquals(KeyEvent.KEYCODE_SHIFT_LEFT, upSeq[1].keyCode)
        assertEquals(ctrlMask, upSeq[1].metaState)
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, upSeq[2].keyCode)
        assertEquals(0, upSeq[2].metaState)

        assertThrows(IllegalArgumentException::class.java) {
            KeyCodeMapper.buildKeyEventSequence(KeyCodeMapper.parseKeyCombo("CTRL+NOTIFICATIONS"), "press")
        }
    }

    @Test
    fun imeServiceEntryMatcher_matchesShortAndFullComponentStrings() {
        val pkg = "dev.omnipilot.app"
        val cls = "dev.omnipilot.app.ime.OmniPilotImeService"
        assertTrue(OmniPilotImeService.matchesImeEntry("$pkg/.ime.OmniPilotImeService", pkg, cls))
        assertTrue(OmniPilotImeService.matchesImeEntry("$pkg/$cls", pkg, cls))
        assertFalse(OmniPilotImeService.matchesImeEntry("com.google.android.inputmethod.latin/.LatinIME", pkg, cls))
        assertFalse(OmniPilotImeService.matchesImeEntry(null, pkg, cls))
    }
}
