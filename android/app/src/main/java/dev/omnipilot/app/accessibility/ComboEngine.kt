package dev.omnipilot.app.accessibility

import dev.omnipilot.app.ime.KeyCodeMapper
import dev.omnipilot.app.protocol.ComboStepSpec
import dev.omnipilot.app.protocol.CommandValidator
import dev.omnipilot.app.security.PausedByUserException
import dev.omnipilot.app.security.SafetyGate
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max

data class ComboExecutionItem(
    val step: ComboStepSpec,
    val postDelayMs: Long = 0L,
)

data class ComboRunResult(
    val completedSteps: Int,
    val totalSteps: Int,
    val allSucceeded: Boolean,
)

interface ComboStepExecutor {
    suspend fun executeStep(step: ComboStepSpec): Boolean
}

object ComboPlanner {
    const val MAX_COMBO_STEPS = 50
    const val MAX_COMBO_DURATION_MS = 60_000L

    private val allowedStepTypes = setOf(
        "tap",
        "click",
        "move",
        "scroll",
        "swipe",
        "multi_tap",
        "wait",
        "key",
        "type",
        "joystick",
    )

    fun estimateStepDurationMs(step: ComboStepSpec): Long {
        return when (step.type) {
            "tap" -> step.durationMs ?: 50L
            "click" -> step.durationMs ?: 50L
            "move" -> step.durationMs ?: 200L
            "scroll" -> step.durationMs ?: 150L
            "swipe" -> (step.holdStartMs ?: 0L) + (step.durationMs ?: 300L) + (step.holdEndMs ?: 0L)
            "multi_tap" -> {
                val count = step.points?.size ?: 2
                (max(0, count - 1) * step.staggerMs) + (step.durationMs ?: 50L)
            }
            "wait" -> step.durationMs ?: 0L
            "key" -> 0L
            "type" -> {
                val effMode = (step.mode ?: "auto").lowercase()
                val effDelay = step.delayMs ?: when {
                    effMode == "step" -> 35L
                    effMode != "paste" && step.human -> 42L
                    else -> 0L
                }
                if (effMode == "paste" || effDelay <= 0L) {
                    0L
                } else {
                    val rawText = step.text.orEmpty()
                    rawText.codePointCount(0, rawText.length).toLong() * effDelay
                }
            }
            "joystick" -> {
                val defaultMove = if (step.waypoints != null) max(120L, step.waypoints.size * 80L) else 120L
                (step.moveMs ?: defaultMove) + (step.holdMs ?: 500L)
            }
            else -> throw IllegalArgumentException("Unsupported combo step type: ${step.type}")
        }
    }

    fun planBurst(
        x: Int,
        y: Int,
        count: Int,
        intervalMs: Long = 40L,
        durationMs: Long = 30L,
        jitter: Int? = null,
        human: Boolean = false,
        repeat: Int = 1,
    ): List<ComboExecutionItem> {
        require(x in 0..100_000 && y in 0..100_000) { "Burst coordinates must be in 0..100000." }
        require(count in 1..MAX_COMBO_STEPS) { "Burst count must be in 1..$MAX_COMBO_STEPS." }
        require(intervalMs in 0L..10_000L) { "Burst intervalMs must be in 0..10000." }
        require(durationMs in 1L..5_000L) { "Burst durationMs must be in 1..5000." }
        require(repeat in 1..20) { "Combo repeat must be in 1..20." }
        if (jitter != null) {
            require(jitter in 0..200) { "Burst jitter must be in 0..200." }
        }
        val singleBurstMs = count * durationMs + (count - 1) * intervalMs
        val totalMs = singleBurstMs * repeat + (repeat - 1) * intervalMs
        require(totalMs <= MAX_COMBO_DURATION_MS) {
            "Burst total duration (${totalMs}ms) exceeds ${MAX_COMBO_DURATION_MS}ms."
        }

        val totalItems = count * repeat
        return (0 until totalItems).map { idx ->
            ComboExecutionItem(
                step = ComboStepSpec(
                    type = "tap",
                    x = x,
                    y = y,
                    durationMs = durationMs,
                    human = human,
                    jitter = jitter,
                ),
                postDelayMs = if (idx < totalItems - 1) intervalMs else 0L,
            )
        }
    }

    fun planSteps(steps: List<ComboStepSpec>, repeat: Int = 1): List<ComboExecutionItem> {
        require(steps.size in 1..MAX_COMBO_STEPS) {
            "combo steps must contain 1..$MAX_COMBO_STEPS items."
        }
        require(repeat in 1..20) { "Combo repeat must be in 1..20." }
        var totalEstimatedMs = 0L
        for ((idx, step) in steps.withIndex()) {
            require(step.type in allowedStepTypes) {
                "steps[$idx].type '${step.type}' is invalid."
            }
            when (step.type) {
                "tap" -> {
                    val x = step.x ?: throw IllegalArgumentException("steps[$idx] tap requires x.")
                    val y = step.y ?: throw IllegalArgumentException("steps[$idx] tap requires y.")
                    require(x in 0..100_000 && y in 0..100_000) { "steps[$idx] tap coordinates out of range." }
                    val dur = step.durationMs ?: 50L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                    if (step.jitter != null) require(step.jitter in 0..200) { "steps[$idx] jitter out of range." }
                }
                "click" -> {
                    val x = step.x ?: throw IllegalArgumentException("steps[$idx] click requires x.")
                    val y = step.y ?: throw IllegalArgumentException("steps[$idx] click requires y.")
                    require(x in 0..100_000 && y in 0..100_000) { "steps[$idx] click coordinates out of range." }
                    val btn = step.button ?: "left"
                    require(btn in CommandValidator.MOUSE_BUTTONS) { "steps[$idx] invalid button '$btn'." }
                    val clicks = step.clicks ?: 1
                    require(clicks in 1..5) { "steps[$idx] clicks must be in 1..5." }
                    val dur = step.durationMs ?: if (btn == "right") 600L else 50L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                    if (step.jitter != null) require(step.jitter in 0..200) { "steps[$idx] jitter out of range." }
                }
                "move" -> {
                    val hasXY = step.x != null || step.y != null
                    val hasWay = step.waypoints != null
                    require(hasXY xor hasWay) { "steps[$idx] move requires either (x, y) or waypoints." }
                    if (hasXY) {
                        val x = step.x ?: throw IllegalArgumentException("steps[$idx] move requires x.")
                        val y = step.y ?: throw IllegalArgumentException("steps[$idx] move requires y.")
                        require(x in 0..100_000 && y in 0..100_000) { "steps[$idx] move coordinates out of range." }
                    } else {
                        CommandValidator.validatePointList(step.waypoints!!, "steps[$idx].waypoints", 1, 100)
                    }
                    val dur = step.durationMs ?: 250L
                    require(dur in 0L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                    if (step.curve != null) require(step.curve in -2_000..2_000) { "steps[$idx] curve out of range." }
                    if (step.jitter != null) require(step.jitter in 0..200) { "steps[$idx] jitter out of range." }
                }
                "scroll" -> {
                    require((step.x == null) == (step.y == null)) { "steps[$idx] scroll requires both x and y when positioning." }
                    if (step.x != null) {
                        require(step.x in 0..100_000 && step.y!! in 0..100_000) { "steps[$idx] scroll coordinates out of range." }
                    }
                    require(step.direction != null || step.dx != null || step.dy != null) {
                        "steps[$idx] scroll requires direction or dx/dy."
                    }
                    if (step.direction != null) {
                        require(step.direction in CommandValidator.SCROLL_DIRECTIONS) {
                            "steps[$idx] invalid scroll direction '${step.direction}'."
                        }
                        val amt = step.amount ?: 3
                        require(amt in 1..100) { "steps[$idx] amount must be in 1..100." }
                    }
                    if (step.dx != null) require(step.dx in -100..100) { "steps[$idx] dx must be in -100..100." }
                    if (step.dy != null) require(step.dy in -100..100) { "steps[$idx] dy must be in -100..100." }
                    val dur = step.durationMs ?: 200L
                    require(dur in 0L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                }
                "swipe" -> {
                    val x1 = step.x1 ?: throw IllegalArgumentException("steps[$idx] swipe requires x1.")
                    val y1 = step.y1 ?: throw IllegalArgumentException("steps[$idx] swipe requires y1.")
                    val x2 = step.x2 ?: throw IllegalArgumentException("steps[$idx] swipe requires x2.")
                    val y2 = step.y2 ?: throw IllegalArgumentException("steps[$idx] swipe requires y2.")
                    require(x1 in 0..100_000 && y1 in 0..100_000 && x2 in 0..100_000 && y2 in 0..100_000) {
                        "steps[$idx] swipe coordinates out of range."
                    }
                    val dur = step.durationMs ?: 300L
                    val holdStart = step.holdStartMs ?: 0L
                    val holdEnd = step.holdEndMs ?: 0L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                    require(holdStart in 0L..30_000L) { "steps[$idx] holdStartMs out of range." }
                    require(holdEnd in 0L..30_000L) { "steps[$idx] holdEndMs out of range." }
                    require(holdStart + dur + holdEnd <= MAX_COMBO_DURATION_MS) {
                        "steps[$idx] swipe total span exceeds ${MAX_COMBO_DURATION_MS}ms."
                    }
                    if (step.curve != null) require(step.curve in -2_000..2_000) { "steps[$idx] curve out of range." }
                    if (step.jitter != null) require(step.jitter in 0..200) { "steps[$idx] jitter out of range." }
                }
                "multi_tap" -> {
                    val pts = step.points ?: throw IllegalArgumentException("steps[$idx] multi_tap requires points.")
                    require(pts.size in 2..GestureEngine.MAX_STROKES_PER_GESTURE) {
                        "steps[$idx] multi_tap requires 2..${GestureEngine.MAX_STROKES_PER_GESTURE} points."
                    }
                    for (pt in pts) {
                        require(pt.size == 2 && pt[0].isFinite() && pt[1].isFinite() && pt[0] in 0f..100_000f && pt[1] in 0f..100_000f) {
                            "steps[$idx] multi_tap point must be finite [x, y] in 0..100000."
                        }
                    }
                    val dur = step.durationMs ?: 50L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                    require(step.staggerMs in 0L..5_000L) { "steps[$idx] staggerMs out of range." }
                    if (step.jitter != null) require(step.jitter in 0..200) { "steps[$idx] jitter out of range." }
                    require((pts.size - 1) * step.staggerMs + dur <= MAX_COMBO_DURATION_MS) {
                        "steps[$idx] multi_tap total span exceeds ${MAX_COMBO_DURATION_MS}ms."
                    }
                }
                "wait" -> {
                    val dur = step.durationMs ?: throw IllegalArgumentException("steps[$idx] wait requires durationMs.")
                    require(dur in 1L..30_000L) { "steps[$idx] wait durationMs must be in 1..30000." }
                }
                "key" -> {
                    val rawKey = step.key ?: throw IllegalArgumentException("steps[$idx] key requires non-empty key.")
                    KeyCodeMapper.parseKeyCombo(rawKey)
                    val action = step.action ?: "press"
                    require(action in CommandValidator.KEY_ACTIONS) { "steps[$idx] invalid key action '$action'." }
                    val keyRepeat = step.repeat ?: 1
                    require(keyRepeat in 1..50) { "steps[$idx] repeat must be in 1..50." }
                }
                "type" -> {
                    step.text ?: throw IllegalArgumentException("steps[$idx] type requires text.")
                    val effMode = (step.mode ?: "auto").lowercase()
                    require(effMode in CommandValidator.TYPE_MODES) {
                        "steps[$idx] invalid type mode '$effMode'."
                    }
                    val d = step.delayMs ?: when {
                        effMode == "step" -> 35L
                        effMode != "paste" && step.human -> 42L
                        else -> 0L
                    }
                    require(d in 0L..2_000L) { "steps[$idx] delayMs must be in 0..2000." }
                }
                "joystick" -> {
                    val jx = step.x ?: throw IllegalArgumentException("steps[$idx] joystick requires x.")
                    val jy = step.y ?: throw IllegalArgumentException("steps[$idx] joystick requires y.")
                    GestureEngine.validateJoystickParams(
                        x = jx,
                        y = jy,
                        angleDeg = step.angle,
                        distance = step.distance,
                        dx = step.dx,
                        dy = step.dy,
                        waypoints = step.waypoints,
                        moveMs = step.moveMs,
                        holdMs = step.holdMs ?: 500L,
                        buttons = step.buttons ?: emptyList(),
                        jitter = step.jitter,
                    )
                }
            }
            totalEstimatedMs += estimateStepDurationMs(step)
            require(totalEstimatedMs <= MAX_COMBO_DURATION_MS) {
                "combo estimated total duration exceeds ${MAX_COMBO_DURATION_MS}ms."
            }
        }
        require(totalEstimatedMs * repeat <= MAX_COMBO_DURATION_MS) {
            "combo estimated repeated duration (${totalEstimatedMs * repeat}ms) exceeds ${MAX_COMBO_DURATION_MS}ms."
        }
        return buildList(steps.size * repeat) {
            repeat(repeat) {
                for (st in steps) {
                    add(ComboExecutionItem(step = st))
                }
            }
        }
    }
}

object ComboRunner {
    suspend fun execute(
        items: List<ComboExecutionItem>,
        isPausedFlow: StateFlow<Boolean> = SafetyGate.isPaused,
        maxWallMs: Long = ComboPlanner.MAX_COMBO_DURATION_MS + 5_000L,
        nowMs: () -> Long = { System.currentTimeMillis() },
        executor: ComboStepExecutor,
    ): ComboRunResult {
        val startedAt = nowMs()
        var completed = 0
        var allOk = true

        for (item in items) {
            if (isPausedFlow.value) throw PausedByUserException()
            if (nowMs() - startedAt > maxWallMs) {
                throw IllegalStateException("Combo execution exceeded maximum wall-time budget (${maxWallMs}ms).")
            }

            if (item.step.type == "wait") {
                val dur = item.step.durationMs ?: 0L
                val ok = SafetyGate.awaitDelayUnlessPaused(dur, isPausedFlow)
                if (!ok) throw PausedByUserException()
            } else {
                val ok = executor.executeStep(item.step)
                if (isPausedFlow.value) throw PausedByUserException()
                if (!ok) {
                    allOk = false
                    break
                }
            }
            completed += 1

            if (item.postDelayMs > 0L) {
                val ok = SafetyGate.awaitDelayUnlessPaused(item.postDelayMs, isPausedFlow)
                if (!ok) throw PausedByUserException()
            }
        }

        return ComboRunResult(
            completedSteps = completed,
            totalSteps = items.size,
            allSucceeded = allOk,
        )
    }
}
