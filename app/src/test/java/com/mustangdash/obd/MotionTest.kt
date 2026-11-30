package com.mustangdash.obd

import com.mustangdash.obd.motion.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    private val mph = 1.609344   // km/h per mph

    @Test fun runTimersAndLongitudinalG() {
        var t = 1_000_000L
        // Parked, then a steady 0-60 mph in 6.0 s, sampled at 10 Hz like the HT500 stream.
        repeat(10) { Motion.onObdSpeed(0.0, t); t += 100 }
        val start = t - 100
        for (i in 1..60) { Motion.onObdSpeed(i * mph, start + i * 100L); t = start + i * 100L }
        val s = Motion.state.value
        assertEquals(3.0, s.timers.zeroTo30!!, 0.11)
        assertEquals(6.0, s.timers.zeroTo60!!, 0.11)
        assertEquals(26.82 / 6.0 / 9.80665, s.longG, 0.03)   // ≈ 0.456 g

        // Hold 60 for a moment, then a steady stop from 60 in 3.0 s.
        repeat(5) { t += 100; Motion.onObdSpeed(60 * mph, t) }
        val brake = t
        for (i in 1..30) { Motion.onObdSpeed((60 - i * 2) * mph, brake + i * 100L) }
        val b = Motion.state.value
        assertNotNull(b.timers.sixtyTo0)
        assertEquals(3.0, b.timers.sixtyTo0!!, 0.15)
        assertEquals(0.91, b.peakBrake, 0.1)
    }

    /** Rolling start: crawl at 3 mph, then a steady 3-63 mph in 6 s (10 mph/s) at the car's ~0.76 s speed rate. */
    @Test fun rollingFiveToSixty() {
        Motion.reset()
        var t = 2_000_000L
        repeat(5) { Motion.onObdSpeed(3 * mph, t); t += 760 }
        assertTrue(Motion.state.value.timers.rollArmed && !Motion.state.value.timers.armed)
        val go = t - 760
        var v = 3.0
        var sawRunning = false
        while (v < 63) {
            t += 760; v = 3 + (t - go) / 100.0; Motion.onObdSpeed(minOf(v, 63.0) * mph, t)
            if (v in 10.0..55.0) { assertTrue(Motion.runActive); sawRunning = sawRunning || Motion.state.value.timers.running?.startsWith("5-60") == true }
        }
        assertTrue(sawRunning)
        assertTrue("run over", !Motion.runActive && Motion.state.value.timers.running == null)
        val s = Motion.state.value.timers
        assertEquals(5.5, s.fiveTo60!!, 0.1)
        assertEquals(s.fiveTo60, s.best5to60)
        assertTrue("no standing start", s.zeroTo60 == null)
    }

    /** An ordinary pull-away (to 25 mph, then easing to 15) ends the 0-60 run instead of holding it for 40 s. */
    @Test fun gentlePullAwayEndsRun() {
        Motion.reset()
        var t = 4_000_000L
        for (v in listOf(0.0, 0.0, 4.0, 10.0, 16.0, 22.0, 25.0, 25.0)) { Motion.onObdSpeed(v * mph, t); t += 760 }
        assertTrue(Motion.runActive)
        for (v in listOf(22.0, 19.0)) { Motion.onObdSpeed(v * mph, t); t += 760 }
        assertTrue("run should end", !Motion.runActive)
        assertTrue(Motion.state.value.timers.running == null)
        assertTrue(Motion.state.value.timers.zeroTo30 == null)
    }

    /** Lifting part way (speed falls 5+ mph below its peak) cancels the rolling run. */
    @Test fun rollingRunCancelledByLift() {
        Motion.reset()
        var t = 3_000_000L
        for (v in listOf(2.0, 2.0, 8.0, 20.0, 30.0, 24.0, 30.0, 45.0, 61.0)) { Motion.onObdSpeed(v * mph, t); t += 760 }
        assertTrue(Motion.state.value.timers.fiveTo60 == null)
    }

    /** Frames often arrive in bursts a few ms apart; a 1 km/h step inside a burst must not read as huge g. */
    @Test fun burstySpeedFramesStaySane() {
        var t = 5_000_000L
        repeat(40) { i ->
            val base = 50.0 + (i % 2)       // flickers between 50 and 51 km/h
            Motion.onObdSpeed(base, t); Motion.onObdSpeed(base + 1, t + 3); Motion.onObdSpeed(base, t + 6)
            t += 400
            val g = Motion.state.value.longG
            assertTrue("longG $g", kotlin.math.abs(g) < 0.3)
        }
        assertTrue(Motion.state.value.peakBrake < 1.3)
    }
}

/** Real OBD speeds (ms since start : km/h) from the car, 2026-11-29 20:54: crawl, 3 s data gap, full-throttle pull to 131. */
class MotionRealDriveTest {
    private val pull = ("678:5, 1533:5, 2296:4, 3058:3, 3823:3, 4585:3, 5347:3, 6134:5, 6966:8, 7733:8, 8490:7, 9258:7, " +
        "10015:7, 10783:7, 11540:7, 12308:7, 13066:7, 13858:7, 14590:4, 17690:32, 18449:44, 19250:57, 20031:68, " +
        "20810:76, 21578:83, 22335:91, 23174:99, 23890:106, 24724:114, 25477:121, 26250:127, 27055:131, 27872:129, " +
        "28645:128, 29425:127, 30236:124, 31018:123, 31760:120, 32570:118, 36364:105, 37120:103, 37888:100, " +
        "38666:98, 39433:96, 40188:94, 40950:93, 41729:91, 42515:90, 43255:89, 44054:87, 44844:86, 45624:84, " +
        "46406:82, 47144:81, 47945:80, 48685:79, 49465:78")
        .split(", ").map { it.split(":").let { (t, v) -> t.toLong() to v.toDouble() } }

    @Test fun fullThrottlePullReadsRealisticG() {
        Motion.reset()
        val t0 = 9_000_000L
        var maxAbs = 0.0
        for ((t, kmh) in pull) {
            Motion.onObdSpeed(kmh, t0 + t)
            maxAbs = maxOf(maxAbs, kotlin.math.abs(Motion.state.value.longG))
        }
        val s = Motion.state.value
        // 32→44→57→68 km/h in ~0.78 s steps ≈ 0.45 g; a V6 Mustang can't do much more.
        assertTrue("peak accel ${s.peakAccel}", s.peakAccel in 0.35..0.6)
        assertTrue("max |g| $maxAbs", maxAbs < 0.65)
        assertTrue("peak brake ${s.peakBrake}", s.peakBrake in 0.05..0.3)
        // Rolling start after a data gap: no 0-60 may be claimed.
        assertTrue(s.timers.zeroTo60 == null)
        assertTrue("5-60 across the gap", s.timers.fiveTo60 == null)
    }

    /**
     * At the car's ~0.76 s speed rate the launch falls anywhere between two samples. Steady 10 mph/s launches at
     * eight different phases: 0-60 should read 6.0 s whenever the first moving reading is 3+ km/h (the old midpoint
     * guess was off by up to 0.38 s); below that the midpoint is kept, so within one half sample gap.
     */
    @Test fun launchTimeDoesNotDependOnSamplePhase() {
        for (k in 0 until 8) {
            Motion.reset()
            val phase = k * 95L
            val go = 3_000_000L + phase          // the real moment the car starts moving
            var t = 3_000_000L - 4 * 760
            while (t <= go) { Motion.onObdSpeed(0.0, t); t += 760 }
            val tol = if ((t - go) / 100.0 * 1.609344 >= 3) 0.03 else 0.39
            while (true) {
                val v = (t - go) / 100.0          // mph, 10 mph/s
                Motion.onObdSpeed(minOf(v, 65.0) * 1.609344, t)
                if (v >= 65) break
                t += 760
            }
            assertEquals("phase $phase ms", 6.0, Motion.state.value.timers.zeroTo60!!, tol)
            assertEquals("phase $phase ms", 3.0, Motion.state.value.timers.zeroTo30!!, tol)
        }
    }

    @Test fun refineLaunchStaysBetweenSamples() {
        assertEquals(1_000L, Motion.refineLaunch(1_000, 1_760, 2.0, 2_520, 2.1))   // barely accelerating: clamp to the stop
        assertEquals(1_380L, Motion.refineLaunch(1_000, 1_760, 2.0, 2_520, 6.0))   // steady: 2 m/s at 5.26 m/s² → 0.38 s back
        assertEquals(null, Motion.refineLaunch(1_000, 1_760, 2.0, 2_520, 2.0))
        assertEquals(null, Motion.refineLaunch(1_000, 1_760, 2 / 3.6, 2_520, 5 / 3.6))   // 2 km/h first reading: too coarse
    }
}
