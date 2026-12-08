package com.aiassistant.device.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val JarvisColorScheme = darkColorScheme(
    primary = Color(0xFF00E5FF),
    onPrimary = Color(0xFF03141E),
    primaryContainer = Color(0xFF0A2E42),
    onPrimaryContainer = Color(0xFFD4F8FF),
    secondary = Color(0xFFFFB300),
    onSecondary = Color(0xFF1F1400),
    secondaryContainer = Color(0xFF141D2E),
    onSecondaryContainer = Color(0xFFE7EFFA),
    background = Color(0xFF070B14),
    onBackground = Color(0xFFF0F6FC),
    surface = Color(0xFF0D1524),
    onSurface = Color(0xFFE7EFFA),
    surfaceVariant = Color(0xFF152136),
    onSurfaceVariant = Color(0xFFA8B9D0),
    outline = Color(0xFF233857),
    error = Color(0xFFFF5252),
    errorContainer = Color(0xFF3B121A),
    onErrorContainer = Color(0xFFFFDADF)
)

@Composable
fun AndroidAIAssistantTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = JarvisColorScheme,
        content = content
    )
}
