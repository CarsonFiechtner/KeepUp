package io.github.carsonfiechtner.keepup.domain.model

import java.time.LocalDate

/**
 * A habit's goal, in force for every period that starts on or after [effectiveFrom]
 * (until a later goal takes over). See design doc §5 "Why goals are versioned".
 */
data class Goal(
    val direction: Direction,
    val target: Double,
    val effectiveFrom: LocalDate,
    /** Optional earn-it ramp: the target steps up (or a limit steps down) as periods are completed. */
    val ramp: GoalRamp? = null,
) {
    init {
        require(target >= 0) { "target must be >= 0, was $target" }
    }

    /** True if both goals ask for the same thing, ignoring when they take effect. */
    fun sameAs(other: Goal): Boolean = direction == other.direction && target == other.target && ramp == other.ramp

    /** "At most 0": the goal is to not do something at all. */
    val isZeroLimit: Boolean get() = direction == Direction.AT_MOST && target == 0.0 && ramp == null
}
