package io.github.carsonfiechtner.keepup.domain.model

/**
 * A goal that changes as it's earned. After [everyPeriods] completed periods in a row at the current
 * target, the target moves by [step]: up for "at least" goals, down for "at most" limits. A missed period
 * holds the target and starts the count again. Steps stop at [cap] if set ("up to 100", "down to 1h 30m");
 * limits never go below 0.
 */
data class GoalRamp(
    val step: Double,
    val everyPeriods: Int,
    val cap: Double? = null,
) {
    init {
        require(step > 0 && step.isFinite()) { "step must be positive, was $step" }
        require(everyPeriods >= 1) { "everyPeriods must be at least 1, was $everyPeriods" }
        require(cap == null || (cap >= 0 && cap.isFinite())) { "cap must be a non-negative number, was $cap" }
    }

    /** The target after one step from [target], or [target] itself if the cap (or 0) is already reached. */
    fun next(target: Double, direction: Direction): Double = when (direction) {
        Direction.AT_LEAST -> (target + step).let { if (cap != null) minOf(it, maxOf(cap, target)) else it }
        Direction.AT_MOST -> (target - step).let { maxOf(it, minOf(cap ?: 0.0, target), 0.0) }
    }
}
