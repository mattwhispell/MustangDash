package com.mustangdash.obd

import com.mustangdash.obd.obd.DtcInfo
import com.mustangdash.obd.obd.Elm327
import com.mustangdash.obd.obd.Pids
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtocolTest {

    private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }

    @Test fun singleFrame() {
        val r = Elm327.parseLines(listOf("410C1AF8"))
        assertEquals(1, r.size)
        assertEquals("410C1AF8", hex(r[0]))
        // RPM = (0x1A*256 + 0xF8)/4 = 1726
        assertEquals(1726.0, Pids.byKey["rpm"]!!.decode(intArrayOf(0x1A, 0xF8))!!, 0.01)
    }

    @Test fun spacesAndSearching() {
        val r = Elm327.parseLines(listOf("SEARCHING...", "41 00 BE 3F A8 13"))
        assertEquals("4100BE3FA813", hex(r.single()))
    }

    @Test fun twoEcusAreSeparate() {
        val r = Elm327.parseLines(listOf("4100BE3FA813", "410098180001"))
        assertEquals(2, r.size)
    }

    @Test fun canMultiFrameVin() {
        val lines = listOf("014", "0:490201314641", "1:48503843353544", "2:35353535353535")
        val r = Elm327.parseLines(lines)
        assertEquals(1, r.size)
        assertEquals("4902013146414850384335354435353535353535", hex(r[0]))
    }

    @Test fun errorsAreNull() {
        assertEquals(0, Elm327.parseLines(listOf("NO DATA")).size)
        assertNull(Elm327.parseHex(listOf("UNABLE TO CONNECT")))
        assertNull(Elm327.parseHex(listOf("?")))
    }

    @Test fun dtcDecode() {
        assertEquals("P0301", DtcInfo.decode(0x03, 0x01))
        assertEquals("P0420", DtcInfo.decode(0x04, 0x20))
        assertEquals("C0035", DtcInfo.decode(0x40, 0x35))
        assertEquals("U0100", DtcInfo.decode(0xC1, 0x00))
        assertEquals("P1000", DtcInfo.decode(0x10, 0x00))
    }

    @Test fun fordTransTemp() {
        // 0x0560 / 16 = 86 °C
        assertEquals(86.0, Pids.byKey["ford_tft"]!!.decode(intArrayOf(0x05, 0x60))!!, 0.01)
    }

    @Test fun temps() {
        assertEquals(90.0, Pids.byKey["coolant"]!!.decode(intArrayOf(130))!!, 0.01)
    }
}
