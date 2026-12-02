package org.eldercompanion.app.healthcare

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import org.eldercompanion.app.MainActivity
import org.eldercompanion.app.R

internal object ReminderNotifications {
    const val CHANNEL_ID = "medicine_reminders"
    const val ACTION_TAKEN = "org.eldercompanion.app.healthcare.ACTION_TAKEN"
    const val ACTION_SNOOZE = "org.eldercompanion.app.healthcare.ACTION_SNOOZE"
    const val ACTION_SKIP = "org.eldercompanion.app.healthcare.ACTION_SKIP"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.reminder_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    fun showReminderNotification(context: Context, reminder: ReminderEntity) {
        if (!ReminderScheduler.hasNotificationPermission(context)) return
        ensureChannel(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            reminder.alarmRequestCode,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Lock-screen safe public notification: never exposes medication name on locked screen
        val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_companion)
            .setContentTitle(context.getString(R.string.reminder_notification_public_title))
            .setContentText(context.getString(R.string.reminder_notification_public_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()

        val takenIntent = actionPendingIntent(context, reminder, ACTION_TAKEN, reminder.alarmRequestCode + 1)
        val snoozeIntent = actionPendingIntent(context, reminder, ACTION_SNOOZE, reminder.alarmRequestCode + 2)
        val skipIntent = actionPendingIntent(context, reminder, ACTION_SKIP, reminder.alarmRequestCode + 3)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_companion)
            .setContentTitle(context.getString(R.string.reminder_notification_title, reminder.medicineName))
            .setContentText(
                reminder.instructions?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.reminder_notification_body, reminder.reminderTime),
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setContentIntent(openAppIntent)
            .setAutoCancel(false)
            .addAction(0, context.getString(R.string.action_taken), takenIntent)
            .addAction(0, context.getString(R.string.action_snooze), snoozeIntent)
            .addAction(0, context.getString(R.string.action_skip), skipIntent)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(reminder.alarmRequestCode, notification)
    }

    fun cancelNotification(context: Context, alarmRequestCode: Int) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(alarmRequestCode)
    }

    private fun actionPendingIntent(
        context: Context,
        reminder: ReminderEntity,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, ReminderActionReceiver::class.java).apply {
            this.action = action
            data = Uri.parse("eldercompanion://reminder-action/${reminder.id}/$action")
            putExtra(ReminderScheduler.EXTRA_REMINDER_ID, reminder.id)
            putExtra(ReminderScheduler.EXTRA_OWNER_ID, reminder.ownerId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
