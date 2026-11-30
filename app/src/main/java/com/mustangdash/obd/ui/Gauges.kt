package com.mustangdash.obd.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.motion.MotionState
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

fun levelColor(level: Int, normal: Color = DashColors.Text) = when (level) {
    2 -> DashColors.Bad
    1 -> DashColors.Warn
    else -> normal
}

private const val ARC_START = 135f
private const val ARC_SWEEP = 270f

/**
 * Main tachometer: 270° dial with numbered 1000-rpm marks, red zone, a glowing red sweep, and the
 * speed (big) and rpm in the middle.
 */
@Composable
fun Tachometer(
    rpm: Double?,
    speedText: String,
    speedUnit: String,
    modifier: Modifier = Modifier,
    maxRpm: Double = 7500.0,
    redline: Double = 6500.0,   // 3.7L Cyclone fuel cut is ~7000
    /** Shown in a badge in the open bottom of the dial ("3", "R", "–"); null hides it. */
    gear: String? = null,
    /** Shift light: five lamps light up over the last 800 rpm before this, then everything flashes. Null = off. */
    shiftRpm: Double? = null,
) {
    val frac by animateFloatAsState(((rpm ?: 0.0) / maxRpm).toFloat().coerceIn(0f, 1f), tween(160), label = "rpm")
    val shift = (rpm ?: 0.0) >= (shiftRpm ?: redline)
    val flash by rememberInfiniteTransition(label = "shift").animateFloat(
        0f, 1f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "flash")
    val measurer = rememberTextMeasurer()
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            val stroke = d * 0.045f
            val r = d / 2 - stroke * 1.6f
            val c = center
            val tl = Offset(c.x - r, c.y - r)
            val arc = Size(r * 2, r * 2)

            // Bezel rings
            drawCircle(DashColors.Border, d / 2 - 1f, c, style = Stroke(2f))
            drawCircle(Color(0xFF0B0809), d / 2 - stroke * 0.6f, c)
            drawArc(DashColors.Track, ARC_START, ARC_SWEEP, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Butt))
            val redFrac = (redline / maxRpm).toFloat()
            drawArc(DashColors.AccentDeep, ARC_START + ARC_SWEEP * redFrac, ARC_SWEEP * (1 - redFrac), false, tl, arc,
                style = Stroke(stroke, cap = StrokeCap.Butt))

            // Sweep with a soft glow under it
            val sweep = ARC_SWEEP * frac
            val col = if (shift) DashColors.AccentGlow else DashColors.Accent
            drawArc(col.copy(alpha = 0.18f), ARC_START, sweep, false, tl, arc, style = Stroke(stroke * 2.4f, cap = StrokeCap.Butt))
            drawArc(
                Brush.sweepGradient(
                    0f to DashColors.AccentDeep, 0.375f to DashColors.AccentDeep, 0.6f to DashColors.Accent,
                    0.9f to DashColors.AccentGlow, 1f to DashColors.AccentDeep, center = c,
                ),
                ARC_START, sweep, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Butt),
            )

            // Ticks: minor every 500, major + number every 1000
            val steps = (maxRpm / 500).toInt()
            for (i in 0..steps) {
                val f = (i * 500 / maxRpm).toFloat()
                val a = Math.toRadians((ARC_START + ARC_SWEEP * f).toDouble())
                val major = i % 2 == 0
                val r1 = r - stroke * 0.9f
                val r2 = r1 - if (major) stroke * 0.9f else stroke * 0.45f
                val lit = f <= frac
                drawLine(
                    if (i * 500 >= redline) DashColors.Accent else if (lit) DashColors.Text else DashColors.Faint,
                    Offset(c.x + r1 * cos(a).toFloat(), c.y + r1 * sin(a).toFloat()),
                    Offset(c.x + r2 * cos(a).toFloat(), c.y + r2 * sin(a).toFloat()),
                    strokeWidth = if (major) d * 0.008f else d * 0.004f,
                )
                if (major) {
                    val label = (i / 2).toString()
                    val tr = r2 - stroke * 0.95f
                    val res = measurer.measure(label, TextStyle(fontSize = (d * 0.042f).toSp(), fontFamily = DashFonts.Condensed,
                        fontWeight = FontWeight.Bold, color = if (i * 500 >= redline) DashColors.Accent else DashColors.Dim))
                    drawText(res, topLeft = Offset(c.x + tr * cos(a).toFloat() - res.size.width / 2f,
                        c.y + tr * sin(a).toFloat() - res.size.height / 2f))
                }
            }
            // Shift light: lamps across the top of the face, inside the numbers.
            if (shiftRpm != null) {
                val v = rpm ?: 0.0
                val lampR = d * 0.013f
                val gapX = d * 0.038f
                for (i in 0 until 5) {
                    val at = shiftRpm - 800 + i * 200
                    val on = v >= at
                    val color = when {
                        shift -> if (flash > 0.5f) Color.White else DashColors.AccentGlow
                        !on -> DashColors.Track
                        i < 3 -> DashColors.Warn
                        else -> DashColors.AccentGlow
                    }
                    val p = Offset(c.x + (i - 2) * gapX, c.y - r * 0.58f)
                    if (on) drawCircle(color.copy(alpha = 0.25f), lampR * 1.6f, p)
                    drawCircle(color, lampR, p)
                }
                // Past the shift point the whole bezel flashes too.
                if (shift) drawCircle(DashColors.AccentGlow.copy(alpha = 0.35f + 0.5f * flash), d / 2 - 2f, c, style = Stroke(d * 0.012f))
            }
            // Needle tip marker
            val a = Math.toRadians((ARC_START + sweep).toDouble())
            drawCircle(Color.White, stroke * 0.32f, Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat()))
        }
        // Center readouts, sized from the dial so they always sit inside it.
        BoxWithConstraints(Modifier.fillMaxSize(0.56f), contentAlignment = Alignment.Center) {
            val inner = min(maxWidth.value, maxHeight.value)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                AutoSizeText(speedText, Modifier.width((inner).dp()).height((inner * 0.5f).dp()), sample = "888",
                    maxSize = 220.sp, fontWeight = FontWeight.Bold, color = DashColors.Text)
                AutoSizeText(speedUnit, Modifier.width((inner * 0.4f).dp()).height((inner * 0.1f).dp()), maxSize = 40.sp,
                    color = DashColors.Dim, letterSpacing = 0.15f)
                Spacer(Modifier.height((inner * 0.05f).dp()))
                AutoSizeText(rpm?.let { "%,.0f".format(it) } ?: "----", Modifier.width((inner * 0.6f).dp()).height((inner * 0.17f).dp()),
                    sample = "8,888", maxSize = 90.sp, fontWeight = FontWeight.Bold,
                    color = if (shift) DashColors.AccentGlow else DashColors.Accent)
                AutoSizeText("RPM", Modifier.width((inner * 0.22f).dp()).height((inner * 0.075f).dp()), maxSize = 30.sp,
                    color = DashColors.Dim, letterSpacing = 0.2f)
            }
        }
        if (gear != null) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val d = minOf(maxWidth.value, maxHeight.value)
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = (d * 0.055f).dp()).width((d * 0.16f).dp())
                        .height((d * 0.15f).dp()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AutoSizeText("GEAR", Modifier.fillMaxWidth(0.8f).weight(0.28f), maxSize = 20.sp, color = DashColors.Dim, letterSpacing = 0.15f)
                    AutoSizeText(gear, Modifier.fillMaxWidth().weight(0.72f), sample = "8", maxSize = 80.sp, fontWeight = FontWeight.Bold,
                        color = if (gear == "R") DashColors.Warn else DashColors.Text)
                }
            }
        }
    }
}

private fun Float.dp() = androidx.compose.ui.unit.Dp(this)

/**
 * Small 240° arc gauge (power, torque, load) with the value and unit in the middle.
 */
@Composable
fun ArcGauge(
    label: String,
    valueText: String,
    unit: String,
    frac: Float,
    modifier: Modifier = Modifier,
    sample: String = "888",
    color: Color = DashColors.Accent,
    /** Optional second line under the unit (e.g. torque under power). */
    sub: String? = null,
) {
    val f by animateFloatAsState(frac.coerceIn(0f, 1f), tween(200), label = "arc")
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            val stroke = d * 0.07f
            val r = d / 2 - stroke
            val tl = Offset(center.x - r, center.y - r)
            val arc = Size(r * 2, r * 2)
            drawArc(DashColors.Track, 150f, 240f, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            if (f > 0.001f) {
                drawArc(color.copy(alpha = 0.2f), 150f, 240f * f, false, tl, arc, style = Stroke(stroke * 2f, cap = StrokeCap.Round))
                drawArc(color, 150f, 240f * f, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize(0.66f), contentAlignment = Alignment.Center) {
            val inner = min(maxWidth.value, maxHeight.value)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AutoSizeText(label.uppercase(), Modifier.width((inner * 0.9f).dp()).height((inner * 0.15f).dp()),
                    maxSize = 30.sp, color = DashColors.Dim, letterSpacing = 0.1f)
                AutoSizeText(valueText, Modifier.width((inner * 0.95f).dp()).height((inner * 0.42f).dp()), sample = sample,
                    maxSize = 120.sp, fontWeight = FontWeight.Bold)
                AutoSizeText(unit, Modifier.width((inner * 0.6f).dp()).height((inner * 0.14f).dp()), maxSize = 30.sp,
                    color = DashColors.Dim)
                if (sub != null) AutoSizeText(sub, Modifier.width((inner * 0.8f).dp()).height((inner * 0.16f).dp()), maxSize = 40.sp,
                    fontWeight = FontWeight.Bold, color = DashColors.AccentGlow)
            }
        }
    }
}

/**
 * G-meter: rings at 0.25 g steps up to [range], the current point with a fading trail. The dot
 * shows the force you feel: braking pushes it up, accelerating down, a right turn to the left.
 */
@Composable
fun GMeter(m: MotionState, modifier: Modifier = Modifier, range: Float = 1.0f) {
    val measurer = rememberTextMeasurer()
    val labelStyle = remember { TextStyle(fontFamily = DashFonts.Condensed, color = DashColors.Faint) }
    Box(modifier.aspectRatio(1f)) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            val r = d / 2 - d * 0.04f
            val c = center
            drawCircle(Color(0xFF0B0809), r, c)
            for (i in 1..4) {
                drawCircle(if (i == 4) DashColors.Border else DashColors.Track, r * i / 4, c, style = Stroke(if (i == 4) 3f else 1.5f))
            }
            drawLine(DashColors.Track, Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1.5f)
            drawLine(DashColors.Track, Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1.5f)
            val fs = (d * 0.035f).toSp()
            for ((text, pos) in listOf("BRAKE" to Offset(c.x, c.y - r * 0.9f), "ACCEL" to Offset(c.x, c.y + r * 0.9f))) {
                val res = measurer.measure(text, labelStyle.copy(fontSize = fs, letterSpacing = (fs.value * 0.15f).sp))
                drawText(res, topLeft = Offset(pos.x - res.size.width / 2f, pos.y - res.size.height / 2f))
            }
            for ((i, text) in listOf(".25", ".50", ".75", "1.0").withIndex()) {
                val res = measurer.measure(text, labelStyle.copy(fontSize = fs * 0.85f))
                drawText(res, topLeft = Offset(c.x + r * (i + 1) / 4 * 0.707f + 3f, c.y - r * (i + 1) / 4 * 0.707f - res.size.height))
            }
            fun pt(lat: Float, long: Float) = Offset(
                c.x - (lat / range).coerceIn(-1.05f, 1.05f) * r,
                c.y + (long / range).coerceIn(-1.05f, 1.05f) * r,
            )
            val trail = m.trail
            trail.forEachIndexed { i, (lat, long) ->
                val a = (i + 1f) / trail.size
                drawCircle(DashColors.Accent.copy(alpha = 0.35f * a), d * 0.012f + d * 0.01f * a, pt(lat, long))
            }
            val p = pt(m.latG.toFloat(), m.longG.toFloat())
            drawCircle(DashColors.AccentGlow.copy(alpha = 0.25f), d * 0.06f, p)
            drawCircle(DashColors.AccentGlow, d * 0.032f, p)
            drawCircle(Color.White, d * 0.012f, p)
        }
    }
}

/** Compass rose ring for the heading (GPS), drawn with [DrawScope] for the Vehicle page. */
@Composable
fun Compass(headingDeg: Float?, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            val r = d / 2 - d * 0.05f
            val c = center
            drawCircle(DashColors.Track, r, c, style = Stroke(d * 0.03f))
            val h = headingDeg ?: 0f
            // Letters stay upright; only their positions turn with the heading.
            for ((i, n) in listOf("N", "E", "S", "W").withIndex()) {
                val a = Math.toRadians((i * 90 - 90 - h).toDouble())
                val res = measurer.measure(n, TextStyle(fontSize = (d * 0.09f).toSp(), fontFamily = DashFonts.Condensed,
                    fontWeight = FontWeight.Bold, color = if (n == "N") DashColors.Accent else DashColors.Dim))
                val rr = r - d * 0.16f
                drawText(res, topLeft = Offset(c.x + rr * cos(a).toFloat() - res.size.width / 2f, c.y + rr * sin(a).toFloat() - res.size.height / 2f))
            }
            rotate(-h, c) {
                for (i in 0 until 36) {
                    val a = Math.toRadians((i * 10 - 90).toDouble())
                    val len = if (i % 9 == 0) d * 0.08f else d * 0.035f
                    drawLine(if (i == 0) DashColors.Accent else DashColors.Faint,
                        Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat()),
                        Offset(c.x + (r - len) * cos(a).toFloat(), c.y + (r - len) * sin(a).toFloat()),
                        strokeWidth = if (i % 9 == 0) 4f else 2f)
                }
            }
            // Fixed pointer at the top = direction of travel
            drawLine(DashColors.AccentGlow, Offset(c.x, c.y - r - d * 0.02f), Offset(c.x, c.y - r + d * 0.1f), strokeWidth = 6f)
        }
        Text(headingDeg?.let { "%.0f°".format(it) } ?: "--", fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold,
            fontSize = 22.sp, color = DashColors.Text)
    }
}

/**
 * Single-line text that picks the largest font size (up to [maxSize]) at which [sample] (or [text],
 * whichever is wider) fits the available width and height. Using a fixed [sample] like "888" keeps the
 * size steady while the digits change. Digits are tabular so values don't jitter.
 */
@Composable
fun AutoSizeText(
    text: String,
    modifier: Modifier = Modifier,
    sample: String = text,
    maxSize: TextUnit = 64.sp,
    minSize: TextUnit = 6.sp,
    color: Color = DashColors.Text,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily = DashFonts.Condensed,
    align: Alignment = Alignment.Center,
    /** Extra spacing between letters, as a fraction of the font size. */
    letterSpacing: Float = 0f,
) {
    BoxWithConstraints(modifier, contentAlignment = align) {
        val measurer = rememberTextMeasurer()
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val probe = if (sample.length >= text.length) sample else text
        fun style(s: Float) = TextStyle(fontSize = s.sp, lineHeight = s.sp, fontWeight = fontWeight, fontFamily = fontFamily,
            letterSpacing = (s * letterSpacing).sp, fontFeatureSettings = "tnum")
        val size = remember(probe, maxW, maxH, maxSize, fontWeight, fontFamily) {
            fun fits(s: Float): Boolean {
                val r = measurer.measure(probe, style(s), maxLines = 1, softWrap = false)
                return (maxW == Constraints.Infinity || r.size.width <= maxW) &&
                    (maxH == Constraints.Infinity || r.size.height <= maxH)
            }
            var lo = minSize.value
            var hi = max(maxSize.value, lo)
            if (fits(hi)) hi else {
                repeat(10) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
                lo
            }
        }
        Text(text, style = style(size), color = color, maxLines = 1, softWrap = false)
    }
}

/** Fraction of [v] between [lo] and [hi], clamped. */
fun frac(v: Double?, lo: Double, hi: Double): Float =
    if (v == null || hi <= lo) 0f else ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
