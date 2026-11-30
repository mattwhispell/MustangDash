package com.mustangdash.obd.obd

data class Dtc(val code: String, val pending: Boolean) {
    val description: String get() = DtcInfo.describe(code)
}

object DtcInfo {
    /** Two DTC bytes -> "P0301". */
    fun decode(b1: Int, b2: Int): String {
        val letter = "PCBU"[(b1 shr 6) and 0x03]
        val d1 = (b1 shr 4) and 0x03
        return "%c%d%X%02X".format(letter, d1, b1 and 0x0F, b2)
    }

    fun describe(code: String): String = KNOWN[code.substringBefore('-')] ?: when {
        code.startsWith("P0") || code.startsWith("P2") -> "Generic powertrain code"
        code.startsWith("P1") -> "Ford-specific powertrain code"
        code.startsWith("C") -> "Chassis (ABS/traction) code"
        code.startsWith("B") -> "Body code"
        code.startsWith("U") -> "Network / communication code"
        else -> ""
    }

    // Common codes on 2011-2014 Mustang 3.7L (Cyclone) and generic ones worth naming.
    private val KNOWN = mapOf(
        "P0011" to "Camshaft position timing over-advanced (Bank 1)",
        "P0012" to "Camshaft position timing over-retarded (Bank 1)",
        "P0021" to "Camshaft position timing over-advanced (Bank 2)",
        "P0022" to "Camshaft position timing over-retarded (Bank 2)",
        "P0016" to "Crank/cam position correlation (Bank 1)",
        "P0018" to "Crank/cam position correlation (Bank 2)",
        "P0101" to "MAF sensor range/performance",
        "P0102" to "MAF sensor circuit low",
        "P0103" to "MAF sensor circuit high",
        "P0113" to "Intake air temp sensor circuit high",
        "P0117" to "Coolant temp sensor circuit low",
        "P0118" to "Coolant temp sensor circuit high",
        "P0121" to "Throttle position sensor range/performance",
        "P0128" to "Coolant below thermostat regulating temp (thermostat)",
        "P0131" to "O2 sensor circuit low voltage (B1S1)",
        "P0133" to "O2 sensor slow response (B1S1)",
        "P0171" to "System too lean (Bank 1)",
        "P0172" to "System too rich (Bank 1)",
        "P0174" to "System too lean (Bank 2)",
        "P0175" to "System too rich (Bank 2)",
        "P0300" to "Random/multiple cylinder misfire",
        "P0301" to "Cylinder 1 misfire",
        "P0302" to "Cylinder 2 misfire",
        "P0303" to "Cylinder 3 misfire",
        "P0304" to "Cylinder 4 misfire",
        "P0305" to "Cylinder 5 misfire",
        "P0306" to "Cylinder 6 misfire",
        "P0316" to "Misfire detected on startup (first 1000 revs)",
        "P0320" to "Ignition/distributor engine speed input circuit",
        "P0340" to "Camshaft position sensor circuit (Bank 1)",
        "P0345" to "Camshaft position sensor circuit (Bank 2)",
        "P0401" to "EGR flow insufficient",
        "P0420" to "Catalyst efficiency below threshold (Bank 1)",
        "P0430" to "Catalyst efficiency below threshold (Bank 2)",
        "P0442" to "EVAP system small leak",
        "P0455" to "EVAP system large leak (check gas cap)",
        "P0456" to "EVAP system very small leak",
        "P0457" to "EVAP leak detected (fuel cap loose/off)",
        "P0500" to "Vehicle speed sensor",
        "P0505" to "Idle air control system",
        "P0562" to "System voltage low",
        "P0563" to "System voltage high",
        "P0603" to "PCM keep-alive memory error",
        "P0700" to "Transmission control system (see TCM codes)",
        "P0715" to "Turbine/input shaft speed sensor",
        "P0731" to "Gear 1 incorrect ratio",
        "P0732" to "Gear 2 incorrect ratio",
        "P0733" to "Gear 3 incorrect ratio",
        "P0734" to "Gear 4 incorrect ratio",
        "P1000" to "OBD monitors not complete (normal after battery disconnect / code clear)",
        "P1450" to "Unable to bleed up fuel tank vacuum",
        "P2195" to "O2 sensor signal stuck lean (B1S1)",
        "P2196" to "O2 sensor signal stuck rich (B1S1)",
        "P2197" to "O2 sensor signal stuck lean (B2S1)",
        "P2198" to "O2 sensor signal stuck rich (B2S1)",
        "P2270" to "O2 sensor signal stuck lean (B1S2)",
        "P2272" to "O2 sensor signal stuck lean (B2S2)",
        "U0100" to "Lost communication with ECM/PCM",
        "U0101" to "Lost communication with TCM",
        "U0121" to "Lost communication with ABS module",
        "U0140" to "Lost communication with body control module",
        "U0155" to "Lost communication with instrument cluster",
        "U0256" to "Lost communication with front controls interface module",
        "U0401" to "Invalid data received from the engine computer (PCM)",
        "U3003" to "Battery voltage out of range (seen during cranking / low battery)",
    )
}
