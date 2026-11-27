package dev.droidpilot.app

import dev.droidpilot.app.accessibility.ComboPlanner
import dev.droidpilot.app.accessibility.ComboRunner
import dev.droidpilot.app.accessibility.ComboStepExecutor
import dev.droidpilot.app.accessibility.FocusCandidate
import dev.droidpilot.app.accessibility.GestureEngine
import dev.droidpilot.app.accessibility.NavDirection
import dev.droidpilot.app.accessibility.UiNavigator
import dev.droidpilot.app.accessibility.Vec2
import dev.droidpilot.app.protocol.ComboStepSpec
import dev.droidpilot.app.protocol.GestureSegmentSpec
import dev.droidpilot.app.protocol.GestureStrokeSpec
import dev.droidpilot.app.protocol.JoystickButtonSpec
import dev.droidpilot.app.security.PausedByUserException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class GamingInputAndComboTest {

    @Test
    fun sampleQuadraticBezier_curvesThroughMidpointAndClampsBounds() {
        val pts = GestureEngine.sampleQuadraticBezier(
            p0 = Vec2(100f, 1000f),
            control = Vec2(200f, 500f),
            p2 = Vec2(100f, 100f),
            steps = 16,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(17, pts.size)
        assertEquals(100f, pts.first().x, 0.01f)
        assertEquals(100f, pts.last().x, 0.01f)
        // Midpoint B(0.5) = 0.25*100 + 0.5*200 + 0.25*100 = 150
        assertEquals(150f, pts[8].x, 0.01f)

        val clamped = GestureEngine.sampleQuadraticBezier(
            p0 = Vec2(0f, 0f),
            control = Vec2(-500f, 5000f),
            p2 = Vec2(1079f, 2399f),
            steps = 8,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue(clamped.all { it.x in 0f..1079f && it.y in 0f..2399f })
    }

    @Test
    fun sampleCatmullRom_passesThroughWaypointsSmoothly() {
        val waypoints = listOf(Vec2(100f, 800f), Vec2(300f, 650f), Vec2(600f, 700f), Vec2(900f, 400f))
        val sampled = GestureEngine.sampleCatmullRom(waypoints, screenWidth = 1080, screenHeight = 2400, samplesPerSegment = 8)
        assertEquals(25, sampled.size)
        assertEquals(100f, sampled[0].x, 0.01f)
        assertEquals(300f, sampled[8].x, 0.01f)
        assertEquals(650f, sampled[8].y, 0.01f)
        assertEquals(600f, sampled[16].x, 0.01f)
        assertEquals(900f, sampled.last().x, 0.01f)
    }

    @Test
    fun swipeTrajectory_appliesCurveAndClampsHumanJitter() {
        val straight = GestureEngine.computeSwipeTrajectory(
            x1 = 500,
            y1 = 1500,
            x2 = 500,
            y2 = 600,
            durationMs = 300,
            curve = null,
            jitter = null,
            human = false,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(2, straight.points.size)
        assertFalse(straight.isQuadraticControl)

        val curved = GestureEngine.computeSwipeTrajectory(
            x1 = 5,
            y1 = 1500,
            x2 = 5,
            y2 = 600,
            durationMs = 300,
            curve = 80,
            jitter = 15,
            human = true,
            screenWidth = 1080,
            screenHeight = 2400,
            random = Random(42),
        )
        assertEquals(3, curved.points.size)
        assertTrue(curved.isQuadraticControl)
        assertTrue(curved.points.all { it.x in 0f..1079f && it.y in 0f..2399f })
        assertTrue(curved.durationMs in 100L..60_000L)
    }

    @Test
    fun multiTapStrokes_validatesBoundsAndStagger() {
        val strokes = GestureEngine.computeMultiTapStrokes(
            points = listOf(listOf(200f, 1600f), listOf(900f, 1800f), listOf(950f, 1500f)),
            durationMs = 60L,
            staggerMs = 20L,
            human = false,
            jitter = 0,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(3, strokes.size)
        assertEquals(0L, strokes[0].startMs)
        assertEquals(20L, strokes[1].startMs)
        assertEquals(40L, strokes[2].startMs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun multiTapStrokes_rejectsSingleFinger() {
        GestureEngine.computeMultiTapStrokes(
            points = listOf(listOf(500f, 500f)),
            durationMs = 50L,
            staggerMs = 0L,
            human = false,
            jitter = null,
            screenWidth = 1080,
            screenHeight = 2400,
        )
    }

    @Test
    fun twoFingerSwipe_maintainsParallelSpacingAndBounds() {
        val strokes = GestureEngine.computeTwoFingerSwipeStrokes(
            x1 = 540,
            y1 = 1600,
            x2 = 540,
            y2 = 600,
            spacing = 200,
            durationMs = 350,
            human = false,
            jitter = 0,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(2, strokes.size)
        val dist = abs(strokes[0].points.first().x - strokes[1].points.first().x)
        assertEquals(200f, dist, 1.5f)
        assertEquals(strokes[0].points.first().y, strokes[1].points.first().y, 1.5f)
    }

    @Test
    fun rotateStrokes_computesOppositeCircularArcsAndRejectsZeroAngle() {
        val cw = GestureEngine.computeRotateStrokes(
            centerX = 540,
            centerY = 1200,
            angleDeg = 90.0,
            radius = 200,
            startAngleDeg = 0.0,
            durationMs = 400L,
            human = false,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(2, cw.size)
        // Start: finger1 at (740, 1200), finger2 at (340, 1200)
        assertEquals(740f, cw[0].points.first().x, 0.5f)
        assertEquals(1200f, cw[0].points.first().y, 0.5f)
        assertEquals(340f, cw[1].points.first().x, 0.5f)
        // After +90 deg clockwise in screen space: finger1 at (540, 1400), finger2 at (540, 1000)
        assertEquals(540f, cw[0].points.last().x, 1.0f)
        assertEquals(1400f, cw[0].points.last().y, 1.0f)
        assertEquals(540f, cw[1].points.last().x, 1.0f)
        assertEquals(1000f, cw[1].points.last().y, 1.0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rotateStrokes_rejectsZeroAngle() {
        GestureEngine.computeRotateStrokes(
            centerX = 540,
            centerY = 1200,
            angleDeg = 0.0,
            radius = 200,
            durationMs = 300L,
            screenWidth = 1080,
            screenHeight = 2400,
        )
    }

    @Test
    fun joystick_polarDeltaWaypointsAndStraddlingButtonsSplitCleanly() {
        val upPts = GestureEngine.computeJoystickPoints(
            x = 240,
            y = 1800,
            angleDeg = 90.0,
            distance = 150,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(240f, upPts[1].x, 0.5f)
        assertEquals(1650f, upPts[1].y, 0.5f)

        val deltaPts = GestureEngine.computeJoystickPoints(
            x = 240,
            y = 1800,
            dx = -100,
            dy = 50,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(140f, deltaPts[1].x, 0.5f)
        assertEquals(1850f, deltaPts[1].y, 0.5f)

        // Button[0] inside seg1, Button[1] straddling moveMs=120, Button[2] inside seg2
        val segments = GestureEngine.buildJoystickSegments(
            x = 240,
            y = 1800,
            angleDeg = 0.0,
            distance = 120,
            moveMs = 120L,
            holdMs = 500L,
            buttons = listOf(
                JoystickButtonSpec(x = 900, y = 1700, atMs = 20L, durationMs = 50L),
                JoystickButtonSpec(x = 950, y = 1800, atMs = 100L, durationMs = 80L),
                JoystickButtonSpec(x = 850, y = 1600, atMs = 200L, durationMs = 60L),
            ),
            human = false,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(2, segments.size)
        val seg1 = segments[0]
        val seg2 = segments[1]

        val joy1 = seg1.first { it.id == "joy" }
        assertTrue(joy1.willContinue)
        val joy2 = seg2.first { it.continuesFrom == "joy" }
        assertFalse(joy2.willContinue)
        assertEquals(500L, joy2.durationMs)
        assertEquals(joy1.points.last(), joy2.points.first())

        // Split button_1 across segments
        val btn1Part1 = seg1.firstOrNull { it.id == "btn_1" }
        val btn1Part2 = seg2.firstOrNull { it.continuesFrom == "btn_1" }
        assertNotNull(btn1Part1)
        assertNotNull(btn1Part2)
        assertEquals(20L, btn1Part1!!.durationMs)
        assertEquals(60L, btn1Part2!!.durationMs)
        assertEquals(0L, btn1Part2.startMs)

        // Button_2 shifted relative to seg2 start (200 - 120 = 80)
        val btn2 = seg2.first { it.points.first().x == 850f }
        assertEquals(80L, btn2.startMs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun gestureSegments_rejectsWillContinueOnFinalSegment() {
        GestureEngine.planGestureSegments(
            segments = listOf(
                GestureSegmentSpec(
                    strokes = listOf(
                        GestureStrokeSpec(
                            points = listOf(listOf(100f, 100f), listOf(200f, 200f)),
                            willContinue = true,
                        ),
                    ),
                ),
            ),
            screenWidth = 1080,
            screenHeight = 2400,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun comboPlanner_enforcesMax50StepsAnd60sDurationCap() {
        val tooMany = (1..51).map { ComboStepSpec(type = "tap", x = 100, y = 100, durationMs = 20L) }
        ComboPlanner.planSteps(tooMany)
    }

    @Test(expected = IllegalArgumentException::class)
    fun comboPlanner_rejectsTotalDurationAbove60s() {
        val tooLong = listOf(
            ComboStepSpec(type = "wait", durationMs = 30_000L),
            ComboStepSpec(type = "wait", durationMs = 30_000L),
            ComboStepSpec(type = "tap", x = 100, y = 100, durationMs = 10L),
        )
        ComboPlanner.planSteps(tooLong)
    }

    @Test
    fun comboRunner_abortsImmediatelyWhenPausedMidWait() = runTest {
        val pausedFlow = MutableStateFlow(false)
        var executedCount = 0
        val items = ComboPlanner.planSteps(
            listOf(
                ComboStepSpec(type = "tap", x = 100, y = 200, durationMs = 30L),
                ComboStepSpec(type = "wait", durationMs = 15_000L),
                ComboStepSpec(type = "tap", x = 300, y = 400, durationMs = 30L),
            ),
        )

        val job = async {
            runCatching {
                ComboRunner.execute(
                    items = items,
                    isPausedFlow = pausedFlow,
                    nowMs = { testScheduler.currentTime },
                    executor = object : ComboStepExecutor {
                        override suspend fun executeStep(step: ComboStepSpec): Boolean {
                            executedCount += 1
                            return true
                        }
                    },
                )
            }
        }

        delay(200L)
        pausedFlow.value = true
        val outcome = job.await()
        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull() is PausedByUserException)
        assertEquals(1, executedCount)
        assertTrue(testScheduler.currentTime < 1_000L)
    }

    @Test
    fun uiNavigator_picksSpatialDpadAndTabCandidates() {
        val grid = listOf(
            FocusCandidate(0, 100, 100, 300, 200, isFocused = true),
            FocusCandidate(1, 500, 100, 700, 200, isFocused = false),
            FocusCandidate(2, 100, 400, 300, 500, isFocused = false),
            FocusCandidate(3, 500, 400, 700, 500, isFocused = false),
        )
        assertEquals(1, UiNavigator.pickNextFocusIndex(grid, 0, NavDirection.RIGHT))
        assertEquals(2, UiNavigator.pickNextFocusIndex(grid, 0, NavDirection.DOWN))
        assertEquals(0, UiNavigator.pickNextFocusIndex(grid, 2, NavDirection.UP))
        assertEquals(2, UiNavigator.pickNextFocusIndex(grid, 3, NavDirection.LEFT))
        assertNull(UiNavigator.pickNextFocusIndex(grid, 0, NavDirection.LEFT))
        assertEquals(1, UiNavigator.pickNextFocusIndex(grid, 0, NavDirection.NEXT))
        assertEquals(0, UiNavigator.pickNextFocusIndex(grid, 3, NavDirection.NEXT))
    }
}
