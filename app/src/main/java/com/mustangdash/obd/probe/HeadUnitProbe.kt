package com.mustangdash.obd.probe

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.system.Os
import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Read-only survey of the head unit, looking for the path the built-in CAN analyzer / CAN logger
 * apps use to get CAN data: a serial device, a SocketCAN interface, a vendor binder service, a
 * content provider, or broadcasts. It only lists and copies things; it never writes to devices,
 * never opens serial ports, and never sends anything to the car.
 *
 * Output: `<log root>/probe_<time>/` with report.txt, raw command dumps, and copies of the APKs of
 * any CAN/MCU/vehicle-looking apps (so they can be decompiled on the PC).
 */
object HeadUnitProbe {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    /** App ids / labels that look like they deal with CAN, the MCU, or the car. */
    private val INTERESTING = Regex(
        "(?i)(can(bus|box|log|analy|_|\\.|$)|(^|[._ ])can[._ ]|\\bcan\\b|mcu|obd|vehicle|decod|serial|uart|" +
            "hiworld|raise|rzc|xbs|xinbas|simplesoft|syu|fyt|microntek|hct|ford|mustang|dynavin|analy[sz]|" +
            "logger|carinfo|carset|\\.car(\\.|$|info|set|service)|carservice|autochips|bhd|kld|nwd|zhuoyue|" +
            "\\btw\\.|hzbhd|kaier|canbox|vehicleinfo|car_)"
    )

    /** Files on storage that might be CAN logs written by the built-in logger. */
    private val LOG_FILE = Regex("(?i)(^|[^s])can|mcu|obd|\\.(asc|blf|trc|candump|csv|log)$")

    private const val MAX_APK = 80L * 1024 * 1024
    private const val MAX_APK_TOTAL = 400L * 1024 * 1024
    private const val MAX_FOUND_COPY = 60L * 1024 * 1024
    /** Budget for app oat/vdex and framework code copies (the code of pre-optimized system apps). */
    private const val MAX_CODE_TOTAL = 250L * 1024 * 1024

    /** Adds a line to the Probe tab output (and the session log), for other tools like [McuTap]. */
    fun post(s: String) = status(s)

    private fun status(s: String) {
        _lines.update { (it + s).takeLast(200) }
        LogStore.write("Probe: $s")
    }

    fun run(context: Context) {
        if (_running.value) return
        _running.value = true
        _lines.value = emptyList()
        scope.launch {
            try {
                val dir = File(LogStore.root(), "probe_${LogStore.stamp()}").apply { mkdirs() }
                status("Writing to ${dir.absolutePath}")
                Probe(context.applicationContext, dir).runAll()
                status("DONE. Now tap 'Package logs for sending'.")
            } catch (t: Throwable) {
                status("Probe failed: $t")
            } finally {
                _running.value = false
            }
        }
    }

    fun export() {
        if (_running.value) return
        _running.value = true
        scope.launch {
            try {
                status("Packaging…")
                LogStore.exportAll().lines().forEach { status(it) }
            } catch (t: Throwable) {
                status("Export failed: $t")
            } finally {
                _running.value = false
            }
        }
    }

    private class Probe(val ctx: Context, val dir: File) {
        val pm: PackageManager = ctx.packageManager
        val report = PrintWriter(File(dir, "report.txt").bufferedWriter())
        var codeCopied = 0L

        fun section(title: String) {
            report.println()
            report.println("=".repeat(100))
            report.println(title)
            report.println("=".repeat(100))
            report.flush()
            status(title)
        }

        fun step(title: String, block: () -> Unit) {
            section(title)
            try { block() } catch (t: Throwable) { report.println("!! step failed: $t") }
            report.flush()
        }

        fun runAll() {
            report.println("MustangDash head-unit probe, ${Date()}")
            step("1. Build + identity") { build() }
            step("2. Shell commands (getprop, /dev, mounts, services...)") { shell() }
            step("3. Binder services (ServiceManager)") { binderServices() }
            step("4. Device nodes we can open") { devNodes() }
            step("5. Network interfaces (SocketCAN?)") { netIfaces() }
            step("6. Installed packages") { packages() }
            step("7. CAN-looking files on storage") { storageScan() }
            step("8. Logcat (visible to us)") { logcat() }
            report.close()
        }

        // ------------------------------------------------------------------ 1
        fun build() {
            for (f in Build::class.java.fields) {
                report.println("Build.${f.name} = ${try { f.get(null)?.let { v -> if (v is Array<*>) v.joinToString() else v } } catch (_: Throwable) { "?" }}")
            }
            for (f in Build.VERSION::class.java.fields) {
                report.println("Build.VERSION.${f.name} = ${try { f.get(null) } catch (_: Throwable) { "?" }}")
            }
            report.println("my uid=${Process.myUid()} pid=${Process.myPid()}")
        }

        // ------------------------------------------------------------------ 2
        fun shell() {
            val cmds = linkedMapOf(
                "id" to "id",
                "getenforce" to "getenforce",
                "uname" to "uname -a; cat /proc/version",
                "getprop" to "getprop",
                "mounts" to "cat /proc/mounts",
                "dev_ls" to "ls -lZ /dev /dev/socket /dev/bus/usb /dev/input 2>&1; ls -la /dev/* 2>/dev/null | head -n 3000",
                "tty" to "ls -l /sys/class/tty 2>&1; echo; cat /proc/tty/drivers 2>&1; echo; for f in /sys/class/tty/*/device/driver; do echo \"\$f -> \$(readlink \$f)\"; done 2>&1",
                "net" to "ls -l /sys/class/net 2>&1; for i in /sys/class/net/*; do echo \"\$i type=\$(cat \$i/type 2>/dev/null) \$(cat \$i/operstate 2>/dev/null)\"; done; cat /proc/net/dev 2>&1; cat /proc/net/can/* 2>&1",
                "input" to "cat /proc/bus/input/devices 2>&1",
                "usb" to "ls -lR /sys/bus/usb/devices/ 2>&1 | head -n 400; for d in /sys/bus/usb/devices/*; do echo \"\$d \$(cat \$d/idVendor 2>/dev/null):\$(cat \$d/idProduct 2>/dev/null) \$(cat \$d/product 2>/dev/null)\"; done",
                "service_list" to "service list 2>&1",
                "dumpsys_l" to "dumpsys -l 2>&1",
                "ps" to "ps -A -o USER,PID,PPID,NAME 2>&1 || ps 2>&1",
                "pm_packages" to "pm list packages -f -U 2>&1",
                "system_apps" to "ls -l /system/app /system/priv-app /vendor/app /system/vendor/app /oem/app /system/preinstall /system/vendor/operator/app 2>&1",
                "framework" to "ls -l /system/framework /vendor/framework 2>&1",
                "native_libs" to "ls -l /system/lib /system/lib64 /vendor/lib /system/vendor/lib 2>/dev/null | grep -i -E 'can|mcu|car|serial|uart|vehicle|obd|bus' ",
                "bins" to "ls -l /system/bin /vendor/bin /system/xbin 2>/dev/null | grep -i -E 'can|mcu|car|serial|uart|vehicle|obd|bus' ",
                "init_rc" to "ls -l / /system/etc/init /vendor/etc/init 2>&1; cat /system/etc/init/*.rc /vendor/etc/init/*.rc /init.*.rc 2>/dev/null | grep -i -B2 -A6 -E 'can|mcu|car|serial|tty|uart|vehicle'",
                "sdcard" to "ls -la /sdcard /storage /mnt 2>&1",
                "dnv_code" to "ls -lR /system/priv-app/Dnv_CanLog /system/priv-app/Dnv_Vehicle /system/priv-app/Dnv_Obc /system/framework/arm /system/framework/oat 2>&1",
                "dvncan" to "ls -laR /sdcard/DVNCAN* 2>&1",
                "tty_users" to "ls -l /proc/*/fd 2>/dev/null | grep -i tty; cat /proc/tty/driver/* 2>&1 | head -n 50",
            )
            for ((name, cmd) in cmds) {
                status("  shell: $name")
                val out = sh(cmd, 15_000, 6_000_000)
                File(dir, "sh_$name.txt").writeText("$ $cmd\n\n$out")
                // Short ones go straight into the report too.
                if (out.length < 4_000) report.println("--- $name ---\n$out")
                else report.println("--- $name --- (${out.length} chars, see sh_$name.txt)")
            }
        }

        // ------------------------------------------------------------------ 3
        fun binderServices() {
            val sm = Class.forName("android.os.ServiceManager")
            @Suppress("UNCHECKED_CAST")
            val names = sm.getMethod("listServices").invoke(null) as Array<String>
            val check = sm.getMethod("checkService", String::class.java)
            report.println("${names.size} services")
            for (n in names.sorted()) {
                val desc = try {
                    (check.invoke(null, n) as IBinder?)?.interfaceDescriptor ?: "(no access)"
                } catch (t: Throwable) { "(error ${t.javaClass.simpleName})" }
                val flag = if (INTERESTING.containsMatchIn(n) || INTERESTING.containsMatchIn(desc)) "  <<<" else ""
                report.println("%-40s %s%s".format(n, desc, flag))
            }
        }

        // ------------------------------------------------------------------ 4
        fun devNodes() {
            val all = mutableListOf<File>()
            File("/dev").listFiles()?.forEach { f ->
                all += f
                if (f.isDirectory) f.listFiles()?.let { all += it }
            }
            report.println("Device nodes this app can read or write (only these matter for tapping CAN without root):")
            var n = 0
            for (f in all.sortedBy { it.path }) {
                if (f.isDirectory) continue
                val r = f.canRead(); val w = f.canWrite()
                if (!r && !w) continue
                n++
                val st = try { Os.stat(f.path).let { "mode=%o uid=%d gid=%d".format(it.st_mode, it.st_uid, it.st_gid) } } catch (_: Throwable) { "" }
                val flag = if (Regex("(?i)tty|can|mcu|serial|uart|spi|i2c|hidraw|usb|car|vehicle").containsMatchIn(f.name)) "  <<<" else ""
                report.println("  ${if (r) "R" else "-"}${if (w) "W" else "-"}  %-36s %s%s".format(f.path, st, flag))
            }
            report.println("$n accessible nodes (of ${all.size})")
        }

        // ------------------------------------------------------------------ 5
        fun netIfaces() {
            File("/sys/class/net").listFiles()?.forEach { i ->
                val type = try { File(i, "type").readText().trim() } catch (_: Throwable) { "?" }
                report.println("  ${i.name}  type=$type${if (type == "280") "   <<< SocketCAN interface!" else ""}")
            } ?: report.println("  /sys/class/net not readable")
            try {
                java.net.NetworkInterface.getNetworkInterfaces()?.toList()?.forEach {
                    report.println("  NetworkInterface ${it.name} up=${it.isUp} mtu=${it.mtu}")
                }
            } catch (t: Throwable) { report.println("  NetworkInterface list failed: $t") }
        }

        // ------------------------------------------------------------------ 6
        @Suppress("DEPRECATION")
        fun packages() {
            val apps = pm.getInstalledPackages(0).sortedBy { it.packageName }
            val listing = StringBuilder()
            val picked = mutableListOf<PackageInfo>()
            for (p in apps) {
                val ai = p.applicationInfo ?: continue
                val label = try { ai.loadLabel(pm).toString() } catch (_: Throwable) { "?" }
                val sys = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
                val hit = INTERESTING.containsMatchIn(p.packageName) || INTERESTING.containsMatchIn(label)
                listing.append("%s %-55s %-30s v%s uid=%d %s\n".format(
                    if (hit) "*" else " ", p.packageName, label, p.versionName, ai.uid, if (sys) "[system] ${ai.sourceDir}" else ai.sourceDir))
                if (hit) picked += p
            }
            File(dir, "packages.txt").writeText(listing.toString())
            report.println("${apps.size} packages (full list in packages.txt). Interesting: ${picked.size}")

            val apkDir = File(dir, "apks").apply { mkdirs() }
            var copied = 0L
            for (p in picked) {
                val ai = p.applicationInfo ?: continue
                val label = try { ai.loadLabel(pm) } catch (_: Throwable) { "?" }
                report.println()
                report.println("### ${p.packageName}  \"$label\"  v${p.versionName}  ${ai.sourceDir}")
                report.println("    sharedUserId=${p.sharedUserId} uid=${ai.uid} flags=0x${Integer.toHexString(ai.flags)} nativeLibDir=${ai.nativeLibraryDir}")
                dumpComponents(p.packageName)
                // Copy APKs so the PC can decompile them (aapt dump / dexdump / jadx).
                val sources = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
                for ((i, src) in sources.withIndex()) {
                    val f = File(src)
                    if (!f.canRead()) { report.println("    APK not readable: $src"); continue }
                    if (f.length() > MAX_APK || copied + f.length() > MAX_APK_TOTAL) {
                        report.println("    APK skipped (size ${f.length() / 1024} KB): $src"); continue
                    }
                    val out = File(apkDir, p.packageName + (if (i == 0) "" else "_split$i") + ".apk")
                    try { f.copyTo(out, overwrite = true); copied += f.length() } catch (t: Throwable) { report.println("    copy failed: $t") }
                }
                status("  copied ${p.packageName}")
                // Pre-optimized system apps ship an APK without classes.dex: the code is in oat/<abi>/*.vdex.
                copied += copyOat(File(ai.sourceDir).parentFile, File(apkDir, p.packageName + "_oat"))
            }
            // Vendor framework jars can hold the CAN/MCU client library the apps link against.
            File("/system/framework").listFiles()?.filter { it.name.endsWith(".jar") && INTERESTING.containsMatchIn(it.name) }?.forEach {
                try { it.copyTo(File(apkDir, "framework_" + it.name), overwrite = true) } catch (_: Throwable) {}
            }
            report.println("\nCopied ${copied / 1024} KB of APKs to ${apkDir.absolutePath}")
            frameworkCode()
        }

        /** Copies `<appDir>/oat/` (odex/vdex) if present. Returns bytes copied. */
        fun copyOat(appDir: File?, out: File): Long {
            val oat = File(appDir ?: return 0, "oat")
            if (!oat.isDirectory) return 0
            var n = 0L
            oat.walkTopDown().filter { it.isFile }.forEach { f ->
                if (f.length() > MAX_APK || codeCopied + f.length() > MAX_CODE_TOTAL) {
                    report.println("    oat skipped (size ${f.length() / 1024} KB): ${f.path}"); return@forEach
                }
                try {
                    val dst = File(out, f.relativeTo(oat).path).apply { parentFile?.mkdirs() }
                    f.copyTo(dst, overwrite = true)
                    n += f.length(); codeCopied += f.length()
                    report.println("    code: ${f.path} (${f.length() / 1024} KB)")
                } catch (t: Throwable) { report.println("    oat copy failed ${f.path}: $t") }
            }
            return n
        }

        /**
         * The `dynavinos` binder service (android.dynavin.IDynavinOsManager) is defined in the
         * framework, whose code lives in the boot image vdex files. Copy the ones that can hold it.
         */
        fun frameworkCode() {
            val out = File(dir, "apks/framework_code").apply { mkdirs() }
            val wanted = Regex("(?i)^(boot-framework|boot-mediatek|framework|services|mediatek|.*dynavin.*|.*dnv.*|.*autochips.*)\\.(vdex|odex|oat|jar)$")
            val dirs = listOf("/system/framework", "/system/framework/arm", "/system/framework/arm64",
                "/system/framework/oat/arm", "/system/framework/oat/arm64", "/vendor/framework")
            for (d in dirs) {
                File(d).listFiles()?.filter { it.isFile && wanted.matches(it.name) }?.forEach { f ->
                    if (codeCopied + f.length() > MAX_CODE_TOTAL) {
                        report.println("  framework code skipped (budget): ${f.path}"); return@forEach
                    }
                    try {
                        f.copyTo(File(out, d.trim('/').replace('/', '_') + "_" + f.name), overwrite = true)
                        codeCopied += f.length()
                        report.println("  framework code: ${f.path} (${f.length() / 1024} KB)")
                    } catch (t: Throwable) { report.println("  framework copy failed ${f.path}: $t") }
                }
            }
            status("  copied framework code (${codeCopied / 1024 / 1024} MB of code in total)")
        }

        @Suppress("DEPRECATION")
        fun dumpComponents(pkg: String) {
            fun info(flags: Int): PackageInfo? = try { pm.getPackageInfo(pkg, flags) } catch (_: Throwable) { null }
            fun line(kind: String, c: ComponentInfo, perm: String?, extra: String = "") {
                report.println("    $kind ${c.name} exported=${c.exported}${perm?.let { " perm=$it" } ?: ""}$extra")
            }
            info(PackageManager.GET_ACTIVITIES)?.activities?.forEach { line("activity", it, it.permission) }
            info(PackageManager.GET_SERVICES)?.services?.forEach { line("service ", it, it.permission) }
            info(PackageManager.GET_RECEIVERS)?.receivers?.forEach { line("receiver", it, it.permission) }
            info(PackageManager.GET_PROVIDERS)?.providers?.forEach {
                line("provider", it, it.readPermission, " authority=${it.authority} write=${it.writePermission}")
            }
            info(PackageManager.GET_PERMISSIONS)?.let { p ->
                p.permissions?.forEach { report.println("    defines-permission ${it.name} level=${it.protectionLevel}") }
                p.requestedPermissions?.forEach { report.println("    uses-permission $it") }
            }
            info(PackageManager.GET_META_DATA)?.applicationInfo?.metaData?.let { md ->
                md.keySet().forEach { k -> report.println("    meta $k=${md.get(k)}") }
            }
        }

        // ------------------------------------------------------------------ 7
        fun storageScan() {
            val roots = linkedSetOf("/sdcard", "/storage", "/mnt/media_rw", "/data/local/tmp").map { File(it) }
            val found = mutableListOf<File>()
            var visited = 0
            val myRoot = LogStore.root().canonicalPath
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            fun walk(d: File, depth: Int) {
                if (depth > 6 || visited > 40_000) return
                val kids = d.listFiles() ?: return
                for (k in kids) {
                    visited++
                    val cp = try { k.canonicalPath } catch (_: Throwable) { continue }
                    if (cp.startsWith(myRoot)) continue
                    if (k.isDirectory) {
                        if (LOG_FILE.containsMatchIn(k.name) && found.size < 2000) found += k
                        walk(k, depth + 1)
                    } else if (LOG_FILE.containsMatchIn(k.name) && found.size < 2000) found += k
                }
            }
            roots.forEach { walk(it, 0) }
            report.println("Visited $visited entries; ${found.size} candidate CAN log files/folders:")
            val dedup = found.distinctBy { try { it.canonicalPath } catch (_: Throwable) { it.path } }
            for (f in dedup.sortedByDescending { it.lastModified() }) {
                report.println("  %s %10d  %s%s".format(fmt.format(Date(f.lastModified())), f.length(), f.path, if (f.isDirectory) "/" else ""))
            }
            // Copy the most recent CAN-named files so they can be inspected on the PC.
            val copyDir = File(dir, "found_files").apply { mkdirs() }
            var total = 0L
            for (f in dedup.filter { it.isFile && Regex("(?i)can|mcu|bus").containsMatchIn(it.path) }.sortedByDescending { it.lastModified() }) {
                if (total + f.length() > MAX_FOUND_COPY) break
                try {
                    f.copyTo(File(copyDir, f.path.trimStart('/').replace('/', '_')), overwrite = true)
                    total += f.length()
                } catch (_: Throwable) {}
            }
            report.println("Copied ${total / 1024} KB of CAN-named files to found_files/")

            // The built-in CAN logger writes to /sdcard/DVNCAN<n>/ with file names that don't say "can":
            // copy those folders whole.
            val canDirs = (listOf(File("/sdcard")).flatMap { it.listFiles()?.toList() ?: emptyList() } + dedup)
                .filter { it.isDirectory && Regex("(?i)^dvn.*can|canlog|can_?log").containsMatchIn(it.name) }
                .distinctBy { try { it.canonicalPath } catch (_: Throwable) { it.path } }
            for (d in canDirs) {
                val files = d.walkTopDown().filter { it.isFile }.toList()
                report.println("CAN logger folder ${d.path}: ${files.size} files")
                for (f in files.sortedByDescending { it.lastModified() }) {
                    report.println("  %s %10d  %s".format(fmt.format(Date(f.lastModified())), f.length(), f.path))
                    if (total + f.length() > MAX_FOUND_COPY) continue
                    try {
                        f.copyTo(File(copyDir, f.path.trimStart('/').replace('/', '_')), overwrite = true)
                        total += f.length()
                    } catch (_: Throwable) {}
                }
            }
            report.println("Copied ${total / 1024} KB in total to found_files/")
        }

        // ------------------------------------------------------------------ 8
        fun logcat() {
            val out = sh("logcat -d -v threadtime -b main -b system -b events -b crash 2>&1 || logcat -d -v threadtime 2>&1", 20_000, 12_000_000)
            File(dir, "logcat.txt").writeText(out)
            val pids = Regex("^\\S+ \\S+\\s+(\\d+)", RegexOption.MULTILINE).findAll(out).map { it.groupValues[1] }.toSet()
            val mine = Process.myPid().toString()
            val others = pids - mine
            report.println("logcat: ${out.length} chars, ${pids.size} distinct pids, ${others.size} not ours.")
            report.println(if (others.size > 3) "  Other apps' logs ARE visible. Look for the CAN app in logcat.txt."
                else "  Only our own logs visible (normal). With adb: adb shell pm grant com.mustangdash.obd android.permission.READ_LOGS")
            val canLines = out.lineSequence().filter { INTERESTING.containsMatchIn(it) }.take(400).toList()
            report.println("  ${canLines.size} interesting lines (first 400):")
            canLines.forEach { report.println("  $it") }
        }

        /** Runs a shell command with a timeout, returns stdout+stderr (truncated to [cap] chars). */
        fun sh(cmd: String, timeoutMs: Long, cap: Int): String = try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val buf = ByteArrayOutputStream()
            val reader = thread(isDaemon = true) {
                try {
                    val b = ByteArray(8192)
                    val input = p.inputStream
                    while (true) {
                        val n = input.read(b)
                        if (n < 0) break
                        synchronized(buf) { if (buf.size() < cap) buf.write(b, 0, n) }
                    }
                } catch (_: Throwable) {}
            }
            reader.join(timeoutMs)
            val timedOut = reader.isAlive
            p.destroy()
            val s = synchronized(buf) { buf.toString("UTF-8") }
            if (timedOut) "$s\n[timed out after ${timeoutMs}ms]" else s
        } catch (t: Throwable) {
            "ERROR: $t"
        }
    }
}
