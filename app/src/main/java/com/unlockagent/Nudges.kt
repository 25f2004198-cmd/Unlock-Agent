package com.unlockagent

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Timed nudges (notifications that open the chat or Insights):
 * - a heads-up 5 minutes before your hardest hour (from the last week's unlocks),
 * - the evening review, 30 minutes before bedtime,
 * - the weekly reflection, Sunday evening.
 */
object Nudges {
    enum class Kind(val key: String, val code: Int, val trigger: String?) {
        HEADS_UP("heads_up", 11, "danger_zone"),
        EVENING("evening", 12, "evening_review"),
        WEEKLY("weekly", 13, null),
    }

    private const val FILE = "nudges"
    private const val CHANNEL_ID = "nudges"

    fun enabled(context: Context, kind: Kind): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(kind.key, true)

    fun setEnabled(context: Context, kind: Kind, on: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(kind.key, on).apply()
        Thread { runCatching { schedule(context.applicationContext, kind) } }.start() // reads usage stats
    }

    fun scheduleAll(context: Context) = Kind.values().forEach { schedule(context, it) }

    /** The hardest hour of the last week (most unlocks), or null without enough data. */
    fun hardestHour(context: Context): Int? {
        val days = Patterns.lastDays(context, 7)
        if (days.count { it.unlocks > 0 } < 3) return null
        val hourly = IntArray(24).also { h -> days.forEach { d -> d.hourly.forEachIndexed { i, c -> h[i] += c } } }
        return hourly.withIndex().maxByOrNull { it.value }?.takeIf { it.value > 0 }?.index
    }

    fun schedule(context: Context, kind: Kind) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(context, kind)
        am.cancel(pi)
        if (!enabled(context, kind)) return
        val now = LocalDateTime.now()
        val next: LocalDateTime = when (kind) {
            Kind.HEADS_UP -> {
                val hour = runCatching { hardestHour(context) }.getOrNull() ?: return
                nextAt(LocalTime.of(hour, 0).minusMinutes(5), now)
            }
            Kind.EVENING -> {
                val bed = Schedule.current(context).nightStart
                nextAt(LocalTime.of(bed / 60, bed % 60).minusMinutes(30), now)
            }
            Kind.WEEKLY -> {
                var t = LocalDate.now().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).atTime(19, 0)
                if (!t.isAfter(now)) t = t.plusWeeks(1)
                t
            }
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
    }

    private fun nextAt(time: LocalTime, now: LocalDateTime): LocalDateTime {
        val today = LocalDate.now().atTime(time)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    private fun pending(context: Context, kind: Kind): PendingIntent = PendingIntent.getBroadcast(
        context, kind.code, Intent(context, NudgeReceiver::class.java).putExtra("kind", kind.key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun notify(context: Context, kind: Kind) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.nudges_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val (title, text) = when (kind) {
            Kind.HEADS_UP -> {
                val h = hardestHour(context) ?: return
                context.getString(R.string.heads_up_title) to
                    context.getString(R.string.heads_up_text, "%02d:00–%02d:00".format(h, (h + 1) % 24))
            }
            Kind.EVENING -> context.getString(R.string.evening_title) to context.getString(R.string.evening_text)
            Kind.WEEKLY -> context.getString(R.string.weekly_title) to context.getString(R.string.weekly_text)
        }
        val intent = if (kind.trigger != null) {
            ChatActivity.triggerIntent(context, kind.trigger)
        } else {
            Intent(context, InsightsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val open = PendingIntent.getActivity(
            context, kind.code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            100 + kind.code,
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}

class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = Nudges.Kind.values().firstOrNull { it.key == intent.getStringExtra("kind") } ?: return
        val pending = goAsync()
        Thread {
            try {
                Nudges.notify(context, kind)
                Nudges.schedule(context, kind) // the next one
            } finally {
                pending.finish()
            }
        }.start()
    }
}
