package com.mustangdash.obd.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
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
        // Text sized from the dial itself so it always sits inside the arc, whatever the screen.
        BoxWithConstraints(Modifier.fillMaxSize(0.62f), contentAlignment = Alignment.Center) {
            val inner = minOf(maxWidth, maxHeight)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AutoSizeText(speedText, Modifier.width(inner).height(inner * 0.46f), sample = "888",
                    maxSize = 200.sp, fontWeight = FontWeight.Bold, color = DashColors.Text)
                AutoSizeText(speedUnit, Modifier.width(inner * 0.5f).height(inner * 0.11f), maxSize = 40.sp,
                    fontFamily = FontFamily.Default, color = DashColors.Dim)
                Spacer(Modifier.height(inner * 0.04f))
                AutoSizeText(rpm?.let { "%,.0f".format(it) } ?: "----", Modifier.width(inner * 0.8f).height(inner * 0.2f),
                    sample = "8,888", maxSize = 90.sp, fontWeight = FontWeight.SemiBold,
                    color = if (shift) DashColors.Bad else DashColors.Accent)
                AutoSizeText("RPM", Modifier.width(inner * 0.3f).height(inner * 0.09f), maxSize = 30.sp,
                    fontFamily = FontFamily.Default, color = DashColors.Dim)
            }
        }
    }
}

/**
 * Single-line text that picks the largest font size (up to [maxSize]) at which [sample] (or [text],
 * whichever is wider) fits the available width and height. Using a fixed [sample] like "888" keeps the
 * size steady while the digits change.
 */
@Composable
fun AutoSizeText(
    text: String,
    modifier: Modifier = Modifier,
    sample: String = text,
    maxSize: TextUnit = 64.sp,
    minSize: TextUnit = 8.sp,
    color: Color = DashColors.Text,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily = FontFamily.Monospace,
    align: Alignment = Alignment.Center,
) {
    BoxWithConstraints(modifier, contentAlignment = align) {
        val measurer = rememberTextMeasurer()
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val probe = if (sample.length >= text.length) sample else text
        val size = remember(probe, maxW, maxH, maxSize, fontWeight, fontFamily) {
            var lo = minSize.value
            var hi = maxSize.value
            fun fits(s: Float): Boolean {
                val r = measurer.measure(
                    probe,
                    TextStyle(fontSize = s.sp, lineHeight = s.sp, fontWeight = fontWeight, fontFamily = fontFamily),
                    maxLines = 1, softWrap = false,
                )
                return (maxW == Constraints.Infinity || r.size.width <= maxW) &&
                    (maxH == Constraints.Infinity || r.size.height <= maxH)
            }
            if (fits(hi)) hi else {
                repeat(10) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
                lo
            }
        }
        Text(text, fontSize = size.sp, lineHeight = size.sp, fontWeight = fontWeight, fontFamily = fontFamily,
            color = color, maxLines = 1, softWrap = false)
    }
}

/** Compact tile: label, big number, unit, and a thin bar showing where the value sits in range. */
@Composable
fun StatTile(metric: Metric?, rawValue: Double?, modifier: Modifier = Modifier, labelOverride: String? = null) {
    val shown = rawValue?.let { metric?.convert?.invoke(it) }
    val level = rawValue?.let { metric?.level?.invoke(it) } ?: 0
    val frac = if (shown != null && metric != null && metric.max > metric.min)
        ((shown - metric.min) / (metric.max - metric.min)).toFloat().coerceIn(0f, 1f) else 0f
    // Widest value this tile can show (e.g. "-88.8"), so the number size doesn't jump around.
    val sample = metric?.let {
        listOf(Units.format(it.min, it.decimals), Units.format(it.max, it.decimals))
            .maxBy { s -> s.length }.replace(Regex("[0-9]"), "8")
    } ?: "88"
    Column(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(DashColors.Panel)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(labelOverride ?: metric?.label ?: "—", fontSize = 13.sp, color = DashColors.Dim, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AutoSizeText(
                if (shown != null && metric != null) Units.format(shown, metric.decimals) else "--",
                Modifier.weight(1f).fillMaxHeight(), sample = sample, maxSize = 52.sp,
                fontWeight = FontWeight.Bold, color = levelColor(level), align = Alignment.CenterStart,
            )
            if (!metric?.unit.isNullOrEmpty()) {
                Text(metric!!.unit, fontSize = 13.sp, color = DashColors.Dim, maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp).align(Alignment.Bottom).padding(bottom = 4.dp))
            }
        }
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(DashColors.Track)
        ) {
            Box(
                Modifier.fillMaxWidth(frac).height(4.dp).clip(RoundedCornerShape(2.dp))
                    .background(levelColor(level, DashColors.Accent))
            )
        }
    }
}
