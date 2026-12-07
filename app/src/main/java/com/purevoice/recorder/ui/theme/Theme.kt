package com.purevoice.recorder.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7DD3A8),
    onPrimary = Color(0xFF00391F),
    primaryContainer = Color(0xFF0F5132),
    onPrimaryContainer = Color(0xFFB9F6D0),
    secondary = Color(0xFF8FD3FF),
    onSecondary = Color(0xFF00344F),
    background = Color(0xFF0B1210),
    onBackground = Color(0xFFE1EAE5),
    surface = Color(0xFF121A18),
    onSurface = Color(0xFFE1EAE5),
    surfaceVariant = Color(0xFF1C2724),
    onSurfaceVariant = Color(0xFFBFCBC5),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF146C43),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB9F6D0),
    onPrimaryContainer = Color(0xFF002111),
    secondary = Color(0xFF0B6FA4),
    onSecondary = Color.White,
    background = Color(0xFFF6FBF8),
    onBackground = Color(0xFF161D1A),
    surface = Color(0xFFF6FBF8),
    onSurface = Color(0xFF161D1A),
    surfaceVariant = Color(0xFFDCE7E1),
    onSurfaceVariant = Color(0xFF404A46)
)

@Composable
fun PureVoiceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = MaterialTheme.typography,
        content = content
    )
}
