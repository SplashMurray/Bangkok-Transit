package com.splashmurray.bangkoktransit

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils

private val Light = lightColorScheme(
    primary = Color(0xFF1C6B4A), onPrimary = Color.White, primaryContainer = Color(0xFFCDEBDB), onPrimaryContainer = Color(0xFF0B3323),
    secondary = Color(0xFF38606C), onSecondary = Color.White, secondaryContainer = Color(0xFFD5E6EA), onSecondaryContainer = Color(0xFF0E2A33),
    tertiary = Color(0xFFB3401F), background = Color(0xFFF7F9F7), onBackground = Color(0xFF14201D),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF14201D), surfaceVariant = Color(0xFFE6ECE9), onSurfaceVariant = Color(0xFF48564F),
    surfaceContainerHigh = Color(0xFFF0F4F2), surfaceContainer = Color(0xFFF4F7F5), outline = Color(0xFF75847D), outlineVariant = Color(0xFFCBD5D0),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7FD6AE), onPrimary = Color(0xFF053824), primaryContainer = Color(0xFF17523A), onPrimaryContainer = Color(0xFFCDEBDB),
    secondary = Color(0xFFA3CCD7), onSecondary = Color(0xFF0E2A33), secondaryContainer = Color(0xFF234550), onSecondaryContainer = Color(0xFFD5E6EA),
    tertiary = Color(0xFFFFB59E), background = Color(0xFF0E1A1E), onBackground = Color(0xFFE2EAE7),
    surface = Color(0xFF13232A), onSurface = Color(0xFFE2EAE7), surfaceVariant = Color(0xFF263A42), onSurfaceVariant = Color(0xFFB6C5C0),
    surfaceContainerHigh = Color(0xFF1C3038), surfaceContainer = Color(0xFF182A32), outline = Color(0xFF82948D), outlineVariant = Color(0xFF354B53),
)

@Composable
fun TransitTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)

/** Feed colours can be white or pale yellow; darken those until white text on them is legible. */
fun readable(rgb: Int): Int {
    var c = rgb or (0xFF shl 24)
    var n = 0
    while (ColorUtils.calculateContrast(android.graphics.Color.WHITE, c) < 3.2 && n++ < 12) c = ColorUtils.blendARGB(c, android.graphics.Color.BLACK, 0.1f)
    return c
}
