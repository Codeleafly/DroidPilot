package dev.omnipilot.app

import dev.omnipilot.app.protocol.CommandValidator
import dev.omnipilot.app.protocol.ProtocolJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandValidatorTest {

    private fun obj(raw: String): JsonObject = ProtocolJson.json.parseToJsonElement(raw).jsonObject

    @Test
    fun tapSwipePinchRotateTwoFinger_rejectMalformedPayloads() {
        // String where integer is required
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseTap(obj("""{"x":"100","y":200}"""), isLongPress = false)
        }
        // Negative coordinates
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseTap(obj("""{"x":-1,"y":200}"""), isLongPress = false)
        }
        // Zero duration
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseSwipe(obj("""{"x1":0,"y1":0,"x2":100,"y2":100,"durationMs":0}"""))
        }
        // Curve out of bounds
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseSwipe(obj("""{"x1":0,"y1":0,"x2":100,"y2":100,"curve":9999}"""))
        }
        // Negative scale
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parsePinch(obj("""{"x":500,"y":500,"scale":-1.5}"""))
        }
        // Zero rotate angle
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseRotate(obj("""{"x":500,"y":500,"angle":0}"""))
        }
        // Out of range spacing
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseTwoFingerSwipe(obj("""{"x1":0,"y1":0,"x2":100,"y2":100,"spacing":5}"""))
        }
    }

    @Test
    fun multiTapJoystickGestureCombo_rejectMalformedPayloads() {
        // Single point rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseMultiTap(obj("""{"points":[[100,200]]}"""))
        }
        // Negative point rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseMultiTap(obj("""{"points":[[100,200],[-5,200]]}"""))
        }
        // Non-array waypoints rejected instead of ignored
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseJoystick(obj("""{"x":200,"y":1800,"dx":50,"dy":0,"waypoints":"bad"}"""))
        }
        // Multiple joystick modes rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseJoystick(obj("""{"x":200,"y":1800,"angle":90,"distance":100,"dx":50,"dy":50}"""))
        }
        // Button exceeding joystick duration rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseJoystick(
                obj("""{"x":200,"y":1800,"dx":50,"dy":0,"moveMs":100,"holdMs":100,"buttons":[{"x":900,"y":1700,"atMs":180,"durationMs":60}]}"""),
            )
        }
        // Gesture with both strokes and segments rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseGesture(
                obj("""{"strokes":[{"points":[[10,10]]}],"segments":[{"strokes":[{"points":[[10,10]]}]}]}"""),
            )
        }
        // Gesture uncontinued willContinue rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseGesture(
                obj("""{"segments":[{"strokes":[{"id":"s1","points":[[10,10],[20,20]],"willContinue":true}]},{"strokes":[{"points":[[20,20],[30,30]]}]}]}"""),
            )
        }
        // Combo with invalid key step rejected upfront
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseCombo(obj("""{"steps":[{"type":"key","key":"ALT_F4"}]}"""))
        }
        // Combo with both steps and burst rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseCombo(obj("""{"steps":[{"type":"tap","x":10,"y":10}],"x":10,"y":10,"count":2}"""))
        }
        // Combo burst jitter out of range rejected
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseCombo(obj("""{"x":100,"y":100,"count":3,"jitter":500}"""))
        }
        // Combo malformed step JSON throws SerializationException (subclass of IllegalArgumentException)
        assertThrows(SerializationException::class.java) {
            CommandValidator.parseCombo(obj("""{"steps":[{"type":"tap","x":"bad"}]}"""))
        }
    }

    @Test
    fun typeKeyScreenshotAudioClipboardLaunch_validateStrictly() {
        val validType = CommandValidator.parseType(obj("""{"text":"-foo 🚀","mode":"step","delayMs":20,"clear":true}"""))
        assertEquals("-foo 🚀", validType.text)
        assertEquals("step", validType.mode)
        assertEquals(20L, validType.delayMs)
        assertTrue(validType.clear)
        assertFalse(validType.submit)

        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseType(obj("""{"text":123}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseType(obj("""{"text":"hi","mode":"magic"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseType(obj("""{"text":"hi","delayMs":5000}"""))
        }

        assertEquals("LOCK_SCREEN", CommandValidator.parseKey(obj("""{"key":"lock_screen"}""")))
        assertEquals(1, CommandValidator.parseKeyRepeat(obj("""{"key":"BACK"}""")))
        assertEquals(4, CommandValidator.parseKeyRepeat(obj("""{"key":"BACK","repeat":4}""")))
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseKeyRepeat(obj("""{"key":"BACK","repeat":99}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseKey(obj("""{"key":"NOT_A_KEY"}"""))
        }

        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseScreenshot(obj("""{"method":"telepathy"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseAudio(obj("""{"durationSec":90,"source":"internal"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseAudio(obj("""{"durationSec":5,"source":"bluetooth"}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseClipboard(obj("""{"action":"set"}"""))
        }

        val launchComp = CommandValidator.parseLaunch(obj("""{"packageName":null,"component":"com.example/.MainActivity"}"""))
        assertNull(launchComp.packageName)
        assertNotNull(launchComp.component)
        assertThrows(IllegalArgumentException::class.java) {
            CommandValidator.parseLaunch(obj("""{"packageName":null,"component":"missing_slash"}"""))
        }
    }
}
