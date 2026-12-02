package org.eldercompanion.app.healthcare

import android.content.Context
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow

internal sealed class ProposalConfirmOutcome {
    data class Confirmed(val reminder: ReminderEntity, val scheduleResult: ScheduleResult) : ProposalConfirmOutcome()
    data class AlreadyConfirmed(val reminder: ReminderEntity) : ProposalConfirmOutcome()
    data object StaleDraft : ProposalConfirmOutcome()
}

internal class HealthcareRepository(private val context: Context) {
    private val dao = HealthcareDatabase.getInstance(context).healthcareDao()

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
        dao.upsertReminder(entity)
        val scheduleResult = ReminderScheduler.schedule(context, entity, now)
        return entity to scheduleResult
    }

    suspend fun confirmProposal(
        ownerId: String,
        proposal: ValidatedReminderProposal,
    ): ProposalConfirmOutcome {
        val existingDraft = dao.getConfirmedDraft(ownerId, proposal.draftId)
        if (existingDraft != null) {
            if (proposal.version < existingDraft.version) {
                return ProposalConfirmOutcome.StaleDraft
            }
            val existingReminder = dao.getReminderForOwner(existingDraft.reminderId, ownerId)
            if (proposal.version == existingDraft.version && existingReminder != null) {
                return ProposalConfirmOutcome.AlreadyConfirmed(existingReminder)
            }
        }
        val (saved, scheduleResult) = saveConfirmedReminder(
            ownerId = ownerId,
            existingId = existingDraft?.reminderId,
            medicineName = proposal.medicineName,
            instructions = proposal.instructions,
            date = proposal.date,
            time = proposal.time,
            timezone = proposal.timezone,
            recurrence = proposal.recurrence,
            enabled = true,
        )
        dao.upsertConfirmedDraft(
            ConfirmedDraftEntity(
                ownerId = ownerId,
                draftId = proposal.draftId,
                version = proposal.version,
                reminderId = saved.id,
                confirmedAtMillis = saved.confirmedAtMillis,
            ),
        )
        return ProposalConfirmOutcome.Confirmed(saved, scheduleResult)
    }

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
