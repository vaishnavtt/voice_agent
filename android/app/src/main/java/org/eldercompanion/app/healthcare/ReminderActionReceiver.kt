package org.eldercompanion.app.healthcare

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_ID) ?: return
        val ownerId = intent.getStringExtra(ReminderScheduler.EXTRA_OWNER_ID) ?: return
        if (ReminderNotifications.signedInOwner != ownerId) return
        val actionName = when (intent.action) {
            ReminderNotifications.ACTION_TAKEN -> "taken"
            ReminderNotifications.ACTION_SNOOZE -> "snoozed"
            ReminderNotifications.ACTION_SKIP -> "skipped"
            else -> return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = HealthcareDatabase.getInstance(context).healthcareDao()
                val reminder = dao.getReminderForOwner(reminderId, ownerId) ?: return@launch
                if (ReminderNotifications.signedInOwner != ownerId) return@launch
                dao.insertEvent(
                    ReminderEventEntity(
                        id = UUID.randomUUID().toString(),
                        ownerId = reminder.ownerId,
                        reminderId = reminder.id,
                        action = actionName,
                        recordedAtMillis = System.currentTimeMillis(),
                    ),
                )
                ReminderNotifications.cancelNotification(context, reminder.alarmRequestCode)
                if (actionName == "snoozed" && reminder.enabled) {
                    ReminderScheduler.scheduleSnooze(context, reminder)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
