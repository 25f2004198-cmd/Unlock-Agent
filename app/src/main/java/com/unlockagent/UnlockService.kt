package com.unlockagent

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Always-on foreground service that runs the whole loop:
 * unlock → lock with the agent → (allow) a 10-minute window, watched for distracting apps →
 * lock again with "timer_ended" or "app_switch".
 *
 * ACTION_USER_PRESENT can't be received by a manifest receiver on Android 8+, so it is
 * registered here.
 */
class UnlockService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var lock: LockOverlay
    private lateinit var watcher: AppWatcher

    /** A lock waiting for a call to end before it shows. */
    private var pendingTrigger: String? = null

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) onUnlock()
        }
    }

    private val windowEnd = Runnable { endWindow(ContextBuilder.TRIGGER_TIMER_ENDED, switchedTo = null) }

    /** Never cover a call: take the lock down while one rings or is active, put it back after. */
    private val callWatch = object : Runnable {
        override fun run() {
            val busy = inCall()
            if (busy) {
                lock.suspend()
            } else {
                pendingTrigger?.let { pendingTrigger = null; lock.show(it) } ?: lock.resume()
            }
            if (lock.isShowing || pendingTrigger != null) handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        lock = LockOverlay(this, ::onLockEnded)
        watcher = AppWatcher(this, ::onAppSwitch)
        startInForeground()
        Watchdog.schedule(this)
        Thread { runCatching { Nudges.scheduleAll(this) } }.start()
        Diagnostics.checkPreviousExit(this, versionCode())
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) {
            // USER_PRESENT is a protected broadcast: only the system can send it.
            registerReceiver(unlockReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(unlockReceiver, filter)
        }
        // The service was restarted during a window: keep timing and watching it.
        if (AllowWindow.isRunning(this)) {
            scheduleWindowEnd()
            watcher.start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TEST_LOCK) showLock(ContextBuilder.TRIGGER_UNLOCK)
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(unlockReceiver)
        watcher.stop()
        lock.hide()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onUnlock() {
        AppPrefs.recordUnlock(this)
        Db.get(this).addUnlock()
        TodayWidget.refresh(this)
        // Log (once) if the lock or the app watching was switched off, for the agent to see.
        Diagnostics.checkPermission(this, Settings.canDrawOverlays(this), Diagnostics.EV_LOCK_PERMISSION_OFF)
        Diagnostics.checkPermission(this, ScreenTime.hasAccess(this), Diagnostics.EV_USAGE_ACCESS_OFF)
        if (AllowWindow.isRunning(this)) {
            // Unlocking again inside an allowed window is fine, unless it has run out while
            // the phone slept (timers don't tick in deep sleep).
            if (AllowWindow.remainingMs(this) > 0) return
            finishWindow(switchedTo = null)
            showLock(ContextBuilder.TRIGGER_TIMER_ENDED)
            return
        }
        val trigger = if (AllowWindow.takePendingTimerEnded(this)) {
            ContextBuilder.TRIGGER_TIMER_ENDED
        } else {
            ContextBuilder.TRIGGER_UNLOCK
        }
        showLock(trigger)
    }

    private fun showLock(trigger: String) {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "No \"Display over other apps\" permission: can't show the lock")
            return
        }
        if (inCall()) {
            Log.i(TAG, "In a call: the lock waits until it ends")
            pendingTrigger = trigger
        } else {
            lock.show(trigger)
        }
        handler.removeCallbacks(callWatch)
        handler.postDelayed(callWatch, 1000)
    }

    private fun onLockEnded(outcome: ChatController.Outcome) {
        when (outcome) {
            is ChatController.Outcome.Allow -> {
                val tag = outcome.tag
                AllowWindow.start(this, tag.purpose, tag.category, tag.dopamine, tag.windowMinutes)
                scheduleWindowEnd()
                watcher.start()
            }
            // Agent unreachable: only a short window, ended early by distracting apps, then the
            // lock comes back and tries again. (It used to stay open until the next lock.)
            is ChatController.Outcome.FailOpen -> {
                AllowWindow.start(
                    this, getString(R.string.fail_open_purpose), "fail_open", dopamine = false,
                    minutes = ChatController.FAIL_OPEN_WINDOW_MIN,
                )
                scheduleWindowEnd()
                watcher.start()
            }
            // open (emergencies): free until the next unlock.
            else -> AllowWindow.cancel(this)
        }
        updateNotification()
    }

    private fun scheduleWindowEnd() {
        handler.removeCallbacks(windowEnd)
        handler.postDelayed(windowEnd, AllowWindow.remainingMs(this).coerceAtLeast(0L))
        updateNotification()
    }

    /** During a task window, opening a distracting app ends the window and brings the agent back. */
    private fun onAppSwitch(pkg: String) {
        if (!AllowWindow.isRunning(this) || AllowWindow.isDopamine(this)) return
        if (!DistractingApps.isDistracting(this, pkg)) return
        endWindow(ContextBuilder.TRIGGER_APP_SWITCH, switchedTo = DistractingApps.label(this, pkg))
    }

    private fun endWindow(trigger: String, switchedTo: String?) {
        if (!AllowWindow.isRunning(this)) return
        finishWindow(switchedTo)
        if (screenOnAndUnlocked()) {
            showLock(trigger)
        } else {
            // Ask at the next unlock instead.
            AllowWindow.setPendingTimerEnded(this, true)
        }
    }

    private fun finishWindow(switchedTo: String?) {
        handler.removeCallbacks(windowEnd)
        watcher.stop()
        AllowWindow.finish(this, watcher.summary(), switchedTo)
        updateNotification()
    }

    private fun versionCode(): Long {
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }

    private fun screenOnAndUnlocked(): Boolean {
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: false
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
        return interactive && !locked
    }

    private fun inCall(): Boolean {
        val mode = getSystemService(AudioManager::class.java)?.mode ?: return false
        return mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    // --- Notification ---

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    /** Shows the window's countdown while one is running. */
    private fun buildNotification(): Notification {
        val openSetup = PendingIntent.getActivity(
            this, 0, Intent(this, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openSetup)
            .setOngoing(true)
        if (AllowWindow.isRunning(this) && AllowWindow.remainingMs(this) > 0) {
            val purpose = AllowWindow.purpose(this)
            builder
                .setContentTitle(if (purpose != null) getString(R.string.window_title, purpose) else getString(R.string.window_title_plain))
                .setContentText(getString(R.string.window_text))
                .setWhen(AllowWindow.untilMs(this))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        } else {
            builder
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "UnlockService"
        private const val CHANNEL_ID = "watcher"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TEST_LOCK = "com.unlockagent.TEST_LOCK"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, UnlockService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Could not start the unlock watcher", e)
            }
        }

        /** Settings → Testing: show the lock now, as if the phone had just been unlocked. */
        fun testLock(context: Context) {
            try {
                context.startForegroundService(
                    Intent(context, UnlockService::class.java).setAction(ACTION_TEST_LOCK)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Could not start the test lock", e)
            }
        }
    }
}
