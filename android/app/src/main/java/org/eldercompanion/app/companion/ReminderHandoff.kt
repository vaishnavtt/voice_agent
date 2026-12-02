package org.eldercompanion.app.companion

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.UUID

internal const val ACTION_CREATE_REMINDER = "create_reminder"

internal enum class ReminderRecurrence(val wireValue: String) {
    DAILY("daily"),
    ONCE("once"),
    WEEKLY("weekly");

    companion object {
        fun fromWire(value: String?): ReminderRecurrence? = entries.firstOrNull { it.wireValue == value }
    }
}

internal data class ReminderDetails(
    val medicineName: String,
    val localTime: String,
    val timezone: String,
    val recurrence: ReminderRecurrence,
    val scheduledDate: String? = null,
    val instruction: String? = null,
)

internal data class ReminderProposalAction(
    val type: String,
    val draftId: UUID,
    val version: Int,
    val requiresConfirmation: Boolean,
    val expiresAtEpochMillis: Long,
    val reminder: ReminderDetails,
)

internal data class ConversationReply(
    val replyText: String,
    val action: ReminderProposalAction? = null,
)

/**
 * Session-bound, validated reminder draft handed off from the companion conversation flow
 * to Member 2's healthcare confirmation module. Explicit user confirmation remains mandatory.
 */
internal data class ValidatedReminderDraft(
    val ownerUserId: UUID,
    val conversationId: UUID,
    val draftId: UUID,
    val version: Int,
    val requiresConfirmation: Boolean,
    val expiresAtEpochMillis: Long,
    val locale: String,
    val reminder: ReminderDetails,
)

/** Issued by healthcare after the confirmation workflow for this exact draft. */
internal sealed interface ReminderSchedulingResult {
    data class Scheduled(val receiptId: String) : ReminderSchedulingResult {
        init { require(receiptId.isNotBlank()) }
    }
    data object Failed : ReminderSchedulingResult
    data object Cancelled : ReminderSchedulingResult
}

internal enum class DraftRejectionReason {
    UNAUTHENTICATED,
    USER_MISMATCH,
    CONVERSATION_MISMATCH,
    INVALID_PAYLOAD,
    DUPLICATE_HANDOFF,
    STALE_VERSION,
    EXPIRED,
}

internal sealed class HandoffOutcome {
    data class Accepted(val draft: ValidatedReminderDraft) : HandoffOutcome()
    data class Rejected(val reason: DraftRejectionReason) : HandoffOutcome()
}

internal fun interface ReminderDraftReceiver {
    fun onReminderDraftProposed(draft: ValidatedReminderDraft)
}

internal object ReminderProposalValidator {
    private val TIME_24H = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val IANA_ZONE = Regex("^(?:UTC|[A-Z][A-Za-z_]{1,30}(?:/[A-Za-z0-9_+.-]{1,40}){1,2})$")
    private val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val WHITESPACE = Regex("\\s+")
    private val PLACEHOLDER_MEDICINES = setOf(
        "medicine",
        "my medicine",
        "the medicine",
        "medication",
        "my medication",
        "tablet",
        "tablets",
        "pill",
        "pills",
        "drug",
        "capsule",
        "unknown",
        "none",
        "n/a",
        "na",
        "unspecified",
        "medicine name",
        "മരുന്ന്",
        "എന്റെ മരുന്ന്",
        "ഗുളിക",
    )

    fun parseAndValidate(
        type: String?,
        draftIdRaw: String?,
        version: Int?,
        requiresConfirmation: Boolean?,
        expiresAtRaw: String?,
        medicineNameRaw: String?,
        localTimeRaw: String?,
        timezoneRaw: String?,
        recurrenceRaw: String?,
        scheduledDateRaw: String?,
        instructionRaw: String?,
    ): ReminderProposalAction? {
        if (type != ACTION_CREATE_REMINDER) return null
        if (requiresConfirmation != true) return null
        if (version == null || version < 1) return null
        val draftId = parseUuid(draftIdRaw) ?: return null
        val expiresAtEpochMillis = parseIsoInstantMillis(expiresAtRaw) ?: return null
        val reminder = validateReminderFields(
            medicineNameRaw = medicineNameRaw,
            localTimeRaw = localTimeRaw,
            timezoneRaw = timezoneRaw,
            recurrenceRaw = recurrenceRaw,
            scheduledDateRaw = scheduledDateRaw,
            instructionRaw = instructionRaw,
        ) ?: return null
        return ReminderProposalAction(
            type = type,
            draftId = draftId,
            version = version,
            requiresConfirmation = true,
            expiresAtEpochMillis = expiresAtEpochMillis,
            reminder = reminder,
        )
    }

    fun validateReminderFields(
        medicineNameRaw: String?,
        localTimeRaw: String?,
        timezoneRaw: String?,
        recurrenceRaw: String?,
        scheduledDateRaw: String?,
        instructionRaw: String?,
    ): ReminderDetails? {
        val medicineName = medicineNameRaw?.replace(WHITESPACE, " ")?.trim().orEmpty()
        if (medicineName.isEmpty() || medicineName.length > 120) return null
        if (!medicineName.any { it.isLetterOrDigit() }) return null
        if (medicineName.lowercase() in PLACEHOLDER_MEDICINES) return null

        val localTime = localTimeRaw?.trim().orEmpty()
        if (!TIME_24H.matches(localTime)) return null

        val timezone = timezoneRaw?.trim().orEmpty()
        if (timezone.isEmpty() || timezone.length > 64 || ".." in timezone || !IANA_ZONE.matches(timezone)) {
            return null
        }
        if (runCatching { ZoneId.of(timezone) }.isFailure) return null

        val recurrence = ReminderRecurrence.fromWire(recurrenceRaw) ?: return null

        val scheduledDateTrimmed = scheduledDateRaw?.trim()?.takeIf { it.isNotEmpty() }
        if (recurrence != ReminderRecurrence.DAILY && scheduledDateTrimmed == null) return null
        val scheduledDate = if (scheduledDateTrimmed == null) {
            null
        } else {
            if (!ISO_DATE.matches(scheduledDateTrimmed)) return null
            if (runCatching { LocalDate.parse(scheduledDateTrimmed) }.isFailure) return null
            if (recurrence == ReminderRecurrence.DAILY) null else scheduledDateTrimmed
        }

        val instructionTrimmed = instructionRaw?.trim()?.takeIf { it.isNotEmpty() }
        if (instructionTrimmed != null && instructionTrimmed.length > 200) return null

        return ReminderDetails(
            medicineName = medicineName,
            localTime = localTime,
            timezone = timezone,
            recurrence = recurrence,
            scheduledDate = scheduledDate,
            instruction = instructionTrimmed,
        )
    }

    fun isActionValid(action: ReminderProposalAction): Boolean {
        if (action.type != ACTION_CREATE_REMINDER || !action.requiresConfirmation || action.version < 1) {
            return false
        }
        return validateReminderFields(
            medicineNameRaw = action.reminder.medicineName,
            localTimeRaw = action.reminder.localTime,
            timezoneRaw = action.reminder.timezone,
            recurrenceRaw = action.reminder.recurrence.wireValue,
            scheduledDateRaw = action.reminder.scheduledDate,
            instructionRaw = action.reminder.instruction,
        ) != null
    }

    fun parseUuid(raw: String?): UUID? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.length != 36) return null
        return runCatching { UUID.fromString(trimmed) }.getOrNull()?.takeIf { it.toString().equals(trimmed, ignoreCase = true) }
    }

    private fun parseIsoInstantMillis(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()
    }
}

/**
 * Enforces owner/conversation binding, payload validation, duplicate handoff prevention,
 * and stale/expired draft rejection before exposing proposals to Member 2's healthcare module.
 */
internal class ReminderHandoffCoordinator(
    private var receiver: ReminderDraftReceiver = ReminderDraftReceiver {},
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private data class DraftKey(val ownerUserId: UUID, val conversationId: UUID, val draftId: UUID)
    private data class DeliveredDraftKey(val ownerUserId: UUID, val conversationId: UUID, val draftId: UUID, val version: Int)

    private var activeSessionUserId: UUID? = null
    private var activeConversationId: UUID? = null
    private val highestSeenVersions = mutableMapOf<DraftKey, Int>()
    private val handedOffVersions = mutableSetOf<DeliveredDraftKey>()

    var currentDraft: ValidatedReminderDraft? = null
        private set

    fun setReceiver(newReceiver: ReminderDraftReceiver) {
        receiver = newReceiver
    }

    fun bindSession(userId: UUID, conversationId: UUID) {
        clearSession()
        activeSessionUserId = userId
        activeConversationId = conversationId
    }

    fun clearSession() {
        activeSessionUserId = null
        activeConversationId = null
        currentDraft = null
        highestSeenVersions.clear()
        handedOffVersions.clear()
    }

    fun expireCurrentDraftIfNeeded(): Boolean {
        val draft = currentDraft ?: return false
        if (draft.expiresAtEpochMillis <= clockMillis()) {
            currentDraft = null
            return true
        }
        return false
    }

    fun submitProposal(
        proposal: ReminderProposalAction,
        ownerUserId: UUID?,
        conversationId: UUID,
        locale: String,
    ): HandoffOutcome {
        val sessionUser = activeSessionUserId
        if (sessionUser == null || ownerUserId == null) {
            return HandoffOutcome.Rejected(DraftRejectionReason.UNAUTHENTICATED)
        }
        if (ownerUserId != sessionUser) {
            return HandoffOutcome.Rejected(DraftRejectionReason.USER_MISMATCH)
        }
        if (conversationId != activeConversationId) {
            return HandoffOutcome.Rejected(DraftRejectionReason.CONVERSATION_MISMATCH)
        }
        if (locale !in setOf("en-IN", "ml-IN") || !ReminderProposalValidator.isActionValid(proposal)) {
            return HandoffOutcome.Rejected(DraftRejectionReason.INVALID_PAYLOAD)
        }
        if (proposal.expiresAtEpochMillis <= clockMillis()) {
            return HandoffOutcome.Rejected(DraftRejectionReason.EXPIRED)
        }

        val deliveredKey = DeliveredDraftKey(ownerUserId, conversationId, proposal.draftId, proposal.version)
        if (deliveredKey in handedOffVersions) {
            return HandoffOutcome.Rejected(DraftRejectionReason.DUPLICATE_HANDOFF)
        }

        val draftKey = DraftKey(ownerUserId, conversationId, proposal.draftId)
        val highestSeen = highestSeenVersions[draftKey]
        if (highestSeen != null && proposal.version <= highestSeen) {
            return HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION)
        }

        val validated = ValidatedReminderDraft(
            ownerUserId = ownerUserId,
            conversationId = conversationId,
            draftId = proposal.draftId,
            version = proposal.version,
            requiresConfirmation = true,
            expiresAtEpochMillis = proposal.expiresAtEpochMillis,
            locale = locale,
            reminder = proposal.reminder,
        )
        highestSeenVersions[draftKey] = proposal.version
        handedOffVersions.add(deliveredKey)
        currentDraft = validated
        receiver.onReminderDraftProposed(validated)
        return HandoffOutcome.Accepted(validated)
    }

    fun validateForConfirmation(draft: ValidatedReminderDraft): HandoffOutcome {
        val sessionUser = activeSessionUserId ?: return HandoffOutcome.Rejected(DraftRejectionReason.UNAUTHENTICATED)
        if (draft.ownerUserId != sessionUser) {
            return HandoffOutcome.Rejected(DraftRejectionReason.USER_MISMATCH)
        }
        if (draft.conversationId != activeConversationId) {
            return HandoffOutcome.Rejected(DraftRejectionReason.CONVERSATION_MISMATCH)
        }
        if (!draft.requiresConfirmation || draft.version < 1 ||
            ReminderProposalValidator.validateReminderFields(
                medicineNameRaw = draft.reminder.medicineName,
                localTimeRaw = draft.reminder.localTime,
                timezoneRaw = draft.reminder.timezone,
                recurrenceRaw = draft.reminder.recurrence.wireValue,
                scheduledDateRaw = draft.reminder.scheduledDate,
                instructionRaw = draft.reminder.instruction,
            ) == null
        ) {
            return HandoffOutcome.Rejected(DraftRejectionReason.INVALID_PAYLOAD)
        }
        if (draft.expiresAtEpochMillis <= clockMillis()) {
            return HandoffOutcome.Rejected(DraftRejectionReason.EXPIRED)
        }
        if (draft != currentDraft) {
            return HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION)
        }
        return HandoffOutcome.Accepted(draft)
    }

    fun consumeDraft(draftId: UUID, version: Int): Boolean {
        val active = currentDraft ?: return false
        if (active.draftId == draftId && active.version == version) {
            currentDraft = null
            return true
        }
        return false
    }

    fun acceptSchedulingResult(draft: ValidatedReminderDraft, result: ReminderSchedulingResult): Boolean {
        if (validateForConfirmation(draft) !is HandoffOutcome.Accepted) return false
        if (result != ReminderSchedulingResult.Failed) consumeDraft(draft.draftId, draft.version)
        return true
    }
}

/** Extracts the authenticated Supabase user UUID (`sub` claim) from a 3-part JWT without trusting signature. */
internal fun extractJwtSubject(token: String): UUID? {
    val parts = token.split('.')
    if (parts.size != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) return null
    val json = runCatching {
        String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
    }.getOrNull() ?: return null
    val sub = parseTopLevelJsonStringClaim(json, "sub") ?: return null
    return ReminderProposalValidator.parseUuid(sub)
}

private fun parseTopLevelJsonStringClaim(json: String, targetKey: String): String? {
    var index = skipWhitespace(json, 0)
    if (index >= json.length || json[index] != '{') return null
    index = skipWhitespace(json, index + 1)
    if (index < json.length && json[index] == '}') return null
    while (index < json.length) {
        if (json[index] != '"') return null
        val (key, afterKey) = readJsonString(json, index) ?: return null
        index = skipWhitespace(json, afterKey)
        if (index >= json.length || json[index] != ':') return null
        index = skipWhitespace(json, index + 1)
        if (key == targetKey) {
            if (index >= json.length || json[index] != '"') return null
            return readJsonString(json, index)?.first
        }
        index = skipJsonValue(json, index) ?: return null
        index = skipWhitespace(json, index)
        if (index >= json.length) return null
        when (json[index]) {
            ',' -> index = skipWhitespace(json, index + 1)
            '}' -> return null
            else -> return null
        }
    }
    return null
}

private fun skipWhitespace(text: String, start: Int): Int {
    var i = start
    while (i < text.length && text[i].isWhitespace()) i++
    return i
}

private fun readJsonString(text: String, start: Int): Pair<String, Int>? {
    if (start >= text.length || text[start] != '"') return null
    val sb = StringBuilder()
    var i = start + 1
    while (i < text.length) {
        val ch = text[i]
        if (ch == '"') return sb.toString() to (i + 1)
        if (ch == '\\') {
            i++
            if (i >= text.length) return null
            when (val esc = text[i]) {
                '"', '\\', '/' -> sb.append(esc)
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> {
                    if (i + 4 >= text.length) return null
                    val code = text.substring(i + 1, i + 5).toIntOrNull(16) ?: return null
                    sb.append(code.toChar())
                    i += 4
                }
                else -> return null
            }
        } else {
            sb.append(ch)
        }
        i++
    }
    return null
}

private fun skipJsonValue(text: String, start: Int): Int? {
    if (start >= text.length) return null
    return when (text[start]) {
        '"' -> readJsonString(text, start)?.second
        '{' -> skipBalanced(text, start, '{', '}')
        '[' -> skipBalanced(text, start, '[', ']')
        else -> {
            var i = start
            while (i < text.length && text[i] !in charArrayOf(',', '}', ']') && !text[i].isWhitespace()) i++
            if (i == start) null else i
        }
    }
}

private fun skipBalanced(text: String, start: Int, open: Char, close: Char): Int? {
    var depth = 0
    var i = start
    while (i < text.length) {
        when (text[i]) {
            '"' -> i = (readJsonString(text, i)?.second ?: return null) - 1
            open -> depth++
            close -> {
                depth--
                if (depth == 0) return i + 1
            }
        }
        i++
    }
    return null
}
