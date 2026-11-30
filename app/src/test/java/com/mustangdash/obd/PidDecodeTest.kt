package com.mustangdash.obd

import com.mustangdash.obd.obd.DtcInfo
import com.mustangdash.obd.obd.Pids
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAE J1979 formulas for the PIDs the dashboard relies on, plus short/odd replies. */
class PidDecodeTest {

    private fun d(key: String, vararg b: Int) = Pids.byKey.getValue(key).decode(b)

    @Test fun fastPids() {
        assertEquals(0.0, d("rpm", 0, 0)!!, 1e-9)
        assertEquals(16383.75, d("rpm", 0xFF, 0xFF)!!, 1e-9)
        assertEquals(131.0, d("speed", 131)!!, 1e-9)
        assertEquals(100.0, d("throttle", 255)!!, 1e-9)
        assertEquals(50.2, d("load", 128)!!, 0.01)
        assertEquals(6.55, d("maf", 0x02, 0x8F)!!, 1e-9)
    }

    @Test fun signedAndOffsetFormulas() {
        assertEquals(-40.0, d("iat", 0)!!, 1e-9)
        assertEquals(-64.0, d("timing", 0)!!, 1e-9)
        assertEquals(12.0, d("timing", 152)!!, 1e-9)
        assertEquals(-100.0, d("stft1", 0)!!, 1e-9)
        assertEquals(0.0, d("ltft2", 128)!!, 1e-9)
        assertEquals(99.21875, d("stft2", 255)!!, 1e-9)
        // EVAP vapour pressure is a signed 16-bit value in quarter-pascals.
        assertEquals(-1.0, d("evap_press", 0xFF, 0xFC)!!, 1e-9)
        assertEquals(250.0, d("evap_press", 0x03, 0xE8)!!, 1e-9)
        // Ford trans temp is signed too: below freezing on a cold morning.
        assertEquals(-10.0, d("ford_tft", 0xFF, 0x60)!!, 1e-9)
    }

    @Test fun twoBytePids() {
        assertEquals(14.2, d("ecuvolt", 0x37, 0x78)!!, 1e-9)
        assertEquals(1.0, d("lambda_cmd", 0x80, 0x00)!!, 1e-9)
        assertEquals(1.0, d("o2_b1s1", 0x80, 0x00)!!, 1e-9)
        assertEquals(460.0, d("cat11", 0x13, 0x88)!!, 1e-9)
        assertEquals(12.5, d("fuelrate", 0x00, 0xFA)!!, 1e-9)
        assertEquals(0.45, d("o2_b1s2", 90)!!, 1e-9)
        assertEquals(300.0, d("fuelpress", 100)!!, 1e-9)
    }

    @Test fun shortRepliesAreNull() {
        for (p in Pids.all) {
            val needed = if (p.decode(intArrayOf(1, 1)) != null && p.decode(intArrayOf(1)) == null) 2 else 1
            assertNull("${p.key} with no bytes", p.decode(intArrayOf()))
            if (needed == 2) assertNull("${p.key} with one byte", p.decode(intArrayOf(1)))
        }
    }

    @Test fun requestShape() {
        val rpm = Pids.byKey.getValue("rpm")
        assertEquals(1, rpm.mode)
        assertEquals(1, rpm.pidBytes)
        assertEquals(0x0C, rpm.pidNumber)
        val tft = Pids.byKey.getValue("ford_tft")
        assertEquals(0x22, tft.mode)
        assertEquals(2, tft.pidBytes)
        // Keys are unique, so byKey loses nothing.
        assertEquals(Pids.all.size, Pids.byKey.size)
        assertTrue(Pids.standard.count { it.fast } >= 4)
    }

    @Test fun dtcDescriptions() {
        assertEquals("Cylinder 3 misfire", DtcInfo.describe("P0303"))
        // Module codes carry a "-xx" failure-type suffix; the base code still names it.
        assertEquals("Lost communication with ECM/PCM", DtcInfo.describe("U0100-00"))
        assertEquals("Ford-specific powertrain code", DtcInfo.describe("P1234"))
        assertEquals("Generic powertrain code", DtcInfo.describe("P2999"))
        assertEquals("Body code", DtcInfo.describe("B1318"))
        assertEquals("B1318", DtcInfo.decode(0x93, 0x18))
        assertEquals("", DtcInfo.describe("X0000"))
    }
}
