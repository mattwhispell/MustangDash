package com.mustangdash.obd.motion

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.sqrt
import java.util.Locale

/** Run timers, all in seconds; speeds in mph because that's how the car is driven here. */
data class Timers(
    val zeroTo30: Double? = null,
    val zeroTo60: Double? = null,
    val best0to60: Double? = null,
    /** Rolling start: timed from the moment speed rises through 5 mph to 60 (no full stop needed). */
    val fiveTo60: Double? = null,
    val best5to60: Double? = null,
    val sixtyTo0: Double? = null,
    val quarterEt: Double? = null,
    val quarterTrapMph: Double? = null,
    /** Live text while a run is in progress, e.g. "0-60 · 3.4 s". */
    val running: String? = null,
    /** True while standing still: the next pull-away is timed. */
    val armed: Boolean = false,
    /** True while rolling under 5 mph: the next pull through 5 mph is timed as a 5-60. */
    val rollArmed: Boolean = false,
)

data class MotionState(
    /** + = accelerating, − = braking (g). */
    val longG: Double = 0.0,
    /** + = turning right (g). */
    val latG: Double = 0.0,
    val peakAccel: Double = 0.0,
    val peakBrake: Double = 0.0,
    val peakLat: Double = 0.0,
    /** Recent (lat, long) points for the G-meter trail, oldest first. */
    val trail: List<Pair<Float, Float>> = emptyList(),
    /** Where the g numbers come from, shown under the G-meter. */
    val source: String = "Waiting for speed",
    val gpsFix: Boolean = false,
    val gpsSpeedKmh: Double? = null,
    val headingDeg: Float? = null,
    val altitudeM: Double? = null,
    val satellites: Int? = null,
    val timers: Timers = Timers(),
)

/**
 * Acceleration and run timers without extra hardware:
 *  - longitudinal g from the slope of the OBD vehicle speed (linear fit over ~1 s),
 *  - lateral g from GPS: speed × rate of change of the GPS heading,
 *  - an accelerometer instead, if the device has one, once its axes are learned from the two above
 *    (the head unit can be mounted at any angle, so the forward axis is found by correlating it with
 *    the OBD acceleration, and the left/right sign with the GPS turn rate).
 * Timers (0-30, 0-60, 60-0, quarter mile) run off the OBD speed.
 */
object Motion {
    private const val G = 9.80665
    private const val MPH = 0.44704   // m/s
    /** No street car brakes or accelerates harder than this; anything above is a glitch. */
    private const val MAX_G = 1.3
    /** Speed history used for the longitudinal-g fit, the minimum time it must span, and the gap that resets it. */
    private const val FIT_MS = 2_000L
    private const val MIN_SPAN_MS = 600L
    private const val GAP_MS = 2_000L

    private val _state = MutableStateFlow(MotionState())
    val state: StateFlow<MotionState> = _state.asStateFlow()

    private var started = false
    private var demo = false
    /** Saved best times (the head unit force-stops the app at every power-off). */
    private var prefs: android.content.SharedPreferences? = null

    // OBD speed history: elapsed ms, m/s
    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private var obdLong = 0.0
    private var gpsLat = 0.0
    private var gpsLatAt = 0L
    private var lastLoc: Location? = null
    private var lastBearing: Double? = null
    private var lastBearingNanos = 0L
    private var moveAnchor: Location? = null

    // ---------------------------------------------------------------- start

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (started) return
        started = true
        loadBests(ctx.getSharedPreferences("ui", 0))
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val all = sm.getSensorList(Sensor.TYPE_ALL)
        LogStore.write("Sensors (${all.size}): " + all.joinToString { "${it.type}:${it.name}" })
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { acc ->
            sm.registerListener(accel, acc, SensorManager.SENSOR_DELAY_GAME)
        }
        startGps(ctx)
    }

    private var gpsOn = false

    @SuppressLint("MissingPermission")
    private fun startGps(ctx: Context) {
        if (gpsOn) return
        val granted = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (granted && LocationManager.GPS_PROVIDER in lm.allProviders) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 200L, 0f, gps, Looper.getMainLooper())
                if (Build.VERSION.SDK_INT >= 24) gnss?.let { lm.registerGnssStatusCallback(it) }
                gpsOn = true
                LogStore.write("GPS: listening")
            } catch (t: Throwable) {
                LogStore.write("GPS unavailable: $t")
            }
        } else {
            LogStore.write("GPS: ${if (granted) "no GPS provider" else "location permission not granted"}")
        }
    }

    /** Location permission arrives after start() on first launch; try again then. */
    fun retryGps(ctx: Context) { if (started) startGps(ctx) }

    // ---------------------------------------------------------------- OBD speed

    /** Called for every decoded vehicle speed (km/h). */
    fun onObdSpeed(kmh: Double, now: Long = SystemClock.elapsedRealtime()) {
        if (demo) return
        val v = kmh / 3.6
        // After a pause in the data (adapter list swap, tire read) start the fit over.
        if (speeds.isNotEmpty() && (now - speeds.last().first > GAP_MS || now < speeds.last().first)) speeds.clear()
        speeds.addLast(now to v)
        while (now - speeds.first().first > FIT_MS) speeds.removeFirst()
        // Speed is whole km/h, and frames can arrive in bursts milliseconds apart, so only fit a line over
        // enough time; a 1 km/h step between two close frames would read as dozens of g. On the car the
        // HT500 sends speed once per list cycle (~0.4-0.8 s, the 2026-11-29 drives), so two points that
        // far apart are enough.
        val span = now - speeds.first().first
        if (speeds.size >= 2 && span >= MIN_SPAN_MS) {
            val a = slope(speeds) / G
            if (abs(a) <= MAX_G) obdLong = obdLong * 0.4 + a * 0.6
        } else if (speeds.size < 2) {
            obdLong = 0.0
        }
        if (v < 0.5) obdLong *= 0.5
        runTimers(v, now)
        publish(now)
    }

    /** Least-squares slope of (t, v) in m/s². */
    private fun slope(pts: Collection<Pair<Long, Double>>): Double {
        if (pts.size < 2) return 0.0
        val t0 = pts.first().first
        val n = pts.size
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for ((t, v) in pts) { val x = (t - t0) / 1000.0; sx += x; sy += v; sxx += x * x; sxy += x * v }
        val d = n * sxx - sx * sx
        return if (abs(d) < 1e-9) 0.0 else (n * sxy - sx * sy) / d
    }

    // ---------------------------------------------------------------- GPS

    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            lastLoc = l
            val now = SystemClock.elapsedRealtime()
            // Heading and turn rate come from the path between fixes at least 8 m apart (some chips, and
            // the emulator, report no bearing or a stuck 0°, and repeat a fix several times a second).
            val anchor = moveAnchor
            val moved = anchor?.distanceTo(l) ?: 0f
            val dt = if (anchor == null) 0.0 else (l.elapsedRealtimeNanos - anchor.elapsedRealtimeNanos) / 1e9
            val speed = when {
                l.hasSpeed() -> l.speed.toDouble()
                anchor != null && dt in 0.2..3.0 -> moved / dt
                else -> null
            }
            var bearing: Double? = if (l.hasBearing() && l.bearing != 0f) l.bearing.toDouble() else null
            if (anchor == null || dt > 3.0) {
                moveAnchor = l; lastBearing = null
            } else if (moved > 8f) {
                val b = ((anchor.bearingTo(l) + 360f) % 360f).toDouble()
                bearing = b
                val pb = lastBearing
                val bt = (l.elapsedRealtimeNanos - lastBearingNanos) / 1e9
                if (pb != null && speed != null && speed > 5 && bt in 0.2..3.0) {
                    var d = b - pb
                    if (d > 180) d -= 360.0
                    if (d < -180) d += 360.0
                    val lat = speed * Math.toRadians(d) / bt / G
                    if (abs(lat) < 1.5) {   // a road car can't do more; anything above is a GPS glitch
                        gpsLat = gpsLat * 0.4 + lat * 0.6
                        gpsLatAt = now
                    }
                }
                lastBearing = b; lastBearingNanos = l.elapsedRealtimeNanos
                moveAnchor = l
            }
            if (speed == null || speed <= 5) gpsLat = 0.0
            _state.update {
                it.copy(
                    gpsFix = true,
                    gpsSpeedKmh = speed?.let { v -> v * 3.6 },
                    headingDeg = bearing?.toFloat() ?: it.headingDeg,
                    altitudeM = if (l.hasAltitude()) l.altitude else it.altitudeM,
                )
            }
            publish(now)
        }
        @Deprecated("Deprecated in Java") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) { _state.update { it.copy(gpsFix = false) } }
    }

    private val gnss = if (Build.VERSION.SDK_INT >= 24) object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
            _state.update { it.copy(satellites = used) }
        }
    } else null

    // ---------------------------------------------------------------- accelerometer (optional)

    private val grav = DoubleArray(3)
    private var gravInit = false
    private val fwdSum = DoubleArray(3)
    private var fwdWeight = 0.0
    private var latSign = 0.0
    private var accLong = 0.0
    private var accLat = 0.0
    private var accAt = 0L

    private val accel = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val a = doubleArrayOf(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
            if (!gravInit) { a.copyInto(grav); gravInit = true }
            for (i in 0..2) grav[i] += (a[i] - grav[i]) * 0.02   // slow low-pass = gravity direction
            val gn = norm(grav).takeIf { it > 1 } ?: return
            val gu = DoubleArray(3) { grav[it] / gn }
            val lin = DoubleArray(3) { a[it] - grav[it] }
            val along = dot(lin, gu)
            val h = DoubleArray(3) { lin[it] - along * gu[it] }   // horizontal part

            // Learn the forward axis while the OBD speed says we're clearly speeding up or slowing down.
            if (abs(obdLong) > 0.1) {
                for (i in 0..2) fwdSum[i] += h[i] * obdLong
                fwdWeight += abs(obdLong)
            }
            if (fwdWeight < 3.0) return
            val fn = norm(fwdSum).takeIf { it > 1e-6 } ?: return
            val f = DoubleArray(3) { fwdSum[it] / fn }
            val r = cross(gu, f)
            val rawLat = dot(h, r) / G
            // Learn which way is right from the GPS turn rate.
            val now = SystemClock.elapsedRealtime()
            if (now - gpsLatAt < 1_500 && abs(gpsLat) > 0.15) latSign += rawLat * gpsLat
            accLong = dot(h, f) / G
            accLat = if (latSign == 0.0) 0.0 else rawLat * Math.signum(latSign)
            accAt = now
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray) = sqrt(dot(a, a))
    private fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    // ---------------------------------------------------------------- output

    private var lastTrailAt = 0L

    private fun publish(now: Long) {
        val useAcc = now - accAt < 500 && latSign != 0.0
        val long = if (useAcc) accLong else obdLong
        val lat = when {
            useAcc -> accLat
            now - gpsLatAt < 2_500 -> gpsLat
            else -> 0.0
        }
        val source = when {
            useAcc -> "Accelerometer (auto-aligned)"
            now - gpsLatAt < 2_500 -> "OBD speed + GPS heading"
            speeds.isNotEmpty() -> "OBD speed (no GPS turn data)"
            else -> "Waiting for speed"
        }
        _state.update { s ->
            val trail = if (now - lastTrailAt > 100) {
                lastTrailAt = now
                (s.trail + (lat.toFloat() to long.toFloat())).takeLast(30)
            } else s.trail
            s.copy(
                longG = long, latG = lat, trail = trail, source = source,
                peakAccel = maxOf(s.peakAccel, long), peakBrake = maxOf(s.peakBrake, -long), peakLat = maxOf(s.peakLat, abs(lat)),
            )
        }
    }

    /** Forgets all speed history, run state, peaks and times (log replays and tests). */
    fun reset() {
        speeds.clear(); obdLong = 0.0; gpsLat = 0.0; gpsLatAt = 0L
        lastV = 0.0; lastAt = 0L; stoppedAt = null; launchAt = null; brakeFrom60At = null; launchFirstAt = 0L
        rollArmed = false; rollAt = null; rollPeak = 0.0
        _state.value = MotionState()
    }

    internal fun loadBests(p: android.content.SharedPreferences) {
        prefs = p
        fun best(k: String) = p.getFloat(k, -1f).takeIf { it > 0 }?.toDouble()
        _state.update { it.copy(timers = it.timers.copy(best0to60 = best(BEST_0_60), best5to60 = best(BEST_5_60))) }
    }

    /** Forgets the saved best 0-60 and 5-60. */
    fun resetBests() {
        _state.update { it.copy(timers = it.timers.copy(best0to60 = null, best5to60 = null)) }
        prefs?.edit()?.remove(BEST_0_60)?.remove(BEST_5_60)?.apply()
        LogStore.write("Best run times cleared")
    }

    /** Logs each finished run and saves a new best. */
    private fun noteRuns(old: Timers, t: Timers) {
        fun new(a: Double?, b: Double?) = b != null && b != a
        if (new(old.zeroTo60, t.zeroTo60)) LogStore.write("Run: 0-60 mph %.2f s (0-30 %s)".format(Locale.US, t.zeroTo60,
            t.zeroTo30?.let { "%.2f s".format(Locale.US, it) } ?: "-"))
        if (new(old.fiveTo60, t.fiveTo60)) LogStore.write("Run: 5-60 mph rolling %.2f s".format(Locale.US, t.fiveTo60))
        if (new(old.sixtyTo0, t.sixtyTo0)) LogStore.write("Run: 60-0 mph %.2f s".format(Locale.US, t.sixtyTo0))
        if (new(old.quarterEt, t.quarterEt)) LogStore.write("Run: quarter mile %.2f s @ %.0f mph".format(Locale.US, t.quarterEt, t.quarterTrapMph ?: 0.0))
        if (t.best0to60 != old.best0to60 || t.best5to60 != old.best5to60) {
            prefs?.edit()?.putFloat(BEST_0_60, t.best0to60?.toFloat() ?: -1f)?.putFloat(BEST_5_60, t.best5to60?.toFloat() ?: -1f)?.apply()
        }
    }

    private const val BEST_0_60 = "best_0_60"
    private const val BEST_5_60 = "best_5_60"

    fun resetPeaks() = _state.update { it.copy(peakAccel = 0.0, peakBrake = 0.0, peakLat = 0.0, timers = Timers(best0to60 = it.timers.best0to60, best5to60 = it.timers.best5to60)) }

    // ---------------------------------------------------------------- timers

    private var lastV = 0.0
    private var lastAt = 0L
    /** Time of the last standing-still sample; a launch starts between it and the first moving one. */
    private var stoppedAt: Long? = null
    private var launchAt: Long? = null
    private var launchDist = 0.0
    /** The launch's last stopped sample and first moving one (time, m/s); [launchFirstAt] is 0 once refined. */
    private var launchStop = 0L
    private var launchFirstAt = 0L
    private var launchFirstV = 0.0
    private var launchPeak = 0.0
    private var got30 = false
    private var got60 = false
    private var brakeFrom60At: Long? = null
    /** Rolling 5-60: armed below 5 mph, running from the 5 mph crossing until 60 or a lift. */
    private var rollArmed = false
    private var rollAt: Long? = null
    private var rollPeak = 0.0

    /** True during a 0-60 / quarter-mile / rolling 5-60 run or a stop from 60, so the app can avoid pausing the data. */
    val runActive: Boolean get() = launchAt != null || brakeFrom60At != null || rollAt != null

    /** Standing still or creeping under 5 mph, ready to time the next pull (0-60 or rolling 5-60). */
    val launchArmed: Boolean get() = _state.value.timers.let { it.armed || it.rollArmed }

    private fun runTimers(v: Double, now: Long) {
        val dtMs = if (lastAt == 0L) 0L else now - lastAt
        val vPrev = lastV
        val tPrev = lastAt
        lastV = v; lastAt = now
        val mph = v / MPH
        val mphPrev = vPrev / MPH
        var t = _state.value.timers

        /** When speed crossed [th] mph between the previous sample and this one (linear). */
        fun crossed(th: Double): Long? =
            if (mphPrev < th && mph >= th && mph > mphPrev) tPrev + ((th - mphPrev) / (mph - mphPrev) * dtMs).toLong() else null

        // A gap of more than 2 s (adapter pause) makes the times meaningless: drop the run.
        if ((dtMs > 2_000 || dtMs < 0) && (launchAt != null || brakeFrom60At != null)) {
            launchAt = null; brakeFrom60At = null; t = t.copy(running = null)
        }
        if (dtMs > 2_000 || dtMs < 0) { rollAt = null; rollArmed = false }
        t = rolling(t, mph, mphPrev, now, ::crossed)

        if (mph < 0.5) {
            stoppedAt = now
            launchAt = null
            brakeFrom60At?.let { start ->
                val run = (tPrev + dtMs / 2 - start) / 1000.0   // stopped somewhere between the two samples
                if (run in 1.0..15.0) t = t.copy(sixtyTo0 = run)
                brakeFrom60At = null
            }
            t = t.copy(running = null)
        } else {
            val stop = stoppedAt
            var firstSample = false
            if (launchAt == null && stop != null && mphPrev < 0.5 && dtMs in 1..2_000) {
                launchAt = (stop + now) / 2   // pulled away somewhere between the two samples
                launchDist = (v / 2) * (now - launchAt!!) / 1000.0
                launchStop = stop; launchFirstAt = now; launchFirstV = v; firstSample = true
                got30 = false; got60 = false; launchPeak = 0.0
            } else if (launchAt != null && launchFirstAt != 0L) {
                // Second moving sample: with speed only every ~0.76 s the midpoint can be ±0.38 s off, so run the
                // first two moving samples back to zero speed (kept between the last stopped and first moving sample).
                refineLaunch(launchStop, launchFirstAt, launchFirstV, now, v)?.let { est ->
                    launchAt = est
                    launchDist = launchFirstV / 2 * (launchFirstAt - est) / 1000.0
                }
                launchFirstAt = 0L
            }
            stoppedAt = null
            launchAt?.let { start ->
                if (!firstSample) launchDist += (v + vPrev) / 2 * dtMs / 1000.0
                launchPeak = maxOf(launchPeak, mph)
                val run = (now - start) / 1000.0
                crossed(30.0)?.let { c -> if (!got30) { got30 = true; ((c - start) / 1000.0).takeIf { it in 1.0..20.0 }?.let { t = t.copy(zeroTo30 = it) } } }
                crossed(60.0)?.let { c ->
                    if (!got60) {
                        got60 = true
                        val r = (c - start) / 1000.0
                        if (r in 2.0..30.0) t = t.copy(zeroTo60 = r, best0to60 = minOf(t.best0to60 ?: r, r))
                    }
                }
                when {
                    launchDist >= 402.336 -> {
                        val over = launchDist - 402.336
                        val et = run - over / v.coerceAtLeast(1.0)
                        if (et in 5.0..40.0) t = t.copy(quarterEt = et, quarterTrapMph = mph)
                        launchAt = null; t = t.copy(running = null)
                    }
                    // Gave up, or lifted/braked (5 mph below the best so far): an ordinary pull-away, not a run.
                    run > 40 || mph < launchPeak - 5 -> { launchAt = null; t = t.copy(running = null) }
                    else -> t = t.copy(running = if (!got60) "0-60 · %.1f s".format(run) else "¼ mile · %.1f s".format(run))
                }
            }
            // A stop from 60+ mph, timed from the moment speed drops through 60.
            if (mphPrev >= 60 && mph < 60 && mph < mphPrev) {
                brakeFrom60At = tPrev + ((mphPrev - 60) / (mphPrev - mph) * dtMs).toLong()
            }
            if (brakeFrom60At != null && (mph > 62 || now - brakeFrom60At!! > 15_000)) brakeFrom60At = null
        }
        val roll = rollAt
        if (launchAt == null && roll != null) t = t.copy(running = "5-60 · %.1f s".format((now - roll) / 1000.0))
        else if (launchAt == null && t.running?.startsWith("5-60") == true) t = t.copy(running = null)
        t = t.copy(armed = stoppedAt != null && launchAt == null, rollArmed = rollArmed && stoppedAt == null)
        noteRuns(_state.value.timers, t)
        _state.update { it.copy(timers = t) }
    }

    /**
     * When the car started moving, from the first two moving samples ([t1], [v1]) and ([t2], [v2]) assuming steady
     * acceleration (m/s), kept within [stop]..[t1]. Null when they don't show acceleration, or when the first
     * reading is under 3 km/h: the PCM reports whole km/h, so 1-2 km/h says too little (gentle pull-aways in the
     * car logs); a hard launch is well past that by its first reading.
     */
    internal fun refineLaunch(stop: Long, t1: Long, v1: Double, t2: Long, v2: Double): Long? {
        if (t2 <= t1 || v2 <= v1 || v1 < 3 / 3.6) return null
        val est = t1 - v1 * (t2 - t1) / (v2 - v1)
        return est.toLong().coerceIn(stop, t1)
    }

    private fun rolling(t0: Timers, mph: Double, mphPrev: Double, now: Long, crossed: (Double) -> Long?): Timers {
        var t = t0
        if (mph < 5) { rollArmed = true; rollAt = null; return t }
        if (rollArmed && rollAt == null) crossed(5.0)?.let { rollAt = it; rollPeak = mph }
        rollArmed = false
        val start = rollAt ?: return t
        rollPeak = maxOf(rollPeak, mph)
        crossed(60.0)?.let { c ->
            val r = (c - start) / 1000.0
            if (r in 1.5..30.0) t = t.copy(fiveTo60 = r, best5to60 = minOf(t.best5to60 ?: r, r))
            rollAt = null
            return t
        }
        // Lifted (5 mph below the best so far) or took too long: not a run.
        if (mph < rollPeak - 5 || now - start > 30_000) rollAt = null
        return t
    }

    // ---------------------------------------------------------------- demo

    /** Debug demo: a smooth figure-eight on the G-meter and some sample times. */
    fun demoTick(t: Double) {
        demo = true
        val long = 0.35 * kotlin.math.sin(t / 2.1)
        val lat = 0.6 * kotlin.math.sin(t / 1.3)
        _state.update { s ->
            s.copy(
                longG = long, latG = lat, source = "Demo",
                trail = (s.trail + (lat.toFloat() to long.toFloat())).takeLast(30),
                peakAccel = maxOf(s.peakAccel, long), peakBrake = maxOf(s.peakBrake, -long), peakLat = maxOf(s.peakLat, abs(lat)),
                gpsFix = true, gpsSpeedKmh = 72.0, headingDeg = ((t * 8) % 360).toFloat(), altitudeM = 142.0, satellites = 9,
                timers = Timers(zeroTo30 = 2.71, zeroTo60 = 6.84, best0to60 = 6.52, fiveTo60 = 6.41, best5to60 = 6.18, sixtyTo0 = 3.10, quarterEt = 15.21,
                    quarterTrapMph = 92.4, running = null),
            )
        }
    }
}
