package org.eldercompanion.app.healthcare

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.eldercompanion.app.companion.ValidatedReminderDraft

internal data class ValidatedReminderProposal(
    val draftId: String,
    val version: Int,
    val expiresAtEpochMillis: Long?,
    val medicineName: String,
    val time: String,
    val date: String,
    val timezone: String,
    val recurrence: String,
    val instructions: String?,
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtEpochMillis != null && nowMillis >= expiresAtEpochMillis
}

internal sealed class ProposalValidationResult {
    data class Valid(val proposal: ValidatedReminderProposal) : ProposalValidationResult()
    data class Invalid(val reason: String) : ProposalValidationResult()
}

internal object ReminderProposalContract {
    private val TIME_24H = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")
    private val PHONE_PATTERN = Regex("^\\+?[0-9][0-9\\-\\s]{5,24}$")

    fun fromCompanion(draft: ValidatedReminderDraft): ValidatedReminderProposal = with(draft.reminder) {
        ValidatedReminderProposal(
            draft.draftId.toString(), draft.version, draft.expiresAtEpochMillis, medicineName, localTime,
            scheduledDate ?: LocalDate.now(ZoneId.of(timezone)).toString(), timezone, recurrence.wireValue,
            instruction,
        )
    }

    fun parseAndValidate(json: JSONObject, nowMillis: Long = System.currentTimeMillis()): ProposalValidationResult {
        if (json.optString("type") != "create_reminder") {
            return ProposalValidationResult.Invalid("Unsupported action type.")
        }
        val draftId = json.optString("draft_id").trim()
        if (draftId.isEmpty() || draftId.length > 128) {
            return ProposalValidationResult.Invalid("Missing or invalid draft_id.")
        }
        val version = json.optInt("version", -1)
        if (version < 1) {
            return ProposalValidationResult.Invalid("Invalid draft version.")
        }
        if (!json.optBoolean("requires_confirmation", false)) {
            return ProposalValidationResult.Invalid("Confirmation is mandatory before scheduling.")
        }
        val rawExpiresAt = json.optString("expires_at").trim()
        val expiresAtEpochMillis = if (rawExpiresAt.isEmpty()) {
            null
        } else {
            val parsed = runCatching { OffsetDateTime.parse(rawExpiresAt).toInstant().toEpochMilli() }.getOrNull()
                ?: return ProposalValidationResult.Invalid("Invalid expires_at timestamp.")
            if (parsed <= nowMillis) {
                return ProposalValidationResult.Invalid("This reminder proposal has expired.")
            }
            parsed
        }

        // Member 1's API_CONTRACT uses "reminder"; keep "payload" fallback for backward compatibility.
        val payload = json.optJSONObject("reminder") ?: json.optJSONObject("payload")
            ?: return ProposalValidationResult.Invalid("Missing reminder payload.")

        val medicineName = payload.optString("medicine_name").trim()
        if (medicineName.isEmpty() || medicineName.length > 120) {
            return ProposalValidationResult.Invalid("Medicine name is required.")
        }
        val time = payload.optString("local_time").trim().ifEmpty { payload.optString("time").trim() }
        if (!TIME_24H.matches(time)) {
            return ProposalValidationResult.Invalid("Ambiguous or invalid time; expected 24h HH:MM.")
        }
        val timezone = payload.optString("timezone", "Asia/Kolkata").trim()
        val zoneId = runCatching { ZoneId.of(timezone) }.getOrNull()
            ?: return ProposalValidationResult.Invalid("Invalid timezone.")

        val recurrence = payload.optString("recurrence").trim()
        if (recurrence !in setOf("once", "daily", "weekly")) {
            return ProposalValidationResult.Invalid("Recurrence must be once, daily, or weekly.")
        }
        val rawDate = if (payload.has("scheduled_date") && !payload.isNull("scheduled_date")) {
            payload.optString("scheduled_date").trim()
        } else if (payload.has("date") && !payload.isNull("date")) {
            payload.optString("date").trim()
        } else {
            ""
        }
        val dateStr = if (rawDate.isEmpty()) {
            if (recurrence == "once" || recurrence == "weekly") {
                return ProposalValidationResult.Invalid("scheduled_date is required for once and weekly reminders.")
            }
            LocalDate.now(zoneId).toString()
        } else {
            runCatching { LocalDate.parse(rawDate).toString() }.getOrNull()
                ?: return ProposalValidationResult.Invalid("Invalid date; expected YYYY-MM-DD.")
        }
        val instructions = if (payload.has("instruction") && !payload.isNull("instruction")) {
            payload.optString("instruction").trim().takeIf { it.isNotEmpty() }
        } else if (payload.has("instructions") && !payload.isNull("instructions")) {
            payload.optString("instructions").trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (instructions != null && instructions.length > 300) {
            return ProposalValidationResult.Invalid("Instructions exceed 300 characters.")
        }

        return ProposalValidationResult.Valid(
            ValidatedReminderProposal(
                draftId = draftId,
                version = version,
                expiresAtEpochMillis = expiresAtEpochMillis,
                medicineName = medicineName,
                time = LocalTime.parse(time).toString().take(5),
                date = dateStr,
                timezone = zoneId.id,
                recurrence = recurrence,
                instructions = instructions,
            ),
        )
    }

    fun isValidPhoneNumber(phone: String): Boolean {
        val cleaned = phone.trim()
        val digits = cleaned.count { it.isDigit() }
        return PHONE_PATTERN.matches(cleaned) && digits in 6..15
    }
}
