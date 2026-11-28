package net.megaproxy487.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val Elmalo3nColors = darkColorScheme(
    primary = androidx.compose.ui.graphics.Color(0xFFFF3B4F),
    onPrimary = androidx.compose.ui.graphics.Color(0xFFFFFFFF),
    primaryContainer = androidx.compose.ui.graphics.Color(0xFF681B29),
    onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFFFFDADF),
    secondary = androidx.compose.ui.graphics.Color(0xFFE6A0A8),
    onSecondary = androidx.compose.ui.graphics.Color(0xFF3D1018),
    tertiary = androidx.compose.ui.graphics.Color(0xFFFFB86B),
    onTertiary = androidx.compose.ui.graphics.Color(0xFF321900),
    background = androidx.compose.ui.graphics.Color(0xFF08090D),
    onBackground = androidx.compose.ui.graphics.Color(0xFFF4F1F2),
    surface = androidx.compose.ui.graphics.Color(0xFF111319),
    onSurface = androidx.compose.ui.graphics.Color(0xFFF4F1F2),
    surfaceVariant = androidx.compose.ui.graphics.Color(0xFF20232B),
    onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFFB8BAC4),
    outline = androidx.compose.ui.graphics.Color(0xFF494B55),
    error = androidx.compose.ui.graphics.Color(0xFFFF6B6B),
)

@Composable
fun MegaProxyTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = Elmalo3nColors, content = content)
}
