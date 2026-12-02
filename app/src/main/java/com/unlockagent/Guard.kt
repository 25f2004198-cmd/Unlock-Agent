package com.unlockagent

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager

/**
 * The whole loop, independent of what keeps it running:
 * unlock → lock with the agent → (allow) a timed window, watched for distracting apps →
 * lock again with "timer_ended" or "app_switch".
 *
 * Hosted by [LockGuardService] (accessibility service: preferred, not listed in Android's
 * "active apps" panel, restarted by Android) or, when that's off, by [UnlockService]
 * (a foreground service with a permanent notification).
 */
class Guard(
    private val ctx: Context,
    /** True when hosted by the accessibility service (accessibility overlay, no permanent notification). */
    private val accessibility: Boolean,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val lock = LockOverlay(
        ctx, ::onLockEnded,
        if (accessibility) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    )
    private val watcher = AppWatcher(ctx, ::onAppSwitch)
    private var started = false

    /** A lock waiting for a call to end before it shows. */
    private var pendingTrigger: String? = null

    val isLockShowing: Boolean get() = lock.isShowing

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) onUnlock()
        }
    }

    private val windowEnd = Runnable { endWindow(ContextBuilder.TRIGGER_TIMER_ENDED, switchedTo = null) }

    /** Never cover a call: take the lock down while one rings or is active, put it back after. */
    private val callWatch = object : Runnable {
        override fun run() {
            if (inCall()) {
                lock.suspend()
            } else {
                pendingTrigger?.let { pendingTrigger = null; lock.show(it) } ?: lock.resume()
            }
            if (lock.isShowing || pendingTrigger != null) handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (started) return
        started = true
        createChannel()
        Watchdog.schedule(ctx)
        Thread { runCatching { Nudges.scheduleAll(ctx) } }.start()
        Diagnostics.checkPreviousExit(ctx, versionCode())
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) {
            // USER_PRESENT is a protected broadcast: only the system can send it.
            ctx.registerReceiver(unlockReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(unlockReceiver, filter)
        }
        // Restarted during a window: keep timing and watching it.
        if (AllowWindow.isRunning(ctx)) {
            scheduleWindowEnd()
            watcher.start()
        }
        updateNotification()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { ctx.unregisterReceiver(unlockReceiver) }
        watcher.stop()
        lock.hide()
        handler.removeCallbacksAndMessages(null)
    }

    /** Settings → Testing: show the lock now, as if the phone had just been unlocked. */
    fun testLock() = showLock(ContextBuilder.TRIGGER_UNLOCK)

    private fun onUnlock() {
        AppPrefs.recordUnlock(ctx)
        Db.get(ctx).addUnlock()
        TodayWidget.refresh(ctx)
        // Log (once) if something the lock needs was switched off, for the agent to see.
        if (!accessibility) {
            Diagnostics.checkPermission(ctx, Settings.canDrawOverlays(ctx), Diagnostics.EV_LOCK_PERMISSION_OFF)
            // Running without the accessibility lock after it had been on = it was switched off.
            Diagnostics.checkPermission(ctx, !LockGuardService.wasEverOn(ctx), Diagnostics.EV_ACCESSIBILITY_OFF)
        }
        Diagnostics.checkPermission(ctx, ScreenTime.hasAccess(ctx), Diagnostics.EV_USAGE_ACCESS_OFF)
        if (AllowWindow.isRunning(ctx)) {
            // Unlocking again inside an allowed window is fine, unless it has run out while
            // the phone slept (timers don't tick in deep sleep).
            if (AllowWindow.remainingMs(ctx) > 0) return
            finishWindow(switchedTo = null)
            showLock(ContextBuilder.TRIGGER_TIMER_ENDED)
            return
        }
        val trigger = if (AllowWindow.takePendingTimerEnded(ctx)) {
            ContextBuilder.TRIGGER_TIMER_ENDED
        } else {
            ContextBuilder.TRIGGER_UNLOCK
        }
        showLock(trigger)
    }

    private fun showLock(trigger: String) {
        if (!accessibility && !Settings.canDrawOverlays(ctx)) {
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
                AllowWindow.start(ctx, tag.purpose, tag.category, tag.dopamine, tag.windowMinutes)
                scheduleWindowEnd()
                watcher.start()
            }
            // Agent unreachable: only a short window, ended early by distracting apps, then the
            // lock comes back and tries again.
            is ChatController.Outcome.FailOpen -> {
                AllowWindow.start(
                    ctx, ctx.getString(R.string.fail_open_purpose), "fail_open", dopamine = false,
                    minutes = ChatController.FAIL_OPEN_WINDOW_MIN,
                )
                scheduleWindowEnd()
                watcher.start()
            }
            // open (emergencies): free until the next unlock.
            else -> AllowWindow.cancel(ctx)
        }
        updateNotification()
    }

    private fun scheduleWindowEnd() {
        handler.removeCallbacks(windowEnd)
        handler.postDelayed(windowEnd, AllowWindow.remainingMs(ctx).coerceAtLeast(0L))
        updateNotification()
    }

    /** During a task window, opening a distracting app ends the window and brings the agent back. */
    private fun onAppSwitch(pkg: String) {
        if (!AllowWindow.isRunning(ctx) || AllowWindow.isDopamine(ctx)) return
        if (!DistractingApps.isDistracting(ctx, pkg)) return
        endWindow(ContextBuilder.TRIGGER_APP_SWITCH, switchedTo = DistractingApps.label(ctx, pkg))
    }

    private fun endWindow(trigger: String, switchedTo: String?) {
        if (!AllowWindow.isRunning(ctx)) return
        finishWindow(switchedTo)
        if (screenOnAndUnlocked()) {
            showLock(trigger)
        } else {
            AllowWindow.setPendingTimerEnded(ctx, true) // ask at the next unlock instead
        }
    }

    private fun finishWindow(switchedTo: String?) {
        handler.removeCallbacks(windowEnd)
        watcher.stop()
        AllowWindow.finish(ctx, watcher.summary(), switchedTo)
        updateNotification()
    }

    private fun versionCode(): Long {
        @Suppress("DEPRECATION")
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }

    private fun screenOnAndUnlocked(): Boolean {
        val interactive = ctx.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: false
        val locked = ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
        return interactive && !locked
    }

    fun inCall(): Boolean {
        val mode = ctx.getSystemService(AudioManager::class.java)?.mode ?: return false
        return mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    // --- Notification ---

    private fun createChannel() {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, ctx.getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    /**
     * The window countdown while one runs. With the foreground service the notification is
     * always there (Android requires it); with the accessibility lock only during windows.
     */
    fun updateNotification() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val windowOn = AllowWindow.isRunning(ctx) && AllowWindow.remainingMs(ctx) > 0
        if (accessibility && !windowOn) {
            nm.cancel(NOTIFICATION_ID)
        } else {
            nm.notify(NOTIFICATION_ID, buildNotification(ctx))
        }
    }

    companion object {
        private const val TAG = "Guard"
        const val CHANNEL_ID = "watcher"
        const val NOTIFICATION_ID = 1

        fun buildNotification(ctx: Context): Notification {
            val openSetup = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(openSetup)
                .setOngoing(true)
            if (AllowWindow.isRunning(ctx) && AllowWindow.remainingMs(ctx) > 0) {
                val purpose = AllowWindow.purpose(ctx)
                builder
                    .setContentTitle(if (purpose != null) ctx.getString(R.string.window_title, purpose) else ctx.getString(R.string.window_title_plain))
                    .setContentText(ctx.getString(R.string.window_text))
                    .setWhen(AllowWindow.untilMs(ctx))
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
            } else {
                builder
                    .setContentTitle(ctx.getString(R.string.notification_title))
                    .setContentText(ctx.getString(R.string.notification_text))
            }
            return builder.build()
        }
    }
}
