package com.unlockagent

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView

/** Choose which apps end a task window early. Ticked apps are listed first. */
class DistractingAppsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_me) // same simple scrolling list layout
        Ui.fitSystemBars(this, findViewById(R.id.root))
        findViewById<TextView>(R.id.list_title).setText(R.string.distracting_title)
        val list = findViewById<LinearLayout>(R.id.facts_list)

        list.addView(TextView(this).apply {
            setText(R.string.distracting_help)
            textSize = 14f
            setTextColor(getColor(R.color.muted))
            setPadding(0, 0, 0, Ui.dp(this@DistractingAppsActivity, 12))
        })

        val selected = DistractingApps.selected(this).toMutableSet()
        val apps = DistractingApps.launchableApps(this).sortedByDescending { it.pkg in selected }
        apps.forEach { app ->
            list.addView(CheckBox(this).apply {
                text = app.label
                textSize = 16f
                isChecked = app.pkg in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected += app.pkg else selected -= app.pkg
                    DistractingApps.setSelected(this@DistractingAppsActivity, selected)
                }
            })
        }
    }
}
