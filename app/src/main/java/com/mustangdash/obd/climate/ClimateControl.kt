package com.mustangdash.obd.climate

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.mustangdash.obd.MainActivity
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.probe.CarBus
import com.mustangdash.obd.probe.McuTap
import com.mustangdash.obd.trip.DriveRecorder
import com.mustangdash.obd.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Winter mode settings (saved). */
data class WinterSettings(
    val enabled: Boolean = false,
    /** Runs when the car's outside temperature is at or below this, °F. */
    val belowF: Int = 40,
    /** Front defrost only (windshield), not max defrost. */
    val frontDefrost: Boolean = true,
    val maxHeat: Boolean = true,
    val rearDefrost: Boolean = true,
    /** Fan level 1-7 to set, or 0 = leave it as the car has it. */
    val fan: Int = 0,
    /** Open MustangDash when the car starts. */
    val autoOpen: Boolean = false,
)

/**
 * Climate buttons and winter mode. Commands go to the head unit's CAN box as E_ProtOS_Can_Air_Control
 * (`<control> <value>`), the same way Dynavin's own climate screens do it, through [McuTap.sendClimate].
 * The Mustang's CAN box acts on them (confirmed on the car): value 1 = one press of that climate button.
 */
object ClimateControl {
    private const val PREFS = "ui"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context

    private val _winter = MutableStateFlow(WinterSettings())
    val winter: StateFlow<WinterSettings> = _winter.asStateFlow()

    /** Last thing the climate code did, for the UI ("Winter mode: defrost on, heat to HI"). */
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private var winterJob: Job? = null
    private var lastWinterRun = 0L

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        val p = ctx.getSharedPreferences(PREFS, 0)
        _winter.value = WinterSettings(
            enabled = p.getBoolean("winter", false), belowF = p.getInt("winter_below", 40),
            frontDefrost = p.getBoolean("winter_defrost", true), maxHeat = p.getBoolean("winter_heat", true),
            rearDefrost = p.getBoolean("winter_rear", true), fan = p.getInt("winter_fan", 0),
            autoOpen = p.getBoolean("auto_open", false),
        )
        CarBus.onAccOn = { onCarStart("ignition on") }
        // Power-off warning from quick boot: copy the logs to the USB stick before the app is stopped.
        try {
            register(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    LogStore.write("Head unit powering down (${i.action}); copying logs to USB")
                    // Save the trip totals and the drive CSV's last rows first, so the copy has them.
                    TripLog.saveNow()
                    DriveRecorder.flushNow()
                    LogStore.syncToUsbNow()
                }
            }, IntentFilter().apply { addAction(PREQB_POWEROFF); addAction(QB_POWEROFF) })
        } catch (t: Throwable) { LogStore.write("Power-off receiver not registered: $t") }
        // While the app is running, the head unit's quick-boot wake also arrives here.
        try {
            register(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = onCarStart("head unit woke up")
            }, IntentFilter(QB_POWERON))
        } catch (t: Throwable) { LogStore.write("Power-on receiver not registered: $t") }
    }

    /** These broadcasts come from the system (quick boot), so the receiver must be exported (API 33+ insists on saying so). */
    private fun register(r: BroadcastReceiver, f: IntentFilter) =
        ContextCompat.registerReceiver(appContext, r, f, ContextCompat.RECEIVER_EXPORTED)

    fun update(f: (WinterSettings) -> WinterSettings) {
        val s = f(_winter.value)
        _winter.value = s
        appContext.getSharedPreferences(PREFS, 0).edit()
            .putBoolean("winter", s.enabled).putInt("winter_below", s.belowF)
            .putBoolean("winter_defrost", s.frontDefrost).putBoolean("winter_heat", s.maxHeat)
            .putBoolean("winter_rear", s.rearDefrost).putInt("winter_fan", s.fan).putBoolean("auto_open", s.autoOpen).apply()
    }

    /** One climate button press from the Vehicle page. */
    fun press(code: Int) {
        scope.launch {
            val ok = McuTap.sendClimate(code)
            _status.value = if (ok) "Sent: ${McuTap.CLIMATE_CODES[code]}" else "Climate control isn't available on this device"
        }
    }

    /**
     * The car (or head unit) just started. Opens the app if asked, and runs winter mode once per start
     * when it's cold enough.
     */
    fun onCarStart(why: String) {
        if (!::appContext.isInitialized) return
        LogStore.write("Car start detected ($why)")
        val s = _winter.value
        if (s.autoOpen) {
            try {
                appContext.startActivity(Intent(appContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            } catch (t: Throwable) { LogStore.write("Auto-open failed: $t") }
        }
        val now = System.currentTimeMillis()
        if (!s.enabled || winterJob?.isActive == true || now - lastWinterRun < 5 * 60_000) return
        winterJob = scope.launch { runWinter(s, manual = false) }
    }

    /** "Run now" from Setup: same steps, ignores the temperature threshold. */
    fun runWinterNow() {
        if (winterJob?.isActive == true) return
        winterJob = scope.launch { runWinter(_winter.value, manual = true) }
    }

    private suspend fun runWinter(s: WinterSettings, manual: Boolean) {
        // Outside temperature: the CAN box only reports it when it changes, so fall back to the engine
        // computer's ambient sensor (PID 46) once the adapter is streaming.
        _status.value = "Winter mode: waiting for the outside temperature…"
        fun outside(): Double? = CarBus.state.value.outsideF ?: ObdManager.values.value["ambient"]?.let { it * 9 / 5 + 32 }
        val out = withTimeoutOrNull(if (manual) 3_000 else 90_000) {
            while (outside() == null) delay(500)
            outside()
        }
        if (out == null && !manual) {
            _status.value = "Winter mode: no outside temperature from the car, skipped"
            LogStore.write(_status.value); return
        }
        if (!manual && out!! > s.belowF) {
            _status.value = "Winter mode: %.0f°F outside, above %d°F, nothing to do".format(out, s.belowF)
            LogStore.write(_status.value)
            return
        }
        lastWinterRun = System.currentTimeMillis()
        val done = mutableListOf<String>()
        if (s.frontDefrost) { McuTap.sendClimate(FRONT_DEFROST); done += "front defrost"; delay(600) }
        if (s.rearDefrost && CarBus.state.value.climate?.rearDefrost != true) {
            McuTap.sendClimate(REAR_DEFROST); done += "rear defrost"; delay(600)
        }
        if (s.maxHeat) {
            // Temp + until the set temperature stops rising (HI), at most 30 presses.
            var last = CarBus.state.value.climate?.setF
            var still = 0
            for (i in 0 until 30) {
                McuTap.sendClimate(TEMP_UP)
                delay(350)
                val now = CarBus.state.value.climate?.setF
                if (now == last) { if (++still >= 3) break } else still = 0
                last = now
            }
            done += "heat to max"
        }
        if (s.fan in 1..7) {
            // Step the fan to the chosen level, checking the level the car reports after each press.
            val known = CarBus.state.value.climate?.fan
            if (known == null) {
                repeat(7) { McuTap.sendClimate(FAN_DOWN); delay(300) }
                repeat(s.fan) { McuTap.sendClimate(FAN_UP); delay(300) }
            } else {
                for (i in 0 until 10) {
                    val f = CarBus.state.value.climate?.fan ?: break
                    if (f == s.fan) break
                    McuTap.sendClimate(if (f < s.fan) FAN_UP else FAN_DOWN)
                    delay(350)
                }
            }
            done += "fan ${s.fan}"
        }
        _status.value = "Winter mode (%s): %s".format(out?.let { "%.0f°F".format(it) } ?: "manual",
            done.joinToString(", ").ifEmpty { "nothing selected" })
        LogStore.write(_status.value)
    }

    const val QB_POWERON = "autochips.intent.action.QB_POWERON"
    const val QB_POWEROFF = "autochips.intent.action.QB_POWEROFF"
    const val PREQB_POWEROFF = "autochips.intent.action.PREQB_POWEROFF"
    const val AC = 0x11
    const val RECIRC = 0x16
    const val MAX_DEFROST = 0x20
    const val FRONT_DEFROST = 0x21
    const val REAR_DEFROST = 0x22
    const val FAN_UP = 0x41
    const val FAN_DOWN = 0x42
    const val TEMP_UP = 0x51
    const val TEMP_DOWN = 0x52
}

/** BOOT_COMPLETED and the head unit's quick-boot wake: the app may not be running yet. */
class CarStartReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // DashApp.onCreate has run by now (the receiver lives in the app's process), so the listener is up.
        ClimateControl.onCarStart(i.action ?: "start")
    }
}
