package com.unlockagent

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The weekly reflection (written by the agent from summary numbers only, never raw logs or
 * chats) and experiments: one small change tried for 7 days, measured against the week before.
 */
object Weekly {
    private const val FILE = "weekly"
    const val EXPERIMENT_DAYS = 7

    data class Reflection(val text: String, val experiment: String?, val writtenOn: LocalDate)

    data class Experiment(val text: String, val start: LocalDate, val baseline: Averages) {
        val day: Int get() = (LocalDate.now().toEpochDay() - start.toEpochDay()).toInt() + 1
        val finished: Boolean get() = day > EXPERIMENT_DAYS
    }

    /** Averages over a set of days. */
    data class Averages(val unlocks: Int, val screenMin: Int, val gapMin: Int, val nightMin: Int, val days: Int) {
        fun toJson() = JSONObject().put("unlocks", unlocks).put("screen", screenMin).put("gap", gapMin)
            .put("night", nightMin).put("days", days).toString()

        companion object {
            fun fromJson(s: String) = JSONObject(s).let {
                Averages(it.getInt("unlocks"), it.getInt("screen"), it.getInt("gap"), it.getInt("night"), it.getInt("days"))
            }

            fun of(days: List<Patterns.Day>): Averages? {
                if (days.isEmpty()) return null
                fun avg(f: (Patterns.Day) -> Int) = days.map(f).filter { it >= 0 }.ifEmpty { listOf(0) }.average().roundToInt()
                return Averages(avg { it.unlocks }, avg { it.screenMin }, avg { it.medianGapMin }, avg { it.nightMin }, days.size)
            }
        }
    }

    private fun p(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun reflection(context: Context): Reflection? {
        val prefs = p(context)
        val text = prefs.getString("text", null) ?: return null
        return Reflection(text, prefs.getString("experiment", null), LocalDate.parse(prefs.getString("written_on", LocalDate.now().toString())))
    }

    /** A reflection is due when there's none, or the last is a week old. */
    fun due(context: Context): Boolean {
        val r = reflection(context) ?: return true
        return !r.writtenOn.isAfter(LocalDate.now().minusDays(7))
    }

    fun experiment(context: Context): Experiment? {
        val prefs = p(context)
        val text = prefs.getString("exp_text", null) ?: return null
        return Experiment(
            text, LocalDate.parse(prefs.getString("exp_start", null)),
            Averages.fromJson(prefs.getString("exp_baseline", null) ?: return null),
        )
    }

    /** Starts the suggested experiment, with the last 7 finished days as the "before". */
    fun startExperiment(context: Context, text: String) {
        val before = Averages.of(completeDays(context, 7)) ?: Averages(0, 0, 0, 0, 0)
        p(context).edit().putString("exp_text", text).putString("exp_start", LocalDate.now().toString())
            .putString("exp_baseline", before.toJson()).apply()
    }

    fun endExperiment(context: Context) {
        p(context).edit().remove("exp_text").remove("exp_start").remove("exp_baseline").apply()
    }

    /** The experiment's days so far, as averages (null before the first finished day). */
    fun experimentResult(context: Context, e: Experiment): Averages? =
        Averages.of(completeDays(context, 14).filter { !it.day.isBefore(e.start) })

    fun completeDays(context: Context, n: Int): List<Patterns.Day> =
        Patterns.lastDays(context, n + 1).filter { it.complete }.takeLast(n)

    /** For the agent's CONTEXT, e.g. "\"Instagram notifications off\" (day 3 of 7)". */
    fun agentLine(context: Context): String? {
        val e = experiment(context) ?: return null
        return if (e.finished) "\"${e.text}\" (finished; results in Insights)" else "\"${e.text}\" (day ${e.day} of $EXPERIMENT_DAYS)"
    }

    /** Writes this week's reflection with the agent. Blocking: call off the main thread. */
    fun write(context: Context): Reflection {
        val key = AppPrefs.apiKey(context) ?: throw ApiException(context.getString(R.string.err_no_key))
        val week = completeDays(context, 7)
        val before = Patterns.lastDays(context, 15).filter { it.complete }.dropLast(7).takeLast(7)
        val stats = buildString {
            appendLine("WEEKLY_REVIEW (summary numbers for the last ${week.size} finished days)")
            Averages.of(week)?.let { appendLine("per day: ${it.unlocks} unlocks, ${it.screenMin}m screen time, typical gap ${it.gapMin}m, ${it.nightMin}m after bedtime") }
            Averages.of(before)?.let { appendLine("week before: ${it.unlocks} unlocks, ${it.screenMin}m screen time, typical gap ${it.gapMin}m, ${it.nightMin}m after bedtime") }
            Patterns.agentSummary(context, week)?.let { appendLine("patterns: $it") }
            Ladders.agentSummary(context, null)?.let { appendLine("ladders: $it") }
            val decisions = Db.get(context).decisionsSince(System.currentTimeMillis() - 7L * 24 * 60 * 60_000).groupingBy { it }.eachCount()
            appendLine("decisions: held the line ${decisions["not_now"] ?: 0}, allowed ${decisions["allow"] ?: 0}, opened ${decisions["open"] ?: 0}")
            experiment(context)?.let { e ->
                val now = experimentResult(context, e)
                appendLine("experiment: \"${e.text}\" day ${minOf(e.day, EXPERIMENT_DAYS)} of $EXPERIMENT_DAYS; before ${e.baseline.unlocks} unlocks / ${e.baseline.screenMin}m" +
                    (now?.let { "; during ${it.unlocks} unlocks / ${it.screenMin}m" } ?: ""))
            }
            appendLine()
            appendLine(
                "Write my weekly reflection in your own voice: at most 90 words, honest and warm, specific to these numbers — " +
                    "one thing that went well, one pattern to watch. Then on its own line write \"EXPERIMENT:\" followed by one small, " +
                    "concrete experiment for next week (one sentence) aimed at my biggest pattern. This is not an unlock session: no decision tag."
            )
        }
        val reply = Agent.send(context, key, PromptStore.active(context), listOf(ChatMessage("user", stats))).text
        val clean = reply.replace(Regex("""\[\[.*?]]""", RegexOption.DOT_MATCHES_ALL), "").trim()
        val text = clean.substringBefore("EXPERIMENT:").trim()
        val experiment = clean.substringAfter("EXPERIMENT:", "").trim().ifEmpty { null }
        p(context).edit().putString("text", text).putString("experiment", experiment)
            .putString("written_on", LocalDate.now().toString()).apply()
        return Reflection(text, experiment, LocalDate.now())
    }
}
