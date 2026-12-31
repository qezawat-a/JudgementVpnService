package com.judgementray.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Brand: deep indigo night with an electric cyan "ray" and a violet glow.
val RayCyan = Color(0xFF22D3EE)
val RayViolet = Color(0xFF8B5CF6)
val RayPink = Color(0xFFEC4899)
val RayGreen = Color(0xFF22C55E)
val RayAmber = Color(0xFFF59E0B)
val RayRed = Color(0xFFEF4444)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF00263A),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFD6ECFF),
    secondary = Color(0xFFC4B5FD),
    onSecondary = Color(0xFF2A1563),
    secondaryContainer = Color(0xFF3B2A72),
    onSecondaryContainer = Color(0xFFEDE7FF),
    tertiary = Color(0xFF5EEAD4),
    background = Color(0xFF0A0E1A),
    onBackground = Color(0xFFE6E9F2),
    surface = Color(0xFF0E1322),
    onSurface = Color(0xFFE6E9F2),
    surfaceVariant = Color(0xFF1C2337),
    onSurfaceVariant = Color(0xFFA9B1C7),
    surfaceContainerLowest = Color(0xFF080B15),
    surfaceContainerLow = Color(0xFF121829),
    surfaceContainer = Color(0xFF161D30),
    surfaceContainerHigh = Color(0xFF1B2338),
    surfaceContainerHighest = Color(0xFF222B43),
    outline = Color(0xFF3A4560),
    outlineVariant = Color(0xFF283149),
    error = Color(0xFFFF8A80),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B63CE),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E7FF),
    onPrimaryContainer = Color(0xFF001C3B),
    secondary = Color(0xFF6D4BD8),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9E0FF),
    onSecondaryContainer = Color(0xFF22005D),
    tertiary = Color(0xFF00897B),
    background = Color(0xFFF5F7FC),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFF8FAFF),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE3E8F3),
    onSurfaceVariant = Color(0xFF4B5567),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F3FA),
    surfaceContainerHigh = Color(0xFFE9EDF6),
    surfaceContainerHighest = Color(0xFFE2E7F2),
    outline = Color(0xFFC3CAD8),
    outlineVariant = Color(0xFFDCE1EC),
)

@Immutable
data class RayColors(
    val isDark: Boolean,
    val heroGradient: Brush,
    val connectedGlow: Color,
    val idleGlow: Color,
    val connectingGlow: Color,
)

val LocalRayColors = staticCompositionLocalOf {
    RayColors(true, Brush.verticalGradient(listOf(Color.Black, Color.Black)), RayGreen, RayViolet, RayAmber)
}

/** Green < 300 ms, amber < 800 ms, red above, grey = timeout (negative). */
fun latencyColor(ms: Int): Color = when {
    ms < 0 -> Color(0xFF9CA3AF)
    ms < 300 -> RayGreen
    ms < 800 -> RayAmber
    else -> RayRed
}

@Composable
fun JudgementRayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val ray = if (darkTheme) RayColors(
        isDark = true,
        heroGradient = Brush.verticalGradient(listOf(Color(0xFF1B1446), Color(0xFF0E1A3A), Color(0xFF0A0E1A))),
        connectedGlow = Color(0xFF34D399), idleGlow = RayViolet, connectingGlow = RayAmber,
    ) else RayColors(
        isDark = false,
        heroGradient = Brush.verticalGradient(listOf(Color(0xFFE4DBFF), Color(0xFFDDEBFF), Color(0xFFF5F7FC))),
        connectedGlow = Color(0xFF10B981), idleGlow = Color(0xFF7C3AED), connectingGlow = RayAmber,
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalRayColors provides ray) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = Typography(),
            content = content,
        )
    }
}
