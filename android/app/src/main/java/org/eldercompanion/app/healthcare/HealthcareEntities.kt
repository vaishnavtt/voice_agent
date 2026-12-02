package org.eldercompanion.app.healthcare

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "medicine_reminders",
    indices = [Index(value = ["ownerId"])],
)
internal data class ReminderEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val medicineName: String,
    val instructions: String?,
    val reminderDate: String,
    val reminderTime: String,
    val timezone: String,
    val recurrence: String,
    val enabled: Boolean,
    val confirmedAtMillis: Long,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val version: Int,
    val alarmRequestCode: Int,
)

@Entity(
    tableName = "reminder_events",
    indices = [Index(value = ["ownerId", "reminderId", "recordedAtMillis"])],
)
internal data class ReminderEventEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val reminderId: String,
    val action: String,
    val recordedAtMillis: Long,
)

@Entity(
    tableName = "confirmed_reminder_drafts",
    primaryKeys = ["ownerId", "draftId"],
)
internal data class ConfirmedDraftEntity(
    val ownerId: String,
    val draftId: String,
    val version: Int,
    val reminderId: String,
    val confirmedAtMillis: Long,
)

@Entity(
    tableName = "trusted_contacts",
    indices = [Index(value = ["ownerId"])],
)
internal data class TrustedContactEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val contactName: String,
    val phoneNumber: String,
    val relationship: String?,
    val isPrimary: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)
