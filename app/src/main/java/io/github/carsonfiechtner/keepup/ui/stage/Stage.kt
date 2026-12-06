package io.github.carsonfiechtner.keepup.ui.stage

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.carsonfiechtner.keepup.R
import io.github.carsonfiechtner.keepup.domain.evaluation.StreakStage
import io.github.carsonfiechtner.keepup.domain.period.Period

@get:DrawableRes
val StreakStage.drawable: Int
    get() = when (this) {
        StreakStage.SEED -> R.drawable.stage_1
        StreakStage.SPROUT -> R.drawable.stage_2
        StreakStage.SAPLING -> R.drawable.stage_3
        StreakStage.OAK -> R.drawable.stage_4
        StreakStage.SILVERBOUGH -> R.drawable.stage_5
        StreakStage.WORLD_TREE -> R.drawable.stage_6
    }

fun ColorScheme.isDark(): Boolean = background.luminance() < 0.5f

/** Habit colors follow the streak stage: sage, mint, leaf, forest, silver, gold. */
@Composable
fun stageColor(stage: StreakStage): Color {
    val dark = MaterialTheme.colorScheme.isDark()
    return when (stage) {
        StreakStage.SEED -> if (dark) Color(0xFFA9C5AF) else Color(0xFF6E8B74)
        StreakStage.SPROUT -> if (dark) Color(0xFF9BE3B1) else Color(0xFF2F9E5B)
        StreakStage.SAPLING -> if (dark) Color(0xFF93D96F) else Color(0xFF3F8F2C)
        StreakStage.OAK -> if (dark) Color(0xFF6FBF73) else Color(0xFF1B5E20)
        StreakStage.SILVERBOUGH -> if (dark) Color(0xFFD3DCEB) else Color(0xFF6C7A94)
        StreakStage.WORLD_TREE -> if (dark) Color(0xFFFFCE52) else Color(0xFFA87508)
    }
}

/** "23", "3w", "2mo". */
fun streakLabel(streak: Int, period: Period): String = when (period) {
    Period.DAILY -> "%,d".format(streak)
    Period.WEEKLY -> "${streak}w"
    Period.MONTHLY -> "${streak}mo"
}

fun streakDescription(streak: Int, period: Period): String {
    val unit = when (period) {
        Period.DAILY -> if (streak == 1) "day" else "days"
        Period.WEEKLY -> if (streak == 1) "week" else "weeks"
        Period.MONTHLY -> if (streak == 1) "month" else "months"
    }
    return "$streak $unit"
}

@Composable
fun StageArt(
    stage: StreakStage,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    contentDescription: String? = stage.displayName,
    alpha: Float = 1f,
    colorFilter: ColorFilter? = null,
) {
    Image(
        painter = painterResource(stage.drawable),
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        alpha = alpha,
        colorFilter = colorFilter,
        modifier = modifier.clip(shape),
    )
}

/**
 * Stacked streak tile: stage art over the count (or dimmed Seed art with no count at streak 0).
 * Silverbough frames the tile in night blue with glowing white text, World Tree in dark amber with
 * glowing gold text.
 */
@Composable
fun StreakBadge(
    stage: StreakStage,
    streak: Int,
    period: Period,
    modifier: Modifier = Modifier,
    artSize: Dp = 46.dp,
) {
    val frameWidth = artSize + 4.dp
    if (streak <= 0) {
        val mutedFilter = remember {
            ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.45f) })
        }
        Box(
            modifier = modifier
                .widthIn(min = frameWidth)
                .semantics { contentDescription = "No active streak" },
            contentAlignment = Alignment.Center,
        ) {
            StageArt(
                stage = StreakStage.SEED,
                modifier = Modifier.size(artSize),
                shape = RoundedCornerShape(12.dp),
                contentDescription = null,
                alpha = 0.45f,
                colorFilter = mutedFilter,
            )
        }
        return
    }
    val (bg, border, fg, glow) = when (stage) {
        StreakStage.SILVERBOUGH -> BadgeStyle(Color(0xFF1C2740), Color(0xFF56637C), Color.White, Color(0xD9DCE8FF))
        StreakStage.WORLD_TREE -> BadgeStyle(Color(0xFF2B1B08), Color(0xFFC98F2A), Color(0xFFFFCE52), Color(0xCCFFC440))
        else -> BadgeStyle(
            MaterialTheme.colorScheme.secondaryContainer,
            stageColor(stage).copy(alpha = 0.28f),
            MaterialTheme.colorScheme.onSecondaryContainer,
            null,
        )
    }
    Column(
        modifier = modifier
            .widthIn(min = frameWidth)
            .semantics(mergeDescendants = true) {
                contentDescription = "${stage.displayName} streak, ${streakDescription(streak, period)}"
            }
            .background(bg, RoundedCornerShape(14.dp))
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StageArt(
            stage = stage,
            modifier = Modifier.size(artSize),
            shape = RoundedCornerShape(11.dp),
            contentDescription = null,
        )
        Text(
            text = streakLabel(streak, period),
            color = fg,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                shadow = glow?.let { Shadow(it, blurRadius = 12f) },
            ),
            modifier = Modifier.padding(vertical = 2.dp),
        )
    }
}

private data class BadgeStyle(val bg: Color, val border: Color, val fg: Color, val glow: Color?)
