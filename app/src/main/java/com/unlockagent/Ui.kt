package com.unlockagent

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

object Ui {
    /**
     * On Android 11+ draw edge-to-edge and pad [root] by the system bars and keyboard,
     * so content isn't hidden behind them (required for Android 15). Older versions
     * use the classic layout with adjustResize.
     */
    fun fitSystemBars(activity: Activity, root: View) {
        if (Build.VERSION.SDK_INT < 30) return
        activity.window.setDecorFitsSystemWindows(false)
        padForInsets(root)
    }

    /** For the lock overlay, which has no activity window: pad by system bars and keyboard. */
    fun fitOverlay(root: View) {
        padForInsets(root)
        if (Build.VERSION.SDK_INT >= 30) {
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    // Dark status/navigation icons on the light background.
                    val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    val value = if (ThemePref.isDark(v.context)) 0 else mask
                    v.windowInsetsController?.setSystemBarsAppearance(value, mask)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    private fun padForInsets(root: View) {
        val l = root.paddingLeft
        val t = root.paddingTop
        val r = root.paddingRight
        val b = root.paddingBottom
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(l + bars.left, t + bars.top, r + bars.right, b + bars.bottom)
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    l + insets.systemWindowInsetLeft, t + insets.systemWindowInsetTop,
                    r + insets.systemWindowInsetRight, b + insets.systemWindowInsetBottom,
                )
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }
    }

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
