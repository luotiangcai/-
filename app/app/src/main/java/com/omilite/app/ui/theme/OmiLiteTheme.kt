package com.omilite.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Dark-only Material 3 colour scheme.
 *
 * The app is used in the dark (a small pendant recorder that is usually started in the evening or
 * while walking), so a single fixed dark palette keeps the UI predictable and avoids having to ship
 * a light scheme that nobody asked for. The palette is a blue-ish "night" theme with a warm accent.
 */
private val OmiDarkColors = darkColorScheme(
    primary = Color(0xFF9CCBFF),
    onPrimary = Color(0xFF06233B),
    primaryContainer = Color(0xFF123A5A),
    onPrimaryContainer = Color(0xFFD5E9FF),
    secondary = Color(0xFFB7C8DB),
    onSecondary = Color(0xFF22313F),
    secondaryContainer = Color(0xFF324455),
    onSecondaryContainer = Color(0xFFD5E4F4),
    tertiary = Color(0xFFFFD08A),
    onTertiary = Color(0xFF3A2A00),
    tertiaryContainer = Color(0xFF564200),
    onTertiaryContainer = Color(0xFFFFDFA0),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE4E7EB),
    surface = Color(0xFF12181F),
    onSurface = Color(0xFFE4E7EB),
    surfaceVariant = Color(0xFF28313A),
    onSurfaceVariant = Color(0xFFB9C4CE),
    outline = Color(0xFF7A8794),
    outlineVariant = Color(0xFF3C4650),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

/**
 * Application theme. Wraps [MaterialTheme] so every screen can use the usual Material 3 tokens
 * (`MaterialTheme.colorScheme`, `MaterialTheme.typography`) without an explicit light variant.
 */
@Composable
fun OmiLiteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OmiDarkColors,
        typography = Typography(),
        content = content
    )
}
