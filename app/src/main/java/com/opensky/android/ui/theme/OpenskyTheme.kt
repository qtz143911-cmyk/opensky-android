package com.opensky.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Exact color tokens ported from Opensky's design/tokens.json.
 */
object OpenskyColors {
    val Text = Color(0xFFFFFFFF)
    val Text2 = Color(0xD9D3E3FA)
    val Text3 = Color(0xB8C9DCF8)
    val OnLight = Color(0xFF0A2350)
    val SurfaceTop = Color(0xF722365F)
    val SurfaceBottom = Color(0xFA101C3A)
    val SurfaceSolid = Color(0xFF1A2A4D)
    val Well = Color(0x9904102C)
    val Line = Color(0x1FFFFFFF)
    val Fill = Color(0x1CFFFFFF)
    val FillHover = Color(0x30FFFFFF)
    val Primary = Color(0xFFFFFFFF)
    val Accent = Color(0xFF1763E6)
    val Sky = Color(0xFF268BFF)
    val Ice = Color(0xFF66D7FF)
    val Indigo = Color(0xFF3844DF)
    val Ok = Color(0xFF4FE0B0)
    val Warn = Color(0xFFFFC861)
    val Stop = Color(0xFFFF8D85)
    val Off = Color(0xFF59637A)
}

private val OpenskyColorScheme = darkColorScheme(
    primary = OpenskyColors.Primary,
    onPrimary = OpenskyColors.OnLight,
    secondary = OpenskyColors.Accent,
    onSecondary = OpenskyColors.Text,
    background = OpenskyColors.SurfaceBottom,
    onBackground = OpenskyColors.Text,
    surface = OpenskyColors.SurfaceSolid,
    onSurface = OpenskyColors.Text,
    surfaceVariant = OpenskyColors.Well,
    onSurfaceVariant = OpenskyColors.Text2,
    outline = OpenskyColors.Line,
    error = OpenskyColors.Stop,
)

@Composable
fun OpenskyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OpenskyColorScheme,
        content = content,
    )
}
