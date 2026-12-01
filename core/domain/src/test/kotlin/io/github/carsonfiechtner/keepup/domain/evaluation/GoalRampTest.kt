package io.github.carsonfiechtner.keepup.domain.evaluation

import com.google.common.truth.Truth.assertThat
import io.github.carsonfiechtner.keepup.domain.model.Direction.AT_LEAST
import io.github.carsonfiechtner.keepup.domain.model.Direction.AT_MOST
import io.github.carsonfiechtner.keepup.domain.model.Goal
import io.github.carsonfiechtner.keepup.domain.model.GoalRamp
import io.github.carsonfiechtner.keepup.domain.model.MeasureUnit
import io.github.carsonfiechtner.keepup.domain.model.UnitKind
import io.github.carsonfiechtner.keepup.domain.period.Period
import io.github.carsonfiechtner.keepup.domain.testing.DONE
import io.github.carsonfiechtner.keepup.domain.testing.d
import io.github.carsonfiechtner.keepup.domain.testing.habit
import org.junit.Test
import java.time.LocalDate

class GoalRampTest {
    private val anchor = d("2026-11-01")
    private val reps = MeasureUnit(9, "Reps", "reps", UnitKind.NUMBER, 0, 5.0, isBuiltin = false)

    /** Pushups: start at 20, +5 after 3 completed days in a row. */
    private fun pushups(cap: Double? = null) =
        habit(anchor = anchor, unit = reps, goals = listOf(Goal(AT_LEAST, 20.0, anchor, GoalRamp(5.0, 3, cap))))

    private fun days(vararg values: Double?): Map<LocalDate, Double> =
        values.withIndex().mapNotNull { (i, v) -> v?.let { anchor.plusDays(i.toLong()) to it } }.toMap()

    private fun targets(h: io.github.carsonfiechtner.keepup.domain.model.Habit, totals: Map<LocalDate, Double>, lastIndex: Long) =
        HabitEvaluator.evaluateAll(h, totals, today = anchor.plusDays(lastIndex), lastIndex = lastIndex).map { it.goal.target }

    @Test
    fun `target steps up after the required completions in a row`() {
        val t = days(20.0, 20.0, 20.0, 25.0, 25.0, 25.0, 30.0)
        assertThat(targets(pushups(), t, 6)).containsExactly(20.0, 20.0, 20.0, 25.0, 25.0, 25.0, 30.0).inOrder()
    }

    @Test
    fun `a miss holds the target and restarts the count`() {
        // Day 2 is missed (no data), so day 3 starts a new run of 3.
        val t = days(20.0, 20.0, null, 20.0, 20.0, 20.0, 25.0)
        assertThat(targets(pushups(), t, 6)).containsExactly(20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 25.0).inOrder()
    }

    @Test
    fun `missing the higher target holds it there`() {
        val t = days(20.0, 20.0, 20.0, 22.0, 25.0, 25.0, 25.0, 30.0)
        // Day 3 (target 25) is missed: the target stays 25 and needs 3 more completed days.
        assertThat(targets(pushups(), t, 7)).containsExactly(20.0, 20.0, 20.0, 25.0, 25.0, 25.0, 25.0, 30.0).inOrder()
    }

    @Test
    fun `steps stop at the cap`() {
        val t = days(*Array(10) { 100.0 })
        assertThat(targets(pushups(cap = 27.0), t, 9).last()).isEqualTo(27.0)
    }

    @Test
    fun `limits step down and never below zero`() {
        val minutes = MeasureUnit(4, "Minutes", "min", UnitKind.NUMBER, 0, 5.0, isBuiltin = true)
        val screen = habit(anchor = anchor, unit = minutes, goals = listOf(Goal(AT_MOST, 15.0, anchor, GoalRamp(10.0, 1))))
        val t = days(0.0, 0.0, 0.0, 0.0)
        assertThat(targets(screen, t, 3)).containsExactly(15.0, 5.0, 0.0, 0.0).inOrder()
    }

    @Test
    fun `ramp progress describes the current period`() {
        val today = anchor.plusDays(4)
        val result = HabitEvaluator.evaluateOn(pushups(cap = 100.0), today, days(20.0, 20.0, 20.0, 25.0), today)!!
        assertThat(result.goal.target).isEqualTo(25.0)
        assertThat(result.status).isEqualTo(PeriodStatus.IN_PROGRESS)
        assertThat(result.ramp).isEqualTo(RampProgress(completedInRow = 1, needed = 3, nextTarget = 30.0, isNewTarget = false))

        val stepDay = HabitEvaluator.evaluateOn(pushups(), anchor.plusDays(3), days(20.0, 20.0, 20.0), anchor.plusDays(3))!!
        assertThat(stepDay.ramp!!.isNewTarget).isTrue()
    }

    @Test
    fun `streaks follow the ramped targets`() {
        val t = days(20.0, 20.0, 20.0, 20.0) // day 3 needed 25
        assertThat(StreakCalculator.compute(pushups(), t, anchor.plusDays(4)).current).isEqualTo(0)
        assertThat(StreakCalculator.compute(pushups(), t, anchor.plusDays(4)).best).isEqualTo(3)
    }

    @Test
    fun `a new goal version starts its own ramp`() {
        val h = habit(
            anchor = anchor,
            unit = reps,
            goals = listOf(
                Goal(AT_LEAST, 20.0, anchor, GoalRamp(5.0, 1)),
                Goal(AT_LEAST, 50.0, anchor.plusDays(3), GoalRamp(10.0, 1)),
            ),
        )
        val t = days(*Array(5) { 100.0 })
        assertThat(targets(h, t, 4)).containsExactly(20.0, 25.0, 30.0, 50.0, 60.0).inOrder()
    }

    @Test
    fun `binary weekly ramp stops at 7 days`() {
        val gym = habit(period = Period.WEEKLY, anchor = anchor, unit = DONE, goals = listOf(Goal(AT_LEAST, 6.0, anchor, GoalRamp(2.0, 1))))
        val t = (0L until 21L).associate { anchor.plusDays(it) to 1.0 }
        val results = HabitEvaluator.evaluateAll(gym, t, anchor.plusDays(20), lastIndex = 2)
        assertThat(results.map { it.goal.target }).containsExactly(6.0, 7.0, 7.0).inOrder()
    }
}
