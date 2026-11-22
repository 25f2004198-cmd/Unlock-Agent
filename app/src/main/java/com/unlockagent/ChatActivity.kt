package com.unlockagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The agent chat. A new session starts on every unlock (and from the app icon):
 * the app sends the CONTEXT block and the agent speaks first.
 */
class ChatActivity : Activity() {

    private lateinit var scroll: ScrollView
    private lateinit var messagesView: LinearLayout
    private lateinit var chip: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: Button

    private val main = Handler(Looper.getMainLooper())
    // A thread per request, so a new session never waits behind an old, slow request.
    private val executor: ExecutorService = Executors.newCachedThreadPool()
    private val systemPrompt by lazy { assets.open("agent_system_prompt.md").bufferedReader().use { it.readText() } }

    private val history = mutableListOf<ChatMessage>()
    private var sessionId = 0L
    private var sessionToken = 0          // bumped per session so stale replies are ignored
    private var decided = false           // a decision has been logged for this session
    private var decidedAndClosing = false // allow/open/fail-open: the chat is about to close
    private var waitingBubble: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        Ui.fitSystemBars(this, findViewById(R.id.root))
        scroll = findViewById(R.id.scroll)
        messagesView = findViewById(R.id.messages)
        chip = findViewById(R.id.chip)
        input = findViewById(R.id.input)
        sendButton = findViewById(R.id.btn_send)

        sendButton.setOnClickListener { onSend() }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_timer).setOnClickListener {
            startSession(ContextBuilder.TRIGGER_TIMER_ENDED, fromUnlock = false)
        }
        findViewById<Button>(R.id.btn_skip).setOnClickListener {
            closeSession("skipped")
            finish()
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Only a real unlock starts a new session; tapping the icon just brings the chat back.
        if (intent.getBooleanExtra(EXTRA_FROM_UNLOCK, false)) handleIntent(intent)
    }

    override fun onDestroy() {
        closeSession("left")
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent) {
        val fromUnlock = intent.getBooleanExtra(EXTRA_FROM_UNLOCK, false)
        if (!fromUnlock && AppPrefs.apiKey(this) == null) {
            // Opened from the icon before setup: go to settings instead of failing open.
            Toast.makeText(this, R.string.need_api_key, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
            return
        }
        val trigger = intent.getStringExtra(EXTRA_TRIGGER) ?: ContextBuilder.TRIGGER_UNLOCK
        startSession(trigger, fromUnlock)
    }

    private fun startSession(trigger: String, fromUnlock: Boolean) {
        closeSession("abandoned")
        sessionToken++
        decided = false
        history.clear()
        messagesView.removeAllViews()
        waitingBubble = null
        chip.visibility = View.GONE
        setInputEnabled(true)

        val contextBlock = ContextBuilder.build(this, trigger, fromUnlock)
        sessionId = Db.get(this).startSession(trigger)
        Log.d(TAG, contextBlock)

        if (AppPrefs.apiKey(this) == null) {
            failOpen("no API key")
            return
        }
        history += ChatMessage("user", contextBlock)
        requestReply()
    }

    private fun onSend() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || waitingBubble != null || decidedAndClosing) return
        input.setText("")
        addBubble(text, fromUser = true)
        history += ChatMessage("user", text)
        requestReply()
    }

    private fun requestReply() {
        val key = AppPrefs.apiKey(this) ?: return failOpen("no API key")
        val token = sessionToken
        val messages = history.toList()
        waitingBubble = addBubble("…", fromUser = false)
        setInputEnabled(false)
        executor.execute {
            val result = try {
                Result.success(ClaudeClient.send(key, systemPrompt, messages))
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.post {
                if (token == sessionToken && !isFinishing && !isDestroyed) onReply(result)
            }
        }
    }

    private fun onReply(result: Result<String>) {
        waitingBubble?.let { messagesView.removeView(it) }
        waitingBubble = null

        val raw = result.getOrElse { return failOpen(it.message ?: it.javaClass.simpleName) }
        val tag = TagParser.parse(raw) ?: return failOpen("reply had no decision tag")

        history += ChatMessage("assistant", raw)
        val shown = tag.displayText.ifEmpty { "…" }
        addBubble(shown, fromUser = false)
        Db.get(this).addAgentMessage(shown)
        applyTag(tag)
        showChip(tag)

        when (tag.decision) {
            "allow", "open" -> closeAfter(1500)
            else -> setInputEnabled(true) // talk / not_now: the chat stays open
        }
    }

    private fun applyTag(tag: AgentTag) {
        tag.target?.let { AppPrefs.setTarget(this, it) }
        tag.budgetMinutes?.let { AppPrefs.setBudgetMinutes(this, it) }
        if (tag.dopamine) AppPrefs.addDopamineMinutes(this, 10)
        tag.remember?.let { Db.get(this).addFact(it) }
        Db.get(this).updateSession(sessionId, tag.decision, tag.category, tag.mood)
        if (tag.decision != "talk") decided = true
    }

    /** Fail open: anything broken means the phone opens. */
    private fun failOpen(reason: String) {
        Log.w(TAG, "Failing open: $reason")
        waitingBubble?.let { messagesView.removeView(it) }
        waitingBubble = null
        addNotice(getString(R.string.agent_unavailable))
        Db.get(this).updateSession(sessionId, "fail_open")
        decided = true
        closeAfter(2000)
    }

    private fun closeAfter(delayMs: Long) {
        decidedAndClosing = true
        setInputEnabled(false)
        val token = sessionToken
        main.postDelayed({
            if (token == sessionToken) {
                decidedAndClosing = false
                finish()
            }
        }, delayMs)
    }

    /** Logs how a session ended when the user leaves before any decision. */
    private fun closeSession(reason: String) {
        if (sessionId > 0 && !decided) Db.get(this).updateSession(sessionId, reason)
        decided = true
        decidedAndClosing = false
    }

    // --- Views ---

    private fun setInputEnabled(enabled: Boolean) {
        input.isEnabled = enabled
        sendButton.isEnabled = enabled
    }

    private fun showChip(tag: AgentTag) {
        chip.text = getString(R.string.decision_chip, tag.decision, tag.category ?: "—")
        chip.visibility = View.VISIBLE
    }

    private fun addBubble(text: String, fromUser: Boolean): TextView {
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(0xFF1B1B1B.toInt())
            setBackgroundResource(if (fromUser) R.drawable.bubble_user else R.drawable.bubble_agent)
            val pad = Ui.dp(this@ChatActivity, 12)
            setPadding(pad, pad * 2 / 3, pad, pad * 2 / 3)
            maxWidth = (resources.displayMetrics.widthPixels * 0.8).toInt()
            setTextIsSelectable(true)
        }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = Ui.dp(this@ChatActivity, 8)
        }
        messagesView.addView(bubble, params)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return bubble
    }

    private fun addNotice(text: String) {
        val notice = TextView(this).apply {
            this.text = text
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(0xFFB3261E.toInt())
            setPadding(0, Ui.dp(this@ChatActivity, 16), 0, 0)
        }
        messagesView.addView(notice, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "ChatActivity"
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_FROM_UNLOCK = "from_unlock"

        fun unlockIntent(context: Context): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, ContextBuilder.TRIGGER_UNLOCK)
                .putExtra(EXTRA_FROM_UNLOCK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
