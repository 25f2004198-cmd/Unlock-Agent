package com.unlockagent

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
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
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The agent chat, shared by the lock overlay (lock mode) and [ChatActivity] (opened by hand).
 *
 * Lock mode: the chat is the barrier. Only the agent's allow/open, the emergency button,
 * or a 2-minute countdown when the agent can't be reached lift it.
 * Manual mode: just a conversation; errors can be retried and nothing is unlocked.
 */
class ChatController(
    private val context: Context,
    val root: View,
    private val lockMode: Boolean,
    private val host: Host,
) {
    sealed class Outcome {
        data class Allow(val tag: AgentTag) : Outcome()
        object Open : Outcome()
        object FailOpen : Outcome()
        object Emergency : Outcome()
    }

    interface Host {
        fun openSettings()
        /** The session is over: lift the lock (and start a window for Allow) or close the screen. */
        fun end(outcome: Outcome)
    }

    private val scroll: ScrollView = root.findViewById(R.id.scroll)
    private val messagesView: LinearLayout = root.findViewById(R.id.messages)
    private val input: EditText = root.findViewById(R.id.input)
    private val sendButton: ImageButton = root.findViewById(R.id.btn_send)
    private val emergencyButton: TextView = root.findViewById(R.id.btn_emergency)

    private val main = Handler(Looper.getMainLooper())
    // A thread per request, so a new session never waits behind an old, slow request.
    private val executor = Executors.newCachedThreadPool()

    private val history = mutableListOf<ChatMessage>()
    private var sessionId = 0L
    private var sessionToken = 0        // bumped per session so stale replies are ignored
    private var fromUnlock = false
    private var decided = false         // a decision has been logged for this session
    private var closing = false         // about to close: ignore input
    private var destroyed = false
    var waitingForKey = false           // manual mode, opened before an API key was saved
        private set
    private var typing: View? = null
    private var typingAnimation: ValueAnimator? = null
    private var countdownView: TextView? = null
    private var countdownEndsAt = 0L
    private var emergencyArmed = false

    init {
        sendButton.setOnClickListener { onSend() }
        val settingsButton = root.findViewById<ImageButton>(R.id.btn_settings)
        settingsButton.setOnClickListener { host.openSettings() }
        // The lock has no way into Settings; it has an emergency exit instead.
        settingsButton.visibility = if (lockMode) View.GONE else View.VISIBLE
        emergencyButton.visibility = if (lockMode) View.VISIBLE else View.GONE
        emergencyButton.setOnClickListener { onEmergency() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateSendButton()
        })
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        closeSession("left")
        stopTyping()
        stopCountdown()
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    fun startSession(trigger: String, fromUnlock: Boolean) {
        closeSession("abandoned")
        sessionToken++
        sessionId = 0
        this.fromUnlock = fromUnlock
        decided = false
        closing = false
        waitingForKey = false
        history.clear()
        stopTyping()
        stopCountdown()
        disarmEmergency()
        messagesView.removeAllViews()

        val key = AppPrefs.apiKey(context)
        if (key == null && !lockMode) {
            // Opened by hand before setup: explain instead of failing.
            waitingForKey = true
            addNotice(str(R.string.need_key_title), str(R.string.need_key_detail), clickToSettings = true)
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
            val contextBlock = ContextBuilder.build(context, trigger, fromUnlock)
            val newSessionId = Db.get(context).startSession(trigger)
            Log.d(TAG, contextBlock)
            val result = if (key == null) {
                Result.failure<AgentReply>(ApiException(str(R.string.err_no_key)))
            } else {
                runCatching { Agent.send(key, PromptStore.active(context), listOf(ChatMessage("user", contextBlock))) }
            }
            main.post {
                if (token != sessionToken || destroyed) {
                    Db.get(context).updateSession(newSessionId, "left")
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
        val key = AppPrefs.apiKey(context) ?: return fail(str(R.string.err_no_key))
        val token = sessionToken
        val messages = history.toList()
        val started = SystemClock.elapsedRealtime()
        showTyping()
        setInputEnabled(false)
        executor.execute {
            val result = runCatching { Agent.send(key, PromptStore.active(context), messages) }
            main.post {
                if (token == sessionToken && !destroyed) onReply(result, SystemClock.elapsedRealtime() - started)
            }
        }
    }

    private fun onReply(result: Result<AgentReply>, elapsedMs: Long) {
        stopTyping()
        val reply = result.getOrElse { return fail(describe(it)) }
        val tag = TagParser.parse(reply.text) ?: return fail(str(R.string.no_tag))

        stopCountdown() // a retry worked: no need to fail open any more
        history += ChatMessage("assistant", reply.text)
        val shown = tag.displayText.ifEmpty { "…" }
        addAgentMessage(shown, tag, reply.model, elapsedMs)
        Db.get(context).addAgentMessage(shown)
        applyTag(tag)

        when (tag.decision) {
            "allow" -> endAfter(1500, Outcome.Allow(tag))
            "open" -> endAfter(1500, Outcome.Open)
            else -> setInputEnabled(true) // talk / not_now: the chat stays
        }
    }

    private fun applyTag(tag: AgentTag) {
        tag.target?.let { AppPrefs.setTarget(context, it) }
        tag.budgetMinutes?.let { AppPrefs.setBudgetMinutes(context, it) }
        // Dopamine time only counts when the lock actually lets you in.
        if (tag.dopamine && lockMode && tag.decision == "allow") AppPrefs.addDopamineMinutes(context, AllowWindow.MINUTES)
        tag.remember?.let { Db.get(context).addFact(it) }
        Db.get(context).updateSession(sessionId, tag.decision, tag.category, tag.mood)
        if (tag.decision != "talk") decided = true
    }

    /**
     * Lock mode: show the reason and open the phone after a 2-minute countdown, so a broken
     * agent never traps you but airplane mode isn't an instant way out. Replying retries.
     * Manual mode: show the reason and let the user try again.
     */
    private fun fail(reason: String) {
        Log.w(TAG, "Agent failed: $reason")
        stopTyping()
        if (lockMode) {
            if (countdownView == null) {
                countdownEndsAt = SystemClock.elapsedRealtime() + FAIL_OPEN_DELAY_MS
                countdownView = addNotice(str(R.string.agent_unavailable_lock), str(R.string.agent_unavailable_detail, reason))
                tickCountdown()
            } else {
                addNotice(str(R.string.agent_error), reason) // a retry failed too; the countdown keeps going
            }
        } else {
            addNotice(str(R.string.agent_error), str(R.string.agent_error_detail, reason))
        }
        setInputEnabled(true)
    }

    private val countdownTick = Runnable { tickCountdown() }

    private fun tickCountdown() {
        val view = countdownView ?: return
        val left = countdownEndsAt - SystemClock.elapsedRealtime()
        if (left <= 0) {
            stopCountdown()
            Db.get(context).updateSession(sessionId, "fail_open")
            decided = true
            closing = true
            host.end(Outcome.FailOpen)
            return
        }
        val seconds = (left + 999) / 1000
        view.text = str(R.string.fail_open_countdown, String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60))
        main.postDelayed(countdownTick, 1000)
    }

    private fun stopCountdown() {
        main.removeCallbacks(countdownTick)
        countdownView = null
    }

    /** Emergency exit: tap twice. Always works, even offline; logged so the agent can ask later. */
    private fun onEmergency() {
        if (closing) return
        if (!emergencyArmed) {
            emergencyArmed = true
            emergencyButton.setText(R.string.emergency_confirm)
            main.postDelayed(disarm, 4000)
            return
        }
        disarmEmergency()
        if (sessionId > 0) Db.get(context).updateSession(sessionId, "emergency_button")
        else Db.get(context).logSession(ContextBuilder.TRIGGER_UNLOCK, "emergency_button")
        decided = true
        closing = true
        host.end(Outcome.Emergency)
    }

    private val disarm = Runnable { disarmEmergency() }

    private fun disarmEmergency() {
        emergencyArmed = false
        main.removeCallbacks(disarm)
        emergencyButton.setText(R.string.emergency)
    }

    private fun describe(e: Throwable): String = when (e) {
        is UnknownHostException, is ConnectException -> str(R.string.err_no_internet)
        is SocketTimeoutException -> str(R.string.err_timeout)
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun endAfter(delayMs: Long, outcome: Outcome) {
        closing = true
        setInputEnabled(false)
        val token = sessionToken
        main.postDelayed({ if (token == sessionToken && !destroyed) host.end(outcome) }, delayMs)
    }

    /** Logs how a session ended when the user leaves before any decision. */
    private fun closeSession(reason: String) {
        if (sessionId > 0 && !decided) Db.get(context).updateSession(sessionId, reason)
        decided = true
    }

    // --- Views ---

    private fun str(id: Int): String = context.getString(id)

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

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
        val bubble = TextView(context).apply {
            this.text = text
            textSize = 16f
            setTextColor(context.getColor(R.color.text))
            setBackgroundResource(R.drawable.bubble_user)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.78).toInt()
            setTextIsSelectable(true)
        }
        addRow(bubble, Gravity.END)
    }

    private fun addAgentMessage(text: String, tag: AgentTag, model: String, elapsedMs: Long) {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(TextView(context).apply {
            this.text = text
            textSize = 17f
            typeface = Typeface.SERIF
            setLineSpacing(0f, 1.25f)
            setTextColor(context.getColor(R.color.text))
            setTextIsSelectable(true)
        })
        // Small, quiet label: decision, category, and (while testing) which model answered how fast.
        column.addView(TextView(context).apply {
            this.text = str(
                R.string.decision_label,
                tag.decision.replace('_', ' '),
                tag.category ?: "—",
                model,
                elapsedMs / 1000.0,
            )
            textSize = 12f
            setTextColor(context.getColor(R.color.muted))
            setPadding(0, dp(6), 0, 0)
        })
        addRow(column, Gravity.START, matchWidth = true)
    }

    /** Adds a centred notice and returns its title view (so a countdown can update it). */
    private fun addNotice(title: String, detail: String?, clickToSettings: Boolean = false): TextView {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(24), dp(8), dp(8))
            if (clickToSettings) setOnClickListener { host.openSettings() }
        }
        val titleView = TextView(context).apply {
            text = title
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(context.getColor(if (clickToSettings) R.color.accent else R.color.text))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        column.addView(titleView)
        if (detail != null) {
            column.addView(TextView(context).apply {
                text = detail
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(context.getColor(R.color.muted))
                setPadding(0, dp(4), 0, 0)
            })
        }
        addRow(column, Gravity.CENTER_HORIZONTAL, matchWidth = true)
        return titleView
    }

    private fun showTyping() {
        stopTyping()
        val dots = TextView(context).apply {
            text = "•••"
            textSize = 20f
            setTextColor(context.getColor(R.color.accent))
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

    private fun dp(value: Int) = Ui.dp(context, value)

    companion object {
        private const val TAG = "ChatController"
        const val FAIL_OPEN_DELAY_MS = 2 * 60_000L
    }
}
