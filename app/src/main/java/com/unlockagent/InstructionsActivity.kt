package com.unlockagent

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

/**
 * Edit the agent's instructions on the phone. Saved changes take effect after 24 hours
 * (see [PromptStore]), so the rules can't be rewritten in a craving moment.
 */
class InstructionsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var status: TextView
    private lateinit var editor: EditText
    private lateinit var cancelButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_instructions)
        Ui.fitSystemBars(this, findViewById(R.id.root))
        status = findViewById(R.id.status)
        editor = findViewById(R.id.editor)
        cancelButton = findViewById(R.id.btn_cancel)

        val pending = PromptStore.pending(this)
        editor.setText(pending?.first ?: PromptStore.active(this))

        findViewById<Button>(R.id.btn_save).setOnClickListener {
            PromptStore.schedule(this, editor.text.toString())
            Toast.makeText(this, R.string.instructions_scheduled, Toast.LENGTH_LONG).show()
            refresh()
        }
        findViewById<Button>(R.id.btn_reset).setOnClickListener {
            PromptStore.scheduleReset(this)
            editor.setText(PromptStore.builtIn(this))
            Toast.makeText(this, R.string.instructions_scheduled, Toast.LENGTH_LONG).show()
            refresh()
        }
        cancelButton.setOnClickListener {
            PromptStore.cancelPending(this)
            editor.setText(PromptStore.active(this))
            refresh()
        }
        refresh()
    }

    private fun refresh() {
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val using = if (PromptStore.isEdited(this)) {
            getString(R.string.instructions_using_edited, fmt.format(Date(PromptStore.editedSince(this))))
        } else {
            getString(R.string.instructions_using_built_in)
        }
        val pending = PromptStore.pending(this)
        val next = when {
            pending == null -> getString(R.string.instructions_no_pending)
            pending.first == null -> getString(R.string.instructions_pending_reset, fmt.format(Date(pending.second)))
            else -> getString(R.string.instructions_pending, fmt.format(Date(pending.second)))
        }
        status.text = getString(R.string.instructions_status, using, next)
        cancelButton.visibility = if (pending != null) View.VISIBLE else View.GONE
    }
}
