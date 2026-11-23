package com.unlockagent

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.time.LocalDate
import java.time.ZoneId

/** Today's screen time from UsageStatsManager (needs "Usage access"). */
object ScreenTime {

    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Foreground time of all apps today, excluding this app and the home screen. Null without access. */
    fun todayMs(context: Context): Long? = dayMs(context, LocalDate.now())

    /** Foreground time on [day] (up to now for today). Null without access. */
    @Suppress("DEPRECATION") // MOVE_TO_FOREGROUND/BACKGROUND have the same values as ACTIVITY_RESUMED/PAUSED
    fun dayMs(context: Context, day: LocalDate): Long? {
        if (!hasAccess(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val zone = ZoneId.systemDefault()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val now = minOf(System.currentTimeMillis(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        val skip = setOfNotNull(context.packageName, launcherPackage(context))

        val events = usm.queryEvents(start, now)
        val event = UsageEvents.Event()
        val inForeground = HashMap<String, Long>()
        var total = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            if (pkg in skip) continue
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> inForeground[pkg] = event.timeStamp
                UsageEvents.Event.MOVE_TO_BACKGROUND -> inForeground.remove(pkg)?.let { total += event.timeStamp - it }
            }
        }
        inForeground.values.forEach { total += now - it }
        return total
    }

    private fun launcherPackage(context: Context): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }
}
