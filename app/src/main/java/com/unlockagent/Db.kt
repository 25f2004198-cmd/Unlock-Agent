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

/** Local SQLite log: sessions, the agent's recent messages, and remembered facts. */
class Db private constructor(context: Context) :
    SQLiteOpenHelper(context, "unlock_agent.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, " +
                "trigger_type TEXT NOT NULL, category TEXT, mood TEXT, decision TEXT)"
        )
        db.execSQL("CREATE TABLE agent_messages (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, text TEXT NOT NULL)")
        db.execSQL("CREATE TABLE facts (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, text TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // --- Sessions ---
    fun startSession(trigger: String): Long {
        val v = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("trigger_type", trigger)
        }
        return writableDatabase.insert("sessions", null, v)
    }

    /** A finished session in one go (e.g. the emergency button before the agent answered). */
    fun logSession(trigger: String, decision: String) {
        updateSession(startSession(trigger), decision)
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
