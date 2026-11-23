package com.unlockagent

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Today's API usage, recent events and the crash log, with a button to copy it all. */
class DiagnosticsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_me) // same simple scrolling list layout
        Ui.fitSystemBars(this, findViewById(R.id.root))
        findViewById<TextView>(R.id.list_title).setText(R.string.diagnostics_title)
        list = findViewById(R.id.facts_list)
        render()
    }

    private fun render() {
        list.removeAllViews()
        val report = buildReport()
        list.addView(Button(this).apply {
            setText(R.string.diagnostics_copy)
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Essence diagnostics", report))
                Toast.makeText(this@DiagnosticsActivity, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
        })
        list.addView(Button(this).apply {
            setText(R.string.diagnostics_clear_crashes)
            setOnClickListener {
                Diagnostics.clearCrashLog(this@DiagnosticsActivity)
                render()
            }
        })
        list.addView(TextView(this).apply {
            text = report
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, Ui.dp(this@DiagnosticsActivity, 12), 0, 0)
        })
    }

    private fun buildReport(): String {
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
        val zone = ZoneId.systemDefault()
        val u = Diagnostics.usageToday(this)
        val version = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        val events = Db.get(this).events(System.currentTimeMillis() - 7L * 24 * 60 * 60_000, 40)
        val crashes = Diagnostics.crashLog(this)
        return buildString {
            appendLine("Version $version")
            appendLine()
            appendLine("API today")
            appendLine("  requests: ${u.requests}, failed: ${u.failed}, rate-limited (429): ${u.rateLimited}")
            appendLine("  last model: ${u.lastModel ?: "-"}")
            appendLine("  last error: ${u.lastError ?: "-"}")
            appendLine()
            appendLine("Events (last 7 days)")
            if (events.isEmpty()) appendLine("  none")
            events.forEach { e ->
                val at = Instant.ofEpochMilli(e.time).atZone(zone).format(fmt)
                appendLine("  $at  ${e.type}${e.detail?.let { " — $it" } ?: ""}")
            }
            appendLine()
            appendLine("Crash log")
            appendLine(if (crashes.isEmpty()) "  none" else crashes)
        }.trimEnd()
    }
}
