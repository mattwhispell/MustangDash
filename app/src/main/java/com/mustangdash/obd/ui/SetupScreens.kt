package com.mustangdash.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.carplay.CarPlay
import com.mustangdash.obd.climate.ClimateControl
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.probe.HeadUnitProbe
import com.mustangdash.obd.probe.McuTap
import com.mustangdash.obd.warn.Warnings
import java.util.Locale
import java.util.Date
import java.text.SimpleDateFormat
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.mustangdash.obd.trip.DriveFile
import com.mustangdash.obd.trip.DriveRecorder

// ------------------------------------------------------------------------------ Settings

@Composable
fun SettingsScreen(onRequestPermissions: () -> Unit) {
    val devices by ObdManager.devices.collectAsState()
    val scanning by ObdManager.scanning.collectAsState()
    val state by ObdManager.state.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val overlay by CarPlay.overlayEnabled.collectAsState()
    val ctx = LocalContext.current
    val saved = ObdManager.savedAddress

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DashCard(Modifier.weight(1f).fillMaxHeight(), title = "OBD adapter") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onRequestPermissions(); ObdManager.startScan() }, enabled = !scanning) {
                    Text(if (scanning) "Scanning…" else "Scan")
                }
                OutlinedButton(onClick = { ObdManager.disconnect() }, enabled = state !is ConnState.Idle) { Text("Disconnect") }
                OutlinedButton(onClick = { ObdManager.forgetDevice() }, enabled = saved != null) { Text("Forget") }
            }
            Text("Tap a device to connect. It's remembered and reconnects automatically.", color = DashColors.Dim, fontSize = 12.sp)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (devices.isEmpty()) item { Hint("No devices yet. Plug the adapter in, turn the ignition on, and tap Scan.") }
                items(devices, key = { it.address }) { d ->
                    Row(
                        Modifier.fillMaxWidth().clip(CardShape)
                            .background(if (d.address == saved) DashColors.PanelHi else DashColors.Panel)
                            .border(1.dp, if (d.address == saved) DashColors.Accent else DashColors.Border, CardShape)
                            .clickable { ObdManager.connect(d.address, preferBle = d.typeLabel != "Classic") }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontSize = 16.sp, fontWeight = if (d.looksLikeObd) FontWeight.Bold else FontWeight.Normal,
                                color = if (d.looksLikeObd) DashColors.AccentGlow else DashColors.Text, maxLines = 1)
                            Text("${d.address} · ${d.typeLabel}${if (d.bonded) " · paired" else ""}", fontSize = 11.sp, color = DashColors.Dim)
                        }
                        if (d.address == saved) Caps("Saved", color = DashColors.Good, size = 11)
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DashCard(Modifier.fillMaxWidth(), title = "Display") {
                SwitchRow("Imperial units (mph, °F, mpg)", imperial) { ObdManager.setImperial(it) }
                SwitchRow("Mini gauges over CarPlay and other apps", overlay) { CarPlay.setOverlay(ctx, it) }
                if (overlay && !CarPlay.canDrawOverlays(ctx)) {
                    OutlinedButton(onClick = { CarPlay.requestOverlayPermission(ctx) }, Modifier.fillMaxWidth()) {
                        Text("Allow drawing over other apps")
                    }
                }
                Text("CarPlay runs in ZLINK5. The CarPlay button opens it; with mini gauges on, speed, RPM and " +
                    "coolant float on top. Wireless CarPlay turns the head unit's Bluetooth off, so the adapter " +
                    "only stays connected with wired CarPlay.", fontSize = 12.sp, color = DashColors.Dim)
            }
            AlertsCard(imperial)
            WinterCard()
            DashCard(Modifier.fillMaxWidth(), title = "Connection help") {
                OutlinedButton(onClick = { ObdManager.restartBluetooth() }, Modifier.fillMaxWidth()) { Text("Restart Bluetooth") }
                Text("Or type the adapter's address:", fontSize = 12.sp, color = DashColors.Dim)
                var manual by remember { mutableStateOf(ObdManager.savedAddress ?: "") }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = manual, onValueChange = { manual = it }, singleLine = true,
                        placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { ObdManager.connectManual(manual) }),
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { ObdManager.connectManual(manual) }) { Text("Connect") }
                }
                Text("Classic adapters must be paired in Android Bluetooth settings first (PIN 1234 or 0000).",
                    fontSize = 12.sp, color = DashColors.Dim)
            }
            DashCard(Modifier.fillMaxWidth(), title = "About your adapter") {
                Text("The Hyper Tough HT500 (Innova) is read with Innova's own protocol over Classic Bluetooth: " +
                    "live data, VIN, battery and check-engine status. Any standard ELM327 adapter (BLE or Classic) " +
                    "also works. Tools → Terminal shows every exchange.", fontSize = 12.sp, color = DashColors.Dim)
            }
        }
    }
}

@Composable
private fun AlertsCard(imperial: Boolean) {
    val s by Warnings.settings.collectAsState()
    fun temp(f: Int) = if (imperial) "$f°F" else "%.0f°C".format((f - 32) * 5 / 9.0)
    DashCard(Modifier.fillMaxWidth(), title = "Warnings and shift light") {
        SwitchRow("Warning banner on every page", s.enabled) { v -> Warnings.update { it.copy(enabled = v) } }
        SwitchRow("Chime", s.chime) { v -> Warnings.update { it.copy(chime = v) } }
        StepperRow("Coolant hotter than", temp(s.coolantF),
            onMinus = { Warnings.update { it.copy(coolantF = (it.coolantF - 2).coerceAtLeast(200)) } },
            onPlus = { Warnings.update { it.copy(coolantF = (it.coolantF + 2).coerceAtMost(260)) } })
        StepperRow("Transmission hotter than", temp(s.transF),
            onMinus = { Warnings.update { it.copy(transF = (it.transF - 2).coerceAtLeast(180)) } },
            onPlus = { Warnings.update { it.copy(transF = (it.transF + 2).coerceAtMost(280)) } })
        StepperRow("Battery below (engine running)", "%.1f V".format(s.voltLow),
            onMinus = { Warnings.update { it.copy(voltLow = ((it.voltLow * 10).toInt() - 1).coerceAtLeast(110) / 10.0) } },
            onPlus = { Warnings.update { it.copy(voltLow = ((it.voltLow * 10).toInt() + 1).coerceAtMost(135) / 10.0) } })
        StepperRow("Battery above", "%.1f V".format(s.voltHigh),
            onMinus = { Warnings.update { it.copy(voltHigh = ((it.voltHigh * 10).toInt() - 1).coerceAtLeast(145) / 10.0) } },
            onPlus = { Warnings.update { it.copy(voltHigh = ((it.voltHigh * 10).toInt() + 1).coerceAtMost(165) / 10.0) } })
        StepperRow("Tire below", if (imperial) "${s.tireLowPsi} psi" else "%.0f kPa".format(s.tireLowPsi * 6.894757),
            onMinus = { Warnings.update { it.copy(tireLowPsi = (it.tireLowPsi - 1).coerceAtLeast(15)) } },
            onPlus = { Warnings.update { it.copy(tireLowPsi = (it.tireLowPsi + 1).coerceAtMost(40)) } })
        StepperRow("Fuel below (% of tank)", if (s.fuelLowPct == 0) "Off" else "${s.fuelLowPct}%",
            onMinus = { Warnings.update { it.copy(fuelLowPct = (it.fuelLowPct - 5).coerceAtLeast(0)) } },
            onPlus = { Warnings.update { it.copy(fuelLowPct = (it.fuelLowPct + 5).coerceAtMost(25)) } })
        SwitchRow("Check-engine light", s.mil) { v -> Warnings.update { it.copy(mil = v) } }
        SwitchRow("Shift light on the tach", s.shiftLight) { v -> Warnings.update { it.copy(shiftLight = v) } }
        StepperRow("Shift at", "%,d rpm".format(s.shiftRpm),
            onMinus = { Warnings.update { it.copy(shiftRpm = (it.shiftRpm - 250).coerceAtLeast(2500)) } },
            onPlus = { Warnings.update { it.copy(shiftRpm = (it.shiftRpm + 250).coerceAtMost(7000)) } })
        SwitchRow("Dim at night (headlights on)", s.nightDim) { v -> Warnings.update { it.copy(nightDim = v) } }
        Text("Tap a warning to hide it for 10 minutes. Tire pressures are read every 5 minutes while stopped.",
            fontSize = 11.sp, color = DashColors.Faint)
    }
}

@Composable
private fun WinterCard() {
    val w by ClimateControl.winter.collectAsState()
    val status by ClimateControl.status.collectAsState()
    DashCard(Modifier.fillMaxWidth(), title = "Winter mode") {
        SwitchRow("Open MustangDash when the car starts", w.autoOpen) { v -> ClimateControl.update { it.copy(autoOpen = v) } }
        Text("The head unit closes apps when the car turns off. Leave MustangDash on screen when you turn the car " +
            "off; if the head unit doesn't bring it back, it needs to be on the head unit's keep-alive list.",
            fontSize = 11.sp, color = DashColors.Faint)
        SwitchRow("Winter mode on start", w.enabled) { v -> ClimateControl.update { it.copy(enabled = v) } }
        StepperRow("When it's at or below", "${w.belowF}°F",
            onMinus = { ClimateControl.update { it.copy(belowF = (it.belowF - 1).coerceAtLeast(-20)) } },
            onPlus = { ClimateControl.update { it.copy(belowF = (it.belowF + 1).coerceAtMost(70)) } })
        SwitchRow("Front defrost (windshield only)", w.frontDefrost) { v -> ClimateControl.update { it.copy(frontDefrost = v) } }
        SwitchRow("Rear window defrost", w.rearDefrost) { v -> ClimateControl.update { it.copy(rearDefrost = v) } }
        SwitchRow("Heat to max (HI)", w.maxHeat) { v -> ClimateControl.update { it.copy(maxHeat = v) } }
        StepperRow("Fan", if (w.fan == 0) "Leave as is" else "Level ${w.fan}",
            onMinus = { ClimateControl.update { it.copy(fan = (it.fan - 1).coerceAtLeast(0)) } },
            onPlus = { ClimateControl.update { it.copy(fan = (it.fan + 1).coerceAtMost(7)) } })
        OutlinedButton(onClick = { ClimateControl.runWinterNow() }, Modifier.fillMaxWidth()) { Text("Run it now") }
        Text(status.ifEmpty { "Runs once each time the car starts, using the car's outside temperature." },
            fontSize = 12.sp, color = DashColors.Dim)
    }
}

@Composable
private fun StepperRow(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        for ((t, f) in listOf("−" to onMinus, "+" to onPlus)) {
            if (t == "+") Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = DashFonts.Condensed,
                modifier = Modifier.width(92.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(
                Modifier.size(36.dp).clip(CardShape).background(DashColors.PanelHi).border(1.dp, DashColors.Border, CardShape)
                    .clickable(onClick = f),
                contentAlignment = Alignment.Center,
            ) { Text(t, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(
            checkedTrackColor = DashColors.Accent, checkedThumbColor = Color.White,
            uncheckedTrackColor = DashColors.Track, uncheckedThumbColor = DashColors.Dim, uncheckedBorderColor = DashColors.Border))
    }
}

// ------------------------------------------------------------------------------ Tools

@Composable
fun ToolsScreen() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Terminal", "Drives", "CAN box", "Head-unit probe").forEachIndexed { i, t ->
                val on = tab == i
                Box(
                    Modifier.clip(CardShape).background(if (on) DashColors.AccentDeep else DashColors.Panel)
                        .border(1.dp, if (on) DashColors.Accent else DashColors.Border, CardShape)
                        .clickable { tab = i }.padding(horizontal = 14.dp, vertical = 7.dp),
                ) { Caps(t, color = if (on) DashColors.Text else DashColors.Dim) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> TerminalPane()
                1 -> DrivesPane()
                2 -> CanBoxPane()
                else -> ProbePane()
            }
        }
    }
}

@Composable
private fun DrivesPane() {
    val on by DriveRecorder.enabled.collectAsState()
    val status by DriveRecorder.status.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    var drives by remember { mutableStateOf<List<DriveFile>?>(null) }
    var picked by remember { mutableStateOf<DriveFile?>(null) }
    var trace by remember { mutableStateOf<com.mustangdash.obd.trip.DriveTrace?>(null) }
    LaunchedEffect(picked) {
        trace = null
        val f = picked?.file ?: return@LaunchedEffect
        trace = withContext(Dispatchers.IO) { try { DriveRecorder.trace(f) } catch (_: Throwable) { null } }
    }
    LaunchedEffect(status.substringBefore(" (")) {
        drives = withContext(Dispatchers.IO) { try { DriveRecorder.recent() } catch (_: Throwable) { emptyList() } }
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val sel = picked
        if (sel != null) DashCard(Modifier.weight(1.4f).fillMaxHeight(), title = "Drive chart") {
            DriveChartPane(sel, trace, imperial) { picked = null }
        } else DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Drive recorder") {
            SwitchRow("Record every drive", on) { DriveRecorder.setEnabled(it) }
            Text(status, fontSize = 13.sp, color = if (status.startsWith("Recording")) DashColors.AccentGlow else DashColors.Dim)
            Text("One CSV per drive (4 rows a second: speed, rpm, throttle, load, airflow, coolant, trans, volts, gear, " +
                "g-forces, fuel rate; no GPS position) in ${DriveRecorder.dir().absolutePath}. It is copied to the USB " +
                "stick with the logs. About 1 MB per hour of driving; the newest 60 drives are kept.",
                fontSize = 12.sp, color = DashColors.Dim)
        }
        DashCard(Modifier.weight(if (sel != null) 1f else 1.4f).fillMaxHeight(), title = "Recent drives") {
            val list = drives
            when {
                list == null -> Text("Loading…", color = DashColors.Dim)
                list.isEmpty() -> Hint("No recorded drives yet.")
                else -> {
                    val f = remember { SimpleDateFormat("EEE MMM d, h:mm a", Locale.US) }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(list, key = { it.file.name }) { d ->
                            val on = picked?.file == d.file
                            Row(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                                .background(if (on) DashColors.PanelHi else Color.Transparent)
                                .clickable { picked = if (on) null else d }.padding(vertical = 2.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.format(Date(d.startedAt)), fontSize = 14.sp, maxLines = 1,
                                        color = if (on) DashColors.AccentGlow else DashColors.Text)
                                    Text("${d.file.name} · ${d.sizeKb} KB · %,d rows".format(d.rows), fontSize = 11.sp, color = DashColors.Dim, maxLines = 1)
                                }
                                Text("%.1f %s".format(Units.dist(d.distanceKm, imperial), if (imperial) "mi" else "km"),
                                    fontSize = 16.sp, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(12.dp))
                                Text("top %.0f".format(Units.speed(d.maxKmh, imperial)), fontSize = 13.sp, color = DashColors.Dim)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Speed (red) and rpm (light) over one recorded drive, with its numbers. Tap Close or the drive again to go back. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.DriveChartPane(
    d: DriveFile, tr: com.mustangdash.obd.trip.DriveTrace?, imperial: Boolean, onClose: () -> Unit,
) {
    val f = remember { SimpleDateFormat("EEE MMM d, h:mm a", Locale.US) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(f.format(Date(d.startedAt)), fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1)
        TextButton(onClick = onClose, contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("Close", color = DashColors.AccentGlow) }
    }
    if (tr == null || tr.size < 2) { Text(if (tr == null) "Loading…" else "Too short to chart.", color = DashColors.Dim); return }
    val spdUnit = if (imperial) "mph" else "km/h"
    val topSpeed = Units.speed(tr.maxKmh, imperial)
    // Round the speed scale up to the next 20 so the line doesn't touch the top.
    val vMax = (((topSpeed / 20).toInt() + 1) * 20).toFloat()
    val rMax = maxOf(3000f, ((tr.maxRpm / 1000).toInt() + 1) * 1000f)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("%d:%02d".format((tr.durationS / 60).toInt(), (tr.durationS % 60).toInt()), fontSize = 13.sp, color = DashColors.Dim)
        Text("%.1f %s".format(Units.dist(tr.distanceKm, imperial), if (imperial) "mi" else "km"), fontSize = 13.sp, color = DashColors.Dim)
        Text("top %.0f %s".format(topSpeed, spdUnit), fontSize = 13.sp, color = DashColors.AccentGlow)
        Text("peak %,.0f rpm".format(tr.maxRpm), fontSize = 13.sp, color = DashColors.Info)
    }
    val tEnd = tr.t.last().coerceAtLeast(1f)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().weight(1f)) {
        val w = size.width
        val h = size.height
        for (i in 0..4) {
            val y = h - h * i / 4f
            drawLine(DashColors.Border, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(w, y), 1f)
        }
        fun path(vals: FloatArray, max: Float, conv: (Float) -> Float) = androidx.compose.ui.graphics.Path().apply {
            for (i in 0 until tr.size) {
                val x = tr.t[i] / tEnd * w
                val y = h - (conv(vals[i]) / max).coerceIn(0f, 1f) * h
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
        drawPath(path(tr.rpm, rMax) { it }, DashColors.Info.copy(alpha = 0.55f), style = stroke)
        drawPath(path(tr.kmh, vMax) { Units.speed(it.toDouble(), imperial).toFloat() }, DashColors.Accent, style = stroke)
    }
    Row(Modifier.fillMaxWidth()) {
        Text("Speed (red) 0-%.0f %s".format(vMax, spdUnit), fontSize = 11.sp, color = DashColors.Faint, modifier = Modifier.weight(1f))
        tr.maxCoolantC?.let { c ->
            Text(if (imperial) "Coolant max %.0f°F".format(c * 9 / 5 + 32) else "Coolant max %.0f°C".format(c),
                fontSize = 11.sp, color = DashColors.Faint, maxLines = 1, modifier = Modifier.weight(1f))
        }
        Text("rpm (light) 0-%,.0f".format(rMax), fontSize = 11.sp, color = DashColors.Faint)
    }
}

@Composable
private fun TerminalPane() {
    val log by ObdManager.log.collectAsState()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.scrollToItem(log.size - 1) }
    fun send(cmd: String) { if (cmd.isNotBlank()) { ObdManager.terminalSend(cmd); input = "" } }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (q in listOf("ATZ", "ATI", "ATRV", "0100", "010C", "03")) {
                OutlinedButton(onClick = { send(q) }, contentPadding = ButtonDefaults.TextButtonContentPadding, modifier = Modifier.height(34.dp)) {
                    Text(q, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { ObdManager.clearLog() }) { Text("Clear") }
        }
        LogBox(log, Modifier.weight(1f), listState)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                placeholder = { Text("AT/OBD command, inn:E1, or hex:01 02") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input) }),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { send(input) }) { Text("Send") }
        }
    }
}

/** Recording the head unit's CAN box messages, with the step card for tying them to actions. */
@Composable
private fun CanBoxPane() {
    val listening by McuTap.listening.collectAsState()
    val recording by McuTap.recording.collectAsState()
    val summary by McuTap.summary.collectAsState()
    val step by McuTap.step.collectAsState()
    val lines by HeadUnitProbe.lines.collectAsState()

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1.3f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DashCard(Modifier.fillMaxWidth(), title = "CAN box recorder",
                trailing = if (listening) "listener on" else "not available here") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { McuTap.toggleRecording() }, enabled = listening) {
                        Text(if (recording) "Stop recording" else "Start recording")
                    }
                    OutlinedButton(onClick = { McuTap.mark("manual mark") }, enabled = recording) { Text("Mark") }
                }
                if (summary.isNotEmpty()) Text(summary, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    color = if (recording) DashColors.Good else DashColors.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (recording) {
                val n = McuTap.STEPS.size
                DashCard(Modifier.fillMaxWidth().weight(1f), title = if (step < n) "Step ${step + 1} of $n" else "All steps done") {
                    Text(if (step < n) McuTap.STEPS[step] else "Stop recording, then Head-unit probe → Package logs.",
                        fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { McuTap.stepDone() }, enabled = step < n) { Text("Done → next") }
                        OutlinedButton(onClick = { McuTap.stepBack() }, enabled = step > 0) { Text("Back") }
                    }
                }
            } else {
                DashCard(Modifier.fillMaxWidth().weight(1f), title = "What it does") {
                    Text("The head unit's CAN box already feeds the Vehicle page (climate, outside temperature, " +
                        "headlights, reverse, buttons). Recording saves every raw message to an mcu_<time>.txt file " +
                        "with step markers, for decoding new ones. It only listens: nothing is ever sent to the car.",
                        fontSize = 13.sp, color = DashColors.Dim)
                }
            }
        }
        LogBox(lines, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun ProbePane() {
    val ctx = LocalContext.current
    val running by HeadUnitProbe.running.collectAsState()
    val recording by McuTap.recording.collectAsState()
    val lines by HeadUnitProbe.lines.collectAsState()
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DashCard(Modifier.weight(1f).fillMaxHeight(), title = "Logs and probe") {
            Button(onClick = { HeadUnitProbe.export() }, enabled = !running && !recording, modifier = Modifier.fillMaxWidth()) {
                Text("Package logs")
            }
            OutlinedButton(onClick = { HeadUnitProbe.run(ctx) }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "Working…" else "Run head-unit probe")
            }
            Text("Logs, CAN box recordings and probe reports are copied to a plugged-in USB stick every minute " +
                "(folder MustangDash). Package logs also makes one .zip. The probe only reads; debug builds run it " +
                "and the CAN box recording automatically.",
                fontSize = 12.sp, color = DashColors.Dim)
            Spacer(Modifier.weight(1f))
            val usb by LogStore.usbStatus.collectAsState()
            if (usb.isNotEmpty()) Text(usb, fontSize = 11.sp, color = DashColors.Good)
            OutlinedButton(onClick = { LogStore.syncToUsbNow() }, modifier = Modifier.fillMaxWidth()) { Text("Copy to USB now") }
            Caps("Log folder", size = 11)
            Text(LogStore.root().absolutePath, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = DashColors.AccentGlow)
        }
        LogBox(lines, Modifier.weight(1.4f).fillMaxHeight())
    }
}

@Composable
private fun LogBox(lines: List<String>, modifier: Modifier, state: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState()) {
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    LazyColumn(
        state = state,
        modifier = modifier.fillMaxWidth().clip(CardShape).background(Color.Black).border(1.dp, DashColors.Border, CardShape).padding(8.dp),
    ) {
        if (lines.isEmpty()) item { Text("Output appears here.", color = DashColors.Faint, fontSize = 12.sp) }
        items(lines) { l ->
            Text(l, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                color = when {
                    l.contains("> ") -> DashColors.Info
                    l.contains("fail", true) || l.contains("error", true) || l.contains("timeout") -> DashColors.Bad
                    else -> DashColors.Text
                })
        }
    }
}
