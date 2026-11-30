package com.mustangdash.obd.obd

import kotlin.math.abs
import kotlin.math.ln

/**
 * Current gear from engine RPM ÷ road speed. Neither the HT500's standard PIDs nor the head unit's CAN box
 * report the gear, but every gear has its own RPM-per-km/h ratio: (6R80 automatic ratio) × [k], where [k]
 * folds in the axle ratio and tire size. Past drives cluster at ~88+ / 49 / 32 / 24 / 18 rpm per km/h
 * (1st-5th), which fits k ≈ 21 (2.73 axle, ~690 mm tires). [k] keeps learning from clean cruising samples.
 *
 * Returns null while shifting, coasting with the torque converter unlocked, or below walking speed.
 */
class GearEstimator {
    /** rpm per km/h per unit of gear ratio. */
    var k = 21.0
        private set

    private var last: Int? = null
    private var candidate: Int? = null
    private var misses = 0

    /** Call a few times a second; holds the last gear through short gaps (a shift takes ~0.5 s). */
    fun update(rpm: Double?, kmh: Double?): Int? {
        val g = raw(rpm, kmh)
        if (g == null) {
            // Far more rpm per km/h than the held gear (slowing down with the converter unlocked, or a kickdown):
            // that gear is gone, so don't keep showing it. A ratio falling toward the next gear (upshift) still holds.
            val held = last
            val dropped = held != null && rpm != null && kmh != null && rpm >= 500 &&
                (kmh < 8 || rpm / kmh > 1.25 * k * RATIOS[held - 1])
            if (dropped || ++misses >= 6) { last = null; candidate = null }
            return last
        }
        misses = 0
        // Two readings in a row before changing, so a single mismatched rpm/speed pair doesn't flicker.
        if (g == last) candidate = null
        else if (g == candidate) { last = g; candidate = null }
        else candidate = g
        return last
    }

    fun raw(rpm: Double?, kmh: Double?): Int? {
        if (rpm == null || kmh == null || kmh < 8 || rpm < 500) return null
        val r = rpm / kmh
        var best = 0
        var err = Double.MAX_VALUE
        RATIOS.forEachIndexed { i, g ->
            val e = abs(ln(r / (k * g)))
            if (e < err) { err = e; best = i }
        }
        // 1st at low speed: the torque converter slips, so the ratio runs above 1st's.
        if (r >= 0.92 * k * RATIOS[0] && kmh < 40) return 1
        if (err > 0.09) return null
        if (err < 0.04 && best >= 2 && kmh > 30) k = (k * 0.995 + r / RATIOS[best] * 0.005).coerceIn(18.0, 25.0)
        return best + 1
    }

    companion object {
        /** Ford 6R80 gear ratios (2011-2014 Mustang automatic). */
        val RATIOS = doubleArrayOf(4.171, 2.340, 1.521, 1.143, 0.867, 0.691)
    }
}
