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
    }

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
        io.execute {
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
            } catch (_: Throwable) {
                sessionFile = null
            }
        }
    }

    private fun writeNow(line: String) {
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
            root.walkTopDown()
                .filter { it.isFile && !it.absolutePath.startsWith(exportDir.absolutePath) }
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
