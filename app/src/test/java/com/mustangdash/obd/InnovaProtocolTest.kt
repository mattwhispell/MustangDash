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
        for (c in listOf(0x01, 0x3F, 0x61, 0x80, 0xE5, 0xE7)) assertFalse(c in InnovaProtocol.ALLOWED)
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
