package io.github.carsonfiechtner.keepup.ui.today

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import io.github.carsonfiechtner.keepup.domain.evaluation.PeriodResult
import io.github.carsonfiechtner.keepup.domain.evaluation.PeriodStatus
import io.github.carsonfiechtner.keepup.domain.evaluation.StreakStage
import io.github.carsonfiechtner.keepup.domain.model.Direction
import io.github.carsonfiechtner.keepup.domain.model.Goal
import io.github.carsonfiechtner.keepup.domain.model.Habit
import io.github.carsonfiechtner.keepup.domain.model.MeasureUnit
import io.github.carsonfiechtner.keepup.domain.model.UnitKind
import io.github.carsonfiechtner.keepup.domain.period.Period
import io.github.carsonfiechtner.keepup.domain.period.PeriodRange
import io.github.carsonfiechtner.keepup.ui.theme.KeepUpTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HabitRowTest {

    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.parse("2026-11-30")
    private val liters = MeasureUnit(1L, "Liters", "L", UnitKind.NUMBER, 2, 0.25, true)
    private val done = MeasureUnit(2L, "Done", "", UnitKind.BINARY, 0, 1.0, true)

    @Test
    fun `active streak tile sits to the left of inline emoji and habit name`() {
        val goal = Goal(Direction.AT_LEAST, 2.0, today.minusDays(120))
        val habit = Habit(
            id = 1L,
            name = "Drink water",
            description = null,
            icon = "💧",
            color = 0L,
            period = Period.DAILY,
            anchorDate = today.minusDays(120),
            unit = liters,
            goals = listOf(goal),
            archivedAt = null,
            sortOrder = 0,
            createdAt = Instant.EPOCH,
        )
        val row = HabitRowState(
            habit = habit,
            result = PeriodResult(PeriodRange(120, today, today), goal, 1.25, hasData = true, status = PeriodStatus.IN_PROGRESS),
            streak = 112,
            daysLeft = null,
            dayTotal = 1.25,
            action = RowAction.QUICK_ADD,
            stage = StreakStage.OAK,
        )

        compose.setContent {
            KeepUpTheme {
                HabitRow(
                    row = row,
                    onClick = {},
                    onAction = {},
                    onEdit = {},
                    onDetails = {},
                    onArchive = {},
                )
            }
        }

        val badgeBounds = compose.onNodeWithContentDescription("Oak streak, 112 days", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot
        compose.onNodeWithText("112", useUnmergedTree = true).assertExists()
        val emojiBounds = compose.onNodeWithText("💧", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot
        val titleBounds = compose.onNodeWithText("Drink water", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot
        val actionBounds = compose.onNodeWithText("+0.25", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot

        assertThat(badgeBounds.right).isAtMost(emojiBounds.left)
        assertThat(emojiBounds.right).isAtMost(titleBounds.left)
        assertThat(titleBounds.right).isAtMost(actionBounds.left)
    }

    @Test
    fun `zero streak shows dimmed seed art on the left with no count`() {
        val goal = Goal(Direction.AT_LEAST, 1.0, today)
        val habit = Habit(
            id = 2L,
            name = "Meditate",
            description = null,
            icon = "🧘",
            color = 0L,
            period = Period.DAILY,
            anchorDate = today,
            unit = done,
            goals = listOf(goal),
            archivedAt = null,
            sortOrder = 1,
            createdAt = Instant.EPOCH,
        )
        val row = HabitRowState(
            habit = habit,
            result = PeriodResult(PeriodRange(0, today, today), goal, 0.0, hasData = false, status = PeriodStatus.IN_PROGRESS),
            streak = 0,
            daysLeft = null,
            dayTotal = null,
            action = RowAction.TOGGLE,
            stage = StreakStage.SEED,
        )

        compose.setContent {
            KeepUpTheme {
                HabitRow(
                    row = row,
                    onClick = {},
                    onAction = {},
                    onEdit = {},
                    onDetails = {},
                    onArchive = {},
                )
            }
        }

        val seedBounds = compose.onNodeWithContentDescription("No active streak", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot
        val emojiBounds = compose.onNodeWithText("🧘", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot
        val titleBounds = compose.onNodeWithText("Meditate", useUnmergedTree = true)
            .assertExists()
            .fetchSemanticsNode()
            .boundsInRoot

        assertThat(seedBounds.right).isAtMost(emojiBounds.left)
        assertThat(emojiBounds.right).isAtMost(titleBounds.left)
        compose.onNodeWithText("0", useUnmergedTree = true).assertDoesNotExist()
    }
}
