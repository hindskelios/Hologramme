package com.authenticity.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// ─────────────────────────────────────────────────────────────────────────────
// Palette Authenticity
// ─────────────────────────────────────────────────────────────────────────────

val AuthenticityBlue = Color(0xFF1565C0)
val AuthenticityBlueLight = Color(0xFF5E92F3)
val AuthenticityBlueDark = Color(0xFF003C8F)

val AuthenticityGreen = Color(0xFF2E7D32)
val AuthenticityGreenLight = Color(0xFF60AD5E)
val AuthenticityOrange = Color(0xFFE65100)
val AuthenticityRed = Color(0xFFC62828)
val AuthenticityGold = Color(0xFFF9A825)

val DarkBackground = Color(0xFF0A0E1A)
val DarkSurface = Color(0xFF151B2E)
val DarkCard = Color(0xFF1E2640)

private val DarkColorScheme = darkColorScheme(
    primary = AuthenticityBlueLight,
    onPrimary = Color.White,
    primaryContainer = AuthenticityBlueDark,
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = AuthenticityGold,
    onSecondary = Color.Black,
    background = DarkBackground,
    onBackground = Color(0xFFE8EAF6),
    surface = DarkSurface,
    onSurface = Color(0xFFE8EAF6),
    surfaceVariant = DarkCard,
    onSurfaceVariant = Color(0xFFB0BEC5),
    error = AuthenticityRed,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = AuthenticityBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = AuthenticityBlueDark,
    secondary = AuthenticityGold,
    onSecondary = Color.Black,
    background = Color(0xFFF5F7FF),
    onBackground = Color(0xFF1A237E),
    surface = Color.White,
    onSurface = Color(0xFF1A237E),
    error = AuthenticityRed,
    onError = Color.White
)

@Composable
fun AuthenticityTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
