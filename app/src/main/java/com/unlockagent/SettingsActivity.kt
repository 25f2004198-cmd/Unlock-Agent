package com.unlockagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast

/** API key, one-time permissions, and links to the chat and the about-me list. */
class SettingsActivity : Activity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(ThemePref.wrap(newBase))

    private lateinit var status: TextView
    private lateinit var keyInput: EditText
    private lateinit var keyStatus: TextView
    private lateinit var btnOverlay: Button
    private lateinit var btnNotifications: Button
    private lateinit var btnBattery: Button
    private lateinit var btnUsage: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        Ui.fitSystemBars(this, findViewById(R.id.root))
        status = findViewById(R.id.status)
        keyInput = findViewById(R.id.key_input)
        keyStatus = findViewById(R.id.key_status)
        btnOverlay = findViewById(R.id.btn_overlay)
        btnNotifications = findViewById(R.id.btn_notifications)
        btnBattery = findViewById(R.id.btn_battery)
        btnUsage = findViewById(R.id.btn_usage)
        showVersion()

        findViewById<Button>(R.id.btn_save_key).setOnClickListener {
            AppPrefs.setApiKey(this, keyInput.text.toString())
            keyInput.setText("")
            Toast.makeText(this, R.string.key_saved, Toast.LENGTH_SHORT).show()
            refresh()
        }
        btnOverlay.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        btnNotifications.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
            }
        }
        btnBattery.setOnClickListener {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        btnUsage.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        val appearance = findViewById<RadioGroup>(R.id.appearance)
        appearance.check(
            when (ThemePref.mode(this)) {
                ThemePref.LIGHT -> R.id.appearance_light
                ThemePref.SYSTEM -> R.id.appearance_system
                else -> R.id.appearance_dark
            }
        )
        appearance.setOnCheckedChangeListener { _, id ->
            val mode = when (id) {
                R.id.appearance_light -> ThemePref.LIGHT
                R.id.appearance_system -> ThemePref.SYSTEM
                else -> ThemePref.DARK
            }
            if (mode != ThemePref.mode(this)) {
                ThemePref.setMode(this, mode)
                recreate() // the chat and the lock pick it up the next time they open
            }
        }
        findViewById<Button>(R.id.btn_instructions).setOnClickListener {
            startActivity(Intent(this, InstructionsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_distracting).setOnClickListener {
            startActivity(Intent(this, DistractingAppsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_diagnostics).setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_test_lock).setOnClickListener {
            UnlockService.testLock(this)
        }
        findViewById<Button>(R.id.btn_about_me).setOnClickListener {
            startActivity(Intent(this, AboutMeActivity::class.java))
        }
        findViewById<Button>(R.id.btn_simulate_timer).setOnClickListener {
            startActivity(ChatActivity.timerEndedIntent(this))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun refresh() {
        val key = AppPrefs.apiKey(this)
        keyStatus.text = if (key == null) {
            getString(R.string.key_missing)
        } else {
            getString(R.string.key_present, Agent.provider(key).label, key.takeLast(4))
        }

        val overlay = Settings.canDrawOverlays(this)
        val notifications = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val usage = ScreenTime.hasAccess(this)

        setStep(btnOverlay, overlay, R.string.btn_overlay)
        setStep(btnNotifications, notifications, R.string.btn_notifications)
        setStep(btnBattery, battery, R.string.btn_battery)
        setStep(btnUsage, usage, R.string.btn_usage)

        UnlockService.start(this)
        status.setText(
            when {
                key == null -> R.string.status_need_key
                !overlay -> R.string.status_need_overlay
                else -> R.string.status_ready
            }
        )
    }

    /** Shows the build number so it's easy to tell which APK is installed. */
    private fun showVersion() {
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageInfo(packageName, 0)
        val build = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
        findViewById<TextView>(R.id.version).text = getString(R.string.version_label, build, info.versionName)
    }

    private fun setStep(button: Button, done: Boolean, label: Int) {
        button.isEnabled = !done
        button.text = if (done) getString(R.string.step_done, getString(label)) else getString(label)
    }

    private companion object {
        const val REQ_NOTIFICATIONS = 1
    }
}
