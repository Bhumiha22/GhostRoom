package com.bhumiha22.ghostroom.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val GhostDarkColorScheme = darkColorScheme(
    primary = GhostEmerald,
    onPrimary = GhostBg,
    primaryContainer = GhostEmeraldContainer,
    onPrimaryContainer = GhostEmerald,
    secondary = GhostTextSecondary,
    onSecondary = GhostBg,
    secondaryContainer = GhostSurfaceElevated,
    onSecondaryContainer = GhostTextPrimary,
    tertiary = GhostAmber,
    onTertiary = GhostBg,
    tertiaryContainer = GhostAmberContainer,
    onTertiaryContainer = GhostAmber,
    background = GhostBg,
    onBackground = GhostTextPrimary,
    surface = GhostSurface,
    onSurface = GhostTextPrimary,
    surfaceVariant = GhostSurfaceElevated,
    onSurfaceVariant = GhostTextSecondary,
    surfaceContainerLowest = GhostBg,
    surfaceContainerLow = GhostSurface,
    surfaceContainer = GhostSurfaceElevated,
    surfaceContainerHigh = GhostSurfaceHigh,
    surfaceContainerHighest = GhostOutline,
    outline = GhostOutline,
    outlineVariant = GhostOutlineSubtle,
    error = GhostDanger,
    onError = GhostTextPrimary,
    errorContainer = GhostDangerContainer,
    onErrorContainer = GhostDanger
)

@Composable
fun GhostRoomTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = GhostDarkColorScheme,
        typography = GhostTypography,
        content = content
    )
}
