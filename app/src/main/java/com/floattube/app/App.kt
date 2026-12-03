package com.floattube.app

import android.app.Application
import com.floattube.app.core.Diag
import com.floattube.app.core.DeviceProfile
import com.floattube.app.extract.EngineRouter
import com.floattube.app.prefs.Settings

class App : Application() {

    lateinit var settings: Settings
        private set
    lateinit var device: DeviceProfile
        private set
    lateinit var engines: EngineRouter
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        Diag.init(this)
        settings = Settings(this)
        device = DeviceProfile.detect(this)
        engines = EngineRouter(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
