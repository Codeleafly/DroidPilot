package dev.droidpilot.app.accessibility

import kotlin.math.abs

enum class NavDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT,
    NEXT,
}

data class FocusCandidate(
    val id: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isFocused: Boolean,
) {
    val centerX: Double get() = (left.toDouble() + right.toDouble()) / 2.0
    val centerY: Double get() = (top.toDouble() + bottom.toDouble()) / 2.0
}

object UiNavigator {

    /**
     * Selects the index in [candidates] to focus next for [direction] relative to [currentIndex].
     * Returns `null` if [candidates] is null/empty or no directional match exists.
     */
    fun pickNextFocusIndex(
        candidates: List<FocusCandidate>?,
        currentIndex: Int,
        direction: NavDirection,
    ): Int? {
        if (candidates.isNullOrEmpty()) return null

        if (direction == NavDirection.NEXT) {
            val ordered = candidates.indices.sortedWith(compareBy({ candidates[it].top }, { candidates[it].left }))
            if (currentIndex !in candidates.indices) return ordered.first()
            val pos = ordered.indexOf(currentIndex)
            return ordered[(pos + 1) % ordered.size]
        }

        if (currentIndex !in candidates.indices) {
            return candidates.indices.minWithOrNull(compareBy({ candidates[it].top }, { candidates[it].left }))
        }

        val current = candidates[currentIndex]
        val curX = current.centerX
        val curY = current.centerY

        var bestIdx: Int? = null
        var bestScore = Double.POSITIVE_INFINITY

        for (i in candidates.indices) {
            if (i == currentIndex) continue
            val cand = candidates[i]
            val dx = cand.centerX - curX
            val dy = cand.centerY - curY

            val inDirection = when (direction) {
                NavDirection.UP -> dy < -1.0
                NavDirection.DOWN -> dy > 1.0
                NavDirection.LEFT -> dx < -1.0
                NavDirection.RIGHT -> dx > 1.0
                NavDirection.NEXT -> true
            }
            if (!inDirection) continue

            val primary = when (direction) {
                NavDirection.UP, NavDirection.DOWN -> abs(dy)
                NavDirection.LEFT, NavDirection.RIGHT -> abs(dx)
                NavDirection.NEXT -> 0.0
            }
            val secondary = when (direction) {
                NavDirection.UP, NavDirection.DOWN -> abs(dx)
                NavDirection.LEFT, NavDirection.RIGHT -> abs(dy)
                NavDirection.NEXT -> 0.0
            }

            // Favor aligned elements along the movement axis over far-diagonal elements
            val score = primary + 2.5 * secondary
            if (score < bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }
}
