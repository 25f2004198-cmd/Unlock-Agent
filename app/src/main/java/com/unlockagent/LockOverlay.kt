package com.unlockagent

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager

/**
 * The hard lock: the agent chat in a full-screen window drawn over every app
 * ("Display over other apps"). Home, Back and Recents don't remove it; only the
 * agent's decision or the fail-open countdown do.
 */
class LockOverlay(
    private val context: Context,
    private val onEnd: (ChatController.Outcome) -> Unit,
    /** TYPE_ACCESSIBILITY_OVERLAY from the accessibility lock, else TYPE_APPLICATION_OVERLAY. */
    private val windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var controller: ChatController? = null
    private var attached = false

    val isShowing: Boolean get() = controller != null

    /** Shows the lock and starts a new conversation (also when it's already showing). */
    fun show(trigger: String) {
        val c = controller ?: create()
        attach()
        c.startSession(trigger, fromUnlock = trigger == ContextBuilder.TRIGGER_UNLOCK)
    }

    /** Takes the lock off the screen without ending the conversation (during a call). */
    fun suspend() {
        if (!attached) return
        controller?.let { wm.removeView(it.root) }
        attached = false
    }

    /** Puts a suspended lock back. */
    fun resume() {
        if (controller != null) attach()
    }

    /** Removes the lock and ends the conversation. */
    fun hide() {
        suspend()
        controller?.destroy()
        controller = null
    }

    private fun create(): ChatController {
        // Built each time the lock appears, so it follows the current Appearance setting.
        val themed = ContextThemeWrapper(ThemePref.wrap(context), R.style.AppTheme)
        val view = LayoutInflater.from(themed).inflate(R.layout.activity_chat, null)
        Ui.fitOverlay(view)
        val c = ChatController(themed, view, lockMode = true, host = object : ChatController.Host {
            override fun openSettings() = Unit // no way into Settings from the lock

            override fun end(outcome: ChatController.Outcome) {
                hide()
                onEnd(outcome)
            }
        })
        controller = c
        return c
    }

    private fun attach() {
        val c = controller ?: return
        if (attached) return
        try {
            wm.addView(c.root, params())
            attached = true
        } catch (e: Exception) {
            // Without "Display over other apps" there is no lock: fail open.
            Log.e(TAG, "Could not show the lock", e)
            hide()
        }
    }

    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        windowType,
        // Focusable and touchable (no NOT_FOCUSABLE flag): it takes the keyboard and every touch.
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.OPAQUE,
    ).apply {
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) {
            // Cover the whole screen; the view pads itself for the bars and keyboard.
            fitInsetsTypes = 0
        }
        title = "Essence lock"
    }

    private companion object {
        const val TAG = "LockOverlay"
    }
}
