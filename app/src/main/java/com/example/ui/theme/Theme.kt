package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val YhwachDarkColorScheme = darkColorScheme(
    primary = ImperialGold,
    onPrimary = ObsidianVoid,
    primaryContainer = ObsidianElevated,
    onPrimaryContainer = ImperialGoldBright,
    secondary = ImperialGoldBright,
    onSecondary = ObsidianVoid,
    secondaryContainer = ObsidianPanel,
    onSecondaryContainer = TextWarmWhite,
    tertiary = CrimsonAccent,
    onTertiary = TextWarmWhite,
    background = ObsidianVoid,
    onBackground = TextWarmWhite,
    surface = ObsidianPanel,
    onSurface = TextWarmWhite,
    surfaceVariant = ObsidianElevated,
    onSurfaceVariant = TextMutedSilver,
    surfaceContainerHigh = ObsidianElevated,
    error = ErrorCrimson,
    onError = ObsidianVoid,
    outline = ImperialGoldBorder
)

@Composable
fun YhwachTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = YhwachDarkColorScheme,
        typography = YhwachTypography,
        content = content
    )
}
