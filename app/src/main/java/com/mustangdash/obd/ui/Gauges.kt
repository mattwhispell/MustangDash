package com.mustangdash.obd.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

fun levelColor(level: Int, normal: Color = DashColors.Text) = when (level) {
    2 -> DashColors.Bad
    1 -> DashColors.Warn
    else -> normal
}

/**
 * Big tachometer: 270° arc with tick marks every 1000 rpm, redline zone, and the speed in the
 * middle (the two numbers a driver actually glances at).
 */
@Composable
fun Tachometer(
    rpm: Double?,
    speedText: String,
    speedUnit: String,
    modifier: Modifier = Modifier,
    maxRpm: Double = 7500.0,
    redline: Double = 6500.0,   // 3.7L Cyclone fuel cut is ~7000
) {
    val frac by animateFloatAsState(
        targetValue = ((rpm ?: 0.0) / maxRpm).toFloat().coerceIn(0f, 1f),
        animationSpec = tween(180),
        label = "rpm",
    )
    val shift = (rpm ?: 0.0) >= redline
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val stroke = size.minDimension * 0.07f
            val inset = stroke / 2 + size.minDimension * 0.06f
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val tl = Offset(inset, inset)
            val start = 135f
            val sweep = 270f
            drawArc(DashColors.Track, start, sweep, false, tl, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            val redFrac = (redline / maxRpm).toFloat()
            drawArc(DashColors.Bad.copy(alpha = 0.35f), start + sweep * redFrac, sweep * (1 - redFrac), false, tl, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Butt))
            drawArc(if (shift) DashColors.Bad else DashColors.Accent, start, sweep * frac, false, tl, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))

            // ticks
            val c = Offset(size.width / 2, size.height / 2)
            val rOuter = arcSize.width / 2 - stroke * 0.9f
            val steps = (maxRpm / 1000).toInt()
            for (i in 0..steps) {
                val a = Math.toRadians((start + sweep * (i * 1000 / maxRpm)).toDouble())
                val p1 = Offset(c.x + (rOuter * cos(a)).toFloat(), c.y + (rOuter * sin(a)).toFloat())
                val p2 = Offset(c.x + ((rOuter - stroke * 0.8f) * cos(a)).toFloat(), c.y + ((rOuter - stroke * 0.8f) * sin(a)).toFloat())
                drawLine(DashColors.Dim, p1, p2, strokeWidth = 3f)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(speedText, fontSize = 96.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                color = DashColors.Text, lineHeight = 96.sp)
            Text(speedUnit, fontSize = 20.sp, color = DashColors.Dim)
            Spacer(Modifier.height(12.dp))
            Text(rpm?.let { "%,.0f".format(it) } ?: "----", fontSize = 34.sp, fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold, color = if (shift) DashColors.Bad else DashColors.Accent)
            Text("RPM", fontSize = 14.sp, color = DashColors.Dim)
        }
    }
}

/** Compact tile: label, big number, unit, and a thin bar showing where the value sits in range. */
@Composable
fun StatTile(metric: Metric?, rawValue: Double?, modifier: Modifier = Modifier, labelOverride: String? = null) {
    val shown = rawValue?.let { metric?.convert?.invoke(it) }
    val level = rawValue?.let { metric?.level?.invoke(it) } ?: 0
    val frac = if (shown != null && metric != null && metric.max > metric.min)
        ((shown - metric.min) / (metric.max - metric.min)).toFloat().coerceIn(0f, 1f) else 0f
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(DashColors.Panel)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(labelOverride ?: metric?.label ?: "—", fontSize = 14.sp, color = DashColors.Dim, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (shown != null && metric != null) Units.format(shown, metric.decimals) else "--",
                fontSize = 38.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                color = levelColor(level), maxLines = 1,
            )
            Spacer(Modifier.padding(start = 6.dp))
            Text(metric?.unit ?: "", fontSize = 16.sp, color = DashColors.Dim, modifier = Modifier.padding(bottom = 6.dp))
        }
        Box(
            Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(DashColors.Track)
        ) {
            Box(
                Modifier.fillMaxWidth(frac).height(5.dp).clip(RoundedCornerShape(3.dp))
                    .background(levelColor(level, DashColors.Accent))
            )
        }
    }
}
