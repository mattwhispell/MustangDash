package com.mustangdash.obd.obd

import com.mustangdash.obd.transport.Logger
import com.mustangdash.obd.transport.ObdTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * Innova's private adapter protocol (the HT500 / RepairSolutions2 one). Decoded from a capture, see
 * docs/innova-protocol.md.
 *
 *  - App -> adapter: `AD cmd len:u8 payload sum`
 *  - Adapter -> app: `DA cmd len:u16LE payload sum` (data) or `DD cmd 02 00 code:u16 sum` (status)
 *  - sum = low byte of the sum of every preceding byte in the frame.
 */
object InnovaProtocol {
    const val TX_START = 0xAD
    const val DATA = 0xDA
    const val STATUS = 0xDD

    const val CMD_VERSION = 0xE1      // -> DA E2: two 16-byte ASCII firmware versions
    const val CMD_VIN = 0x40          // -> DA 41: 17 ASCII bytes
    const val CMD_SUPPORTED = 0x41    // -> DA 42: list of supported mode 01 PID numbers
    const val CMD_SET_PIDS = 0x42     // interval:u16LE flag:u8 pid... -> DD 43 C1 00
    const val CMD_CLEAR_PIDS = 0x43   // -> DD 44 C1 00
    const val CMD_READ_ONCE = 0x45    // -> one DA 46 frame
    const val CMD_STREAM = 0x46       // 01 start / 00 stop -> DD 47 C1 00, then DA 46 frames
    const val CMD_LINK_1 = 0x47       // -> DD 48 C1 00
    const val CMD_LINK_2 = 0x48       // -> DD 49 C1 00 once the adapter has reached the car (~5 s)
    const val CMD_BATTERY = 0x3C      // payload 02 -> DA 3D mV:u16LE

    const val STATUS_OK = 0x00C1      // `C1 00` as u16LE

    /**
     * Only the read-only commands seen in RepairSolutions2's own traffic. Unknown ones (01, 3F, 61, 80,
     * E5, E7...) could clear codes or change adapter settings, so [encode] refuses them.
     */
    val ALLOWED = setOf(
        CMD_VERSION, CMD_VIN, CMD_SUPPORTED, CMD_SET_PIDS, CMD_CLEAR_PIDS, CMD_READ_ONCE,
        CMD_STREAM, CMD_LINK_1, CMD_LINK_2, CMD_BATTERY,
    )

    fun checksum(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var s = 0
        for (i in from until to) s += bytes[i].toInt() and 0xFF
        return s and 0xFF
    }

    fun encode(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(cmd in ALLOWED) { "Innova command %02X is not on the read-only allow list".format(cmd) }
        require(payload.size <= 255)
        val out = ByteArray(payload.size + 4)
        out[0] = TX_START.toByte()
        out[1] = cmd.toByte()
        out[2] = payload.size.toByte()
        payload.copyInto(out, 3)
        out[out.size - 1] = checksum(out, 0, out.size - 1).toByte()
        return out
    }

    /**
     * Puts RPM (0C) in every other slot and speed (0D) in every fourth, so the dashboard refreshes
     * several times per round: e.g. 0C 0D 11 04 0C 10 s1 0C 0D s2 s3.
     */
    fun interleaveFast(fast: List<Int>, extra: List<Int>): List<Int> {
        val hasRpm = 0x0C in fast
        val hasSpeed = 0x0D in fast
        val others = fast.filter { it != 0x0C && it != 0x0D } + extra
        val out = mutableListOf<Int>()
        others.forEachIndexed { i, p ->
            if (hasRpm && i % 2 == 0) out += 0x0C
            if (hasSpeed && i % 4 == 0) out += 0x0D
            out += p
        }
        if (out.isEmpty()) { if (hasRpm) out += 0x0C; if (hasSpeed) out += 0x0D }
        return out
    }

    /** `42` payload: streaming/one-shot list of mode 01 PIDs. */
    fun pidList(pids: List<Int>, intervalMs: Int = 100): ByteArray {
        val b = ByteArray(3 + pids.size)
        b[0] = (intervalMs and 0xFF).toByte()
        b[1] = (intervalMs shr 8 and 0xFF).toByte()
        b[2] = 1
        pids.forEachIndexed { i, p -> b[3 + i] = p.toByte() }
        return b
    }
}

class InnovaFrame(val type: Int, val cmd: Int, val payload: ByteArray) {
    val isStatus get() = type == InnovaProtocol.STATUS
    /** For `DD` frames: the u16LE status code (C1 00 = OK). */
    val status: Int? get() =
        if (isStatus && payload.size >= 2) (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8) else null
    val ok get() = status == InnovaProtocol.STATUS_OK
    fun u(i: Int) = payload[i].toInt() and 0xFF
    override fun toString() = "%02X %02X [%s]".format(type, cmd, Elm327.hex(payload))
}

/**
 * Turns a byte stream into [InnovaFrame]s. Skips anything that isn't a valid frame (ELM text, a
 * corrupted frame) by resyncing on the next DA/DD byte.
 */
class InnovaParser(private val onFrame: (InnovaFrame) -> Unit, private val onJunk: (ByteArray) -> Unit = {}) {
    private var buf = ByteArray(0)

    fun feed(bytes: ByteArray) {
        buf += bytes
        while (true) {
            var start = 0
            while (start < buf.size && (buf[start].toInt() and 0xFF) !in setOf(InnovaProtocol.DATA, InnovaProtocol.STATUS)) start++
            if (start > 0) { onJunk(buf.copyOfRange(0, start)); buf = buf.copyOfRange(start, buf.size) }
            if (buf.size < 4) return
            val len = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
            if (len > MAX_LEN) { drop1(); continue }
            val total = 4 + len + 1
            if (buf.size < total) return
            if (InnovaProtocol.checksum(buf, 0, total - 1) != (buf[total - 1].toInt() and 0xFF)) { drop1(); continue }
            val f = InnovaFrame(buf[0].toInt() and 0xFF, buf[1].toInt() and 0xFF, buf.copyOfRange(4, 4 + len))
            buf = buf.copyOfRange(total, buf.size)
            onFrame(f)
        }
    }

    private fun drop1() {
        onJunk(buf.copyOfRange(0, 1))
        buf = buf.copyOfRange(1, buf.size)
    }

    companion object { const val MAX_LEN = 4096 }
}

/**
 * Request/response + streaming driver for the Innova protocol on any [ObdTransport]. Live-data frames
 * (`DA 46 ... 01 pid data`) that nobody is waiting for go to [onLive].
 */
class InnovaDriver(
    private val transport: ObdTransport,
    private val log: Logger,
    private val trace: Logger = {},
) {
    private val lock = Mutex()
    private var waiter: ((InnovaFrame) -> Boolean)? = null
    private var pending: CompletableDeferred<InnovaFrame>? = null
    @Volatile private var linkLost: String? = null

    /** Called for every streamed value: PID number and its data bytes (A, B...). */
    @Volatile var onLive: ((pid: Int, data: IntArray) -> Unit)? = null

    @Volatile var framesReceived = 0L
        private set

    private val parser = InnovaParser(::onFrame) { junk -> trace("RX junk ${Elm327.hex(junk)}") }

    /** Installs this driver as the transport's data sink (replacing any ELM327 driver). */
    fun attach() {
        transport.onData = { bytes ->
            trace("RX ${Elm327.hex(bytes)}")
            synchronized(parser) { parser.feed(bytes) }
        }
    }

    fun onLinkLost(reason: String) {
        linkLost = reason
        synchronized(this) { pending?.completeExceptionally(IOException("Link lost: $reason")) }
    }

    private fun onFrame(f: InnovaFrame) {
        framesReceived++
        val matched = synchronized(this) {
            val w = waiter
            if (w != null && w(f)) { pending?.complete(f); waiter = null; true } else false
        }
        if (matched) return
        if (f.type == InnovaProtocol.DATA && f.cmd == InnovaProtocol.CMD_STREAM && f.payload.size >= 2 && f.u(0) == 0x01) {
            onLive?.invoke(f.u(1), IntArray(f.payload.size - 2) { f.u(it + 2) })
        } else if (!(f.isStatus && f.cmd == 0xC3)) {   // DD C3 = periodic heartbeat
            trace("Innova unsolicited: $f")
        }
    }

    /**
     * Sends [cmd] and waits for the first frame accepted by [expect] (default: any frame whose cmd is
     * cmd + 1, which is how the adapter answers). Throws on timeout or link loss.
     */
    suspend fun request(
        cmd: Int,
        payload: ByteArray = ByteArray(0),
        timeoutMs: Long = 2_000,
        expect: (InnovaFrame) -> Boolean = { it.cmd == (cmd + 1) and 0xFF },
    ): InnovaFrame = lock.withLock {
        linkLost?.let { throw IOException("Link lost: $it") }
        val out = InnovaProtocol.encode(cmd, payload)
        val d = CompletableDeferred<InnovaFrame>()
        synchronized(this) { waiter = expect; pending = d }
        try {
            trace("TX ${Elm327.hex(out)}  (Innova %02X)".format(cmd))
            transport.write(out)
            withTimeout(timeoutMs) { d.await() }
        } finally {
            synchronized(this) { waiter = null; pending = null }
        }
    }

    /** Like [request] but returns null instead of throwing on timeout. Link loss still throws. */
    suspend fun tryRequest(cmd: Int, payload: ByteArray = ByteArray(0), timeoutMs: Long = 2_000,
                           expect: (InnovaFrame) -> Boolean = { it.cmd == (cmd + 1) and 0xFF }): InnovaFrame? =
        try {
            request(cmd, payload, timeoutMs, expect)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            null
        }

    // ------------------------------------------------------------ high-level commands

    /** Returns the firmware version strings if the adapter speaks this protocol, else null. */
    suspend fun probe(timeoutMs: Long = 1_500): List<String>? {
        val f = tryRequest(InnovaProtocol.CMD_VERSION, timeoutMs = timeoutMs) ?: return null
        if (f.type != InnovaProtocol.DATA) return listOf("?")
        return f.payload.toList().chunked(16).map { chunk ->
            chunk.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.US_ASCII).trim()
        }.filter { it.isNotEmpty() }
    }

    suspend fun readVin(): String? {
        val f = tryRequest(InnovaProtocol.CMD_VIN, timeoutMs = 3_000) ?: return null
        val s = f.payload.toString(Charsets.US_ASCII).filter { it in '0'..'9' || it in 'A'..'Z' }
        return s.takeIf { it.length == 17 }
    }

    /** Runs the two link-up steps. True once the adapter reports it reached the car. */
    suspend fun linkToCar(): Boolean {
        val a = tryRequest(InnovaProtocol.CMD_LINK_1, timeoutMs = 3_000) ?: return false
        if (!a.ok) log("Innova link step 1 answered $a")
        val b = tryRequest(InnovaProtocol.CMD_LINK_2, timeoutMs = 15_000) ?: return false
        if (!b.ok) log("Innova link step 2 answered $b")
        return b.ok
    }

    suspend fun supportedPids(): List<Int>? {
        val f = tryRequest(InnovaProtocol.CMD_SUPPORTED, timeoutMs = 4_000) ?: return null
        return if (f.type == InnovaProtocol.DATA) f.payload.map { it.toInt() and 0xFF } else null
    }

    suspend fun batteryVolts(): Double? {
        val f = tryRequest(InnovaProtocol.CMD_BATTERY, byteArrayOf(0x02)) ?: return null
        if (f.type != InnovaProtocol.DATA || f.payload.size < 2) return null
        return (f.u(0) or (f.u(1) shl 8)) / 1000.0
    }

    /**
     * Configures and starts streaming. The adapter sends one value per [intervalMs] (100 in
     * RepairSolutions2; measured ~95 ms per value on the car), then pauses ~0.3 s per round.
     * Returns null if the PID list was rejected (so the caller can try a simpler list), else
     * whether streaming started.
     */
    suspend fun startStream(pids: List<Int>, intervalMs: Int = 100): Boolean? {
        tryRequest(InnovaProtocol.CMD_CLEAR_PIDS)
        val set = tryRequest(InnovaProtocol.CMD_SET_PIDS, InnovaProtocol.pidList(pids, intervalMs)) ?: return false
        if (!set.ok) { log("Innova rejected PID list ${pids.hexList()} at $intervalMs ms: $set"); return null }
        val go = tryRequest(InnovaProtocol.CMD_STREAM, byteArrayOf(0x01)) ?: return false
        return go.ok
    }

    suspend fun stopStream() {
        tryRequest(InnovaProtocol.CMD_STREAM, byteArrayOf(0x00), timeoutMs = 1_500)
    }

    /** One-shot read of a single mode 01 PID (stream must be stopped). */
    suspend fun readOnce(pid: Int): IntArray? {
        tryRequest(InnovaProtocol.CMD_CLEAR_PIDS)
        val set = tryRequest(InnovaProtocol.CMD_SET_PIDS, InnovaProtocol.pidList(listOf(pid), 50)) ?: return null
        if (!set.ok) return null
        val f = tryRequest(InnovaProtocol.CMD_READ_ONCE, timeoutMs = 3_000) {
            it.type == InnovaProtocol.DATA && it.cmd == InnovaProtocol.CMD_STREAM && it.payload.size >= 2 && it.u(1) == pid
        }
        tryRequest(InnovaProtocol.CMD_CLEAR_PIDS)
        return f?.let { fr -> IntArray(fr.payload.size - 2) { fr.u(it + 2) } }
    }

    private fun List<Int>.hexList() = joinToString(" ") { "%02X".format(it) }
}
