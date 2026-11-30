package com.mustangdash.obd.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.obd.ObdManager.Derived
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------ Engine

private data class Section(val title: String, val keys: List<String>)

private val TRIMS = setOf("stft1", "ltft1", "stft2", "ltft2")
private val COUNTERS = setOf("runtime", "warmups", "dist_mil", "dist_clr", "time_clr")

private val SECTIONS = listOf(
    Section("Temperatures", listOf("coolant", "oiltemp", "ford_tft", "iat", "ambient", "cat11", "cat21")),
    Section("Fuel", listOf("fuelsys", "stft1", "ltft1", "stft2", "ltft2", "fuellevel", "fuelpress", "fuelrate", Derived.FUEL_LPH,
        "lambda_cmd", "o2_b1s1", "o2_b2s1", Derived.AFR)),
    Section("Air and ignition", listOf("maf", "map", Derived.BOOST, "baro", "load", "absload", "timing",
        "throttle", "relthrottle", "throttle_b", "throttle_cmd", "pedal_d", "pedal_e")),
    Section("Electrical and sensors", listOf("ecuvolt", Derived.ADAPTER_V, "o2_b1s2", "o2_b2s2", "evap", "evap_press")),
    Section("Counters", listOf("runtime", "warmups", "dist_mil", "dist_clr", "time_clr")),
)

/** Everything the PCM reports, grouped like a service screen instead of one long list. */
@Composable
fun EngineScreen() {
    val values by ObdManager.values.collectAsState()
    val supported by ObdManager.supported.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val available = supported.map { it.key }.toSet() + values.keys
    val shownElsewhere = setOf("rpm", "speed", Derived.ECONOMY)
    val listed = SECTIONS.flatMap { it.keys }.toSet()
    val sections = SECTIONS.map { s -> s.copy(keys = s.keys.filter { it in available }) } +
        Section("Other", available.filter { it !in listed && it !in shownElsewhere }.sorted())
    val nonEmpty = sections.filter { it.keys.isNotEmpty() }

    if (nonEmpty.isEmpty()) {
        Hint("Connect to the car to see every sensor it reports, grouped by system.")
        return
    }
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Fixed(2),
        verticalItemSpacing = 10.dp,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(nonEmpty, key = { it.title }) { s ->
            DashCard(Modifier.fillMaxWidth(), title = s.title) {
                s.keys.forEach { k ->
                    val m = Units.metric(k, imperial)
                    val raw = values[k]
                    val shown = raw?.let { m?.convert?.invoke(it) }
                    val level = raw?.let { m?.level?.invoke(it) } ?: 0
                    val asText = raw?.let { Units.text(k, it) }
                    if (k in TRIMS) {
                        CenterBarRow(m?.short ?: k, raw, 25.0, "%", level)
                    } else if (asText != null) {
                        Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(m?.short ?: k, fontSize = 14.sp, color = DashColors.Dim, modifier = Modifier.weight(1f))
                            Text(asText, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = DashFonts.Condensed)
                        }
                    } else {
                        MeterRow(m?.short ?: k, if (shown != null && m != null) Units.format(shown, m.decimals) else "…",
                            m?.unit ?: "", if (m != null && shown != null && k !in COUNTERS) frac(shown, m.min, m.max) else null, level)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------ Trip

@Composable
fun TripScreen() {
    val trip by ObdManager.trip.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val values by ObdManager.values.collectAsState()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = SystemClock.elapsedRealtime() } }

    val dist = Units.dist(trip.distanceKm, imperial)
    val fuel = if (imperial) trip.fuelL * Units.L_TO_GAL else trip.fuelL
    val avg = when {
        trip.fuelL < 0.01 || trip.distanceKm < 0.1 -> null
        imperial -> dist / fuel
        else -> trip.fuelL / trip.distanceKm * 100
    }
    val avgSpeed = if (trip.movingS > 10) Units.speed(trip.distanceKm / (trip.movingS / 3600), imperial) else null
    val elapsed = (now - trip.startedAt) / 1000
    val econ = Units.metric(Derived.ECONOMY, imperial)
    val inst = values[Derived.ECONOMY]?.let { econ?.convert?.invoke(it) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Headline: average economy, big
        Row(Modifier.fillMaxWidth().weight(1.2f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashCard(Modifier.weight(1.3f).fillMaxHeight(), title = "Average economy") {
                StatBlock("", avg?.let { "%.1f".format(it) } ?: "--", if (imperial) "mpg" else "L/100km",
                    Modifier.weight(1f).fillMaxWidth(), sample = "88.8", highlight = true)
            }
            DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Instant economy") {
                StatBlock("", inst?.let { "%.1f".format(it) } ?: "--", econ?.unit ?: "", Modifier.weight(1f).fillMaxWidth(), sample = "88.8")
                LevelBar(frac(inst, econ?.min ?: 0.0, econ?.max ?: 50.0))
            }
        }
        val cells = listOf(
            Triple("Distance", "%.1f".format(dist), if (imperial) "mi" else "km"),
            Triple("Fuel used", "%.2f".format(fuel), if (imperial) "gal" else "L"),
            Triple("Trip time", "%d:%02d".format(elapsed / 3600, elapsed / 60 % 60), "h:m"),
            Triple("Avg speed", avgSpeed?.let { "%.0f".format(it) } ?: "--", if (imperial) "mph" else "km/h"),
            Triple("Top speed", "%.0f".format(Units.speed(trip.maxSpeedKmh, imperial)), if (imperial) "mph" else "km/h"),
            Triple("Peak RPM", "%,.0f".format(trip.maxRpm), "rpm"),
        )
        cells.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, v, unit) ->
                    DashCard(Modifier.weight(1f).fillMaxHeight()) {
                        StatBlock(label, v, unit, Modifier.weight(1f).fillMaxWidth(), sample = "888.8")
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { ObdManager.resetTrip() }, Modifier.height(36.dp)) { Text("Reset trip", fontSize = 13.sp) }
            Text("Fuel is worked out from the airflow, so economy is an estimate.", fontSize = 11.sp, color = DashColors.Faint)
        }
    }
}

// ------------------------------------------------------------------------------ Codes

@Composable
fun CodesScreen() {
    val diag by ObdManager.diag.collectAsState()
    val state by ObdManager.state.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val live = state is ConnState.Live
    val innova = (state as? ConnState.Live)?.adapter?.startsWith("HT500") == true

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Check engine status banner
            val mil = diag.milOn
            Row(
                Modifier.fillMaxWidth().height(64.dp).clip(CardShape).background(DashColors.PanelBrush)
                    .border(1.dp, if (mil == true) DashColors.Bad else DashColors.Border, CardShape).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(14.dp).background(
                    when (mil) { true -> DashColors.Bad; false -> DashColors.Good; null -> DashColors.Faint }, CircleShape))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(when (mil) { true -> "CHECK ENGINE LIGHT ON"; false -> "Check engine light off"; null -> "Not read yet" },
                        fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = DashFonts.Condensed,
                        color = if (mil == true) DashColors.Bad else DashColors.Text)
                    Text(diag.progress ?: diag.readAt?.let { "Read at $it" } ?: if (live) "Tap Read to check" else "Connect to the car first",
                        fontSize = 12.sp, color = if (diag.progress != null) DashColors.AccentGlow else DashColors.Dim)
                }
                if (diag.loading) CircularProgressIndicator(Modifier.size(26.dp), color = DashColors.Accent, strokeWidth = 3.dp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { ObdManager.readDiagnostics() }, enabled = live && !diag.loading) { Text("Read") }
                OutlinedButton(onClick = { confirmClear = true }, enabled = live && !diag.loading && !innova) { Text("Clear codes") }
            }
            diag.message?.let { Text(it, color = DashColors.Warn, fontSize = 13.sp) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (diag.readAt != null && diag.codes.isEmpty()) {
                    item { DashCard(Modifier.fillMaxWidth()) { Text("No trouble codes in the engine computer", color = DashColors.Good, fontSize = 16.sp) } }
                }
                items(diag.codes, key = { it.code + it.pending }) { c ->
                    DashCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.code, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = DashFonts.Condensed,
                                color = if (c.pending) DashColors.Warn else DashColors.Bad)
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text(c.description, fontSize = 15.sp)
                                Text(if (c.pending) "Pending (seen once, not confirmed yet)" else "Stored / confirmed",
                                    fontSize = 12.sp, color = DashColors.Dim)
                            }
                        }
                    }
                }
                if (diag.modules.isNotEmpty()) item { Caps("Other modules", Modifier.padding(top = 4.dp)) }
                items(diag.modules, key = { "m" + it.module }) { m ->
                    DashCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(m.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (m.codes.isEmpty()) Caps("No codes", color = DashColors.Good, size = 11)
                        }
                        m.codes.forEach { c ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(c.full, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = DashFonts.Condensed,
                                    color = if (c.active) DashColors.Bad else DashColors.Warn, modifier = Modifier.width(96.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.description, fontSize = 13.sp)
                                    Text(if (c.active) "Active now" else "Stored (happened before, not failing now)",
                                        fontSize = 11.sp, color = DashColors.Dim)
                                }
                            }
                        }
                    }
                }
            }
        }
        DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Emissions readiness") {
            if (diag.monitors.isEmpty()) Text("Read codes to see which self-tests have finished.", fontSize = 13.sp, color = DashColors.Dim)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(diag.monitors, key = { it.name }) { m ->
                    Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(m.name, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        Caps(if (m.complete) "Ready" else "Not ready", color = if (m.complete) DashColors.Good else DashColors.Warn)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = DashColors.PanelHi,
            title = { Text("Clear trouble codes?") },
            text = {
                Text("This turns off the check engine light and erases stored codes and freeze-frame data. " +
                    "All emissions monitors reset to NOT READY until you drive (you'd fail an inspection until then). " +
                    "Engine should be OFF with ignition ON.")
            },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; ObdManager.clearCodes() }) { Text("Clear codes", color = DashColors.Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
