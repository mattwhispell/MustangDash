package com.mustangdash.obd.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.unit.Density

/** Dark red and black, like a night-mode instrument cluster. */
object DashColors {
    val Bg = Color(0xFF060606)
    val Panel = Color(0xFF110D0E)
    val PanelHi = Color(0xFF1D1315)
    val Border = Color(0xFF2B1A1D)
    val Track = Color(0xFF261A1C)
    val Text = Color(0xFFF3EEEE)
    val Dim = Color(0xFF9C8E90)
    val Faint = Color(0xFF5E5153)
    /** The main red: arcs, bars, selection. */
    val Accent = Color(0xFFD7142B)
    val AccentDeep = Color(0xFF7D0B18)
    val AccentGlow = Color(0xFFFF3347)
    val Warn = Color(0xFFFFB020)
    /** Alarm: brighter and pinker than the theme red so it still stands out. */
    val Bad = Color(0xFFFF4D6A)
    val Good = Color(0xFF7BD88F)
    val Info = Color(0xFFE9D7D9)

    val PanelBrush = Brush.verticalGradient(listOf(Color(0xFF171012), Color(0xFF0D0A0B)))
    val BgBrush = Brush.radialGradient(listOf(Color(0xFF1A0709), Bg), radius = 1400f)
}

object DashFonts {
    /** Roboto Condensed (built into Android): the OEM-cluster look for numbers and headings. */
    val Condensed: FontFamily = try {
        FontFamily(Typeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)))
    } catch (_: Throwable) { FontFamily.SansSerif }
}

/**
 * The layout is designed for about this much room (dp). The Dynavin's 8" 1024x600 panel reports
 * 320 dpi (density 2.0), which squeezes the app into ~512x300 dp. On landscape screens that report
 * less room than this, a lower density is used so the design fits (1024x600 → density 1.25).
 */
private const val DESIGN_W_DP = 800f
private const val DESIGN_H_DP = 470f

@Composable
fun DashTheme(content: @Composable () -> Unit) {
    val sys = LocalDensity.current
    val config = LocalConfiguration.current
    val wPx = config.screenWidthDp * sys.density
    val hPx = config.screenHeightDp * sys.density
    val fit = minOf(wPx / DESIGN_W_DP, hPx / DESIGN_H_DP)
    val density = if (wPx > hPx && fit < sys.density) fit.coerceAtLeast(1f) else sys.density
    CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1f)) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = DashColors.Accent,
                onPrimary = Color.White,
                primaryContainer = DashColors.AccentDeep,
                onPrimaryContainer = DashColors.Text,
                secondary = DashColors.AccentGlow,
                background = DashColors.Bg,
                surface = DashColors.Panel,
                surfaceVariant = DashColors.PanelHi,
                surfaceContainer = DashColors.PanelHi,
                surfaceContainerHigh = DashColors.PanelHi,
                surfaceContainerHighest = DashColors.PanelHi,
                onBackground = DashColors.Text,
                onSurface = DashColors.Text,
                onSurfaceVariant = DashColors.Dim,
                outline = DashColors.Border,
                outlineVariant = DashColors.Border,
                error = DashColors.Bad,
            ),
        ) {
            // The app draws on plain backgrounds, not Surfaces, so Text would otherwise default to black.
            CompositionLocalProvider(LocalContentColor provides DashColors.Text, content = content)
        }
    }
}
