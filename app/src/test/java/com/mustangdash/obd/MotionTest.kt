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
