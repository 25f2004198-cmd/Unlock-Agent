package com.unlockagent

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * The stronger lock (Settings → Accessibility → Essence). Hosts the [Guard] instead of the
 * foreground service, so Essence isn't listed in Android's "active apps" panel (whose Stop
 * button was a one-tap way around the lock), and Android restarts it if it's ever killed.
 *
 * It only listens for "a window changed" events and never reads screen content. While the lock
 * is on screen it closes the notification shade as soon as it's pulled down (calls excepted).
 */
class LockGuardService : AccessibilityService() {

    private var guard: Guard? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        instance = this
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WAS_ON, true).apply()
        Diagnostics.checkPermission(this, true, Diagnostics.EV_ACCESSIBILITY_OFF) // it's on (again)
        UnlockService.stop(this) // leave the "active apps" panel
        guard = Guard(this, accessibility = true).also { it.start() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val g = guard ?: return
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // The shade (and its quick settings) belongs to System UI. While the lock is up, close it.
        if (g.isLockShowing && event.packageName == "com.android.systemui" && !g.inCall() && Build.VERSION.SDK_INT >= 31) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    /** Switched off (or killed): log it as a bypass and hand over to the fallback service. */
    private fun shutDown() {
        if (!running) return
        running = false
        instance = null
        guard?.stop()
        guard = null
        Diagnostics.checkPermission(this, false, Diagnostics.EV_ACCESSIBILITY_OFF)
        try {
            UnlockService.start(this)
        } catch (e: Exception) {
            Log.w(TAG, "Fallback service not started now; the watchdog will", e)
        }
    }

    fun testLock() {
        guard?.testLock()
    }

    companion object {
        private const val TAG = "LockGuardService"
        private const val PREFS = "lock_guard"
        private const val KEY_WAS_ON = "was_on"

        @Volatile var running = false
            private set
        @Volatile var instance: LockGuardService? = null
            private set

        /** True once the accessibility lock has been turned on at least once. */
        fun wasEverOn(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WAS_ON, false)

        /** Whether the user has the accessibility lock switched on in Android's settings. */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, LockGuardService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
