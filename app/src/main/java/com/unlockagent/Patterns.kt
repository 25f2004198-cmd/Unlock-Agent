package com.unlockagent

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The pattern engine. Reads Android's usage events (unlocks, screen on/off, apps; needs usage
 * access) for a day and works out the patterns: unlock rhythm, bursts, checking on autopilot,
 * first app after unlocking, long "slides" into one app, night use, phone-free stretches.
 * Finished days are cached, because Android only keeps detailed events for about a week.
 */
object Patterns {

    /** One day's numbers. Times are minutes after midnight; -1 = none. */
    data class Day(
        val day: LocalDate,
        val unlocks: Int,
        val hourly: IntArray,                 // unlocks per hour 0..23
        val medianGapMin: Int,                // typical time between unlocks while awake
        val longestFreeMin: Int,              // longest stretch without unlocking while awake
        val bursts: Int,                      // times there were 6+ unlocks within 30 minutes
        val autopilot: Int,                   // unlocks under 15 s with no app opened
        val screenMin: Int,                   // total screen time (apps, not home screen)
        val appMin: Map<String, Int>,         // minutes per app (top apps)
        val firstApps: Map<String, Int>,      // first app after an unlock, counts
        val slides: Map<String, Int>,         // sessions of 30+ minutes in one app, counts
        val firstPickup: Int,                 // first unlock after 04:00
        val lastPickup: Int,                  // last unlock of the day
        val nightMin: Int,                    // screen minutes during the bedtime that starts this day
        val nightUnlocks: Int,
        val complete: Boolean,                // the day (and its night) is over
    ) {
        fun toJson(): String = JSONObject().apply {
            put("day", day.toString()); put("unlocks", unlocks); put("hourly", JSONArray(hourly.toList()))
            put("medianGap", medianGapMin); put("longestFree", longestFreeMin); put("bursts", bursts)
            put("autopilot", autopilot); put("screen", screenMin); put("apps", JSONObject(appMin as Map<*, *>))
            put("firstApps", JSONObject(firstApps as Map<*, *>)); put("slides", JSONObject(slides as Map<*, *>))
            put("firstPickup", firstPickup); put("lastPickup", lastPickup)
            put("night", nightMin); put("nightUnlocks", nightUnlocks)
        }.toString()

        companion object {
            fun fromJson(s: String): Day {
                val j = JSONObject(s)
                fun map(o: JSONObject?): Map<String, Int> = o?.keys()?.asSequence()?.associateWith { o.getInt(it) } ?: emptyMap()
                val h = j.getJSONArray("hourly")
                return Day(
                    LocalDate.parse(j.getString("day")), j.getInt("unlocks"), IntArray(24) { h.getInt(it) },
                    j.getInt("medianGap"), j.getInt("longestFree"), j.getInt("bursts"), j.getInt("autopilot"),
                    j.getInt("screen"), map(j.optJSONObject("apps")), map(j.optJSONObject("firstApps")),
                    map(j.optJSONObject("slides")), j.getInt("firstPickup"), j.getInt("lastPickup"),
                    j.getInt("night"), j.getInt("nightUnlocks"), true,
                )
            }
        }
    }

    private const val BURST_COUNT = 6
    private const val BURST_WINDOW_MS = 30 * 60_000L
    private const val AUTOPILOT_MS = 15_000L
    private const val SLIDE_MS = 30 * 60_000L

    /** Stats for [day]: from the cache when the day is over, otherwise computed now. */
    fun day(context: Context, day: LocalDate): Day? {
        val db = Db.get(context)
        db.cachedDayStats(day.toString())?.let { return runCatching { Day.fromJson(it) }.getOrNull() }
        val stats = compute(context, day) ?: return null
        if (stats.complete && stats.unlocks > 0) db.cacheDayStats(day.toString(), stats.toJson())
        return stats
    }

    /** The last [n] days, oldest first (today last); days without data are left out. */
    fun lastDays(context: Context, n: Int): List<Day> =
        ((n - 1) downTo 0).mapNotNull { day(context, LocalDate.now().minusDays(it.toLong())) }

    @Suppress("DEPRECATION") // MOVE_TO_FOREGROUND/BACKGROUND equal ACTIVITY_RESUMED/PAUSED
    private fun compute(context: Context, day: LocalDate): Day? {
        if (!ScreenTime.hasAccess(context)) return null
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val zone = ZoneId.systemDefault()
        val hours = Schedule.current(context)
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        // The bedtime that starts on this day (may run past midnight).
        val nightStart = at(day, hours.nightStart, zone, nextDayIfMorning = true)
        val nightEnd = if (hours.nightEnd <= hours.nightStart) at(day.plusDays(1), hours.nightEnd, zone) else at(day, hours.nightEnd, zone)
        val now = System.currentTimeMillis()
        val queryEnd = minOf(now, maxOf(dayEnd, nightEnd))
        if (queryEnd <= dayStart) return null

        val skip = setOfNotNull(context.packageName, launcherPackage(context), "com.android.systemui", "android")
        val events = usm.queryEvents(dayStart, queryEnd)
        val e = UsageEvents.Event()
        val unlocks = mutableListOf<Long>()
        val screenOff = mutableListOf<Long>()
        data class Use(val pkg: String, val start: Long, val end: Long)
        val uses = mutableListOf<Use>()
        val open = HashMap<String, Long>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val t = e.timeStamp
            when {
                Build.VERSION.SDK_INT >= 28 && e.eventType == UsageEvents.Event.KEYGUARD_HIDDEN -> {
                    if (unlocks.isEmpty() || t - unlocks.last() > 2_000) unlocks += t
                }
                Build.VERSION.SDK_INT >= 28 && e.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE -> screenOff += t
                e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    val pkg = e.packageName ?: continue
                    if (pkg !in skip) open[pkg] = t
                }
                e.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    val pkg = e.packageName ?: continue
                    open.remove(pkg)?.let { s -> uses += Use(pkg, s, t) }
                }
            }
        }
        open.forEach { (pkg, s) -> uses += Use(pkg, s, queryEnd) }
        // Older Android versions don't report unlocks: use the ones this app recorded.
        if (Build.VERSION.SDK_INT < 28 || unlocks.isEmpty()) {
            unlocks.clear()
            unlocks += Db.get(context).unlockTimes(dayStart).filter { it < queryEnd }
        }

        val dayUnlocks = unlocks.filter { it in dayStart until dayEnd }
        val hourly = IntArray(24)
        dayUnlocks.forEach { hourly[Instant.ofEpochMilli(it).atZone(zone).hour]++ }

        fun minuteOfDay(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
        fun asleep(t: Long) = inRange(minuteOfDay(t), hours.nightStart, hours.nightEnd)

        // Gaps between unlocks while awake.
        val gaps = dayUnlocks.zipWithNext().filter { (a, b) -> !asleep(a) && !asleep(b) }.map { (a, b) -> b - a }
        val medianGap = if (gaps.isEmpty()) -1 else (gaps.sorted()[gaps.size / 2] / 60_000).toInt()
        val longestFree = if (gaps.isEmpty()) -1 else (gaps.max() / 60_000).toInt()

        var bursts = 0
        var i = 0
        while (i + BURST_COUNT - 1 < dayUnlocks.size) {
            if (dayUnlocks[i + BURST_COUNT - 1] - dayUnlocks[i] <= BURST_WINDOW_MS) {
                bursts++
                i += BURST_COUNT
            } else {
                i++
            }
        }

        // Per unlock: how long until the screen went off, and which app came first.
        var autopilot = 0
        val firstApps = HashMap<String, Int>()
        dayUnlocks.forEach { u ->
            val off = screenOff.firstOrNull { it > u } ?: Long.MAX_VALUE
            val nextUnlock = unlocks.firstOrNull { it > u } ?: Long.MAX_VALUE
            val end = minOf(off, nextUnlock)
            val first = uses.filter { it.start in u until end }.minByOrNull { it.start }
            if (first == null && off != Long.MAX_VALUE && off - u < AUTOPILOT_MS) autopilot++
            first?.let { firstApps[it.pkg] = (firstApps[it.pkg] ?: 0) + 1 }
        }

        fun clipMs(a: Long, b: Long, from: Long, to: Long) = (minOf(b, to) - maxOf(a, from)).coerceAtLeast(0)
        val appMs = HashMap<String, Long>()
        var screenMs = 0L
        uses.forEach { u ->
            val ms = clipMs(u.start, u.end, dayStart, dayEnd)
            if (ms > 0) {
                appMs[u.pkg] = (appMs[u.pkg] ?: 0) + ms
                screenMs += ms
            }
        }
        val slides = uses.filter { it.start in dayStart until dayEnd && it.end - it.start >= SLIDE_MS }
            .groupingBy { it.pkg }.eachCount()
        val nightMs = uses.sumOf { clipMs(it.start, it.end, nightStart, nightEnd) }
        val nightUnlocks = unlocks.count { it in nightStart until nightEnd }

        val firstPickup = dayUnlocks.firstOrNull { minuteOfDay(it) >= 4 * 60 }?.let(::minuteOfDay) ?: -1
        val lastPickup = dayUnlocks.lastOrNull()?.let(::minuteOfDay) ?: -1

        return Day(
            day = day,
            unlocks = dayUnlocks.size,
            hourly = hourly,
            medianGapMin = medianGap,
            longestFreeMin = longestFree,
            bursts = bursts,
            autopilot = autopilot,
            screenMin = (screenMs / 60_000).toInt(),
            appMin = appMs.entries.sortedByDescending { it.value }.take(8).associate { it.key to (it.value / 60_000).toInt() },
            firstApps = firstApps.entries.sortedByDescending { it.value }.take(5).associate { it.key to it.value },
            slides = slides,
            firstPickup = firstPickup,
            lastPickup = lastPickup,
            nightMin = (nightMs / 60_000).toInt(),
            nightUnlocks = nightUnlocks,
            // Over once the night that starts on it has ended (plus a margin).
            complete = now > maxOf(dayEnd, nightEnd) + 60 * 60_000L,
        )
    }

    // --- Summary for the agent (CONTEXT) ---

    /** A compact line of patterns for the agent, e.g. "today 31 unlocks (usual 38), typical gap 6m ...". */
    fun agentSummary(context: Context, days: List<Day>): String? {
        if (days.isEmpty()) return null
        val today = days.lastOrNull()?.takeIf { it.day == LocalDate.now() }
        val past = days.filter { it.day != LocalDate.now() }
        val parts = mutableListOf<String>()
        if (today != null) {
            val usual = if (past.isNotEmpty()) " (usual ${past.map { it.unlocks }.average().roundToInt()})" else ""
            parts += "today ${today.unlocks} unlocks$usual" +
                (if (today.medianGapMin >= 0) ", typical gap ${today.medianGapMin}m" else "") +
                (if (today.bursts > 0) ", ${today.bursts} bursts of 6+ unlocks in 30 min" else "") +
                (if (today.autopilot > 0) ", ${today.autopilot} autopilot checks (unlocked, opened nothing)" else "")
        }
        val hourly = IntArray(24).also { h -> days.forEach { d -> d.hourly.forEachIndexed { i, c -> h[i] += c } } }
        val worst = hourly.withIndex().sortedByDescending { it.value }.take(2).filter { it.value > 0 }
        if (worst.isNotEmpty()) parts += "worst hours this week " + worst.joinToString(", ") { "%02d–%02d".format(it.index, (it.index + 1) % 24) }
        val slides = HashMap<String, Int>().also { m -> days.forEach { d -> d.slides.forEach { (k, v) -> m[k] = (m[k] ?: 0) + v } } }
        slides.maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.let {
            parts += "slides into ${DistractingApps.label(context, it.key)} (30+ min) ${it.value}× this week"
        }
        relapses(context)?.takeIf { it > 0 }?.let { parts += "unlocked again within 5 min of a not_now $it× this week" }
        windowHonesty(context)?.let { parts += "task windows kept to purpose ${it.first}/${it.second}" }
        past.lastOrNull()?.let { y ->
            if (y.lastPickup >= 0) parts += "yesterday last pickup ${hm(y.lastPickup)}, ${y.nightMin}m on the phone after bedtime"
        }
        return parts.joinToString(" · ").ifEmpty { null }
    }

    /** Unlocks within 5 minutes after a not_now, last 7 days. */
    fun relapses(context: Context): Int? {
        val since = System.currentTimeMillis() - 7L * 24 * 60 * 60_000
        val db = Db.get(context)
        val noes = db.decisionTimes(since).filter { it.second == "not_now" }.map { it.first }
        if (noes.isEmpty()) return null
        val unlocks = db.unlockTimes(since)
        return noes.count { n -> unlocks.any { it > n + 5_000 && it - n <= 5 * 60_000 } }
    }

    /** (windows kept to purpose, task windows) in the last 7 days, or null if none. */
    fun windowHonesty(context: Context): Pair<Int, Int>? {
        val tasks = Db.get(context).windowsSince(System.currentTimeMillis() - 7L * 24 * 60 * 60_000).filter { !it.dopamine }
        if (tasks.isEmpty()) return null
        return tasks.count { it.switchedTo == null } to tasks.size
    }

    // --- helpers ---

    fun hm(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

    private fun at(day: LocalDate, minutes: Int, zone: ZoneId, nextDayIfMorning: Boolean = false): Long {
        // A bedtime start in the early morning (e.g. 00:30) belongs to the night after this day.
        val d = if (nextDayIfMorning && minutes < 12 * 60) day.plusDays(1) else day
        return LocalDateTime.of(d, LocalTime.of(minutes / 60, minutes % 60)).atZone(zone).toInstant().toEpochMilli()
    }

    private fun inRange(m: Int, start: Int, end: Int): Boolean {
        if (start < 0 || end < 0 || start == end) return false
        return if (start < end) m in start until end else m >= start || m < end
    }

    private fun launcherPackage(context: Context): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }
}
