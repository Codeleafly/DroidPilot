package dev.droidpilot.app.accessibility

import dev.droidpilot.app.protocol.ComboStepSpec
import dev.droidpilot.app.security.PausedByUserException
import dev.droidpilot.app.security.SafetyGate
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

    private val allowedStepTypes = setOf("tap", "swipe", "multi_tap", "wait", "key", "joystick")

    fun estimateStepDurationMs(step: ComboStepSpec): Long {
        return when (step.type) {
            "tap" -> step.durationMs ?: 50L
            "swipe" -> step.durationMs ?: 300L
            "multi_tap" -> {
                val count = step.points?.size ?: 2
                (max(0, count - 1) * step.staggerMs) + (step.durationMs ?: 50L)
            }
            "wait" -> step.durationMs ?: 0L
            "key" -> 0L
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
    ): List<ComboExecutionItem> {
        require(x in 0..100_000 && y in 0..100_000) { "Burst coordinates must be in 0..100000." }
        require(count in 1..MAX_COMBO_STEPS) { "Burst count must be in 1..$MAX_COMBO_STEPS." }
        require(intervalMs in 0L..10_000L) { "Burst intervalMs must be in 0..10000." }
        require(durationMs in 1L..5_000L) { "Burst durationMs must be in 1..5000." }
        val totalMs = count * durationMs + (count - 1) * intervalMs
        require(totalMs <= MAX_COMBO_DURATION_MS) {
            "Burst total duration (${totalMs}ms) exceeds ${MAX_COMBO_DURATION_MS}ms."
        }

        return (0 until count).map { idx ->
            ComboExecutionItem(
                step = ComboStepSpec(
                    type = "tap",
                    x = x,
                    y = y,
                    durationMs = durationMs,
                    human = human,
                    jitter = jitter,
                ),
                postDelayMs = if (idx < count - 1) intervalMs else 0L,
            )
        }
    }

    fun planSteps(steps: List<ComboStepSpec>): List<ComboExecutionItem> {
        require(steps.size in 1..MAX_COMBO_STEPS) {
            "combo steps must contain 1..$MAX_COMBO_STEPS items."
        }
        var totalEstimatedMs = 0L
        for ((idx, step) in steps.withIndex()) {
            require(step.type in allowedStepTypes) {
                "steps[$idx].type '${step.type}' is invalid."
            }
            when (step.type) {
                "tap" -> {
                    require(step.x != null && step.y != null) { "steps[$idx] tap requires x and y." }
                    val dur = step.durationMs ?: 50L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                }
                "swipe" -> {
                    require(step.x1 != null && step.y1 != null && step.x2 != null && step.y2 != null) {
                        "steps[$idx] swipe requires x1, y1, x2, y2."
                    }
                    val dur = step.durationMs ?: 300L
                    require(dur in 1L..MAX_COMBO_DURATION_MS) { "steps[$idx] durationMs out of range." }
                }
                "multi_tap" -> {
                    val pts = step.points ?: throw IllegalArgumentException("steps[$idx] multi_tap requires points.")
                    require(pts.size in 2..10) { "steps[$idx] multi_tap requires 2..10 points." }
                    require(step.staggerMs in 0L..5_000L) { "steps[$idx] staggerMs out of range." }
                }
                "wait" -> {
                    val dur = step.durationMs ?: throw IllegalArgumentException("steps[$idx] wait requires durationMs.")
                    require(dur in 1L..30_000L) { "steps[$idx] wait durationMs must be in 1..30000." }
                }
                "key" -> {
                    require(!step.key.isNullOrBlank()) { "steps[$idx] key requires non-empty key." }
                }
                "joystick" -> {
                    require(step.x != null && step.y != null) { "steps[$idx] joystick requires x and y." }
                }
            }
            totalEstimatedMs += estimateStepDurationMs(step)
            require(totalEstimatedMs <= MAX_COMBO_DURATION_MS) {
                "combo estimated total duration exceeds ${MAX_COMBO_DURATION_MS}ms."
            }
        }
        return steps.map { ComboExecutionItem(step = it) }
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
