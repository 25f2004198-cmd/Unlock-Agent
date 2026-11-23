package com.unlockagent

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Lists the facts the agent remembered (about_me), each with a delete button. */
class AboutMeActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_me)
        Ui.fitSystemBars(this, findViewById(R.id.root))
        list = findViewById(R.id.facts_list)
        render()
    }

    private fun render() {
        list.removeAllViews()
        val facts = Db.get(this).facts()
        if (facts.isEmpty()) {
            list.addView(TextView(this).apply {
                setText(R.string.about_me_empty)
                textSize = 16f
            })
            return
        }
        facts.forEach { fact ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Ui.dp(this@AboutMeActivity, 6), 0, Ui.dp(this@AboutMeActivity, 6))
            }
            row.addView(
                TextView(this).apply {
                    text = fact.text
                    textSize = 16f
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.addView(Button(this).apply {
                setText(R.string.delete)
                setOnClickListener {
                    Db.get(this@AboutMeActivity).deleteFact(fact.id)
                    render()
                }
            })
            list.addView(row)
        }
    }
}
