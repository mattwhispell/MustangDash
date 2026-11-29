package com.mustangdash.obd.ui

import com.mustangdash.obd.obd.ObdManager.Derived
import com.mustangdash.obd.obd.Pids
import com.mustangdash.obd.obd.Quantity

/** Everything the UI needs to show one value: label, converted range, units, warn levels. */
data class Metric(
    val key: String,
    val label: String,
    val unit: String,
    val min: Double,
    val max: Double,
    val decimals: Int,
    val convert: (Double) -> Double,
    /** Returns a color level 0=normal 1=warn 2=bad for a *metric* value. */
    val level: (Double) -> Int = { 0 },
)

object Units {
    fun cToF(c: Double) = c * 9 / 5 + 32
    const val KM_TO_MI = 0.621371
    const val KPA_TO_PSI = 0.145038
    const val L_TO_GAL = 0.264172

    private fun quantity(q: Quantity, imperial: Boolean): Triple<String?, (Double) -> Double, Int?> = when {
        !imperial -> Triple(null, { v: Double -> v }, null)
        q == Quantity.TEMP_C -> Triple("°F", ::cToF, 0)
        q == Quantity.SPEED_KMH -> Triple("mph", { v: Double -> v * KM_TO_MI }, 0)
        q == Quantity.DIST_KM -> Triple("mi", { v: Double -> v * KM_TO_MI }, 1)
        q == Quantity.PRESSURE_KPA -> Triple("psi", { v: Double -> v * KPA_TO_PSI }, 1)
        q == Quantity.FLOW_LPH -> Triple("gal/h", { v: Double -> v * L_TO_GAL }, 2)
        else -> Triple(null, { v: Double -> v }, null)
    }

    fun metric(key: String, imperial: Boolean): Metric? {
        Pids.byKey[key]?.let { p ->
            val (u, conv, dec) = quantity(p.quantity, imperial)
            val level: (Double) -> Int = when (key) {
                "coolant", "oiltemp" -> { v -> if (v >= 112) 2 else if (v >= 104) 1 else 0 }
                "ford_tft" -> { v -> if (v >= 120) 2 else if (v >= 105) 1 else 0 }
                "iat" -> { v -> if (v >= 60) 1 else 0 }
                "ecuvolt" -> { v -> if (v < 11.8 || v > 15.2) 2 else if (v < 12.4) 1 else 0 }
                "stft1", "stft2", "ltft1", "ltft2" -> { v -> if (kotlin.math.abs(v) > 15) 2 else if (kotlin.math.abs(v) > 10) 1 else 0 }
                else -> { _ -> 0 }
            }
            return Metric(key, p.name, u ?: p.unit, conv(p.min), conv(p.max), dec ?: p.decimals, conv, level)
        }
        return when (key) {
            Derived.ECONOMY -> if (imperial)
                Metric(key, "Instant Economy", "mpg", 0.0, 50.0, 1, { l100 -> (235.215 / l100).coerceAtMost(99.9) })
            else Metric(key, "Instant Economy", "L/100km", 0.0, 30.0, 1, { it })
            Derived.FUEL_LPH -> if (imperial)
                Metric(key, "Fuel Flow", "gal/h", 0.0, 10.0, 2, { it * L_TO_GAL })
            else Metric(key, "Fuel Flow", "L/h", 0.0, 40.0, 2, { it })
            Derived.BOOST -> if (imperial)
                Metric(key, "Manifold Vacuum", "psi", -15.0, 2.0, 1, { it * KPA_TO_PSI })
            else Metric(key, "Manifold Vacuum", "kPa", -100.0, 15.0, 0, { it })
            Derived.AFR -> Metric(key, "Air/Fuel Ratio", ":1", 10.0, 20.0, 1, { it })
            Derived.ADAPTER_V -> Metric(key, "Battery (adapter)", "V", 10.0, 16.0, 1, { it },
                level = { v -> if (v < 11.8 || v > 15.2) 2 else if (v < 12.2) 1 else 0 })
            else -> null
        }
    }

    fun format(v: Double, decimals: Int): String = when (decimals) {
        0 -> "%.0f".format(v)
        else -> "%.${decimals}f".format(v)
    }

    fun speed(kmh: Double, imperial: Boolean) = if (imperial) kmh * KM_TO_MI else kmh
    fun dist(km: Double, imperial: Boolean) = if (imperial) km * KM_TO_MI else km
}
