package com.mustangdash.obd

import com.mustangdash.obd.obd.ObdManager.Derived
import com.mustangdash.obd.obd.TireState
import com.mustangdash.obd.warn.WarnSettings
import com.mustangdash.obd.warn.Warning
import com.mustangdash.obd.warn.WarningDebouncer
import com.mustangdash.obd.warn.WarningRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WarningsTest {
    private val s = WarnSettings()
    private fun ids(v: Map<String, Double>, tires: TireState? = null, mil: Boolean? = null) =
        WarningRules.evaluate(v, tires, mil, s, imperial = true).map { it.id }

    @Test fun normalDriveFromTheLogsIsQuiet() {
        // Values seen on the car 2026-11-29: coolant 92 °C, trans 81 °C, 14.1 V running, tires 35/38/35/35.
        val v = mapOf("coolant" to 92.0, "ford_tft" to 81.0, "rpm" to 800.0, "ecuvolt" to 14.1)
        assertTrue(ids(v, TireState(35.5, 38.0, 34.8, 34.5), mil = false).isEmpty())
    }

    @Test fun eachRuleFires() {
        assertEquals(listOf("coolant"), ids(mapOf("coolant" to 114.0)))           // 237 °F
        assertEquals(listOf("trans"), ids(mapOf("ford_tft" to 117.0)))           // 243 °F
        assertEquals(listOf("volt_low"), ids(mapOf("rpm" to 750.0, "ecuvolt" to 12.1)))
        assertTrue(ids(mapOf("rpm" to 0.0, "ecuvolt" to 12.1)).isEmpty())          // engine off: 12.1 V is normal
        assertEquals(listOf("volt_high"), ids(mapOf("ecuvolt" to 15.6)))
        assertEquals(listOf("tire"), ids(emptyMap(), TireState(35.0, 26.0, 35.0, 35.0)))
        assertEquals(listOf("mil"), ids(emptyMap(), mil = true))
        assertTrue(WarningRules.evaluate(mapOf("coolant" to 130.0), null, true, s.copy(enabled = false), true).isEmpty())
    }

    @Test fun tireDetailAndSeverity() {
        val w = WarningRules.evaluate(emptyMap(), TireState(20.0, 27.0, 35.0, 35.0), null, s, true).single()
        assertEquals("LF 20 psi, RF 27 psi", w.detail)
        assertTrue(w.critical)   // 20 < 28 - 6
    }

    @Test fun debounce() {
        val d = WarningDebouncer()
        val hot = listOf(Warning("coolant", "Engine hot", "Coolant 236°F", true))
        assertTrue(d.update(0, hot).isEmpty())            // must last 3 s
        assertTrue(d.update(1_000, emptyList()).isEmpty())
        assertTrue(d.update(2_000, hot).isEmpty())         // restarted
        assertTrue(d.update(4_000, hot).isEmpty())
        assertEquals(1, d.update(5_000, hot).size)
        assertEquals(1, d.update(8_000, emptyList()).size) // stays 5 s after it clears
        assertTrue(d.update(10_000, emptyList()).isEmpty())
        // Tire / check-engine come from one-off reads: shown at once.
        assertEquals(1, d.update(11_000, listOf(Warning("tire", "Tire pressure low", "LF 25 psi", false))).size)
    }

    /** Engine off with the head unit still on: the last RPM is stale, so a resting 12.2 V battery is not "Not charging". */
    @Test fun staleRpmIsNotRunning() {
        val s = WarnSettings()
        val v = mapOf("rpm" to 700.0, Derived.ADAPTER_V to 12.2, "coolant" to 120.0)
        assertTrue("volt_low" in WarningRules.evaluate(v, null, null, s, true) { 1_000L }.map { it.id })
        val stale = WarningRules.evaluate(v, null, null, s, true) { k -> if (k == "rpm") 60_000L else 1_000L }.map { it.id }
        assertTrue("volt_low" !in stale)
        assertTrue("coolant" in stale)   // a recent coolant reading still counts
        // A coolant reading from 10 minutes ago doesn't.
        assertTrue(WarningRules.evaluate(v, null, null, s, true) { 600_000L }.none { it.id == "coolant" })
    }

    /** Highway: trans temp is read only every ~15 min while moving, so a 12 min old reading still counts while running. */
    @Test fun transTempFromServiceReadCountsWhileRunning() {
        val s = WarnSettings()
        val v = mapOf("rpm" to 2000.0, "ford_tft" to 120.0)   // 248 °F
        val age12min: (String) -> Long = { k -> if (k == "ford_tft") 12 * 60_000L else 500L }
        assertTrue("trans" in WarningRules.evaluate(v, null, null, s, true, ageMs = age12min).map { it.id })
        // Older than one overdue service cycle: ignored.
        assertTrue(WarningRules.evaluate(v, null, null, s, true) { k -> if (k == "ford_tft") 17 * 60_000L else 500L }.isEmpty())
        // Engine off (stale rpm): back to the normal 6 min limit.
        assertTrue(WarningRules.evaluate(v, null, null, s, true) { k -> if (k == "ford_tft") 12 * 60_000L else 60_000L }.isEmpty())
        // Other slow values keep the 6 min limit even while running.
        assertTrue(WarningRules.evaluate(mapOf("rpm" to 2000.0, "coolant" to 120.0), null, null, s, true, ageMs = { k -> if (k == "coolant") 12 * 60_000L else 500L }).isEmpty())
    }

    @Test fun fuelLowShowsRangeLeft() {
        val s = WarnSettings()
        val w = WarningRules.evaluate(mapOf("fuellevel" to 8.0), null, null, s, true, rangeKm = 48.28).single()
        assertTrue(w.id == "fuel" && !w.critical && w.detail == "8% of the tank · about 30 mi left")
        assertTrue(WarningRules.evaluate(mapOf("fuellevel" to 8.0), null, null, s, true).single().detail == "8% of the tank")
        assertTrue(WarningRules.evaluate(mapOf("fuellevel" to 12.0), null, null, s, true).isEmpty())
        assertTrue(WarningRules.evaluate(mapOf("fuellevel" to 8.0), null, null, s.copy(fuelLowPct = 0), true).isEmpty())
        // Fuel level changes slowly: a 20 min old reading still counts, a 40 min old one doesn't.
        assertTrue(WarningRules.evaluate(mapOf("fuellevel" to 8.0), null, null, s, true) { 20 * 60_000L }.isNotEmpty())
        assertTrue(WarningRules.evaluate(mapOf("fuellevel" to 8.0), null, null, s, true) { 40 * 60_000L }.isEmpty())
    }
}
