package com.unlockagent

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.Executors

/** This week: unlocks and screen time per day, decisions, worst hours and bypasses. */
class InsightsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var list: LinearLayout
    private val executor = Executors.newSingleThreadExecutor()

    private class Week(
        val days: List<LocalDate>,
        val unlocks: List<Int>,
        val screenMs: List<Long?>,
        val decisions: Map<String, Int>,
        val worstHours: List<Pair<Int, Int>>,
        val bypasses: Int,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_me) // same simple scrolling list layout
        Ui.fitSystemBars(this, findViewById(R.id.root))
        findViewById<TextView>(R.id.list_title).setText(R.string.insights_title)
        list = findViewById(R.id.facts_list)
        addText(getString(R.string.insights_loading), muted = true)
        executor.execute {
            val week = load()
            Handler(Looper.getMainLooper()).post { if (!isDestroyed) render(week) }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun load(): Week {
        val zone = ZoneId.systemDefault()
        val days = (6 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        val since = days.first().atStartOfDay(zone).toInstant().toEpochMilli()
        val db = Db.get(this)
        val unlockTimes = db.unlockTimes(since).map { Instant.ofEpochMilli(it).atZone(zone) }
        val unlocks = days.map { d -> unlockTimes.count { it.toLocalDate() == d } }
        val screen = days.map { ScreenTime.dayMs(this, it) }
        val decisions = db.decisionsSince(since).groupingBy { it }.eachCount()
        val worst = unlockTimes.groupingBy { it.hour }.eachCount().entries
            .sortedByDescending { it.value }.take(3).map { it.key to it.value }
        val bypassTypes = setOf(
            Diagnostics.EV_STOPPED_BY_USER, Diagnostics.EV_LOCK_PERMISSION_OFF, Diagnostics.EV_USAGE_ACCESS_OFF,
        )
        val bypasses = db.events(since, 500).count { it.type in bypassTypes }
        return Week(days, unlocks, screen, decisions, worst, bypasses)
    }

    private fun render(w: Week) {
        list.removeAllViews()
        val labels = w.days.map { it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }

        addHeading(getString(R.string.insights_unlocks))
        list.addView(BarChartView(this).apply {
            setData(labels, w.unlocks.map { it.toFloat() }, w.unlocks.map { it.toString() })
        })

        addHeading(getString(R.string.insights_screen_time))
        if (w.screenMs.all { it == null }) {
            addText(getString(R.string.insights_no_usage_access), muted = true)
        } else {
            list.addView(BarChartView(this).apply {
                setData(
                    labels,
                    w.screenMs.map { (it ?: 0L) / 60_000f },
                    w.screenMs.map { it?.let { ms -> Diagnostics.duration(ms) } ?: "-" },
                )
            })
        }

        addHeading(getString(R.string.insights_decisions))
        val held = w.decisions["not_now"] ?: 0
        val allowed = w.decisions["allow"] ?: 0
        val opened = w.decisions["open"] ?: 0
        val failOpen = w.decisions["fail_open"] ?: 0
        addText(getString(R.string.insights_decisions_text, held, allowed, opened, failOpen))
        val total = held + allowed
        if (total > 0) addText(getString(R.string.insights_held_share, held * 100 / total), muted = true)

        addHeading(getString(R.string.insights_worst_hours))
        if (w.worstHours.isEmpty()) {
            addText(getString(R.string.insights_not_enough), muted = true)
        } else {
            w.worstHours.forEach { (hour, count) ->
                addText(getString(R.string.insights_hour, String.format(Locale.US, "%02d:00–%02d:00", hour, (hour + 1) % 24), count))
            }
        }

        addHeading(getString(R.string.insights_bypasses))
        addText(getString(R.string.insights_bypasses_text, w.bypasses))
        addText(getString(R.string.insights_note), muted = true)
    }

    private fun addHeading(text: String) {
        list.addView(TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setPadding(0, Ui.dp(this@InsightsActivity, 20), 0, Ui.dp(this@InsightsActivity, 6))
        })
    }

    private fun addText(text: String, muted: Boolean = false) {
        list.addView(TextView(this).apply {
            this.text = text
            textSize = if (muted) 13f else 15f
            setTextColor(getColor(if (muted) R.color.muted else R.color.text))
        })
    }
}
