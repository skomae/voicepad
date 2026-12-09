package com.voicepad.app.tasks

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.voicepad.app.MainActivity
import com.voicepad.app.R
import com.voicepad.app.VoicePadApplication
import com.voicepad.app.data.NoteStore

/**
 * Reminders you set from a pinned note's tasks: an alarm that posts a
 * notification at the time. Exact when the phone allows exact alarms, otherwise
 * within a few minutes (Android's inexact window); nothing is ever set without
 * your tap. Alarms don't survive a restart, so [ReminderReceiver] sets them again
 * after boot from what the notes saved.
 */
object TaskReminders {
    const val CHANNEL_ID = "reminders"
    private const val EXTRA_NOTE = "noteId"
    private const val EXTRA_TASK = "taskId"
    private const val EXTRA_TEXT = "text"
    const val ACTION_FIRE = "com.voicepad.app.REMINDER"

    fun schedule(context: Context, noteId: String, taskId: String, text: String, at: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context, noteId, taskId, text)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } else {
            alarms.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, pending)
        }
    }

    fun cancel(context: Context, noteId: String, taskId: String) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.cancel(pendingIntent(context, noteId, taskId, ""))
    }

    /** Sets again every reminder still in the future (after a restart, alarms are gone). */
    fun restoreAll(context: Context, store: NoteStore) {
        val now = System.currentTimeMillis()
        for (note in store.notes.value) {
            for (task in note.extraction?.items.orEmpty()) {
                val at = task.reminderAt ?: continue
                if (at > now && !task.done && !task.dismissed) schedule(context, note.id, task.id, task.text, at)
            }
        }
    }

    private fun pendingIntent(context: Context, noteId: String, taskId: String, text: String): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_FIRE)
            // The data makes each task's alarm its own: extras alone don't tell PendingIntents apart.
            .setData(android.net.Uri.parse("voicepad://reminder/$noteId/$taskId"))
            .putExtra(EXTRA_NOTE, noteId)
            .putExtra(EXTRA_TASK, taskId)
            .putExtra(EXTRA_TEXT, text)
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun post(context: Context, intent: Intent) {
        val text = intent.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return
        val taskId = intent.getStringExtra(EXTRA_TASK) ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders you set from a pinned note"
            },
        )
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle("Reminder")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Posting needs the notification permission, which the app asks for to record.
        runCatching { manager.notify(taskId.hashCode(), notification) }
    }

    /** How late an inexact reminder may come, when the phone won't allow exact alarms. */
    private const val WINDOW_MS = 5 * 60_000L
}

/** Posts a reminder when its alarm goes off, and sets the saved ones again after a restart. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TaskReminders.ACTION_FIRE -> TaskReminders.post(context, intent)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val app = context.applicationContext as? VoicePadApplication ?: return
                TaskReminders.restoreAll(context, app.controller.store)
            }
        }
    }
}
