package io.github.carsonfiechtner.keepup.domainops

import io.github.carsonfiechtner.keepup.data.repo.EntryRepository
import io.github.carsonfiechtner.keepup.data.repo.HabitRepository
import io.github.carsonfiechtner.keepup.domain.model.Direction
import io.github.carsonfiechtner.keepup.domain.model.Entry
import io.github.carsonfiechtner.keepup.domain.model.Goal
import io.github.carsonfiechtner.keepup.domain.model.GoalRamp
import io.github.carsonfiechtner.keepup.domain.model.Habit
import io.github.carsonfiechtner.keepup.domain.model.HabitSource
import io.github.carsonfiechtner.keepup.domain.period.Period
import io.github.carsonfiechtner.keepup.domain.rules.HistoryLock
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Thrown when a write would change locked history (design doc §6.5). */
class HistoryLockedException(message: String) : IllegalStateException(message)

/** What the habit form submits. */
data class HabitDraft(
    val id: Long?,
    val name: String,
    val description: String?,
    val icon: String,
    val color: Long,
    val period: Period,
    val unitId: Long,
    val direction: Direction,
    val target: Double,
    /** First day of the habit; today or later. Can only change while the habit is in setup. */
    val startDate: LocalDate,
    val source: HabitSource = HabitSource.MANUAL,
    /** Optional earn-it ramp for the goal. */
    val ramp: GoalRamp? = null,
)

data class SaveResult(
    val habitId: Long,
    /** When the goal change applies, or null if the goal didn't change. */
    val goalEffectiveFrom: LocalDate?,
)

/**
 * Every user-initiated write goes through here, so the history-lock rules are enforced in one
 * place regardless of what the UI allows.
 */
@Singleton
class HabitActions @Inject constructor(
    private val habits: HabitRepository,
    private val entries: EntryRepository,
    private val clock: Clock,
) {
    private fun today(): LocalDate = LocalDate.now(clock)

    private suspend fun requireHabit(habitId: Long): Habit =
        habits.getHabit(habitId) ?: throw IllegalArgumentException("No habit $habitId")

    private fun requireLoggable(habit: Habit, today: LocalDate) {
        if (habit.isArchived) throw HistoryLockedException("${habit.name} is archived")
        if (today.isBefore(habit.anchorDate)) throw HistoryLockedException("${habit.name} hasn't started yet")
        if (habit.source.isAutomatic) throw HistoryLockedException("${habit.name} is tracked automatically")
    }

    /** Adds a manual entry for today. */
    suspend fun logValue(habitId: Long, value: Double, note: String? = null): Long {
        require(value >= 0 && value.isFinite()) { "value must be a non-negative number" }
        val today = today()
        val habit = requireHabit(habitId)
        requireLoggable(habit, today)
        check(HistoryLock.canLog(today, today))
        return entries.insert(habitId, today, clock.instant(), value, note?.takeIf { it.isNotBlank() })
    }

    /** "Log 0": explicitly records a zero day for an "at most" habit. */
    suspend fun logZero(habitId: Long): Long = logValue(habitId, 0.0)

    /**
     * Avoid habits: checks today in as Avoided (an entry of 0). Does nothing if today is already checked in
     * or a slip was logged. Returns true if today now counts as avoided.
     */
    suspend fun markAvoided(habitId: Long): Boolean {
        val today = today()
        val habit = requireHabit(habitId)
        requireLoggable(habit, today)
        val todays = entries.getOn(habitId, today)
        if (todays.any { it.value > 0 }) return false
        if (todays.isEmpty()) entries.insert(habitId, today, clock.instant(), 0.0, null)
        return true
    }

    /** Avoid habits: checks today in as Avoided, or undoes today's check-in. A slip is left alone. */
    suspend fun toggleAvoided(habitId: Long): Boolean {
        val today = today()
        val habit = requireHabit(habitId)
        requireLoggable(habit, today)
        val todays = entries.getOn(habitId, today)
        if (todays.any { it.value > 0 }) return false
        val checkIns = todays.filter { HistoryLock.canModify(it, today) }
        return if (checkIns.isEmpty()) {
            entries.insert(habitId, today, clock.instant(), 0.0, null)
            true
        } else {
            checkIns.forEach { entries.delete(it.id) }
            false
        }
    }

    /**
     * Avoid habits: records a slip today (an entry of 1), replacing today's Avoided check-in if there was one.
     * Returns the new entry's id.
     */
    suspend fun logSlip(habitId: Long, note: String? = null): Long {
        val today = today()
        val habit = requireHabit(habitId)
        requireLoggable(habit, today)
        entries.getOn(habitId, today)
            .filter { it.value == 0.0 && HistoryLock.canModify(it, today) }
            .forEach { entries.delete(it.id) }
        return entries.insert(habitId, today, clock.instant(), 1.0, note?.takeIf { it.isNotBlank() })
    }

    /** Binary habits: marks today done, or undoes it if it already is. Returns the new state. */
    suspend fun toggleDone(habitId: Long): Boolean {
        val today = today()
        val habit = requireHabit(habitId)
        requireLoggable(habit, today)
        val todays = entries.getOn(habitId, today).filter { HistoryLock.canModify(it, today) }
        return if (todays.isEmpty()) {
            entries.insert(habitId, today, clock.instant(), 1.0, null)
            true
        } else {
            todays.forEach { entries.delete(it.id) }
            false
        }
    }

    /** Marks a binary habit done today if it isn't already (idempotent, unlike [toggleDone]). */
    suspend fun markDone(habitId: Long) {
        val today = today()
        if (entries.getOn(habitId, today).isEmpty()) toggleDone(habitId)
    }

    suspend fun editEntry(entryId: Long, value: Double, note: String?) {
        require(value >= 0 && value.isFinite()) { "value must be a non-negative number" }
        val entry = entries.get(entryId) ?: return
        if (!HistoryLock.canModify(entry, today())) throw HistoryLockedException("Past entries can't be edited")
        entries.updateValue(entry, value, note?.takeIf { it.isNotBlank() })
    }

    /** Deletes one of today's entries and returns it so the UI can offer undo. */
    suspend fun deleteEntry(entryId: Long): Entry? {
        val entry = entries.get(entryId) ?: return null
        if (!HistoryLock.canModify(entry, today())) throw HistoryLockedException("Past entries can't be deleted")
        entries.delete(entryId)
        return entry
    }

    /** Undo for [deleteEntry]. Only possible while the entry's day is still today. */
    suspend fun restoreEntry(entry: Entry): Boolean {
        if (!HistoryLock.canLog(entry.date, today())) return false
        entries.insert(entry.habitId, entry.date, entry.loggedAt, entry.value, entry.note, entry.origin)
        return true
    }

    /** Undo for a quick log: removes the entry if it's still editable. */
    suspend fun undoLog(entryId: Long) {
        val entry = entries.get(entryId) ?: return
        if (HistoryLock.canModify(entry, today())) entries.delete(entryId)
    }

    suspend fun saveHabit(draft: HabitDraft): SaveResult {
        val today = today()
        val name = draft.name.trim()
        require(name.isNotEmpty()) { "Name is required" }
        val unit = habits.getUnit(draft.unitId) ?: throw IllegalArgumentException("No unit ${draft.unitId}")

        // Binary daily habits always mean "done today".
        val fixed = unit.isBinary && draft.period == Period.DAILY
        val (direction, target) = if (fixed) Direction.AT_LEAST to 1.0 else draft.direction to draft.target
        // A daily done/not-done goal is always "done", and "at most 0" means Avoid: neither can ramp.
        val ramp = draft.ramp.takeIf { !fixed && !(direction == Direction.AT_MOST && target == 0.0) }
        require(target.isFinite() && target >= 0) { "Target must be a non-negative number" }
        require(direction == Direction.AT_MOST || target > 0) { "An \"at least\" target must be above 0" }

        if (draft.id == null) {
            require(HistoryLock.isValidStartDate(draft.startDate, today)) { "The start date can't be in the past" }
            val habit = Habit(
                id = 0,
                name = name,
                description = draft.description?.trim()?.takeIf { it.isNotEmpty() },
                icon = draft.icon,
                color = draft.color,
                period = draft.period,
                anchorDate = draft.startDate,
                unit = unit,
                goals = listOf(Goal(direction, target, draft.startDate, ramp)),
                archivedAt = null,
                sortOrder = habits.nextSortOrder(),
                createdAt = clock.instant(),
                source = draft.source,
            )
            return SaveResult(habits.insert(habit), goalEffectiveFrom = null)
        }

        val existing = requireHabit(draft.id)
        val startChanged = existing.anchorDate != draft.startDate
        val structureChanged = existing.period != draft.period || existing.unit.id != unit.id || startChanged ||
            existing.source != draft.source
        if (structureChanged && !HistoryLock.canChangeStructure(existing, today)) {
            throw HistoryLockedException("Start date, period, unit and source can't change after a habit's first day")
        }
        if (startChanged) {
            if (!HistoryLock.canChangeStartDate(existing, today, entries.hasAny(existing.id))) {
                throw HistoryLockedException("The start date can't change once something has been logged")
            }
            require(HistoryLock.isValidStartDate(draft.startDate, today)) { "The start date can't be in the past" }
        }
        val withStructure = existing.copy(
            period = draft.period,
            unit = unit,
            anchorDate = draft.startDate,
            source = draft.source,
        )

        val currentGoal = existing.pendingGoal(today) ?: existing.goalFor(today)
        val goalChanged = currentGoal.direction != direction || currentGoal.target != target ||
            currentGoal.ramp != ramp || structureChanged
        val goals = if (goalChanged) HistoryLock.applyGoalEdit(withStructure, direction, target, today, ramp) else existing.goals

        habits.update(
            withStructure.copy(
                name = name,
                description = draft.description?.trim()?.takeIf { it.isNotEmpty() },
                icon = draft.icon,
                color = draft.color,
                goals = goals,
            ),
        )
        return SaveResult(
            habitId = existing.id,
            goalEffectiveFrom = if (goalChanged) HistoryLock.goalEditEffectiveFrom(withStructure, today) else null,
        )
    }

    suspend fun archive(habitId: Long) = habits.setArchivedAt(habitId, clock.instant())

    suspend fun unarchive(habitId: Long) = habits.setArchivedAt(habitId, null)

    suspend fun delete(habitId: Long) = habits.delete(habitId)
}
