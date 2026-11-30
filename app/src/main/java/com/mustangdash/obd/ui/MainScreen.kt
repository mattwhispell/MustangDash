package com.mustangdash.obd.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.carplay.CarPlay
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.probe.CarBus
import com.mustangdash.obd.warn.Warning
import com.mustangdash.obd.warn.Warnings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Page(val title: String, val label: String, val icon: NavIcon) {
    DRIVE("Drive", "Drive", NavIcon.DRIVE),
    PERF("Performance", "Perf", NavIcon.PERF),
    ENGINE("Engine", "Engine", NavIcon.ENGINE),
    TRIP("Trip computer", "Trip", NavIcon.TRIP),
    CAR("Vehicle", "Vehicle", NavIcon.CAR),
    CODES("Diagnostics", "Codes", NavIcon.CODES),
    CARPLAY("CarPlay", "CarPlay", NavIcon.CARPLAY),
    SETTINGS("Settings", "Setup", NavIcon.SETTINGS),
    TOOLS("Tools", "Tools", NavIcon.TOOLS),
}

@Composable
fun MainScreen(onRequestPermissions: () -> Unit) {
    var pageIdx by rememberSaveable { mutableIntStateOf(0) }
    val page = Page.entries[pageIdx]
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxSize().background(DashColors.BgBrush)) {
        Row(Modifier.fillMaxSize()) {
            Rail(page) { p ->
                if (p == Page.CARPLAY) {
                    if (!CarPlay.launch(ctx)) scope.launch { snack.showSnackbar("ZLINK5 (CarPlay) isn't installed on this device") }
                } else pageIdx = p.ordinal
            }
            Column(Modifier.fillMaxSize()) {
                // An active warning takes the top bar's place, so no page loses height.
                val warns by Warnings.active.collectAsState()
                if (warns.isNotEmpty()) WarningBanner(warns) else TopBar(page.title)
                Box(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, bottom = 10.dp, top = 2.dp)) {
                    when (page) {
                        Page.DRIVE -> DriveScreen()
                        Page.PERF -> PerformanceScreen()
                        Page.ENGINE -> EngineScreen()
                        Page.TRIP -> TripScreen()
                        Page.CAR -> VehicleScreen()
                        Page.CODES -> CodesScreen()
                        Page.CARPLAY, Page.SETTINGS -> SettingsScreen(onRequestPermissions)
                        Page.TOOLS -> ToolsScreen()
                    }
                }
            }
        }
        // Night: the CAN box says the headlights are on, so dim the whole dash (touches pass through).
        val car by CarBus.state.collectAsState()
        val ws by Warnings.settings.collectAsState()
        if (ws.nightDim && car.headlights == true) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.38f)))
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter)) {
            Snackbar(it, containerColor = DashColors.PanelHi, contentColor = DashColors.Text)
        }
    }
}

@Composable
private fun Rail(selected: Page, onSelect: (Page) -> Unit) {
    Column(
        Modifier.fillMaxHeight().width(74.dp).background(DashColors.Panel).padding(vertical = 4.dp),
    ) {
        Page.entries.forEach { p ->
            val on = p == selected
            Row(
                Modifier.weight(1f).fillMaxWidth().clickable { onSelect(p) }
                    .background(if (on) DashColors.PanelHi else DashColors.Panel),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(3.dp).fillMaxHeight(0.7f).background(if (on) DashColors.Accent else DashColors.Panel))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    NavGlyph(p.icon, if (on) DashColors.AccentGlow else DashColors.Dim, Modifier.size(22.dp))
                    Spacer(Modifier.height(3.dp))
                    Text(p.label.uppercase(), fontSize = 9.sp, letterSpacing = 0.8.sp, maxLines = 1,
                        fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold,
                        color = if (on) DashColors.Text else DashColors.Dim)
                }
            }
        }
    }
}

@Composable
private fun WarningBanner(warns: List<Warning>) {
    val w = warns.first()
    // Critical ones blink slowly so they're seen out of the corner of an eye.
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(w.critical) { while (w.critical) { delay(600); on = !on }; on = true }
    val bg = if (w.critical) (if (on) DashColors.Bad else DashColors.AccentDeep) else DashColors.Warn
    Row(
        Modifier.fillMaxWidth().height(34.dp).background(bg).clickable { Warnings.snoozeAll() }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("⚠  " + w.title.uppercase(), fontSize = 16.sp, letterSpacing = 1.5.sp, fontFamily = DashFonts.Condensed,
            fontWeight = FontWeight.Bold, color = DashColors.Bg, maxLines = 1)
        Text(w.detail, fontSize = 15.sp, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold, color = DashColors.Bg,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (warns.size > 1) Text("+${warns.size - 1} more", fontSize = 13.sp, color = DashColors.Bg, fontWeight = FontWeight.Bold)
        Text("Tap to hide 10 min", fontSize = 11.sp, color = DashColors.Bg.copy(alpha = 0.75f), maxLines = 1)
    }
}

@Composable
private fun TopBar(title: String) {
    val state by ObdManager.state.collectAsState()
    val values by ObdManager.values.collectAsState()
    val imperial by ObdManager.imperial.collectAsState()
    val car by CarBus.state.collectAsState()
    val motion by Motion.state.collectAsState()
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val f = SimpleDateFormat("h:mm", Locale.US)
        while (true) { clock = f.format(Date()); delay(5_000) }
    }
    val (dot, text) = when (val s = state) {
        ConnState.Idle -> DashColors.Faint to "Not connected"
        is ConnState.Connecting -> DashColors.Warn to s.step
        is ConnState.WaitingForCar -> DashColors.Warn to "Waiting for car · ignition ON"
        is ConnState.Live -> DashColors.Good to s.adapter
        is ConnState.NotElm -> DashColors.Bad to "Adapter not supported"
        is ConnState.ObdIgnored -> DashColors.Bad to "Adapter ignores OBD"
        is ConnState.Failed -> DashColors.Bad to s.reason
    }
    // Outside temperature: the car's own reading from the CAN box, else the PCM's ambient sensor.
    val outside = car.outsideF?.let { f -> if (imperial) "%.0f°F".format(f) else "%.0f°C".format((f - 32) * 5 / 9) }
        ?: values["ambient"]?.let { c -> if (imperial) "%.0f°F".format(Units.cToF(c)) else "%.0f°C".format(c) }

    Row(
        Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(title.uppercase(), fontSize = 15.sp, letterSpacing = 2.sp, fontFamily = DashFonts.Condensed,
            fontWeight = FontWeight.Bold, color = DashColors.Text, maxLines = 1)
        motion.timers.running?.let {
            Text(it, fontSize = 13.sp, color = DashColors.AccentGlow, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.weight(1.4f, fill = false), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, fontSize = 12.sp, color = DashColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (outside != null) Text(outside, fontSize = 15.sp, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold, color = DashColors.Text)
        Text(clock, fontSize = 15.sp, fontFamily = DashFonts.Condensed, fontWeight = FontWeight.Bold, color = DashColors.Text)
    }
}
