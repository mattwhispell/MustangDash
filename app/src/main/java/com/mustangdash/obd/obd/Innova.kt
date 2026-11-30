package com.mustangdash.obd.obd

import com.mustangdash.obd.transport.Logger
import com.mustangdash.obd.transport.ObdTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** One trouble code from a module scan. [status] is the UDS status byte. */
data class ModuleDtc(val code: String, val failureType: Int, val status: Int) {
    /** "B11E8-16" */
    val full: String get() = "%s-%02X".format(code, failureType)
    val active: Boolean get() = status and 0x01 != 0
    val pending: Boolean get() = status and 0x04 != 0
    val description: String get() = DtcInfo.describe(code)
}

/** One module's answer: its id, CAN response id (0x7E8 = PCM …) and codes. */
data class ModuleReport(val module: Int, val canId: Int, val codes: List<ModuleDtc>) {
    val name: String get() = MODULE_NAMES[module] ?: "Module %02X (0x%03X)".format(module, canId)
}

/** From the CAN response ids (Ford's usual addresses) and RepairSolutions2's report. */
val MODULE_NAMES = mapOf(
    0x01 to "Engine (PCM)", 0x02 to "ABS / traction", 0x1F to "Airbags (RCM)", 0x62 to "Tire pressure (TPMS)",
    0x4D to "Body control (BCM)", 0x4B to "Climate (HVAC)", 0x54 to "Instrument cluster", 0x3F to "Occupant classification",
    0x50 to "Power steering (PSCM)",
)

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
    /** Service-check lookup: `item 04` -> `DA 62 handle:u16LE` (0 = none), or `DD 62 C2 05` = not available now. */
    const val CMD_SERVICE_LOOKUP = 0x61
    /** Service-check read: the handle from [CMD_SERVICE_LOOKUP] -> `DA 63 handle:u16LE value:f64LE`. */
    const val CMD_SERVICE_READ = 0x62

    /** RepairSolutions2 "Service Checks" items, decoded from the 2026-11-29 19:00 capture. */
    const val ITEM_TIRE_LF = 0x2F     // 715 = 35.75 psi (value is 1/20 psi)
    const val ITEM_TIRE_LR = 0x30     // 695 (rear; left/right not proven, both rears read 35)
    const val ITEM_TIRE_RF = 0x31     // 765 = 38.25 psi
    const val ITEM_TIRE_RR = 0x32     // 700
    const val ITEM_TRANS_TEMP = 0x2B  // 1299 = 81.19 °C (1/16 °C) = 178.14 °F

    /** Module service envelope: `04 00 00 00 <u32 service> 04 00 <sub> <arg> …` -> `DA 81`. Only two forms allowed. */
    const val CMD_MODULE = 0x80
    /** `80` sub 03: list of the car's modules. */
    val MODULE_LIST = byteArrayOf(0x04, 0, 0, 0, 0x65, 0, 0, 0, 0x04, 0, 0x03, 0)
    /** Module ids this car's module list contains (2026-11-29 captures). */
    val MODULE_IDS = setOf(0x01, 0x02, 0x1F, 0x10, 0x4C, 0x62, 0x4E, 0x4F, 0x4D, 0x5A, 0x4B, 0x54, 0x3F, 0x1C, 0x50)

    /** `80` sub 05: read one module's trouble codes. (Sub 06, sent after it for modules with codes, may erase: never.) */
    fun moduleCodesRequest(module: Int) = byteArrayOf(0x04, 0, 0, 0, 0x65, 0, 0, 0, 0x04, 0, 0x05, module.toByte(), 0, 0xFF.toByte(), 0xFF.toByte())

    /** The only service items [encode] lets through: plain reads of tire pressure and trans temperature. */
    val SERVICE_ITEMS = setOf(ITEM_TIRE_LF, ITEM_TIRE_LR, ITEM_TIRE_RF, ITEM_TIRE_RR, ITEM_TRANS_TEMP)

    const val STATUS_OK = 0x00C1      // `C1 00` as u16LE

    /**
     * Only the read-only commands seen in RepairSolutions2's own traffic. Unknown ones (01, 3F, 80, 8C-8E,
     * E5, E7...) could clear codes, reset service lights or change adapter settings, so [encode] refuses
     * them. 61/62 are allowed only in the exact read forms in [payloadAllowed].
     */
    val ALLOWED = setOf(
        CMD_VERSION, CMD_VIN, CMD_SUPPORTED, CMD_SET_PIDS, CMD_CLEAR_PIDS, CMD_READ_ONCE,
        CMD_STREAM, CMD_LINK_1, CMD_LINK_2, CMD_BATTERY, CMD_SERVICE_LOOKUP, CMD_SERVICE_READ, CMD_MODULE,
    )

    /** Per-command payload limits on top of [ALLOWED]. */
    fun payloadAllowed(cmd: Int, payload: ByteArray): Boolean = when (cmd) {
        CMD_SERVICE_LOOKUP -> payload.size == 2 && (payload[0].toInt() and 0xFF) in SERVICE_ITEMS && payload[1] == 0x04.toByte()
        CMD_SERVICE_READ -> payload.size == 2
        CMD_MODULE -> payload.contentEquals(MODULE_LIST) ||
            (payload.size == 15 && (payload[11].toInt() and 0xFF) in MODULE_IDS &&
                payload.contentEquals(moduleCodesRequest(payload[11].toInt() and 0xFF)))
        else -> true
    }

    /** `DA 81` module-list payload `4C 00 00 00 AA <n> (<id> 00 01 FF FF)×n` -> module ids. */
    fun parseModuleList(p: ByteArray): List<Int>? {
        if (p.size < 6 || (p[4].toInt() and 0xFF) != 0xAA) return null
        val n = p[5].toInt() and 0xFF
        return (0 until n).mapNotNull { i -> p.getOrNull(6 + i * 5)?.toInt()?.and(0xFF) }
    }

    /**
     * `DA 81` sub-05 payload: `00 01 00 00 AA FF FF <id> 00 <x> <y> 00 <can id:u16> 00 00 <n> 00 04` then 5-byte
     * records `<dtc hi> <dtc lo> <failure type> <status> 11` until zeros. Null = the module didn't answer
     * (`02 00 00 00 11 00 00`).
     */
    fun parseModuleCodes(p: ByteArray): ModuleReport? {
        if (p.size < 19 || (p[4].toInt() and 0xFF) != 0xAA) return null
        fun u(i: Int) = p[i].toInt() and 0xFF
        val codes = mutableListOf<ModuleDtc>()
        var i = 19
        while (i + 4 < p.size && (u(i) != 0 || u(i + 1) != 0)) {
            codes += ModuleDtc(DtcInfo.decode(u(i), u(i + 1)), u(i + 2), u(i + 3))
            i += 5
        }
        return ModuleReport(u(7), u(12) or (u(13) shl 8), codes)
    }

    /** The adapter's "module didn't answer / isn't fitted" reply to `80` sub 05: `02 00 00 00 11 00 00`. */
    fun isModuleAbsent(p: ByteArray): Boolean = p.size <= 8 && p.firstOrNull() == 0x02.toByte()

    /** The f64 value in a `DA 63` payload (`handle:u16 value:f64LE`). */
    fun serviceValue(payload: ByteArray): Double? {
        if (payload.size < 10) return null
        var bits = 0L
        for (i in 0 until 8) bits = bits or ((payload[2 + i].toLong() and 0xFF) shl (8 * i))
        return java.lang.Double.longBitsToDouble(bits).takeIf { it.isFinite() }
    }

    fun checksum(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var s = 0
        for (i in from until to) s += bytes[i].toInt() and 0xFF
        return s and 0xFF
    }

    fun encode(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(cmd in ALLOWED) { "Innova command %02X is not on the read-only allow list".format(cmd) }
        require(payloadAllowed(cmd, payload)) { "Innova command %02X with this payload is not allowed".format(cmd) }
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

class InnovaFrame(
    val type: Int, val cmd: Int, val payload: ByteArray,
    /** The adapter stopped sending partway (seen with long `DA 81` module replies over SPP); payload is what came. */
    val truncated: Boolean = false,
) {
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
    private var lastFeedAt = 0L

    /**
     * Over Classic Bluetooth the adapter sometimes never sends the tail of a long reply (a 266-byte
     * `DA 81` stopped ~20 bytes short on the car, 2026-11-29). Waiting for those bytes would swallow the
     * next reply and leave every later answer one request behind. So when a frame has stalled for
     * [STALL_MS] and a new frame starts, the partial one is delivered as [InnovaFrame.truncated].
     */
    fun feed(bytes: ByteArray, nowMs: Long = System.nanoTime() / 1_000_000) {
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) in FRAME_STARTS) flushStalled(nowMs)
        lastFeedAt = nowMs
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

    /**
     * Delivers a partly received frame as [InnovaFrame.truncated] if nothing has arrived for [STALL_MS].
     * Called when a new frame starts, and by [InnovaDriver] while it waits for an answer: on the car the
     * missing tail of a long `DA 81` sometimes never comes at all (modules 02 and 1F, 2026-11-29 22:02).
     * True if a frame was delivered.
     */
    fun flushStalled(nowMs: Long = System.nanoTime() / 1_000_000): Boolean {
        if (nowMs - lastFeedAt <= STALL_MS || buf.size < 4 || (buf[0].toInt() and 0xFF) !in FRAME_STARTS) return false
        val len = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
        if (len > MAX_LEN || buf.size >= 4 + len + 1) return false
        val f = InnovaFrame(buf[0].toInt() and 0xFF, buf[1].toInt() and 0xFF, buf.copyOfRange(4, buf.size), truncated = true)
        buf = ByteArray(0)
        onFrame(f)
        return true
    }

    private fun drop1() {
        onJunk(buf.copyOfRange(0, 1))
        buf = buf.copyOfRange(1, buf.size)
    }

    companion object {
        const val MAX_LEN = 4096
        const val STALL_MS = 300L
        private val FRAME_STARTS = setOf(InnovaProtocol.DATA, InnovaProtocol.STATUS)
    }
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

    private companion object { const val POLL_MS = 250L }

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
            withTimeout(timeoutMs) {
                // Poll so a reply whose tail never comes is still handed over (see InnovaParser.flushStalled).
                var got: InnovaFrame? = null
                while (got == null) {
                    got = withTimeoutOrNull(POLL_MS) { d.await() }
                    if (got == null) synchronized(parser) { parser.flushStalled() }
                }
                got
            }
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

    /**
     * One service-check value (tire pressure, trans temp), raw as the adapter reports it. Stream must be
     * stopped. Null when the car or adapter has no value right now (tire sensors only report after driving).
     */
    suspend fun serviceValue(item: Int): Double? {
        val h = tryRequest(InnovaProtocol.CMD_SERVICE_LOOKUP, byteArrayOf(item.toByte(), 0x04), timeoutMs = 20_000) ?: return null
        if (h.type != InnovaProtocol.DATA || h.payload.size < 2 || (h.u(0) == 0 && h.u(1) == 0)) return null
        val handle = h.payload.copyOf(2)
        val f = tryRequest(InnovaProtocol.CMD_SERVICE_READ, handle, timeoutMs = 3_000) {
            it.type == InnovaProtocol.DATA && it.cmd == InnovaProtocol.CMD_SERVICE_READ + 1 &&
                it.payload.size >= 10 && it.payload[0] == handle[0] && it.payload[1] == handle[1]
        } ?: return null
        return InnovaProtocol.serviceValue(f.payload)
    }

    /** The car's module ids (`80` sub 03). Stream must be stopped. */
    suspend fun moduleList(): List<Int>? {
        val f = tryRequest(InnovaProtocol.CMD_MODULE, InnovaProtocol.MODULE_LIST, timeoutMs = 6_000) ?: return null
        return if (f.type == InnovaProtocol.DATA) InnovaProtocol.parseModuleList(f.payload) else null
    }

    /** True when the last [moduleCodes] got the adapter's explicit "module didn't answer" reply. */
    var lastModuleAbsent = false
        private set

    /** Full module reports that arrived while another module was being asked (late replies), by module id. */
    private val lateReports = mutableMapOf<Int, ModuleReport>()

    /** Returns and forgets the late module reports collected by [moduleCodes]. */
    fun takeLateReports(): List<ModuleReport> = synchronized(this) { lateReports.values.toList().also { lateReports.clear() } }

    /**
     * One module's trouble codes (`80` sub 05). Null if the module isn't fitted / didn't answer. A full report
     * that names a different module (an earlier module's late reply) is kept for [takeLateReports] and the
     * wait goes on, so one slow module can't shift every later answer by one.
     */
    suspend fun moduleCodes(module: Int): ModuleReport? {
        lastModuleAbsent = false
        val f = tryRequest(InnovaProtocol.CMD_MODULE, InnovaProtocol.moduleCodesRequest(module), timeoutMs = 9_000) { fr ->
            if (fr.cmd != InnovaProtocol.CMD_MODULE + 1) return@tryRequest false
            val other = if (fr.type == InnovaProtocol.DATA) InnovaProtocol.parseModuleCodes(fr.payload) else null
            if (other != null && other.module != module) {
                trace("Module %02X: late reply from module %02X kept".format(module, other.module))
                lateReports[other.module] = other
                false
            } else true
        } ?: return null
        lastModuleAbsent = InnovaProtocol.isModuleAbsent(f.payload)
        trace("Module %02X reply%s: %s".format(module, if (f.truncated) " (truncated)" else "",
            Elm327.hex(f.payload.copyOf(minOf(f.payload.size, 48)))))
        return if (f.type == InnovaProtocol.DATA) InnovaProtocol.parseModuleCodes(f.payload) else null
    }

    private fun List<Int>.hexList() = joinToString(" ") { "%02X".format(it) }
}
