package dev.omnipilot.app.protocol

import dev.omnipilot.app.accessibility.ComboPlanner
import dev.omnipilot.app.accessibility.GestureEngine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI

data class ValidatedTap(
    val x: Int,
    val y: Int,
    val durationMs: Long,
    val human: Boolean,
    val jitter: Int?,
)

data class ValidatedSwipe(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val durationMs: Long,
    val human: Boolean,
    val curve: Int?,
    val jitter: Int?,
)

data class ValidatedPinch(
    val x: Int,
    val y: Int,
    val scale: Double,
    val spread: Int,
    val durationMs: Long,
)

data class ValidatedMultiTap(
    val points: List<List<Float>>,
    val durationMs: Long,
    val staggerMs: Long,
    val human: Boolean,
    val jitter: Int?,
)

data class ValidatedJoystick(
    val x: Int,
    val y: Int,
    val angle: Double?,
    val distance: Int?,
    val dx: Int?,
    val dy: Int?,
    val waypoints: List<List<Float>>?,
    val moveMs: Long?,
    val holdMs: Long,
    val buttons: List<JoystickButtonSpec>,
    val human: Boolean,
    val jitter: Int?,
)

data class ValidatedTwoFingerSwipe(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val spacing: Int,
    val durationMs: Long,
    val human: Boolean,
    val jitter: Int?,
)

data class ValidatedRotate(
    val x: Int,
    val y: Int,
    val angle: Double,
    val radius: Int,
    val startAngle: Double,
    val durationMs: Long,
    val human: Boolean,
)

data class ValidatedType(
    val text: String,
    val clear: Boolean,
    val submit: Boolean,
    val mode: String,
    val delayMs: Long,
)

data class ValidatedScreenshot(
    val includeUi: Boolean,
    val method: String,
)

data class ValidatedAudio(
    val durationSec: Int,
    val source: String,
)

data class ValidatedClipboard(
    val action: String,
    val text: String?,
)

data class ValidatedLaunch(
    val packageName: String?,
    val component: String?,
)

object CommandValidator {
    val ALLOWED_KEYS = setOf(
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
    )

    val TYPE_MODES = setOf("auto", "paste", "step")
    val SCREENSHOT_METHODS = setOf("auto", "accessibility", "projection")
    val AUDIO_SOURCES = setOf("internal", "mic")

    private fun isAbsent(el: JsonElement?): Boolean = el == null || el is JsonNull

    fun requireInt(params: JsonObject, name: String, min: Int = -1_000_000, max: Int = 1_000_000): Int {
        return optInt(params, name, min, max)
            ?: throw IllegalArgumentException("Missing required integer parameter '$name'.")
    }

    fun optInt(params: JsonObject, name: String, min: Int = -1_000_000, max: Int = 1_000_000): Int? {
        val el = params[name]
        if (isAbsent(el)) return null
        val prim = el as? JsonPrimitive
            ?: throw IllegalArgumentException("Parameter '$name' must be an integer.")
        require(!prim.isString) { "Parameter '$name' must be an integer, not a string." }
        val v = prim.intOrNull
            ?: throw IllegalArgumentException("Parameter '$name' must be an integer.")
        require(v in min..max) { "Parameter '$name' must be in [$min, $max]." }
        return v
    }

    fun optLong(params: JsonObject, name: String, min: Long = -1_000_000L, max: Long = 1_000_000L): Long? {
        val el = params[name]
        if (isAbsent(el)) return null
        val prim = el as? JsonPrimitive
            ?: throw IllegalArgumentException("Parameter '$name' must be an integer.")
        require(!prim.isString) { "Parameter '$name' must be an integer, not a string." }
        val v = prim.longOrNull
            ?: throw IllegalArgumentException("Parameter '$name' must be an integer.")
        require(v in min..max) { "Parameter '$name' must be in [$min, $max]." }
        return v
    }

    fun requireDouble(params: JsonObject, name: String, min: Double, max: Double): Double {
        return optDouble(params, name, min, max)
            ?: throw IllegalArgumentException("Missing required numeric parameter '$name'.")
    }

    fun optDouble(params: JsonObject, name: String, min: Double, max: Double): Double? {
        val el = params[name]
        if (isAbsent(el)) return null
        val prim = el as? JsonPrimitive
            ?: throw IllegalArgumentException("Parameter '$name' must be a number.")
        require(!prim.isString) { "Parameter '$name' must be a number, not a string." }
        val v = prim.doubleOrNull
            ?: throw IllegalArgumentException("Parameter '$name' must be a finite number.")
        require(v.isFinite() && v in min..max) { "Parameter '$name' must be a finite number in [$min, $max]." }
        return v
    }

    fun optBoolean(params: JsonObject, name: String, default: Boolean = false): Boolean {
        val el = params[name]
        if (isAbsent(el)) return default
        val prim = el as? JsonPrimitive
            ?: throw IllegalArgumentException("Parameter '$name' must be a boolean.")
        require(!prim.isString) { "Parameter '$name' must be a boolean, not a string." }
        return prim.booleanOrNull
            ?: throw IllegalArgumentException("Parameter '$name' must be a boolean.")
    }

    fun requireString(params: JsonObject, name: String): String {
        return optString(params, name)
            ?: throw IllegalArgumentException("Missing required string parameter '$name'.")
    }

    fun optString(params: JsonObject, name: String): String? {
        val el = params[name]
        if (isAbsent(el)) return null
        val prim = el as? JsonPrimitive
            ?: throw IllegalArgumentException("Parameter '$name' must be a string.")
        require(prim.isString) { "Parameter '$name' must be a string." }
        return prim.content
    }

    fun optArray(params: JsonObject, name: String): JsonArray? {
        val el = params[name]
        if (isAbsent(el)) return null
        return el as? JsonArray
            ?: throw IllegalArgumentException("Parameter '$name' must be a JSON array.")
    }

    fun parseTap(params: JsonObject, isLongPress: Boolean): ValidatedTap {
        val x = requireInt(params, "x", 0, 100_000)
        val y = requireInt(params, "y", 0, 100_000)
        val defaultDur = if (isLongPress) 600L else 50L
        val durationMs = optLong(params, "durationMs", 1L, GestureEngine.MAX_STROKE_DURATION_MS) ?: defaultDur
        val human = optBoolean(params, "human", false)
        val jitter = optInt(params, "jitter", 0, 200)
        return ValidatedTap(x, y, durationMs, human, jitter)
    }

    fun parseSwipe(params: JsonObject): ValidatedSwipe {
        val x1 = requireInt(params, "x1", 0, 100_000)
        val y1 = requireInt(params, "y1", 0, 100_000)
        val x2 = requireInt(params, "x2", 0, 100_000)
        val y2 = requireInt(params, "y2", 0, 100_000)
        val durationMs = optLong(params, "durationMs", 1L, GestureEngine.MAX_STROKE_DURATION_MS) ?: 300L
        val human = optBoolean(params, "human", false)
        val curve = optInt(params, "curve", -2_000, 2_000)
        val jitter = optInt(params, "jitter", 0, 200)
        return ValidatedSwipe(x1, y1, x2, y2, durationMs, human, curve, jitter)
    }

    fun parsePinch(params: JsonObject): ValidatedPinch {
        val x = requireInt(params, "x", 0, 100_000)
        val y = requireInt(params, "y", 0, 100_000)
        val scale = requireDouble(params, "scale", 0.05, 20.0)
        val spread = optInt(params, "spread", 10, 10_000) ?: 250
        val durationMs = optLong(params, "durationMs", 10L, GestureEngine.MAX_STROKE_DURATION_MS) ?: 350L
        return ValidatedPinch(x, y, scale, spread, durationMs)
    }

    fun parseMultiTap(params: JsonObject): ValidatedMultiTap {
        val ptsJson = optArray(params, "points")
            ?: throw IllegalArgumentException("Missing required 'points' array.")
        val points = ProtocolJson.json.decodeFromJsonElement<List<List<Float>>>(ptsJson)
        require(points.size in 2..GestureEngine.MAX_STROKES_PER_GESTURE) {
            "multi_tap requires 2..${GestureEngine.MAX_STROKES_PER_GESTURE} points."
        }
        for (pt in points) {
            require(pt.size == 2 && pt[0].isFinite() && pt[1].isFinite() && pt[0] in 0f..100_000f && pt[1] in 0f..100_000f) {
                "Each multi_tap point must be [x, y] in 0..100000."
            }
        }
        val durationMs = optLong(params, "durationMs", 1L, GestureEngine.MAX_STROKE_DURATION_MS) ?: 50L
        val staggerMs = optLong(params, "staggerMs", 0L, 5_000L) ?: 0L
        val human = optBoolean(params, "human", false)
        val jitter = optInt(params, "jitter", 0, 200)
        require((points.size - 1) * staggerMs + durationMs <= GestureEngine.MAX_STROKE_DURATION_MS) {
            "multi_tap total span exceeds ${GestureEngine.MAX_STROKE_DURATION_MS}ms."
        }
        return ValidatedMultiTap(points, durationMs, staggerMs, human, jitter)
    }

    fun parseJoystick(params: JsonObject): ValidatedJoystick {
        val x = requireInt(params, "x", 0, 100_000)
        val y = requireInt(params, "y", 0, 100_000)
        val angle = optDouble(params, "angle", -3_600.0, 3_600.0)
        val distance = optInt(params, "distance", 1, 5_000)
        val dx = optInt(params, "dx", -5_000, 5_000)
        val dy = optInt(params, "dy", -5_000, 5_000)
        val waypoints = optArray(params, "waypoints")?.let {
            ProtocolJson.json.decodeFromJsonElement<List<List<Float>>>(it)
        }
        val moveMs = optLong(params, "moveMs", 1L, 30_000L)
        val holdMs = optLong(params, "holdMs", 0L, 55_000L) ?: 500L
        val buttons = optArray(params, "buttons")?.let {
            ProtocolJson.json.decodeFromJsonElement<List<JoystickButtonSpec>>(it)
        } ?: emptyList()
        val human = optBoolean(params, "human", false)
        val jitter = optInt(params, "jitter", 0, 200)

        GestureEngine.validateJoystickParams(
            x = x,
            y = y,
            angleDeg = angle,
            distance = distance,
            dx = dx,
            dy = dy,
            waypoints = waypoints,
            moveMs = moveMs,
            holdMs = holdMs,
            buttons = buttons,
            jitter = jitter,
        )
        return ValidatedJoystick(x, y, angle, distance, dx, dy, waypoints, moveMs, holdMs, buttons, human, jitter)
    }

    fun parseTwoFingerSwipe(params: JsonObject): ValidatedTwoFingerSwipe {
        val x1 = requireInt(params, "x1", 0, 100_000)
        val y1 = requireInt(params, "y1", 0, 100_000)
        val x2 = requireInt(params, "x2", 0, 100_000)
        val y2 = requireInt(params, "y2", 0, 100_000)
        val spacing = optInt(params, "spacing", 10, 2_000) ?: 140
        val durationMs = optLong(params, "durationMs", 1L, GestureEngine.MAX_STROKE_DURATION_MS) ?: 350L
        val human = optBoolean(params, "human", false)
        val jitter = optInt(params, "jitter", 0, 200)
        return ValidatedTwoFingerSwipe(x1, y1, x2, y2, spacing, durationMs, human, jitter)
    }

    fun parseRotate(params: JsonObject): ValidatedRotate {
        val x = requireInt(params, "x", 0, 100_000)
        val y = requireInt(params, "y", 0, 100_000)
        val angle = requireDouble(params, "angle", -720.0, 720.0)
        require(angle != 0.0) { "Parameter 'angle' for rotate must be non-zero." }
        val radius = optInt(params, "radius", 10, 5_000) ?: 200
        val startAngle = optDouble(params, "startAngle", -3_600.0, 3_600.0) ?: 0.0
        val durationMs = optLong(params, "durationMs", 10L, GestureEngine.MAX_STROKE_DURATION_MS) ?: 400L
        val human = optBoolean(params, "human", false)
        return ValidatedRotate(x, y, angle, radius, startAngle, durationMs, human)
    }

    fun parseGesture(params: JsonObject): Pair<List<GestureStrokeSpec>?, List<GestureSegmentSpec>?> {
        val segmentsJson = optArray(params, "segments")
        val strokesJson = optArray(params, "strokes")
        require((segmentsJson != null) xor (strokesJson != null)) {
            "gesture requires either 'strokes' or 'segments' (and not both)."
        }
        return if (segmentsJson != null) {
            val segments = ProtocolJson.json.decodeFromJsonElement<List<GestureSegmentSpec>>(segmentsJson)
            GestureEngine.planGestureSegments(segments, 100_000, 100_000)
            null to segments
        } else {
            val strokes = ProtocolJson.json.decodeFromJsonElement<List<GestureStrokeSpec>>(strokesJson!!)
            GestureEngine.planGestureStrokes(strokes, 100_000, 100_000, allowContinuations = false)
            strokes to null
        }
    }

    fun parseCombo(params: JsonObject): List<dev.omnipilot.app.accessibility.ComboExecutionItem> {
        val stepsJson = optArray(params, "steps")
        val hasBurstField = !isAbsent(params["x"]) || !isAbsent(params["y"]) || !isAbsent(params["count"])
        require((stepsJson != null) xor hasBurstField) {
            "combo requires either 'steps' or burst shorthand (x, y, count), and not both."
        }
        return if (stepsJson != null) {
            val steps = ProtocolJson.json.decodeFromJsonElement<List<ComboStepSpec>>(stepsJson)
            ComboPlanner.planSteps(steps)
        } else {
            val x = requireInt(params, "x", 0, 100_000)
            val y = requireInt(params, "y", 0, 100_000)
            val count = requireInt(params, "count", 1, ComboPlanner.MAX_COMBO_STEPS)
            val intervalMs = optLong(params, "intervalMs", 0L, 10_000L) ?: 40L
            val durationMs = optLong(params, "durationMs", 1L, 5_000L) ?: 30L
            val jitter = optInt(params, "jitter", 0, 200)
            val human = optBoolean(params, "human", false)
            ComboPlanner.planBurst(x, y, count, intervalMs, durationMs, jitter, human)
        }
    }

    fun parseType(params: JsonObject): ValidatedType {
        val text = requireString(params, "text")
        val clear = optBoolean(params, "clear", false)
        val submit = optBoolean(params, "submit", false)
        val mode = optString(params, "mode") ?: "auto"
        require(mode in TYPE_MODES) {
            "Invalid type mode '$mode'. Allowed: ${TYPE_MODES.joinToString(", ")}"
        }
        val defaultDelay = if (mode == "step") 35L else 0L
        val delayMs = optLong(params, "delayMs", 0L, 2_000L) ?: defaultDelay
        return ValidatedType(text, clear, submit, mode, delayMs)
    }

    fun parseKey(params: JsonObject): String {
        val raw = requireString(params, "key")
        val normalized = raw.uppercase()
        require(normalized in ALLOWED_KEYS) {
            "Invalid key '$raw'. Allowed: ${ALLOWED_KEYS.joinToString(", ")}"
        }
        return normalized
    }

    fun parseKeyRepeat(params: JsonObject): Int = optInt(params, "repeat", 1, 50) ?: 1

    fun parseScreenshot(params: JsonObject, defaultIncludeUi: Boolean = true): ValidatedScreenshot {
        val includeUi = optBoolean(params, "includeUi", defaultIncludeUi)
        val method = optString(params, "method") ?: "auto"
        require(method in SCREENSHOT_METHODS) {
            "Invalid screenshot method '$method'."
        }
        return ValidatedScreenshot(includeUi, method)
    }

    fun parseAudio(params: JsonObject): ValidatedAudio {
        val durationSec = optInt(params, "durationSec", 1, 60) ?: 5
        val source = optString(params, "source") ?: "internal"
        require(source in AUDIO_SOURCES) {
            "Invalid audio source '$source'."
        }
        return ValidatedAudio(durationSec, source)
    }

    fun parseClipboard(params: JsonObject): ValidatedClipboard {
        val action = requireString(params, "action")
        require(action == "get" || action == "set") {
            "clipboard action must be 'get' or 'set'."
        }
        val text = if (action == "set") requireString(params, "text") else null
        return ValidatedClipboard(action, text)
    }

    fun parseLaunch(params: JsonObject): ValidatedLaunch {
        val pkg = optString(params, "packageName")?.takeIf { it.isNotBlank() }
        val comp = optString(params, "component")?.takeIf { it.isNotBlank() }
        require(pkg != null || comp != null) {
            "launch requires non-empty 'packageName' or 'component'."
        }
        if (comp != null) {
            require('/' in comp) { "'component' must be in '<package>/<activity>' format." }
        }
        return ValidatedLaunch(pkg, comp)
    }

    fun parseOpenUrl(params: JsonObject): String {
        val url = requireString(params, "url").trim()
        require(url.isNotEmpty()) { "open_url requires non-empty 'url'." }
        val uri = runCatching { URI(url) }.getOrNull()
        require(uri != null && !uri.scheme.isNullOrBlank()) {
            "Invalid URL '$url'. Include a scheme such as https://"
        }
        return url
    }
}
