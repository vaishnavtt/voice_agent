package org.eldercompanion.app.healthcare

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
internal interface HealthcareDao {
    @Query("SELECT * FROM medicine_reminders WHERE ownerId = :ownerId ORDER BY reminderTime ASC, medicineName ASC")
    fun observeReminders(ownerId: String): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM medicine_reminders WHERE enabled = 1")
    suspend fun getAllEnabledReminders(): List<ReminderEntity>

    @Query("SELECT * FROM medicine_reminders WHERE id = :id LIMIT 1")
    suspend fun getReminderById(id: String): ReminderEntity?

    @Query("SELECT * FROM medicine_reminders WHERE id = :id AND ownerId = :ownerId LIMIT 1")
    suspend fun getReminderForOwner(id: String, ownerId: String): ReminderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminder(entity: ReminderEntity)

    @Query("DELETE FROM medicine_reminders WHERE id = :id AND ownerId = :ownerId")
    suspend fun deleteReminder(id: String, ownerId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: ReminderEventEntity)

    @Query("SELECT * FROM reminder_events WHERE ownerId = :ownerId ORDER BY recordedAtMillis DESC LIMIT 50")
    fun observeRecentEvents(ownerId: String): Flow<List<ReminderEventEntity>>

    @Query("SELECT * FROM confirmed_reminder_drafts WHERE ownerId = :ownerId AND draftId = :draftId LIMIT 1")
    suspend fun getConfirmedDraft(ownerId: String, draftId: String): ConfirmedDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConfirmedDraft(draft: ConfirmedDraftEntity)

    @Query("SELECT * FROM trusted_contacts WHERE ownerId = :ownerId ORDER BY isPrimary DESC, contactName ASC")
    fun observeContacts(ownerId: String): Flow<List<TrustedContactEntity>>

    @Query("SELECT * FROM trusted_contacts WHERE ownerId = :ownerId AND isPrimary = 1 LIMIT 1")
    suspend fun getPrimaryContact(ownerId: String): TrustedContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContact(contact: TrustedContactEntity)

    @Query("UPDATE trusted_contacts SET isPrimary = 0, updatedAtMillis = :now WHERE ownerId = :ownerId AND id != :keepId AND isPrimary = 1")
    suspend fun clearOtherPrimaryContacts(ownerId: String, keepId: String, now: Long)

    @Query("DELETE FROM trusted_contacts WHERE id = :id AND ownerId = :ownerId")
    suspend fun deleteContact(id: String, ownerId: String): Int

    @Transaction
    suspend fun saveContactEnsuringSinglePrimary(contact: TrustedContactEntity) {
        if (contact.isPrimary) {
            clearOtherPrimaryContacts(contact.ownerId, contact.id, contact.updatedAtMillis)
        }
        upsertContact(contact)
    }
}
