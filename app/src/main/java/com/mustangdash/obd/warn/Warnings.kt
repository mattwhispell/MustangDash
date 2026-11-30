package com.mustangdash.obd.warn

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.obd.ObdManager.Derived
import com.mustangdash.obd.obd.TireState
import com.mustangdash.obd.trip.TripBook
import com.mustangdash.obd.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Alert settings (saved). Temperatures in °F, like the winter-mode threshold. */
data class WarnSettings(
    val enabled: Boolean = true,
    val chime: Boolean = true,
    /** The 3.7's fans run at ~215 °F; 235 °F means the cooling system isn't keeping up. */
    val coolantF: Int = 235,
    /** 6R80 fluid: ~175 °F normal (the car's 178 °F on 2026-11-29), 240 °F+ cooks it. */
    val transF: Int = 240,
    /** With the engine running the alternator holds ~14 V; below this it isn't charging. */
    val voltLow: Double = 12.4,
    val voltHigh: Double = 15.2,
    val tireLowPsi: Int = 28,
    val mil: Boolean = true,
    /** Fuel level (PID 2F, % of the tank) below this shows "Fuel low" with the range left; 0 turns it off. */
    val fuelLowPct: Int = 10,
    /** Shift light on the Drive tach. */
    val shiftLight: Boolean = true,
    val shiftRpm: Int = 6000,
    /** Dim, deeper-red look while the CAN box says the headlights are on. */
    val nightDim: Boolean = true,
)

data class Warning(val id: String, val title: String, val detail: String, val critical: Boolean)

/** The checks themselves: pure, so they're unit-tested. */
object WarningRules {
    fun cToF(c: Double) = c * 9 / 5 + 32

    /** "Engine running" needs an RPM reading this fresh; the last one stays in the map after the engine stops. */
    const val RPM_MAX_AGE_MS = 10_000L
    /** Other readings older than this are ignored (slow PIDs come round every ~4 min, coolant and voltage every ~30 s). */
    const val VALUE_MAX_AGE_MS = 6 * 60_000L
    /**
     * Trans temp only comes from the tire/trans service read: every 5 min at stops, but on the highway only once it's
     * 10 min overdue. While the engine runs, accept it this old so the hot-trans check isn't blind between reads.
     */
    const val SERVICE_VALUE_MAX_AGE_MS = 16 * 60_000L
    /** Fuel level changes slowly and, with the Performance page open, a slow PID can take ~20 min to come round. */
    const val FUEL_MAX_AGE_MS = 30 * 60_000L

    /** [ageMs] gives how old each reading is (null: unknown, treated as fresh); [rangeKm] is the distance to empty, if known. */
    fun evaluate(all: Map<String, Double>, tires: TireState?, milOn: Boolean?, s: WarnSettings, imperial: Boolean,
                 rangeKm: Double? = null, ageMs: (String) -> Long? = { null }): List<Warning> {
        if (!s.enabled) return emptyList()
        fun fresh(k: String, maxMs: Long) = (ageMs(k) ?: 0L) <= maxMs
        val engineOn = fresh("rpm", RPM_MAX_AGE_MS) && (all["rpm"] ?: 0.0) > 500
        val v = all.filterKeys { k ->
            fresh(k, when {
                k == "rpm" -> RPM_MAX_AGE_MS
                k == "ford_tft" && engineOn -> SERVICE_VALUE_MAX_AGE_MS
                k == "fuellevel" -> FUEL_MAX_AGE_MS
                else -> VALUE_MAX_AGE_MS
            })
        }
        fun temp(c: Double) = if (imperial) "%.0f°F".format(cToF(c)) else "%.0f°C".format(c)
        val out = mutableListOf<Warning>()
        v["coolant"]?.let { c -> if (cToF(c) >= s.coolantF) out += Warning("coolant", "Engine hot", "Coolant ${temp(c)}", critical = true) }
        v["ford_tft"]?.let { c -> if (cToF(c) >= s.transF) out += Warning("trans", "Transmission hot", "Fluid ${temp(c)}", critical = true) }
        val running = (v["rpm"] ?: 0.0) > 500
        val volts = v["ecuvolt"] ?: v[Derived.ADAPTER_V]
        if (volts != null && volts > 1) {
            if (running && volts < s.voltLow) out += Warning("volt_low", "Not charging", "%.1f V with the engine running".format(volts), critical = true)
            if (volts > s.voltHigh) out += Warning("volt_high", "Voltage high", "%.1f V".format(volts), critical = false)
        }
        if (tires != null) {
            val low = listOf("LF" to tires.lf, "RF" to tires.rf, "LR" to tires.lr, "RR" to tires.rr)
                .filter { (_, p) -> p != null && p > 3 && p < s.tireLowPsi }
            if (low.isNotEmpty()) out += Warning("tire", "Tire pressure low",
                low.joinToString(", ") { (w, p) -> if (imperial) "%s %.0f psi".format(w, p) else "%s %.0f kPa".format(w, p!! * 6.894757) },
                critical = low.any { it.second!! < s.tireLowPsi - 6 })
        }
        v["fuellevel"]?.let { p ->
            if (s.fuelLowPct > 0 && p >= 0 && p < s.fuelLowPct) {
                val left = rangeKm?.let { if (imperial) " · about %.0f mi left".format(it / 1.609344) else " · about %.0f km left".format(it) } ?: ""
                out += Warning("fuel", "Fuel low", "%.0f%% of the tank%s".format(p, left), critical = false)
            }
        }
        if (s.mil && milOn == true) out += Warning("mil", "Check engine light on", "See the Codes page", critical = false)
        return out
    }
}

/**
 * Turns per-second checks into the warnings shown: a reading has to stay over its limit for [onMs] before it
 * shows (one stray value doesn't flash a banner) and back under it for [offMs] before it goes. Ids in
 * `immediate` (tires, check engine: from one-off reads, not noisy) show at once.
 */
class WarningDebouncer(private val onMs: Long = 3_000, private val offMs: Long = 5_000) {
    private val since = mutableMapOf<String, Long>()
    private val lastSeen = mutableMapOf<String, Long>()
    private val shown = linkedMapOf<String, Warning>()

    fun update(now: Long, raw: List<Warning>, immediate: Set<String> = setOf("tire", "mil")): List<Warning> {
        val ids = raw.map { it.id }.toSet()
        for (w in raw) {
            since.getOrPut(w.id) { now }
            lastSeen[w.id] = now
            if (w.id in shown || w.id in immediate || now - since[w.id]!! >= onMs) shown[w.id] = w   // keep the detail fresh
        }
        for (id in shown.keys.toList()) if (id !in ids && now - (lastSeen[id] ?: 0) >= offMs) shown.remove(id)
        for (id in since.keys.toList()) if (id !in ids && id !in shown) since.remove(id)
        return shown.values.sortedByDescending { it.critical }
    }
}

/** Runs the checks once a second, plays a chime for each new warning, and keeps per-warning snoozes. */
object Warnings {
    private const val PREFS = "ui"
    private const val SNOOZE_MS = 10 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var appContext: Context? = null

    private val _settings = MutableStateFlow(WarnSettings())
    val settings: StateFlow<WarnSettings> = _settings.asStateFlow()

    private val _active = MutableStateFlow<List<Warning>>(emptyList())
    /** Warnings to show now (snoozed ones left out). */
    val active: StateFlow<List<Warning>> = _active.asStateFlow()

    private val snoozedUntil = mutableMapOf<String, Long>()
    private val debouncer = WarningDebouncer()
    private var announced = emptySet<String>()
    private var tone: ToneGenerator? = null
    private var started = false

    fun init(ctx: Context) {
        if (started) return
        started = true
        appContext = ctx.applicationContext
        val p = ctx.getSharedPreferences(PREFS, 0)
        val d = WarnSettings()
        _settings.value = WarnSettings(
            enabled = p.getBoolean("warn_on", d.enabled), chime = p.getBoolean("warn_chime", d.chime),
            coolantF = p.getInt("warn_coolant_f", d.coolantF), transF = p.getInt("warn_trans_f", d.transF),
            voltLow = p.getFloat("warn_volt_low", d.voltLow.toFloat()).toDouble(),
            voltHigh = p.getFloat("warn_volt_high", d.voltHigh.toFloat()).toDouble(),
            tireLowPsi = p.getInt("warn_tire_psi", d.tireLowPsi), mil = p.getBoolean("warn_mil", d.mil),
            fuelLowPct = p.getInt("warn_fuel_pct", d.fuelLowPct),
            shiftLight = p.getBoolean("shift_on", d.shiftLight), shiftRpm = p.getInt("shift_rpm", d.shiftRpm),
            nightDim = p.getBoolean("night_dim", d.nightDim),
        )
        scope.launch {
            while (true) {
                tick(SystemClock.elapsedRealtime())
                delay(1_000)
            }
        }
    }

    fun update(f: (WarnSettings) -> WarnSettings) {
        val s = f(_settings.value)
        _settings.value = s
        appContext?.getSharedPreferences(PREFS, 0)?.edit()
            ?.putBoolean("warn_on", s.enabled)?.putBoolean("warn_chime", s.chime)
            ?.putInt("warn_coolant_f", s.coolantF)?.putInt("warn_trans_f", s.transF)
            ?.putFloat("warn_volt_low", s.voltLow.toFloat())?.putFloat("warn_volt_high", s.voltHigh.toFloat())
            ?.putInt("warn_tire_psi", s.tireLowPsi)?.putBoolean("warn_mil", s.mil)?.putInt("warn_fuel_pct", s.fuelLowPct)
            ?.putBoolean("shift_on", s.shiftLight)?.putInt("shift_rpm", s.shiftRpm)?.putBoolean("night_dim", s.nightDim)
            ?.apply()
    }

    /** Hides the warnings shown now for 10 minutes (they come back if still true after that). */
    fun snoozeAll() {
        val until = SystemClock.elapsedRealtime() + SNOOZE_MS
        for (w in _active.value) snoozedUntil[w.id] = until
        _active.value = emptyList()
    }

    private fun tick(now: Long) {
        val s = _settings.value
        val raw = WarningRules.evaluate(ObdManager.values.value, ObdManager.tires.value, ObdManager.diag.value.milOn,
            s, ObdManager.imperial.value,
            TripBook.rangeKm(ObdManager.values.value["fuellevel"], TripLog.fill.value, TripLog.drive.value, TripLog.history.value),
            ObdManager::valueAgeMs)
        val shown = debouncer.update(now, raw).filter { (snoozedUntil[it.id] ?: 0L) < now }
        _active.value = shown
        val ids = shown.map { it.id }.toSet()
        val fresh = shown.filter { it.id !in announced }
        if (fresh.isNotEmpty()) {
            for (w in fresh) LogStore.write("Warning: ${w.title} (${w.detail})")
            if (s.chime) chime(fresh.any { it.critical })
        }
        announced = ids
    }

    private fun chime(critical: Boolean) {
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).also { tone = it }
            t.startTone(if (critical) ToneGenerator.TONE_CDMA_HIGH_L else ToneGenerator.TONE_PROP_BEEP2, if (critical) 900 else 400)
        } catch (_: Throwable) {}
    }
}
