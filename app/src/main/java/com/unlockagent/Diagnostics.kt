package com.unlockagent

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDate

/**
 * What went wrong and when: a crash log, API usage for today, and bypass events
 * (the app being stopped, permissions turned off, fail-opens) for the agent's CONTEXT.
 */
object Diagnostics {

    // --- Event types (shown to the agent as bypass_events) ---
    const val EV_STOPPED_BY_USER = "app_stopped_by_you"
    const val EV_KILLED_BY_SYSTEM = "app_killed_by_phone"
    const val EV_CRASHED = "app_crashed"
    const val EV_PERMISSION_CHANGED = "permission_changed"
    const val EV_PHONE_RESTARTED = "phone_restarted"
    const val EV_LOCK_PERMISSION_OFF = "lock_permission_off"
    const val EV_USAGE_ACCESS_OFF = "usage_access_off"
    const val EV_ACCESSIBILITY_OFF = "accessibility_lock_off"
    const val EV_FAIL_OPEN = "fail_open"

    private const val PREFS = "diagnostics"
    private const val CRASH_FILE = "crash.log"
    private const val CRASH_MAX_BYTES = 64 * 1024

    private fun p(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun event(context: Context, type: String, detail: String? = null, time: Long = System.currentTimeMillis()) {
        try {
            Db.get(context).addEvent(type, detail, time)
        } catch (e: Exception) {
            // Never let logging break the app.
        }
    }

    // --- Crash log ---

    /** Installs a handler that saves uncaught crashes to a file, then lets the app crash as usual. */
    fun installCrashHandler(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                appendCrash(app, "${java.util.Date()} on thread ${thread.name}\n$trace")
            } catch (e: Exception) {
                // ignore
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun appendCrash(context: Context, text: String) {
        val file = File(context.filesDir, CRASH_FILE)
        val old = if (file.exists()) file.readText() else ""
        file.writeText((old + "\n----\n" + text).takeLast(CRASH_MAX_BYTES))
    }

    fun crashLog(context: Context): String {
        val file = File(context.filesDir, CRASH_FILE)
        return if (file.exists()) file.readText().trim() else ""
    }

    fun clearCrashLog(context: Context) {
        File(context.filesDir, CRASH_FILE).delete()
    }

    // --- API usage today ---

    data class Usage(val requests: Int, val failed: Int, val rateLimited: Int, val lastError: String?, val lastModel: String?)

    private fun usagePrefs(context: Context) = p(context).also { prefs ->
        val today = LocalDate.now().toString()
        if (prefs.getString("usage_day", null) != today) {
            prefs.edit().putString("usage_day", today).putInt("requests", 0).putInt("failed", 0)
                .putInt("rate_limited", 0).apply()
        }
    }

    fun recordRequest(context: Context, ok: Boolean, model: String?, error: String?) {
        val prefs = usagePrefs(context)
        val e = prefs.edit().putInt("requests", prefs.getInt("requests", 0) + 1)
        if (ok) e.putString("last_model", model) else e.putInt("failed", prefs.getInt("failed", 0) + 1).putString("last_error", error)
        e.apply()
    }

    /** A model said "too many requests" (429): the free-tier limit was hit. */
    fun recordRateLimited(context: Context) {
        val prefs = usagePrefs(context)
        prefs.edit().putInt("rate_limited", prefs.getInt("rate_limited", 0) + 1).apply()
    }

    fun usageToday(context: Context): Usage {
        val prefs = usagePrefs(context)
        return Usage(
            prefs.getInt("requests", 0), prefs.getInt("failed", 0), prefs.getInt("rate_limited", 0),
            prefs.getString("last_error", null), prefs.getString("last_model", null),
        )
    }

    // --- Why was the app not running? ---

    /**
     * Called when the service starts. On Android 11+ asks the system why the app's process
     * ended before, and logs force stops, kills, crashes and permission changes with how long
     * the app was off. App updates are ignored.
     */
    fun checkPreviousExit(context: Context, currentVersion: Long) {
        val prefs = p(context)
        val lastVersion = prefs.getLong("seen_version", -1L)
        val lastChecked = prefs.getLong("exit_checked_until", 0L)
        val now = System.currentTimeMillis()
        prefs.edit().putLong("seen_version", currentVersion).putLong("exit_checked_until", now).apply()
        if (Build.VERSION.SDK_INT < 30 || lastChecked == 0L) return

        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val exits = try {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 10)
        } catch (e: Exception) {
            return
        }
        val bootTime = now - SystemClock.elapsedRealtime()
        // Newest first; only exits since the last check.
        val fresh = exits.filter { it.timestamp > lastChecked }
        fresh.forEachIndexed { index, exit ->
            // The newest exit right after an update is the update itself.
            if (index == 0 && lastVersion != -1L && lastVersion != currentVersion) return@forEachIndexed
            val off = "the app was off for ${duration(now - exit.timestamp)}"
            val type = when (exit.reason) {
                ApplicationExitInfo.REASON_USER_REQUESTED -> EV_STOPPED_BY_USER
                // Android 14+: the Stop button in the "active apps" panel.
                ApplicationExitInfo.REASON_USER_STOPPED -> EV_STOPPED_BY_USER
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> EV_PERMISSION_CHANGED
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_ANR -> EV_CRASHED
                else -> if (exit.timestamp < bootTime) EV_PHONE_RESTARTED else EV_KILLED_BY_SYSTEM
            }
            // Short system kills are restarted at once and don't matter.
            if (type == EV_KILLED_BY_SYSTEM && now - exit.timestamp < 5 * 60_000) return@forEachIndexed
            event(context, type, if (type == EV_PHONE_RESTARTED) null else off, exit.timestamp)
        }
    }

    /** Logs a permission being off once, until it's turned back on. */
    fun checkPermission(context: Context, granted: Boolean, type: String) {
        val prefs = p(context)
        val key = "off_$type"
        if (!granted && !prefs.getBoolean(key, false)) {
            prefs.edit().putBoolean(key, true).apply()
            event(context, type)
        } else if (granted && prefs.getBoolean(key, false)) {
            prefs.edit().putBoolean(key, false).apply()
        }
    }

    fun duration(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(0)
        return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
    }
}
