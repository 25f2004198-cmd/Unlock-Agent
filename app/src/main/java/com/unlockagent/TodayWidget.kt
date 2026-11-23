package com.unlockagent

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home-screen widget: today's target, dopamine used of the budget, and unlocks. */
class TodayWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }

    companion object {
        /** Call after anything the widget shows changes. */
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))
                if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
            } catch (e: Exception) {
                // A widget problem must never break the app.
            }
        }

        private fun views(context: Context): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_today)
            v.setTextViewText(R.id.widget_target, AppPrefs.target(context) ?: context.getString(R.string.widget_no_target))
            val used = AppPrefs.dopamineUsedMinutes(context)
            val budget = AppPrefs.budgetMinutes(context)
            v.setTextViewText(
                R.id.widget_dopamine,
                if (budget != null) context.getString(R.string.widget_dopamine, used, budget)
                else context.getString(R.string.widget_dopamine_no_budget, used)
            )
            v.setTextViewText(R.id.widget_unlocks, context.getString(R.string.widget_unlocks, AppPrefs.unlocksToday(context)))
            val open = PendingIntent.getActivity(
                context, 9, Intent(context, ChatActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            v.setOnClickPendingIntent(R.id.widget_root, open)
            return v
        }
    }
}
