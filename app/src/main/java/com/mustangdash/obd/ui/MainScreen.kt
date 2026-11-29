package com.mustangdash.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mustangdash.obd.obd.ConnState
import com.mustangdash.obd.obd.ObdManager

private data class Tab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("Dash", Icons.Filled.Home),
    Tab("Data", Icons.AutoMirrored.Filled.List),
    Tab("Codes", Icons.Filled.Warning),
    Tab("Trip", Icons.Filled.Place),
    Tab("Connect", Icons.Filled.Settings),
    Tab("Terminal", Icons.Filled.Build),
    Tab("Probe", Icons.Filled.Search),
)

@Composable
fun MainScreen(onRequestPermissions: () -> Unit) {
    val state by ObdManager.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Row(Modifier.fillMaxSize().background(DashColors.Bg)) {
        NavigationRail(containerColor = DashColors.Panel, modifier = Modifier.fillMaxHeight()) {
          // Scrollable so all tabs stay reachable on short 600px head-unit screens.
          Column(Modifier.verticalScroll(rememberScrollState())) {
            TABS.forEachIndexed { i, t ->
                NavigationRailItem(
                    selected = tab == i,
                    onClick = { tab = i },
                    icon = { Icon(t.icon, contentDescription = t.label) },
                    label = { Text(t.label, fontSize = 12.sp) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = DashColors.Accent,
                        selectedTextColor = DashColors.Accent,
                        indicatorColor = DashColors.PanelHi,
                        unselectedIconColor = DashColors.Dim,
                        unselectedTextColor = DashColors.Dim,
                    ),
                )
            }
          }
        }
        Column(Modifier.fillMaxSize()) {
            StatusBar(state)
            Box(Modifier.fillMaxSize().padding(10.dp)) {
                when (tab) {
                    0 -> DashboardScreen()
                    1 -> DataScreen()
                    2 -> CodesScreen()
                    3 -> TripScreen()
                    4 -> ConnectScreen(onRequestPermissions)
                    5 -> TerminalScreen()
                    else -> ProbeScreen()
                }
            }
        }
    }
}

@Composable
private fun StatusBar(state: ConnState) {
    val rate by ObdManager.pollRate.collectAsState()
    val vin by ObdManager.vin.collectAsState()
    val (color, text) = when (state) {
        ConnState.Idle -> DashColors.Dim to "Not connected"
        is ConnState.Connecting -> DashColors.Warn to state.step
        is ConnState.WaitingForCar -> DashColors.Warn to "Adapter ready (${state.adapter}) — waiting for car, turn ignition ON"
        is ConnState.Live -> DashColors.Good to "${state.adapter} · ${state.protocol}"
        is ConnState.NotElm -> DashColors.Bad to "Adapter not ELM327-compatible — see Terminal tab"
        is ConnState.ObdIgnored -> DashColors.Bad to "Adapter (${state.adapter}) ignores OBD requests at ${state.volts}V — not a real ELM327"
        is ConnState.Failed -> DashColors.Bad to state.reason
    }
    Row(
        Modifier.fillMaxWidth().background(DashColors.Panel).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, fontSize = 14.sp, color = DashColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        if (state is ConnState.Live) {
            vin?.let { Text("VIN $it", fontSize = 13.sp, color = DashColors.Dim) }
            Text("%.1f req/s".format(rate), fontSize = 13.sp, color = DashColors.Dim)
        }
    }
}
