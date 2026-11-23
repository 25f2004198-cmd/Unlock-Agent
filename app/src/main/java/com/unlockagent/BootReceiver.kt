package com.unlockagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the unlock watcher after a reboot or after installing a new APK. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                UnlockService.start(context)
                Watchdog.schedule(context)
                Checkin.schedule(context) // alarms are cleared by a reboot
                Thread { Nudges.scheduleAll(context) }.start() // reads usage stats: off the main thread
            }
        }
    }
}
