package com.mustangdash.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.obd.ObdManager.Derived
import com.mustangdash.obd.probe.CarBus
import com.mustangdash.obd.trip.TripBook
import com.mustangdash.obd.trip.TripLog

/** A tile for one OBD value, with its label, unit, range bar and warning color from [Units.metric]. */
@Composable
fun MetricTile(key: String, values: Map<String, Double>, imperial: Boolean, modifier: Modifier = Modifier, label: String? = null) {
    val m = Units.metric(key, imperial)
    val raw = values[key]
    val shown = raw?.let { m?.convert?.invoke(it) }
    val sample = m?.let {
        listOf(Units.format(it.min, it.decimals), Units.format(it.max, it.decimals)).maxBy { s -> s.length }.replace(Regex("[0-9]"), "8")
    } ?: "88"
    ValueTile(
        label = label ?: m?.short ?: key,
        value = if (shown != null && m != null) Units.format(shown, m.decimals) else "--",
        unit = m?.unit ?: "",
        modifier = modifier,
        frac = if (m != null) frac(shown, m.min, m.max) else null,
        level = raw?.let { m?.level?.invoke(it) } ?: 0,
        sample = sample,
    )
}

// ------------------------------------------------------------------------------ Drive

/** Tiles next to the tach, first six the car reports. */
private val DRIVE_KEYS = listOf(
    "coolant", "ford_tft", "oiltemp", "ecuvolt", Derived.ADAPTER_V, "fuellevel", Derived.ECONOMY, "iat", "throttle", "load",
)

@Composable
fun DriveScreen() {
    val values by ObdManager.values.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val state by ObdManager.state.collectAsState()
    val speed = values["speed"]?.let { Units.speed(it, imperial) }
    val car by CarBus.state.collectAsState()
    val warn by com.mustangdash.obd.warn.Warnings.settings.collectAsState()
    val gear = when {
        state !is ConnState.Live -> null
        car.reverse == true -> "R"
        else -> values[Derived.GEAR]?.toInt()?.toString() ?: "–"
    }
    val keys = DRIVE_KEYS
        .filter { values.containsKey(it) }
        .filterNot { it == Derived.ADAPTER_V && values.containsKey("ecuvolt") }
        .take(6)
        .ifEmpty { listOf("coolant", "ford_tft", "ecuvolt", "fuellevel", Derived.ECONOMY, "iat") }
    // Range to empty in the fuel tile's label, same numbers as the Trip page's Range card.
    val drive by TripLog.drive.collectAsState()
    val fill by TripLog.fill.collectAsState()
    val history by TripLog.history.collectAsState()
    val rangeKm = TripBook.rangeKm(values["fuellevel"], fill, drive, history)
    val fuelLabel = rangeKm?.let { "Fuel · %.0f %s".format(Units.dist(it, imperial), if (imperial) "mi" else "km") }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = 10.dp
        val tach = minOf(maxHeight, maxWidth * 0.6f)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.width(tach).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Tachometer(values["rpm"], speed?.let { "%.0f".format(it) } ?: "--", if (imperial) "MPH" else "KM/H", Modifier.size(tach),
                    gear = gear, shiftRpm = warn.shiftRpm.toDouble().takeIf { warn.shiftLight })
                if (state !is ConnState.Live) {
                    Caps("No live data", Modifier.align(Alignment.BottomCenter), color = DashColors.Faint)
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                keys.chunked(2).forEach { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { k ->
                            MetricTile(k, values, imperial, Modifier.weight(1f).fillMaxHeight(), label = if (k == "fuellevel") fuelLabel else null)
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------ Performance

/** Rough crank horsepower from airflow: about 1.25 hp per g/s of air on a gasoline engine. */
private fun estHp(mafGs: Double?) = mafGs?.let { it * 1.25 }

@Composable
fun PerformanceScreen() {
    val values by ObdManager.values.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val m by Motion.state.collectAsState()
    val rpm = values["rpm"]
    val hp = estHp(values["maf"])
    val tq = if (hp != null && rpm != null && rpm > 900) hp * 5252 / rpm else null
    // While this page is open the adapter streams only what the timers and G-meter need.
    DisposableEffect(Unit) {
        ObdManager.setPerformanceFocus(true)
        onDispose { ObdManager.setPerformanceFocus(false) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = 10.dp
        val meter = minOf(maxHeight - 64.dp, maxWidth * 0.4f)
        val timersW = maxWidth * 0.24f
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            // G-meter with peaks under it
            Column(Modifier.width(meter).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GMeter(m, Modifier.size(meter))
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatBlock("Accel", "%.2f".format(m.peakAccel), "g", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                    StatBlock("Brake", "%.2f".format(m.peakBrake), "g", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                    StatBlock("Lateral", "%.2f".format(m.peakLat), "g", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                }
            }
            // Power and torque
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    ArcGauge("Est. power", hp?.let { "%.0f".format(it) } ?: "--", "hp", frac(hp, 0.0, 320.0),
                        Modifier.size(minOf(maxWidth, maxHeight)),
                        sub = "${tq?.let { "%.0f".format(it) } ?: "--"} lb·ft")
                }
                DashCard(Modifier.fillMaxWidth(), title = "Driver inputs") {
                    MeterRow("Throttle", values["throttle"]?.let { "%.0f".format(it) } ?: "--", "%", frac(values["throttle"], 0.0, 100.0))
                    MeterRow("Load", values["load"]?.let { "%.0f".format(it) } ?: "--", "%", frac(values["load"], 0.0, 100.0))
                    // Only cars that report manifold pressure (not this Mustang's PCM) get a vacuum reading.
                    values[Derived.BOOST]?.let { vac ->
                        val vm = Units.metric(Derived.BOOST, imperial)!!
                        MeterRow("Vacuum", Units.format(vm.convert(vac), vm.decimals), vm.unit, frac(-vac, 0.0, 100.0))
                    }
                    values[Derived.GEAR]?.let { g -> MeterRow("Gear (estimated)", "%.0f".format(g), "", frac(g, 0.0, 6.0)) }
                }
                Text("G: ${m.source}. Power: estimate from airflow.", fontSize = 11.sp, color = DashColors.Faint, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            // Timers
            DashCard(Modifier.width(timersW).fillMaxHeight(), title = "Runs") {
                val t = m.timers
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatBlock("0-30", t.zeroTo30?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                    StatBlock("5-60 roll", t.fiveTo60?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                }
                StatBlock("0-60 mph", t.zeroTo60?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxWidth(), highlight = true)
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatBlock("Best 0-60", t.best0to60?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                    StatBlock("Best 5-60", t.best5to60?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxHeight(), sample = "8.88")
                }
                StatBlock("60-0 mph", t.sixtyTo0?.let { "%.2f".format(it) } ?: "--", "s", Modifier.weight(1f).fillMaxWidth())
                StatBlock("¼ mile", t.quarterEt?.let { "%.2f".format(it) } ?: "--",
                    t.quarterTrapMph?.let { "@%.0f".format(it) } ?: "s", Modifier.weight(1f).fillMaxWidth())
                val hint = when {
                    t.running != null -> t.running
                    t.armed -> "Armed: timing the next launch"
                    t.rollArmed -> "Armed: rolling 5-60"
                    values["speed"] == null -> "Waiting for speed"
                    else -> "Stop fully to arm"
                }
                Text(hint, fontSize = 12.sp, maxLines = 1,
                    color = if (t.armed || t.rollArmed || t.running != null) DashColors.Accent else DashColors.Faint,
                    modifier = Modifier.fillMaxWidth())
                // Best times are saved; a second tap within 4 s clears them too.
                var askBests by remember { mutableStateOf(false) }
                LaunchedEffect(askBests) { if (askBests) { kotlinx.coroutines.delay(4_000); askBests = false } }
                OutlinedButton(onClick = {
                    if (askBests) { Motion.resetBests(); askBests = false } else { Motion.resetPeaks(); askBests = true }
                }, Modifier.fillMaxWidth().height(36.dp)) { Text(if (askBests) "Clear bests too?" else "Reset", fontSize = 13.sp, maxLines = 1) }
            }
        }
    }
}
