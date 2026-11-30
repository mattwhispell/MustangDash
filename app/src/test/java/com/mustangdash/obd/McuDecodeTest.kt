package com.mustangdash.obd

import com.mustangdash.obd.probe.McuDecode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Byte strings from the 2026-11-29 guided capture (docs/dynavin-mcu-protocol.md). */
class McuDecodeTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun heartbeatLightsAndReverse() {
        assertEquals(true to false, McuDecode.heartbeat(hex("15 53 01 20")))   // headlights on
        assertEquals(false to false, McuDecode.heartbeat(hex("15 13 00 20")))  // off
        assertEquals(true to true, McuDecode.heartbeat(hex("15 57 01 20")))    // reverse
    }

    @Test fun outsideTemperature() {
        assertEquals(48.0, McuDecode.outsideF(hex("01 00 E0 01 E0 01"))!!, 1e-9)
        assertEquals(50.0, McuDecode.outsideF(hex("01 00 F4 01 F4 01"))!!, 1e-9)
    }

    @Test fun climate() {
        val c = McuDecode.climate(hex("41 01 61 70 50 11 BC 02 FF FF FF FF 00 FF 00 00"))!!
        assertEquals(false, c.ac); assertEquals(7, c.fan); assertEquals(false, c.recirc); assertEquals(70.0, c.setF, 1e-9)
        val d = McuDecode.climate(hex("81 01 51 32 60 12 D0 02 FF FF FF FF 00 FF 00 00"))!!
        assertEquals(true, d.ac); assertEquals(3, d.fan); assertEquals(true, d.recirc); assertEquals(72.0, d.setF, 1e-9)
    }

    @Test fun keys() {
        assertEquals("Volume +", McuDecode.key(hex("F5 8B 13 01 0C 00 11 00")))
        assertEquals("Fan +", McuDecode.key(hex("A5 C4 14 01 99 01 02 00")))
        assertNull(McuDecode.key(hex("12 8D 13 01 00 00 11 00")))   // release
    }
}
