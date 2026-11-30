package com.mustangdash.obd.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.content.SharedPreferences
import android.os.SystemClock
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.transport.BleTransport
import com.mustangdash.obd.transport.ClassicTransport
import com.mustangdash.obd.transport.ObdTransport
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.probe.CarBus
import com.mustangdash.obd.trip.TripLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class ConnState {
    data object Idle : ConnState()
    data class Connecting(val step: String) : ConnState()
    /** Link is up and the adapter speaks ELM327, but the car is not answering (ignition off?). */
    data class WaitingForCar(val adapter: String) : ConnState()
    data class Live(val adapter: String, val protocol: String) : ConnState()
    /** Link is up but the adapter never answered an ELM327 command (proprietary protocol?). */
    data class NotElm(val detail: String) : ConnState()
    /**
     * Adapter answers AT commands (ATZ, ATRV) but sends nothing at all back for OBD requests, even
     * with the engine running. A real ELM327 always answers (data, NO DATA, SEARCHING...). This is
     * what the Innova HT500 does: its ELM327 is only a facade over Innova's own protocol.
     */
    data class ObdIgnored(val adapter: String, val volts: Double) : ConnState()
    data class Failed(val reason: String) : ConnState()
}

data class FoundDevice(
    val name: String,
    val address: String,
    val type: Int,          // BluetoothDevice.DEVICE_TYPE_*
    val bonded: Boolean,
    val rssi: Int? = null,
    val seenInBleScan: Boolean = false,
) {
    val typeLabel: String get() = when (type) {
        BluetoothDevice.DEVICE_TYPE_LE -> "BLE"
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual"
        else -> if (seenInBleScan) "BLE" else "Unknown"
    }
    val looksLikeObd: Boolean get() =
        name.contains("OBD", true) || name.contains("ELM", true) || name.contains("VLINK", true) ||
            name.contains("Vgate", true) || name.contains("Innova", true) || name.contains("HT500", true)
}

data class Monitor(val name: String, val complete: Boolean)

/** Tire pressures in psi (HT500 service checks). Null = no reading. */
data class TireState(
    val lf: Double? = null,
    val rf: Double? = null,
    val lr: Double? = null,
    val rr: Double? = null,
    /** Wall-clock time of the last successful read. */
    val readAt: Long? = null,
    val reading: Boolean = false,
    val status: String = "Not read yet",
) {
    val any: Boolean get() = listOfNotNull(lf, rf, lr, rr).isNotEmpty()
}

data class DiagState(
    val loading: Boolean = false,
    val milOn: Boolean? = null,
    val storedCount: Int? = null,
    val codes: List<Dtc> = emptyList(),
    val monitors: List<Monitor> = emptyList(),
    val message: String? = null,
    val readAt: String? = null,
    /** Other modules' codes (HT500 module scan); the PCM's go in [codes]. */
    val modules: List<ModuleReport> = emptyList(),
    /** Module scan progress, e.g. "Scanning ABS (2 of 9)…". */
    val progress: String? = null,
)


@SuppressLint("MissingPermission")
object ObdManager {

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            // Never let a Bluetooth hiccup crash the head unit app.
            log("Unexpected error: ${t.message ?: t.javaClass.simpleName}")
        }
    )
    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private var btAdapter: BluetoothAdapter? = null

    private val _state = MutableStateFlow<ConnState>(ConnState.Idle)
    val state: StateFlow<ConnState> = _state.asStateFlow()

    /** Latest decoded values, metric, keyed by [Pid.key] plus derived keys (see [Derived]). */
    private val _values = MutableStateFlow<Map<String, Double>>(emptyMap())
    val values: StateFlow<Map<String, Double>> = _values.asStateFlow()

    /** PIDs the car said it supports (or Ford ones that answered). */
    private val _supported = MutableStateFlow<List<Pid>>(emptyList())
    val supported: StateFlow<List<Pid>> = _supported.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _devices = MutableStateFlow<List<FoundDevice>>(emptyList())
    val devices: StateFlow<List<FoundDevice>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _diag = MutableStateFlow(DiagState())
    val diag: StateFlow<DiagState> = _diag.asStateFlow()


    private val _tires = MutableStateFlow(TireState())
    val tires: StateFlow<TireState> = _tires.asStateFlow()
    @Volatile private var serviceRequested = false
    private var nextServiceAt = 0L

    private val _vin = MutableStateFlow<String?>(null)
    val vin: StateFlow<String?> = _vin.asStateFlow()

    private val _imperial = MutableStateFlow(true)
    val imperial: StateFlow<Boolean> = _imperial.asStateFlow()

    private val _pollRate = MutableStateFlow(0.0)
    /** Requests per second actually achieved, shown in the status bar. */
    val pollRate: StateFlow<Double> = _pollRate.asStateFlow()

    private var transport: ObdTransport? = null
    private var elm: Elm327? = null
    /** Set instead of [elm] when the adapter speaks Innova's protocol (HT500). */
    private var innova: InnovaDriver? = null
    /** Serializes stream start/stop with one-shot reads (diagnostics, terminal). */
    private val innovaOps = Mutex()
    /** Set after a one-shot read stopped the stream, so the stream loop restarts it. */
    @Volatile private var innovaRestart = false

    /**
     * Performance focus (the Performance page is open): stream only RPM, speed, throttle and MAF, with no
     * list swaps or tire reads, so speed updates ~2× as often and a launch is never cut by a data gap.
     */
    @Volatile var performanceFocus = false
        private set

    fun setPerformanceFocus(on: Boolean) {
        if (performanceFocus == on) return
        performanceFocus = on
        if (innova != null) { innovaRestart = true; log(if (on) "Performance focus: streaming RPM/speed/throttle/MAF only" else "Performance focus off") }
    }
    private var sessionJob: Job? = null
    private var isCan = false
    private var useResponseCountSuffix = true
    @Volatile private var pollPaused = false
    private var userDisconnected = false

    object Derived {
        const val ECONOMY = "d_economy"      // L/100km instantaneous
        const val FUEL_LPH = "d_fuel_lph"
        const val BOOST = "d_boost"          // kPa relative to baro (negative = vacuum)
        const val AFR = "d_afr"
        const val ADAPTER_V = "d_adapter_v"  // ATRV battery voltage
        const val GEAR = "d_gear"            // estimated gear 1-6 (absent when unknown)
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("obd", Context.MODE_PRIVATE)
        _imperial.value = prefs.getBoolean("imperial", true)
        btAdapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        registerBluetoothEventLogger()
        LogStore.write("Bluetooth: enabled=${btAdapter?.isEnabled} BLE feature=$hasBle saved adapter=$savedAddress")
    }

    /** Many head units (e.g. MT8227L "alps" boards) have no usable BLE; only Classic SPP works there. */
    private val hasBle: Boolean get() =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    /**
     * Logs every Bluetooth link event on the head unit, not just ours. If the OBD link drops right
     * when the phone connects for calls/music, this shows it.
     */
    private fun registerBluetoothEventLogger() {
        val actions = listOf(
            BluetoothDevice.ACTION_ACL_CONNECTED,
            BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED,
            BluetoothDevice.ACTION_ACL_DISCONNECTED,
            BluetoothDevice.ACTION_BOND_STATE_CHANGED,
            BluetoothAdapter.ACTION_STATE_CHANGED,
            BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothAdapter.ACTION_DISCOVERY_STARTED,
            BluetoothAdapter.ACTION_DISCOVERY_FINISHED,
            "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED",
            "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED",
            // Head units are the car side of a phone link: hands-free client / A2DP sink / PBAP client.
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED",
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED",
            "android.bluetooth.avrcp-controller.profile.action.CONNECTION_STATE_CHANGED",
            "android.bluetooth.pbapclient.profile.action.CONNECTION_STATE_CHANGED",
        )
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION")
                val d: BluetoothDevice? = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                val who = d?.let { "${try { it.name } catch (_: SecurityException) { null } ?: "?"} (${it.address})" } ?: ""
                val extras = i.extras?.keySet()?.filter { it != BluetoothDevice.EXTRA_DEVICE }
                    ?.joinToString(" ") { k -> "${k.substringAfterLast('.')}=${i.extras?.get(k)}" }.orEmpty()
                val msg = "BT event: ${i.action?.substringAfterLast('.')} $who $extras".trim()
                // ACL drops are what we care about; show those in the Terminal too, the rest file-only.
                if (i.action?.contains("ACL") == true || i.action?.contains("CONNECTION_STATE") == true) log(msg)
                else LogStore.write(msg)
            }
        }
        val f = IntentFilter().apply { actions.forEach { addAction(it) } }
        try {
            ContextCompat.registerReceiver(appContext, r, f, ContextCompat.RECEIVER_EXPORTED)
        } catch (t: Throwable) {
            LogStore.write("Could not register Bluetooth event logger: $t")
        }
    }

    fun setImperial(v: Boolean) {
        _imperial.value = v
        prefs.edit().putBoolean("imperial", v).apply()
    }

    val savedAddress: String? get() = prefs.getString("addr", null)

    fun log(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        _log.update { (it + "$ts  $msg").takeLast(800) }
        LogStore.write(msg)
    }

    /** File-only: raw adapter bytes. */
    private fun trace(msg: String) = LogStore.write(msg)

    fun clearLog() { _log.value = emptyList() }

    // ---------------------------------------------------------------- device discovery

    fun bluetoothReady(): Boolean = btAdapter?.isEnabled == true

    fun refreshBonded() {
        val a = btAdapter ?: return
        val bonded = try { a.bondedDevices.orEmpty() } catch (_: SecurityException) { emptySet() }
        _devices.update { cur ->
            val map = cur.associateBy { it.address }.toMutableMap()
            for (d in bonded) {
                val old = map[d.address]
                map[d.address] = FoundDevice(
                    name = d.name ?: old?.name ?: d.address, address = d.address, type = d.type,
                    bonded = true, rssi = old?.rssi, seenInBleScan = old?.seenInBleScan == true,
                )
            }
            sortDevices(map.values)
        }
    }

    /**
     * OBD-looking names first, otherwise in the order they were found. Not by signal strength: rows that
     * re-sort mid-discovery move under the user's finger (22:04 on the car a tap meant for OBDII hit a phone).
     */
    private fun sortDevices(c: Collection<FoundDevice>) =
        c.sortedWith(compareByDescending<FoundDevice> { it.looksLikeObd })

    private fun onDeviceFound(d: BluetoothDevice, advName: String?, rssi: Int?, viaBle: Boolean) {
        val name = advName ?: d.name ?: return  // skip nameless beacons
        _devices.update { cur ->
            val map = cur.associateBy { it.address }.toMutableMap()
            val old = map[d.address]
            map[d.address] = FoundDevice(
                name = name, address = d.address, type = d.type,
                bonded = d.bondState == BluetoothDevice.BOND_BONDED, rssi = rssi ?: old?.rssi,
                seenInBleScan = viaBle || old?.seenInBleScan == true,
            )
            sortDevices(map.values)
        }
        maybeAutoConnect(d, name)
    }

    private var modernScanFailed: CompletableDeferred<Int>? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            onDeviceFound(result.device, result.scanRecord?.deviceName, result.rssi, viaBle = true)
        }

        override fun onScanFailed(errorCode: Int) {
            val why = when (errorCode) {
                1 -> "already started"
                2 -> "app registration failed"
                3 -> "internal Bluetooth error"
                4 -> "BLE scanning not supported by this hardware"
                5 -> "out of hardware resources"
                6 -> "scanning too frequently"
                else -> "unknown"
            }
            log("BLE scan failed: $errorCode ($why)")
            modernScanFailed?.complete(errorCode)
        }
    }

    @Suppress("DEPRECATION")
    private val legacyLeCallback = BluetoothAdapter.LeScanCallback { device, rssi, _ ->
        onDeviceFound(device, null, rssi, viaBle = true)
    }
    private var legacyScanRunning = false

    private var discoveryReceiver: BroadcastReceiver? = null
    private var scanJob: Job? = null
    private var envLogged = false

    private fun logEnvironment() {
        if (envLogged) return
        envLogged = true
        val pm = appContext.packageManager
        val a = btAdapter
        log("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        log("Bluetooth: enabled=${a?.isEnabled} BLE feature=${pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)} " +
            "leScanner=${a?.bluetoothLeScanner != null} name=${try { a?.name } catch (_: SecurityException) { "?" }}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            log("BLE caps: 2M PHY=${a?.isLe2MPhySupported} extended adv=${a?.isLeExtendedAdvertisingSupported}")
        }
    }

    /**
     * Finds adapters. Tries, in order: the modern BLE scanner, the legacy BLE scan API (some head
     * unit stacks only implement that one), then classic Bluetooth discovery (which on dual-mode
     * chips also reports BLE devices).
     */
    fun startScan(durationMs: Long = 15_000) {
        val a = btAdapter ?: run { log("No Bluetooth adapter"); return }
        if (_scanning.value) return
        logEnvironment()
        refreshBonded()
        if (!a.isEnabled) { log("Bluetooth is off"); return }
        _scanning.value = true
        scanJob?.cancel()
        if (!hasBle) {
            log("This head unit has no Bluetooth LE; using classic discovery only")
            scanJob = scope.launch {
                startClassicDiscovery(a)
                delay(durationMs)
                stopScan()
            }
            return
        }
        scanJob = scope.launch {
            val failed = CompletableDeferred<Int>()
            modernScanFailed = failed
            val scanner = a.bluetoothLeScanner
            if (scanner == null) failed.complete(-1)
            else try {
                log("Scanning (BLE)…")
                scanner.startScan(scanCallback)
            } catch (e: Throwable) {
                log("BLE scan threw: ${e.message}")
                failed.complete(-2)
            }
            if (withTimeoutOrNull(2_000) { failed.await() } != null) {
                try { scanner?.stopScan(scanCallback) } catch (_: Throwable) {}
                @Suppress("DEPRECATION")
                legacyScanRunning = try { a.startLeScan(legacyLeCallback) } catch (_: Throwable) { false }
                log(if (legacyScanRunning) "Fallback: legacy BLE scan started" else "Fallback: legacy BLE scan also refused")
                if (!legacyScanRunning) startClassicDiscovery(a)
            }
            delay(durationMs)
            stopScan()
            if (_devices.value.none { it.looksLikeObd }) {
                log("Scan finished, no OBD adapter seen. If this keeps happening, try 'Restart Bluetooth', " +
                    "or enter the adapter's address manually.")
            }
        }
    }

    private fun startClassicDiscovery(a: BluetoothAdapter) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action != BluetoothDevice.ACTION_FOUND) return
                @Suppress("DEPRECATION")
                val d: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
                val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt().takeIf { it != Short.MIN_VALUE.toInt() }
                onDeviceFound(d, i.getStringExtra(BluetoothDevice.EXTRA_NAME), rssi, viaBle = false)
            }
        }
        ContextCompat.registerReceiver(appContext, r, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
        discoveryReceiver = r
        val ok = try { a.startDiscovery() } catch (_: Throwable) { false }
        log(if (ok) "Fallback: classic Bluetooth discovery started" else "Classic discovery refused too")
    }

    fun stopScan() {
        val a = btAdapter
        try { a?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Throwable) {}
        if (legacyScanRunning) {
            @Suppress("DEPRECATION")
            try { a?.stopLeScan(legacyLeCallback) } catch (_: Throwable) {}
            legacyScanRunning = false
        }
        discoveryReceiver?.let {
            try { a?.cancelDiscovery() } catch (_: Throwable) {}
            try { appContext.unregisterReceiver(it) } catch (_: Throwable) {}
        }
        discoveryReceiver = null
        _scanning.value = false
    }

    /** Turns Bluetooth off and on again; clears "internal error" scan failures on many head units. */
    @Suppress("DEPRECATION")
    fun restartBluetooth() {
        val a = btAdapter ?: return
        scope.launch {
            disconnect()
            stopScan()
            log("Restarting Bluetooth…")
            val off = try { a.disable() } catch (e: Throwable) { log("Can't toggle Bluetooth: ${e.message}"); return@launch }
            if (!off) { log("System refused to turn Bluetooth off; toggle it manually in Settings"); return@launch }
            withTimeoutOrNull(8_000) { while (a.state != BluetoothAdapter.STATE_OFF) delay(200) }
            a.enable()
            val on = withTimeoutOrNull(10_000) { while (a.state != BluetoothAdapter.STATE_ON) delay(200); true }
            log(if (on == true) "Bluetooth back on" else "Bluetooth didn't come back on — check Settings")
            if (on == true) { delay(1_500); userDisconnected = false; autoStartOrScan() }
        }
    }

    private fun autoStartOrScan() {
        val saved = savedAddress
        if (saved != null) connect(saved, preferBle = prefs.getBoolean("ble", true), why = "after Bluetooth restart") else startScan()
    }

    /** Connect without scanning, e.g. with an address read off a phone BLE scanner app. */
    fun connectManual(address: String): Boolean {
        val addr = address.trim().uppercase().replace('-', ':')
        if (!BluetoothAdapter.checkBluetoothAddress(addr)) {
            log("'$address' isn't a Bluetooth address (format AA:BB:CC:DD:EE:FF)")
            return false
        }
        connect(addr, preferBle = true, why = "typed address")
        return true
    }

    /** First launch convenience: connect to the first device named like an OBD adapter. */
    private fun maybeAutoConnect(d: BluetoothDevice, name: String) {
        val saved = savedAddress
        val want = if (saved != null) d.address == saved else name.equals("OBDII", true)
        if (want && (_state.value is ConnState.Idle || _state.value is ConnState.Failed) && !userDisconnected) {
            stopScan()
            connect(d.address, preferBle = true, why = "auto: found $name")
        }
    }

    // ---------------------------------------------------------------- connection

    /** Called on app start: reconnect to the last adapter if there is one, else scan for "OBDII". */
    fun autoStart() {
        if (_state.value !is ConnState.Idle) return
        val saved = savedAddress
        if (saved != null) connect(saved, preferBle = prefs.getBoolean("ble", true), why = "auto: last adapter") else startScan()
    }

    /** The transport of a connect attempt still in progress (closed when a new connect starts). */
    @Volatile private var connecting: ObdTransport? = null

    /** [why] goes to the log, so a stray connect (e.g. to a phone) can be traced to its cause. */
    fun connect(address: String, preferBle: Boolean, why: String = "picked in Setup") {
        val a = btAdapter ?: run { _state.value = ConnState.Failed("No Bluetooth on this device"); return }
        userDisconnected = false
        val old = sessionJob
        old?.cancel()
        connecting?.close()   // a blocking SPP connect only ends when its socket closes
        transport?.close()
        stopScan()
        log("Connect to $address ($why)")
        sessionJob = scope.launch {
            // Never run two connect loops at once (22:07 on the car: two loops paged the adapter together).
            old?.join()
            val device = a.getRemoteDevice(address)
            val order = when {
                !hasBle -> listOf(false)
                device.type == BluetoothDevice.DEVICE_TYPE_LE -> listOf(true)
                device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC -> listOf(false)
                else -> if (preferBle) listOf(true, false) else listOf(false, true)
            }
            var attempt = 0
            while (isActive && !userDisconnected) {
                // The Dynavin turns its own Bluetooth off and on when a phone connects or disconnects
                // (seen in the 2026-11-29 logs, once for over a minute). Don't burn retries while it's
                // off; reconnect as soon as it's back.
                if (!a.isEnabled) {
                    log("Bluetooth is off (the head unit restarts it around phone connects); waiting for it")
                    _state.value = ConnState.Connecting("Waiting for Bluetooth to come back on…")
                    while (isActive && !userDisconnected && !a.isEnabled) delay(300)
                    if (userDisconnected) break
                    log("Bluetooth is back on; reconnecting")
                    delay(1_500)   // let the stack finish starting before paging the adapter
                    attempt = 0
                }
                var linked = false
                for (ble in order) {
                    _state.value = ConnState.Connecting(if (ble) "Connecting (BLE)…" else "Connecting (Classic)…")
                    val t: ObdTransport = if (ble) BleTransport(appContext, device, ::log) else ClassicTransport(a, device, ::log)
                    connecting = t
                    try {
                        t.connect()
                    } catch (e: TimeoutCancellationException) {
                        log("Connect timed out")
                        t.close()
                        continue
                    } catch (e: CancellationException) {
                        t.close(); throw e
                    } catch (e: Throwable) {
                        // The channel-1 fallback goes through reflection: log the real cause, not InvocationTargetException.
                        val why = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                        log("Connect failed: ${why.message ?: why.javaClass.simpleName}" + if (!a.isEnabled) " (Bluetooth is off)" else "")
                        t.close()
                        continue
                    }
                    connecting = null
                    transport = t
                    prefs.edit().putString("addr", address).putBoolean("ble", ble).apply()
                    linked = true
                    val dropped = try {
                        runSession(t)
                    } catch (e: TimeoutCancellationException) {
                        log("Session timeout: ${e.message}"); true
                    } catch (e: CancellationException) {
                        t.close(); throw e
                    } catch (e: Throwable) {
                        log("Session error: ${e.message ?: e.javaClass.simpleName}"); true
                    }
                    if (!dropped) return@launch     // NotElm: keep link open so the Terminal tab works
                    t.close()
                    break
                }
                if (userDisconnected) break
                // A session that ran and then dropped starts the back-off over: retry quickly.
                if (linked) attempt = 0 else attempt++
                if (!linked) _state.value = ConnState.Failed("Could not reach adapter (attempt $attempt). Retrying…")
                val wait = if (attempt < 5) 3_000L else 10_000L
                val until = SystemClock.elapsedRealtime() + wait
                while (SystemClock.elapsedRealtime() < until && a.isEnabled) delay(200)  // stop waiting if BT drops
            }
        }
    }

    fun disconnect() {
        userDisconnected = true
        sessionJob?.cancel()
        connecting?.close()
        connecting = null
        transport?.close()
        transport = null
        elm = null
        innova = null
        _state.value = ConnState.Idle
    }

    fun forgetDevice() {
        disconnect()
        prefs.edit().remove("addr").apply()
    }

    /**
     * Runs init + polling on a connected link. Returns true if the link dropped (caller should
     * reconnect), false if we deliberately stopped (adapter is not ELM327).
     */
    private suspend fun runSession(t: ObdTransport): Boolean {
        var dropped = false
        var elmRef: Elm327? = null
        val inn = InnovaDriver(t, ::log, ::trace)
        t.onDisconnected = { reason ->
            dropped = true
            log("Link lost: $reason")
            inn.onLinkLost(reason)
            elmRef?.onLinkLost(reason)
        }
        _state.value = ConnState.Connecting("Talking to adapter…")

        // Innova HT500: its ELM327 side is fake, the real data comes over Innova's own protocol.
        inn.attach()
        tryInnova(inn, t.kind)?.let { fw -> return runInnovaSession(inn, fw, t.kind) { dropped } }
        if (dropped) return true
        flushElmLine(t)

        val e = Elm327(t, ::log, ::trace)
        elmRef = e
        elm = e
        val id = identifyAdapter(e)
        if (id == null) {
            val hex = e.lastRawHex.trim()
            _state.value = ConnState.NotElm(
                if (hex.isEmpty()) "Connected, but the adapter sent nothing back to ELM327 commands."
                else "Connected, but the adapter replied with non-ELM data: $hex"
            )
            log("Adapter did not answer ATZ/ATI. It probably uses a proprietary protocol (Innova/RepairSolutions).")
            log("Use the Terminal tab to experiment, or use a standard ELM327 adapter.")
            return false
        }
        log("Adapter: $id")

        try {
            for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) e.send(cmd)
        } catch (ex: Throwable) {
            if (ex is CancellationException && ex !is TimeoutCancellationException) throw ex
            log("Init command failed: ${ex.message}")
            return true
        }

        // Wait for the car (ignition on).
        var silentTries = 0
        var explained = false
        while (!dropped) {
            val volts = readAdapterVoltage(e)
            if (_state.value !is ConnState.ObdIgnored) _state.value = ConnState.Connecting("Searching for vehicle protocol…")
            val ok = try { discoverVehicle(e) } catch (ex: TimeoutCancellationException) { false }
            if (ok) break
            // A real ELM327 always says *something* to 0100 (SEARCHING / NO DATA / UNABLE TO CONNECT).
            // Total silence with the alternator charging means the adapter isn't really an ELM327.
            if (e.lastRawHex.isBlank()) silentTries++ else silentTries = 0
            if (silentTries >= 2 && volts != null && volts >= 13.0) {
                _state.value = ConnState.ObdIgnored(id, volts)
                if (!explained) {
                    explained = true
                    log("Adapter answered ATZ/ATRV but sent 0 bytes back to 0100 twice while the engine is running " +
                        "(${volts}V). It is not a real ELM327: its OBD side only speaks Innova's private protocol. " +
                        "Retrying every 30s; see the Probe tab.")
                }
                // Maybe the Innova side wakes up after an ATZ: try it again before waiting.
                inn.attach()
                tryInnova(inn, t.kind)?.let { fw -> elm = null; return runInnovaSession(inn, fw, t.kind) { dropped } }
                flushElmLine(t)
                e.attach()
                delay(30_000)
            } else {
                _state.value = ConnState.WaitingForCar(id)
                delay(5_000)
            }
        }
        if (dropped) return true

        val proto = try { e.send("ATDP").firstOrNull() ?: "?" } catch (_: Throwable) { "?" }
        _state.value = ConnState.Live(id, proto.removePrefix("AUTO, "))
        scope.launch { readVin(e) }

        return pollLoop(e) { dropped }
    }

    private suspend fun identifyAdapter(e: Elm327): String? {
        for ((cmd, timeout) in listOf("ATZ" to 4_000L, "ATI" to 2_000L, "ATI" to 2_000L)) {
            try {
                val r = e.send(cmd, timeout)
                val id = r.firstOrNull { it.contains("ELM", true) || it.contains("OBD", true) || it.contains("STN", true) }
                if (id != null) return id
                if (r.isNotEmpty()) return r.last()   // answered with a prompt — ELM-ish enough
            } catch (_: TimeoutCancellationException) {
            }
        }
        return null
    }

    private suspend fun readAdapterVoltage(e: Elm327): Double? {
        try {
            val v = e.send("ATRV").firstOrNull()?.removeSuffix("V")?.toDoubleOrNull()
            if (v != null) putValue(Derived.ADAPTER_V, v)
            return v
        } catch (_: TimeoutCancellationException) {
            return null
        }
    }

    /** Sends 0100 (protocol auto-search), reads supported-PID bitmaps. */
    private suspend fun discoverVehicle(e: Elm327): Boolean {
        val first = query(e, "0100", timeoutMs = 12_000) ?: return false
        val dpn = try { e.send("ATDPN").firstOrNull().orEmpty().removePrefix("A") } catch (_: Throwable) { "" }
        isCan = dpn.firstOrNull() in '6'..'9' || dpn.firstOrNull() in 'A'..'C'
        if (isCan) {
            // Talk to the PCM directly: required for Ford mode 22 PIDs, and avoids replies from other modules.
            val r = try { e.send("ATSH7E0") } catch (_: Throwable) { listOf("?") }
            if (r.any { it.contains("?") }) log("Adapter rejected ATSH; Ford PIDs disabled")
        }
        val supportedNums = mutableSetOf<Int>()
        var bitmap: IntArray? = first
        var base = 0
        while (bitmap != null && bitmap.size >= 4) {
            for (i in 0 until 32) {
                if ((bitmap[i / 8] shr (7 - i % 8)) and 1 == 1) supportedNums += base + i + 1
            }
            if (!supportedNums.contains(base + 0x20) || base >= 0xA0) break
            base += 0x20
            bitmap = query(e, "01%02X".format(base))
        }
        log("Car supports mode 01 PIDs: " + supportedNums.sorted().joinToString(" ") { "%02X".format(it) })

        val list = Pids.standard.filter { it.pidNumber in supportedNums }.toMutableList()
        if (isCan) {
            for (p in Pids.ford) {
                val data = query(e, p.request)
                if (data != null && p.decode(data) != null) list += p else log("${p.name}: not supported by this PCM")
            }
        }
        _supported.value = list
        return true
    }

    /**
     * Sends an OBD request and returns the data bytes after the echoed header, or null if the
     * ECU did not answer / answered negatively.
     */
    private suspend fun query(e: Elm327, req: String, timeoutMs: Long = 2_500): IntArray? {
        val mode = req.substring(0, 2).toInt(16)
        val echo = req.substring(2).chunked(2).map { it.toInt(16) }
        val withCount = useResponseCountSuffix && mode in listOf(0x01, 0x22) && isCan
        val lines = try {
            e.send(if (withCount) req + "1" else req, timeoutMs)
        } catch (ex: TimeoutCancellationException) {
            return null
        }
        if (withCount && lines.any { it.trim() == "?" }) {
            log("Adapter doesn't support response-count suffix; disabling")
            useResponseCountSuffix = false
            return query(e, req, timeoutMs)
        }
        for (bytes in Elm327.parseLines(lines)) {
            val b = bytes.map { it.toInt() and 0xFF }
            if (b.size >= 1 + echo.size && b[0] == mode + 0x40 && b.subList(1, 1 + echo.size) == echo) {
                return b.drop(1 + echo.size).toIntArray()
            }
        }
        return null
    }

    // ---------------------------------------------------------------- Innova protocol (HT500)

    /** Returns the adapter's firmware versions if it answers Innova's version command. */
    private suspend fun tryInnova(d: InnovaDriver, kind: String): List<String>? {
        repeat(2) {
            d.probe()?.let { fw ->
                log("Adapter speaks Innova's protocol over $kind (firmware ${fw.joinToString(" / ")})")
                return fw
            }
        }
        log("No answer to Innova's version command over $kind; trying ELM327")
        return null
    }

    /**
     * An ELM327 buffers everything up to a CR, so the binary Innova probe would be glued onto the
     * next AT command. A lone CR ends that line (the ELM answers '?') before the ELM driver starts.
     */
    private suspend fun flushElmLine(t: ObdTransport) {
        try { t.write("\r".toByteArray(Charsets.US_ASCII)) } catch (ex: Throwable) {
            if (ex is CancellationException) throw ex
        }
        delay(400)
    }

    private data class StreamMode(val intervalMs: Int) {
        override fun toString() = "$intervalMs ms"
    }

    /**
     * RepairSolutions2 used 100 ms. 50 ms gives ~10 values/s on the car. Repeating RPM/speed in the list does
     * nothing: the adapter drops duplicates (every PID came equally often in the 2026-11-29 drives), so a PID
     * updates once per list cycle (~95 ms per entry) and the way to faster speed is a shorter list.
     */
    private val STREAM_MODES = listOf(StreamMode(50), StreamMode(100))

    private suspend fun runInnovaSession(d: InnovaDriver, fw: List<String>, kind: String, isDropped: () -> Boolean): Boolean {
        elm = null
        innova = d
        val id = "HT500 (Innova ${fw.firstOrNull() ?: "?"})"
        try {
            // After a reconnect the adapter may still be streaming for the previous link.
            d.stopStream()
            d.batteryVolts()?.let { putValue(Derived.ADAPTER_V, it); log("Battery %.2f V".format(Locale.US, it)) }
            d.readVin()?.let { _vin.value = it; log("VIN $it") }

            if (!innovaLinkToCar(d, id, isDropped)) return true

            val nums = d.supportedPids()
            if (nums == null) log("Adapter sent no supported-PID list; using a default set")
            else log("Car supports mode 01 PIDs: " + nums.sorted().joinToString(" ") { "%02X".format(it) })
            val have = (nums ?: StreamPlan.DEFAULT_PIDS).toSet()
            _supported.value = Pids.standard.filter { it.mode == 0x01 && it.pidBytes == 1 && it.pidNumber in have }
            _state.value = ConnState.Live(id, "Innova protocol over $kind")
            return innovaStreamLoop(d, id, isDropped)
        } finally {
            innova = null
        }
    }

    /** Link-up steps; repeats every 5 s until the car answers (ignition on) or the link drops. */
    private suspend fun innovaLinkToCar(d: InnovaDriver, id: String, isDropped: () -> Boolean): Boolean {
        var tries = 0
        while (!isDropped()) {
            _state.value = ConnState.Connecting("Adapter ready, connecting to the car…")
            if (d.linkToCar()) { log("Adapter reached the car"); return true }
            if (tries++ == 0) log("Adapter couldn't reach the car yet (ignition off?). Retrying every 5 s.")
            d.batteryVolts()?.let { putValue(Derived.ADAPTER_V, it) }
            _state.value = ConnState.WaitingForCar(id)
            delay(5_000)
        }
        return false
    }

    private suspend fun innovaStreamLoop(d: InnovaDriver, id: String, isDropped: () -> Boolean): Boolean {
        val pids = _supported.value
        val byNum = pids.associateBy { it.pidNumber }
        val fast = pids.filter { it.fast }.map { it.pidNumber }
        val slow = pids.filterNot { it.fast }.map { it.pidNumber }
        val lastFrame = AtomicLong(SystemClock.elapsedRealtime())
        val totalFrames = AtomicLong(0)
        var frames = 0
        d.onLive = { pid, data ->
            lastFrame.set(SystemClock.elapsedRealtime())
            totalFrames.incrementAndGet()
            frames++
            byNum[pid]?.let { p -> p.decode(data)?.let { v -> putValue(p.key, v) } }
        }
        log("Live streaming started: ${fast.size} fast PIDs + rotating ${slow.size} slow ones")
        nextServiceAt = SystemClock.elapsedRealtime() + 20_000
        var slowRound = 0
        var focusRound = 0
        var cycle = 0
        var startFailures = 0
        var rateT0 = SystemClock.elapsedRealtime()
        var lastTripT = rateT0

        // Fastest first; drop to the next one if the adapter rejects a list or sends nothing.
        var modeIdx = 0
        try {
            while (!isDropped()) {
                val mode = STREAM_MODES[modeIdx]
                // Performance focus alternates a 60 s short-list window with one normal 15 s window, so coolant,
                // trans and voltage (and their warnings) keep updating while the Performance page stays open.
                if (!performanceFocus) focusRound = 0
                val focus = StreamPlan.focusWindow(performanceFocus, focusRound)
                val list = StreamPlan.list(focus, fast, slow, slowRound, byNum.keys)
                val started = innovaOps.withLock { d.startStream(list, mode.intervalMs) }
                if (started == null && modeIdx < STREAM_MODES.lastIndex) {
                    modeIdx++
                    log("Stream mode rejected; falling back to ${STREAM_MODES[modeIdx]}")
                    continue
                }
                if (!focus) slowRound++
                if (started != true) {
                    if (++startFailures >= 3) {
                        log("Adapter won't start streaming; re-linking to the car")
                        if (!innovaLinkToCar(d, id, isDropped)) return true
                        _state.value = ConnState.Live(id, (state.value as? ConnState.Live)?.protocol ?: "Innova protocol")
                        startFailures = 0
                    }
                    delay(1_000)
                    continue
                }
                startFailures = 0
                innovaRestart = false
                val windowStart = SystemClock.elapsedRealtime()
                lastFrame.set(windowStart)
                val framesAtStart = totalFrames.get()
                // Long windows: each list swap costs ~1 s with no data.
                val windowEnd = windowStart + StreamPlan.windowMs(focus, slow.isNotEmpty())
                var carGone = false
                var downgraded = false
                // During a timed run, keep the current list (a swap costs ~1 s of data). In focus, also while armed,
                // for up to 3 more minutes (a long idle with the page open still gets coolant/trans updates).
                fun hold(now: Long) = StreamPlan.hold(now, windowEnd, Motion.runActive, focus, Motion.launchArmed)
                while (!isDropped() && !innovaRestart && hold(SystemClock.elapsedRealtime())) {
                    delay(250)
                    val now = SystemClock.elapsedRealtime()
                    val dt = (now - lastTripT) / 1000.0
                    lastTripT = now
                    updateDerived(dt)
                    if (now - rateT0 >= 2_000) {
                        _pollRate.value = frames * 1000.0 / (now - rateT0)
                        frames = 0; rateT0 = now
                    }
                    // A faster mode that the adapter accepts but never streams: step down instead of
                    // treating it as the car going away.
                    if (totalFrames.get() == framesAtStart && now - windowStart > 4_000 && modeIdx < STREAM_MODES.lastIndex) {
                        modeIdx++
                        log("No data in ${STREAM_MODES[modeIdx - 1]}; falling back to ${STREAM_MODES[modeIdx]}")
                        downgraded = true
                        break
                    }
                    if (now - lastFrame.get() > 8_000) { carGone = true; break }
                }
                if (isDropped()) break
                val secs = (SystemClock.elapsedRealtime() - windowStart) / 1000.0
                val got = totalFrames.get() - framesAtStart
                val msg = "Stream window: %d values in %.1f s (%.1f/s), %s, list %s".format(
                    Locale.US, got, secs, got / secs, mode, list.joinToString(" ") { "%02X".format(it) })
                if (cycle < 3 || downgraded) log(msg) else trace(msg)
                innovaOps.withLock {
                    d.stopStream()
                    if (cycle % 6 == 0) d.batteryVolts()?.let { putValue(Derived.ADAPTER_V, it) }
                    // Tire/trans reads pause live data ~15 s: while stopped (or once 10 min overdue), never mid-run.
                    if (StreamPlan.serviceNow(SystemClock.elapsedRealtime(), nextServiceAt, serviceRequested, carGone,
                            Motion.runActive, _values.value["speed"], performanceFocus))
                        readServiceChecks(d, tires = StreamPlan.serviceReadsTires(serviceRequested, _values.value["speed"]))
                }
                if (performanceFocus && !innovaRestart) focusRound++
                cycle++
                if (carGone) {
                    log("No live data for 8 s (ignition off?)")
                    _pollRate.value = 0.0
                    // Don't leave the last RPM/speed on the gauges with the engine off; temps and fuel level stay.
                    val gone = pids.filter { it.fast }.map { it.key }.toSet() +
                        setOf(Derived.ECONOMY, Derived.FUEL_LPH, Derived.BOOST, Derived.AFR, Derived.GEAR)
                    _values.update { it - gone }
                    if (!innovaLinkToCar(d, id, isDropped)) return true
                    _state.value = ConnState.Live(id, (state.value as? ConnState.Live)?.protocol ?: "Innova protocol")
                }
            }
        } finally {
            d.onLive = null
        }
        return true
    }

    /** Check-engine light (PID 01 byte A bit 7), so the warning banner notices a new MIL without a code read. */
    private suspend fun readMil(d: InnovaDriver) {
        d.readOnce(0x01)?.takeIf { it.isNotEmpty() }?.let { a ->
            val mil = a[0] and 0x80 != 0
            if (_diag.value.milOn != mil) log("Check-engine light ${if (mil) "ON" else "off"} (${a[0] and 0x7F} stored codes)")
            _diag.update { it.copy(milOn = mil, storedCount = a[0] and 0x7F) }
        }
    }

    /** Asks the stream loop to read the tire pressures (and trans temp) at the next pause, soon. */
    fun refreshTires() {
        if (innova == null) { _tires.update { it.copy(status = "Connect to the HT500 to read tire pressures") }; return }
        serviceRequested = true
        innovaRestart = true
        _tires.update { it.copy(reading = true, status = "Reading…") }
    }

    /**
     * Tire pressures and trans temp through the HT500's service-check reads (~3 s each, the first up to ~12 s). Runs
     * between stream windows with the stream stopped: every 5 min, or 2 min while the sensors haven't reported.
     * With [tires] false (the overdue read while moving) only trans temp and the check-engine light are read, so
     * live data pauses ~3-12 s (the first item of a read is the slow one) instead of 16-31 s; tires wait for the next stop.
     */
    private suspend fun readServiceChecks(d: InnovaDriver, tires: Boolean = true) {
        serviceRequested = false
        val t0 = SystemClock.elapsedRealtime()
        d.tryRequest(InnovaProtocol.CMD_CLEAR_PIDS)
        if (!tires) {
            val tft = d.serviceValue(InnovaProtocol.ITEM_TRANS_TEMP)?.let { it / 16.0 }?.takeIf { it in -40.0..160.0 }
            tft?.let { putValue("ford_tft", it) }
            readMil(d)
            // Tires at the next stop; if the drive goes on, trans again once the usual overdue time has passed.
            nextServiceAt = SystemClock.elapsedRealtime()
            log("Trans check while moving in %.1f s: %s".format(Locale.US, (SystemClock.elapsedRealtime() - t0) / 1000.0,
                tft?.let { "%.1f °C".format(Locale.US, it) } ?: "n/a"))
            return
        }
        _tires.update { it.copy(reading = true, status = "Reading…") }
        fun psi(raw: Double?) = raw?.let { it / 20.0 }?.takeIf { it in 1.0..80.0 }
        val lf = psi(d.serviceValue(InnovaProtocol.ITEM_TIRE_LF))
        // Sensors asleep (car not driven yet): the adapter refuses at once, so don't ask for the rest.
        val rf = if (lf == null) null else psi(d.serviceValue(InnovaProtocol.ITEM_TIRE_RF))
        val lr = if (lf == null) null else psi(d.serviceValue(InnovaProtocol.ITEM_TIRE_LR))
        val rr = if (lf == null) null else psi(d.serviceValue(InnovaProtocol.ITEM_TIRE_RR))
        val tft = d.serviceValue(InnovaProtocol.ITEM_TRANS_TEMP)?.let { it / 16.0 }?.takeIf { it in -40.0..160.0 }
        tft?.let { putValue("ford_tft", it) }
        readMil(d)
        val got = listOfNotNull(lf, rf, lr, rr).isNotEmpty()
        _tires.update {
            if (got) TireState(lf, rf, lr, rr, System.currentTimeMillis(), false, "OK")
            else it.copy(reading = false, status = if (it.any) "Last reading kept (sensors not reporting now)"
                else "Sensors not reporting yet: they wake up after driving a few minutes")
        }
        nextServiceAt = SystemClock.elapsedRealtime() + if (got) 5 * 60_000 else 2 * 60_000
        log("Service checks in %.1f s: tires %s, trans %s".format(Locale.US, (SystemClock.elapsedRealtime() - t0) / 1000.0,
            if (got) listOf(lf, rf, lr, rr).joinToString("/") { v -> v?.let { "%.1f".format(Locale.US, it) } ?: "-" } else "n/a",
            tft?.let { "%.1f °C".format(Locale.US, it) } ?: "n/a"))
    }

    /** Modules that didn't answer this session, so later scans skip them (each costs ~5.5 s). */
    private val absentModules = mutableSetOf<Int>()

    /**
     * HT500 diagnostics: MIL + monitors (PID 01), then every module's trouble codes through the module scan
     * (`80` sub 03 list, sub 05 per module; read-only, see docs/innova-protocol.md). Live data pauses meanwhile.
     */
    private fun innovaDiagnostics(d: InnovaDriver) {
        scope.launch {
            _diag.update { it.copy(loading = true, message = null, progress = "Reading check-engine status…") }
            try {
                innovaRestart = true   // the stream loop pauses at the lock until the scan is done
                innovaOps.withLock {
                    d.stopStream()
                    val status = d.readOnce(0x01)
                    _diag.update {
                        it.copy(milOn = status?.let { s -> s.isNotEmpty() && s[0] and 0x80 != 0 },
                            storedCount = status?.takeIf { s -> s.isNotEmpty() }?.let { s -> s[0] and 0x7F },
                            monitors = status?.let { s -> parseMonitors(s) } ?: emptyList(),
                            progress = "Reading the module list…")
                    }
                    val ids = (d.moduleList() ?: InnovaProtocol.MODULE_IDS.toList())
                        .filter { it in InnovaProtocol.MODULE_IDS && it !in absentModules }
                    val reports = mutableListOf<ModuleReport>()
                    ids.forEachIndexed { i, id ->
                        _diag.update { it.copy(progress = "Scanning ${MODULE_NAMES[id] ?: "module %02X".format(id)} (${i + 1} of ${ids.size})…") }
                        val r = d.moduleCodes(id)
                        if (r != null) reports += r else if (d.lastModuleAbsent) absentModules += id
                    }
                    // Replies that came in late (while the next module was asked) still count for their module.
                    for (late in d.takeLateReports()) if (late.module in ids && reports.none { it.module == late.module }) {
                        reports += late
                        absentModules -= late.module
                    }
                    reports.sortBy { r -> ids.indexOf(r.module) }
                    log("Module scan: " + reports.joinToString { r -> "%02X:%d".format(r.module, r.codes.size) } +
                        "; no answer from " + absentModules.joinToString(" ") { "%02X".format(it) })
                    val pcm = reports.firstOrNull { it.module == 0x01 }
                    _diag.update {
                        it.copy(
                            loading = false, progress = null,
                            codes = pcm?.codes?.map { c -> Dtc(c.full, pending = !c.active && c.pending) } ?: emptyList(),
                            modules = reports.filter { r -> r.module != 0x01 },
                            message = if (pcm == null) "The engine computer didn't answer the code read" else null,
                            readAt = SimpleDateFormat("h:mm a", Locale.US).format(Date()),
                        )
                    }
                }
                innovaRestart = true
            } catch (ex: Throwable) {
                if (ex is CancellationException && ex !is TimeoutCancellationException) throw ex
                _diag.update { it.copy(loading = false, progress = null, message = "Read failed: ${ex.message}") }
            }
        }
    }

    /** Terminal: "inn:41" or "inn:42 04 32 00 01 0C" sends an allow-listed Innova command. */
    private fun innovaTerminal(d: InnovaDriver, cmd: String) {
        scope.launch {
            val hex = cmd.substringAfter(':').replace(" ", "")
            val bytes = try {
                hex.chunked(2).map { it.toInt(16) }
            } catch (_: NumberFormatException) { log("Not hex: $cmd"); return@launch }
            if (bytes.isEmpty()) { log("Usage: inn:<cmd> [payload], e.g. inn:41"); return@launch }
            val c = bytes[0]
            if (c !in InnovaProtocol.ALLOWED) {
                log("Innova command %02X isn't on the read-only allow list (allowed: %s)".format(
                    c, InnovaProtocol.ALLOWED.joinToString(" ") { "%02X".format(it) }))
                return@launch
            }
            val payload = ByteArray(bytes.size - 1) { bytes[it + 1].toByte() }
            if (!InnovaProtocol.payloadAllowed(c, payload)) {
                log("Innova %02X only allows its exact read form (see docs/innova-protocol.md)".format(c)); return@launch
            }
            try {
                val f = innovaOps.withLock {
                    if (c != InnovaProtocol.CMD_STREAM) d.stopStream()
                    d.tryRequest(c, payload, timeoutMs = 6_000)
                }
                innovaRestart = true
                log("inn:${Elm327.hex(InnovaProtocol.encode(c, payload))}  ->  ${f ?: "no reply"}")
            } catch (ex: Throwable) {
                if (ex is CancellationException) throw ex
                log("Error: ${ex.message}")
            }
        }
    }

    // ---------------------------------------------------------------- polling

    private suspend fun pollLoop(e: Elm327, isDropped: () -> Boolean): Boolean {
        e.verbose = false
        log("Live polling started (terminal echo off for poll traffic)")
        val pids = _supported.value
        val fast = pids.filter { it.fast }
        val slow = pids.filterNot { it.fast }
        var slowIdx = 0
        var cycle = 0
        var failures = 0
        var reqCount = 0
        var rateT0 = SystemClock.elapsedRealtime()
        var lastTripT = SystemClock.elapsedRealtime()


        try {
            while (!isDropped()) {
                if (pollPaused) { delay(200); continue }
                val batch = fast + List(minOf(2, slow.size)) { slow[(slowIdx + it) % slow.size] }
                slowIdx += 2
                for (p in batch) {
                    val data = try {
                        query(e, p.request)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Throwable) {
                        log("Write failed: ${ex.message}"); return true
                    }
                    reqCount++
                    val v = data?.let { p.decode(it) }
                    if (v != null) { putValue(p.key, v); failures = 0 } else failures++
                }
                if (cycle % 25 == 0) readAdapterVoltage(e)
                cycle++

                // Car turned off: every request failing for a while.
                if (failures > 3 * maxOf(batch.size, 1)) {
                    log("Vehicle stopped responding (ignition off?)")
                    _state.value = ConnState.WaitingForCar((state.value as? ConnState.Live)?.adapter ?: "ELM327")
                    e.verbose = true
                    while (!isDropped()) {
                        delay(5_000)
                        if (query(e, "0100", 6_000) != null) break
                    }
                    e.verbose = false
                    val proto = try { e.send("ATDP").firstOrNull() ?: "?" } catch (_: Throwable) { "?" }
                    _state.value = ConnState.Live((state.value as? ConnState.WaitingForCar)?.adapter ?: "ELM327", proto)
                    failures = 0
                    continue
                }

                // Derived values + trip computer.
                val now = SystemClock.elapsedRealtime()
                val dt = (now - lastTripT) / 1000.0
                lastTripT = now
                updateDerived(dt)

                if (now - rateT0 >= 2_000) {
                    _pollRate.value = reqCount * 1000.0 / (now - rateT0)
                    reqCount = 0; rateT0 = now
                }
            }
        } finally {
            e.verbose = true
        }
        return true
    }

    private val gearEstimator = GearEstimator()

    /** [record] = false in demo mode, so made-up driving never lands in the saved trips. */
    private fun updateDerived(dt: Double, record: Boolean = true) {
        val v = _values.value
        val speed = v["speed"] ?: 0.0
        val maf = v["maf"]
        // g/s air -> L/h gasoline, times the factor learned from pumped amounts (Trip page "Filled up").
        val lph = (v["fuelrate"] ?: maf?.let { it / 14.7 / 745.0 * 3600.0 })?.let { it * TripLog.fuelFactor }
        if (lph != null) {
            putValue(Derived.FUEL_LPH, lph)
            if (speed > 3) putValue(Derived.ECONOMY, lph / speed * 100.0)
        }
        val map = v["map"]; val baro = v["baro"]
        if (map != null) putValue(Derived.BOOST, map - (baro ?: 101.3))
        v["o2_b1s1"]?.let { putValue(Derived.AFR, it * 14.7) }

        val rpm = v["rpm"] ?: 0.0
        val gear = gearEstimator.update(v["rpm"], v["speed"])
        if (gear != null) putValue(Derived.GEAR, gear.toDouble()) else if (v.containsKey(Derived.GEAR)) _values.update { it - Derived.GEAR }
        if (record) {
            TripLog.add(dt, speed, lph, rpm, v["fuellevel"])
            val m = Motion.state.value
            com.mustangdash.obd.trip.DriveRecorder.sample(_values.value, m.longG, m.latG, lph)
        }
    }



    /**
     * Debug builds only (see MainActivity): fills the screens with plausible values so the layout can
     * be checked without a car. Values from the 2026-11-29 idle capture, RPM/speed wander.
     */
    fun startDemo() {
        disconnect()
        _supported.value = Pids.standard.filter {
            it.pidNumber in listOf(0x03, 0x32, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x2F, 0x33, 0x46, 0x1F, 0x31, 0x4C)
        }
        _state.value = ConnState.Live("Demo", "demo data")
        _vin.value = "DEMO0000000000000"
        CarBus.demo()
        TripLog.demo()
        _tires.value = TireState(35.8, 38.3, 34.8, 35.0, System.currentTimeMillis(), false, "OK")
        // The module codes from the 2026-11-29 scans (all stored, none active).
        _diag.value = DiagState(milOn = false, readAt = "demo",
            monitors = listOf(Monitor("Misfire", true), Monitor("Fuel system", true), Monitor("Catalyst", true), Monitor("EVAP", false)),
            modules = listOf(
                ModuleReport(0x02, 0x768, listOf(ModuleDtc("B11E8", 0x16, 0x08))),
                ModuleReport(0x1F, 0x73F, emptyList()),
                ModuleReport(0x4B, 0x73B, listOf(ModuleDtc("U0256", 0x00, 0x08))),
                ModuleReport(0x50, 0x738, listOf(ModuleDtc("U3003", 0x16, 0x48), ModuleDtc("U0401", 0x68, 0x08))),
            ))
        sessionJob = scope.launch {
            var t = 0.0
            while (isActive) {
                t += 0.1
                val rpm = 2400 + 1900 * kotlin.math.sin(t / 3)
                mapOf(
                    "rpm" to rpm, "speed" to 70 + 45 * kotlin.math.sin(t / 7), "coolant" to 92.0, "iat" to 31.0,
                    "load" to 42.0, "throttle" to 14.1 + 10 * kotlin.math.sin(t), "maf" to 4.88 + rpm / 400,
                    "timing" to 18.5, "stft1" to -2.3, "ltft1" to 3.1, "stft2" to 1.6, "ltft2" to -4.7,
                    "fuellevel" to 88.6, "baro" to 95.0, "ambient" to 9.0, "runtime" to 123.0 + t,
                    "dist_clr" to 7261.0, "throttle_cmd" to 3.5, Derived.ADAPTER_V to 14.45, "ford_tft" to 73.4, "fuelsys" to 2.0, "evap_press" to -112.5,
                ).forEach { (k, v) -> putValue(k, v) }
                updateDerived(0.1, record = false)
                Motion.demoTick(t)
                _pollRate.value = 9.5
                delay(100)
            }
        }
    }

    /** When each value last arrived (elapsedRealtime), so stale readings can be told apart. */
    private val valueAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** How long ago [key] last arrived, or null if it never did. */
    fun valueAgeMs(key: String): Long? = valueAt[key]?.let { SystemClock.elapsedRealtime() - it }

    private fun putValue(key: String, v: Double) {
        valueAt[key] = SystemClock.elapsedRealtime()
        _values.update { it + (key to v) }
        if (key == "speed") Motion.onObdSpeed(v)
    }

    // ---------------------------------------------------------------- diagnostics

    fun readDiagnostics() {
        innova?.let { innovaDiagnostics(it); return }
        val e = elm ?: return
        scope.launch {
            pollPaused = true
            _diag.update { it.copy(loading = true, message = null) }
            try {
                val status = query(e, "0101")
                val stored = readCodes(e, "03", 0x43, pending = false)
                val pending = readCodes(e, "07", 0x47, pending = true)
                val monitors = status?.let { parseMonitors(it) } ?: emptyList()
                _diag.value = DiagState(
                    loading = false,
                    milOn = status?.let { it[0] and 0x80 != 0 },
                    storedCount = status?.let { it[0] and 0x7F },
                    codes = (stored + pending.filter { p -> stored.none { it.code == p.code } }),
                    monitors = monitors,
                    message = if (status == null) "No answer from the PCM" else null,
                    readAt = SimpleDateFormat("h:mm a", Locale.US).format(Date()),
                )
            } catch (ex: Throwable) {
                if (ex is CancellationException && ex !is TimeoutCancellationException) throw ex
                _diag.update { it.copy(loading = false, message = "Read failed: ${ex.message}") }
            } finally {
                pollPaused = false
            }
        }
    }

    private suspend fun readCodes(e: Elm327, service: String, responseByte: Int, pending: Boolean): List<Dtc> {
        val lines = try { e.send(service, 5_000) } catch (_: TimeoutCancellationException) { return emptyList() }
        val out = mutableListOf<Dtc>()
        for (bytes in Elm327.parseLines(lines)) {
            val b = bytes.map { it.toInt() and 0xFF }
            if (b.isEmpty() || b[0] != responseByte) continue
            val payload = if (isCan) b.drop(2) else b.drop(1)   // CAN adds a DTC-count byte
            for (i in 0 until payload.size / 2) {
                val b1 = payload[i * 2]; val b2 = payload[i * 2 + 1]
                if (b1 == 0 && b2 == 0) continue
                out += Dtc(DtcInfo.decode(b1, b2), pending)
            }
        }
        return out.distinctBy { it.code }
    }

    private fun parseMonitors(d: IntArray): List<Monitor> {
        if (d.size < 4) return emptyList()
        val b = d[1]; val c = d[2]; val dd = d[3]
        val list = mutableListOf<Monitor>()
        // Continuous monitors: B bits 0-2 = supported, bits 4-6 = NOT complete.
        listOf("Misfire", "Fuel System", "Components").forEachIndexed { i, n ->
            if (b shr i and 1 == 1) list += Monitor(n, (b shr (i + 4)) and 1 == 0)
        }
        // Spark-ignition non-continuous monitors: C = supported, D = NOT complete.
        listOf("Catalyst", "Heated Catalyst", "EVAP System", "Secondary Air", "A/C Refrigerant",
            "O2 Sensor", "O2 Sensor Heater", "EGR / VVT").forEachIndexed { i, n ->
            if (c shr i and 1 == 1) list += Monitor(n, (dd shr i) and 1 == 0)
        }
        return list
    }

    fun clearCodes() {
        if (innova != null) {
            // Innova's clear-codes command isn't known, and guessing could do something else to the car.
            _diag.update { it.copy(message = "Clearing codes isn't supported through the HT500 yet.") }
            return
        }
        val e = elm ?: return
        scope.launch {
            pollPaused = true
            try {
                val r = try { e.send("04", 5_000) } catch (_: TimeoutCancellationException) { emptyList() }
                val ok = Elm327.parseLines(r).any { it.isNotEmpty() && (it[0].toInt() and 0xFF) == 0x44 }
                log(if (ok) "Codes cleared" else "Clear codes failed: ${r.joinToString(" ")}")
                _diag.update { it.copy(message = if (ok) "Codes cleared. Monitors will reset to incomplete." else "Clear failed — engine must be OFF, ignition ON.") }
            } finally {
                pollPaused = false
            }
            if (_diag.value.message?.startsWith("Codes cleared") == true) readDiagnostics()
        }
    }

    private suspend fun readVin(e: Elm327) {
        pollPaused = true
        try {
            val r = try { e.send("0902", 5_000) } catch (_: TimeoutCancellationException) { return }
            val bytes = Elm327.parseLines(r).flatMap { it.toList() }.map { it.toInt() and 0xFF }
            val chars = bytes.filter { it in 0x30..0x5A }.map { it.toChar() }.joinToString("")
            if (chars.length >= 17) {
                _vin.value = chars.takeLast(17)
                log("VIN ${_vin.value}")
            }
        } finally {
            pollPaused = false
        }
    }

    // ---------------------------------------------------------------- terminal

    /** Sends a user-typed command. "hex:01 02 0A" sends raw bytes without CR. */
    fun terminalSend(cmd: String) {
        innova?.let { d ->
            if (cmd.startsWith("inn:", true)) innovaTerminal(d, cmd)
            else log("Adapter is in Innova mode: send allow-listed commands as inn:<cmd> [payload], e.g. inn:41")
            return
        }
        val e = elm ?: run { log("Not connected"); return }
        scope.launch {
            pollPaused = true
            val wasVerbose = e.verbose
            e.verbose = true
            try {
                if (cmd.startsWith("hex:", true)) {
                    val bytes = cmd.substring(4).replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                    e.sendRaw(bytes)
                    log("sent raw ${bytes.size} bytes; waiting 1.5s for reply…")
                    delay(1_500)
                    log("raw reply: [${e.lastRawHex.trim()}]")
                } else {
                    e.send(cmd.trim().uppercase(), 6_000)
                }
            } catch (ex: TimeoutCancellationException) {
                // already logged by Elm327
            } catch (ex: Throwable) {
                if (ex is CancellationException) throw ex
                log("Error: ${ex.message}")
            } finally {
                e.verbose = wasVerbose
                pollPaused = false
            }
        }
    }
}
