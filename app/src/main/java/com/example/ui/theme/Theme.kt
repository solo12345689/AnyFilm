package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MovieHouseColorScheme = darkColorScheme(
    primary = CinematicRed,
    onPrimary = Color.White,
    secondary = CrimsonRed,
    onSecondary = Color.White,
    background = ObsidianDark,
    onBackground = TextPrimary,
    surface = ObsidianCard,
    onSurface = TextPrimary,
    tertiary = AccentAmber,
    onTertiary = ObsidianDark,
    surfaceVariant = Color(0xFF241D35),
    onSurfaceVariant = TextSecondary,
    outline = Color(0xFF514467)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    // MovieHouse keeps one deliberate dark cinematic palette on every device.
    MaterialTheme(
        colorScheme = MovieHouseColorScheme,
        typography = Typography,
        content = content
    )
}
