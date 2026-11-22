package com.unlockagent

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets

object Ui {
    /**
     * On Android 11+ draw edge-to-edge and pad [root] by the system bars and keyboard,
     * so content isn't hidden behind them (required for Android 15). Older versions
     * use the classic layout with adjustResize.
     */
    fun fitSystemBars(activity: Activity, root: View) {
        if (Build.VERSION.SDK_INT < 30) return
        activity.window.setDecorFitsSystemWindows(false)
        val l = root.paddingLeft
        val t = root.paddingTop
        val r = root.paddingRight
        val b = root.paddingBottom
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(l + bars.left, t + bars.top, r + bars.right, b + bars.bottom)
            WindowInsets.CONSUMED
        }
    }

    fun dp(activity: Activity, value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
}
