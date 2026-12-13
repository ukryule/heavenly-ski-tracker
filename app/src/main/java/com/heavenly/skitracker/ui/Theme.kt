package com.heavenly.skitracker.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.heavenly.skitracker.data.LiftStatus
import com.heavenly.skitracker.data.TrailDifficulty

object SkiColors {
    val NavyDeep = Color(0xFF0A192F)
    val NavySurface = Color(0xFF112240)
    val NavyCard = Color(0xFF172D52)
    val HeavenlyRed = Color(0xFFE31837)
    val SnowWhite = Color(0xFFF8FAFC)
    val SlateMuted = Color(0xFF94A3B8)

    // Trail Difficulty
    val DiffGreen = Color(0xFF16A34A)
    val DiffBlue = Color(0xFF2563EB)
    val DiffBlack = Color(0xFF1E293B)
    val DiffDoubleBlack = Color(0xFF7C3AED)
    val DiffPark = Color(0xFFEA580C)

    // Live Status
    val StatusOpen = Color(0xFF10B981)
    val StatusGroomed = Color(0xFF00E5FF)
    val StatusScheduled = Color(0xFFF59E0B)
    val StatusOnHold = Color(0xFFF97316)
    val StatusClosed = Color(0xFFEF4444)
    val StatusClosedMuted = Color(0xFF64748B)

    // GPS & Breadcrumb
    val GpsBlue = Color(0xFF0EA5E9)
    val TrackGold = Color(0xFFFFA726)
    val HighlightGold = Color(0xFFFFD60A)

    fun forDifficulty(d: TrailDifficulty): Color = when (d) {
        TrailDifficulty.GREEN -> DiffGreen
        TrailDifficulty.BLUE -> DiffBlue
        TrailDifficulty.BLACK -> DiffBlack
        TrailDifficulty.DOUBLE_BLACK, TrailDifficulty.CANYON -> DiffDoubleBlack
        TrailDifficulty.TERRAIN_PARK -> DiffPark
    }

    fun forDifficultyAndroidInt(d: TrailDifficulty): Int = when (d) {
        TrailDifficulty.GREEN -> 0xFF16A34A.toInt()
        TrailDifficulty.BLUE -> 0xFF2563EB.toInt()
        TrailDifficulty.BLACK -> 0xFF111827.toInt()
        TrailDifficulty.DOUBLE_BLACK, TrailDifficulty.CANYON -> 0xFF7C3AED.toInt()
        TrailDifficulty.TERRAIN_PARK -> 0xFFEA580C.toInt()
    }

    fun forLiftStatus(s: LiftStatus): Color = when (s) {
        LiftStatus.OPEN -> StatusOpen
        LiftStatus.SCHEDULED -> StatusScheduled
        LiftStatus.ON_HOLD -> StatusOnHold
        LiftStatus.CLOSED -> StatusClosed
        LiftStatus.UNKNOWN -> SlateMuted
    }

    fun forLiftStatusAndroidInt(s: LiftStatus): Int = when (s) {
        LiftStatus.OPEN -> 0xFF10B981.toInt()
        LiftStatus.SCHEDULED -> 0xFFF59E0B.toInt()
        LiftStatus.ON_HOLD -> 0xFFF97316.toInt()
        LiftStatus.CLOSED -> 0xFFEF4444.toInt()
        LiftStatus.UNKNOWN -> 0xFF94A3B8.toInt()
    }
}

private val AlpineColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF0A192F),
    secondary = SkiColors.HeavenlyRed,
    onSecondary = Color.White,
    background = SkiColors.NavyDeep,
    onBackground = SkiColors.SnowWhite,
    surface = SkiColors.NavySurface,
    onSurface = SkiColors.SnowWhite,
    surfaceVariant = SkiColors.NavyCard,
    onSurfaceVariant = Color(0xFFCBD5E1)
)

@Composable
fun HeavenlySkiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AlpineColorScheme,
        content = content
    )
}
