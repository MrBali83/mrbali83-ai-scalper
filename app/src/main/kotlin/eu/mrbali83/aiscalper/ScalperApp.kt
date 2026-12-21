package eu.mrbali83.aiscalper

import android.app.Application
import eu.mrbali83.aiscalper.engine.BotRuntime

class ScalperApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BotRuntime.init(this)
    }
}
