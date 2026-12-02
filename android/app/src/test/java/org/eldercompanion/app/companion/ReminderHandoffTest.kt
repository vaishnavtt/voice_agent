package org.eldercompanion.app.companion

import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderHandoffTest {
    private val userId = UUID.fromString("f932441f-317c-4769-9155-0dfaf35bda11")
    private val otherUserId = UUID.fromString("11111111-2222-4333-8444-555555555555")
    private val conversationId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
    private val otherConversationId = UUID.fromString("99999999-8888-4777-8666-555555555555")
    private val draftId = UUID.fromString("12345678-1234-4234-8234-1234567890ab")

    private fun proposal(
        version: Int = 1,
        expiresAtEpochMillis: Long = 2_000_000L,
        medicineName: String = "Demo Medicine A",
        localTime: String = "20:00",
        timezone: String = "Asia/Kolkata",
        recurrence: ReminderRecurrence = ReminderRecurrence.DAILY,
        scheduledDate: String? = null,
        instruction: String? = null,
    ) = ReminderProposalAction(
        type = ACTION_CREATE_REMINDER,
        draftId = draftId,
        version = version,
        requiresConfirmation = true,
        expiresAtEpochMillis = expiresAtEpochMillis,
        reminder = ReminderDetails(
            medicineName = medicineName,
            localTime = localTime,
            timezone = timezone,
            recurrence = recurrence,
            scheduledDate = scheduledDate,
            instruction = instruction,
        ),
    )

    @Test fun appliesSchedulingResultsOnlyToTheCurrentDraft() {
        val coordinator = ReminderHandoffCoordinator(clockMillis = { 1_000_000L })
        coordinator.bindSession(userId, conversationId)
        fun submit(version: Int): ValidatedReminderDraft {
            return (coordinator.submitProposal(proposal(version), userId, conversationId, "en-IN")
                as HandoffOutcome.Accepted).draft
        }
        val first = submit(1)
        val updated = submit(2)
        val success = ReminderSchedulingResult.Scheduled("fixture-alarm-1")
        assertFalse(coordinator.acceptSchedulingResult(first, success))
        assertFalse(coordinator.acceptSchedulingResult(updated.copy(ownerUserId = otherUserId), success))
        assertTrue(coordinator.acceptSchedulingResult(updated, ReminderSchedulingResult.Failed))
        assertEquals(updated, coordinator.currentDraft)
        assertTrue(coordinator.acceptSchedulingResult(updated, success))
        assertNull(coordinator.currentDraft)
        assertFalse(coordinator.acceptSchedulingResult(updated, success))

        val last = submit(3)
        assertTrue(coordinator.acceptSchedulingResult(last, ReminderSchedulingResult.Cancelled))
        assertNull(coordinator.currentDraft)
        coordinator.clearSession()
        assertFalse(coordinator.acceptSchedulingResult(last, success))
    }

    @Test fun parsesValidEnglishAndMalayalamReminderProposals() {
        val en = ReminderProposalValidator.parseAndValidate(
            type = "create_reminder",
            draftIdRaw = draftId.toString(),
            version = 1,
            requiresConfirmation = true,
            expiresAtRaw = "2026-12-02T15:45:00Z",
            medicineNameRaw = "  Demo   Medicine A  ",
            localTimeRaw = "20:00",
            timezoneRaw = "Asia/Kolkata",
            recurrenceRaw = "daily",
            scheduledDateRaw = "2026-12-03",
            instructionRaw = "  ",
        )
        assertNotNull(en)
        assertEquals("Demo Medicine A", en!!.reminder.medicineName)
        assertEquals("20:00", en.reminder.localTime)
        assertEquals(ReminderRecurrence.DAILY, en.reminder.recurrence)
        assertNull(en.reminder.scheduledDate)
        assertNull(en.reminder.instruction)

        val ml = ReminderProposalValidator.parseAndValidate(
            type = "create_reminder",
            draftIdRaw = draftId.toString(),
            version = 2,
            requiresConfirmation = true,
            expiresAtRaw = "2026-12-02T15:45:00+00:00",
            medicineNameRaw = "ഡെമോ മെഡിസിൻ എ",
            localTimeRaw = "08:30",
            timezoneRaw = "Asia/Kolkata",
            recurrenceRaw = "once",
            scheduledDateRaw = "2026-12-03",
            instructionRaw = "ഭക്ഷണത്തിന് ശേഷം",
        )
        assertNotNull(ml)
        assertEquals("ഡെമോ മെഡിസിൻ എ", ml!!.reminder.medicineName)
        assertEquals("2026-12-03", ml.reminder.scheduledDate)
        assertEquals("ഭക്ഷണത്തിന് ശേഷം", ml.reminder.instruction)
    }

    @Test fun rejectsInvalidUnsupportedAndAmbiguousPayloads() {
        fun checkInvalid(
            type: String? = "create_reminder",
            draftIdRaw: String? = draftId.toString(),
            version: Int? = 1,
            requiresConfirmation: Boolean? = true,
            expiresAtRaw: String? = "2026-12-02T15:45:00Z",
            medicineNameRaw: String? = "Demo Medicine A",
            localTimeRaw: String? = "20:00",
            timezoneRaw: String? = "Asia/Kolkata",
            recurrenceRaw: String? = "daily",
            scheduledDateRaw: String? = null,
            instructionRaw: String? = null,
        ) {
            assertNull(
                ReminderProposalValidator.parseAndValidate(
                    type, draftIdRaw, version, requiresConfirmation, expiresAtRaw,
                    medicineNameRaw, localTimeRaw, timezoneRaw, recurrenceRaw,
                    scheduledDateRaw, instructionRaw,
                ),
            )
        }

        checkInvalid(type = "delete_reminder")
        checkInvalid(type = "place_call")
        checkInvalid(requiresConfirmation = false)
        checkInvalid(requiresConfirmation = null)
        checkInvalid(version = 0)
        checkInvalid(draftIdRaw = "not-a-uuid")
        checkInvalid(expiresAtRaw = "not-a-date")
        checkInvalid(medicineNameRaw = "")
        checkInvalid(medicineNameRaw = "my medicine")
        checkInvalid(medicineNameRaw = "മരുന്ന്")
        checkInvalid(medicineNameRaw = "---")
        checkInvalid(localTimeRaw = "8:00")
        checkInvalid(localTimeRaw = "8 PM")
        checkInvalid(localTimeRaw = "24:00")
        checkInvalid(timezoneRaw = "IST")
        checkInvalid(timezoneRaw = "Asia/../Kolkata")
        checkInvalid(timezoneRaw = "Mars/Time")
        checkInvalid(recurrenceRaw = "hourly")
        checkInvalid(recurrenceRaw = "once", scheduledDateRaw = "2026-02-30")
        checkInvalid(recurrenceRaw = "once")
        checkInvalid(recurrenceRaw = "weekly")
        checkInvalid(instructionRaw = "x".repeat(201))
    }

    @Test fun extractsSubjectUuidSafelyFromJwt() {
        val payloadJson = """{"user_metadata":{"sub":"11111111-1111-1111-1111-111111111111"},"sub":"$userId","role":"authenticated"}"""
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray())
        assertEquals(userId, extractJwtSubject("e30.$encoded.sig"))
        assertNull(extractJwtSubject("not-a-jwt"))
        assertNull(extractJwtSubject("e30.e30.sig"))
        val badSub = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"bad-uuid"}""".toByteArray())
        assertNull(extractJwtSubject("e30.$badSub.sig"))
    }

    @Test fun handoffCoordinatorEnforcesOwnershipDuplicateAndStaleRejection() {
        var now = 1_000_000L
        val received = mutableListOf<ValidatedReminderDraft>()
        val coordinator = ReminderHandoffCoordinator(
            receiver = ReminderDraftReceiver { received.add(it) },
            clockMillis = { now },
        )

        // Unauthenticated rejection.
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.UNAUTHENTICATED),
            coordinator.submitProposal(proposal(), userId, conversationId, "en-IN"),
        )

        coordinator.bindSession(userId, conversationId)

        // User and conversation mismatch rejections.
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.USER_MISMATCH),
            coordinator.submitProposal(proposal(), otherUserId, conversationId, "en-IN"),
        )
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.CONVERSATION_MISMATCH),
            coordinator.submitProposal(proposal(), userId, otherConversationId, "en-IN"),
        )

        // Valid v1 handoff.
        val v1Outcome = coordinator.submitProposal(proposal(version = 1), userId, conversationId, "en-IN")
        assertTrue(v1Outcome is HandoffOutcome.Accepted)
        val v1Draft = (v1Outcome as HandoffOutcome.Accepted).draft
        assertEquals(1, received.size)
        assertTrue(v1Draft.requiresConfirmation)
        assertEquals(userId, v1Draft.ownerUserId)
        assertEquals(conversationId, v1Draft.conversationId)

        // Duplicate handoff of exact same (draftId, version) is prevented.
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.DUPLICATE_HANDOFF),
            coordinator.submitProposal(proposal(version = 1), userId, conversationId, "en-IN"),
        )
        assertEquals(1, received.size)

        // Updating to v2 preserves draftId, replaces currentDraft, and makes v1 stale.
        val v2Outcome = coordinator.submitProposal(
            proposal(version = 2, localTime = "21:00"),
            userId,
            conversationId,
            "en-IN",
        )
        assertTrue(v2Outcome is HandoffOutcome.Accepted)
        val v2Draft = (v2Outcome as HandoffOutcome.Accepted).draft
        assertEquals(2, received.size)
        assertEquals(draftId, v2Draft.draftId)
        assertEquals(2, v2Draft.version)
        assertEquals("21:00", v2Draft.reminder.localTime)

        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
            coordinator.validateForConfirmation(v1Draft),
        )
        assertEquals(
            HandoffOutcome.Accepted(v2Draft),
            coordinator.validateForConfirmation(v2Draft),
        )
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
            coordinator.validateForConfirmation(v2Draft.copy(
                reminder = v2Draft.reminder.copy(localTime = "22:00"),
            )),
        )

        // Out-of-order older version cannot overwrite newer version.
        val anotherDraftId = UUID.fromString("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb")
        val newerFirst = proposal(version = 3).copy(draftId = anotherDraftId)
        assertTrue(coordinator.submitProposal(newerFirst, userId, conversationId, "ml-IN") is HandoffOutcome.Accepted)
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
            coordinator.validateForConfirmation(v2Draft),
        )
        val staleLower = proposal(version = 2).copy(draftId = anotherDraftId)
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
            coordinator.submitProposal(staleLower, userId, conversationId, "ml-IN"),
        )

        // Expiry rejection.
        now = 2_000_000L
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.EXPIRED),
            coordinator.validateForConfirmation(v2Draft),
        )
        assertTrue(coordinator.expireCurrentDraftIfNeeded())
        assertNull(coordinator.currentDraft)

        // Consuming draft clears active state without enabling duplicate replay.
        now = 1_000_000L
        coordinator.bindSession(userId, conversationId)
        val fresh = (coordinator.submitProposal(proposal(version = 1), userId, conversationId, "en-IN")
            as HandoffOutcome.Accepted).draft
        assertTrue(coordinator.consumeDraft(fresh.draftId, fresh.version))
        assertFalse(coordinator.consumeDraft(fresh.draftId, fresh.version))
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
            coordinator.validateForConfirmation(fresh),
        )
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.DUPLICATE_HANDOFF),
            coordinator.submitProposal(proposal(version = 1), userId, conversationId, "en-IN"),
        )

        // Session sign-out invalidates confirmation.
        coordinator.clearSession()
        assertEquals(
            HandoffOutcome.Rejected(DraftRejectionReason.UNAUTHENTICATED),
            coordinator.validateForConfirmation(fresh),
        )
    }
}
