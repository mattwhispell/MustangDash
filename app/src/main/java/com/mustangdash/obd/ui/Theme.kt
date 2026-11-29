package com.mustangdash.obd.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color

object DashColors {
    val Bg = Color(0xFF0B0D10)
    val Panel = Color(0xFF15191F)
    val PanelHi = Color(0xFF1E242C)
    val Track = Color(0xFF2A313B)
    val Text = Color(0xFFECEFF3)
    val Dim = Color(0xFF8A94A3)
    val Accent = Color(0xFFFF5A1F)   // Mustang orange
    val Good = Color(0xFF3DDC84)
    val Warn = Color(0xFFFFC107)
    val Bad = Color(0xFFFF3B30)
    val Info = Color(0xFF4FC3F7)
}

/**
 * The layout is designed for about this much room (dp). The Dynavin's 8" 1024x600 panel reports
 * 320 dpi (density 2.0), which squeezes the app into ~512x300 dp and makes every number overflow.
 * On wide screens that report less room than this, use a lower density so the design fits.
 */
private const val DESIGN_W_DP = 820f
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
        DashMaterial(content)
    }
}

@Composable
private fun DashMaterial(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = DashColors.Accent,
            onPrimary = Color.Black,
            secondary = DashColors.Info,
            background = DashColors.Bg,
            surface = DashColors.Panel,
            surfaceVariant = DashColors.PanelHi,
            onBackground = DashColors.Text,
            onSurface = DashColors.Text,
            onSurfaceVariant = DashColors.Dim,
            error = DashColors.Bad,
        ),
    ) {
        // The app draws on plain backgrounds, not Surfaces, so Text would otherwise default to black.
        CompositionLocalProvider(LocalContentColor provides DashColors.Text, content = content)
    }
}
