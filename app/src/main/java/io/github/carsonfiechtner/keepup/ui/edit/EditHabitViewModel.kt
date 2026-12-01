package io.github.carsonfiechtner.keepup.ui.edit

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.carsonfiechtner.keepup.autotrack.SourceStatus
import io.github.carsonfiechtner.keepup.autotrack.StepsSource
import io.github.carsonfiechtner.keepup.autotrack.UsageSource
import io.github.carsonfiechtner.keepup.data.repo.AppGroupRepository
import io.github.carsonfiechtner.keepup.domain.model.AppGroup
import io.github.carsonfiechtner.keepup.data.repo.EntryRepository
import io.github.carsonfiechtner.keepup.data.repo.HabitRepository
import io.github.carsonfiechtner.keepup.domain.model.Direction
import io.github.carsonfiechtner.keepup.domain.evaluation.HabitEvaluator
import io.github.carsonfiechtner.keepup.domain.model.Goal
import io.github.carsonfiechtner.keepup.domain.model.GoalRamp
import io.github.carsonfiechtner.keepup.domain.model.Habit
import io.github.carsonfiechtner.keepup.domain.model.HabitSource
import io.github.carsonfiechtner.keepup.domain.model.MeasureUnit
import io.github.carsonfiechtner.keepup.domain.model.SourceType
import io.github.carsonfiechtner.keepup.domain.period.Period
import io.github.carsonfiechtner.keepup.domain.rules.HistoryLock
import io.github.carsonfiechtner.keepup.domainops.HabitActions
import io.github.carsonfiechtner.keepup.domainops.HabitDraft
import io.github.carsonfiechtner.keepup.domainops.HistoryLockedException
import io.github.carsonfiechtner.keepup.ui.common.UnitInput
import io.github.carsonfiechtner.keepup.ui.format.HabitColors
import io.github.carsonfiechtner.keepup.ui.format.ValueFormat
import io.github.carsonfiechtner.keepup.ui.navigation.EditHabitRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

data class EditHabitState(
    val loading: Boolean = true,
    val habitId: Long? = null,
    val name: String = "",
    val icon: String = "✅",
    val color: Long = HabitColors.first(),
    val binary: Boolean = true,
    /** "Avoid": something to stay away from, checked in each day as Avoided or Slipped (goal: at most 0). */
    val avoid: Boolean = false,
    /** Non-null when the habit is tracked automatically. */
    val autoSource: SourceType? = null,
    /** Health Connect availability, for step habits. */
    val stepsStatus: SourceStatus? = null,
    /** For app-group habits. */
    val appGroupId: Long? = null,
    val appGroups: List<AppGroup> = emptyList(),
    val usageAccess: Boolean = false,
    val unitId: Long? = null,
    val period: Period = Period.DAILY,
    val direction: Direction = Direction.AT_LEAST,
    val targetText: String = "",
    val units: List<MeasureUnit> = emptyList(),
    /** The habit's start date (its anchor): weekly/monthly periods start on this day. */
    val anchorDate: LocalDate = LocalDate.MIN,
    /** Earliest selectable start date. */
    val today: LocalDate = LocalDate.MIN,
    /** Start date, period and unit can't change once the habit's first day is over. */
    val structureLocked: Boolean = false,
    /** Start date is fixed: after setup, or once something has been logged. */
    val startLocked: Boolean = false,
    /** For existing habits past their setup day: when a goal change would take effect. */
    val goalEffectiveFrom: LocalDate? = null,
    val pendingGoal: Goal? = null,
    /** "Change over time": an earn-it ramp on the goal. */
    val rampOn: Boolean = false,
    val rampStepText: String = "",
    val rampEveryText: String = "1",
    /** Daily habits only: the interval is in weeks (true) or days (false). */
    val rampInWeeks: Boolean = true,
    val rampCapText: String = "",
    val error: String? = null,
    val finished: Boolean = false,
) {
    val isNew: Boolean get() = habitId == null
    val numberUnits: List<MeasureUnit> get() = units.filter { !it.isBinary }
    val binaryUnit: MeasureUnit? get() = units.firstOrNull { it.isBinary }
    val isAuto: Boolean get() = autoSource != null
    val selectedUnit: MeasureUnit?
        get() = when {
            autoSource == SourceType.HEALTH_STEPS -> units.firstOrNull { it.isBuiltin && it.name == "Steps" }
            autoSource != null -> units.firstOrNull { it.isBuiltin && it.name == "Minutes" }
            binary && !avoid -> binaryUnit
            else -> units.firstOrNull { it.id == unitId }
        }
    val targetFixed: Boolean get() = !isAuto && binary && period == Period.DAILY
    val source: HabitSource
        get() = when (autoSource) {
            null -> HabitSource.MANUAL
            SourceType.USAGE_APP_GROUP -> HabitSource(autoSource, appGroupId)
            else -> HabitSource(autoSource)
        }
    val target: Double?
        get() = when {
            avoid -> 0.0
            targetFixed -> 1.0
            else -> ValueFormat.parse(targetText)
        }
    val goalDirection: Direction
        get() = when {
            avoid -> Direction.AT_MOST
            targetFixed -> Direction.AT_LEAST
            else -> direction
        }

    /** Avoid habits (always 0) and daily done/not-done habits (always "done") can't ramp. */
    val rampAllowed: Boolean get() = !avoid && !targetFixed

    /** The ramp as entered; null when off, not allowed, or incomplete. */
    val ramp: GoalRamp?
        get() {
            if (!rampOn || !rampAllowed) return null
            val step = ValueFormat.parse(rampStepText)?.takeIf { it > 0 } ?: return null
            val every = rampEveryText.trim().toIntOrNull()?.takeIf { it >= 1 } ?: return null
            val periods = if (period == Period.DAILY && rampInWeeks) every * 7 else every
            val cap = if (rampCapText.isBlank()) null else ValueFormat.parse(rampCapText) ?: return null
            return GoalRamp(step, periods, cap)
        }

    val canSave: Boolean
        get() = name.isNotBlank() && selectedUnit != null && target != null &&
            (!rampOn || !rampAllowed || ramp != null) &&
            (autoSource != SourceType.USAGE_APP_GROUP || appGroups.any { it.id == appGroupId }) &&
            (goalDirection == Direction.AT_MOST || (target ?: 0.0) > 0)

    /** The goal as currently entered, for the preview sentence. */
    fun previewGoal(): Goal? = target?.let { Goal(goalDirection, it, anchorDate, ramp) }
}

@HiltViewModel
class EditHabitViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val habits: HabitRepository,
    private val entries: EntryRepository,
    private val actions: HabitActions,
    private val steps: StepsSource,
    private val usage: UsageSource,
    appGroups: AppGroupRepository,
    private val clock: Clock,
) : ViewModel() {

    private val habitId: Long? = savedStateHandle.toRoute<EditHabitRoute>().habitId.takeIf { it > 0 }
    private var original: Habit? = null

    /** For a ramping goal: the version's own start target, and the earned target shown in the form instead. */
    private var baseTarget: Double? = null
    private var prefilledTargetText: String? = null

    private val _state = MutableStateFlow(EditHabitState())
    val state: StateFlow<EditHabitState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            habits.units.collect { units -> _state.update { it.copy(units = units) } }
        }
        viewModelScope.launch {
            appGroups.groups.collect { groups ->
                _state.update { s ->
                    s.copy(
                        appGroups = groups,
                        // Pick a group automatically if none is chosen yet (e.g. one was just created).
                        appGroupId = s.appGroupId?.takeIf { id -> groups.any { it.id == id } } ?: groups.firstOrNull()?.id,
                    )
                }
            }
        }
        viewModelScope.launch {
            load()
            if (_state.value.isAuto) refreshSourceStatus()
        }
    }

    private suspend fun load() {
        val today = LocalDate.now(clock)
        val units = habits.units.first()
        val habit = habitId?.let { habits.getHabit(it) }
        original = habit
        val groups = _state.value.appGroups
        _state.value = if (habit == null) {
            EditHabitState(
                loading = false,
                units = units,
                unitId = defaultUnitId(units),
                anchorDate = today,
                today = today,
                appGroups = groups,
            )
        } else {
            val pending = habit.pendingGoal(today)
            val goal = pending ?: habit.goalFor(today)
            val avoid = !habit.source.isAutomatic && !habit.unit.isBinary && goal.isZeroLimit
            // A ramp in force has usually moved past its start target: show the earned one, so saving the
            // form unchanged keeps the goal (see save()).
            val shownTarget = if (pending == null && goal.ramp != null) {
                HabitEvaluator.evaluateOn(habit, today, entries.dailyTotals.first()[habit.id].orEmpty(), today)?.goal?.target ?: goal.target
            } else {
                goal.target
            }
            val ramp = goal.ramp
            val rampInWeeks = ramp == null || (habit.period == Period.DAILY && ramp.everyPeriods % 7 == 0)
            val targetText = ValueFormat.number(shownTarget, habit.unit.decimals).replace(",", "")
            baseTarget = goal.target
            prefilledTargetText = targetText
            EditHabitState(
                avoid = avoid,
                loading = false,
                habitId = habit.id,
                name = habit.name,
                icon = habit.icon,
                color = habit.color,
                binary = habit.unit.isBinary,
                autoSource = habit.source.type.takeIf { it.isAutomatic },
                appGroupId = habit.source.appGroupId,
                unitId = if (habit.unit.isBinary) defaultUnitId(units) else habit.unit.id,
                period = habit.period,
                direction = goal.direction,
                targetText = targetText,
                rampOn = ramp != null,
                rampStepText = ramp?.let { ValueFormat.number(it.step, habit.unit.decimals).replace(",", "") }.orEmpty(),
                rampEveryText = ramp?.let { (if (habit.period == Period.DAILY && rampInWeeks) it.everyPeriods / 7 else it.everyPeriods).toString() } ?: "1",
                rampInWeeks = rampInWeeks,
                rampCapText = ramp?.cap?.let { ValueFormat.number(it, habit.unit.decimals).replace(",", "") }.orEmpty(),
                units = units,
                anchorDate = habit.anchorDate,
                today = today,
                appGroups = groups,
                structureLocked = !HistoryLock.canChangeStructure(habit, today),
                startLocked = !HistoryLock.canChangeStartDate(habit, today, entries.hasAny(habit.id)),
                goalEffectiveFrom = if (HistoryLock.isInSetup(habit, today)) null else HistoryLock.goalEditEffectiveFrom(habit, today),
                pendingGoal = habit.pendingGoal(today),
            )
        }
    }

    private fun defaultUnitId(units: List<MeasureUnit>): Long? =
        (units.firstOrNull { it.isBuiltin && it.name == "Times" } ?: units.firstOrNull { !it.isBinary })?.id

    fun setName(value: String) = _state.update { it.copy(name = value, error = null) }
    fun setIcon(value: String) = _state.update { it.copy(icon = value.trim().take(8).ifEmpty { it.icon }) }
    fun setColor(value: Long) = _state.update { it.copy(color = value) }
    fun setBinary(value: Boolean) = _state.update {
        when {
            // Switching between Avoid and an amount only changes the goal, so it's allowed after setup.
            it.structureLocked && !value && it.avoid -> it.copy(avoid = false, direction = Direction.AT_MOST, targetText = "")
            it.structureLocked -> it
            else -> it.copy(binary = value, avoid = false, autoSource = null)
        }
    }

    /** Avoid mode: a manual habit with the goal "at most 0", counted in times (one per slip). */
    fun setAvoid() = _state.update {
        when {
            it.avoid -> it
            it.structureLocked -> if (!it.binary && !it.isAuto) it.copy(avoid = true) else it
            else -> it.copy(
                avoid = true,
                binary = false,
                autoSource = null,
                unitId = it.units.firstOrNull { u -> u.isBuiltin && u.name == "Times" }?.id ?: it.unitId,
            )
        }
    }

    fun setAutomatic(type: SourceType) {
        _state.update {
            if (it.structureLocked) {
                it
            } else {
                it.copy(
                    autoSource = type,
                    binary = false,
                    avoid = false,
                    direction = if (type == SourceType.HEALTH_STEPS) Direction.AT_LEAST else Direction.AT_MOST,
                    appGroupId = it.appGroupId ?: it.appGroups.firstOrNull()?.id,
                )
            }
        }
        refreshSourceStatus()
    }

    fun setAppGroup(id: Long) = _state.update { if (it.structureLocked) it else it.copy(appGroupId = id) }

    fun refreshSourceStatus() {
        _state.update { it.copy(usageAccess = usage.hasAccess()) }
        viewModelScope.launch { _state.update { it.copy(stepsStatus = steps.status()) } }
    }

    suspend fun stepsPermissions(): Set<String> = steps.permissionsToRequest()
    fun setUnit(id: Long) = _state.update { if (it.structureLocked) it else it.copy(unitId = id) }
    fun setPeriod(value: Period) = _state.update { if (it.structureLocked) it else it.copy(period = value) }
    fun setStartDate(value: LocalDate) = _state.update {
        if (it.startLocked || value.isBefore(it.today)) it else it.copy(anchorDate = value)
    }
    fun setDirection(value: Direction) = _state.update { it.copy(direction = value) }
    fun setTarget(value: String) = _state.update { it.copy(targetText = value, error = null) }
    fun setRampOn(value: Boolean) = _state.update { it.copy(rampOn = value, error = null) }
    fun setRampStep(value: String) = _state.update { it.copy(rampStepText = value, error = null) }
    fun setRampEvery(value: String) = _state.update { it.copy(rampEveryText = value.filter(Char::isDigit).take(3), error = null) }
    fun setRampInWeeks(value: Boolean) = _state.update { it.copy(rampInWeeks = value) }
    fun setRampCap(value: String) = _state.update { it.copy(rampCapText = value, error = null) }

    fun createUnit(input: UnitInput) {
        viewModelScope.launch {
            val id = habits.createUnit(input.name, input.label, input.decimals, input.quickAdd)
            _state.update { it.copy(unitId = id, binary = false) }
        }
    }

    fun save() {
        val s = _state.value
        val unit = s.selectedUnit ?: return
        val entered = s.target ?: return
        // The form shows a ramp's earned target. Saved unchanged, the goal version keeps its own start target.
        val target = if (s.targetText == prefilledTargetText && s.ramp == original?.let { h ->
                (h.pendingGoal(s.today) ?: h.goalFor(s.today)).ramp
            }
        ) {
            baseTarget ?: entered
        } else {
            entered
        }
        viewModelScope.launch {
            try {
                actions.saveHabit(
                    HabitDraft(
                        id = s.habitId,
                        name = s.name,
                        description = original?.description,
                        icon = s.icon,
                        color = s.color,
                        period = s.period,
                        unitId = unit.id,
                        direction = s.goalDirection,
                        target = target,
                        startDate = s.anchorDate,
                        source = s.source,
                        ramp = s.ramp,
                    ),
                )
                _state.update { it.copy(finished = true) }
            } catch (e: IllegalArgumentException) {
                _state.update { it.copy(error = e.message) }
            } catch (e: HistoryLockedException) {
                _state.update { it.copy(error = e.message) }
            }
        }
    }

    fun archive() {
        val id = habitId ?: return
        viewModelScope.launch {
            actions.archive(id)
            _state.update { it.copy(finished = true) }
        }
    }

    fun delete() {
        val id = habitId ?: return
        viewModelScope.launch {
            actions.delete(id)
            _state.update { it.copy(finished = true) }
        }
    }
}
