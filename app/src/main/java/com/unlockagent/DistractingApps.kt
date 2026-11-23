package com.unlockagent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Apps that end a task window early when opened. Editable in Settings. */
object DistractingApps {
    private const val FILE = "distracting_apps"
    private const val KEY = "packages"

    val DEFAULTS = setOf(
        "com.instagram.android",            // Instagram
        "com.google.android.youtube",       // YouTube
        "com.facebook.katana",              // Facebook
        "com.snapchat.android",             // Snapchat
        "com.twitter.android",              // X / Twitter
        "com.reddit.frontpage",             // Reddit
        "com.zhiliaoapp.musically",         // TikTok
        "com.netflix.mediaclient",          // Netflix
        "com.amazon.avod.thirdpartyclient", // Prime Video
        "in.startv.hotstar",                // JioHotstar
        "in.mohalla.sharechat",             // ShareChat
        "in.mohalla.video",                 // Moj
        "com.eterno.shortvideos",           // Josh
        "com.pinterest",                    // Pinterest
        "tv.twitch.android.app",            // Twitch
    )

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun selected(context: Context): Set<String> = p(context).getStringSet(KEY, null) ?: DEFAULTS

    fun setSelected(context: Context, packages: Set<String>) {
        p(context).edit().putStringSet(KEY, HashSet(packages)).apply()
    }

    fun isDistracting(context: Context, pkg: String): Boolean = pkg in selected(context)

    data class App(val pkg: String, val label: String)

    /** Apps with a launcher icon, sorted by name. */
    fun launchableApps(context: Context): List<App> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .filter { it != context.packageName }
            .distinct()
            .map { App(it, label(context, it)) }
            .sortedBy { it.label.lowercase() }
    }

    fun label(context: Context, pkg: String): String =
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        }
}
