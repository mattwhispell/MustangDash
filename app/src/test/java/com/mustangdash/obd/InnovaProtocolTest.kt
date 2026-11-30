package com.mustangdash.obd

import com.mustangdash.obd.obd.InnovaFrame
import com.mustangdash.obd.obd.InnovaParser
import com.mustangdash.obd.obd.InnovaProtocol
import com.mustangdash.obd.obd.Pids
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames below are copied from the iPhone capture of RepairSolutions2 (tools/logs/iphone_repairsolutions2_ble_2026-11-29.txt). */
class InnovaProtocolTest {

    private fun h(s: String) = s.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

    @Test fun encodeMatchesCapture() {
        assertEquals("AD E1 00 8E", hex(InnovaProtocol.encode(InnovaProtocol.CMD_VERSION)))
        assertEquals("AD 40 00 ED", hex(InnovaProtocol.encode(InnovaProtocol.CMD_VIN)))
        assertEquals("AD 46 01 01 F5", hex(InnovaProtocol.encode(InnovaProtocol.CMD_STREAM, byteArrayOf(1))))
        assertEquals("AD 46 01 00 F4", hex(InnovaProtocol.encode(InnovaProtocol.CMD_STREAM, byteArrayOf(0))))
        assertEquals("AD 3C 01 02 EC", hex(InnovaProtocol.encode(InnovaProtocol.CMD_BATTERY, byteArrayOf(2))))
        val list = InnovaProtocol.pidList(listOf(0x04, 0x05, 0x0D, 0x10, 0x11, 0x4C, 0x0C), 100)
        assertEquals("AD 42 0A 64 00 01 04 05 0D 10 11 4C 0C ED", hex(InnovaProtocol.encode(InnovaProtocol.CMD_SET_PIDS, list)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownCommandsAreRefused() {
        InnovaProtocol.encode(0x80)   // undecoded "enhanced data" command
    }

    @Test fun clearCodesStyleCommandsAreNotAllowed() {
        // 80 is allowed only as the module list / code read (ModuleScanTest checks the rest is refused).
        for (c in listOf(0x01, 0x3F, 0x8C, 0x8D, 0x8E, 0xE5, 0xE7)) assertFalse(c in InnovaProtocol.ALLOWED)
    }

    /** 2026-11-29 19:01 capture: tire pressures and trans temp (screenshot: 36/38/35/35 psi, 178.14 °F). */
    @Test fun serviceChecksMatchCapture() {
        assertEquals("AD 61 02 2F 04 43", hex(InnovaProtocol.encode(InnovaProtocol.CMD_SERVICE_LOOKUP, h("2F 04"))))
        assertEquals("AD 62 02 E7 07 FF", hex(InnovaProtocol.encode(InnovaProtocol.CMD_SERVICE_READ, h("E7 07"))))
        // DA 63 payloads (after the 4-byte header): handle, f64 value
        assertEquals(715.0, InnovaProtocol.serviceValue(h("E7 07 00 00 00 00 00 58 86 40"))!!, 1e-9)   // 35.75 psi
        assertEquals(765.0, InnovaProtocol.serviceValue(h("E6 07 00 00 00 00 00 E8 87 40"))!!, 1e-9)   // 38.25 psi
        assertEquals(178.14, InnovaProtocol.serviceValue(h("5B 04 00 00 00 00 00 4C 94 40"))!! / 16 * 9 / 5 + 32, 0.005)   // trans °F
        val parsed = mutableListOf<InnovaFrame>()
        InnovaParser({ parsed += it }).feed(h("DA 63 0A 00 E7 07 00 00 00 00 00 58 86 40 53"))
        assertEquals(1, parsed.size)
        assertEquals(35.75, InnovaProtocol.serviceValue(parsed[0].payload)!! / 20, 1e-9)
    }

    @Test fun serviceLookupOnlyForKnownReadItems() {
        for (bad in listOf("19 04", "2F 05", "2F", "8E 04", "2F 04 00")) {
            try { InnovaProtocol.encode(InnovaProtocol.CMD_SERVICE_LOOKUP, h(bad)); throw AssertionError("allowed: $bad") }
            catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun parsesSplitAndJoinedFrames() {
        val got = mutableListOf<InnovaFrame>()
        val p = InnovaParser({ got += it })
        // Status ack split across two chunks, then RPM + coolant stream frames in one chunk.
        p.feed(h("DD 47 02"))
        p.feed(h("00 C1 00 E7 DA 46 04 00 01 0C 0A 20 5B DA 46 03 00 01 05 71 9A"))
        assertEquals(3, got.size)
        assertTrue(got[0].isStatus && got[0].ok && got[0].cmd == 0x47)
        assertEquals(0x46, got[1].cmd)
        assertEquals("01 0C 0A 20", hex(got[1].payload))
        // Decoding the streamed bytes with the normal PID table.
        assertEquals(648.0, Pids.byKey["rpm"]!!.decode(intArrayOf(0x0A, 0x20))!!, 0.01)
        assertEquals(73.0, Pids.byKey["coolant"]!!.decode(intArrayOf(0x71))!!, 0.01)
    }

    @Test fun skipsJunkAndBadChecksums() {
        val got = mutableListOf<InnovaFrame>()
        val p = InnovaParser({ got += it })
        p.feed("ELM327 v1.3a\r\r>".toByteArray())          // ELM text from the other side of the adapter
        p.feed(h("DA 46 03 00 01 04 6B 00"))                 // corrupted checksum
        p.feed(h("DA 46 03 00 01 04 6B 93"))                 // valid: load 42 %
        assertEquals(1, got.size)
        assertEquals("01 04 6B", hex(got[0].payload))
    }

    @Test fun versionAndBatteryReplies() {
        val got = mutableListOf<InnovaFrame>()
        val p = InnovaParser({ got += it })
        p.feed(h("DA E2 20 00 56 30 31 2E 30 30 2E 31 35 00 00 00 00 00 00 00 56 30 31 2E 30 35 2E 30 31 00 00 00 00 00 00 00 8E"))
        p.feed(h("DA 3D 02 00 43 38 94"))
        assertEquals(2, got.size)
        assertEquals("V01.00.15", got[0].payload.copyOfRange(0, 9).toString(Charsets.US_ASCII))
        val mv = got[1].u(0) or (got[1].u(1) shl 8)
        assertEquals(14403, mv)
    }

    @Test fun interleaveRepeatsRpmAndSpeed() {
        val list = InnovaProtocol.interleaveFast(listOf(0x0C, 0x0D, 0x11, 0x04, 0x10), listOf(0x05, 0x2F, 0x46))
        // RPM before every second other PID, speed before every fourth.
        assertEquals("0C 0D 11 04 0C 10 05 0C 0D 2F 46", list.joinToString(" ") { "%02X".format(it) })
        assertEquals("AD 42 0E 32 00 01 0C 0D 11 04 0C 10 05 0C 0D 2F 46 0D",
            hex(InnovaProtocol.encode(InnovaProtocol.CMD_SET_PIDS, InnovaProtocol.pidList(list, 50))))
    }

    @Test fun heartbeatIsAStatusFrame() {
        val got = mutableListOf<InnovaFrame>()
        InnovaParser({ got += it }).feed(h("DD C3 02 00 00 00 A2"))
        assertEquals(1, got.size)
        assertEquals(0xC3, got[0].cmd)
        assertFalse(got[0].ok)
    }
}
