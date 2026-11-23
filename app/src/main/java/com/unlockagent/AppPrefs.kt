package com.unlockagent

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

/**
 * Private on-device settings and daily counters.
 * Daily values (unlock count, target, budget, dopamine used) reset at midnight.
 */
object AppPrefs {
    private const val FILE = "unlock_agent"
    private const val KEY_API = "anthropic_api_key"
    private const val KEY_DAY = "day"
    private const val KEY_UNLOCKS = "unlocks_today"
    private const val KEY_LAST_UNLOCK = "last_unlock_ms"
    private const val KEY_PREV_UNLOCK = "prev_unlock_ms"
    private const val KEY_TARGET = "todays_target"
    private const val KEY_BUDGET = "dopamine_budget_min"
    private const val KEY_DOPAMINE_USED = "dopamine_used_min"

    private fun prefs(context: Context): SharedPreferences {
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val today = LocalDate.now().toString()
        val day = p.getString(KEY_DAY, null)
        if (day != today) {
            // Keep yesterday's check-in values for the history before they're cleared.
            if (day != null) {
                try {
                    Db.get(context).saveDaily(
                        day, p.getString(KEY_TARGET, null), p.getInt(KEY_BUDGET, -1).takeIf { it >= 0 },
                        p.getInt(KEY_DOPAMINE_USED, 0), p.getInt(KEY_UNLOCKS, 0),
                    )
                } catch (e: Exception) {
                    // history is best effort
                }
            }
            p.edit()
                .putString(KEY_DAY, today)
                .putInt(KEY_UNLOCKS, 0)
                .remove(KEY_TARGET)
                .remove(KEY_BUDGET)
                .putInt(KEY_DOPAMINE_USED, 0)
                .apply()
        }
        return p
    }

    // --- API key ---
    fun apiKey(context: Context): String? = prefs(context).getString(KEY_API, null)?.takeIf { it.isNotBlank() }

    fun setApiKey(context: Context, key: String?) {
        val e = prefs(context).edit()
        // Pasted keys often carry a stray space or line break; keys never contain whitespace.
        val clean = key?.filterNot { it.isWhitespace() }
        if (clean.isNullOrEmpty()) e.remove(KEY_API) else e.putString(KEY_API, clean)
        e.apply()
    }

    // --- Unlocks ---
    /** Records one unlock and returns today's total. */
    fun recordUnlock(context: Context): Int {
        val p = prefs(context)
        val count = p.getInt(KEY_UNLOCKS, 0) + 1
        p.edit()
            .putInt(KEY_UNLOCKS, count)
            .putLong(KEY_PREV_UNLOCK, p.getLong(KEY_LAST_UNLOCK, 0L))
            .putLong(KEY_LAST_UNLOCK, System.currentTimeMillis())
            .apply()
        return count
    }

    fun unlocksToday(context: Context): Int = prefs(context).getInt(KEY_UNLOCKS, 0)

    /** The unlock before this session: the previous one if this session came from an unlock. */
    fun previousUnlockMs(context: Context, fromUnlock: Boolean): Long =
        prefs(context).getLong(if (fromUnlock) KEY_PREV_UNLOCK else KEY_LAST_UNLOCK, 0L)

    // --- Daily check-in values ---
    fun target(context: Context): String? = prefs(context).getString(KEY_TARGET, null)

    fun setTarget(context: Context, target: String) {
        prefs(context).edit().putString(KEY_TARGET, target).apply()
    }

    /** Today's dopamine budget in minutes, or null when not set. */
    fun budgetMinutes(context: Context): Int? =
        prefs(context).getInt(KEY_BUDGET, -1).takeIf { it >= 0 }

    fun setBudgetMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_BUDGET, minutes).apply()
    }

    fun dopamineUsedMinutes(context: Context): Int = prefs(context).getInt(KEY_DOPAMINE_USED, 0)

    fun addDopamineMinutes(context: Context, minutes: Int) {
        val p = prefs(context)
        p.edit().putInt(KEY_DOPAMINE_USED, p.getInt(KEY_DOPAMINE_USED, 0) + minutes).apply()
    }

    /** The check-in counts as done once today's target is saved. */
    fun checkinDone(context: Context): Boolean = target(context) != null
}
