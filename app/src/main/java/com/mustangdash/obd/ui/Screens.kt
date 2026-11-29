package com.mustangdash.obd.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.obd.ObdManager.Derived
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------ Dashboard

/** Tiles in priority order; the first [DASH_TILES] that the car actually reports are shown. */
private val DASH_KEYS = listOf(
    "coolant", "ford_tft", "oiltemp", "iat", "ecuvolt", Derived.ADAPTER_V,
    Derived.ECONOMY, Derived.BOOST, "throttle", "load", "timing", "fuellevel",
    Derived.AFR, "stft1", "ltft1", "maf", "stft2", "ltft2", "ambient", "baro",
)
private const val DASH_TILES = 12

@Composable
fun DashboardScreen() {
    val values by ObdManager.values.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val state by ObdManager.state.collectAsState()

    val speed = values["speed"]?.let { Units.speed(it, imperial) }
    val keys = DASH_KEYS
        .filter { k -> values.containsKey(k) }
        .filterNot { it == Derived.ADAPTER_V && values.containsKey("ecuvolt") }  // one voltage is enough
        .take(DASH_TILES)
        .ifEmpty { listOf("coolant", "iat", Derived.ADAPTER_V, Derived.ECONOMY, "throttle", "load", "timing", "fuellevel", Derived.BOOST) }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxHeight().weight(0.8f), contentAlignment = Alignment.Center) {
            Tachometer(
                rpm = values["rpm"],
                speedText = speed?.let { "%.0f".format(it) } ?: "--",
                speedUnit = if (imperial) "MPH" else "KM/H",
            )
            if (state !is ConnState.Live) {
                Text(
                    "No live data",
                    color = DashColors.Dim, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                )
            }
        }
        // Every tile fits on screen: the grid divides the available height instead of scrolling.
        BoxWithConstraints(Modifier.fillMaxHeight().weight(1.2f)) {
            val gap = 8.dp
            val cols = if (maxWidth >= 420.dp) 3 else 2
            val rows = (keys.size + cols - 1) / cols
            val tileH = (maxHeight - gap * (rows - 1)) / rows
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                keys.chunked(cols).forEach { rowKeys ->
                    Row(Modifier.fillMaxWidth().height(tileH), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        rowKeys.forEach { k ->
                            StatTile(Units.metric(k, imperial), values[k], Modifier.weight(1f).fillMaxHeight())
                        }
                        repeat(cols - rowKeys.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------ All data

@Composable
fun DataScreen() {
    val values by ObdManager.values.collectAsState()
    val supported by ObdManager.supported.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val keys = supported.map { it.key } +
        listOf(Derived.ECONOMY, Derived.FUEL_LPH, Derived.BOOST, Derived.AFR, Derived.ADAPTER_V).filter { values.containsKey(it) }

    if (keys.isEmpty()) {
        Hint("Connect to the car to see every sensor it reports. The list is built from the PIDs your PCM says it supports.")
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(220.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(keys, key = { it }) { k ->
            val m = Units.metric(k, imperial)
            val raw = values[k]
            val shown = raw?.let { m?.convert?.invoke(it) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(DashColors.Panel)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m?.label ?: k, color = DashColors.Dim, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 2)
                Text(
                    if (shown != null && m != null) Units.format(shown, m.decimals) else "…",
                    color = levelColor(raw?.let { m?.level?.invoke(it) } ?: 0),
                    fontSize = 20.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Text(m?.unit ?: "", color = DashColors.Dim, fontSize = 13.sp)
            }
        }
    }
}

// ------------------------------------------------------------------------------ Trouble codes

@Composable
fun CodesScreen() {
    val diag by ObdManager.diag.collectAsState()
    val state by ObdManager.state.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val live = state is ConnState.Live

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { ObdManager.readDiagnostics() }, enabled = live && !diag.loading) { Text("Read codes") }
            OutlinedButton(onClick = { confirmClear = true }, enabled = live && !diag.loading) { Text("Clear codes / reset CEL") }
            if (diag.loading) CircularProgressIndicator(Modifier.padding(start = 8.dp).height(28.dp).width(28.dp))
            diag.milOn?.let { mil ->
                Text(
                    if (mil) "CHECK ENGINE LIGHT: ON" else "Check engine light: off",
                    color = if (mil) DashColors.Bad else DashColors.Good, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                )
            }
            diag.readAt?.let { Text("read $it", color = DashColors.Dim, fontSize = 13.sp) }
        }
        diag.message?.let { Text(it, color = DashColors.Warn) }
        if (!live) Hint("Connect to the car first.")

        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LazyColumn(Modifier.weight(1.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (diag.readAt != null && diag.codes.isEmpty()) {
                    item { Panel { Text("No trouble codes stored in the PCM 👍", color = DashColors.Good, fontSize = 18.sp) } }
                }
                items(diag.codes, key = { it.code + it.pending }) { c ->
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.code, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                                color = if (c.pending) DashColors.Warn else DashColors.Bad)
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text(c.description, fontSize = 16.sp)
                                Text(if (c.pending) "Pending (seen once, not confirmed yet)" else "Stored / confirmed",
                                    fontSize = 12.sp, color = DashColors.Dim)
                            }
                        }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (diag.monitors.isNotEmpty()) {
                    item { Text("Emissions readiness monitors", color = DashColors.Dim, fontSize = 14.sp) }
                }
                items(diag.monitors, key = { it.name }) { m ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(DashColors.Panel).padding(10.dp),
                    ) {
                        Text(m.name, modifier = Modifier.weight(1f))
                        Text(if (m.complete) "READY" else "NOT READY",
                            color = if (m.complete) DashColors.Good else DashColors.Warn, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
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

// ------------------------------------------------------------------------------ Trip

@Composable
fun TripScreen() {
    val trip by ObdManager.trip.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = SystemClock.elapsedRealtime() } }

    val dist = Units.dist(trip.distanceKm, imperial)
    val fuel = if (imperial) trip.fuelL * Units.L_TO_GAL else trip.fuelL
    val avg = when {
        trip.fuelL < 0.01 || trip.distanceKm < 0.1 -> null
        imperial -> dist / fuel
        else -> trip.fuelL / trip.distanceKm * 100
    }
    val elapsed = (now - trip.startedAt) / 1000
    val cells = listOf(
        "Distance" to ("%.2f".format(dist) to if (imperial) "mi" else "km"),
        "Fuel used" to ("%.2f".format(fuel) to if (imperial) "gal" else "L"),
        "Average economy" to ((avg?.let { "%.1f".format(it) } ?: "--") to if (imperial) "mpg" else "L/100km"),
        "Top speed" to ("%.0f".format(Units.speed(trip.maxSpeedKmh, imperial)) to if (imperial) "mph" else "km/h"),
        "Peak RPM" to ("%,.0f".format(trip.maxRpm) to "rpm"),
        "Trip time" to ("%d:%02d:%02d".format(elapsed / 3600, elapsed / 60 % 60, elapsed % 60) to ""),
        "Last 0-60 mph" to ((trip.zeroToSixty?.let { "%.2f".format(it) } ?: "--") to "s"),
        "Best 0-60 mph" to ((trip.bestZeroToSixty?.let { "%.2f".format(it) } ?: "--") to "s"),
    )
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(cells, key = { it.first }) { (label, v) ->
                Panel(Modifier.height(120.dp)) {
                    Text(label, color = DashColors.Dim, fontSize = 14.sp)
                    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.Bottom) {
                        // Explicit color: without it Text falls back to black outside a Surface.
                        AutoSizeText(v.first, Modifier.weight(1f).fillMaxHeight(), sample = "8,888.8", maxSize = 44.sp,
                            fontWeight = FontWeight.Bold, color = DashColors.Text, align = Alignment.CenterStart)
                        if (v.second.isNotEmpty()) {
                            Text(v.second, color = DashColors.Dim, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { ObdManager.resetTrip() }) { Text("Reset trip") }
            Text("0-60 is timed from the moment speed leaves 0. Accuracy is limited by how fast the adapter polls (see req/s).",
                color = DashColors.Dim, fontSize = 12.sp)
        }
    }
}

// ------------------------------------------------------------------------------ Connect

@Composable
fun ConnectScreen(onRequestPermissions: () -> Unit) {
    val devices by ObdManager.devices.collectAsState()
    val scanning by ObdManager.scanning.collectAsState()
    val state by ObdManager.state.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val saved = ObdManager.savedAddress

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { onRequestPermissions(); ObdManager.startScan() }, enabled = !scanning) {
                    Text(if (scanning) "Scanning…" else "Scan for adapters")
                }
                OutlinedButton(onClick = { ObdManager.disconnect() }, enabled = state !is ConnState.Idle) { Text("Disconnect") }
                OutlinedButton(onClick = { ObdManager.forgetDevice() }, enabled = saved != null) { Text("Forget adapter") }
            }
            Text("Tap a device to connect. It's remembered and reconnects automatically next time.",
                color = DashColors.Dim, fontSize = 13.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (devices.isEmpty()) item { Hint("No devices yet. Plug the adapter in, turn the ignition on, and tap Scan.") }
                items(devices, key = { it.address }) { d ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (d.address == saved) DashColors.PanelHi else DashColors.Panel)
                            .clickable { ObdManager.connect(d.address, preferBle = d.typeLabel != "Classic") }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontSize = 18.sp, fontWeight = if (d.looksLikeObd) FontWeight.Bold else FontWeight.Normal,
                                color = if (d.looksLikeObd) DashColors.Accent else DashColors.Text)
                            Text("${d.address} · ${d.typeLabel}${if (d.bonded) " · paired" else ""}",
                                fontSize = 12.sp, color = DashColors.Dim)
                        }
                        d.rssi?.let { Text("$it dBm", color = DashColors.Dim, fontSize = 12.sp) }
                        if (d.address == saved) Text("  saved", color = DashColors.Good, fontSize = 12.sp)
                    }
                }
            }
        }
        Column(Modifier.width(340.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Text("Scan not working?", fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { ObdManager.restartBluetooth() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Restart Bluetooth")
                }
                Text("Or type the adapter's address (find it with the free 'nRF Connect' app on your phone):",
                    fontSize = 12.sp, color = DashColors.Dim)
                var manual by remember { mutableStateOf(ObdManager.savedAddress ?: "") }
                OutlinedTextField(
                    value = manual, onValueChange = { manual = it }, singleLine = true,
                    placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { ObdManager.connectManual(manual) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = { ObdManager.connectManual(manual) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Connect to address")
                }
            }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Imperial units (mph, °F, mpg)", modifier = Modifier.weight(1f))
                    Switch(checked = imperial, onCheckedChange = { ObdManager.setImperial(it) })
                }
            }
            Panel {
                Text("About your adapter", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "The Hyper Tough HT500 (Innova) is read with Innova's own protocol over Classic Bluetooth: live " +
                        "data, VIN, battery and check-engine status. Its trouble-code list can't be read yet. Any " +
                        "standard ELM327 adapter (BLE or Classic) also works. The Terminal tab shows every exchange.",
                    fontSize = 13.sp, color = DashColors.Dim,
                )
            }
            Panel {
                Text("Android 9/10 head units need Location turned ON for Bluetooth LE scanning. " +
                    "Classic adapters must be paired in Android Bluetooth settings first (PIN 1234 or 0000).",
                    fontSize = 13.sp, color = DashColors.Dim)
            }
        }
    }
}

// ------------------------------------------------------------------------------ Terminal

@Composable
fun TerminalScreen() {
    val log by ObdManager.log.collectAsState()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.scrollToItem(log.size - 1) }

    fun send(cmd: String) {
        if (cmd.isBlank()) return
        ObdManager.terminalSend(cmd)
        input = ""
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (q in listOf("ATZ", "ATI", "AT@1", "ATRV", "ATDP", "0100", "010C", "03")) {
                OutlinedButton(onClick = { send(q) }, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text(q, fontFamily = FontFamily.Monospace)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { ObdManager.clearLog() }) { Text("Clear") }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.Black).padding(8.dp),
        ) {
            items(log) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    color = when {
                        line.contains("> ") -> DashColors.Info
                        line.contains("fail", true) || line.contains("error", true) || line.contains("timeout") -> DashColors.Bad
                        else -> DashColors.Text
                    })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                placeholder = { Text("AT/OBD command, or hex:01 02 03 for raw bytes") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input) }),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { send(input) }) { Text("Send") }
        }
    }
}

// ------------------------------------------------------------------------------ helpers

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(DashColors.Panel).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
fun Hint(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = DashColors.Dim, fontSize = 16.sp)
    }
}
