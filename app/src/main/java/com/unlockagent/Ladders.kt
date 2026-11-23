package com.unlockagent

import android.content.Context
import java.time.LocalDate

/**
 * Ladders: gradual goals that move automatically.
 * Each starts just above your current baseline, moves up a level after the goal is hit on 3 of
 * the last 5 finished days, and steps back a level after 3 missed days in a row (no shame).
 */
object Ladders {
    private const val FILE = "ladders"

    enum class Kind(
        val key: String,
        val title: String,
        val levels: List<Int>,      // goals in minutes, easiest first
        val higherIsBetter: Boolean,
    ) {
        GAP("gap", "Time between unlocks", listOf(5, 10, 15, 20, 30, 45, 60, 90, 120), true),
        SCREEN("screen", "Daily screen time", listOf(480, 420, 360, 300, 270, 240, 210, 180, 150, 120, 90, 60), false),
        NIGHT("night", "Screen time after bedtime", listOf(60, 45, 30, 20, 10, 5, 0), false),
        FREE("free", "Longest phone-free stretch", listOf(20, 30, 45, 60, 90, 120, 180), true);

        /** The day's value for this ladder, or null when there's no data. */
        fun value(d: Patterns.Day): Int? = when (this) {
            GAP -> d.medianGapMin.takeIf { it >= 0 }
            SCREEN -> d.screenMin.takeIf { d.unlocks > 0 }
            NIGHT -> d.nightMin.takeIf { d.unlocks > 0 }
            FREE -> d.longestFreeMin.takeIf { it >= 0 }
        }

        fun hit(value: Int, goal: Int) = if (higherIsBetter) value >= goal else value <= goal
    }

    data class State(
        val kind: Ladders.Kind,
        val level: Int,             // index into kind.levels, -1 = not started (not enough data)
        val history: String,        // recent finished days, oldest first: H = goal hit, M = missed
        val news: String?,          // e.g. "moved up to 15m" (shown for 2 days)
    ) {
        val goal: Int? get() = kind.levels.getOrNull(level)
        val atTop: Boolean get() = level == kind.levels.lastIndex
    }

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun state(context: Context, kind: Kind): State {
        val prefs = p(context)
        val newsDay = prefs.getString("${kind.key}_news_day", null)
        val news = prefs.getString("${kind.key}_news", null)
            ?.takeIf { newsDay != null && !LocalDate.parse(newsDay).isBefore(LocalDate.now().minusDays(1)) }
        return State(kind, prefs.getInt("${kind.key}_level", -1), prefs.getString("${kind.key}_history", "") ?: "", news)
    }

    fun all(context: Context): List<State> = Kind.values().map { state(context, it) }

    /** Scores every finished day since the last update and moves the ladders. Call off the main thread. */
    fun update(context: Context) {
        val prefs = p(context)
        val yesterday = LocalDate.now().minusDays(1)
        val last = prefs.getString("evaluated_until", null)?.let(LocalDate::parse)
        var day = last?.plusDays(1) ?: yesterday.minusDays(6)
        if (day.isBefore(yesterday.minusDays(9))) day = yesterday.minusDays(9) // events only go back ~10 days
        while (!day.isAfter(yesterday)) {
            val stats = Patterns.day(context, day)
            if (stats != null && !stats.complete) break // its night isn't over yet: score it later
            if (stats != null) Kind.values().forEach { score(context, it, stats) }
            prefs.edit().putString("evaluated_until", day.toString()).apply()
            day = day.plusDays(1)
        }
    }

    private fun score(context: Context, kind: Kind, d: Patterns.Day) {
        val value = kind.value(d) ?: return
        val prefs = p(context)
        val k = kind.key
        var level = prefs.getInt("${k}_level", -1)
        if (level < 0) {
            // First day with data: start one step better than where you are.
            level = if (kind.higherIsBetter) {
                kind.levels.indexOfFirst { it > value }.let { if (it < 0) kind.levels.lastIndex else it }
            } else {
                kind.levels.indexOfFirst { it < value }.let { if (it < 0) kind.levels.lastIndex else it }
            }
            prefs.edit().putInt("${k}_level", level).putString("${k}_history", "").apply()
            return
        }
        val goal = kind.levels[level]
        var history = ((prefs.getString("${k}_history", "") ?: "") + if (kind.hit(value, goal)) "H" else "M").takeLast(5)
        var news: String? = null
        if (history.count { it == 'H' } >= 3 && level < kind.levels.lastIndex) {
            level++
            news = "moved up to ${goalText(kind, kind.levels[level])}"
            history = ""
        } else if (history.length >= 3 && history.takeLast(3) == "MMM" && level > 0) {
            level--
            news = "stepped back to ${goalText(kind, kind.levels[level])}"
            history = ""
        }
        val e = prefs.edit().putInt("${k}_level", level).putString("${k}_history", history)
        if (news != null) e.putString("${k}_news", news).putString("${k}_news_day", d.day.plusDays(1).toString())
        e.apply()
    }

    fun goalText(kind: Kind, goal: Int): String {
        val v = if (goal >= 60 && goal % 60 == 0) "${goal / 60}h" else if (goal >= 60) "${goal / 60}h ${goal % 60}m" else "${goal}m"
        return when (kind) {
            Kind.GAP -> "$v between unlocks"
            Kind.SCREEN -> "under $v of screen time"
            Kind.NIGHT -> if (goal == 0) "no phone after bedtime" else "under $v after bedtime"
            Kind.FREE -> "a $v phone-free stretch"
        }
    }

    /** One line for the agent, e.g. "time between unlocks: goal 10m (level 2/9, today 6m, recent ✓✗✓)". */
    fun agentSummary(context: Context, today: Patterns.Day?): String? {
        val lines = all(context).filter { it.level >= 0 }.map { s ->
            val goal = s.goal ?: return@map null
            val now = today?.let { s.kind.value(it) }?.let { " · today so far ${it}m" } ?: ""
            val recent = s.history.map { if (it == 'H') '✓' else '✗' }.joinToString("").ifEmpty { "new level" }
            "${s.kind.title.lowercase()}: goal ${goalText(s.kind, goal)} (level ${s.level + 1}/${s.kind.levels.size}$now; recent days $recent)" +
                (s.news?.let { " — $it!" } ?: "")
        }.filterNotNull()
        return lines.joinToString(" | ").ifEmpty { null }
    }
}
