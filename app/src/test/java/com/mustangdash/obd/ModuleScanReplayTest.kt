package com.mustangdash.obd

import com.mustangdash.obd.obd.InnovaDriver
import com.mustangdash.obd.obd.InnovaProtocol
import com.mustangdash.obd.transport.ObdTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays what the HT500 did during the module scan on the car (session 2026-11-29 22:02): some long
 * `DA 81` replies lost their tail for good, and others came in while the next module was already asked.
 */
class ModuleScanReplayTest {
    private fun h(s: String) = s.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    /** A full 266-byte `DA 81` module report frame for [module] with the given 5-byte code records. */
    private fun report(module: Int, records: String = ""): ByteArray {
        val p = h("00 01 00 00 AA FF FF %02X 00 02 3C 00 68 07 00 00 26 00 04 $records".format(module)).copyOf(261)
        return frame(p)
    }

    private fun frame(payload: ByteArray): ByteArray {
        val head = byteArrayOf(0xDA.toByte(), 0x81.toByte(), (payload.size and 0xFF).toByte(), (payload.size shr 8).toByte())
        val body = head + payload
        return body + InnovaProtocol.checksum(body, 0, body.size).toByte()
    }

    private val absent = h("DA 81 07 00 02 00 00 00 11 00 00 75")

    /** Fake SPP link: for each module request, sends the scripted chunks (with delays in ms). */
    private class FakeLink(val script: Map<Int, List<Pair<Long, ByteArray>>>) : ObdTransport {
        override val kind = "fake"
        override var onData: ((ByteArray) -> Unit)? = null
        override var onDisconnected: ((String) -> Unit)? = null
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        override suspend fun connect() {}
        override fun close() {}
        override suspend fun write(data: ByteArray) {
            val module = data.getOrNull(14)?.toInt()?.and(0xFF) ?: return   // AD 80 0F, then payload[11]
            val chunks = script[module] ?: return
            scope.launch { for ((wait, bytes) in chunks) { delay(wait); onData?.invoke(bytes) } }
        }
    }

    @Test fun replyWithoutTailIsStillUsed() = runBlocking {
        val r02 = report(0x02, "91 E8 16 08 11")
        val link = FakeLink(mapOf(
            0x02 to listOf(20L to r02.copyOf(240)),   // the last 26 bytes never come
            0x1F to listOf(20L to report(0x1F)),
        )).also { it.scope = this }
        val d = InnovaDriver(link, {}).apply { attach() }
        val t0 = System.currentTimeMillis()
        val m02 = d.moduleCodes(0x02)
        assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_000)
        assertNotNull(m02)
        assertEquals(listOf("B11E8-16"), m02!!.codes.map { it.full })
        val m1f = d.moduleCodes(0x1F)
        assertEquals(0x1F, m1f!!.module)
    }

    @Test fun lateReplyIsKeptForItsOwnModule() = runBlocking {
        val link = FakeLink(mapOf(
            // Module 02's answer turns up while module 10 is asked, then 10's own "not fitted" reply.
            0x10 to listOf(20L to report(0x02, "91 E8 16 08 11"), 50L to absent),
            0x4C to listOf(20L to absent),
        )).also { it.scope = this }
        val d = InnovaDriver(link, {}).apply { attach() }
        assertNull(d.moduleCodes(0x10))
        assertTrue(d.lastModuleAbsent)
        assertNull(d.moduleCodes(0x4C))
        val late = d.takeLateReports()
        assertEquals(listOf(0x02), late.map { it.module })
        assertEquals(listOf("B11E8-16"), late.single().codes.map { it.full })
        assertTrue(d.takeLateReports().isEmpty())
    }
}
