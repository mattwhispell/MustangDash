package com.mustangdash.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val CardShape = RoundedCornerShape(10.dp)

/** Dark panel with a hairline border and an optional small caps title. */
@Composable
fun DashCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: String? = null,
    padding: Int = 12,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.clip(CardShape).background(DashColors.PanelBrush).border(1.dp, DashColors.Border, CardShape)
            .padding(horizontal = padding.dp, vertical = (padding * 0.8f).dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(12.dp).background(DashColors.Accent))
                Spacer(Modifier.width(6.dp))
                Caps(title, Modifier.weight(1f))
                if (trailing != null) Text(trailing, fontSize = 11.sp, color = DashColors.Faint, maxLines = 1)
            }
        }
        content()
    }
}

/** Small letter-spaced caps label. */
@Composable
fun Caps(text: String, modifier: Modifier = Modifier, color: Color = DashColors.Dim, size: Int = 12) {
    Text(text.uppercase(), modifier, fontSize = size.sp, letterSpacing = (size * 0.12f).sp, color = color,
        fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * A value tile: caps label, big number (auto-sized to the tile), unit, and a bar for where the value
 * sits in its range.
 */
@Composable
fun ValueTile(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    frac: Float? = null,
    level: Int = 0,
    sample: String = "888.8",
) {
    Column(
        modifier.clip(CardShape).background(DashColors.PanelBrush).border(1.dp, DashColors.Border, CardShape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Caps(label)
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AutoSizeText(value, Modifier.weight(1f).fillMaxHeight(), sample = sample, maxSize = 54.sp,
                fontWeight = FontWeight.Bold, color = levelColor(level), align = Alignment.CenterStart)
            if (unit.isNotEmpty()) {
                Text(unit, fontSize = 13.sp, color = DashColors.Dim, maxLines = 1, fontFamily = DashFonts.Condensed,
                    modifier = Modifier.align(Alignment.Bottom).padding(start = 4.dp, bottom = 4.dp))
            }
        }
        if (frac != null) LevelBar(frac, level)
    }
}

/** Thin bar, red fill (amber/pink when [level] is warn/bad). */
@Composable
fun LevelBar(frac: Float, level: Int = 0, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(5.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(DashColors.Track, cornerRadius = r)
        val w = size.width * frac.coerceIn(0f, 1f)
        if (w > 0.5f) {
            val col = levelColor(level, DashColors.Accent)
            drawRoundRect(Brush.horizontalGradient(listOf(col.copy(alpha = 0.55f), col), endX = w), size = Size(w, size.height), cornerRadius = r)
        }
    }
}

/** One line of a list: label, bar, value + unit. */
@Composable
fun MeterRow(label: String, value: String, unit: String, frac: Float?, level: Int = 0, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = DashColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.5f))
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) { if (frac != null) LevelBar(frac, level) }
        AutoSizeText(value, Modifier.width(64.dp).fillMaxHeight(), sample = "8888.8", maxSize = 20.sp,
            fontWeight = FontWeight.Bold, color = levelColor(level), align = Alignment.CenterEnd)
        Text(unit, fontSize = 12.sp, color = DashColors.Faint, maxLines = 1, fontFamily = DashFonts.Condensed,
            modifier = Modifier.width(40.dp).padding(start = 4.dp))
    }
}

/** Centered bar for values around zero (fuel trims): fills left for negative, right for positive. */
@Composable
fun CenterBarRow(label: String, value: Double?, range: Double, unit: String, level: Int = 0) {
    Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = DashColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.5f))
        Canvas(Modifier.weight(1f).height(10.dp).padding(horizontal = 8.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(DashColors.Track, cornerRadius = r)
            val mid = size.width / 2
            drawLine(DashColors.Faint, Offset(mid, -2f), Offset(mid, size.height + 2f), 2f)
            if (value != null) {
                val w = (value / range).toFloat().coerceIn(-1f, 1f) * mid
                val col = levelColor(level, DashColors.Accent)
                drawRoundRect(col, topLeft = Offset(if (w < 0) mid + w else mid, 0f), size = Size(kotlin.math.abs(w), size.height), cornerRadius = r)
            }
        }
        AutoSizeText(value?.let { "%+.1f".format(it) } ?: "--", Modifier.width(64.dp).fillMaxHeight(), sample = "+88.8",
            maxSize = 20.sp, fontWeight = FontWeight.Bold, color = levelColor(level), align = Alignment.CenterEnd)
        Text(unit, fontSize = 12.sp, color = DashColors.Faint, modifier = Modifier.width(40.dp).padding(start = 4.dp))
    }
}

/** Big number with a caps label above it; for timers and stats. */
@Composable
fun StatBlock(label: String, value: String, unit: String, modifier: Modifier = Modifier, sample: String = "88.88", highlight: Boolean = false) {
    Column(modifier) {
        if (label.isNotEmpty()) Caps(label, size = 11)
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            AutoSizeText(value, Modifier.weight(1f).fillMaxHeight(), sample = sample, maxSize = 44.sp, fontWeight = FontWeight.Bold,
                color = if (highlight) DashColors.AccentGlow else DashColors.Text, align = Alignment.BottomStart)
            if (unit.isNotEmpty()) Text(unit, fontSize = 12.sp, color = DashColors.Dim, fontFamily = DashFonts.Condensed, maxLines = 1,
                modifier = Modifier.padding(start = 3.dp, bottom = 3.dp))
        }
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = DashColors.Dim, fontSize = 16.sp)
    }
}

/** Simple line icons for the side rail, drawn so they match the theme. */
enum class NavIcon { DRIVE, PERF, ENGINE, TRIP, CAR, CODES, CARPLAY, SETTINGS, TOOLS }

@Composable
fun NavGlyph(icon: NavIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = s * 0.09f
        val st = Stroke(w, cap = StrokeCap.Round)
        val c = center
        when (icon) {
            NavIcon.DRIVE -> {
                drawArc(color, 140f, 260f, false, Offset(c.x - s * 0.42f, c.y - s * 0.38f), Size(s * 0.84f, s * 0.84f), style = st)
                drawLine(color, Offset(c.x, c.y + s * 0.04f), Offset(c.x + s * 0.26f, c.y - s * 0.2f), w, StrokeCap.Round)
                drawCircle(color, s * 0.07f, Offset(c.x, c.y + s * 0.04f))
            }
            NavIcon.PERF -> {
                drawCircle(color, s * 0.42f, c, style = Stroke(w * 0.8f))
                drawCircle(color, s * 0.2f, c, style = Stroke(w * 0.6f))
                drawCircle(color, s * 0.1f, Offset(c.x + s * 0.17f, c.y - s * 0.17f))
            }
            NavIcon.ENGINE -> {
                // thermometer
                drawLine(color, Offset(c.x, c.y - s * 0.4f), Offset(c.x, c.y + s * 0.15f), w * 1.6f, StrokeCap.Round)
                drawCircle(color, s * 0.15f, Offset(c.x, c.y + s * 0.28f))
                for (i in 0..2) drawLine(color, Offset(c.x + s * 0.14f, c.y - s * (0.3f - i * 0.15f)),
                    Offset(c.x + s * 0.3f, c.y - s * (0.3f - i * 0.15f)), w * 0.7f, StrokeCap.Round)
            }
            NavIcon.TRIP -> {
                val p = Path().apply {
                    moveTo(c.x - s * 0.38f, c.y + s * 0.38f); cubicTo(c.x - s * 0.1f, c.y, c.x + s * 0.3f, c.y + s * 0.2f, c.x + s * 0.05f, c.y - s * 0.12f)
                    cubicTo(c.x - s * 0.1f, c.y - s * 0.3f, c.x + s * 0.2f, c.y - s * 0.42f, c.x + s * 0.38f, c.y - s * 0.38f)
                }
                drawPath(p, color, style = st)
                drawCircle(color, s * 0.07f, Offset(c.x - s * 0.38f, c.y + s * 0.38f))
            }
            NavIcon.CAR -> {
                val p = Path().apply {
                    moveTo(c.x - s * 0.44f, c.y + s * 0.14f); lineTo(c.x - s * 0.44f, c.y - s * 0.02f)
                    lineTo(c.x - s * 0.28f, c.y - s * 0.08f); lineTo(c.x - s * 0.12f, c.y - s * 0.28f)
                    lineTo(c.x + s * 0.2f, c.y - s * 0.28f); lineTo(c.x + s * 0.34f, c.y - s * 0.06f)
                    lineTo(c.x + s * 0.44f, c.y - s * 0.02f); lineTo(c.x + s * 0.44f, c.y + s * 0.14f); close()
                }
                drawPath(p, color, style = Stroke(w * 0.8f))
                drawCircle(color, s * 0.09f, Offset(c.x - s * 0.24f, c.y + s * 0.18f))
                drawCircle(color, s * 0.09f, Offset(c.x + s * 0.24f, c.y + s * 0.18f))
            }
            NavIcon.CODES -> {
                val p = Path().apply { moveTo(c.x, c.y - s * 0.4f); lineTo(c.x + s * 0.44f, c.y + s * 0.36f); lineTo(c.x - s * 0.44f, c.y + s * 0.36f); close() }
                drawPath(p, color, style = Stroke(w * 0.8f))
                drawLine(color, Offset(c.x, c.y - s * 0.12f), Offset(c.x, c.y + s * 0.12f), w, StrokeCap.Round)
                drawCircle(color, w * 0.6f, Offset(c.x, c.y + s * 0.24f))
            }
            NavIcon.CARPLAY -> {
                drawRoundRect(color, Offset(c.x - s * 0.42f, c.y - s * 0.34f), Size(s * 0.84f, s * 0.68f), CornerRadius(s * 0.14f), style = Stroke(w * 0.8f))
                val p = Path().apply { moveTo(c.x - s * 0.1f, c.y - s * 0.16f); lineTo(c.x + s * 0.18f, c.y); lineTo(c.x - s * 0.1f, c.y + s * 0.16f); close() }
                drawPath(p, color)
            }
            NavIcon.SETTINGS -> {
                for (i in 0..2) {
                    val y = c.y - s * 0.3f + i * s * 0.3f
                    drawLine(color, Offset(c.x - s * 0.4f, y), Offset(c.x + s * 0.4f, y), w * 0.7f, StrokeCap.Round)
                    val kx = c.x + s * (if (i == 1) -0.15f else 0.15f)
                    drawCircle(Color.Black, s * 0.09f, Offset(kx, y)); drawCircle(color, s * 0.09f, Offset(kx, y), style = Stroke(w * 0.7f))
                }
            }
            NavIcon.TOOLS -> {
                drawRoundRect(color, Offset(c.x - s * 0.42f, c.y - s * 0.32f), Size(s * 0.84f, s * 0.64f), CornerRadius(s * 0.08f), style = Stroke(w * 0.7f))
                drawLine(color, Offset(c.x - s * 0.26f, c.y - s * 0.12f), Offset(c.x - s * 0.1f, c.y), w * 0.7f, StrokeCap.Round)
                drawLine(color, Offset(c.x - s * 0.1f, c.y), Offset(c.x - s * 0.26f, c.y + s * 0.12f), w * 0.7f, StrokeCap.Round)
                drawLine(color, Offset(c.x, c.y + s * 0.14f), Offset(c.x + s * 0.24f, c.y + s * 0.14f), w * 0.7f, StrokeCap.Round)
            }
        }
    }
}
