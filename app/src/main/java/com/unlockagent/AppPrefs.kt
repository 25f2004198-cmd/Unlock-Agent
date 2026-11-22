package com.unlockagent

import android.content.Context
import java.time.LocalDate

/** Small on-device store. Later steps will add the session log, budget, etc. */
object AppPrefs {
    private const val FILE = "unlock_agent"
    private const val KEY_DAY = "unlock_day"
    private const val KEY_COUNT = "unlocks_today"
    private const val KEY_LAST = "last_unlock_ms"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Records one unlock and returns today's total. */
    fun recordUnlock(context: Context): Int {
        val p = prefs(context)
        val today = LocalDate.now().toString()
        val count = if (p.getString(KEY_DAY, null) == today) p.getInt(KEY_COUNT, 0) + 1 else 1
        p.edit()
            .putString(KEY_DAY, today)
            .putInt(KEY_COUNT, count)
            .putLong(KEY_LAST, System.currentTimeMillis())
            .apply()
        return count
    }

    fun unlocksToday(context: Context): Int {
        val p = prefs(context)
        return if (p.getString(KEY_DAY, null) == LocalDate.now().toString()) p.getInt(KEY_COUNT, 0) else 0
    }
}
