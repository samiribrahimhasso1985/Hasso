package com.fx3studio.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.fx3studio.domain.settings.ThemeMode

object StudioColors {
    val Black = Color(0xFF0B0D10)
    val Charcoal = Color(0xFF14181D)
    val Panel = Color(0xFF1C2129)
    val PanelHigh = Color(0xFF252B35)
    val Blue = Color(0xFF3FA9FF)
    val BlueDeep = Color(0xFF1E6FD9)
    val Text = Color(0xFFE8EDF3)
    val TextDim = Color(0xFF9AA5B4)
    val Green = Color(0xFF34C77B)
    val Amber = Color(0xFFFFB020)
    val Red = Color(0xFFFF5A5F)
}

private val Dark = darkColorScheme(
    primary = StudioColors.Blue, onPrimary = Color.Black, primaryContainer = StudioColors.BlueDeep, onPrimaryContainer = Color.White,
    secondary = StudioColors.Blue, background = StudioColors.Black, onBackground = StudioColors.Text,
    surface = StudioColors.Charcoal, onSurface = StudioColors.Text, surfaceVariant = StudioColors.Panel, onSurfaceVariant = StudioColors.TextDim,
    surfaceContainer = StudioColors.Panel, surfaceContainerHigh = StudioColors.PanelHigh, surfaceContainerLow = StudioColors.Charcoal,
    outline = Color(0xFF3A4250), error = StudioColors.Red,
)

private val Light = lightColorScheme(primary = StudioColors.BlueDeep, secondary = StudioColors.BlueDeep)

private val StudioType = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 28.sp, letterSpacing = 0.2.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 17.sp),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp),
)

@Composable
fun StudioTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = StudioType, content = content)
}
