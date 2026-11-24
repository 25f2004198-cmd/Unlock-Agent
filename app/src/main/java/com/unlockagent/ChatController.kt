package com.unlockagent

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
 * Lock mode: the chat is the barrier. Only the agent's allow/open lifts it, or, when the
 * agent can't be reached, a countdown (2 minutes, growing if it keeps happening) that opens
 * the phone for a 5-minute window, after which the lock comes back.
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
    private val micButton: ImageButton = root.findViewById(R.id.btn_mic)
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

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
    private var streamRow: View? = null       // the reply as it streams in, replaced when done
    private var streamText: TextView? = null
    private var typingAnimation: ValueAnimator? = null
    private var countdownView: TextView? = null
    private var countdownEndsAt = 0L
    private var failDelayMs = BASE_FAIL_OPEN_DELAY_MS
    private var failReason: String? = null

    init {
        sendButton.setOnClickListener { onSend() }
        // Voice replies: shown when speech recognition exists and the microphone is allowed.
        micButton.visibility = if (voiceAvailable()) View.VISIBLE else View.GONE
        micButton.setColorFilter(context.getColor(R.color.muted))
        micButton.setOnClickListener { if (listening) stopListening() else startListening() }
        val settingsButton = root.findViewById<ImageButton>(R.id.btn_settings)
        settingsButton.setOnClickListener { host.openSettings() }
        // The lock has no way into Settings.
        settingsButton.visibility = if (lockMode) View.GONE else View.VISIBLE
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateSendButton()
        })
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        stopListening()
        recognizer?.destroy()
        recognizer = null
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
        clearStream()
        stopListening()
        stopCountdown()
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
                runCatching {
                    Agent.send(context, key, PromptStore.active(context), listOf(ChatMessage("user", contextBlock))) { text ->
                        main.post { if (token == sessionToken && !destroyed) showPartial(text) }
                    }
                }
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
            val result = runCatching {
                Agent.send(context, key, PromptStore.active(context), messages) { text ->
                    main.post { if (token == sessionToken && !destroyed) showPartial(text) }
                }
            }
            main.post {
                if (token == sessionToken && !destroyed) onReply(result, SystemClock.elapsedRealtime() - started)
            }
        }
    }

    /** Shows the reply as it streams in, without the (possibly half-written) [[tag]]. */
    private fun showPartial(raw: String) {
        val visible = raw.substringBefore("[[").trimEnd().trimEnd('[').trimEnd()
        if (visible.isEmpty()) return
        if (streamText == null) {
            stopTyping()
            val text = agentTextView(visible)
            streamRow = text
            streamText = text
            addRow(text, Gravity.START, matchWidth = true)
        } else {
            streamText?.text = visible
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun clearStream() {
        streamRow?.let { messagesView.removeView(it) }
        streamRow = null
        streamText = null
    }

    private fun onReply(result: Result<AgentReply>, elapsedMs: Long) {
        stopTyping()
        clearStream() // the final message (with its label) replaces the streamed text
        val reply = result.getOrElse { return fail(describe(it)) }
        val tag = TagParser.parse(reply.text) ?: return fail(str(R.string.no_tag))

        stopCountdown() // a retry worked: no need to fail open any more
        history += ChatMessage("assistant", reply.text)
        // The model sometimes answers a one-word essential ("otp") with only the tag.
        val shown = tag.displayText.ifEmpty {
            when (tag.decision) {
                "allow" -> str(R.string.empty_allow)
                "open" -> str(R.string.empty_open)
                else -> "…"
            }
        }
        Log.d(TAG, "Reply from ${reply.model} in $elapsedMs ms")
        addAgentMessage(shown, tag)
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
        if (tag.dopamine && lockMode && tag.decision == "allow") AppPrefs.addDopamineMinutes(context, tag.windowMinutes)
        tag.remember?.let { Db.get(context).addFact(it) }
        tag.review?.let { Db.get(context).addReview(java.time.LocalDate.now().toString(), it) }
        Db.get(context).updateSession(sessionId, tag.decision, tag.category, tag.mood)
        TodayWidget.refresh(context)
        if (tag.decision != "talk") decided = true
    }

    /**
     * Lock mode: show the reason and open the phone after a 2-minute countdown, so a broken
     * agent never traps you but airplane mode isn't an instant way out. Replying retries.
     * Manual mode: show the reason and let the user try again.
     */
    private fun fail(reason: String) {
        Log.w(TAG, "Agent failed: $reason")
        failReason = reason
        stopTyping()
        clearStream()
        if (lockMode) {
            if (countdownView == null) {
                failDelayMs = failOpenDelayMs(context)
                countdownEndsAt = SystemClock.elapsedRealtime() + failDelayMs
                countdownView = addNotice(
                    str(R.string.agent_unavailable_lock),
                    str(R.string.agent_unavailable_detail, reason, FAIL_OPEN_WINDOW_MIN),
                )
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
            Diagnostics.event(
                context, Diagnostics.EV_FAIL_OPEN,
                "opened for $FAIL_OPEN_WINDOW_MIN min after a ${failDelayMs / 60_000}-minute wait: ${failReason ?: "agent unreachable"}",
            )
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

    // --- Voice replies (Android's speech recognition; the text goes into the box, you send it) ---

    private fun voiceAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(context) &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startListening() {
        if (!voiceAvailable() || !input.isEnabled) return
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onError(error: Int) {
                setListening(false)
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    input.hint = context.getString(R.string.voice_no_match)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) = show(partialResults)
            override fun onResults(results: Bundle?) {
                show(results)
                setListening(false)
            }
            private fun show(b: Bundle?) {
                val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                if (text.isNotBlank()) {
                    input.setText(text)
                    input.setSelection(text.length)
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        try {
            r.startListening(intent)
            setListening(true)
        } catch (e: Exception) {
            Log.w(TAG, "Voice input failed", e)
            setListening(false)
        }
    }

    private fun stopListening() {
        if (listening) recognizer?.stopListening()
        setListening(false)
    }

    private fun setListening(on: Boolean) {
        listening = on
        micButton.setColorFilter(context.getColor(if (on) R.color.accent else R.color.muted))
        input.hint = context.getString(if (on) R.string.voice_listening else R.string.reply_hint)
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

    private fun addAgentMessage(text: String, tag: AgentTag) {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(agentTextView(text))
        // Small, quiet label: the decision and its category.
        column.addView(TextView(context).apply {
            this.text = str(R.string.decision_label, tag.decision.replace('_', ' '), tag.category ?: "—")
            textSize = 12f
            setTextColor(context.getColor(R.color.muted))
            setPadding(0, dp(6), 0, 0)
        })
        addRow(column, Gravity.START, matchWidth = true)
    }

    private fun agentTextView(text: String) = TextView(context).apply {
        this.text = text
        textSize = 17f
        typeface = Typeface.SERIF
        setLineSpacing(0f, 1.25f)
        setTextColor(context.getColor(R.color.text))
        setTextIsSelectable(true)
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
        /** The wait before the phone opens when the agent can't be reached... */
        const val BASE_FAIL_OPEN_DELAY_MS = 2 * 60_000L
        private const val MAX_FAIL_OPEN_DELAY_MS = 15 * 60_000L
        /** ...and then it opens only for a short window, after which the lock comes back. */
        const val FAIL_OPEN_WINDOW_MIN = 5

        /**
         * 2 minutes, doubling for each fail-open in the last hour (2, 4, 8, then 15 at most), so
         * a real outage still gets you in but switching the internet off isn't a way around the agent.
         */
        fun failOpenDelayMs(context: Context): Long {
            val recent = Db.get(context).events(System.currentTimeMillis() - 60 * 60_000L, 50)
                .count { it.type == Diagnostics.EV_FAIL_OPEN }
            return minOf(BASE_FAIL_OPEN_DELAY_MS shl minOf(recent, 4), MAX_FAIL_OPEN_DELAY_MS)
        }
    }
}
