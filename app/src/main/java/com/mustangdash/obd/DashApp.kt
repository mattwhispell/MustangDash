package com.mustangdash.obd

import android.app.Application
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager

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
    }
}
