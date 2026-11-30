package com.mustangdash.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.climate.ClimateControl
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.obd.TireState
import com.mustangdash.obd.obd.ObdManager.Derived
import com.mustangdash.obd.probe.CarBus

/**
 * What the car's body side reports (through the head unit's CAN box), GPS, and the tire panel.
 */
@Composable
fun VehicleScreen() {
    val car by CarBus.state.collectAsState()
    val m by Motion.state.collectAsState()
    val values by ObdManager.values.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val tires by ObdManager.tires.collectAsState()
    val climateStatus by ClimateControl.status.collectAsState()
    fun temp(f: Double?) = f?.let { if (imperial) "%.0f".format(it) else "%.0f".format((it - 32) * 5 / 9) } ?: "--"
    val tUnit = if (imperial) "°F" else "°C"

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // Climate + body status
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DashCard(Modifier.fillMaxWidth().weight(1.9f), title = "Climate",
                trailing = if (car.online) null else "no CAN box data") {
                val c = car.climate
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1.4f).fillMaxHeight()) {
                        Caps("Set", size = 11)
                        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StepButton("−") { ClimateControl.press(ClimateControl.TEMP_DOWN) }
                            AutoSizeText(c?.setText(imperial) ?: "--°", Modifier.weight(1f).fillMaxHeight(), sample = "88°", maxSize = 44.sp,
                                fontWeight = FontWeight.Bold)
                            StepButton("+") { ClimateControl.press(ClimateControl.TEMP_UP) }
                        }
                    }
                    StatBlock("Outside", temp(car.outsideF ?: values["ambient"]?.let { Units.cToF(it) }) + "°", "",
                        Modifier.weight(1f).fillMaxHeight(), sample = "-88°")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StepButton("−") { ClimateControl.press(ClimateControl.FAN_DOWN) }
                    Column(Modifier.weight(1f)) {
                        Caps("Fan", size = 10)
                        FanBars(c?.fan ?: 0, Modifier.fillMaxWidth().height(16.dp))
                    }
                    StepButton("+") { ClimateControl.press(ClimateControl.FAN_UP) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ClimateToggle("A/C", c?.ac == true, Modifier.weight(1f)) { ClimateControl.press(ClimateControl.AC) }
                    ClimateToggle("Recirc", c?.recirc == true, Modifier.weight(1f)) { ClimateControl.press(ClimateControl.RECIRC) }
                    ClimateToggle("Defrost", false, Modifier.weight(1f)) { ClimateControl.press(ClimateControl.FRONT_DEFROST) }
                    ClimateToggle("Rear", c?.rearDefrost == true, Modifier.weight(1f)) { ClimateControl.press(ClimateControl.REAR_DEFROST) }
                }
                if (climateStatus.isNotEmpty()) Text(climateStatus, fontSize = 10.sp, color = DashColors.Faint, maxLines = 1)
            }
            DashCard(Modifier.fillMaxWidth().weight(1f), title = "Body") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Headlights", car.headlights == true)
                    Chip("Reverse", car.reverse == true)
                }
                InfoRow("Last button", car.lastKey ?: "--")
                InfoRow("Battery", (values["ecuvolt"] ?: values[Derived.ADAPTER_V])?.let { "%.1f V".format(it) } ?: "--")
            }
        }
        // Tires
        DashCard(Modifier.weight(0.9f).fillMaxHeight(), title = "Tire pressure",
            trailing = tires.readAt?.let { ago(it) }) {
            TireDiagram(tires, imperial, Modifier.weight(1f).fillMaxWidth())
            Text(if (tires.status == "OK") "Rear left/right may be swapped (not confirmed yet)." else tires.status,
                fontSize = 11.sp, color = DashColors.Faint, maxLines = 2)
            OutlinedButton(onClick = { ObdManager.refreshTires() }, enabled = !tires.reading,
                modifier = Modifier.fillMaxWidth().height(34.dp)) {
                Text(if (tires.reading) "Reading…" else "Refresh", fontSize = 13.sp)
            }
        }
        // GPS
        DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Navigation",
            trailing = if (m.gpsFix) "${m.satellites ?: "?"} sats" else "no GPS fix") {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Compass(m.headingDeg, Modifier.size(minOf(maxWidth, maxHeight)))
            }
            val gpsSpeed = m.gpsSpeedKmh?.let { Units.speed(it, imperial) }
            val obdSpeed = values["speed"]?.let { Units.speed(it, imperial) }
            InfoRow("GPS speed", gpsSpeed?.let { "%.0f %s".format(it, if (imperial) "mph" else "km/h") } ?: "--")
            InfoRow("Altitude", m.altitudeM?.let { if (imperial) "%,.0f ft".format(it * 3.28084) else "%,.0f m".format(it) } ?: "--")
            // Speedometer check: the OBD speed is what the dash shows (more or less); GPS is the truth.
            val err = if (gpsSpeed != null && obdSpeed != null && gpsSpeed > 15) (obdSpeed - gpsSpeed) / gpsSpeed * 100 else null
            InfoRow("Speedo error", err?.let { "%+.1f%%".format(it) } ?: if (obdSpeed == null || gpsSpeed == null) "--" else "drive above 15")
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = DashColors.Dim, modifier = Modifier.weight(1f), maxLines = 1)
        Text(value, fontSize = 15.sp, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun StepButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.size(38.dp).clip(CardShape).background(DashColors.PanelHi).border(1.dp, DashColors.Border, CardShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = DashColors.Text) }
}

@Composable
private fun ClimateToggle(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp).clip(CardShape).background(if (on) DashColors.AccentDeep else DashColors.PanelHi)
            .border(1.dp, if (on) DashColors.Accent else DashColors.Border, CardShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Caps(text, color = if (on) DashColors.Text else DashColors.Dim, size = 11) }
}

@Composable
private fun Chip(text: String, on: Boolean) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.clip(shape).background(if (on) DashColors.AccentDeep else DashColors.Panel)
            .border(1.dp, if (on) DashColors.Accent else DashColors.Border, shape).padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Caps(text, color = if (on) DashColors.Text else DashColors.Faint, size = 11)
    }
}

@Composable
private fun FanBars(level: Int, modifier: Modifier) {
    Canvas(modifier) {
        val n = 7
        val gap = size.width * 0.02f
        val w = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = size.height * (0.35f + 0.65f * (i + 1) / n)
            drawRoundRect(if (i < level) DashColors.Accent else DashColors.Track,
                topLeft = Offset(i * (w + gap), size.height - h), size = Size(w, h), cornerRadius = CornerRadius(3f))
        }
    }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return if (m < 1) "just now" else "$m min ago"
}

/** Top view of the car with the pressure next to each wheel. */
@Composable
private fun TireDiagram(t: TireState, imperial: Boolean, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val h = maxHeight
        val w = minOf(maxWidth, h * 0.75f)
        Box(Modifier.width(w).height(h)) {
            Canvas(Modifier.fillMaxSize()) {
                val bw = size.width * 0.42f
                val bh = size.height * 0.86f
                val left = (size.width - bw) / 2
                val top = (size.height - bh) / 2
                drawRoundRect(DashColors.Border, Offset(left, top), Size(bw, bh), CornerRadius(bw * 0.3f), style = Stroke(4f))
                drawRoundRect(Color(0xFF1A1012), Offset(left + bw * 0.14f, top + bh * 0.3f), Size(bw * 0.72f, bh * 0.38f), CornerRadius(bw * 0.12f))
                val tw = bw * 0.16f
                val th = bh * 0.17f
                for ((x, y) in listOf(left - tw * 0.6f to top + bh * 0.12f, left + bw - tw * 0.4f to top + bh * 0.12f,
                    left - tw * 0.6f to top + bh * 0.71f, left + bw - tw * 0.4f to top + bh * 0.71f)) {
                    drawRoundRect(DashColors.Faint, Offset(x, y), Size(tw, th), CornerRadius(tw * 0.3f))
                }
            }
            // Next to each wheel: wheel centers sit at 24.6% and 75.4% of the height (see the Canvas above).
            val bw = w * 0.26f
            val bh = h * 0.15f
            for ((y, pair) in listOf(h * 0.246f - bh / 2 to (t.lf to t.rf), h * 0.754f - bh / 2 to (t.lr to t.rr))) {
                TireValue(pair.first, imperial, Modifier.width(bw).height(bh).offset(x = 0.dp, y = y))
                TireValue(pair.second, imperial, Modifier.width(bw).height(bh).offset(x = w - bw, y = y))
            }
        }
    }
}

@Composable
private fun TireValue(psi: Double?, imperial: Boolean, modifier: Modifier) {
    // Ford's TPMS light comes on about 25% below the door-placard pressure; warn a bit before that.
    val level = when { psi == null -> 0; psi < 25 -> 2; psi < 29 -> 1; else -> 0 }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AutoSizeText(psi?.let { if (imperial) "%.0f".format(it) else "%.1f".format(it * 0.0689476) } ?: "--",
            Modifier.fillMaxWidth().weight(1f), sample = if (imperial) "88" else "8.8", maxSize = 30.sp, fontWeight = FontWeight.Bold,
            color = if (psi == null) DashColors.Dim else levelColor(level))
        Text(if (imperial) "psi" else "bar", fontSize = 10.sp, color = DashColors.Faint)
    }
}
