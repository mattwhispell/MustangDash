package com.mustangdash.obd.obd

/** What a value measures, so the UI can convert metric -> imperial. */
enum class Quantity { NONE, TEMP_C, SPEED_KMH, DIST_KM, PRESSURE_KPA, FLOW_LPH }

/**
 * A pollable value. [request] is the hex sent to the ECU ("010C"), [decode] receives the data
 * bytes after the echoed service/PID header (for 010C: just A,B).
 */
data class Pid(
    val key: String,
    val name: String,
    val request: String,
    val unit: String,
    val quantity: Quantity = Quantity.NONE,
    val min: Double = 0.0,
    val max: Double = 100.0,
    val decimals: Int = 0,
    /** Poll on every cycle (dashboard-critical) instead of round-robin. */
    val fast: Boolean = false,
    val decode: (IntArray) -> Double?,
) {
    val mode: Int get() = request.substring(0, 2).toInt(16)
    /** Number of request bytes after the mode byte that the ECU echoes back. */
    val pidBytes: Int get() = (request.length - 2) / 2
    /** For mode 01: the PID number (for the supported-PID bitmap). */
    val pidNumber: Int get() = request.substring(2, 4).toInt(16)
}

private fun IntArray.a() = this[0]
private fun IntArray.ab() = this[0] * 256 + this[1]
private fun IntArray.need(n: Int) = size >= n

object Pids {

    /** Standard SAE J1979 mode 01 PIDs that a 2011-2014 Mustang 3.7L PCM typically answers. */
    val standard: List<Pid> = listOf(
        Pid("rpm", "Engine RPM", "010C", "rpm", max = 7500.0, fast = true) { if (it.need(2)) it.ab() / 4.0 else null },
        Pid("speed", "Vehicle Speed", "010D", "km/h", Quantity.SPEED_KMH, max = 260.0, fast = true) { if (it.need(1)) it.a().toDouble() else null },
        Pid("throttle", "Throttle Position", "0111", "%", fast = true, decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("load", "Calculated Engine Load", "0104", "%", fast = true, decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("maf", "Mass Air Flow", "0110", "g/s", max = 300.0, decimals = 2, fast = true) { if (it.need(2)) it.ab() / 100.0 else null },
        Pid("coolant", "Coolant Temp", "0105", "°C", Quantity.TEMP_C, min = -40.0, max = 130.0) { if (it.need(1)) it.a() - 40.0 else null },
        Pid("iat", "Intake Air Temp", "010F", "°C", Quantity.TEMP_C, min = -40.0, max = 80.0) { if (it.need(1)) it.a() - 40.0 else null },
        Pid("timing", "Ignition Timing Advance", "010E", "°", min = -20.0, max = 50.0, decimals = 1) { if (it.need(1)) it.a() / 2.0 - 64 else null },
        Pid("stft1", "Short Term Fuel Trim B1", "0106", "%", min = -25.0, max = 25.0, decimals = 1) { if (it.need(1)) (it.a() - 128) * 100.0 / 128 else null },
        Pid("ltft1", "Long Term Fuel Trim B1", "0107", "%", min = -25.0, max = 25.0, decimals = 1) { if (it.need(1)) (it.a() - 128) * 100.0 / 128 else null },
        Pid("stft2", "Short Term Fuel Trim B2", "0108", "%", min = -25.0, max = 25.0, decimals = 1) { if (it.need(1)) (it.a() - 128) * 100.0 / 128 else null },
        Pid("ltft2", "Long Term Fuel Trim B2", "0109", "%", min = -25.0, max = 25.0, decimals = 1) { if (it.need(1)) (it.a() - 128) * 100.0 / 128 else null },
        Pid("map", "Intake Manifold Pressure", "010B", "kPa", Quantity.PRESSURE_KPA, max = 255.0) { if (it.need(1)) it.a().toDouble() else null },
        Pid("fuelpress", "Fuel Pressure (gauge)", "010A", "kPa", Quantity.PRESSURE_KPA, max = 765.0) { if (it.need(1)) it.a() * 3.0 else null },
        Pid("fuellevel", "Fuel Level", "012F", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("baro", "Barometric Pressure", "0133", "kPa", Quantity.PRESSURE_KPA, max = 110.0) { if (it.need(1)) it.a().toDouble() else null },
        Pid("ecuvolt", "Control Module Voltage", "0142", "V", min = 10.0, max = 16.0, decimals = 2) { if (it.need(2)) it.ab() / 1000.0 else null },
        Pid("ambient", "Ambient Air Temp", "0146", "°C", Quantity.TEMP_C, min = -40.0, max = 60.0) { if (it.need(1)) it.a() - 40.0 else null },
        Pid("oiltemp", "Engine Oil Temp", "015C", "°C", Quantity.TEMP_C, min = -40.0, max = 150.0) { if (it.need(1)) it.a() - 40.0 else null },
        Pid("cat11", "Catalyst Temp B1S1", "013C", "°C", Quantity.TEMP_C, max = 1000.0) { if (it.need(2)) it.ab() / 10.0 - 40 else null },
        Pid("cat21", "Catalyst Temp B2S1", "013D", "°C", Quantity.TEMP_C, max = 1000.0) { if (it.need(2)) it.ab() / 10.0 - 40 else null },
        Pid("absload", "Absolute Load", "0143", "%", max = 200.0, decimals = 1) { if (it.need(2)) it.ab() * 100.0 / 255 else null },
        Pid("lambda_cmd", "Commanded Air/Fuel (λ)", "0144", "λ", min = 0.5, max = 1.5, decimals = 3) { if (it.need(2)) it.ab() * 2.0 / 65536 else null },
        Pid("relthrottle", "Relative Throttle", "0145", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("throttle_b", "Absolute Throttle B", "0147", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("pedal_d", "Accelerator Pedal D", "0149", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("pedal_e", "Accelerator Pedal E", "014A", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("throttle_cmd", "Commanded Throttle", "014C", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("o2_b1s1", "Wideband O2 B1S1 (λ)", "0134", "λ", min = 0.5, max = 1.5, decimals = 3) { if (it.need(2)) it.ab() * 2.0 / 65536 else null },
        Pid("o2_b2s1", "Wideband O2 B2S1 (λ)", "0138", "λ", min = 0.5, max = 1.5, decimals = 3) { if (it.need(2)) it.ab() * 2.0 / 65536 else null },
        Pid("o2_b1s2", "O2 Sensor B1S2", "0115", "V", max = 1.275, decimals = 3) { if (it.need(1)) it.a() / 200.0 else null },
        Pid("o2_b2s2", "O2 Sensor B2S2", "0119", "V", max = 1.275, decimals = 3) { if (it.need(1)) it.a() / 200.0 else null },
        // Bank 1 fuel system status: 1 open loop (cold), 2 closed loop, 4 open loop (load/decel), 8 open loop (fault), 16 closed loop (fault)
        Pid("fuelsys", "Fuel System Status", "0103", "", max = 16.0) { if (it.need(1)) it.a().toDouble() else null },
        Pid("evap_press", "EVAP Vapor Pressure", "0132", "Pa", min = -2000.0, max = 2000.0, decimals = 1) {
            if (it.need(2)) (it.ab().let { v -> if (v > 32767) v - 65536 else v }) / 4.0 else null
        },
        Pid("evap", "EVAP Purge Commanded", "012E", "%", decimals = 1) { if (it.need(1)) it.a() * 100.0 / 255 else null },
        Pid("fuelrate", "Engine Fuel Rate", "015E", "L/h", Quantity.FLOW_LPH, max = 50.0, decimals = 2) { if (it.need(2)) it.ab() / 20.0 else null },
        Pid("runtime", "Run Time Since Start", "011F", "s", max = 65535.0) { if (it.need(2)) it.ab().toDouble() else null },
        Pid("warmups", "Warm-ups Since Codes Cleared", "0130", "", max = 255.0) { if (it.need(1)) it.a().toDouble() else null },
        Pid("dist_mil", "Distance With MIL On", "0121", "km", Quantity.DIST_KM, max = 65535.0) { if (it.need(2)) it.ab().toDouble() else null },
        Pid("dist_clr", "Distance Since Codes Cleared", "0131", "km", Quantity.DIST_KM, max = 65535.0) { if (it.need(2)) it.ab().toDouble() else null },
        Pid("time_clr", "Time Since Codes Cleared", "014E", "min", max = 65535.0) { if (it.need(2)) it.ab().toDouble() else null },
    )

    /**
     * Ford-specific mode 22 PIDs addressed to the PCM (7E0). These are community-documented,
     * not guaranteed for every calibration; each one is tried once and hidden if the PCM says no.
     */
    val ford: List<Pid> = listOf(
        // 6R80 automatic: transmission fluid temperature, signed 16-bit / 16 = °C
        Pid("ford_tft", "Trans Fluid Temp (Ford)", "221E1C", "°C", Quantity.TEMP_C, min = -40.0, max = 150.0) {
            if (it.need(2)) (it.ab().let { v -> if (v > 32767) v - 65536 else v }) / 16.0 else null
        },
    )

    val all: List<Pid> = standard + ford
    val byKey: Map<String, Pid> = all.associateBy { it.key }
}
