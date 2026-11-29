package com.mustangdash.obd.obd

import com.mustangdash.obd.transport.Logger
import com.mustangdash.obd.transport.ObdTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * Request/response driver for ELM327-compatible adapters: send "CMD\r", collect bytes until the
 * '>' prompt. All access is serialized so the poller and the Terminal tab can share one link.
 */
class Elm327(
    private val transport: ObdTransport,
    private val log: Logger,
    /** Receives every raw TX/RX chunk (hex + ASCII). Goes to the log file only, never the UI. */
    private val trace: Logger = {},
) {

    private val lock = Mutex()
    private val buffer = StringBuilder()
    private var pending: CompletableDeferred<String>? = null
    @Volatile private var linkLost: String? = null

    /** Raw bytes seen since the last command, for adapters that never send a '>' prompt. */
    @Volatile var lastRawHex: String = ""
        private set

    /** When true, every command/response is written to the log (Terminal tab). */
    @Volatile var verbose = true

    init {
        attach()
    }

    /** (Re)installs this driver as the transport's data sink, e.g. after an Innova probe. */
    fun attach() {
        transport.onData = { bytes -> onBytes(bytes) }
    }

    /** Fails the in-flight command right away instead of waiting for its timeout. */
    fun onLinkLost(reason: String) {
        linkLost = reason
        synchronized(buffer) { pending?.completeExceptionally(IOException("Link lost: $reason")) }
    }

    private fun onBytes(bytes: ByteArray) {
        trace("RX ${hex(bytes)}  |${printable(String(bytes, Charsets.ISO_8859_1))}|" +
            if (pending == null) "  (unsolicited)" else "")
        synchronized(buffer) {
            lastRawHex += bytes.joinToString(" ") { "%02X".format(it) } + " "
            for (b in bytes) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c == '\u0000') continue
                buffer.append(c)
            }
            val idx = buffer.indexOf(">")
            if (idx >= 0) {
                val text = buffer.substring(0, idx)
                buffer.delete(0, idx + 1)
                pending?.complete(text)
            }
        }
    }

    /**
     * Sends [cmd] and returns the response with echo/prompt stripped, split into non-empty lines.
     * Throws [TimeoutCancellationException] if no prompt arrives within [timeoutMs].
     */
    suspend fun send(cmd: String, timeoutMs: Long = 2_500): List<String> = lock.withLock {
        val d = CompletableDeferred<String>()
        synchronized(buffer) {
            buffer.setLength(0)
            lastRawHex = ""
            pending = d
        }
        linkLost?.let { throw IOException("Link lost: $it") }
        val out = (cmd + "\r").toByteArray(Charsets.US_ASCII)
        trace("TX ${hex(out)}  |$cmd|")
        transport.write(out)
        val raw = try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            val partial = synchronized(buffer) { buffer.toString() }
            if (verbose) log("> $cmd   (timeout; got '${printable(partial)}' raw=[${lastRawHex.trim()}])")
            throw e
        } finally {
            synchronized(buffer) { pending = null }
        }
        val lines = raw.split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(cmd, ignoreCase = true) } // drop echo
        if (verbose) log("> $cmd  ->  ${lines.joinToString(" | ")}")
        lines
    }

    /** Sends a raw string without waiting for a prompt (for probing non-ELM adapters). */
    suspend fun sendRaw(data: ByteArray) {
        synchronized(buffer) { lastRawHex = "" }
        trace("TX ${hex(data)}  (raw)")
        transport.write(data)
    }

    companion object {
        fun printable(s: String) = s.map { if (it.code in 32..126) it else '·' }.joinToString("")
        fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

        private val ERRORS = listOf(
            "NO DATA", "ERROR", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT", "BUS BUSY",
            "STOPPED", "?", "FB ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET",
        )

        private val MULTI_FRAME = Regex("^[0-9A-F]:")

        /**
         * Splits a response into one byte array per ECU reply. CAN multi-frame responses
         * ("0:..." "1:...") are joined into a single array.
         */
        fun parseLines(lines: List<String>): List<ByteArray> {
            val cleaned = lines.map { it.replace(" ", "").uppercase() }
            return if (cleaned.any { MULTI_FRAME.containsMatchIn(it) }) listOfNotNull(parseHex(lines))
            else lines.mapNotNull { parseHex(listOf(it)) }
        }

        /**
         * Turns an ELM response (headers off, spaces off) into payload bytes. Handles CAN
         * multi-frame output like "014" / "0:490201314641" / "1:...". Returns null for errors.
         */
        fun parseHex(lines: List<String>): ByteArray? {
            val sb = StringBuilder()
            for (l0 in lines) {
                val l = l0.replace(" ", "").uppercase()
                if (l.startsWith("SEARCHING")) continue
                if (ERRORS.any { l.startsWith(it.replace(" ", "")) }) return null
                if (Regex("^[0-9A-F]{3}$").matches(l)) continue          // multi-frame byte count
                val body = Regex("^[0-9A-F]:(.*)$").find(l)?.groupValues?.get(1) ?: l
                if (!Regex("^[0-9A-F]*$").matches(body)) continue
                sb.append(body)
            }
            if (sb.isEmpty() || sb.length % 2 != 0) return null
            return ByteArray(sb.length / 2) { i -> sb.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
    }
}
