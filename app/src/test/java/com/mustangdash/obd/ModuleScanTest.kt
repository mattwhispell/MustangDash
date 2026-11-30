package com.mustangdash.obd

import com.mustangdash.obd.obd.GearEstimator
import com.mustangdash.obd.obd.InnovaProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bytes from the 2026-11-29 iPhone captures of RepairSolutions2's full scan. */
class ModuleScanTest {
    private fun h(s: String) = s.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }
    private fun pad(s: String, n: Int = 261) = h(s).copyOf(n)

    @Test fun requestsMatchCapture() {
        assertEquals("AD 80 0C 04 00 00 00 65 00 00 00 04 00 03 00 A9", hex(InnovaProtocol.encode(0x80, InnovaProtocol.MODULE_LIST)))
        assertEquals("AD 80 0F 04 00 00 00 65 00 00 00 04 00 05 50 00 FF FF FC",
            hex(InnovaProtocol.encode(0x80, InnovaProtocol.moduleCodesRequest(0x50))))
    }

    @Test fun onlyListAndReadAreAllowed() {
        for (bad in listOf(
            "04 00 00 00 65 00 00 00 04 00 06 50 00 FF FF",           // sub 06 (maybe erase)
            "04 00 00 00 65 00 00 00 04 00 05 77 00 FF FF",           // unknown module
            "04 00 00 00 64 00 00 00 00 01 00 00 00 00 00 00",        // session setup
        )) {
            try { InnovaProtocol.encode(0x80, h(bad)); throw AssertionError("allowed: $bad") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun moduleList() {
        val p = h("4C 00 00 00 AA 0F 01 00 01 FF FF 02 00 01 FF FF 1F 00 01 FF FF 10 00 01 FF FF 4C 00 01 FF FF 62 00 01 FF FF " +
            "4E 00 01 FF FF 4F 00 01 FF FF 4D 00 01 FF FF 5A 00 01 FF FF 4B 00 01 FF FF 54 00 01 FF FF 3F 00 01 FF FF " +
            "1C 00 01 FF FF 50 00 01 FF FF")
        assertEquals(listOf(0x01, 0x02, 0x1F, 0x10, 0x4C, 0x62, 0x4E, 0x4F, 0x4D, 0x5A, 0x4B, 0x54, 0x3F, 0x1C, 0x50), InnovaProtocol.parseModuleList(p))
    }

    @Test fun moduleCodes() {
        val pscm = InnovaProtocol.parseModuleCodes(pad("00 01 00 00 AA FF FF 50 00 FF 3C 00 38 07 00 00 26 00 04 F0 03 16 48 11 C4 01 68 08 11"))!!
        assertEquals(0x50, pscm.module); assertEquals(0x738, pscm.canId)
        assertEquals(listOf("U3003-16", "U0401-68"), pscm.codes.map { it.full })
        assertTrue(pscm.codes.none { it.active })
        val abs = InnovaProtocol.parseModuleCodes(pad("00 01 00 00 AA FF FF 02 00 02 3C 00 68 07 00 00 26 00 04 91 E8 16 08 11"))!!
        assertEquals(listOf("B11E8-16"), abs.codes.map { it.full })
        val hvac = InnovaProtocol.parseModuleCodes(pad("00 01 00 00 AA FF FF 4B 00 FF 19 00 3B 07 00 00 26 00 04 C2 56 00 08 11"))!!
        assertEquals("U0256-00", hvac.codes.single().full)
        val pcm = InnovaProtocol.parseModuleCodes(pad("00 01 00 00 AA FF FF 01 00 10 3C 00 E8 07 00 00 26 00 04"))!!
        assertEquals(0x7E8, pcm.canId); assertTrue(pcm.codes.isEmpty())
        assertNull(InnovaProtocol.parseModuleCodes(h("02 00 00 00 11 00 00")))   // module not fitted
    }

    @Test fun gearFromRpmAndSpeed() {
        val g = GearEstimator()
        // rpm per km/h clusters seen on the car: ~95 (1st, converter slip), 49, 32, 24, 18
        assertEquals(1, g.raw(1900.0, 20.0))
        assertEquals(2, g.raw(1470.0, 30.0))
        assertEquals(3, g.raw(1600.0, 50.0))
        assertEquals(4, g.raw(1680.0, 70.0))
        assertEquals(5, g.raw(1800.0, 100.0))
        assertEquals(6, g.raw(1740.0, 120.0))
        assertNull(g.raw(2600.0, 60.0))   // 43 rpm per km/h: between 2nd and 3rd = shifting
        assertNull(g.raw(800.0, 0.0))
    }

    /**
     * 2026-11-29 22:02 on the car: module 02's 266-byte reply stopped ~20 bytes short over SPP. The parser
     * must hand over what came once the next reply starts, so later answers stay matched to their requests.
     */
    @Test fun stalledLongReplyDoesNotShiftLaterOnes() {
        val got = mutableListOf<com.mustangdash.obd.obd.InnovaFrame>()
        val parser = com.mustangdash.obd.obd.InnovaParser({ got += it })
        val head = h("DA 81 05 01 00 01 00 00 AA FF FF 02 00 02 3C 00 68 07 00 00 26 00 04 91 E8 16 08 11")
        parser.feed(head + ByteArray(200), nowMs = 1_000)          // ~230 of 266 bytes, then nothing
        val noAnswer = h("DA 81 07 00 02 00 00 00 11 00 00 75")      // next module's reply, 9 s later
        parser.feed(noAnswer, nowMs = 10_000)
        assertEquals(2, got.size)
        assertTrue(got[0].truncated)
        assertEquals(listOf("B11E8-16"), InnovaProtocol.parseModuleCodes(got[0].payload)!!.codes.map { it.full })
        assertEquals("02 00 00 00 11 00 00", hex(got[1].payload))
    }
}
