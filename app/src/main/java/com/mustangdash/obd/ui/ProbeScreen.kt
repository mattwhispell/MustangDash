package com.mustangdash.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.probe.HeadUnitProbe
import com.mustangdash.obd.probe.McuTap

@Composable
fun ProbeScreen() {
    val ctx = LocalContext.current
    val running by HeadUnitProbe.running.collectAsState()
    val lines by HeadUnitProbe.lines.collectAsState()
    val mcuOn by McuTap.running.collectAsState()
    val mcuSummary by McuTap.summary.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1) }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { HeadUnitProbe.run(ctx) }, enabled = !running) {
                    Text(if (running) "Working…" else "Run head-unit probe")
                }
                OutlinedButton(onClick = { McuTap.toggle(ctx) }) {
                    Text(if (mcuOn) "Stop CAN box listener" else "Listen to CAN box")
                }
                OutlinedButton(onClick = { HeadUnitProbe.export() }, enabled = !running && !mcuOn) {
                    Text("Package logs")
                }
            }
            if (mcuOn || mcuSummary.isNotEmpty()) {
                Text(mcuSummary, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    color = if (mcuOn) DashColors.Good else DashColors.Dim, maxLines = 3)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.Black).padding(8.dp),
            ) {
                if (lines.isEmpty()) item {
                    Text("Probe output appears here.", color = DashColors.Dim, fontSize = 13.sp)
                }
                items(lines) { l ->
                    Text(l, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        color = if (l.contains("fail", true)) DashColors.Bad else DashColors.Text)
                }
            }
        }
        Column(Modifier.width(360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Text("Log files", fontWeight = FontWeight.Bold)
                Text("Everything the app does, including raw adapter bytes and Bluetooth connect/disconnect " +
                    "events, is saved here:", fontSize = 13.sp, color = DashColors.Dim)
                Text(LogStore.root().absolutePath, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = DashColors.Accent)
                LogStore.sessionFile?.let {
                    Text("Current: ${it.name}", fontSize = 12.sp, color = DashColors.Dim)
                }
            }
            Panel {
                Text("CAN box listener", fontWeight = FontWeight.Bold)
                Text(
                    "Listens to the head unit's own MCU service (the one the built-in CAN apps use) and saves every " +
                        "message to an mcu_<time>.txt file. It only listens: it never sends anything to the MCU or " +
                        "the car. Turn it on, drive for a few minutes (use the turn signals, doors, steering), stop " +
                        "it, then tap 'Package logs'.",
                    fontSize = 13.sp, color = DashColors.Dim,
                )
            }
            Panel {
                Text("Finding the CAN data", fontWeight = FontWeight.Bold)
                Text(
                    "1. Tap 'Run head-unit probe' (takes about a minute). It only lists and copies things; it " +
                        "doesn't send anything to the car.\n" +
                        "2. Open the built-in CAN analyzer / CAN logger app, start logging, and let it run for a " +
                        "minute with the engine running.\n" +
                        "3. Come back and run the probe again, so it catches the logger's files and activity.\n" +
                        "4. Tap 'Package logs for sending'. It makes one .zip and copies it to a USB stick if " +
                        "one is plugged in and writable. Otherwise use the file manager to copy the zip from " +
                        "the export folder.",
                    fontSize = 13.sp, color = DashColors.Dim,
                )
            }
        }
    }
}
