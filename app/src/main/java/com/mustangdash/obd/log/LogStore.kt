package com.mustangdash.obd.log

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes everything the app logs (plus raw adapter bytes and Bluetooth system events) to text files
 * the user can copy off the head unit and send back for analysis.
 *
 * Location: `/sdcard/MustangDash/` when storage permission is granted (Android 9 and below), otherwise
 * the app's own folder `/sdcard/Android/data/com.mustangdash.obd/files/MustangDash/`.
 */
object LogStore {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "logstore").apply { isDaemon = true } }
    private lateinit var ctx: Context
    private var writer: BufferedWriter? = null
    @Volatile var sessionFile: File? = null
        private set

    private val tsFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val nameFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun init(context: Context) {
        ctx = context.applicationContext
        openSession()
        // Mirror logs to a plugged-in USB stick every minute, so nothing has to be copied by hand.
        sync.scheduleWithFixedDelay({ syncToUsb() }, 20, 60, TimeUnit.SECONDS)
    }

    // ---------------------------------------------------------------- USB mirror

    private val sync = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "usbsync").apply { isDaemon = true } }
    private val _usbStatus = MutableStateFlow("")
    /** "Copied to /storage/udisk1/MustangDash at 9:41 PM" or why not, for the Tools page. */
    val usbStatus: StateFlow<String> = _usbStatus.asStateFlow()

    /** Copies new or changed logs, CAN box recordings and probe reports to the USB stick. Safe to call any time. */
    fun syncToUsbNow() { sync.execute { syncToUsb() } }

    private fun syncToUsb() {
        try {
            val target = usbTarget() ?: run { _usbStatus.value = "No writable USB stick found"; return }
            var copied = 0
            // Both log folders: before the storage permission is granted (e.g. right after a reinstall) files
            // go to the app's private folder, afterwards to /sdcard/MustangDash.
            for (root in allRoots()) root.walkTopDown()
                .onEnter { d -> d.name != "export" && d.name != "apks" && d.name != "found_files" }
                .filter { it.isFile && it.length() < MAX_SYNC_FILE }
                .forEach { f ->
                    val dst = File(target, f.relativeTo(root).path)
                    if (dst.exists() && dst.length() == f.length()) return@forEach
                    try {
                        dst.parentFile?.mkdirs()
                        f.copyTo(dst, overwrite = true)
                        copied++
                    } catch (_: Throwable) {}
                }
            _usbStatus.value = "USB: ${target.absolutePath}" + (if (copied > 0) " ($copied updated at ${SimpleDateFormat("h:mm a", Locale.US).format(Date())})" else "")
        } catch (t: Throwable) {
            _usbStatus.value = "USB copy failed: ${t.message}"
        }
    }

    /** Every folder logs may have been written to (shared and app-private), existing ones only. */
    private fun allRoots(): List<File> = listOf(
        File(Environment.getExternalStorageDirectory(), "MustangDash"),
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "MustangDash"),
    ).filter { it.isDirectory }.distinctBy { it.absolutePath }

    /** `<stick>/MustangDash` if apps may write there, else the app's own folder on the stick (always allowed). */
    private fun usbTarget(): File? {
        val dirs = removableDirs()
        for (d in dirs.sortedBy { if (it.absolutePath.contains("/Android/data/")) 1 else 0 }) {
            val t = File(d, "MustangDash")
            if (writable(t)) return t
        }
        return null
    }

    private fun writable(dir: File): Boolean = try {
        dir.mkdirs()
        val probe = File(dir, ".write_test")
        probe.writeText("ok"); probe.delete(); true
    } catch (_: Throwable) { false }

    private const val MAX_SYNC_FILE = 25L * 1024 * 1024

    /** True when we can write to the shared `/sdcard/MustangDash` folder. */
    private fun hasSharedStorage(): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Folder holding the logs, probe and export subfolders. */
    fun root(): File {
        val shared = File(Environment.getExternalStorageDirectory(), "MustangDash")
        if (hasSharedStorage() && (shared.isDirectory || shared.mkdirs())) return shared
        val own = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "MustangDash")
        own.mkdirs()
        return own
    }

    fun stamp(): String = nameFormat.format(Date())

    /** Call after the storage permission is granted so logs move to the easy-to-find folder. */
    fun onStoragePermissionChanged() {
        val target = File(root(), "logs")
        if (sessionFile?.parentFile?.absolutePath != target.absolutePath) {
            write("Log folder changed to $target; continuing in a new file")
            openSession()
        }
    }

    private fun openSession() {
        io.execute { lastOpenTry = System.currentTimeMillis(); openNow() }
    }

    /** On the log thread. Leaves [writer] null (lines wait in [early]) if storage isn't ready yet. */
    private fun openNow() {
        run {
            try { writer?.close() } catch (_: Throwable) {}
            writer = null
            try {
                val dir = File(root(), "logs").apply { mkdirs() }
                // Keep the 40 most recent sessions.
                dir.listFiles { f -> f.name.startsWith("session_") }?.sortedByDescending { it.name }?.drop(39)?.forEach { it.delete() }
                val f = File(dir, "session_${stamp()}.txt")
                writer = BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8))
                sessionFile = f
                writeNow("=== MustangDash session ${Date()} ===")
                writeNow("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}/${Build.PRODUCT}), " +
                    "Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}, build ${Build.DISPLAY}")
                if (early.isNotEmpty()) {
                    writeNow("(${early.size} lines from before the log file could be opened follow, with their own times)")
                    val w = writer
                    while (early.isNotEmpty()) w?.write(early.removeFirst() + "\n")
                    w?.flush()
                }
            } catch (_: Throwable) {
                sessionFile = null
            }
        }
    }

    /**
     * Lines written before a log file could be opened. At a cold boot the head unit's storage isn't ready for
     * a few seconds (2026-11-29 22:00: the app's first ~6 s of log lines were lost), so they wait here and the
     * file is retried, at most every 3 s.
     */
    private val early = ArrayDeque<String>()
    private var lastOpenTry = 0L

    private fun writeNow(line: String) {
        if (writer == null) {
            val stamped = tsFormat.format(Date()) + "  " + line
            if (early.size < 2_000) early.addLast(stamped)
            val now = System.currentTimeMillis()
            if (now - lastOpenTry < 3_000) return
            lastOpenTry = now
            openNow()
            return
        }
        val w = writer ?: return
        try {
            w.write(tsFormat.format(Date()))
            w.write("  ")
            w.write(line)
            w.write("\n")
            w.flush()   // flush every line: the head unit may lose power when the ignition goes off
        } catch (_: Throwable) {}
    }

    fun write(line: String) {
        if (!::ctx.isInitialized) return
        io.execute { writeNow(line) }
    }

    /**
     * Zips the whole log folder (minus earlier exports) into `export/MustangDash_<time>.zip`, then
     * copies the zip to any USB stick / SD card we're allowed to write to. Returns a human readable
     * summary. Blocking: call from a background thread.
     */
    fun exportAll(): String {
        val root = root()
        val exportDir = File(root, "export").apply { mkdirs() }
        val zip = File(exportDir, "MustangDash_${stamp()}.zip")
        var count = 0
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            // Skip earlier exports and the big APK/code copies old probes made (they made zips of ~470 MB).
            root.walkTopDown()
                .onEnter { d -> d.absolutePath != exportDir.absolutePath && d.name != "apks" }
                .filter { it.isFile && it.length() < MAX_SYNC_FILE }
                .forEach { f ->
                    try {
                        zos.putNextEntry(ZipEntry(f.relativeTo(root).path.replace('\\', '/')))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        count++
                    } catch (_: Throwable) {}
                }
        }
        val sb = StringBuilder("Zipped $count files (${zip.length() / 1024} KB) to:\n  ${zip.absolutePath}\n")
        val copied = mutableListOf<String>()
        for (dir in removableDirs()) {
            try {
                val dst = File(dir, "MustangDash").apply { mkdirs() }
                val out = File(dst, zip.name)
                zip.copyTo(out, overwrite = true)
                if (out.length() == zip.length()) copied += out.absolutePath
            } catch (_: Throwable) {}
        }
        if (copied.isEmpty()) {
            sb.append("No USB stick / SD card is writable by apps on this unit. Use the head unit's file manager " +
                "to copy the zip (or the whole ${root.absolutePath} folder) to a USB stick.")
        } else {
            sb.append("Also copied to:\n").append(copied.joinToString("\n") { "  $it" })
        }
        return sb.toString()
    }

    /** Writable folders on removable storage (USB stick, SD card), best effort. */
    private fun removableDirs(): List<File> {
        val out = linkedSetOf<File>()
        val primary = Environment.getExternalStorageDirectory().canonicalPath
        // App-specific folders on secondary volumes need no permission.
        ctx.getExternalFilesDirs(null).filterNotNull().drop(1).forEach { out += it }
        // Many head units mount USB sticks somewhere writable with the legacy storage permission.
        for (base in listOf("/storage", "/mnt", "/mnt/media_rw", "/mnt/usb_storage")) {
            File(base).listFiles()?.forEach { d ->
                val p = try { d.canonicalPath } catch (_: Throwable) { return@forEach }
                if (d.isDirectory && d.canWrite() && p != primary && !p.startsWith(primary + "/") &&
                    d.name !in setOf("emulated", "self", "sdcard", "secure", "asec", "obb", "runtime", "user", "appfuse", "expand")
                ) out += d
            }
        }
        return out.toList()
    }
}
