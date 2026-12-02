package com.unlockagent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * Fallback host for the [Guard] when the accessibility lock ([LockGuardService]) is off:
 * a foreground service with a permanent notification. Android lists it in the "active apps"
 * panel, where it can be stopped, which is why the accessibility lock is preferred.
 * When the accessibility lock is on, this service stops itself.
 */
class UnlockService : Service() {

    private var guard: Guard? = null

    override fun onCreate() {
        super.onCreate()
        // Android requires startForeground() soon after startForegroundService(), even if we stop.
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(Guard.CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Guard.buildNotification(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Guard.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Guard.NOTIFICATION_ID, notification)
        }
        if (LockGuardService.running) {
            stopSelf() // the accessibility lock is in charge
            return
        }
        guard = Guard(this, accessibility = false).also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (LockGuardService.running) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TEST_LOCK) guard?.testLock()
        return START_STICKY
    }

    override fun onDestroy() {
        guard?.stop()
        guard = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "UnlockService"
        private const val ACTION_TEST_LOCK = "com.unlockagent.TEST_LOCK"

        /** Makes sure something is watching for unlocks (the accessibility lock, or this fallback). */
        fun start(context: Context) {
            if (LockGuardService.running) return
            try {
                context.startForegroundService(Intent(context, UnlockService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Could not start the unlock watcher", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, UnlockService::class.java))
        }

        /** Settings → Testing: show the lock now, as if the phone had just been unlocked. */
        fun testLock(context: Context) {
            LockGuardService.instance?.let {
                it.testLock()
                return
            }
            try {
                context.startForegroundService(Intent(context, UnlockService::class.java).setAction(ACTION_TEST_LOCK))
            } catch (e: Exception) {
                Log.e(TAG, "Could not start the test lock", e)
            }
        }
    }
}
