package com.unlockagent

import android.content.Context

/**
 * The agent's instructions (system prompt). Built into the app from
 * assets/agent_system_prompt.md, optionally replaced by an edited version.
 *
 * Edits made in the app take effect 24 hours after saving, so the rules can be changed on a
 * clear-headed day but not rewritten in a craving moment. Edits on GitHub arrive with a new build.
 */
object PromptStore {
    const val DELAY_MS = 24 * 60 * 60_000L
    private const val FILE = "agent_prompt"
    private const val KEY_ACTIVE = "active"            // edited text in use, or absent for built-in
    private const val KEY_ACTIVE_SINCE = "active_since"
    private const val KEY_PENDING = "pending"          // scheduled text, or RESET
    private const val KEY_PENDING_AT = "pending_at"
    private const val RESET = "\u0000reset-to-built-in"

    @Volatile private var builtIn: String? = null

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun builtIn(context: Context): String =
        builtIn ?: context.assets.open("agent_system_prompt.md").bufferedReader().use { it.readText() }
            .also { builtIn = it }

    /** The instructions to send now (applies a scheduled change once its 24 hours are up). */
    fun active(context: Context): String {
        applyIfDue(context)
        return p(context).getString(KEY_ACTIVE, null) ?: builtIn(context)
    }

    fun isEdited(context: Context): Boolean {
        applyIfDue(context)
        return p(context).contains(KEY_ACTIVE)
    }

    fun editedSince(context: Context): Long = p(context).getLong(KEY_ACTIVE_SINCE, 0L)

    /** Pending change: (text or null for "reset to built-in", time it applies), or null if none. */
    fun pending(context: Context): Pair<String?, Long>? {
        applyIfDue(context)
        val prefs = p(context)
        val text = prefs.getString(KEY_PENDING, null) ?: return null
        return Pair(if (text == RESET) null else text, prefs.getLong(KEY_PENDING_AT, 0L))
    }

    fun schedule(context: Context, text: String) {
        p(context).edit()
            .putString(KEY_PENDING, text)
            .putLong(KEY_PENDING_AT, System.currentTimeMillis() + DELAY_MS)
            .apply()
    }

    fun scheduleReset(context: Context) = schedule(context, RESET)

    fun cancelPending(context: Context) {
        p(context).edit().remove(KEY_PENDING).remove(KEY_PENDING_AT).apply()
    }

    private fun applyIfDue(context: Context) {
        val prefs = p(context)
        val text = prefs.getString(KEY_PENDING, null) ?: return
        if (System.currentTimeMillis() < prefs.getLong(KEY_PENDING_AT, Long.MAX_VALUE)) return
        val e = prefs.edit().remove(KEY_PENDING).remove(KEY_PENDING_AT)
        if (text == RESET) {
            e.remove(KEY_ACTIVE).remove(KEY_ACTIVE_SINCE)
        } else {
            e.putString(KEY_ACTIVE, text).putLong(KEY_ACTIVE_SINCE, System.currentTimeMillis())
        }
        e.apply()
    }
}
