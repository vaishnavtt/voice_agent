package org.eldercompanion.app.healthcare

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthcareContractTest {
    @Test
    fun validProposalParsesSuccessfully() {
        val json = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "draft-001",
              "version": 1,
              "requires_confirmation": true,
              "payload": {
                "medicine_name": "Demo Medicine A",
                "time": "20:00",
                "date": "2026-12-03",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "instructions": "After dinner"
              }
            }
            """.trimIndent(),
        )
        val result = ReminderProposalContract.parseAndValidate(json)
        assertTrue(result is ProposalValidationResult.Valid)
        val valid = (result as ProposalValidationResult.Valid).proposal
        assertEquals("draft-001", valid.draftId)
        assertEquals(1, valid.version)
        assertEquals("Demo Medicine A", valid.medicineName)
        assertEquals("20:00", valid.time)
        assertEquals("daily", valid.recurrence)
    }

    @Test
    fun ambiguousTimeAndUnconfirmedProposalsAreRejected() {
        val ambiguous = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "draft-002",
              "version": 1,
              "requires_confirmation": true,
              "payload": {
                "medicine_name": "Demo",
                "time": "8 PM",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily"
              }
            }
            """.trimIndent(),
        )
        assertTrue(ReminderProposalContract.parseAndValidate(ambiguous) is ProposalValidationResult.Invalid)

        val unconfirmed = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "draft-003",
              "version": 1,
              "requires_confirmation": false,
              "payload": {
                "medicine_name": "Demo",
                "time": "08:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "once"
              }
            }
            """.trimIndent(),
        )
        assertTrue(ReminderProposalContract.parseAndValidate(unconfirmed) is ProposalValidationResult.Invalid)
    }

    @Test
    fun phoneValidationAcceptsValidAndRejectsInvalid() {
        assertTrue(ReminderProposalContract.isValidPhoneNumber("+91 98765 43210"))
        assertTrue(ReminderProposalContract.isValidPhoneNumber("9876543210"))
        assertFalse(ReminderProposalContract.isValidPhoneNumber("123"))
        assertFalse(ReminderProposalContract.isValidPhoneNumber("call-mom"))
    }

    @Test
    fun nextTriggerComputesDailyRollover() {
        val next = ReminderScheduler.computeNextTriggerMillis(
            dateStr = "2026-12-02",
            timeStr = "08:00",
            timezone = "Asia/Kolkata",
            recurrence = "daily",
            nowMillis = 1796200000000L, // 2026-12-02 afternoon UTC
        )
        assertNotNull(next)

        val pastOnce = ReminderScheduler.computeNextTriggerMillis(
            dateStr = "2020-01-01",
            timeStr = "08:00",
            timezone = "Asia/Kolkata",
            recurrence = "once",
            nowMillis = 1796200000000L,
        )
        assertNull(pastOnce)
    }

    @Test
    fun dailyExactNowAdvancesToNextDayAndInvalidProposalFieldsFail() {
        val exactNowMillis = 1796207400000L // 2026-12-02T10:30:00Z = 16:00 Asia/Kolkata
        val next = ReminderScheduler.computeNextTriggerMillis(
            dateStr = "2026-12-02",
            timeStr = "16:00",
            timezone = "Asia/Kolkata",
            recurrence = "daily",
            nowMillis = exactNowMillis,
        )
        assertNotNull(next)
        assertTrue(next!! > exactNowMillis)

        val badTz = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "draft-004",
              "version": 1,
              "requires_confirmation": true,
              "payload": {
                "medicine_name": "Demo",
                "time": "08:00",
                "timezone": "Invalid/Zone",
                "recurrence": "daily"
              }
            }
            """.trimIndent(),
        )
        assertTrue(ReminderProposalContract.parseAndValidate(badTz) is ProposalValidationResult.Invalid)
    }

    @Test
    fun member1ContractParsesExpiresAndRejectsExpiredDraft() {
        val m1Json = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "550e8400-e29b-41d4-a716-446655440000",
              "version": 1,
              "requires_confirmation": true,
              "expires_at": "2099-12-02T16:15:00Z",
              "reminder": {
                "medicine_name": "Demo Medicine M1",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": null,
                "instruction": "After dinner"
              }
            }
            """.trimIndent(),
        )
        val res = ReminderProposalContract.parseAndValidate(m1Json, nowMillis = 1796200000000L)
        assertTrue(res is ProposalValidationResult.Valid)
        val valid = (res as ProposalValidationResult.Valid).proposal
        assertEquals("Demo Medicine M1", valid.medicineName)
        assertEquals("20:00", valid.time)
        assertEquals("After dinner", valid.instructions)

        val expired = JSONObject(
            """
            {
              "type": "create_reminder",
              "draft_id": "550e8400-e29b-41d4-a716-446655440001",
              "version": 1,
              "requires_confirmation": true,
              "expires_at": "2020-01-01T00:00:00Z",
              "reminder": {
                "medicine_name": "Demo Medicine M1",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": null
              }
            }
            """.trimIndent(),
        )
        assertTrue(ReminderProposalContract.parseAndValidate(expired) is ProposalValidationResult.Invalid)
    }
}
