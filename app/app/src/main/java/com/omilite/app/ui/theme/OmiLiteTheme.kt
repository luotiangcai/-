package com.omilite.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dark-only Material 3 colour scheme, tuned for a small pendant recorder that is usually used in the
 * dark. The palette is a deep navy background with a calm blue accent, so the app looks like a
 * polished night-mode product instead of the flat default Material dark theme.
 */
private val OmiDarkColors = darkColorScheme(
    primary = Color(0xFF5AA9FF),
    onPrimary = Color(0xFF04121F),
    primaryContainer = Color(0xFF15304C),
    onPrimaryContainer = Color(0xFFD6E7FF),
    secondary = Color(0xFF6FD6E8),
    onSecondary = Color(0xFF00252C),
    secondaryContainer = Color(0xFF123A42),
    onSecondaryContainer = Color(0xFFC3F1F8),
    tertiary = Color(0xFFFFC46B),
    onTertiary = Color(0xFF2A1A00),
    tertiaryContainer = Color(0xFF4A3200),
    onTertiaryContainer = Color(0xFFFFE0A8),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF121821),
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = Color(0xFF1A2230),
    onSurfaceVariant = Color(0xFF8FA3BF),
    outline = Color(0xFF3A4A60),
    outlineVariant = Color(0xFF232E3D),
    error = Color(0xFFFF8B8B),
    onError = Color(0xFF3A0A0A),
    errorContainer = Color(0xFF4A1D22),
    onErrorContainer = Color(0xFFFFD7D9)
)

/**
 * Extra semantic colours that the Material scheme does not carry (success/warning states, subtle
 * card borders, chart hues). Screens should prefer these over ad-hoc hex values so the whole app
 * stays visually consistent.
 */
object OmiColors {
    /** Main blue accent; same hue as `MaterialTheme.colorScheme.primary`. */
    val accent = Color(0xFF5AA9FF)

    /** Softer accent used for secondary labels and hover-ish surfaces. */
    val accentSoft = Color(0xFF8FC6FF)

    val success = Color(0xFF4ADE80)
    val warning = Color(0xFFFFC46B)
    val danger = Color(0xFFFF7B7B)

    val textPrimary = Color(0xFFE6EDF7)
    val textSecondary = Color(0xFF8FA3BF)

    /** Card / hero surfaces are a touch lighter than the page background. */
    val cardBg = Color(0xFF121821)
    val cardBorder = Color(0xFF223043)
    val chipBg = Color(0xFF1A2230)

    /** Muted chart bars for "not today" days. */
    val chartBar = Color(0xFF2A4A6B)

    /** "Today" bar in the weekly chart. */
    val chartBarToday = Color(0xFF5AA9FF)

    /** Recording in progress: warm red button + pulsing rings. */
    val recordRed = Color(0xFFFF5D6C)
    val recordRedSoft = Color(0xFFFF9AA3)
}

/** Shared 18dp card radius so every card in the app matches. */
val OmiCardShape = RoundedCornerShape(18.dp)

/** Shared button radius. */
val OmiButtonShape = RoundedCornerShape(14.dp)

/** Shared small chip radius. */
val OmiChipShape = RoundedCornerShape(12.dp)

/**
 * Type scale: slightly larger, semi-bold headings and relaxed line heights. Sizes are defined once
 * here so all screens share the same rhythm.
 */
private val OmiTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

/**
 * Application theme. Wraps [MaterialTheme] so every screen can use the usual Material 3 tokens
 * (`MaterialTheme.colorScheme`, `MaterialTheme.typography`) without an explicit light variant.
 */
@Composable
fun OmiLiteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OmiDarkColors,
        typography = OmiTypography,
        content = content
    )
}
