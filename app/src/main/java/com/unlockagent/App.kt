package com.unlockagent

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.installCrashHandler(this)
    }
}
