package com.unlockagent

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Builds the CONTEXT block described in agent_system_prompt.md. */
object ContextBuilder {
    const val TRIGGER_UNLOCK = "unlock"
    const val TRIGGER_TIMER_ENDED = "timer_ended"
    const val TRIGGER_APP_SWITCH = "app_switch"

    private val TIME_FMT = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)
    private val LOG_FMT = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)
    private val CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** Call before the new session is written to the log, so "last session" means the previous one. */
    fun build(context: Context, trigger: String, fromUnlock: Boolean): String {
        val db = Db.get(context)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val nowTime = LocalDateTime.now()
        val startOfDay = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()

        val prevUnlock = AppPrefs.previousUnlockMs(context, fromUnlock)
        val minutesSince = if (prevUnlock > 0) ((now - prevUnlock) / 60_000).toString() else "n/a"

        val sessions = db.recentSessions(5)
        val last = sessions.firstOrNull()
        val lastSession = last?.let {
            "${ago(now - it.time)} — ${it.category ?: "unknown"} — ${it.decision ?: "none"}"
        } ?: "none"

        val checkin = when {
            AppPrefs.checkinDone(context) -> "done"
            db.countSessions(startOfDay) > 0 -> "skipped_earlier"
            else -> "pending"
        }

        val budget = AppPrefs.budgetMinutes(context)
        val facts = db.facts()
        val messages = db.recentAgentMessages(15)

        return buildString {
            appendLine("CONTEXT")
            appendLine("time: ${nowTime.format(TIME_FMT)}")
            val hours = Schedule.current(context)
            appendLine("night: ${if (Schedule.isNight(context)) "yes" else "no"} (bedtime ${Schedule.format(hours.nightStart)}–${Schedule.format(hours.nightEnd)})")
            appendLine(
                "focus_time: " + when {
                    hours.focusStart == Schedule.OFF -> "not set"
                    Schedule.isFocus(context) -> "yes (my study hours ${Schedule.format(hours.focusStart)}–${Schedule.format(hours.focusEnd)})"
                    else -> "no (study hours ${Schedule.format(hours.focusStart)}–${Schedule.format(hours.focusEnd)})"
                }
            )
            appendLine("trigger: $trigger")
            appendLine("screen_time_today: ${ScreenTime.todayMs(context)?.let(::duration) ?: "unknown (no usage access)"}")
            appendLine("unlocks_today: ${AppPrefs.unlocksToday(context)}")
            appendLine("minutes_since_last_unlock: $minutesSince")
            appendLine("last_session: $lastSession")
            appendLine("retries_last_30min: ${db.countSessions(now - 30 * 60_000, "not_now")}")
            appendLine("first_unlock_of_day: ${if (AppPrefs.unlocksToday(context) <= 1) "yes" else "no"}")
            appendLine("daily_checkin: $checkin")
            appendLine("todays_target: ${AppPrefs.target(context) ?: "not set"}")
            appendLine("dopamine_budget_today: ${budget?.let { "$it min" } ?: "not set"}")
            appendLine("dopamine_used_today: ${AppPrefs.dopamineUsedMinutes(context)} min")
            appendWindow(context, zone)
            // Patterns and ladders (needs usage access; skipped quietly without it).
            try {
                Ladders.update(context)
                val days = Patterns.lastDays(context, 8)
                val todayStats = days.lastOrNull()?.takeIf { it.day == LocalDate.now() }
                appendLine("patterns: ${Patterns.agentSummary(context, days) ?: "not enough data yet"}")
                appendLine("ladders: ${Ladders.agentSummary(context, todayStats) ?: "starting after the first full day"}")
                noticeNow(context, days, prevUnlock, now)?.let { appendLine("notice_now: $it") }
                Weekly.agentLine(context)?.let { appendLine("experiment: $it") }
            } catch (e: Exception) {
                appendLine("patterns: unavailable")
            }
            appendList("bypass_events_24h", db.events(now - 24 * 60 * 60_000L, 10).reversed().map { e ->
                val at = Instant.ofEpochMilli(e.time).atZone(zone).format(LOG_FMT)
                "$at — ${e.type}" + (e.detail?.let { " — $it" } ?: "")
            })
            Db.get(context).review(LocalDate.now().minusDays(1).toString())?.let { appendLine("yesterday_review: $it") }
            appendList("about_me", facts.map { it.text })
            appendList("recent_log", sessions.reversed().map { s ->
                val at = Instant.ofEpochMilli(s.time).atZone(zone).format(LOG_FMT)
                "$at — ${s.trigger} — ${s.category ?: "unknown"} — mood ${s.mood ?: "unknown"} — ${s.decision ?: "none"}"
            })
            appendList("your_recent_messages", messages.map { "\"${it.replace('\n', ' ')}\"" })
        }.trimEnd()
    }

    /**
     * The one pattern that matters most at this moment, picked by the app so the agent doesn't
     * have to find it among everything else: a ladder level-up, an unlock sooner than the gap
     * goal, one of the worst hours, or a burst of unlocks.
     */
    private fun noticeNow(context: Context, days: List<Patterns.Day>, prevUnlock: Long, now: Long): String? {
        Ladders.all(context).firstOrNull { it.news != null }?.let { s ->
            return "celebrate: ${s.kind.title.lowercase()} ${s.news}"
        }
        val gap = Ladders.state(context, Ladders.Kind.GAP)
        val sinceMin = if (prevUnlock > 0) ((now - prevUnlock) / 60_000).toInt() else -1
        val goal = gap.goal
        if (goal != null && sinceMin in 0 until goal) {
            return "this unlock came $sinceMin min after the last one; my goal is $goal min between unlocks"
        }
        val hour = LocalDateTime.now().hour
        val hourly = IntArray(24).also { h -> days.forEach { d -> d.hourly.forEachIndexed { i, c -> h[i] += c } } }
        val worst = hourly.withIndex().sortedByDescending { it.value }.take(2).filter { it.value > 0 }.map { it.index }
        if (hour in worst) {
            return "it's ${"%02d".format(hour)}:00–${"%02d".format((hour + 1) % 24)}:00, one of my worst hours this week"
        }
        val recent = Db.get(context).unlockTimes(now - 30 * 60_000L).size
        if (recent >= 5) return "this is unlock number $recent in the last 30 minutes"
        return null
    }

    /** What the last 10-minute window was for, how it ended, and which apps were used in it. */
    private fun StringBuilder.appendWindow(context: Context, zone: ZoneId) {
        val w = AllowWindow.lastSummary(context)
        if (w == null) {
            appendLine("last_window: none")
            appendLine("apps_used_in_window: none")
            return
        }
        val start = Instant.ofEpochMilli(w.startMs).atZone(zone).format(CLOCK_FMT)
        val end = Instant.ofEpochMilli(w.endMs).atZone(zone).format(CLOCK_FMT)
        val purpose = w.purpose?.let { "\"$it\"" } ?: "no purpose given"
        val how = w.switchedTo?.let { "ended early: switched to $it" } ?: "timer ran out"
        appendLine("last_window: for $purpose (${w.category ?: "unknown"}), ${w.minutes} min, $start–$end, $how")
        appendLine("apps_used_in_window: ${w.apps ?: "none recorded"}")
    }

    private fun StringBuilder.appendList(name: String, items: List<String>) {
        if (items.isEmpty()) {
            appendLine("$name: (empty)")
        } else {
            appendLine("$name:")
            items.forEach { appendLine("  - $it") }
        }
    }

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
    }

    private fun ago(ms: Long): String {
        val minutes = ms / 60_000
        return when {
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60}h ${minutes % 60}m ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }
}
