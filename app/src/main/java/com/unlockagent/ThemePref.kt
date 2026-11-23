package com.unlockagent

import android.content.Context
import android.content.res.Configuration

/** Appearance: dark (default), light, or follow the phone's setting. */
object ThemePref {
    const val DARK = "dark"
    const val LIGHT = "light"
    const val SYSTEM = "system"
    private const val FILE = "appearance"
    private const val KEY = "mode"

    fun mode(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, DARK) ?: DARK

    fun setMode(context: Context, mode: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, mode).apply()
    }

    /** A context whose resources (colors, theme) use the chosen light/dark mode. */
    fun wrap(base: Context): Context {
        val night = when (mode(base)) {
            DARK -> Configuration.UI_MODE_NIGHT_YES
            LIGHT -> Configuration.UI_MODE_NIGHT_NO
            else -> return base
        }
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }

    fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}
