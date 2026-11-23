package com.unlockagent

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper

/**
 * While a window is open, checks every few seconds which app is in front (needs Usage access),
 * adds up time per app, and reports each switch to a new app.
 */
class AppWatcher(private val context: Context, private val onSwitch: (pkg: String) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val usm = context.getSystemService(UsageStatsManager::class.java)
    private val usage = LinkedHashMap<String, Long>()
    private val home = launcherPackage()
    private var current: String? = null
    private var currentSince = 0L
    private var lastQuery = 0L
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            poll()
            if (running) handler.postDelayed(this, POLL_MS)
        }
    }

    fun start() {
        stop()
        usage.clear()
        current = null
        lastQuery = System.currentTimeMillis() - 5_000
        running = true
        handler.post(tick)
    }

    fun stop() {
        if (running) closeCurrent(System.currentTimeMillis())
        running = false
        handler.removeCallbacks(tick)
    }

    @Suppress("DEPRECATION") // MOVE_TO_FOREGROUND has the same value as ACTIVITY_RESUMED
    private fun poll() {
        if (usm == null || !ScreenTime.hasAccess(context)) return
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(lastQuery, now)
        lastQuery = now
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.MOVE_TO_FOREGROUND) continue
            val pkg = event.packageName ?: continue
            if (pkg == context.packageName || pkg == current) continue
            closeCurrent(event.timeStamp)
            current = pkg
            currentSince = event.timeStamp
            onSwitch(pkg)
            if (!running) return
        }
    }

    private fun closeCurrent(at: Long) {
        val pkg = current ?: return
        usage[pkg] = (usage[pkg] ?: 0L) + (at - currentSince).coerceAtLeast(0L)
        currentSince = at
    }

    /** e.g. "Phone 3m, Instagram <1m" — home screen left out. */
    fun summary(): String {
        val parts = usage.filterKeys { it != home }.map { (pkg, ms) ->
            val minutes = ms / 60_000
            "${DistractingApps.label(context, pkg)} ${if (minutes < 1) "<1m" else "${minutes}m"}"
        }
        return if (parts.isEmpty()) "none recorded" else parts.joinToString(", ")
    }

    private fun launcherPackage(): String? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }

    private companion object {
        const val POLL_MS = 3_000L
    }
}
