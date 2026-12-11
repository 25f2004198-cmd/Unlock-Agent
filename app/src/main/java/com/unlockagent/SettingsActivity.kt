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
import android.app.TimePickerDialog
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
    private lateinit var btnMic: Button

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
        btnMic = findViewById(R.id.btn_mic)
        findViewById<Button>(R.id.btn_accessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btn_restricted).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        btnMic.setOnClickListener {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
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
        setupRoutine()
        findViewById<Button>(R.id.btn_insights).setOnClickListener {
            startActivity(Intent(this, InsightsActivity::class.java))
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
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        setStep(btnMic, mic, R.string.btn_mic)
        val strong = LockGuardService.isEnabled(this)
        setStep(findViewById(R.id.btn_accessibility), strong, R.string.btn_accessibility)
        // The standard version has no accessibility lock: hide its setup.
        val hasStrongLock = resources.getBoolean(R.bool.strong_lock)
        findViewById<Button>(R.id.btn_accessibility).visibility =
            if (hasStrongLock) android.view.View.VISIBLE else android.view.View.GONE
        val helpVisibility = if (strong || !hasStrongLock) android.view.View.GONE else android.view.View.VISIBLE
        findViewById<TextView>(R.id.accessibility_help).visibility = helpVisibility
        findViewById<Button>(R.id.btn_restricted).visibility = helpVisibility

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

    // --- Routine: bedtime and focus hours (from tomorrow), morning check-in ---

    /** The schedule a new change starts from: the pending one if there is one. */
    private fun baseHours() = Schedule.pending(this) ?: Schedule.current(this)

    private fun pickTime(initial: Int, titleRes: Int, then: (Int) -> Unit) {
        val start = if (initial == Schedule.OFF) 9 * 60 else initial
        TimePickerDialog(this, { _, h, m -> then(h * 60 + m) }, start / 60, start % 60, true).apply {
            setTitle(titleRes)
            show()
        }
    }

    private fun setupRoutine() {
        findViewById<Button>(R.id.btn_bedtime).setOnClickListener {
            val h = baseHours()
            pickTime(h.nightStart, R.string.pick_bedtime_start) { s ->
                pickTime(h.nightEnd, R.string.pick_bedtime_end) { e ->
                    Schedule.scheduleChange(this, h.copy(nightStart = s, nightEnd = e))
                    refreshRoutine()
                }
            }
        }
        findViewById<Button>(R.id.btn_focus).setOnClickListener {
            val h = baseHours()
            pickTime(h.focusStart, R.string.pick_focus_start) { s ->
                pickTime(if (h.focusEnd == Schedule.OFF) s + 3 * 60 else h.focusEnd, R.string.pick_focus_end) { e ->
                    Schedule.scheduleChange(this, h.copy(focusStart = s, focusEnd = e % (24 * 60)))
                    refreshRoutine()
                }
            }
        }
        findViewById<Button>(R.id.btn_focus_off).setOnClickListener {
            Schedule.scheduleChange(this, baseHours().copy(focusStart = Schedule.OFF, focusEnd = Schedule.OFF))
            refreshRoutine()
        }
        findViewById<Button>(R.id.btn_routine_cancel).setOnClickListener {
            Schedule.cancelPending(this)
            refreshRoutine()
        }
        findViewById<Button>(R.id.btn_checkin).setOnClickListener {
            pickTime(Checkin.time(this).takeIf { it != Schedule.OFF } ?: (7 * 60 + 30), R.string.pick_checkin) { t ->
                Checkin.setTime(this, t)
                refreshRoutine()
            }
        }
        findViewById<Button>(R.id.btn_checkin_off).setOnClickListener {
            Checkin.setTime(this, Schedule.OFF)
            refreshRoutine()
        }
        listOf(
            R.id.btn_nudge_heads_up to Nudges.Kind.HEADS_UP,
            R.id.btn_nudge_evening to Nudges.Kind.EVENING,
            R.id.btn_nudge_weekly to Nudges.Kind.WEEKLY,
        ).forEach { (id, kind) ->
            findViewById<Button>(id).setOnClickListener {
                Nudges.setEnabled(this, kind, !Nudges.enabled(this, kind))
                refreshRoutine()
            }
        }
        refreshRoutine()
    }

    private fun refreshRoutine() {
        val now = Schedule.current(this)
        val pending = Schedule.pending(this)
        fun range(a: Int, b: Int) = if (a == Schedule.OFF) getString(R.string.off) else "${Schedule.format(a)}–${Schedule.format(b)}"
        findViewById<Button>(R.id.btn_bedtime).text = getString(R.string.bedtime_label, range(now.nightStart, now.nightEnd))
        findViewById<Button>(R.id.btn_focus).text = getString(R.string.focus_label, range(now.focusStart, now.focusEnd))
        val shown = pending ?: now
        findViewById<Button>(R.id.btn_focus_off).visibility =
            if (shown.focusStart != Schedule.OFF) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<Button>(R.id.btn_routine_cancel).visibility =
            if (pending != null) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<TextView>(R.id.routine_status).text = if (pending != null) {
            getString(R.string.routine_pending, range(pending.nightStart, pending.nightEnd), range(pending.focusStart, pending.focusEnd))
        } else {
            getString(R.string.routine_help)
        }
        val checkin = Checkin.time(this)
        findViewById<Button>(R.id.btn_checkin).text =
            getString(R.string.checkin_label, if (checkin == Schedule.OFF) getString(R.string.off) else Schedule.format(checkin))
        findViewById<Button>(R.id.btn_checkin_off).visibility =
            if (checkin != Schedule.OFF) android.view.View.VISIBLE else android.view.View.GONE
        fun onOff(kind: Nudges.Kind) = getString(if (Nudges.enabled(this, kind)) R.string.on else R.string.off)
        findViewById<Button>(R.id.btn_nudge_heads_up).text = getString(R.string.nudge_heads_up, onOff(Nudges.Kind.HEADS_UP))
        findViewById<Button>(R.id.btn_nudge_evening).text = getString(R.string.nudge_evening, onOff(Nudges.Kind.EVENING))
        findViewById<Button>(R.id.btn_nudge_weekly).text = getString(R.string.nudge_weekly, onOff(Nudges.Kind.WEEKLY))
    }

    private fun setStep(button: Button, done: Boolean, label: Int) {
        button.isEnabled = !done
        button.text = if (done) getString(R.string.step_done, getString(label)) else getString(label)
    }

    private companion object {
        const val REQ_NOTIFICATIONS = 1
        const val REQ_MIC = 2
    }
}
