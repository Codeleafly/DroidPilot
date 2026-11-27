package dev.droidpilot.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import dev.droidpilot.app.protocol.GestureSegmentSpec
import dev.droidpilot.app.protocol.GestureStrokeSpec
import dev.droidpilot.app.protocol.JoystickButtonSpec
import dev.droidpilot.app.security.PausedByUserException
import dev.droidpilot.app.security.SafetyGate
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class Vec2(
    val x: Float,
    val y: Float,
)

data class StrokeSegment(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
)

data class PinchVectors(
    val finger1: StrokeSegment,
    val finger2: StrokeSegment,
)

data class PlannedStroke(
    val id: String? = null,
    val continuesFrom: String? = null,
    val points: List<Vec2>,
    val startMs: Long = 0L,
    val durationMs: Long = 300L,
    val smooth: Boolean = false,
    val willContinue: Boolean = false,
    val isQuadraticControl: Boolean = false,
)

object GestureEngine {
    const val MIN_STROKE_DURATION_MS = 1L
    const val MAX_STROKE_DURATION_MS = 60_000L
    const val MAX_STROKES_PER_GESTURE = 10
    const val MAX_SEGMENTS_PER_GESTURE = 20

    fun clampX(x: Float, screenWidth: Int): Float {
        if (!x.isFinite()) return 0f
        val maxX = max(0, screenWidth - 1).toFloat()
        return min(max(0f, x), maxX)
    }

    fun clampY(y: Float, screenHeight: Int): Float {
        if (!y.isFinite()) return 0f
        val maxY = max(0, screenHeight - 1).toFloat()
        return min(max(0f, y), maxY)
    }

    fun clampVec(x: Float, y: Float, screenWidth: Int, screenHeight: Int): Vec2 {
        return Vec2(clampX(x, screenWidth), clampY(y, screenHeight))
    }

    fun computeEffectiveJitter(human: Boolean, jitter: Int?, defaultHumanJitter: Int = 4): Int {
        if (jitter != null) return jitter.coerceIn(0, 200)
        return if (human) defaultHumanJitter else 0
    }

    fun computeJitteredPoint(
        x: Float,
        y: Float,
        jitterPx: Int,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): Vec2 {
        val j = jitterPx.coerceIn(0, 200)
        if (j == 0) return clampVec(x, y, screenWidth, screenHeight)
        val dx = (random.nextFloat() * 2f - 1f) * j
        val dy = (random.nextFloat() * 2f - 1f) * j
        return clampVec(x + dx, y + dy, screenWidth, screenHeight)
    }

    fun computeHumanDuration(
        baseDurationMs: Long,
        human: Boolean,
        random: Random = Random.Default,
    ): Long {
        val clamped = baseDurationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS)
        if (!human) return clamped
        return if (clamped < 200L) {
            val low = max(25L, (clamped * 0.75).roundToInt().toLong())
            val high = min(180L, (clamped * 1.45).roundToInt().toLong() + 15L)
            if (high <= low) low else random.nextLong(low, high + 1L)
        } else {
            val low = max(100L, (clamped * 0.88).roundToInt().toLong())
            val high = min(MAX_STROKE_DURATION_MS, (clamped * 1.15).roundToInt().toLong())
            if (high <= low) low else random.nextLong(low, high + 1L)
        }
    }

    /**
     * Evaluates a quadratic Bezier curve B(t) = (1-t)^2 P0 + 2(1-t)t P1 + t^2 P2,
     * clamped inside screen bounds.
     */
    fun sampleQuadraticBezier(
        p0: Vec2,
        control: Vec2,
        p2: Vec2,
        steps: Int = 16,
        screenWidth: Int,
        screenHeight: Int,
    ): List<Vec2> {
        val safeSteps = steps.coerceIn(2, 128)
        val out = ArrayList<Vec2>(safeSteps + 1)
        for (i in 0..safeSteps) {
            val t = i.toFloat() / safeSteps
            val inv = 1f - t
            val x = inv * inv * p0.x + 2f * inv * t * control.x + t * t * p2.x
            val y = inv * inv * p0.y + 2f * inv * t * control.y + t * t * p2.y
            out.add(clampVec(x, y, screenWidth, screenHeight))
        }
        return out
    }

    /**
     * Evaluates a smooth Catmull-Rom spline passing through every waypoint in [points],
     * clamped inside screen bounds.
     */
    fun sampleCatmullRom(
        points: List<Vec2>,
        screenWidth: Int,
        screenHeight: Int,
        samplesPerSegment: Int = 8,
    ): List<Vec2> {
        if (points.isEmpty()) return emptyList()
        if (points.size <= 2) {
            return points.map { clampVec(it.x, it.y, screenWidth, screenHeight) }
        }
        val segSamples = samplesPerSegment.coerceIn(2, 32)
        val out = ArrayList<Vec2>((points.size - 1) * segSamples + 1)
        for (i in 0 until points.size - 1) {
            val p0 = if (i == 0) points[0] else points[i - 1]
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = if (i + 2 < points.size) points[i + 2] else points.last()

            for (s in 0 until segSamples) {
                val t = s.toFloat() / segSamples
                val t2 = t * t
                val t3 = t2 * t
                val x = 0.5f * (
                    (2f * p1.x) +
                        (-p0.x + p2.x) * t +
                        (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 +
                        (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3
                    )
                val y = 0.5f * (
                    (2f * p1.y) +
                        (-p0.y + p2.y) * t +
                        (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 +
                        (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3
                    )
                out.add(clampVec(x, y, screenWidth, screenHeight))
            }
        }
        out.add(clampVec(points.last().x, points.last().y, screenWidth, screenHeight))
        return out
    }

    /**
     * Computes a swipe stroke with optional human-like micro-jitter, duration variance,
     * and perpendicular quadratic Bezier bow (`curve`).
     */
    fun computeSwipeTrajectory(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        curve: Int?,
        jitter: Int?,
        human: Boolean,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): PlannedStroke {
        val effJitter = computeEffectiveJitter(human, jitter)
        val start = computeJitteredPoint(x1.toFloat(), y1.toFloat(), effJitter, screenWidth, screenHeight, random)
        val end = computeJitteredPoint(x2.toFloat(), y2.toFloat(), effJitter, screenWidth, screenHeight, random)
        val effDuration = computeHumanDuration(durationMs, human, random)

        val dx = end.x - start.x
        val dy = end.y - start.y
        val dist = hypot(dx, dy)

        val curveOffset: Float = when {
            curve != null -> curve.toFloat()
            human && dist >= 10f -> {
                val sign = if (random.nextBoolean()) 1f else -1f
                val mag = (dist * (0.05f + random.nextFloat() * 0.06f)).coerceIn(10f, 65f)
                sign * mag
            }
            else -> 0f
        }

        if (abs(curveOffset) < 0.5f || dist < 1f) {
            return PlannedStroke(
                points = listOf(start, end),
                startMs = 0L,
                durationMs = effDuration,
            )
        }

        val perpX = -dy / dist
        val perpY = dx / dist
        val tMid = if (human) 0.44f + random.nextFloat() * 0.12f else 0.5f
        val ctrl = clampVec(
            start.x + dx * tMid + perpX * curveOffset,
            start.y + dy * tMid + perpY * curveOffset,
            screenWidth,
            screenHeight,
        )
        return PlannedStroke(
            points = listOf(start, ctrl, end),
            startMs = 0L,
            durationMs = effDuration,
            smooth = true,
            isQuadraticControl = true,
        )
    }

    /**
     * Computes two symmetric diagonal stroke paths around `(centerX, centerY)`.
     * - `scale > 1.0`: fingers move outward (zoom in / pinch open).
     * - `scale < 1.0`: fingers move inward (zoom out / pinch close).
     */
    fun computePinchVectors(
        centerX: Int,
        centerY: Int,
        scale: Double,
        spread: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): PinchVectors {
        val halfDiagonal = (spread.toDouble() / 2.0) / sqrt(2.0)
        val clampedScale = scale.coerceIn(0.05, 20.0)

        val startHalf: Double
        val endHalf: Double
        if (clampedScale > 1.0) {
            endHalf = max(24.0, halfDiagonal)
            startHalf = min(endHalf - 4.0, max(10.0, endHalf / clampedScale))
        } else if (clampedScale < 1.0) {
            startHalf = max(24.0, halfDiagonal)
            endHalf = min(startHalf - 4.0, max(10.0, startHalf * clampedScale))
        } else {
            startHalf = max(20.0, halfDiagonal)
            endHalf = startHalf
        }

        val cx = centerX.toDouble()
        val cy = centerY.toDouble()

        val f1 = StrokeSegment(
            startX = clampX((cx - startHalf).toFloat(), screenWidth),
            startY = clampY((cy - startHalf).toFloat(), screenHeight),
            endX = clampX((cx - endHalf).toFloat(), screenWidth),
            endY = clampY((cy - endHalf).toFloat(), screenHeight),
        )
        val f2 = StrokeSegment(
            startX = clampX((cx + startHalf).toFloat(), screenWidth),
            startY = clampY((cy + startHalf).toFloat(), screenHeight),
            endX = clampX((cx + endHalf).toFloat(), screenWidth),
            endY = clampY((cy + endHalf).toFloat(), screenHeight),
        )
        return PinchVectors(f1, f2)
    }

    fun computeMultiTapStrokes(
        points: List<List<Float>>,
        durationMs: Long,
        staggerMs: Long,
        human: Boolean,
        jitter: Int?,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): List<PlannedStroke> {
        require(points.size in 2..MAX_STROKES_PER_GESTURE) {
            "multi_tap requires 2..$MAX_STROKES_PER_GESTURE points."
        }
        require(staggerMs in 0L..5_000L) { "staggerMs must be in 0..5000." }
        val baseDur = durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS)
        require((points.size - 1) * staggerMs + baseDur <= MAX_STROKE_DURATION_MS) {
            "multi_tap total span exceeds ${MAX_STROKE_DURATION_MS}ms."
        }

        val effJitter = computeEffectiveJitter(human, jitter)
        return points.mapIndexed { idx, pt ->
            require(pt.size == 2 && pt[0].isFinite() && pt[1].isFinite()) {
                "Each multi_tap point must be a finite [x, y] pair."
            }
            val pos = computeJitteredPoint(pt[0], pt[1], effJitter, screenWidth, screenHeight, random)
            val humanStagger = if (human && idx > 0) random.nextLong(0L, 15L) else 0L
            val start = (idx * staggerMs + humanStagger).coerceIn(0L, MAX_STROKE_DURATION_MS - 1L)
            val dur = computeHumanDuration(baseDur, human, random)
                .coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS - start)
            PlannedStroke(
                points = listOf(pos),
                startMs = start,
                durationMs = dur,
            )
        }
    }

    fun computeTwoFingerSwipeStrokes(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        spacing: Int,
        durationMs: Long,
        human: Boolean,
        jitter: Int?,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): List<PlannedStroke> {
        require(spacing in 10..2_000) { "spacing must be in 10..2000." }
        val dx = (x2 - x1).toFloat()
        val dy = (y2 - y1).toFloat()
        val len = hypot(dx, dy)
        val perpX = if (len >= 1f) -dy / len else 1f
        val perpY = if (len >= 1f) dx / len else 0f
        val half = spacing / 2f
        val effJitter = computeEffectiveJitter(human, jitter)
        val sharedCurve = if (human && len >= 12f) {
            val sign = if (random.nextBoolean()) 1f else -1f
            (sign * (len * 0.06f).coerceIn(8f, 45f)).roundToInt()
        } else {
            0
        }

        val f1 = computeSwipeTrajectory(
            x1 = (x1 - perpX * half).roundToInt(),
            y1 = (y1 - perpY * half).roundToInt(),
            x2 = (x2 - perpX * half).roundToInt(),
            y2 = (y2 - perpY * half).roundToInt(),
            durationMs = durationMs,
            curve = sharedCurve,
            jitter = effJitter,
            human = human,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            random = random,
        )
        val f2 = computeSwipeTrajectory(
            x1 = (x1 + perpX * half).roundToInt(),
            y1 = (y1 + perpY * half).roundToInt(),
            x2 = (x2 + perpX * half).roundToInt(),
            y2 = (y2 + perpY * half).roundToInt(),
            durationMs = durationMs,
            curve = sharedCurve,
            jitter = effJitter,
            human = human,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            random = random,
        ).let {
            if (human) {
                val stagger = random.nextLong(0L, 14L)
                it.copy(
                    startMs = stagger,
                    durationMs = it.durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS - stagger),
                )
            } else {
                it
            }
        }
        return listOf(f1, f2)
    }

    fun computeRotateStrokes(
        centerX: Int,
        centerY: Int,
        angleDeg: Double,
        radius: Int,
        startAngleDeg: Double = 0.0,
        durationMs: Long,
        human: Boolean = false,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): List<PlannedStroke> {
        require(angleDeg.isFinite() && angleDeg != 0.0 && angleDeg in -720.0..720.0) {
            "rotate angle must be non-zero in [-720, 720]."
        }
        require(radius in 10..5_000) { "rotate radius must be in 10..5000." }
        require(startAngleDeg.isFinite()) { "startAngle must be finite." }

        val steps = (abs(angleDeg) / 6.0).roundToInt().coerceIn(8, 64)
        val startRad = Math.toRadians(startAngleDeg)
        val deltaRad = Math.toRadians(angleDeg)
        val effRadius = if (human) (radius + random.nextInt(-3, 4)).coerceAtLeast(10).toDouble() else radius.toDouble()
        val effDuration = computeHumanDuration(durationMs, human, random).coerceIn(10L, MAX_STROKE_DURATION_MS)

        val finger1Pts = ArrayList<Vec2>(steps + 1)
        val finger2Pts = ArrayList<Vec2>(steps + 1)
        for (i in 0..steps) {
            val theta = startRad + deltaRad * (i.toDouble() / steps)
            val cosT = cos(theta)
            val sinT = sin(theta)
            finger1Pts.add(
                clampVec(
                    (centerX + effRadius * cosT).toFloat(),
                    (centerY + effRadius * sinT).toFloat(),
                    screenWidth,
                    screenHeight,
                ),
            )
            finger2Pts.add(
                clampVec(
                    (centerX - effRadius * cosT).toFloat(),
                    (centerY - effRadius * sinT).toFloat(),
                    screenWidth,
                    screenHeight,
                ),
            )
        }

        return listOf(
            PlannedStroke(points = finger1Pts, startMs = 0L, durationMs = effDuration, smooth = true),
            PlannedStroke(points = finger2Pts, startMs = 0L, durationMs = effDuration, smooth = true),
        )
    }

    /**
     * Computes joystick trajectory points from `(x, y)` using one of:
     * - polar (`angleDeg` where 0=right, 90=up, 180=left, 270=down + `distance`)
     * - delta (`dx`, `dy`)
     * - `waypoints` (`[[wx, wy], ...]`)
     */
    fun computeJoystickPoints(
        x: Int,
        y: Int,
        angleDeg: Double? = null,
        distance: Int? = null,
        dx: Int? = null,
        dy: Int? = null,
        waypoints: List<List<Float>>? = null,
        jitterPx: Int = 0,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): List<Vec2> {
        val hasPolar = angleDeg != null || distance != null
        val hasDelta = dx != null || dy != null
        val hasWaypoints = waypoints != null
        val modeCount = (if (hasPolar) 1 else 0) + (if (hasDelta) 1 else 0) + (if (hasWaypoints) 1 else 0)
        require(modeCount == 1) {
            "joystick requires exactly one target mode: (angle + distance), (dx + dy), or waypoints."
        }

        val start = computeJitteredPoint(x.toFloat(), y.toFloat(), jitterPx, screenWidth, screenHeight, random)
        return when {
            hasPolar -> {
                require(angleDeg != null && angleDeg.isFinite() && distance != null && distance in 1..5_000) {
                    "Polar joystick requires finite angle and distance in 1..5000."
                }
                val rad = Math.toRadians(angleDeg)
                val targetX = x + distance * cos(rad)
                val targetY = y - distance * sin(rad)
                val end = computeJitteredPoint(targetX.toFloat(), targetY.toFloat(), jitterPx, screenWidth, screenHeight, random)
                listOf(start, end)
            }
            hasDelta -> {
                require(dx != null && dy != null && dx in -5_000..5_000 && dy in -5_000..5_000) {
                    "Delta joystick requires dx and dy in -5000..5000."
                }
                val end = computeJitteredPoint((x + dx).toFloat(), (y + dy).toFloat(), jitterPx, screenWidth, screenHeight, random)
                listOf(start, end)
            }
            else -> {
                val wps = waypoints!!
                require(wps.size in 1..20) { "joystick waypoints must contain 1..20 points." }
                val pts = ArrayList<Vec2>(wps.size + 1)
                pts.add(start)
                for (wp in wps) {
                    require(wp.size == 2 && wp[0].isFinite() && wp[1].isFinite()) {
                        "Each joystick waypoint must be a finite [x, y] pair."
                    }
                    pts.add(computeJitteredPoint(wp[0], wp[1], jitterPx, screenWidth, screenHeight, random))
                }
                pts
            }
        }
    }

    /**
     * Builds 1 or 2 chained gesture segments for a virtual thumbstick move + directional hold,
     * scheduling concurrent right-thumb [buttons] seamlessly across the move and hold segments.
     */
    fun buildJoystickSegments(
        x: Int,
        y: Int,
        angleDeg: Double? = null,
        distance: Int? = null,
        dx: Int? = null,
        dy: Int? = null,
        waypoints: List<List<Float>>? = null,
        moveMs: Long? = null,
        holdMs: Long = 500L,
        buttons: List<JoystickButtonSpec> = emptyList(),
        human: Boolean = false,
        jitter: Int? = null,
        screenWidth: Int,
        screenHeight: Int,
        random: Random = Random.Default,
    ): List<List<PlannedStroke>> {
        val defaultMoveMs = if (waypoints != null) max(120L, waypoints.size * 80L) else 120L
        val safeMoveMs = (moveMs ?: defaultMoveMs).coerceIn(1L, 30_000L)
        val safeHoldMs = holdMs.coerceIn(0L, 55_000L)
        val totalMs = safeMoveMs + safeHoldMs
        require(totalMs <= MAX_STROKE_DURATION_MS) {
            "joystick moveMs + holdMs exceeds ${MAX_STROKE_DURATION_MS}ms."
        }
        require(buttons.size <= 9) { "joystick supports at most 9 concurrent buttons." }

        val effJitter = computeEffectiveJitter(human, jitter, defaultHumanJitter = 3)
        val joyPoints = computeJoystickPoints(
            x = x,
            y = y,
            angleDeg = angleDeg,
            distance = distance,
            dx = dx,
            dy = dy,
            waypoints = waypoints,
            jitterPx = effJitter,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            random = random,
        )

        val btnPlanned = buttons.mapIndexed { idx, btn ->
            require(btn.atMs in 0L until MAX_STROKE_DURATION_MS) { "Button[$idx].atMs out of range." }
            require(btn.durationMs in 1L..10_000L) { "Button[$idx].durationMs must be in 1..10000." }
            require(btn.atMs + btn.durationMs <= totalMs) {
                "Button[$idx] end (${btn.atMs + btn.durationMs}ms) exceeds joystick total (${totalMs}ms)."
            }
            val pos = computeJitteredPoint(btn.x.toFloat(), btn.y.toFloat(), effJitter, screenWidth, screenHeight, random)
            Triple(idx, pos, btn)
        }

        if (safeHoldMs == 0L) {
            val seg = mutableListOf(
                PlannedStroke(
                    id = "joy",
                    points = joyPoints,
                    startMs = 0L,
                    durationMs = safeMoveMs,
                    smooth = joyPoints.size >= 3 || human,
                    willContinue = false,
                ),
            )
            for ((_, pos, btn) in btnPlanned) {
                seg.add(
                    PlannedStroke(
                        points = listOf(pos),
                        startMs = btn.atMs,
                        durationMs = btn.durationMs,
                    ),
                )
            }
            return listOf(seg)
        }

        // Segment 1: [0 .. safeMoveMs], thumb moves to directional edge and stays down (`willContinue = true`)
        val seg1 = mutableListOf(
            PlannedStroke(
                id = "joy",
                points = joyPoints,
                startMs = 0L,
                durationMs = safeMoveMs,
                smooth = joyPoints.size >= 3 || human,
                willContinue = true,
            ),
        )
        // Segment 2: [safeMoveMs .. safeMoveMs + safeHoldMs], thumb holds at end point (`continueStroke`)
        val seg2 = mutableListOf(
            PlannedStroke(
                continuesFrom = "joy",
                points = listOf(joyPoints.last()),
                startMs = 0L,
                durationMs = safeHoldMs,
                willContinue = false,
            ),
        )

        for ((idx, pos, btn) in btnPlanned) {
            val bStart = btn.atMs
            val bEnd = btn.atMs + btn.durationMs
            when {
                bEnd <= safeMoveMs -> {
                    seg1.add(PlannedStroke(points = listOf(pos), startMs = bStart, durationMs = btn.durationMs))
                }
                bStart >= safeMoveMs -> {
                    seg2.add(
                        PlannedStroke(
                            points = listOf(pos),
                            startMs = bStart - safeMoveMs,
                            durationMs = btn.durationMs,
                        ),
                    )
                }
                else -> {
                    // Button overlaps the move->hold transition: split seamlessly via continueStroke
                    val btnId = "btn_$idx"
                    seg1.add(
                        PlannedStroke(
                            id = btnId,
                            points = listOf(pos),
                            startMs = bStart,
                            durationMs = (safeMoveMs - bStart).coerceAtLeast(1L),
                            willContinue = true,
                        ),
                    )
                    seg2.add(
                        PlannedStroke(
                            continuesFrom = btnId,
                            points = listOf(pos),
                            startMs = 0L,
                            durationMs = (bEnd - safeMoveMs).coerceAtLeast(1L),
                            willContinue = false,
                        ),
                    )
                }
            }
        }

        return listOf(seg1, seg2)
    }

    fun planGestureStrokes(
        strokes: List<GestureStrokeSpec>,
        screenWidth: Int,
        screenHeight: Int,
        allowContinuations: Boolean = false,
    ): List<PlannedStroke> {
        require(strokes.size in 1..MAX_STROKES_PER_GESTURE) {
            "Gesture supports 1..$MAX_STROKES_PER_GESTURE concurrent strokes."
        }
        return strokes.map { spec ->
            require(spec.points.isNotEmpty() && spec.points.size <= 500) {
                "Each stroke must contain 1..500 [x, y] points."
            }
            if (!allowContinuations) {
                require(!spec.willContinue && spec.continuesFrom == null) {
                    "willContinue / continuesFrom require multi-segment gesture."
                }
            }
            val pts = spec.points.map { pt ->
                require(pt.size == 2 && pt[0].isFinite() && pt[1].isFinite()) {
                    "Each point must be a finite [x, y] pair."
                }
                clampVec(pt[0], pt[1], screenWidth, screenHeight)
            }
            val safeStart = spec.startMs.coerceIn(0L, MAX_STROKE_DURATION_MS - 1L)
            val safeDuration = spec.durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS - safeStart)
            PlannedStroke(
                id = spec.id,
                continuesFrom = spec.continuesFrom,
                points = pts,
                startMs = safeStart,
                durationMs = safeDuration,
                smooth = spec.smooth,
                willContinue = spec.willContinue,
            )
        }
    }

    fun planGestureSegments(
        segments: List<GestureSegmentSpec>,
        screenWidth: Int,
        screenHeight: Int,
    ): List<List<PlannedStroke>> {
        require(segments.size in 1..MAX_SEGMENTS_PER_GESTURE) {
            "Gesture supports 1..$MAX_SEGMENTS_PER_GESTURE segments."
        }
        var prevContinuedIds = emptySet<String>()
        var totalDurationMs = 0L
        val plannedSegments = ArrayList<List<PlannedStroke>>(segments.size)

        for ((sIdx, seg) in segments.withIndex()) {
            val isLast = sIdx == segments.lastIndex
            val planned = planGestureStrokes(seg.strokes, screenWidth, screenHeight, allowContinuations = true)
            val segmentIds = mutableSetOf<String>()
            val nextContinuedIds = mutableSetOf<String>()
            val usedContinuations = mutableSetOf<String>()
            var segMaxEnd = 0L

            for (stroke in planned) {
                segMaxEnd = max(segMaxEnd, stroke.startMs + stroke.durationMs)
                if (stroke.id != null) {
                    require(segmentIds.add(stroke.id)) {
                        "Segment[$sIdx] has duplicate stroke id '${stroke.id}'."
                    }
                }
                if (stroke.continuesFrom != null) {
                    require(sIdx > 0 && stroke.continuesFrom in prevContinuedIds) {
                        "Segment[$sIdx] continuesFrom '${stroke.continuesFrom}' does not match previous segment willContinue id."
                    }
                    require(usedContinuations.add(stroke.continuesFrom)) {
                        "Segment[$sIdx] continues '${stroke.continuesFrom}' more than once."
                    }
                    require(stroke.startMs == 0L) {
                        "Continued stroke '${stroke.continuesFrom}' must have startMs = 0."
                    }
                }
                if (stroke.willContinue) {
                    require(!isLast) { "Final gesture segment cannot set willContinue = true." }
                    val key = stroke.id ?: "__anonymous__"
                    require(nextContinuedIds.add(key)) {
                        "Multiple willContinue strokes in Segment[$sIdx] require unique stroke ids."
                    }
                }
            }
            totalDurationMs += segMaxEnd
            require(totalDurationMs <= MAX_STROKE_DURATION_MS) {
                "Total gesture segments duration exceeds ${MAX_STROKE_DURATION_MS}ms."
            }
            prevContinuedIds = nextContinuedIds
            plannedSegments.add(planned)
        }
        return plannedSegments
    }

    private fun buildPath(
        planned: PlannedStroke,
        screenWidth: Int,
        screenHeight: Int,
        forcedStart: Vec2? = null,
    ): Pair<Path, Vec2> {
        val rawPoints = if (forcedStart != null) {
            val first = planned.points.first()
            if (hypot(first.x - forcedStart.x, first.y - forcedStart.y) > 0.05f) {
                listOf(forcedStart) + planned.points
            } else {
                listOf(forcedStart) + planned.points.drop(1)
            }
        } else {
            planned.points
        }

        val path = Path()
        if (rawPoints.size == 1) {
            path.moveTo(rawPoints[0].x, rawPoints[0].y)
            return path to rawPoints[0]
        }

        if (planned.isQuadraticControl && rawPoints.size == 3) {
            path.moveTo(rawPoints[0].x, rawPoints[0].y)
            path.quadTo(rawPoints[1].x, rawPoints[1].y, rawPoints[2].x, rawPoints[2].y)
            return path to rawPoints[2]
        }

        if (planned.smooth && rawPoints.size >= 3) {
            val sampled = sampleCatmullRom(rawPoints, screenWidth, screenHeight, samplesPerSegment = 8)
            path.moveTo(sampled[0].x, sampled[0].y)
            for (i in 1 until sampled.size - 1) {
                val midX = (sampled[i].x + sampled[i + 1].x) / 2f
                val midY = (sampled[i].y + sampled[i + 1].y) / 2f
                path.quadTo(sampled[i].x, sampled[i].y, midX, midY)
            }
            path.lineTo(sampled.last().x, sampled.last().y)
            return path to sampled.last()
        }

        path.moveTo(rawPoints[0].x, rawPoints[0].y)
        for (i in 1 until rawPoints.size) {
            path.lineTo(rawPoints[i].x, rawPoints[i].y)
        }
        return path to rawPoints.last()
    }

    suspend fun dispatchPlannedSegments(
        service: AccessibilityService,
        segments: List<List<PlannedStroke>>,
        screenWidth: Int,
        screenHeight: Int,
        isPaused: () -> Boolean = { SafetyGate.isPaused.value },
    ): Boolean {
        var continuedById = mutableMapOf<String, Pair<GestureDescription.StrokeDescription, Vec2>>()
        var anonymousContinuation: Pair<GestureDescription.StrokeDescription, Vec2>? = null

        try {
            for ((segIdx, segment) in segments.withIndex()) {
                if (isPaused()) throw PausedByUserException()
                val builder = GestureDescription.Builder()
                val nextContinuedById = mutableMapOf<String, Pair<GestureDescription.StrokeDescription, Vec2>>()
                var nextAnonymous: Pair<GestureDescription.StrokeDescription, Vec2>? = null

                for (planned in segment) {
                    val canContinueApi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    val useWillContinue = planned.willContinue && segIdx < segments.lastIndex && canContinueApi

                    val prevPair: Pair<GestureDescription.StrokeDescription, Vec2>? = when {
                        planned.continuesFrom != null -> continuedById[planned.continuesFrom]
                            ?: throw IllegalArgumentException("Missing previous stroke for continuesFrom='${planned.continuesFrom}'.")
                        segIdx > 0 && planned.startMs == 0L && segment.size == 1 && anonymousContinuation != null -> anonymousContinuation
                        else -> null
                    }

                    val (path, endVec) = buildPath(planned, screenWidth, screenHeight, forcedStart = prevPair?.second)
                    val safeStart = if (prevPair != null) 0L else planned.startMs.coerceIn(0L, MAX_STROKE_DURATION_MS - 1L)
                    val safeDuration = planned.durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS - safeStart)

                    val stroke = if (prevPair != null && canContinueApi) {
                        prevPair.first.continueStroke(path, 0L, safeDuration, useWillContinue)
                    } else if (useWillContinue && canContinueApi) {
                        GestureDescription.StrokeDescription(path, safeStart, safeDuration, true)
                    } else {
                        GestureDescription.StrokeDescription(path, safeStart, safeDuration)
                    }

                    builder.addStroke(stroke)
                    if (useWillContinue) {
                        if (planned.id != null) {
                            nextContinuedById[planned.id] = stroke to endVec
                        } else {
                            nextAnonymous = stroke to endVec
                        }
                    }
                }

                val dispatched = dispatch(service, builder.build())
                if (isPaused()) throw PausedByUserException()
                if (!dispatched) return false

                continuedById = nextContinuedById
                anonymousContinuation = nextAnonymous
            }
            return true
        } finally {
            continuedById.clear()
            anonymousContinuation = null
        }
    }

    suspend fun tap(
        service: AccessibilityService,
        x: Int,
        y: Int,
        durationMs: Long,
        screenWidth: Int,
        screenHeight: Int,
        human: Boolean = false,
        jitter: Int? = null,
    ): Boolean {
        val effJitter = computeEffectiveJitter(human, jitter)
        val pos = computeJitteredPoint(x.toFloat(), y.toFloat(), effJitter, screenWidth, screenHeight)
        val effDuration = computeHumanDuration(durationMs, human)
        return dispatchPlannedSegments(
            service = service,
            segments = listOf(listOf(PlannedStroke(points = listOf(pos), startMs = 0L, durationMs = effDuration))),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
    }

    suspend fun swipe(
        service: AccessibilityService,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        screenWidth: Int,
        screenHeight: Int,
        human: Boolean = false,
        curve: Int? = null,
        jitter: Int? = null,
    ): Boolean {
        val planned = computeSwipeTrajectory(
            x1 = x1,
            y1 = y1,
            x2 = x2,
            y2 = y2,
            durationMs = durationMs,
            curve = curve,
            jitter = jitter,
            human = human,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        return dispatchPlannedSegments(
            service = service,
            segments = listOf(listOf(planned)),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
    }

    suspend fun pinch(
        service: AccessibilityService,
        centerX: Int,
        centerY: Int,
        scale: Double,
        spread: Int,
        durationMs: Long,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val vectors = computePinchVectors(centerX, centerY, scale, spread, screenWidth, screenHeight)
        val clampedDuration = durationMs.coerceIn(10L, MAX_STROKE_DURATION_MS)
        val strokes = listOf(
            PlannedStroke(
                points = listOf(
                    Vec2(vectors.finger1.startX, vectors.finger1.startY),
                    Vec2(vectors.finger1.endX, vectors.finger1.endY),
                ),
                durationMs = clampedDuration,
            ),
            PlannedStroke(
                points = listOf(
                    Vec2(vectors.finger2.startX, vectors.finger2.startY),
                    Vec2(vectors.finger2.endX, vectors.finger2.endY),
                ),
                durationMs = clampedDuration,
            ),
        )
        return dispatchPlannedSegments(service, listOf(strokes), screenWidth, screenHeight)
    }

    suspend fun multiTap(
        service: AccessibilityService,
        points: List<List<Float>>,
        durationMs: Long,
        staggerMs: Long,
        human: Boolean,
        jitter: Int?,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val strokes = computeMultiTapStrokes(
            points = points,
            durationMs = durationMs,
            staggerMs = staggerMs,
            human = human,
            jitter = jitter,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        return dispatchPlannedSegments(service, listOf(strokes), screenWidth, screenHeight)
    }

    suspend fun twoFingerSwipe(
        service: AccessibilityService,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        spacing: Int,
        durationMs: Long,
        human: Boolean,
        jitter: Int?,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val strokes = computeTwoFingerSwipeStrokes(
            x1 = x1,
            y1 = y1,
            x2 = x2,
            y2 = y2,
            spacing = spacing,
            durationMs = durationMs,
            human = human,
            jitter = jitter,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        return dispatchPlannedSegments(service, listOf(strokes), screenWidth, screenHeight)
    }

    suspend fun rotate(
        service: AccessibilityService,
        centerX: Int,
        centerY: Int,
        angleDeg: Double,
        radius: Int,
        startAngleDeg: Double,
        durationMs: Long,
        human: Boolean,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val strokes = computeRotateStrokes(
            centerX = centerX,
            centerY = centerY,
            angleDeg = angleDeg,
            radius = radius,
            startAngleDeg = startAngleDeg,
            durationMs = durationMs,
            human = human,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        return dispatchPlannedSegments(service, listOf(strokes), screenWidth, screenHeight)
    }

    suspend fun joystick(
        service: AccessibilityService,
        x: Int,
        y: Int,
        angleDeg: Double? = null,
        distance: Int? = null,
        dx: Int? = null,
        dy: Int? = null,
        waypoints: List<List<Float>>? = null,
        moveMs: Long? = null,
        holdMs: Long = 500L,
        buttons: List<JoystickButtonSpec> = emptyList(),
        human: Boolean = false,
        jitter: Int? = null,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val segments = buildJoystickSegments(
            x = x,
            y = y,
            angleDeg = angleDeg,
            distance = distance,
            dx = dx,
            dy = dy,
            waypoints = waypoints,
            moveMs = moveMs,
            holdMs = holdMs,
            buttons = buttons,
            human = human,
            jitter = jitter,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        return dispatchPlannedSegments(service, segments, screenWidth, screenHeight)
    }

    suspend fun customGesture(
        service: AccessibilityService,
        strokes: List<GestureStrokeSpec>,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val planned = planGestureStrokes(strokes, screenWidth, screenHeight, allowContinuations = false)
        return dispatchPlannedSegments(service, listOf(planned), screenWidth, screenHeight)
    }

    suspend fun customGestureSegments(
        service: AccessibilityService,
        segments: List<GestureSegmentSpec>,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val planned = planGestureSegments(segments, screenWidth, screenHeight)
        return dispatchPlannedSegments(service, planned, screenWidth, screenHeight)
    }

    private suspend fun dispatch(service: AccessibilityService, gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val ok = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!ok && cont.isActive) {
                cont.resume(false)
            }
        }
    }
}
