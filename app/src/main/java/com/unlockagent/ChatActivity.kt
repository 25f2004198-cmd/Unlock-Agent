package com.unlockagent

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors

/**
 * The agent chat, and the app's main screen. A new session starts on every unlock (and when
 * the app is opened): the app sends the CONTEXT block and the agent speaks first.
 */
class ChatActivity : Activity() {

    private lateinit var scroll: ScrollView
    private lateinit var messagesView: LinearLayout
    private lateinit var input: EditText
    private lateinit var sendButton: ImageButton

    private val main = Handler(Looper.getMainLooper())
    // A thread per request, so a new session never waits behind an old, slow request.
    private val executor = Executors.newCachedThreadPool()
    private val systemPrompt by lazy { assets.open("agent_system_prompt.md").bufferedReader().use { it.readText() } }

    private val history = mutableListOf<ChatMessage>()
    private var sessionId = 0L
    private var sessionToken = 0        // bumped per session so stale replies are ignored
    private var fromUnlock = false      // fail-open only applies to sessions started by an unlock
    private var decided = false         // a decision has been logged for this session
    private var closing = false         // allow/open/fail-open: the chat is about to close
    private var waitingForKey = false   // opened before an API key was saved
    private var typing: View? = null
    private var typingAnimation: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        Ui.fitSystemBars(this, findViewById(R.id.root))
        scroll = findViewById(R.id.scroll)
        messagesView = findViewById(R.id.messages)
        input = findViewById(R.id.input)
        sendButton = findViewById(R.id.btn_send)

        sendButton.setOnClickListener { onSend() }
        findViewById<ImageButton>(R.id.btn_settings).setOnClickListener { openSettings() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateSendButton()
        })
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Unlocks and "simulate timer ended" start a new session; tapping the icon just brings the chat back.
        if (intent.getBooleanExtra(EXTRA_NEW_SESSION, false)) handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Back from Settings with a key saved: start talking.
        if (waitingForKey && AppPrefs.apiKey(this) != null) startSession(ContextBuilder.TRIGGER_UNLOCK, fromUnlock = false)
    }

    override fun onDestroy() {
        closeSession("left")
        stopTyping()
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent) {
        val trigger = intent.getStringExtra(EXTRA_TRIGGER) ?: ContextBuilder.TRIGGER_UNLOCK
        startSession(trigger, intent.getBooleanExtra(EXTRA_FROM_UNLOCK, false))
    }

    private fun startSession(trigger: String, fromUnlock: Boolean) {
        closeSession("abandoned")
        sessionToken++
        sessionId = 0
        this.fromUnlock = fromUnlock
        decided = false
        closing = false
        waitingForKey = false
        history.clear()
        stopTyping()
        messagesView.removeAllViews()

        val key = AppPrefs.apiKey(this)
        if (key == null && !fromUnlock) {
            // Opened from the icon before setup: explain instead of failing open.
            waitingForKey = true
            sessionId = 0
            addNotice(getString(R.string.need_key_title), getString(R.string.need_key_detail), clickToSettings = true)
            setInputEnabled(false)
            return
        }

        // Reading screen time and the log can be slow on some phones, so it happens off the
        // main thread together with the first request; the dots show straight away.
        val token = sessionToken
        val started = SystemClock.elapsedRealtime()
        showTyping()
        setInputEnabled(false)
        executor.execute {
            val contextBlock = ContextBuilder.build(this, trigger, fromUnlock)
            val newSessionId = Db.get(this).startSession(trigger)
            Log.d(TAG, contextBlock)
            val result = if (key == null) {
                Result.failure<AgentReply>(ApiException("No API key saved"))
            } else {
                runCatching { Agent.send(key, systemPrompt, listOf(ChatMessage("user", contextBlock))) }
            }
            main.post {
                if (token != sessionToken || isFinishing || isDestroyed) {
                    Db.get(this).updateSession(newSessionId, "left")
                    return@post
                }
                sessionId = newSessionId
                history += ChatMessage("user", contextBlock)
                onReply(result, SystemClock.elapsedRealtime() - started)
            }
        }
    }

    private fun onSend() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || typing != null || closing) return
        input.setText("")
        addUserMessage(text)
        val last = history.lastOrNull()
        if (last?.role == "user") {
            // The previous request failed: fold this into the unanswered user turn.
            history[history.size - 1] = ChatMessage("user", last.content + "\n\n" + text)
        } else {
            history += ChatMessage("user", text)
        }
        requestReply()
    }

    private fun requestReply() {
        val key = AppPrefs.apiKey(this) ?: return fail("No API key saved")
        val token = sessionToken
        val messages = history.toList()
        val started = SystemClock.elapsedRealtime()
        showTyping()
        setInputEnabled(false)
        executor.execute {
            val result = runCatching { Agent.send(key, systemPrompt, messages) }
            main.post {
                if (token == sessionToken && !isFinishing && !isDestroyed) {
                    onReply(result, SystemClock.elapsedRealtime() - started)
                }
            }
        }
    }

    private fun onReply(result: Result<AgentReply>, elapsedMs: Long) {
        stopTyping()
        val reply = result.getOrElse { return fail(describe(it)) }
        val raw = reply.text
        val tag = TagParser.parse(raw) ?: return fail(getString(R.string.no_tag))

        history += ChatMessage("assistant", raw)
        val shown = tag.displayText.ifEmpty { "…" }
        addAgentMessage(shown, tag, reply.model, elapsedMs)
        Db.get(this).addAgentMessage(shown)
        applyTag(tag)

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

    /**
     * After an unlock, anything broken means the phone opens (fail-open).
     * When the app was opened by hand, show what went wrong and let the user try again.
     */
    private fun fail(reason: String) {
        Log.w(TAG, "Agent failed: $reason")
        stopTyping()
        if (fromUnlock) {
            addNotice(getString(R.string.agent_unavailable), reason)
            Toast.makeText(this, R.string.agent_unavailable, Toast.LENGTH_SHORT).show()
            Db.get(this).updateSession(sessionId, "fail_open")
            decided = true
            closeAfter(2000)
        } else {
            addNotice(getString(R.string.agent_error), getString(R.string.agent_error_detail, reason))
            setInputEnabled(true)
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is UnknownHostException, is ConnectException -> getString(R.string.err_no_internet)
        is SocketTimeoutException -> getString(R.string.err_timeout)
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun closeAfter(delayMs: Long) {
        closing = true
        setInputEnabled(false)
        val token = sessionToken
        main.postDelayed({ if (token == sessionToken) finish() }, delayMs)
    }

    /** Logs how a session ended when the user leaves before any decision. */
    private fun closeSession(reason: String) {
        if (sessionId > 0 && !decided) Db.get(this).updateSession(sessionId, reason)
        decided = true
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    // --- Views ---

    private fun setInputEnabled(enabled: Boolean) {
        input.isEnabled = enabled
        updateSendButton()
    }

    private fun updateSendButton() {
        val enabled = input.isEnabled && input.text.isNotBlank()
        sendButton.isEnabled = enabled
        sendButton.alpha = if (enabled) 1f else 0.35f
    }

    private fun addUserMessage(text: String) {
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setBackgroundResource(R.drawable.bubble_user)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
            setTextIsSelectable(true)
        }
        addRow(bubble, Gravity.END)
    }

    private fun addAgentMessage(text: String, tag: AgentTag, model: String, elapsedMs: Long) {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(TextView(this).apply {
            this.text = text
            textSize = 17f
            typeface = Typeface.SERIF
            setLineSpacing(0f, 1.25f)
            setTextColor(getColor(R.color.text))
            setTextIsSelectable(true)
        })
        // Small, quiet label: decision, category, and (while testing) which model answered how fast.
        column.addView(TextView(this).apply {
            this.text = getString(
                R.string.decision_label,
                tag.decision.replace('_', ' '),
                tag.category ?: "—",
                model,
                elapsedMs / 1000.0,
            )
            textSize = 12f
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(6), 0, 0)
        })
        addRow(column, Gravity.START, matchWidth = true)
    }

    private fun addNotice(title: String, detail: String?, clickToSettings: Boolean = false) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(24), dp(8), dp(8))
            if (clickToSettings) setOnClickListener { openSettings() }
        }
        column.addView(TextView(this).apply {
            text = title
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(getColor(if (clickToSettings) R.color.accent else R.color.text))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        if (detail != null) {
            column.addView(TextView(this).apply {
                text = detail
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.muted))
                setPadding(0, dp(4), 0, 0)
            })
        }
        addRow(column, Gravity.CENTER_HORIZONTAL, matchWidth = true)
    }

    private fun showTyping() {
        stopTyping()
        val dots = TextView(this).apply {
            text = "•••"
            textSize = 20f
            setTextColor(getColor(R.color.accent))
        }
        addRow(dots, Gravity.START)
        typing = dots
        typingAnimation = ObjectAnimator.ofFloat(dots, View.ALPHA, 1f, 0.25f).apply {
            duration = 600
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopTyping() {
        typingAnimation?.cancel()
        typingAnimation = null
        typing?.let { messagesView.removeView(it) }
        typing = null
    }

    private fun addRow(view: View, gravity: Int, matchWidth: Boolean = false) {
        val params = LinearLayout.LayoutParams(
            if (matchWidth) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            this.gravity = gravity
            topMargin = dp(18)
        }
        messagesView.addView(view, params)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    companion object {
        private const val TAG = "ChatActivity"
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_FROM_UNLOCK = "from_unlock"
        const val EXTRA_NEW_SESSION = "new_session"

        fun unlockIntent(context: Context): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, ContextBuilder.TRIGGER_UNLOCK)
                .putExtra(EXTRA_FROM_UNLOCK, true)
                .putExtra(EXTRA_NEW_SESSION, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** For testing: a session as if a 10-minute allow had just run out. */
        fun timerEndedIntent(context: Context): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, ContextBuilder.TRIGGER_TIMER_ENDED)
                .putExtra(EXTRA_NEW_SESSION, true)
    }
}
