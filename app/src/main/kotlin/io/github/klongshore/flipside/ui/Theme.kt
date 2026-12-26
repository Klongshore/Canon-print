package io.github.klongshore.flipside.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF0F4C5C)
private val Orange = Color(0xFFF4A261)

private val light = lightColorScheme(
    primary = Teal, onPrimary = Color.White, primaryContainer = Color(0xFFCFE6EA), onPrimaryContainer = Color(0xFF052A33),
    secondary = Color(0xFF9A5418), onSecondary = Color.White, secondaryContainer = Color(0xFFFFE3CB), onSecondaryContainer = Color(0xFF3A1C02),
    tertiary = Color(0xFF55633A), tertiaryContainer = Color(0xFFDDE8C3), onTertiaryContainer = Color(0xFF1A2006),
    background = Color(0xFFFBF8F3), onBackground = Color(0xFF1C2022), surface = Color(0xFFFBF8F3), onSurface = Color(0xFF1C2022),
    surfaceVariant = Color(0xFFE8E4DB), onSurfaceVariant = Color(0xFF4B4F4F),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F2EB), surfaceContainer = Color(0xFFF1EDE5),
    surfaceContainerHigh = Color(0xFFEBE7DE), surfaceContainerHighest = Color(0xFFE5E1D8), outline = Color(0xFF7A7D7B), outlineVariant = Color(0xFFCBC8C0),
)

private val dark = darkColorScheme(
    primary = Color(0xFF8FD0DE), onPrimary = Color(0xFF00363F), primaryContainer = Color(0xFF17505D), onPrimaryContainer = Color(0xFFCFE6EA),
    secondary = Orange, onSecondary = Color(0xFF4A2600), secondaryContainer = Color(0xFF6B3B10), onSecondaryContainer = Color(0xFFFFE3CB),
    tertiary = Color(0xFFBDCC99), tertiaryContainer = Color(0xFF3D4A24), onTertiaryContainer = Color(0xFFDDE8C3),
    background = Color(0xFF10191C), onBackground = Color(0xFFE2E4E3), surface = Color(0xFF10191C), onSurface = Color(0xFFE2E4E3),
    surfaceVariant = Color(0xFF3A4346), onSurfaceVariant = Color(0xFFBFC6C7),
    surfaceContainerLowest = Color(0xFF0B1214), surfaceContainerLow = Color(0xFF172124), surfaceContainer = Color(0xFF1B2629),
    surfaceContainerHigh = Color(0xFF253033), surfaceContainerHighest = Color(0xFF303B3E), outline = Color(0xFF899294), outlineVariant = Color(0xFF3F494B),
)

@Composable
fun FlipsideTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
