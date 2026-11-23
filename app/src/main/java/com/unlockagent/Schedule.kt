package com.unlockagent

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * Bedtime (the agent's "night") and focus hours (study time, when the agent is firmer).
 * Changes take effect from tomorrow, so the rules can't be loosened in a weak moment.
 * Times are minutes after midnight; -1 means off.
 */
object Schedule {
    private const val FILE = "schedule"
    const val OFF = -1
    private val DEFAULTS = mapOf("night_start" to 23 * 60, "night_end" to 6 * 60, "focus_start" to OFF, "focus_end" to OFF)

    data class Hours(val nightStart: Int, val nightEnd: Int, val focusStart: Int, val focusEnd: Int)

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The schedule in effect today. */
    fun current(context: Context): Hours {
        applyIfDue(context)
        val prefs = p(context)
        fun get(k: String) = prefs.getInt(k, DEFAULTS.getValue(k))
        return Hours(get("night_start"), get("night_end"), get("focus_start"), get("focus_end"))
    }

    /** A change waiting for tomorrow, if any. */
    fun pending(context: Context): Hours? {
        applyIfDue(context)
        val prefs = p(context)
        if (!prefs.contains("pending_from")) return null
        return Hours(
            prefs.getInt("p_night_start", OFF), prefs.getInt("p_night_end", OFF),
            prefs.getInt("p_focus_start", OFF), prefs.getInt("p_focus_end", OFF),
        )
    }

    /** Schedules [hours] to take effect from tomorrow. */
    fun scheduleChange(context: Context, hours: Hours) {
        p(context).edit()
            .putInt("p_night_start", hours.nightStart).putInt("p_night_end", hours.nightEnd)
            .putInt("p_focus_start", hours.focusStart).putInt("p_focus_end", hours.focusEnd)
            .putString("pending_from", LocalDate.now().plusDays(1).toString())
            .apply()
    }

    fun cancelPending(context: Context) {
        p(context).edit().remove("pending_from").apply()
    }

    private fun applyIfDue(context: Context) {
        val prefs = p(context)
        val from = prefs.getString("pending_from", null) ?: return
        if (LocalDate.now().isBefore(LocalDate.parse(from))) return
        prefs.edit()
            .putInt("night_start", prefs.getInt("p_night_start", 23 * 60))
            .putInt("night_end", prefs.getInt("p_night_end", 6 * 60))
            .putInt("focus_start", prefs.getInt("p_focus_start", OFF))
            .putInt("focus_end", prefs.getInt("p_focus_end", OFF))
            .remove("pending_from")
            .apply()
    }

    fun isNight(context: Context, now: LocalTime = LocalTime.now()): Boolean {
        val h = current(context)
        return inRange(now, h.nightStart, h.nightEnd)
    }

    fun isFocus(context: Context, now: LocalTime = LocalTime.now()): Boolean {
        val h = current(context)
        return h.focusStart != OFF && h.focusEnd != OFF && inRange(now, h.focusStart, h.focusEnd)
    }

    /** True if [now] is within start..end; handles ranges that cross midnight. */
    private fun inRange(now: LocalTime, start: Int, end: Int): Boolean {
        if (start == OFF || end == OFF || start == end) return false
        val m = now.hour * 60 + now.minute
        return if (start < end) m in start until end else m >= start || m < end
    }

    fun format(minutes: Int): String =
        if (minutes == OFF) "off" else String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60)
}
