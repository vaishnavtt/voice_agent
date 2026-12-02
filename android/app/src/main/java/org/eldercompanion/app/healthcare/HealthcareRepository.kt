package org.eldercompanion.app.healthcare

import android.content.Context
import androidx.room.withTransaction
import org.eldercompanion.app.ConfirmedReminderReceipt
import java.time.LocalTime
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow

internal class HealthcareRepository(private val context: Context) {
    private val database = HealthcareDatabase.getInstance(context)
    private val dao = database.healthcareDao()

    fun observeReminders(ownerId: String): Flow<List<ReminderEntity>> = dao.observeReminders(ownerId)

    fun observeRecentEvents(ownerId: String): Flow<List<ReminderEventEntity>> = dao.observeRecentEvents(ownerId)

    fun observeContacts(ownerId: String): Flow<List<TrustedContactEntity>> = dao.observeContacts(ownerId)

    suspend fun getPrimaryContact(ownerId: String): TrustedContactEntity? = dao.getPrimaryContact(ownerId)

    suspend fun saveConfirmedReminder(
        ownerId: String,
        existingId: String? = null,
        medicineName: String,
        instructions: String?,
        date: String,
        time: String,
        timezone: String,
        recurrence: String,
        enabled: Boolean = true,
    ): Pair<ReminderEntity, ScheduleResult> {
        val now = System.currentTimeMillis()
        val existing = existingId?.let { dao.getReminderForOwner(it, ownerId) }
        check(existingId == null || existing != null)
        val id = existing?.id ?: UUID.randomUUID().toString()
        val requestCode = existing?.alarmRequestCode ?: stableRequestCode(id)
        val entity = ReminderEntity(
            id = id,
            ownerId = ownerId,
            medicineName = medicineName.trim(),
            instructions = instructions?.trim()?.takeIf { it.isNotEmpty() },
            reminderDate = date,
            reminderTime = time,
            timezone = timezone,
            recurrence = recurrence,
            enabled = enabled,
            confirmedAtMillis = now,
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now,
            version = (existing?.version ?: 0) + 1,
            alarmRequestCode = requestCode,
        )
        if (existing != null) ReminderScheduler.cancel(context, existing)
        dao.upsertReminder(entity)
        val scheduleResult = ReminderScheduler.schedule(context, entity, now)
        return entity to scheduleResult
    }

    suspend fun persistAndSchedule(
        proposal: ValidatedReminderProposal,
        receipt: ConfirmedReminderReceipt,
    ): ScheduleResult {
        check(receipt.version == proposal.version)
        val reminder = database.withTransaction {
            val existing = dao.getReminderForOwner(receipt.id, receipt.ownerId)
            val previous = dao.getConfirmedDraft(receipt.ownerId, proposal.draftId)
            if (previous != null && existing == null) return@withTransaction null
            check(
                receipt.medicineName == proposal.medicineName && receipt.time == LocalTime.parse(proposal.time) &&
                    receipt.timezone == proposal.timezone && receipt.recurrence == proposal.recurrence &&
                    receipt.instructions == proposal.instructions &&
                    (proposal.recurrence == "daily" || receipt.date == proposal.date),
            )
            val saved = existing ?: ReminderEntity(
                id = receipt.id, ownerId = receipt.ownerId, medicineName = proposal.medicineName,
                instructions = proposal.instructions, reminderDate = receipt.date, reminderTime = proposal.time,
                timezone = proposal.timezone, recurrence = proposal.recurrence, enabled = receipt.enabled,
                confirmedAtMillis = receipt.confirmedAtMillis, createdAtMillis = receipt.confirmedAtMillis,
                updatedAtMillis = receipt.confirmedAtMillis, version = receipt.version,
                alarmRequestCode = stableRequestCode(receipt.id),
            )
            dao.upsertReminder(saved)
            dao.upsertConfirmedDraft(ConfirmedDraftEntity(
                receipt.ownerId, proposal.draftId, proposal.version, receipt.id, receipt.confirmedAtMillis,
            ))
            saved
        } ?: return ScheduleResult(ScheduleStatus.REMOVED_ON_DEVICE)
        return ReminderScheduler.schedule(context, reminder)
    }

    suspend fun retrySchedule(ownerId: String, id: String): ScheduleResult? =
        dao.getReminderForOwner(id, ownerId)?.let { ReminderScheduler.schedule(context, it) }

    suspend fun hasReceipt(ownerId: String, draftId: String, version: Int, reminderId: String): Boolean =
        dao.getConfirmedDraft(ownerId, draftId)?.let { it.version == version && it.reminderId == reminderId } == true

    suspend fun setReminderEnabled(ownerId: String, reminderId: String, enabled: Boolean): ScheduleResult? {
        val existing = dao.getReminderForOwner(reminderId, ownerId) ?: return null
        val updated = existing.copy(
            enabled = enabled,
            updatedAtMillis = System.currentTimeMillis(),
            version = existing.version + 1,
        )
        dao.upsertReminder(updated)
        return if (enabled) {
            ReminderScheduler.schedule(context, updated)
        } else {
            ReminderScheduler.cancel(context, updated)
            ScheduleResult(ScheduleStatus.DISABLED_NOT_SCHEDULED)
        }
    }

    suspend fun deleteReminder(ownerId: String, reminderId: String) {
        val existing = dao.getReminderForOwner(reminderId, ownerId) ?: return
        ReminderScheduler.cancel(context, existing)
        ReminderNotifications.cancelNotification(context, existing.alarmRequestCode)
        dao.deleteReminder(reminderId, ownerId)
    }

    suspend fun recordEvent(ownerId: String, reminderId: String, action: String) {
        val existing = dao.getReminderForOwner(reminderId, ownerId) ?: return
        dao.insertEvent(
            ReminderEventEntity(
                id = UUID.randomUUID().toString(),
                ownerId = ownerId,
                reminderId = existing.id,
                action = action,
                recordedAtMillis = System.currentTimeMillis(),
            ),
        )
        if (action == "snoozed" && existing.enabled) {
            ReminderScheduler.scheduleSnooze(context, existing)
        }
    }

    suspend fun saveContact(
        ownerId: String,
        existingId: String?,
        name: String,
        phoneNumber: String,
        relationship: String?,
        isPrimary: Boolean,
    ): TrustedContactEntity {
        val now = System.currentTimeMillis()
        val entity = TrustedContactEntity(
            id = existingId ?: UUID.randomUUID().toString(),
            ownerId = ownerId,
            contactName = name.trim(),
            phoneNumber = phoneNumber.trim(),
            relationship = relationship?.trim()?.takeIf { it.isNotEmpty() },
            isPrimary = isPrimary,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        dao.saveContactEnsuringSinglePrimary(entity)
        return entity
    }

    suspend fun deleteContact(ownerId: String, contactId: String) {
        dao.deleteContact(contactId, ownerId)
    }

    private fun stableRequestCode(id: String): Int {
        val raw = abs(id.hashCode())
        return (raw % 10_000_000) * 10 + 10_000
    }
}
