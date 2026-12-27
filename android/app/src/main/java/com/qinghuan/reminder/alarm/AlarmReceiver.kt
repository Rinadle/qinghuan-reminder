package com.qinghuan.reminder.alarm

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.qinghuan.reminder.R
import com.qinghuan.reminder.data.ReminderStore
import com.qinghuan.reminder.ui.IncomingCallActivity
import com.qinghuan.reminder.ui.MainActivity
import com.qinghuan.reminder.util.NaturalTimeParser

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        AlarmScheduler.ensureNotificationChannels(context)
        val taskId = intent.getStringExtra(AlarmScheduler.EXTRA_TASK_ID) ?: return
        val isEarly = intent.getBooleanExtra(AlarmScheduler.EXTRA_IS_EARLY, false)

        val store = ReminderStore(context)
        val task = store.findTask(taskId) ?: return
        if (task.done) return

        val settings = store.loadSettings()
        val quietNow = NaturalTimeParser.isInQuietHours(settings)

        if (isEarly) {
            task.earlyTriggered = true
            store.updateTask(task)
            val channel = if (quietNow) AlarmScheduler.CHANNEL_SILENT else AlarmScheduler.CHANNEL_LOW
            postNotification(
                context = context,
                notifyId = (taskId.hashCode() and 0x0FFFFFFF) + 5000,
                channelId = channel,
                title = "5 分钟后：${task.title}",
                content = "将于 ${NaturalTimeParser.formatDisplayTime(task.dueAt)} 正式提醒",
                isHighCall = false,
                taskId = taskId
            )
            return
        }

        task.triggered = true
        store.updateTask(task)

        when (task.level) {
            "high" -> {
                // 最高级「一定要叫醒我」：突破夜间免打扰，拉起全屏锁屏模拟来电界面
                val callIntent = Intent(context, IncomingCallActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(AlarmScheduler.EXTRA_TASK_ID, task.id)
                }
                val fullScreenPi = PendingIntent.getActivity(
                    context,
                    taskId.hashCode() and 0x0FFFFFFF,
                    callIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val notePreview = task.note.replace("\n", " · ").ifEmpty { "点击接听或延迟提醒" }
                val notification = NotificationCompat.Builder(context, AlarmScheduler.CHANNEL_CALL)
                    .setSmallIcon(R.drawable.ic_notification_bell)
                    .setContentTitle("${settings.callerName}：${task.title}")
                    .setContentText(notePreview)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setFullScreenIntent(fullScreenPi, true)
                    .setAutoCancel(true)
                    .build()

                nm.notify(taskId.hashCode() and 0x0FFFFFFF, notification)

                try {
                    context.startActivity(callIntent)
                } catch (_: Exception) {
                    // Android 10+ 后台由 FullScreenIntent 通知直接全屏唤起
                }
            }
            "medium" -> {
                val channel = if (quietNow) AlarmScheduler.CHANNEL_SILENT else AlarmScheduler.CHANNEL_SMS
                val notePreview = task.note.replace("\n", " / ").ifEmpty { "重点提醒时间到了" }
                postNotification(
                    context = context,
                    notifyId = taskId.hashCode() and 0x0FFFFFFF,
                    channelId = channel,
                    title = if (quietNow) "轻唤（夜间静音）· ${task.title}" else "轻唤 · 重点提醒：${task.title}",
                    content = notePreview,
                    isHighCall = false,
                    taskId = taskId
                )
            }
            else -> {
                val channel = if (quietNow) AlarmScheduler.CHANNEL_SILENT else AlarmScheduler.CHANNEL_LOW
                val notePreview = task.note.replace("\n", " / ").ifEmpty { "轻声提醒时间到了" }
                postNotification(
                    context = context,
                    notifyId = taskId.hashCode() and 0x0FFFFFFF,
                    channelId = channel,
                    title = task.title,
                    content = notePreview,
                    isHighCall = false,
                    taskId = taskId
                )
            }
        }
    }

    private fun postNotification(
        context: Context,
        notifyId: Int,
        channelId: String,
        title: String,
        content: String,
        isHighCall: Boolean,
        taskId: String
    ) {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AlarmScheduler.EXTRA_TASK_ID, taskId)
        }
        val pi = PendingIntent.getActivity(
            context,
            notifyId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val priority = if (channelId == AlarmScheduler.CHANNEL_SMS || isHighCall) {
            NotificationCompat.PRIORITY_HIGH
        } else {
            NotificationCompat.PRIORITY_DEFAULT
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_bell)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setPriority(priority)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifyId, notification)
    }
}
