package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val YhwachDarkScheme = darkColorScheme(
    primary = ImperialGold,
    onPrimary = ObsidianVoid,
    primaryContainer = ImperialGoldMuted,
    onPrimaryContainer = TextWarmWhite,
    secondary = ImperialGoldBright,
    onSecondary = ObsidianVoid,
    tertiary = CrimsonCloak,
    onTertiary = TextWarmWhite,
    background = ObsidianVoid,
    onBackground = TextWarmWhite,
    surface = ObsidianPanel,
    onSurface = TextWarmWhite,
    surfaceVariant = ObsidianElevated,
    onSurfaceVariant = TextMutedSilver,
    outline = ImperialGoldBorder,
    error = ErrorCrimson,
    onError = TextWarmWhite
)

@Composable
fun YhwachTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = YhwachDarkScheme,
        typography = YhwachTypography,
        content = content
    )
}
