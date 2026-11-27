package dev.droidpilot.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val PilotBackground = Color(0xFF0B0F17)
val PilotSurface = Color(0xFF131A26)
val PilotSurfaceVariant = Color(0xFF1C2536)
val PilotAccent = Color(0xFF38BDF8)
val PilotGreen = Color(0xFF22C55E)
val PilotAmber = Color(0xFFF59E0B)
val PilotRed = Color(0xFFEF4444)
val PilotTextPrimary = Color(0xFFF1F5F9)
val PilotTextSecondary = Color(0xFF94A3B8)

private val DarkColors = darkColorScheme(
    primary = PilotAccent,
    onPrimary = Color(0xFF04131E),
    secondary = PilotGreen,
    background = PilotBackground,
    onBackground = PilotTextPrimary,
    surface = PilotSurface,
    onSurface = PilotTextPrimary,
    surfaceVariant = PilotSurfaceVariant,
    onSurfaceVariant = PilotTextSecondary,
    error = PilotRed,
)

@Composable
fun DroidPilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content,
    )
}
