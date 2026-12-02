package org.eldercompanion.app.healthcare

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(ReminderScheduler.EXTRA_REMINDER_ID) ?: return
        val ownerId = intent.getStringExtra(ReminderScheduler.EXTRA_OWNER_ID) ?: return
        val isSnooze = intent.getBooleanExtra(ReminderScheduler.EXTRA_IS_SNOOZE, false)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = HealthcareDatabase.getInstance(context).healthcareDao()
                val reminder = dao.getReminderForOwner(reminderId, ownerId) ?: return@launch
                if (!reminder.enabled) return@launch
                ReminderNotifications.showReminderNotification(context, reminder)
                if (!isSnooze && (reminder.recurrence == "daily" || reminder.recurrence == "weekly")) {
                    ReminderScheduler.schedule(context, reminder, System.currentTimeMillis() + 60_000L)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
