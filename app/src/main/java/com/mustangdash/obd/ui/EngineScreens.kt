package com.mustangdash.obd.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import java.util.Locale
import java.util.Date
import java.text.SimpleDateFormat
import com.mustangdash.obd.trip.TripBook
import com.mustangdash.obd.trip.TripLog
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.clickable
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
    val drive by TripLog.drive.collectAsState()
    val fill by TripLog.fill.collectAsState()
    val tripA by TripLog.tripA.collectAsState()
    val history by TripLog.history.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val values by ObdManager.values.collectAsState()
    var sel by rememberSaveable { mutableIntStateOf(0) }
    val trip = listOf(drive, fill, tripA)[sel]
    val cal by TripLog.cal.collectAsState()
    var fillDialog by remember { mutableStateOf(false) }
    var fillMsg by remember { mutableStateOf<String?>(null) }

    val dist = Units.dist(trip.distanceKm, imperial)
    val fuel = if (imperial) trip.fuelL * Units.L_TO_GAL else trip.fuelL
    val avg = if (imperial) trip.mpg() else trip.lPer100()
    val avgSpeed = trip.avgKmh()?.let { Units.speed(it, imperial) }
    val driveS = trip.liveS.toLong()
    val econ = Units.metric(Derived.ECONOMY, imperial)
    val inst = values[Derived.ECONOMY]?.let { econ?.convert?.invoke(it) }
    val econUnit = if (imperial) "mpg" else "L/100km"

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(2.1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Which trip: tabs, plus that trip's own action.
            Row(Modifier.fillMaxWidth().height(38.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // The drive only closes when new data arrives, so after a restart it still holds the previous one.
                val stale = !drive.empty && System.currentTimeMillis() - drive.lastAt > TripBook.NEW_DRIVE_GAP_MS
                listOf(if (stale) "Last drive" else "This drive", "Since fill-up", "Trip A").forEachIndexed { i, label ->
                    val on = i == sel
                    Box(
                        Modifier.fillMaxHeight().clip(CardShape).background(if (on) DashColors.PanelHi else DashColors.Panel)
                            .border(1.dp, if (on) DashColors.Accent else DashColors.Border, CardShape)
                            .clickable { sel = i }.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(label, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) DashColors.Text else DashColors.Dim) }
                }
                Spacer(Modifier.weight(1f))
                when (sel) {
                    1 -> OutlinedButton(onClick = { fillDialog = true }, Modifier.height(36.dp)) { Text("Filled up…", fontSize = 13.sp) }
                    2 -> OutlinedButton(onClick = { TripLog.resetTripA() }, Modifier.height(36.dp)) { Text("Reset", fontSize = 13.sp) }
                }
            }
            Row(Modifier.fillMaxWidth().weight(1.2f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DashCard(Modifier.weight(1.3f).fillMaxHeight(), title = "Average economy") {
                    StatBlock("", avg?.let { "%.1f".format(it) } ?: "--", econUnit, Modifier.weight(1f).fillMaxWidth(), sample = "88.8", highlight = true)
                }
                DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Instant") {
                    StatBlock("", inst?.let { "%.1f".format(it) } ?: "--", econ?.unit ?: "", Modifier.weight(1f).fillMaxWidth(), sample = "88.8")
                    LevelBar(frac(inst, econ?.min ?: 0.0, econ?.max ?: 50.0))
                }
                val fuelPct = values["fuellevel"]
                val range = TripBook.rangeKm(fuelPct, fill, drive, history)
                DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Range") {
                    StatBlock("", range?.let { "%.0f".format(Units.dist(it, imperial)) } ?: "--", if (imperial) "mi" else "km",
                        Modifier.weight(1f).fillMaxWidth(), sample = "888")
                    LevelBar(frac(fuelPct, 0.0, 100.0), level = if ((fuelPct ?: 100.0) < 12) 2 else 0)
                }
            }
            val cells = listOf(
                Triple("Distance", "%.1f".format(dist), if (imperial) "mi" else "km"),
                Triple("Fuel used", "%.2f".format(fuel), if (imperial) "gal" else "L"),
                Triple("Drive time", "%d:%02d".format(driveS / 3600, driveS / 60 % 60), "h:m"),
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
        }
        if (fillDialog) DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Filled up") {
            FillUpCard(imperial, onDone = { msg -> fillDialog = false; if (msg != null) fillMsg = msg })
        } else DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Recent drives") {
            if (history.isEmpty()) Text("Each drive is saved here when the next one starts (10 min without data).",
                fontSize = 12.sp, color = DashColors.Dim)
            val f = remember { SimpleDateFormat("EEE h:mm a", Locale.US) }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(history) { d ->
                    val e = if (imperial) d.mpg() else d.lPer100()
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.format(Date(d.startedAt)), fontSize = 13.sp, color = DashColors.Text, maxLines = 1)
                            Text("%.1f %s · %d min".format(Units.dist(d.distanceKm, imperial), if (imperial) "mi" else "km", (d.liveS / 60).toInt()),
                                fontSize = 11.sp, color = DashColors.Dim, maxLines = 1)
                        }
                        Text(e?.let { "%.1f".format(it) } ?: "--", fontSize = 20.sp, fontFamily = DashFonts.Condensed,
                            fontWeight = FontWeight.Bold, color = DashColors.Text)
                        Text(" $econUnit", fontSize = 10.sp, color = DashColors.Dim)
                    }
                }
            }
            Text(fillMsg ?: if (cal.second > 0) "Fuel from airflow, calibrated ×%.2f from %d fill-up%s.".format(cal.first, cal.second, if (cal.second == 1) "" else "s")
                else "Fuel comes from airflow, so economy is an estimate. Enter the pumped amount at a fill-up to calibrate it.",
                fontSize = 10.sp, color = if (fillMsg != null) DashColors.Info else DashColors.Faint, maxLines = 3)
        }
    }
}

/** Resets the fill-up trip; with the amount pumped it also calibrates the fuel estimate against the tank before. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.FillUpCard(imperial: Boolean, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    val amount = text.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 40 }
    val unit = if (imperial) "gallons" else "litres"
    Text("Starts a new fill-up trip. Filled to the click? Enter the pumped amount to calibrate the fuel estimate.",
        fontSize = 12.sp, color = DashColors.Dim)
    androidx.compose.material3.OutlinedTextField(text, { text = it.take(6) }, singleLine = true,
        placeholder = { Text("$unit (optional)", fontSize = 14.sp) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
            imeAction = androidx.compose.ui.text.input.ImeAction.Done))
    // Right under the field, so the buttons stay above the on-screen keyboard.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onDone(null) }, Modifier.weight(1f).height(40.dp)) { Text("Cancel", fontSize = 13.sp) }
        androidx.compose.material3.Button(onClick = {
            val litres = amount?.let { if (imperial) it / Units.L_TO_GAL else it }
            val before = TripLog.cal.value
            TripLog.filledUp(litres)   // the detailed result goes to the log
            val after = TripLog.cal.value
            onDone(when {
                after.second > before.second -> "Fill-up saved. Fuel estimate calibrated ×%.2f (was ×%.2f).".format(after.first, before.first)
                litres != null -> "Fill-up trip reset. The pumped amount wasn't used: the last tank was too short (25+ mi) or too far off the estimate."
                else -> "Fill-up trip reset."
            })
        }, Modifier.weight(1f).height(40.dp)) { Text(if (amount != null) "Save" else "Reset trip", fontSize = 13.sp) }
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
            // Dialogs don't get the theme's lowered density on the head unit, so keep the text small and short.
            title = { Text("Clear trouble codes?", fontSize = 18.sp) },
            text = {
                Text("Engine OFF, ignition ON. Turns off the check engine light and erases stored codes and freeze-frame " +
                    "data. Emissions monitors reset to NOT READY until you drive (an inspection would fail until then).",
                    fontSize = 13.sp, lineHeight = 17.sp)
            },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; ObdManager.clearCodes() }) { Text("Clear codes", color = DashColors.Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
