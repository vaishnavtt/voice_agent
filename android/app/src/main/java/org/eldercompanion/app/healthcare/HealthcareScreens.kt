package org.eldercompanion.app.healthcare

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.eldercompanion.app.ApiFailure
import org.eldercompanion.app.Failure
import org.eldercompanion.app.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemindersScreen(
    ownerId: String?,
    pendingProposal: ValidatedReminderProposal?,
    onConfirmProposal: suspend () -> ScheduleResult,
    onCancelProposal: suspend () -> Unit,
    onRetrySchedule: suspend (String) -> ScheduleResult?,
    label: (Int) -> String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val repo = remember(context) { HealthcareRepository(context) }
    val scope = rememberCoroutineScope()

    var hasNotifPermission by remember { mutableStateOf(ReminderScheduler.hasNotificationPermission(context)) }
    var canExactAlarm by remember { mutableStateOf(ReminderScheduler.canScheduleExactAlarms(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifPermission = ReminderScheduler.hasNotificationPermission(context)
                canExactAlarm = ReminderScheduler.canScheduleExactAlarms(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotifPermission = granted
    }

    var editingReminder by remember { mutableStateOf<ReminderEntity?>(null) }
    var creatingNew by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf(false) }

    fun proposalAction(action: suspend () -> String?) {
        if (confirming) return
        confirming = true
        scope.launch {
            try {
                statusMessage = action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiFailure) {
                statusMessage = label(when (error.reason) {
                    Failure.OFFLINE -> R.string.error_offline
                    Failure.TIMEOUT -> R.string.error_timeout
                    Failure.SESSION -> R.string.error_session
                    Failure.INVALID -> R.string.proposal_stale
                    else -> R.string.error_service
                })
            } catch (_: Exception) {
                statusMessage = label(R.string.reminder_scheduling_failed)
            } finally {
                confirming = false
            }
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onBack, Modifier.heightIn(min = 52.dp)) {
            Text(label(R.string.home))
        }
        Text(
            label(R.string.reminders),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )

        if (ownerId == null) {
            Text(label(R.string.healthcare_sign_in_required), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }

        if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label(R.string.permission_notifications_needed), style = MaterialTheme.typography.bodyLarge)
                    Button(
                        onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(label(R.string.grant_permission))
                    }
                }
            }
        }

        if (!canExactAlarm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label(R.string.permission_exact_alarm_needed), style = MaterialTheme.typography.bodyLarge)
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    },
                                )
                            }
                            canExactAlarm = ReminderScheduler.canScheduleExactAlarms(context)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(label(R.string.open_alarm_settings))
                    }
                }
            }
        }

        if (pendingProposal != null) {
            ProposalConfirmationCard(
                proposal = pendingProposal,
                label = label,
                enabled = !confirming,
                onConfirm = { proposalAction { scheduleFeedback(onConfirmProposal(), label) } },
                onDismiss = { proposalAction { onCancelProposal(); label(R.string.reminder_draft_cancelled) } },
            )
        }

        if (statusMessage != null) {
            Text(
                statusMessage.orEmpty(),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
            )
        }

        if (creatingNew || editingReminder != null) {
            ReminderEditor(
                initial = editingReminder,
                label = label,
                onCancel = {
                    creatingNew = false
                    editingReminder = null
                },
                onConfirmedSave = { name, instructions, date, time, recurrence ->
                    scope.launch {
                        val (_, scheduleResult) = repo.saveConfirmedReminder(
                            ownerId = ownerId,
                            existingId = editingReminder?.id,
                            medicineName = name,
                            instructions = instructions,
                            date = date,
                            time = time,
                            timezone = editingReminder?.timezone ?: ZoneId.systemDefault().id,
                            recurrence = recurrence,
                            enabled = true,
                        )
                        canExactAlarm = ReminderScheduler.canScheduleExactAlarms(context)
                        statusMessage = scheduleFeedback(scheduleResult, label)
                        creatingNew = false
                        editingReminder = null
                    }
                },
            )
            return@Column
        }

        Button(
            onClick = { creatingNew = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(label(R.string.add_reminder), style = MaterialTheme.typography.titleLarge)
        }

        val reminders by repo.observeReminders(ownerId).collectAsState(initial = emptyList())
        val events by repo.observeRecentEvents(ownerId).collectAsState(initial = emptyList())

        if (reminders.isEmpty()) {
            Text(label(R.string.no_reminders), style = MaterialTheme.typography.bodyLarge)
        } else {
            for (reminder in reminders) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(reminder.medicineName, style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "${reminder.reminderTime} • ${reminder.reminderDate} • " +
                                        label(
                                            when (reminder.recurrence) {
                                                "daily" -> R.string.recurrence_daily
                                                "weekly" -> R.string.recurrence_weekly
                                                else -> R.string.recurrence_once
                                            },
                                        ),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (!reminder.instructions.isNullOrBlank()) {
                                    Text(reminder.instructions, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            Switch(
                                checked = reminder.enabled,
                                onCheckedChange = { enabled ->
                                    scope.launch {
                                        val res = repo.setReminderEnabled(ownerId, reminder.id, enabled)
                                        if (res != null) statusMessage = scheduleFeedback(res, label)
                                    }
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = "${reminder.medicineName} ${label(R.string.reminder_enabled)}"
                                },
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    proposalAction { onRetrySchedule(reminder.id)?.let { scheduleFeedback(it, label) } }
                                },
                                enabled = reminder.enabled,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.retry_reminder_schedule)) }
                            OutlinedButton(
                                onClick = { scope.launch { repo.recordEvent(ownerId, reminder.id, "taken") } },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.action_taken)) }
                            OutlinedButton(
                                onClick = { scope.launch { repo.recordEvent(ownerId, reminder.id, "snoozed") } },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.action_snooze)) }
                            OutlinedButton(
                                onClick = { scope.launch { repo.recordEvent(ownerId, reminder.id, "skipped") } },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.action_skip)) }
                            OutlinedButton(
                                onClick = { editingReminder = reminder },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.edit)) }
                            OutlinedButton(
                                onClick = { scope.launch { repo.deleteReminder(ownerId, reminder.id) } },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(label(R.string.delete)) }
                        }
                    }
                }
            }
        }

        if (events.isNotEmpty()) {
            Text(label(R.string.recent_activity), style = MaterialTheme.typography.titleLarge)
            val namesById = reminders.associate { it.id to it.medicineName }
            val fmt = remember { DateTimeFormatter.ofPattern("HH:mm, MMM d").withZone(ZoneId.systemDefault()) }
            for (ev in events.take(8)) {
                val medName = namesById[ev.reminderId] ?: label(R.string.reminders)
                val actionLabel = when (ev.action) {
                    "taken" -> label(R.string.action_taken)
                    "snoozed" -> label(R.string.action_snooze)
                    else -> label(R.string.action_skip)
                }
                Text(
                    "$medName — $actionLabel (${fmt.format(Instant.ofEpochMilli(ev.recordedAtMillis))})",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderEditor(
    initial: ReminderEntity?,
    label: (Int) -> String,
    onCancel: () -> Unit,
    onConfirmedSave: (name: String, instructions: String?, date: String, time: String, recurrence: String) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.medicineName.orEmpty()) }
    var time by remember { mutableStateOf(initial?.reminderTime ?: "08:00") }
    var date by remember { mutableStateOf(initial?.reminderDate ?: LocalDate.now().toString()) }
    var recurrence by remember { mutableStateOf(initial?.recurrence ?: "daily") }
    var instructions by remember { mutableStateOf(initial?.instructions.orEmpty()) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var showReviewDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            label(if (initial == null) R.string.add_reminder else R.string.edit_reminder),
            style = MaterialTheme.typography.titleLarge,
        )
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 120) name = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.medicine_name)) },
            singleLine = true,
        )
        OutlinedTextField(
            value = time,
            onValueChange = { if (it.length <= 5) time = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.reminder_time_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = date,
            onValueChange = { if (it.length <= 10) date = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.reminder_date_label)) },
            singleLine = true,
        )
        Text(label(R.string.recurrence_label), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(
                selected = recurrence == "daily",
                onClick = { recurrence = "daily" },
                label = { Text(label(R.string.recurrence_daily)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = recurrence == "weekly",
                onClick = { recurrence = "weekly" },
                label = { Text(label(R.string.recurrence_weekly)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = recurrence == "once",
                onClick = { recurrence = "once" },
                label = { Text(label(R.string.recurrence_once)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        OutlinedTextField(
            value = instructions,
            onValueChange = { if (it.length <= 300) instructions = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.reminder_instructions)) },
            maxLines = 3,
        )
        if (validationError != null) {
            Text(validationError.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onCancel, Modifier.weight(1f).heightIn(min = 52.dp)) {
                Text(label(R.string.cancel))
            }
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    val trimmedTime = time.trim()
                    val trimmedDate = date.trim()
                    val timeValid = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$").matches(trimmedTime)
                    val dateValid = runCatching { LocalDate.parse(trimmedDate) }.isSuccess
                    validationError = when {
                        trimmedName.isEmpty() -> label(R.string.error_medicine_required)
                        !timeValid -> label(R.string.error_time_format)
                        !dateValid -> label(R.string.error_date_format)
                        else -> null
                    }
                    if (validationError == null) {
                        showReviewDialog = true
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) {
                Text(label(R.string.review_reminder))
            }
        }
    }

    if (showReviewDialog) {
        AlertDialog(
            onDismissRequest = { showReviewDialog = false },
            title = { Text(label(R.string.confirm_reminder_title)) },
            text = {
                Text(
                    "${name.trim()}\n${time.trim()} • ${date.trim()} • " +
                        label(
                            when (recurrence) {
                                "daily" -> R.string.recurrence_daily
                                "weekly" -> R.string.recurrence_weekly
                                else -> R.string.recurrence_once
                            },
                        ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReviewDialog = false
                        onConfirmedSave(name.trim(), instructions.trim().takeIf { it.isNotEmpty() }, date.trim(), time.trim(), recurrence)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(label(R.string.confirm_and_schedule))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showReviewDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(label(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun ProposalConfirmationCard(
    proposal: ValidatedReminderProposal,
    label: (Int) -> String,
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label(R.string.ai_proposal_title), style = MaterialTheme.typography.titleLarge)
            Text(
                "${proposal.medicineName} — ${proposal.time} (${proposal.date}, ${proposal.timezone})",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(label(when (proposal.recurrence) {
                "daily" -> R.string.recurrence_daily
                "weekly" -> R.string.recurrence_weekly
                else -> R.string.recurrence_once
            }))
            if (!proposal.instructions.isNullOrBlank()) {
                Text(proposal.instructions, style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onDismiss, Modifier.weight(1f).heightIn(min = 48.dp), enabled = enabled) {
                    Text(label(R.string.cancel))
                }
                Button(onConfirm, Modifier.weight(1f).heightIn(min = 48.dp), enabled = enabled) {
                    Text(label(R.string.confirm_and_schedule))
                }
            }
        }
    }
}

@Composable
internal fun EmergencyHelpScreen(
    ownerId: String?,
    label: (Int) -> String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    openContacts: Boolean = false,
) {
    val context = LocalContext.current
    val repo = remember(context) { HealthcareRepository(context) }
    val scope = rememberCoroutineScope()

    var showContactsManager by remember(openContacts) { mutableStateOf(openContacts) }
    var dialError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        OutlinedButton(onBack, Modifier.heightIn(min = 52.dp)) {
            Text(label(R.string.home))
        }
        Text(
            label(R.string.help),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(label(R.string.emergency_honest_notice), style = MaterialTheme.typography.bodyLarge)

        if (ownerId == null) {
            Text(label(R.string.healthcare_sign_in_required), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }

        val contacts by repo.observeContacts(ownerId).collectAsState(initial = emptyList())
        val primary = contacts.firstOrNull { it.isPrimary } ?: contacts.firstOrNull()

        if (!showContactsManager) {
            if (primary == null) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(
                        label(R.string.no_trusted_contact),
                        Modifier.fillMaxWidth().padding(14.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label(R.string.primary_trusted_contact), style = MaterialTheme.typography.titleMedium)
                        Text(primary.contactName, style = MaterialTheme.typography.headlineSmall)
                        Text(primary.phoneNumber, style = MaterialTheme.typography.titleLarge)
                        if (!primary.relationship.isNullOrBlank()) {
                            Text(primary.relationship, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                Button(
                    onClick = {
                        dialError = null
                        if (!ReminderProposalContract.isValidPhoneNumber(primary.phoneNumber)) {
                            dialError = label(R.string.error_invalid_phone)
                            return@Button
                        }
                        val dialIntent = Intent(
                            Intent.ACTION_DIAL,
                            Uri.fromParts("tel", primary.phoneNumber.trim(), null),
                        )
                        try {
                            context.startActivity(dialIntent)
                        } catch (_: ActivityNotFoundException) {
                            dialError = label(R.string.error_no_dialer)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                ) {
                    Text(label(R.string.open_phone_dialer), style = MaterialTheme.typography.titleLarge)
                }
            }

            if (dialError != null) {
                Text(
                    dialError.orEmpty(),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            OutlinedButton(
                onClick = { showContactsManager = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) {
                Text(label(R.string.manage_trusted_contacts), style = MaterialTheme.typography.titleMedium)
            }
        } else {
            TrustedContactsManager(
                contacts = contacts,
                label = label,
                onDone = { showContactsManager = false },
                onSave = { existingId, name, phone, rel, isPrimary ->
                    scope.launch {
                        repo.saveContact(ownerId, existingId, name, phone, rel, isPrimary)
                    }
                },
                onDelete = { contactId ->
                    scope.launch { repo.deleteContact(ownerId, contactId) }
                },
            )
        }
    }
}

@Composable
private fun TrustedContactsManager(
    contacts: List<TrustedContactEntity>,
    label: (Int) -> String,
    onDone: () -> Unit,
    onSave: (existingId: String?, name: String, phone: String, relationship: String?, isPrimary: Boolean) -> Unit,
    onDelete: (String) -> Unit,
) {
    var editingId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var relationship by remember { mutableStateOf("") }
    var isPrimary by remember { mutableStateOf(contacts.isEmpty()) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label(R.string.manage_trusted_contacts), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 120) name = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.contact_name)) },
            singleLine = true,
        )
        OutlinedTextField(
            value = phone,
            onValueChange = { if (it.length <= 26) phone = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.contact_phone)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        OutlinedTextField(
            value = relationship,
            onValueChange = { if (it.length <= 80) relationship = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label(R.string.contact_relationship)) },
            singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label(R.string.set_primary_contact), Modifier.weight(1f))
            Switch(
                checked = isPrimary,
                onCheckedChange = { isPrimary = it },
                modifier = Modifier.semantics { contentDescription = label(R.string.set_primary_contact) },
            )
        }
        if (errorText != null) {
            Text(errorText.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onDone, Modifier.weight(1f).heightIn(min = 52.dp)) {
                Text(label(R.string.done))
            }
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    val trimmedPhone = phone.trim()
                    errorText = when {
                        trimmedName.isEmpty() -> label(R.string.error_contact_name_required)
                        !ReminderProposalContract.isValidPhoneNumber(trimmedPhone) -> label(R.string.error_invalid_phone)
                        else -> null
                    }
                    if (errorText == null) {
                        onSave(editingId, trimmedName, trimmedPhone, relationship.trim().takeIf { it.isNotEmpty() }, isPrimary)
                        editingId = null
                        name = ""
                        phone = ""
                        relationship = ""
                        isPrimary = false
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) {
                Text(label(R.string.save_contact))
            }
        }

        for (contact in contacts) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            contact.contactName + if (contact.isPrimary) " (${label(R.string.primary_badge)})" else "",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(contact.phoneNumber, style = MaterialTheme.typography.bodyLarge)
                    }
                    OutlinedButton(
                        onClick = {
                            editingId = contact.id
                            name = contact.contactName
                            phone = contact.phoneNumber
                            relationship = contact.relationship.orEmpty()
                            isPrimary = contact.isPrimary
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(label(R.string.edit)) }
                    OutlinedButton(
                        onClick = { onDelete(contact.id) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(label(R.string.delete)) }
                }
            }
        }
    }
}

private fun scheduleFeedback(result: ScheduleResult, label: (Int) -> String): String =
    when (result.status) {
        ScheduleStatus.SCHEDULED_EXACT -> label(R.string.reminder_scheduled_ok)
        ScheduleStatus.DISABLED_NOT_SCHEDULED -> label(R.string.reminder_saved_disabled)
        ScheduleStatus.REMOVED_ON_DEVICE -> label(R.string.reminder_removed_on_device)
        ScheduleStatus.EXACT_ALARM_PERMISSION_DENIED -> label(R.string.permission_exact_alarm_needed)
        ScheduleStatus.NOTIFICATION_PERMISSION_DENIED -> label(R.string.permission_notifications_needed)
        ScheduleStatus.INVALID_SCHEDULE -> label(R.string.error_schedule_past_or_invalid)
    }
