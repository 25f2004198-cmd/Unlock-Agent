package com.unlockagent

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Insights: today vs your usual, ladders, the unlock heatmap, per-day charts, this week's
 * patterns, time sinks, decisions, and the weekly reflection with its experiment.
 */
class InsightsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var list: LinearLayout
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private class Data(
        val days: List<Patterns.Day>,        // last 7 days, today last
        val ladders: List<Ladders.State>,
        val decisions: Map<String, Int>,
        val bypasses: Int,
        val relapses: Int?,
        val honesty: Pair<Int, Int>?,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_me) // simple scrolling list layout
        Ui.fitSystemBars(this, findViewById(R.id.root))
        findViewById<TextView>(R.id.list_title).setText(R.string.insights_title)
        list = findViewById(R.id.facts_list)
        load()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun load() {
        list.removeAllViews()
        if (!ScreenTime.hasAccess(this)) {
            text(getString(R.string.insights_no_usage_access), muted = true)
            return
        }
        text(getString(R.string.insights_loading), muted = true)
        executor.execute {
            val data = runCatching {
                Ladders.update(this)
                val since = System.currentTimeMillis() - 7L * 24 * 60 * 60_000
                val db = Db.get(this)
                val bypassTypes = setOf(
                    Diagnostics.EV_STOPPED_BY_USER, Diagnostics.EV_LOCK_PERMISSION_OFF,
                    Diagnostics.EV_USAGE_ACCESS_OFF, Diagnostics.EV_ACCESSIBILITY_OFF,
                )
                Data(
                    days = Patterns.lastDays(this, 7),
                    ladders = Ladders.all(this),
                    decisions = db.decisionsSince(since).groupingBy { it }.eachCount(),
                    bypasses = db.events(since, 500).count { it.type in bypassTypes },
                    relapses = Patterns.relapses(this),
                    honesty = Patterns.windowHonesty(this),
                )
            }.getOrNull()
            Nudges.scheduleAll(this) // the hardest hour may have changed
            main.post { if (!isDestroyed) render(data) }
        }
    }

    private fun render(d: Data?) {
        list.removeAllViews()
        if (d == null || d.days.isEmpty()) {
            text(getString(R.string.insights_not_enough), muted = true)
            reflectionCard()
            return
        }
        val today = d.days.lastOrNull()?.takeIf { it.day == LocalDate.now() }
        val past = d.days.filter { it.day != LocalDate.now() }
        fun usual(f: (Patterns.Day) -> Int): Int? =
            past.map(f).filter { it >= 0 }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        // Today vs usual
        heading(getString(R.string.ins_today))
        if (today != null) {
            row(getString(R.string.ins_unlocks), "${today.unlocks}", usual { it.unlocks }?.toString())
            row(getString(R.string.ins_screen), dur(today.screenMin), usual { it.screenMin }?.let(::dur))
            row(getString(R.string.ins_gap), mins(today.medianGapMin), usual { it.medianGapMin }?.let(::mins))
            row(getString(R.string.ins_free), mins(today.longestFreeMin), usual { it.longestFreeMin }?.let(::mins))
            row(getString(R.string.ins_autopilot), "${today.autopilot}", usual { it.autopilot }?.toString())
        }

        // Ladders
        heading(getString(R.string.ins_ladders))
        val started = d.ladders.filter { it.level >= 0 }
        if (started.isEmpty()) text(getString(R.string.ins_ladders_soon), muted = true)
        started.forEach { s ->
            val goal = s.goal ?: return@forEach
            val now = today?.let { s.kind.value(it) }
            text("${s.kind.title} · ${getString(R.string.ins_level, s.level + 1, s.kind.levels.size)}")
            text(
                getString(R.string.ins_goal, Ladders.goalText(s.kind, goal)) +
                    (now?.let { " · " + getString(R.string.ins_today_value, mins(it)) } ?: "") +
                    " · " + (s.history.map { if (it == 'H') '✓' else '✗' }.joinToString(" ").ifEmpty { getString(R.string.ins_new_level) }) +
                    (s.news?.let { " · $it 🎉" } ?: ""),
                muted = true,
            )
        }

        // Heatmap
        heading(getString(R.string.ins_heatmap))
        list.addView(HeatmapView(this).apply {
            setData(d.days.map { it.day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) to it.hourly })
        })

        // Per-day charts
        val labels = d.days.map { it.day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
        heading(getString(R.string.insights_unlocks))
        list.addView(BarChartView(this).apply { setData(labels, d.days.map { it.unlocks.toFloat() }, d.days.map { "${it.unlocks}" }) })
        heading(getString(R.string.insights_screen_time))
        list.addView(BarChartView(this).apply { setData(labels, d.days.map { it.screenMin.toFloat() }, d.days.map { dur(it.screenMin) }) })

        // Patterns this week
        heading(getString(R.string.ins_patterns))
        val hourly = IntArray(24).also { h -> d.days.forEach { day -> day.hourly.forEachIndexed { i, c -> h[i] += c } } }
        hourly.withIndex().sortedByDescending { it.value }.take(3).filter { it.value > 0 }.takeIf { it.isNotEmpty() }?.let { w ->
            bullet(getString(R.string.ins_worst_hours, w.joinToString(", ") { "%02d:00".format(it.index) }))
        }
        d.days.sumOf { it.bursts }.takeIf { it > 0 }?.let { bullet(getString(R.string.ins_bursts, it)) }
        d.days.sumOf { it.autopilot }.takeIf { it > 0 }?.let { bullet(getString(R.string.ins_autopilot_week, it)) }
        sumMaps(d.days.map { it.firstApps }).maxByOrNull { it.value }?.let {
            bullet(getString(R.string.ins_first_app, DistractingApps.label(this, it.key), it.value))
        }
        sumMaps(d.days.map { it.slides }).entries.sortedByDescending { it.value }.take(2).forEach {
            bullet(getString(R.string.ins_slides, DistractingApps.label(this, it.key), it.value))
        }
        d.relapses?.takeIf { it > 0 }?.let { bullet(getString(R.string.ins_relapses, it)) }
        d.honesty?.let { (kept, total) -> bullet(getString(R.string.ins_honesty, kept, total)) }
        past.map { it.lastPickup }.filter { it >= 0 }.takeIf { it.isNotEmpty() }?.let { l ->
            bullet(getString(R.string.ins_last_pickup, Patterns.hm(l.average().roundToInt()), usual { it.nightMin } ?: 0))
        }
        past.map { it.firstPickup }.filter { it >= 0 }.takeIf { it.isNotEmpty() }?.let { f ->
            bullet(getString(R.string.ins_first_pickup, Patterns.hm(f.average().roundToInt())))
        }

        // Time sinks
        heading(getString(R.string.ins_time_sinks))
        sumMaps(d.days.map { it.appMin }).entries.sortedByDescending { it.value }.take(5).forEach {
            bullet("${DistractingApps.label(this, it.key)} — ${dur(it.value)}")
        }

        // Decisions
        heading(getString(R.string.insights_decisions))
        val held = d.decisions["not_now"] ?: 0
        val allowed = d.decisions["allow"] ?: 0
        text(getString(R.string.insights_decisions_text, held, allowed, d.decisions["open"] ?: 0, d.decisions["fail_open"] ?: 0))
        if (held + allowed > 0) text(getString(R.string.insights_held_share, held * 100 / (held + allowed)), muted = true)
        text(getString(R.string.insights_bypasses_text, d.bypasses), muted = true)

        reflectionCard()
    }

    // --- Weekly reflection and experiment ---

    private fun reflectionCard() {
        heading(getString(R.string.ins_reflection))
        val r = Weekly.reflection(this)
        if (r != null) {
            text(r.text)
            text(getString(R.string.ins_reflection_date, r.writtenOn.toString()), muted = true)
        } else {
            text(getString(R.string.ins_reflection_none), muted = true)
        }
        if (Weekly.due(this) && AppPrefs.apiKey(this) != null) {
            button(getString(R.string.ins_reflection_write)) { writeReflection(it) }
        }

        heading(getString(R.string.ins_experiment))
        val e = Weekly.experiment(this)
        if (e != null) {
            text("“${e.text}”")
            val now = Weekly.experimentResult(this, e)
            text(
                if (e.finished) getString(R.string.ins_exp_finished) else getString(R.string.ins_exp_day, e.day, Weekly.EXPERIMENT_DAYS),
                muted = true,
            )
            if (now != null && e.baseline.days > 0) {
                text(getString(R.string.ins_exp_compare, e.baseline.unlocks, now.unlocks, dur(e.baseline.screenMin), dur(now.screenMin)))
            }
            button(getString(if (e.finished) R.string.ins_exp_close else R.string.ins_exp_stop)) {
                Weekly.endExperiment(this)
                load()
            }
        } else if (r?.experiment != null) {
            text("“${r.experiment}”")
            button(getString(R.string.ins_exp_start)) {
                Weekly.startExperiment(this, r.experiment)
                load()
            }
        } else {
            text(getString(R.string.ins_exp_none), muted = true)
        }
    }

    private fun writeReflection(button: Button) {
        button.isEnabled = false
        button.setText(R.string.ins_reflection_writing)
        executor.execute {
            val result = runCatching { Weekly.write(this) }
            main.post {
                if (isDestroyed) return@post
                result.exceptionOrNull()?.let {
                    button.isEnabled = true
                    button.text = getString(R.string.ins_reflection_failed, it.message ?: "error")
                } ?: load()
            }
        }
    }

    // --- view helpers ---

    private fun sumMaps(maps: List<Map<String, Int>>): Map<String, Int> =
        HashMap<String, Int>().also { m -> maps.forEach { it.forEach { (k, v) -> m[k] = (m[k] ?: 0) + v } } }

    private fun dur(min: Int) = if (min < 0) "–" else if (min >= 60) "${min / 60}h ${min % 60}m" else "${min}m"
    private fun mins(min: Int) = if (min < 0) "–" else dur(min)

    private fun heading(t: String) = list.addView(TextView(this).apply {
        text = t
        textSize = 17f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.text))
        setPadding(0, Ui.dp(this@InsightsActivity, 22), 0, Ui.dp(this@InsightsActivity, 6))
    })

    private fun text(t: String, muted: Boolean = false) = list.addView(TextView(this).apply {
        text = t
        textSize = if (muted) 13f else 15f
        setLineSpacing(0f, 1.15f)
        setTextColor(getColor(if (muted) R.color.muted else R.color.text))
        setPadding(0, Ui.dp(this@InsightsActivity, 2), 0, Ui.dp(this@InsightsActivity, 2))
    })

    private fun bullet(t: String) = text("•  $t")

    /** "Label        today   (usual)" */
    private fun row(label: String, today: String, usual: String?) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply {
            text = today
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.text))
        })
        r.addView(TextView(this).apply {
            text = usual?.let { "  (" + getString(R.string.ins_usual, it) + ")" } ?: ""
            textSize = 13f
            setTextColor(getColor(R.color.muted))
        })
        r.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3))
        list.addView(r)
    }

    private fun button(t: String, onClick: (Button) -> Unit) {
        val b = Button(this)
        b.text = t
        b.setOnClickListener { onClick(b) }
        list.addView(b)
    }
}
