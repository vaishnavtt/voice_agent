package org.eldercompanion.app.healthcare

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal enum class ScheduleStatus {
    SCHEDULED_EXACT,
    DISABLED_NOT_SCHEDULED,
    REMOVED_ON_DEVICE,
    EXACT_ALARM_PERMISSION_DENIED,
    NOTIFICATION_PERMISSION_DENIED,
    INVALID_SCHEDULE,
}

internal data class ScheduleResult(
    val status: ScheduleStatus,
    val triggerAtMillis: Long? = null,
) {
    val isScheduled: Boolean get() = status == ScheduleStatus.SCHEDULED_EXACT
}

internal object ReminderScheduler {
    const val EXTRA_REMINDER_ID = "extra_reminder_id"
    const val EXTRA_OWNER_ID = "extra_owner_id"
    const val EXTRA_IS_SNOOZE = "extra_is_snooze"
    const val DEFAULT_SNOOZE_MINUTES = 10L

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun schedule(context: Context, reminder: ReminderEntity, nowMillis: Long = System.currentTimeMillis()): ScheduleResult {
        if (!reminder.enabled) {
            cancel(context, reminder)
            return ScheduleResult(ScheduleStatus.DISABLED_NOT_SCHEDULED)
        }
        if (!hasNotificationPermission(context)) {
            return ScheduleResult(ScheduleStatus.NOTIFICATION_PERMISSION_DENIED)
        }
        if (!canScheduleExactAlarms(context)) {
            return ScheduleResult(ScheduleStatus.EXACT_ALARM_PERMISSION_DENIED)
        }
        val triggerMillis = computeNextTriggerMillis(
            dateStr = reminder.reminderDate,
            timeStr = reminder.reminderTime,
            timezone = reminder.timezone,
            recurrence = reminder.recurrence,
            nowMillis = nowMillis,
        ) ?: return ScheduleResult(ScheduleStatus.INVALID_SCHEDULE)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildAlarmPendingIntent(context, reminder.id, reminder.ownerId, reminder.alarmRequestCode, false)
        return try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
            ScheduleResult(ScheduleStatus.SCHEDULED_EXACT, triggerMillis)
        } catch (_: SecurityException) {
            ScheduleResult(ScheduleStatus.EXACT_ALARM_PERMISSION_DENIED)
        }
    }

    fun scheduleSnooze(
        context: Context,
        reminder: ReminderEntity,
        snoozeMinutes: Long = DEFAULT_SNOOZE_MINUTES,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduleResult {
        if (!hasNotificationPermission(context)) {
            return ScheduleResult(ScheduleStatus.NOTIFICATION_PERMISSION_DENIED)
        }
        if (!canScheduleExactAlarms(context)) {
            return ScheduleResult(ScheduleStatus.EXACT_ALARM_PERMISSION_DENIED)
        }
        val triggerMillis = nowMillis + snoozeMinutes * 60_000L
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val snoozeCode = reminder.alarmRequestCode xor 0x40000000
        val pendingIntent = buildAlarmPendingIntent(context, reminder.id, reminder.ownerId, snoozeCode, true)
        return try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
            ScheduleResult(ScheduleStatus.SCHEDULED_EXACT, triggerMillis)
        } catch (_: SecurityException) {
            ScheduleResult(ScheduleStatus.EXACT_ALARM_PERMISSION_DENIED)
        }
    }

    fun cancel(context: Context, reminder: ReminderEntity) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val mainIntent = buildAlarmPendingIntent(context, reminder.id, reminder.ownerId, reminder.alarmRequestCode, false)
        val snoozeIntent = buildAlarmPendingIntent(context, reminder.id, reminder.ownerId, reminder.alarmRequestCode xor 0x40000000, true)
        alarmManager.cancel(mainIntent)
        alarmManager.cancel(snoozeIntent)
        mainIntent.cancel()
        snoozeIntent.cancel()
    }

    fun computeNextTriggerMillis(
        dateStr: String,
        timeStr: String,
        timezone: String,
        recurrence: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long? = runCatching {
        val zone = ZoneId.of(timezone)
        val localDate = LocalDate.parse(dateStr)
        val localTime = LocalTime.parse(timeStr)
        var target = ZonedDateTime.of(localDate, localTime, zone)
        if (recurrence == "daily") {
            val nowZoned = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)
            if (!target.isAfter(nowZoned)) {
                target = ZonedDateTime.of(nowZoned.toLocalDate(), localTime, zone)
                if (!target.isAfter(nowZoned)) {
                    target = target.plusDays(1)
                }
            }
        } else if (recurrence == "weekly") {
            val nowZoned = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)
            while (!target.isAfter(nowZoned)) {
                target = target.plusWeeks(1)
            }
        } else if (target.toInstant().toEpochMilli() <= nowMillis) {
            return null
        }
        target.toInstant().toEpochMilli()
    }.getOrNull()

    private fun buildAlarmPendingIntent(
        context: Context,
        reminderId: String,
        ownerId: String,
        requestCode: Int,
        isSnooze: Boolean,
    ): PendingIntent {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            data = Uri.parse("eldercompanion://reminder/$reminderId/${if (isSnooze) "snooze" else "main"}")
            putExtra(EXTRA_REMINDER_ID, reminderId)
            putExtra(EXTRA_OWNER_ID, ownerId)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
