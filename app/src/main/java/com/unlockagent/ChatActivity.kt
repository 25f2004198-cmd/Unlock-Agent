package com.unlockagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View

/**
 * The chat when you open the app yourself (no lock). Unlocks are handled by the lock
 * overlay in [UnlockService]; both use the same [ChatController].
 */
class ChatActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var chat: ChatController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        val root = findViewById<View>(R.id.root)
        Ui.fitSystemBars(this, root)
        chat = ChatController(this, root, lockMode = false, host = object : ChatController.Host {
            override fun openSettings() = startActivity(Intent(this@ChatActivity, SettingsActivity::class.java))

            // Opened by hand, decisions don't unlock anything: just close the chat.
            override fun end(outcome: ChatController.Outcome) = finish()
        })
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // "Simulate timer ended" starts a new session; tapping the icon just brings the chat back.
        if (intent.getBooleanExtra(EXTRA_NEW_SESSION, false)) handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Back from Settings with a key saved: start talking.
        if (chat.waitingForKey && AppPrefs.apiKey(this) != null) {
            chat.startSession(ContextBuilder.TRIGGER_UNLOCK, fromUnlock = false)
        }
    }

    override fun onDestroy() {
        chat.destroy()
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent) {
        val trigger = intent.getStringExtra(EXTRA_TRIGGER) ?: ContextBuilder.TRIGGER_UNLOCK
        chat.startSession(trigger, fromUnlock = false)
    }

    companion object {
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_NEW_SESSION = "new_session"

        /** From a nudge notification (danger_zone, evening_review, ...). */
        fun triggerIntent(context: Context, trigger: String): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, trigger)
                .putExtra(EXTRA_NEW_SESSION, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** From the morning check-in notification. */
        fun checkinIntent(context: Context): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, Checkin.TRIGGER)
                .putExtra(EXTRA_NEW_SESSION, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** For testing: a session as if a 10-minute allow had just run out. */
        fun timerEndedIntent(context: Context): Intent =
            Intent(context, ChatActivity::class.java)
                .putExtra(EXTRA_TRIGGER, ContextBuilder.TRIGGER_TIMER_ENDED)
                .putExtra(EXTRA_NEW_SESSION, true)
    }
}
