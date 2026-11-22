package com.unlockagent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

/** Shown on every unlock. Step 1: just a greeting and a Continue button. */
class UnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_unlock)
        findViewById<Button>(R.id.btn_continue).setOnClickListener { finish() }
        showCount()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showCount()
    }

    private fun showCount() {
        findViewById<TextView>(R.id.unlock_count).text =
            getString(R.string.unlock_count, AppPrefs.unlocksToday(this))
    }
}
