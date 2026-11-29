package dev.omnipilot.app

import dev.omnipilot.app.accessibility.ComboPlanner
import dev.omnipilot.app.accessibility.ComboRunner
import dev.omnipilot.app.accessibility.ComboStepExecutor
import dev.omnipilot.app.accessibility.FocusCandidate
import dev.omnipilot.app.accessibility.GestureEngine
import dev.omnipilot.app.accessibility.NavDirection
import dev.omnipilot.app.accessibility.PilotAccessibilityService
import dev.omnipilot.app.accessibility.UiNavigator
import dev.omnipilot.app.accessibility.Vec2
import dev.omnipilot.app.protocol.ComboStepSpec
import dev.omnipilot.app.protocol.GestureSegmentSpec
import dev.omnipilot.app.protocol.GestureStrokeSpec
import dev.omnipilot.app.protocol.JoystickButtonSpec
import dev.omnipilot.app.security.PausedByUserException
import dev.omnipilot.app.security.SafetyGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    @Test
    fun uiNavigator_handlesNullEmptyAndOverflowBoundsGracefully() {
        assertNull(UiNavigator.pickNextFocusIndex(null, 0, NavDirection.DOWN))
        assertNull(UiNavigator.pickNextFocusIndex(emptyList(), -1, NavDirection.NEXT))

        val huge = listOf(
            FocusCandidate(0, Int.MAX_VALUE - 10, 100, Int.MAX_VALUE, 200, isFocused = true),
            FocusCandidate(1, Int.MAX_VALUE - 10, 500, Int.MAX_VALUE, 600, isFocused = false),
        )
        assertEquals(1, UiNavigator.pickNextFocusIndex(huge, 0, NavDirection.DOWN))
    }

    @Test(expected = IllegalArgumentException::class)
    fun gestureSegments_rejectsUncontinuedWillContinueStroke() {
        GestureEngine.planGestureSegments(
            segments = listOf(
                GestureSegmentSpec(
                    strokes = listOf(
                        GestureStrokeSpec(
                            id = "s1",
                            points = listOf(listOf(100f, 100f), listOf(200f, 200f)),
                            willContinue = true,
                        ),
                    ),
                ),
                GestureSegmentSpec(
                    strokes = listOf(
                        GestureStrokeSpec(
                            points = listOf(listOf(200f, 200f), listOf(300f, 300f)),
                        ),
                    ),
                ),
            ),
            screenWidth = 1080,
            screenHeight = 2400,
        )
    }

    @Test
    fun dispatchSegmentsWithAdapter_releasesActiveContinuationsOnPauseCancelAndFailure() = runTest {
        val joystickSegs = GestureEngine.buildJoystickSegments(
            x = 240,
            y = 1800,
            angleDeg = 0.0,
            distance = 120,
            moveMs = 120L,
            holdMs = 500L,
            buttons = listOf(
                JoystickButtonSpec(x = 950, y = 1800, atMs = 100L, durationMs = 80L),
            ),
            human = false,
            screenWidth = 1080,
            screenHeight = 2400,
        )

        // 1. Pause triggers right after seg0 completes -> both id:joy and id:btn_0 must be released
        var paused = false
        val releasedOnPause = mutableListOf<List<Pair<String, Vec2>>>()
        val pauseAdapter = object : GestureEngine.GestureSegmentAdapter {
            override val supportsContinue: Boolean = true
            override suspend fun dispatchSegment(
                strokes: List<GestureEngine.PreparedStroke>,
                screenWidth: Int,
                screenHeight: Int,
            ): Boolean {
                paused = true
                return true
            }

            override suspend fun releaseActiveContinuations(
                activeKeys: List<Pair<String, Vec2>>,
                screenWidth: Int,
                screenHeight: Int,
            ) {
                releasedOnPause.add(activeKeys)
            }
        }
        val pauseResult = runCatching {
            GestureEngine.dispatchSegmentsWithAdapter(
                adapter = pauseAdapter,
                segments = joystickSegs,
                screenWidth = 1080,
                screenHeight = 2400,
                isPaused = { paused },
            )
        }
        assertTrue(pauseResult.exceptionOrNull() is PausedByUserException)
        assertEquals(1, releasedOnPause.size)
        assertEquals(setOf("id:joy", "id:btn_0"), releasedOnPause[0].map { it.first }.toSet())

        // 2. Cancellation during seg1 releases seg0 continuations in NonCancellable
        val releasedOnCancel = mutableListOf<List<Pair<String, Vec2>>>()
        var segCallCount = 0
        val cancelAdapter = object : GestureEngine.GestureSegmentAdapter {
            override val supportsContinue: Boolean = true
            override suspend fun dispatchSegment(
                strokes: List<GestureEngine.PreparedStroke>,
                screenWidth: Int,
                screenHeight: Int,
            ): Boolean {
                segCallCount += 1
                if (segCallCount == 2) throw CancellationException("Disconnected")
                return true
            }

            override suspend fun releaseActiveContinuations(
                activeKeys: List<Pair<String, Vec2>>,
                screenWidth: Int,
                screenHeight: Int,
            ) {
                releasedOnCancel.add(activeKeys)
            }
        }
        val cancelResult = runCatching {
            GestureEngine.dispatchSegmentsWithAdapter(
                adapter = cancelAdapter,
                segments = joystickSegs,
                screenWidth = 1080,
                screenHeight = 2400,
                isPaused = { false },
            )
        }
        assertTrue(cancelResult.exceptionOrNull() is CancellationException)
        assertEquals(1, releasedOnCancel.size)
        assertEquals(setOf("id:joy", "id:btn_0"), releasedOnCancel[0].map { it.first }.toSet())

        // 3. Failure (false) on seg1 releases seg0 continuations
        val releasedOnFail = mutableListOf<List<Pair<String, Vec2>>>()
        var failCallCount = 0
        val failAdapter = object : GestureEngine.GestureSegmentAdapter {
            override val supportsContinue: Boolean = true
            override suspend fun dispatchSegment(
                strokes: List<GestureEngine.PreparedStroke>,
                screenWidth: Int,
                screenHeight: Int,
            ): Boolean {
                failCallCount += 1
                return failCallCount == 1
            }

            override suspend fun releaseActiveContinuations(
                activeKeys: List<Pair<String, Vec2>>,
                screenWidth: Int,
                screenHeight: Int,
            ) {
                releasedOnFail.add(activeKeys)
            }
        }
        val failOutcome = GestureEngine.dispatchSegmentsWithAdapter(
            adapter = failAdapter,
            segments = joystickSegs,
            screenWidth = 1080,
            screenHeight = 2400,
            isPaused = { false },
        )
        assertFalse(failOutcome)
        assertEquals(1, releasedOnFail.size)

        // 4. Normal completion does NOT invoke releaseActiveContinuations
        val releasedOnSuccess = mutableListOf<List<Pair<String, Vec2>>>()
        val okAdapter = object : GestureEngine.GestureSegmentAdapter {
            override val supportsContinue: Boolean = true
            override suspend fun dispatchSegment(
                strokes: List<GestureEngine.PreparedStroke>,
                screenWidth: Int,
                screenHeight: Int,
            ): Boolean = true

            override suspend fun releaseActiveContinuations(
                activeKeys: List<Pair<String, Vec2>>,
                screenWidth: Int,
                screenHeight: Int,
            ) {
                releasedOnSuccess.add(activeKeys)
            }
        }
        assertTrue(
            GestureEngine.dispatchSegmentsWithAdapter(
                adapter = okAdapter,
                segments = joystickSegs,
                screenWidth = 1080,
                screenHeight = 2400,
                isPaused = { false },
            ),
        )
        assertTrue(releasedOnSuccess.isEmpty())
    }

    @Test
    fun splitUnicodeGraphemes_preservesMultiByteAndCombiningSequences() {
        val graphemes = PilotAccessibilityService.splitUnicodeGraphemes("hi 🚀 café")
        assertEquals(listOf("h", "i", " ", "🚀", " ", "c", "a", "f", "é"), graphemes)
        val decomposed = PilotAccessibilityService.splitUnicodeGraphemes("e\u0301x")
        assertEquals(listOf("e\u0301", "x"), decomposed)
        assertTrue(PilotAccessibilityService.splitUnicodeGraphemes("").isEmpty())
    }

    @Test
    fun safetyGate_recordLogHandlesConcurrentUpdatesSafely() = runTest {
        val jobs = (1..25).map { idx ->
            async { SafetyGate.recordLog("cmd-$idx", idx % 2 == 0) }
        }
        jobs.awaitAll()
        assertEquals(25, SafetyGate.recentLogs.value.size)
    }

    @Test
    fun scrollSwipe_mapsDirectionsAndClampsNearEdges() {
        val down = GestureEngine.computeScrollSwipe(
            x = null,
            y = null,
            direction = "down",
            amount = 3,
            dx = null,
            dy = null,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertNotNull(down)
        // Scrolling content down drags finger UP (y2 < y1)
        assertTrue(down!!.y2 < down.y1)
        assertEquals(540, down.x1)
        assertEquals(540, down.x2)

        val up = GestureEngine.computeScrollSwipe(
            x = null,
            y = null,
            direction = "up",
            amount = 3,
            dx = null,
            dy = null,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertNotNull(up)
        assertTrue(up!!.y2 > up.y1)

        val right = GestureEngine.computeScrollSwipe(
            x = null,
            y = null,
            direction = "right",
            amount = 2,
            dx = null,
            dy = null,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertNotNull(right)
        assertTrue(right!!.x2 < right.x1)

        val edgeClamped = GestureEngine.computeScrollSwipe(
            x = 540,
            y = 2380,
            direction = "down",
            amount = 4,
            dx = null,
            dy = null,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertNotNull(edgeClamped)
        assertTrue(edgeClamped!!.y1 in 0..2399 && edgeClamped.y2 in 0..2399)
        assertTrue(edgeClamped.y1 - edgeClamped.y2 > 300)

        assertNull(
            GestureEngine.computeScrollSwipe(
                x = null,
                y = null,
                direction = null,
                amount = 3,
                dx = 0,
                dy = 0,
                screenWidth = 1080,
                screenHeight = 2400,
            ),
        )
    }

    @Test
    fun comboPlanner_validatesClickMoveScrollAndKeyComboSteps() {
        val planned = ComboPlanner.planSteps(
            listOf(
                ComboStepSpec(type = "move", x = 300, y = 500),
                ComboStepSpec(type = "click", x = 300, y = 500, button = "left", clicks = 2),
                ComboStepSpec(type = "scroll", direction = "down", amount = 3),
                ComboStepSpec(type = "key", key = "ctrl+w", action = "press", repeat = 1),
            ),
        )
        assertEquals(4, planned.size)
    }

    @Test
    fun humanPinchSwipeHoldsTypeCadenceAndComboTypeRepeat_workCleanly() = runTest {
        val pinchHuman = GestureEngine.computePinchStrokes(
            centerX = 540,
            centerY = 1200,
            scale = 1.6,
            spread = 300,
            durationMs = 350L,
            human = true,
            screenWidth = 1080,
            screenHeight = 2400,
            random = Random(42),
        )
        assertEquals(2, pinchHuman.size)
        assertTrue(pinchHuman.all { it.isQuadraticControl && it.smooth && it.points.size == 3 })
        assertTrue(pinchHuman.all { s -> s.points.all { it.x in 0f..1079f && it.y in 0f..2399f } })
        assertTrue(pinchHuman[0].startMs != pinchHuman[1].startMs)

        val segsBoth = GestureEngine.buildSwipeSegments(
            x1 = 200,
            y1 = 1500,
            x2 = 800,
            y2 = 600,
            durationMs = 280L,
            holdStartMs = 150L,
            holdEndMs = 100L,
            human = true,
            screenWidth = 1080,
            screenHeight = 2400,
            random = Random(11),
        )
        assertEquals(3, segsBoth.size)
        assertEquals("drag_start", segsBoth[0][0].id)
        assertTrue(segsBoth[0][0].willContinue)
        assertEquals("drag_start", segsBoth[1][0].continuesFrom)
        assertEquals("drag_move", segsBoth[1][0].id)
        assertTrue(segsBoth[1][0].willContinue)
        assertEquals("drag_move", segsBoth[2][0].continuesFrom)
        assertFalse(segsBoth[2][0].willContinue)

        val dispatched = mutableListOf<List<GestureEngine.PreparedStroke>>()
        val adapter = object : GestureEngine.GestureSegmentAdapter {
            override val supportsContinue: Boolean = true
            override suspend fun dispatchSegment(
                strokes: List<GestureEngine.PreparedStroke>,
                screenWidth: Int,
                screenHeight: Int,
            ): Boolean {
                dispatched.add(strokes)
                return true
            }

            override suspend fun releaseActiveContinuations(
                activeKeys: List<Pair<String, Vec2>>,
                screenWidth: Int,
                screenHeight: Int,
            ) = Unit
        }
        val ok = GestureEngine.dispatchSegmentsWithAdapter(
            adapter = adapter,
            segments = segsBoth,
            screenWidth = 1080,
            screenHeight = 2400,
            isPaused = { false },
        )
        assertTrue(ok)
        assertEquals(3, dispatched.size)
        assertEquals("id:drag_start", dispatched[0][0].key)
        assertEquals("id:drag_start", dispatched[1][0].continuesKey)
        assertEquals("id:drag_move", dispatched[1][0].key)
        assertEquals("id:drag_move", dispatched[2][0].continuesKey)

        // Human keystroke cadence helper
        assertEquals(0L, GestureEngine.computeHumanTypeStepDelayMs(0L, "a", "b", human = false))
        assertEquals(25L, GestureEngine.computeHumanTypeStepDelayMs(25L, "a", "b", human = false))
        val spacePause = GestureEngine.computeHumanTypeStepDelayMs(40L, " ", "W", human = true, random = Random(9))
        val plainDelay = GestureEngine.computeHumanTypeStepDelayMs(40L, "o", "r", human = true, random = Random(9))
        assertTrue(spacePause > plainDelay)
        val repDelay = GestureEngine.computeHumanTypeStepDelayMs(60L, "l", "l", human = true, random = Random(5))
        val diffDelay = GestureEngine.computeHumanTypeStepDelayMs(60L, "l", "o", human = true, random = Random(5))
        assertTrue(repDelay < diffDelay)

        // Combo with type step + repeat=3 executes cleanly and stops if paused
        val repeatedCombo = ComboPlanner.planSteps(
            steps = listOf(
                ComboStepSpec(type = "tap", x = 100, y = 200),
                ComboStepSpec(type = "type", text = "hi", human = true, submit = true),
            ),
            repeat = 3,
        )
        assertEquals(6, repeatedCombo.size)
        val seenTypes = mutableListOf<String>()
        val runRes = ComboRunner.execute(
            items = repeatedCombo,
            isPausedFlow = MutableStateFlow(false),
            executor = object : ComboStepExecutor {
                override suspend fun executeStep(step: ComboStepSpec): Boolean {
                    seenTypes.add(step.type)
                    return true
                }
            },
        )
        assertTrue(runRes.allSucceeded)
        assertEquals(6, runRes.completedSteps)
        assertEquals(listOf("tap", "type", "tap", "type", "tap", "type"), seenTypes)
    }
}
