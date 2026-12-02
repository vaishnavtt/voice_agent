package org.eldercompanion.app.healthcare

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
            )
        ) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = HealthcareDatabase.getInstance(context).healthcareDao()
                val reminders = dao.getAllEnabledReminders()
                val now = System.currentTimeMillis()
                for (reminder in reminders) {
                    ReminderScheduler.schedule(context, reminder, now)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
