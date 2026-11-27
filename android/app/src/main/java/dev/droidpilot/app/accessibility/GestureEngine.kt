package dev.droidpilot.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import dev.droidpilot.app.protocol.GestureStrokeSpec
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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

object GestureEngine {
    private const val MIN_STROKE_DURATION_MS = 1L
    private const val MAX_STROKE_DURATION_MS = 60_000L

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

    suspend fun tap(
        service: AccessibilityService,
        x: Int,
        y: Int,
        durationMs: Long,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val cx = clampX(x.toFloat(), screenWidth)
        val cy = clampY(y.toFloat(), screenHeight)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS),
        )
        return dispatch(service, GestureDescription.Builder().addStroke(stroke).build())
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
    ): Boolean {
        val sx = clampX(x1.toFloat(), screenWidth)
        val sy = clampY(y1.toFloat(), screenHeight)
        val ex = clampX(x2.toFloat(), screenWidth)
        val ey = clampY(y2.toFloat(), screenHeight)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS),
        )
        return dispatch(service, GestureDescription.Builder().addStroke(stroke).build())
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

        val p1 = Path().apply {
            moveTo(vectors.finger1.startX, vectors.finger1.startY)
            lineTo(vectors.finger1.endX, vectors.finger1.endY)
        }
        val p2 = Path().apply {
            moveTo(vectors.finger2.startX, vectors.finger2.startY)
            lineTo(vectors.finger2.endX, vectors.finger2.endY)
        }

        val builder = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, clampedDuration))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, clampedDuration))
        return dispatch(service, builder.build())
    }

    suspend fun customGesture(
        service: AccessibilityService,
        strokes: List<GestureStrokeSpec>,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        require(strokes.isNotEmpty() && strokes.size <= 10) {
            "Gesture supports 1..10 concurrent strokes."
        }
        val builder = GestureDescription.Builder()
        for (spec in strokes) {
            require(spec.points.isNotEmpty()) { "Each stroke must contain at least one [x, y] point." }
            val path = Path()
            val first = spec.points.first()
            require(first.size == 2 && first[0].isFinite() && first[1].isFinite()) {
                "Each point must be a finite [x, y] pair."
            }
            path.moveTo(clampX(first[0], screenWidth), clampY(first[1], screenHeight))
            for (i in 1 until spec.points.size) {
                val pt = spec.points[i]
                require(pt.size == 2 && pt[0].isFinite() && pt[1].isFinite()) {
                    "Each point must be a finite [x, y] pair."
                }
                path.lineTo(clampX(pt[0], screenWidth), clampY(pt[1], screenHeight))
            }
            val safeStart = spec.startMs.coerceIn(0L, MAX_STROKE_DURATION_MS - 1L)
            val safeDuration = spec.durationMs.coerceIn(MIN_STROKE_DURATION_MS, MAX_STROKE_DURATION_MS - safeStart)
            builder.addStroke(
                GestureDescription.StrokeDescription(
                    path,
                    safeStart,
                    safeDuration,
                ),
            )
        }
        return dispatch(service, builder.build())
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
