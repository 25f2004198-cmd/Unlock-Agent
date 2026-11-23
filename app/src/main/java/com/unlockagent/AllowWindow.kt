package com.unlockagent

import android.content.Context

/**
 * The window (10 minutes unless the agent picks another length) granted with `allow`, and a summary of the last one
 * (what it was for, which apps were used, how it ended) for the next CONTEXT.
 */
object AllowWindow {
    const val DEFAULT_MINUTES = 10
    /** Hard cap: 99% of things fit in 10 minutes; if not, ask again when the window ends. */
    const val MAX_MINUTES = 10
    private const val FILE = "allow_window"

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun start(context: Context, purpose: String?, category: String?, dopamine: Boolean, minutes: Int) {
        val now = System.currentTimeMillis()
        p(context).edit()
            .putBoolean("running", true)
            .putLong("start", now)
            .putLong("until", now + minutes * 60_000L)
            .putInt("minutes", minutes)
            .putString("purpose", purpose)
            .putString("category", category)
            .putBoolean("dopamine", dopamine)
            .putBoolean("pending_timer_ended", false)
            .apply()
    }

    fun isRunning(context: Context): Boolean = p(context).getBoolean("running", false)

    fun untilMs(context: Context): Long = p(context).getLong("until", 0L)

    fun remainingMs(context: Context): Long = untilMs(context) - System.currentTimeMillis()

    fun purpose(context: Context): String? = p(context).getString("purpose", null)

    /** Dopamine windows are for scrolling, so distracting apps don't end them early. */
    fun isDopamine(context: Context): Boolean = p(context).getBoolean("dopamine", false)

    /** Ends the running window and keeps its summary for the next CONTEXT. */
    fun finish(context: Context, appsUsed: String, switchedTo: String?) {
        val prefs = p(context)
        if (!prefs.getBoolean("running", false)) return
        try {
            Db.get(context).addWindow(
                prefs.getLong("start", 0L), System.currentTimeMillis(), prefs.getInt("minutes", DEFAULT_MINUTES),
                prefs.getString("purpose", null), prefs.getString("category", null), prefs.getBoolean("dopamine", false),
                appsUsed, switchedTo,
            )
        } catch (e: Exception) {
            // history is best effort
        }
        prefs.edit()
            .putBoolean("running", false)
            .putString("last_purpose", prefs.getString("purpose", null))
            .putString("last_category", prefs.getString("category", null))
            .putInt("last_minutes", prefs.getInt("minutes", DEFAULT_MINUTES))
            .putLong("last_start", prefs.getLong("start", 0L))
            .putLong("last_end", System.currentTimeMillis())
            .putString("last_apps", appsUsed)
            .putString("last_switched_to", switchedTo)
            .apply()
    }

    /** Clears a window without asking again (e.g. the agent said `open`). */
    fun cancel(context: Context) {
        p(context).edit().putBoolean("running", false).putBoolean("pending_timer_ended", false).apply()
    }

    /** The window ran out while the screen was off: ask "did you get it done?" at the next unlock. */
    fun setPendingTimerEnded(context: Context, pending: Boolean) {
        p(context).edit().putBoolean("pending_timer_ended", pending).apply()
    }

    fun takePendingTimerEnded(context: Context): Boolean {
        val pending = p(context).getBoolean("pending_timer_ended", false)
        if (pending) setPendingTimerEnded(context, false)
        return pending
    }

    data class Summary(
        val purpose: String?,
        val category: String?,
        val minutes: Int,
        val startMs: Long,
        val endMs: Long,
        val apps: String?,
        val switchedTo: String?,
    )

    fun lastSummary(context: Context): Summary? {
        val prefs = p(context)
        val end = prefs.getLong("last_end", 0L)
        if (end == 0L) return null
        return Summary(
            purpose = prefs.getString("last_purpose", null),
            category = prefs.getString("last_category", null),
            minutes = prefs.getInt("last_minutes", DEFAULT_MINUTES),
            startMs = prefs.getLong("last_start", 0L),
            endMs = end,
            apps = prefs.getString("last_apps", null),
            switchedTo = prefs.getString("last_switched_to", null),
        )
    }
}
