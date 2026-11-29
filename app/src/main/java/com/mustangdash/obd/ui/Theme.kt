package com.mustangdash.obd.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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

@Composable
fun DashTheme(content: @Composable () -> Unit) {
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
        content = content,
    )
}
