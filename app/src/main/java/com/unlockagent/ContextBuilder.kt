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
            appendList("bypass_events_24h", db.events(now - 24 * 60 * 60_000L, 10).reversed().map { e ->
                val at = Instant.ofEpochMilli(e.time).atZone(zone).format(LOG_FMT)
                "$at — ${e.type}" + (e.detail?.let { " — $it" } ?: "")
            })
            appendList("about_me", facts.map { it.text })
            appendList("recent_log", sessions.reversed().map { s ->
                val at = Instant.ofEpochMilli(s.time).atZone(zone).format(LOG_FMT)
                "$at — ${s.trigger} — ${s.category ?: "unknown"} — mood ${s.mood ?: "unknown"} — ${s.decision ?: "none"}"
            })
            appendList("your_recent_messages", messages.map { "\"${it.replace('\n', ' ')}\"" })
        }.trimEnd()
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
