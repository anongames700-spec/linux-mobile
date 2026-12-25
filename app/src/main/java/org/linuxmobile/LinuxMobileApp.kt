package org.linuxmobile

import android.app.Application
import org.linuxmobile.core.util.AppLogger

class LinuxMobileApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        AppLogger.info("App", "Linux Mobile initialized")
    }
}
