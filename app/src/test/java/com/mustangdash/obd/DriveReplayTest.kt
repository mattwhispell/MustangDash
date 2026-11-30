package com.mustangdash.obd

import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.obd.GearEstimator
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Replays streamed RPM/speed from car session logs through the gear estimator, the G-meter and the run
 * timers, and prints what they would have shown. Only runs when MUSTANGDASH_REPLAY_DIR points at a folder
 * of CSVs (`t_ms,pid,data`, made from session logs by tools/log_extract.py); the car logs themselves stay
 * off the repo (they hold the VIN).
 */
class DriveReplayTest {
    data class Sample(val t: Long, val pid: Int, val data: IntArray)

    companion object {
        fun load(f: File): List<Sample> = f.readLines().drop(1).mapNotNull { l ->
            val p = l.split(",")
            if (p.size < 3) null else Sample(p[0].toLong(), p[1].toInt(16), p[2].split(" ").filter { it.isNotEmpty() }.map { it.toInt(16) }.toIntArray())
        }.sortedBy { it.t }

        /** What the app shows, replayed: gear per 250 ms tick (like ObdManager's stream loop), g, timers. */
        fun replay(samples: List<Sample>, out: (String) -> Unit = ::println): Map<String, Any?> {
            Motion.reset()
            val gear = GearEstimator()
            var rpm: Double? = null
            var kmh: Double? = null
            var lastRpmAt = 0L; var lastKmhAt = 0L
            var nextTick = samples.firstOrNull()?.t ?: 0L
            val gearTicks = sortedMapOf<String, Int>()
            var maxAbsG = 0.0; var maxAt = 0L
            var flips = 0; var lastGear: Int? = null
            val badGears = mutableListOf<String>()
            for (s in samples) {
                while (nextTick <= s.t) {
                    val g = gear.update(rpm, kmh)
                    gearTicks[g?.toString() ?: "-"] = (gearTicks[g?.toString() ?: "-"] ?: 0) + 1
                    if (g != null && lastGear != null && g != lastGear) flips++
                    // Wrong gear check: 1st above 85 km/h would be ~7,400 rpm (past redline); 5th/6th under 40 km/h would
                    // be under ~730 rpm (below idle). 5th at 44-49 km/h on a coast-down and 1st to 68 km/h at WOT are real.
                    val k = kmh
                    if (g != null && k != null && ((g >= 5 && k < 40) || (g == 1 && k > 85)))
                        badGears += "t=%d gear %d at %.0f km/h %.0f rpm".format(nextTick, g, k, rpm ?: 0.0)
                    if (g != null) lastGear = g
                    nextTick += 250
                }
                when (s.pid) {
                    0x0C -> if (s.data.size >= 2) { rpm = (s.data[0] * 256 + s.data[1]) / 4.0; lastRpmAt = s.t }
                    0x0D -> if (s.data.isNotEmpty()) {
                        kmh = s.data[0].toDouble(); lastKmhAt = s.t
                        Motion.onObdSpeed(kmh!!, s.t)
                        val g = Motion.state.value.longG
                        if (kotlin.math.abs(g) > maxAbsG) { maxAbsG = kotlin.math.abs(g); maxAt = s.t }
                    }
                }
            }
            val st = Motion.state.value
            val r = mapOf(
                "gearTicks" to gearTicks, "gearChanges" to flips, "badGears" to badGears.size,
                "maxAbsG" to maxAbsG, "maxAt" to maxAt, "peakAccel" to st.peakAccel, "peakBrake" to st.peakBrake,
                "k" to gear.k, "timers" to st.timers,
            )
            out(r.toString())
            badGears.take(8).forEach { out("  $it") }
            return r
        }
    }

    @Test fun replayCarLogs() {
        val dir = System.getenv("MUSTANGDASH_REPLAY_DIR")?.let(::File)
        assumeTrue("set MUSTANGDASH_REPLAY_DIR to replay car logs", dir != null && dir.isDirectory)
        val report = StringBuilder()
        for (f in dir!!.listFiles { x -> x.name.endsWith(".csv") }!!.sortedBy { it.name }) {
            val samples = load(f)
            if (samples.none { it.pid == 0x0D && it.data.firstOrNull()?.let { v -> v > 5 } == true }) continue
            report.append("== ${f.name} (${samples.size} values)\n")
            replay(samples) { report.append(it).append('\n') }
        }
        File(dir, "replay_report.txt").writeText(report.toString())
        println(report)
    }
}
