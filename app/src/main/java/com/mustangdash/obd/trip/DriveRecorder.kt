package com.mustangdash.obd.trip

import android.content.Context
import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** One recorded drive file, for the Tools page. */
data class DriveFile(val file: File, val startedAt: Long, val rows: Int, val sizeKb: Long, val maxKmh: Double, val distanceKm: Double)

/**
 * Optional drive recorder: one CSV per drive in the logs folder (`drives/drive_<time>.csv`, mirrored to the USB
 * stick with the rest of the logs). Four rows a second with what the dash shows; no GPS position (privacy).
 * A new file starts after [NEW_FILE_GAP_MS] without samples, like a new drive in [TripLog].
 */
object DriveRecorder {
    const val NEW_FILE_GAP_MS = 10 * 60_000L
    const val HEADER = "time,elapsed_s,speed_kmh,rpm,throttle_pct,load_pct,maf_gs,coolant_c,trans_c,volts,gear,long_g,lat_g,fuel_lph"

    private const val PREFS = "ui"
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "recorder").apply { isDaemon = true } }
    private var appContext: Context? = null
    private var out: BufferedWriter? = null
    private var startedAt = 0L
    private var lastAt = 0L
    private var lastFlush = 0L
    private var rows = 0
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** "Recording drive_20261130_071502.csv (1,234 rows)" or "Off". */
    private val _status = MutableStateFlow("Waiting for live data")
    val status: StateFlow<String> = _status.asStateFlow()

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        _enabled.value = ctx.getSharedPreferences(PREFS, 0).getBoolean("recorder", true)
        if (!_enabled.value) _status.value = "Off"
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        appContext?.getSharedPreferences(PREFS, 0)?.edit()?.putBoolean("recorder", on)?.apply()
        if (!on) { io.execute { close() }; _status.value = "Off" } else _status.value = "Waiting for live data"
    }

    fun dir(): File = File(LogStore.root(), "drives")

    /** One row from the live values (ObdManager keys). Call ~4×/s while live data flows (not in demo). */
    fun sample(v: Map<String, Double>, longG: Double, latG: Double, lph: Double?, now: Long = System.currentTimeMillis()) {
        if (!_enabled.value) return
        val row = listOf(v["speed"], v["rpm"], v["throttle"], v["load"], v["maf"], v["coolant"], v["ford_tft"],
            v["ecuvolt"] ?: v["d_adapter_v"], v["d_gear"], longG, latG, lph)
        io.execute {
            try {
                if (out == null || now - lastAt > NEW_FILE_GAP_MS) open(now)
                val w = out ?: return@execute
                lastAt = now
                w.write(ts.format(Date(now))); w.write(",")
                w.write("%.2f".format(Locale.US, (now - startedAt) / 1000.0))
                for (x in row) { w.write(","); if (x != null) w.write(fmt(x)) }
                w.write("\n")
                rows++
                if (now - lastFlush > 5_000) {   // the head unit can lose power at any moment
                    w.flush(); lastFlush = now
                    _status.value = "Recording ${fileName(startedAt)} (%,d rows)".format(rows)
                }
            } catch (t: Throwable) {
                _status.value = "Recorder error: ${t.message}"
                close()
            }
        }
    }

    private fun fmt(x: Double) = if (x == Math.rint(x) && kotlin.math.abs(x) < 1e6) x.toLong().toString() else "%.3f".format(Locale.US, x)

    private fun fileName(t: Long) = "drive_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(t))}.csv"

    private fun open(now: Long) {
        close()
        val d = dir().apply { mkdirs() }
        // Keep the 60 newest drives.
        d.listFiles { f -> f.name.startsWith("drive_") }?.sortedByDescending { it.name }?.drop(59)?.forEach { it.delete() }
        val f = File(d, fileName(now))
        out = f.bufferedWriter().apply { write(HEADER); write("\n") }
        startedAt = now; lastAt = now; lastFlush = now; rows = 0
        LogStore.write("Drive recorder: ${f.absolutePath}")
    }

    private fun close() {
        try { out?.flush(); out?.close() } catch (_: Throwable) {}
        out = null
    }

    /** Recent drive files with a quick summary (reads each file once; call off the main thread). */
    fun recent(limit: Int = 30): List<DriveFile> {
        io.submit { try { out?.flush() } catch (_: Throwable) {} }.get()
        return dir().listFiles { f -> f.name.startsWith("drive_") && f.name.endsWith(".csv") }.orEmpty()
            .sortedByDescending { it.name }.take(limit).map { summarize(it) }
    }

    fun summarize(f: File): DriveFile {
        var rows = 0; var maxKmh = 0.0; var dist = 0.0; var lastT: Double? = null
        f.useLines { lines ->
            lines.drop(1).forEach { line ->
                val p = line.split(",")
                val t = p.getOrNull(1)?.toDoubleOrNull() ?: return@forEach
                val kmh = p.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                lastT?.let { lt -> val dt = t - lt; if (dt in 0.0..5.0) dist += kmh * dt / 3600 }
                lastT = t; rows++; maxKmh = maxOf(maxKmh, kmh)
            }
        }
        val started = try { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(f.name.removePrefix("drive_").removeSuffix(".csv"))?.time } catch (_: Throwable) { null }
        return DriveFile(f, started ?: f.lastModified(), rows, f.length() / 1024, maxKmh, dist)
    }
}
