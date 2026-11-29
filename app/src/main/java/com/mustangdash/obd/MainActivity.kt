package com.mustangdash.obd

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.ui.DashTheme
import com.mustangdash.obd.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val requiredPermissions: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)   // required for BLE scans on Android 6-11

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) onPermissionsReady()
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
        ensurePermissions()
    }

    private fun hasPermissions() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    fun ensurePermissions() {
        if (hasPermissions()) onPermissionsReady() else permissionLauncher.launch(requiredPermissions)
    }

    @Suppress("MissingPermission")
    private fun onPermissionsReady() {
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
