package com.mustangdash.obd

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.carplay.CarPlay
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.ui.DashTheme
import com.mustangdash.obd.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val btPermissions: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)   // required for BLE scans on Android 6-11

    /** GPS for the Performance and Vehicle pages (optional: everything else works without it). */
    private val locationPermissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Optional: lets log files go to /sdcard/MustangDash instead of the hidden app folder. */
    private val storagePermissions: Array<String> =
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P)
            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE)
        else emptyArray()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (storagePermissions.any { result[it] == true }) LogStore.onStoragePermissionChanged()
            if (btPermissions.all { granted(it) }) onPermissionsReady()
            else ObdManager.log("Bluetooth permissions denied — open the Connect tab to grant them")
        }

    private val enableBtLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (ObdManager.bluetoothReady()) ObdManager.autoStart()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            DashTheme {
                MainScreen(onRequestPermissions = ::ensurePermissions)
            }
        }
        // Debug builds: `adb shell am start -n com.mustangdash.obd/.MainActivity --ez demo true`
        // shows sample values (for checking the layout without the car).
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && intent.getBooleanExtra("demo", false)) ObdManager.startDemo() else ensurePermissions()
    }

    override fun onStart() {
        super.onStart()
        CarPlay.onAppShown()
    }

    override fun onStop() {
        super.onStop()
        CarPlay.onAppHidden(this)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    fun ensurePermissions() {
        val missing = (btPermissions + storagePermissions + locationPermissions).distinct().filterNot { granted(it) }
        if (missing.isEmpty()) onPermissionsReady() else permissionLauncher.launch(missing.toTypedArray())
    }

    @Suppress("MissingPermission")
    private fun onPermissionsReady() {
        Motion.retryGps(this)
        ObdManager.refreshBonded()
        if (!ObdManager.bluetoothReady()) {
            try {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: Throwable) {
                ObdManager.log("Turn Bluetooth on in system settings")
            }
            return
        }
        ObdManager.autoStart()
    }
}
