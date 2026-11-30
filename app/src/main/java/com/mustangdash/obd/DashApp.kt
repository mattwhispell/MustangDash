package com.mustangdash.obd

import android.app.Application
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.carplay.CarPlay
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.probe.McuTap

class DashApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LogStore.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            LogStore.write("CRASH in ${t.name}: ${android.util.Log.getStackTraceString(e)}")
            Thread.sleep(300)   // let the log thread flush
            previous?.uncaughtException(t, e)
        }
        ObdManager.init(this)
        CarPlay.init(this)
        McuTap.start(this)      // passive CAN box listener (Dynavin only; no-op elsewhere)
        Motion.start(this)      // GPS / accelerometer for the Performance and Vehicle pages
    }
}
