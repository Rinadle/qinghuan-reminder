package com.qinghuan.reminder.alarm

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import com.qinghuan.reminder.data.ReminderStore
import com.qinghuan.reminder.model.ReminderTask

object AlarmScheduler {

    const val CHANNEL_CALL = "qinghuan_call_high"
    const val CHANNEL_SMS = "qinghuan_sms_medium"
    const val CHANNEL_LOW = "qinghuan_gentle_low"
    const val CHANNEL_SILENT = "qinghuan_quiet_silent"

    const val EXTRA_TASK_ID = "extra_task_id"
    const val EXTRA_IS_EARLY = "extra_is_early"

    fun ensureNotificationChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val callChannel = NotificationChannel(
            CHANNEL_CALL,
            "轻唤 · 紧急来电提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "用于「一定要叫醒我」全屏模拟来电提醒"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 420, 220, 420, 480)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }

        val smsChannel = NotificationChannel(
            CHANNEL_SMS,
            "轻唤 · 重点短信提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "用于「重点提醒我」顶部横幅与三连短震"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 180, 100, 180, 100, 220)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }

        val lowChannel = NotificationChannel(
            CHANNEL_LOW,
            "轻唤 · 轻声提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "用于日常轻声提示与提前 5 分钟预警"
        }

        val silentChannel = NotificationChannel(
            CHANNEL_SILENT,
            "轻唤 · 夜间免打扰静音",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "夜间免打扰时段静默弹出，不响铃不震动"
            setSound(null, null)
            enableVibration(false)
        }

        nm.createNotificationChannels(listOf(callChannel, smsChannel, lowChannel, silentChannel))
    }

    fun scheduleTask(context: Context, task: ReminderTask) {
        cancelTask(context, task.id)
        if (task.done) return

        val now = System.currentTimeMillis()
        if (task.dueAt > now) {
            scheduleExact(context, task.id, task.dueAt, isEarly = false)
        }

        val earlyTime = task.dueAt - 5 * 60 * 1000L
        if (task.earlyWarn && !task.earlyTriggered && earlyTime > now + 15_000L) {
            scheduleExact(context, task.id, earlyTime, isEarly = true)
        }
    }

    fun cancelTask(context: Context, taskId: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildPendingIntent(context, taskId, isEarly = false))
        am.cancel(buildPendingIntent(context, taskId, isEarly = true))
    }

    fun rescheduleAll(context: Context) {
        val store = ReminderStore(context)
        store.loadTasks().filter { !it.done }.forEach { scheduleTask(context, it) }
    }

    private fun scheduleExact(context: Context, taskId: String, triggerAtMillis: Long, isEarly: Boolean) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = buildPendingIntent(context, taskId, isEarly)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        }
    }

    private fun buildPendingIntent(context: Context, taskId: String, isEarly: Boolean): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_IS_EARLY, isEarly)
        }
        val reqCode = (taskId.hashCode() and 0x0FFFFFFF) + if (isEarly) 1000000 else 0
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
