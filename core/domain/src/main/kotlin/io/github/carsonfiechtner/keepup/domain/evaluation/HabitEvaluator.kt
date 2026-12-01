package io.github.carsonfiechtner.keepup.domain.evaluation

import io.github.carsonfiechtner.keepup.domain.model.Direction
import io.github.carsonfiechtner.keepup.domain.model.Goal
import io.github.carsonfiechtner.keepup.domain.model.Habit
import io.github.carsonfiechtner.keepup.domain.period.Period
import io.github.carsonfiechtner.keepup.domain.period.PeriodCalculator
import io.github.carsonfiechtner.keepup.domain.period.PeriodRange
import java.time.LocalDate

/**
 * Per-day totals for one habit. A key is present iff the day has at least one entry, even one
 * with value 0 ("Log 0"), which is how "no data" is told apart from "zero".
 */
typealias DailyTotals = Map<LocalDate, Double>

/** Status rules from ARCHITECTURE.md §5.2, including earn-it goal ramps (§5.3). */
object HabitEvaluator {

    /** Evaluates one period. A ramping goal is resolved by walking its earlier periods. */
    fun evaluate(habit: Habit, range: PeriodRange, dailyTotals: DailyTotals, today: LocalDate): PeriodResult {
        val base = habit.goalFor(range.start)
        if (base.ramp == null) return evaluateWith(habit, range, dailyTotals, today, base, ramp = null)
        val first = PeriodCalculator.periodContaining(habit.period, habit.anchorDate, base.effectiveFrom)?.index ?: 0
        return evaluateAll(habit, dailyTotals, today, range.index, fromIndex = minOf(first, range.index)).last()
    }

    /** Evaluates the period that contains [date], or returns null if the habit didn't exist yet. */
    fun evaluateOn(habit: Habit, date: LocalDate, dailyTotals: DailyTotals, today: LocalDate): PeriodResult? =
        PeriodCalculator.periodContaining(habit.period, habit.anchorDate, date)
            ?.let { evaluate(habit, it, dailyTotals, today) }

    /**
     * Evaluates periods [fromIndex]..[lastIndex] in order, carrying each ramping goal's state from one
     * period to the next. Ramp state starts fresh at [fromIndex] and at every new goal version.
     */
    fun evaluateAll(
        habit: Habit,
        dailyTotals: DailyTotals,
        today: LocalDate,
        lastIndex: Long,
        fromIndex: Long = 0,
    ): List<PeriodResult> {
        val results = ArrayList<PeriodResult>()
        var version: Goal? = null
        var target = 0.0
        var inRow = 0
        var stepped = false
        for (index in fromIndex..lastIndex) {
            val range = PeriodCalculator.periodAt(habit.period, habit.anchorDate, index)
            val base = habit.goalFor(range.start)
            if (base != version) {
                version = base
                target = base.target
                inRow = 0
                stepped = false
            }
            val ramp = base.ramp
            if (ramp == null) {
                results += evaluateWith(habit, range, dailyTotals, today, base, ramp = null)
                continue
            }
            val needed = ramp.everyPeriods
            val next = rampNext(habit, ramp, target, base.direction).takeIf { it != target }
            val progress = RampProgress(inRow, needed, next, isNewTarget = stepped)
            val result = evaluateWith(habit, range, dailyTotals, today, base.copy(target = target), progress)
            results += result
            stepped = false
            when (result.status) {
                PeriodStatus.COMPLETED -> inRow++
                PeriodStatus.MISSED -> inRow = 0
                PeriodStatus.IN_PROGRESS, PeriodStatus.NOT_SCHEDULED -> Unit
            }
            if (inRow >= needed && next != null) {
                target = next
                inRow = 0
                stepped = true
            }
        }
        return results
    }

    private fun rampNext(habit: Habit, ramp: io.github.carsonfiechtner.keepup.domain.model.GoalRamp, target: Double, direction: Direction): Double {
        var next = ValueMath.round(ramp.next(target, direction), habit.unit.decimals)
        // "Done on N days" can't go past the days in a period.
        if (habit.unit.isBinary) {
            val maxDays = when (habit.period) {
                Period.DAILY -> 1.0
                Period.WEEKLY -> 7.0
                Period.MONTHLY -> 28.0
            }
            next = minOf(next, maxOf(maxDays, target))
        }
        return next
    }

    /** Evaluates [range] against an already resolved [goal]. */
    private fun evaluateWith(
        habit: Habit,
        range: PeriodRange,
        dailyTotals: DailyTotals,
        today: LocalDate,
        goal: Goal,
        ramp: RampProgress?,
    ): PeriodResult {
        if (range.start.isAfter(today)) {
            return PeriodResult(range, goal, 0.0, hasData = false, status = PeriodStatus.NOT_SCHEDULED, ramp = ramp)
        }

        var sum = 0.0
        var hasData = false
        var day = range.start
        while (!day.isAfter(range.endInclusive)) {
            dailyTotals[day]?.let {
                sum += it
                hasData = true
            }
            day = day.plusDays(1)
        }

        val decimals = habit.unit.decimals
        val value = ValueMath.round(sum, decimals)
        val target = ValueMath.round(goal.target, decimals)
        val isCurrent = today in range

        val status = when (goal.direction) {
            Direction.AT_LEAST -> when {
                hasData && value >= target -> PeriodStatus.COMPLETED
                isCurrent -> PeriodStatus.IN_PROGRESS
                else -> PeriodStatus.MISSED
            }
            Direction.AT_MOST -> when {
                value > target -> PeriodStatus.MISSED
                // An Avoid check-in counts right away; a slip later in the period still turns it into a miss.
                isCurrent && hasData && habit.isAvoid(range.start) -> PeriodStatus.COMPLETED
                isCurrent -> PeriodStatus.IN_PROGRESS
                hasData -> PeriodStatus.COMPLETED
                else -> PeriodStatus.MISSED
            }
        }
        return PeriodResult(range, goal, value, hasData, status, ramp)
    }
}
