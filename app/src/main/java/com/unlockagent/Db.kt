package com.unlockagent

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class SessionRow(
    val id: Long,
    val time: Long,
    val trigger: String,
    val category: String?,
    val mood: String?,
    val decision: String?,
)

data class Fact(val id: Long, val text: String)

data class EventRow(val time: Long, val type: String, val detail: String?)

/** Local SQLite log: sessions, the agent's recent messages, remembered facts, and events. */
class Db private constructor(context: Context) :
    SQLiteOpenHelper(context, "unlock_agent.db", null, 5) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, " +
                "trigger_type TEXT NOT NULL, category TEXT, mood TEXT, decision TEXT)"
        )
        db.execSQL("CREATE TABLE agent_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, text TEXT NOT NULL)")
        db.execSQL("CREATE TABLE facts (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, text TEXT NOT NULL)")
        createEvents(db)
        createUnlocks(db)
        createHistory(db)
        createReviews(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createEvents(db)
        if (oldVersion < 3) createUnlocks(db)
        if (oldVersion < 4) createHistory(db)
        if (oldVersion < 5) createReviews(db)
    }

    /** Evening reviews: what went well, what pulled me. */
    private fun createReviews(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE reviews (id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL, text TEXT NOT NULL)")
    }

    fun addReview(day: String, text: String) {
        writableDatabase.insert("reviews", null, ContentValues().apply { put("day", day); put("text", text) })
    }

    fun review(day: String): String? =
        readableDatabase.rawQuery("SELECT text FROM reviews WHERE day = ? ORDER BY id DESC LIMIT 1", arrayOf(day)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** Long-term history: allow windows, a daily snapshot of the check-in values, and cached day stats. */
    private fun createHistory(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE windows (id INTEGER PRIMARY KEY AUTOINCREMENT, start INTEGER NOT NULL, end_time INTEGER NOT NULL, " +
                "minutes INTEGER, purpose TEXT, category TEXT, dopamine INTEGER, apps TEXT, switched_to TEXT)"
        )
        db.execSQL("CREATE TABLE daily (day TEXT PRIMARY KEY, target TEXT, budget INTEGER, dopamine_used INTEGER, unlocks INTEGER)")
        db.execSQL("CREATE TABLE day_stats (day TEXT PRIMARY KEY, json TEXT NOT NULL)")
    }

    // --- History ---
    fun addWindow(start: Long, end: Long, minutes: Int, purpose: String?, category: String?, dopamine: Boolean, apps: String, switchedTo: String?) {
        val v = ContentValues().apply {
            put("start", start); put("end_time", end); put("minutes", minutes); put("purpose", purpose)
            put("category", category); put("dopamine", if (dopamine) 1 else 0); put("apps", apps); put("switched_to", switchedTo)
        }
        writableDatabase.insert("windows", null, v)
    }

    data class WindowRow(val start: Long, val purpose: String?, val dopamine: Boolean, val switchedTo: String?)

    fun windowsSince(sinceMs: Long): List<WindowRow> {
        val out = mutableListOf<WindowRow>()
        readableDatabase.rawQuery(
            "SELECT start, purpose, dopamine, switched_to FROM windows WHERE start >= ? ORDER BY start", arrayOf(sinceMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += WindowRow(c.getLong(0), if (c.isNull(1)) null else c.getString(1), c.getInt(2) == 1, if (c.isNull(3)) null else c.getString(3))
            }
        }
        return out
    }

    fun saveDaily(day: String, target: String?, budget: Int?, dopamineUsed: Int, unlocks: Int) {
        val v = ContentValues().apply {
            put("day", day); put("target", target); if (budget != null) put("budget", budget) else putNull("budget")
            put("dopamine_used", dopamineUsed); put("unlocks", unlocks)
        }
        writableDatabase.insertWithOnConflict("daily", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    data class DailyRow(val day: String, val target: String?, val budget: Int?, val dopamineUsed: Int)

    fun dailySince(day: String): List<DailyRow> {
        val out = mutableListOf<DailyRow>()
        readableDatabase.rawQuery("SELECT day, target, budget, dopamine_used FROM daily WHERE day >= ? ORDER BY day", arrayOf(day)).use { c ->
            while (c.moveToNext()) {
                out += DailyRow(c.getString(0), if (c.isNull(1)) null else c.getString(1), if (c.isNull(2)) null else c.getInt(2), c.getInt(3))
            }
        }
        return out
    }

    fun cachedDayStats(day: String): String? =
        readableDatabase.rawQuery("SELECT json FROM day_stats WHERE day = ?", arrayOf(day)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun cacheDayStats(day: String, json: String) {
        val v = ContentValues().apply { put("day", day); put("json", json) }
        writableDatabase.insertWithOnConflict("day_stats", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Sessions (time, decision) since [sinceMs], oldest first. */
    fun decisionTimes(sinceMs: Long): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        readableDatabase.rawQuery(
            "SELECT time, decision FROM sessions WHERE time >= ? AND decision IS NOT NULL ORDER BY time", arrayOf(sinceMs.toString())
        ).use { c -> while (c.moveToNext()) out += c.getLong(0) to c.getString(1) }
        return out
    }

    /** One row per unlock, for the weekly view. */
    private fun createUnlocks(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE unlocks (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL)")
    }

    fun addUnlock() {
        writableDatabase.insert("unlocks", null, ContentValues().apply { put("time", System.currentTimeMillis()) })
    }

    fun unlockTimes(sinceMs: Long): List<Long> {
        val out = mutableListOf<Long>()
        readableDatabase.rawQuery("SELECT time FROM unlocks WHERE time >= ? ORDER BY time", arrayOf(sinceMs.toString()))
            .use { c -> while (c.moveToNext()) out += c.getLong(0) }
        return out
    }

    /** Decisions of sessions since [sinceMs] (null decision skipped). */
    fun decisionsSince(sinceMs: Long): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT decision FROM sessions WHERE time >= ? AND decision IS NOT NULL", arrayOf(sinceMs.toString())
        ).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    /** Bypasses and app problems (force stops, permission changes, fail-opens, ...). */
    private fun createEvents(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, type TEXT NOT NULL, detail TEXT)")
    }

    // --- Events ---
    fun addEvent(type: String, detail: String?, time: Long = System.currentTimeMillis()) {
        val v = ContentValues().apply {
            put("time", time)
            put("type", type)
            put("detail", detail)
        }
        writableDatabase.insert("events", null, v)
    }

    /** Events since [sinceMs], newest first. */
    fun events(sinceMs: Long, limit: Int = 50): List<EventRow> {
        val out = mutableListOf<EventRow>()
        readableDatabase.rawQuery(
            "SELECT time, type, detail FROM events WHERE time >= ? ORDER BY time DESC LIMIT ?",
            arrayOf(sinceMs.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) out += EventRow(c.getLong(0), c.getString(1), if (c.isNull(2)) null else c.getString(2))
        }
        return out
    }

    // --- Sessions ---
    fun startSession(trigger: String): Long {
        val v = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("trigger_type", trigger)
        }
        return writableDatabase.insert("sessions", null, v)
    }

    fun updateSession(id: Long, decision: String, category: String? = null, mood: String? = null) {
        if (id <= 0) return
        val v = ContentValues().apply {
            put("decision", decision)
            if (category != null) put("category", category)
            if (mood != null) put("mood", mood)
        }
        writableDatabase.update("sessions", v, "id = ?", arrayOf(id.toString()))
    }

    fun recentSessions(limit: Int): List<SessionRow> {
        val out = mutableListOf<SessionRow>()
        readableDatabase.rawQuery(
            "SELECT id, time, trigger_type, category, mood, decision FROM sessions ORDER BY time DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += SessionRow(
                    id = c.getLong(0),
                    time = c.getLong(1),
                    trigger = c.getString(2),
                    category = if (c.isNull(3)) null else c.getString(3),
                    mood = if (c.isNull(4)) null else c.getString(4),
                    decision = if (c.isNull(5)) null else c.getString(5),
                )
            }
        }
        return out
    }

    /** Number of sessions since [sinceMs], optionally only those that ended in [decision]. */
    fun countSessions(sinceMs: Long, decision: String? = null): Int {
        val sql = "SELECT COUNT(*) FROM sessions WHERE time >= ?" + if (decision != null) " AND decision = ?" else ""
        val args = if (decision != null) arrayOf(sinceMs.toString(), decision) else arrayOf(sinceMs.toString())
        readableDatabase.rawQuery(sql, args).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    // --- Agent messages ---
    fun addAgentMessage(text: String) {
        val v = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("text", text)
        }
        writableDatabase.insert("agent_messages", null, v)
    }

    /** Last [limit] agent messages, oldest first. */
    fun recentAgentMessages(limit: Int): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT text FROM agent_messages ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())
        ).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out.reversed()
    }

    // --- Facts (about_me) ---
    fun facts(): List<Fact> {
        val out = mutableListOf<Fact>()
        readableDatabase.rawQuery("SELECT id, text FROM facts ORDER BY id", null).use { c ->
            while (c.moveToNext()) out += Fact(c.getLong(0), c.getString(1))
        }
        return out
    }

    fun addFact(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || facts().any { it.text.equals(clean, ignoreCase = true) }) return
        val v = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("text", clean)
        }
        writableDatabase.insert("facts", null, v)
    }

    fun deleteFact(id: Long) {
        writableDatabase.delete("facts", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        @Volatile private var instance: Db? = null

        fun get(context: Context): Db =
            instance ?: synchronized(this) {
                instance ?: Db(context.applicationContext).also { instance = it }
            }
    }
}
