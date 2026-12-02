package org.eldercompanion.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import java.util.Locale
import org.eldercompanion.app.companion.Avatar
import org.eldercompanion.app.companion.ReminderRecurrence
import org.eldercompanion.app.companion.ReminderDraftReceiver
import org.eldercompanion.app.companion.ReminderSchedulingResult
import org.eldercompanion.app.companion.ValidatedReminderDraft
import org.eldercompanion.app.handwriting.HandwritingScreen
import org.eldercompanion.app.healthcare.EmergencyHelpScreen
import org.eldercompanion.app.healthcare.ReminderProposalContract
import org.eldercompanion.app.healthcare.RemindersScreen

private enum class CareDestination { WRITE, REMINDERS, CONTACTS, HELP }

class MainActivity : ComponentActivity() {
    private lateinit var model: CompanionModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = ViewModelProvider(this)[CompanionModel::class.java]
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Color(0xFF175C48),
                background = Color(0xFFF9F8F1),
                surface = Color(0xFFF9F8F1),
                secondaryContainer = Color(0xFFD7EBDF),
            )) { CompanionApp(model) }
        }
    }

    override fun onStop() {
        model.onBackground()
        super.onStop()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionApp(model: CompanionModel) {
    val context = LocalContext.current
    val resources = remember(context, model.locale) {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(model.locale))
        context.createConfigurationContext(configuration).resources
    }
    val label: (Int) -> String = { resources.getString(it) }
    val entranceFinished by remember(model) { derivedStateOf { model.entrance.finished } }
    LaunchedEffect(model.inConversation, model.reducedMotion) {
        if (model.inConversation || model.reducedMotion) model.entrance.finish()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (model.inConversation) {
            if (granted) model.record() else model.microphoneDenied()
        }
    }
    val record: () -> Unit = {
        if (model.canRecord) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                model.record()
            } else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    var destination by remember { mutableStateOf<CareDestination?>(null) }
    var handedOffDraft by remember(model) { mutableStateOf<ValidatedReminderDraft?>(null) }
    var handwritingRejected by remember { mutableStateOf(false) }
    DisposableEffect(model) {
        model.setReminderDraftReceiver(ReminderDraftReceiver { handedOffDraft = it })
        onDispose { model.setReminderDraftReceiver(ReminderDraftReceiver {}) }
    }
    LaunchedEffect(model.signedIn) {
        if (!model.signedIn) handedOffDraft = null
    }
    val activeDraft = model.pendingReminderDraft?.let { pending ->
        handedOffDraft?.takeIf { it == pending } ?: pending
    }
    BackHandler(model.inConversation || destination != null) {
        if (destination != null) destination = null else model.leaveConversation()
    }
    Scaffold { padding ->
        val frame = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp)
        val section = destination
        if (section == CareDestination.WRITE) {
            Column(frame.imePadding()) {
                if (handwritingRejected) Text(label(R.string.handwriting_handoff_unavailable))
                HandwritingScreen(
                    locale = model.locale, onLocaleChange = { model.locale = it }, label = label,
                    onBack = { destination = null },
                    onSendToConversation = {
                        handwritingRejected = !model.prepareConfirmedInput(it, InputSource.HANDWRITING, model.locale)
                        if (!handwritingRejected) destination = null
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (section == CareDestination.REMINDERS) {
            RemindersScreen(
                ownerId = model.healthcareOwnerId,
                pendingProposal = activeDraft?.let(ReminderProposalContract::fromCompanion),
                onConfirmProposal = { model.confirmHealthcareDraft(requireNotNull(activeDraft)) },
                onCancelProposal = { model.cancelHealthcareDraft(requireNotNull(activeDraft)) },
                onRetrySchedule = model::retryHealthcareSchedule,
                label = label, onBack = { destination = null }, modifier = frame.imePadding(),
            )
        } else if (section == CareDestination.HELP || section == CareDestination.CONTACTS) {
            EmergencyHelpScreen(
                ownerId = model.healthcareOwnerId, label = label, onBack = { destination = null },
                modifier = frame.imePadding(), openContacts = section == CareDestination.CONTACTS,
            )
        } else if (model.inConversation) {
            ConversationScreen(model, label, record, { destination = CareDestination.REMINDERS }, frame.imePadding())
        } else {
            Column(frame.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val stageHeight = if (LocalConfiguration.current.screenHeightDp >= 760) 330.dp else 264.dp
                Box(Modifier.fillMaxWidth().height(stageHeight)) {
                    Avatar(model.activity, model.mouth, model.reducedMotion, Modifier.fillMaxSize(),
                        entrance = model.entrance)
                    if (!model.reducedMotion && !entranceFinished) {
                        FilledTonalButton(model.entrance::finish,
                            Modifier.align(Alignment.TopEnd).padding(6.dp).heightIn(min = 48.dp)) {
                            Text(label(R.string.skip_entrance))
                        }
                    }
                }
                Text(label(R.string.companion), style = MaterialTheme.typography.bodyLarge)
                Text(label(R.string.welcome), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium)
                Button({
                    model.inConversation = true
                    record()
                }, Modifier.fillMaxWidth().heightIn(min = 62.dp)) {
                    Text(label(R.string.talk), style = MaterialTheme.typography.titleLarge)
                }
                OutlinedButton({ model.inConversation = true }, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                    Text(label(R.string.type), style = MaterialTheme.typography.titleLarge)
                }
                Text(label(R.string.language), style = MaterialTheme.typography.titleMedium)
                LanguagePicker(model, label)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label(R.string.reduced_motion), Modifier.weight(1f))
                    Switch(model.reducedMotion, { model.reducedMotion = it }, modifier = Modifier.semantics {
                        contentDescription = label(R.string.reduced_motion)
                    })
                }
                for ((target, name) in listOf(
                    CareDestination.WRITE to R.string.write,
                    CareDestination.REMINDERS to R.string.reminders,
                    CareDestination.CONTACTS to R.string.manage_trusted_contacts,
                    CareDestination.HELP to R.string.help,
                )) {
                    OutlinedButton({
                        handwritingRejected = false
                        destination = target
                    }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(label(name), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguagePicker(model: CompanionModel, label: (Int) -> String) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((code, name) in listOf("en-IN" to R.string.english, "ml-IN" to R.string.malayalam)) {
            FilterChip(model.locale == code, { model.locale = code }, { Text(label(name)) },
                enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationScreen(
    model: CompanionModel, label: (Int) -> String, record: () -> Unit, review: () -> Unit, modifier: Modifier,
) {
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val focus = LocalFocusManager.current
    Column(modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(model::leaveConversation, Modifier.heightIn(min = 48.dp)) {
                Text(label(R.string.home))
            }
            if (model.signedIn) {
                OutlinedButton(model::toggleMute, Modifier.heightIn(min = 48.dp)) {
                    Text(label(if (model.muted) R.string.unmute else R.string.mute))
                }
                OutlinedButton(model::signOut, Modifier.heightIn(min = 48.dp)) {
                    Text(label(R.string.sign_out))
                }
            }
        }
        if (!model.signedIn) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!keyboardOpen) Avatar(model.activity, model.mouth, model.reducedMotion,
                    Modifier.align(Alignment.CenterHorizontally).size(140.dp))
                Text(label(R.string.conversation), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium)
                Text(label(R.string.disclosure), style = MaterialTheme.typography.bodyLarge)
                Text(label(R.string.speech_disclosure), style = MaterialTheme.typography.bodyLarge)
                SignIn(model, label)
                Status(model, label)
            }
        } else {
            if (!keyboardOpen) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val config = LocalConfiguration.current
                    val stageHeight = if (config.screenHeightDp >= 720 && config.fontScale < 1.5f) 170.dp else 132.dp
                    Avatar(model.activity, model.mouth, model.reducedMotion,
                        Modifier.widthIn(max = 165.dp).width(stageHeight).height(stageHeight))
                    Column(Modifier.weight(1f)) {
                        Text(label(R.string.companion), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium)
                        LanguagePicker(model, label)
                    }
                }
            }
            val scroll = rememberLazyListState()
            val pendingDraft = model.pendingReminderDraft?.takeUnless { keyboardOpen }
            val schedulingResult = model.reminderSchedulingResult
            LaunchedEffect(model.history, pendingDraft, schedulingResult) {
                val lastItem = (model.history.size - 1).coerceAtLeast(0) +
                    (if (pendingDraft != null) 1 else 0) + (if (schedulingResult != null) 1 else 0)
                if (lastItem > 0 || model.history.isNotEmpty()) scroll.scrollToItem(lastItem)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (model.history.isEmpty()) item { Text(label(R.string.start)) }
                items(model.history) { message ->
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = if (message.user) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.fillMaxWidth().padding(10.dp)) {
                            Text(label(if (message.user) R.string.you else R.string.companion),
                                style = MaterialTheme.typography.titleMedium)
                            Text(message.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (pendingDraft != null) {
                    item {
                        ReminderDraftBanner(pendingDraft, label)
                        OutlinedButton(review, Modifier.heightIn(min = 48.dp)) {
                            Text(label(R.string.review_ai_proposal))
                        }
                    }
                }
                if (schedulingResult != null) {
                    item {
                        val status = when (schedulingResult) {
                            is ReminderSchedulingResult.Scheduled -> R.string.reminder_scheduled
                            ReminderSchedulingResult.Failed -> R.string.reminder_scheduling_failed
                            ReminderSchedulingResult.Cancelled -> R.string.reminder_draft_cancelled
                        }
                        Text(label(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            Status(model, label)
            if (!model.busy) {
                OutlinedTextField(model.draft, model::editDraft, Modifier.fillMaxWidth(), maxLines = 3,
                    label = {
                        Text(label(when (model.draftSource) {
                            InputSource.VOICE -> R.string.transcript
                            InputSource.HANDWRITING -> R.string.handwriting_preview
                            InputSource.TYPED -> R.string.message
                        }))
                    })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ focus.clearFocus(); record() }, Modifier.heightIn(min = 54.dp), enabled = model.canRecord) {
                        Text(label(R.string.talk))
                    }
                    Button({ focus.clearFocus(); model.send() }, Modifier.heightIn(min = 54.dp),
                        enabled = model.draft.isNotBlank()) { Text(label(R.string.send)) }
                    if (model.canReplay && !model.canRetry && !keyboardOpen) {
                        OutlinedButton(model::replay, Modifier.heightIn(min = 48.dp)) { Text(label(R.string.replay)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Status(model: CompanionModel, label: (Int) -> String) {
    val notice = when (model.activity) {
        ActivityState.SIGNING_IN -> label(R.string.signing_in)
        ActivityState.LISTENING -> label(R.string.listening)
        ActivityState.TRANSCRIBING -> label(R.string.transcribing)
        ActivityState.THINKING -> label(R.string.waiting)
        ActivityState.SYNTHESIZING -> label(R.string.preparing_audio)
        ActivityState.SPEAKING -> label(if (model.paused) R.string.paused else R.string.speaking)
        ActivityState.ERROR -> model.failure?.let { label(failureLabel(it)) }
        ActivityState.IDLE -> null
    }
    if (notice != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge)
            if (model.activity == ActivityState.LISTENING) {
                Text("0:" + model.elapsedSeconds.toString().padStart(2, '0'),
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (model.activity) {
            ActivityState.LISTENING -> Button(model::stopRecording, Modifier.heightIn(min = 52.dp)) {
                Text(label(R.string.stop_recording))
            }
            ActivityState.SPEAKING -> OutlinedButton(model::togglePause, Modifier.heightIn(min = 48.dp)) {
                Text(label(if (model.paused) R.string.resume_audio else R.string.pause_audio))
            }
            else -> Unit
        }
        if (model.busy) {
            OutlinedButton(model::cancel, Modifier.heightIn(min = 48.dp)) {
                Text(label(if (model.activity == ActivityState.SPEAKING) R.string.stop_speaking else R.string.cancel))
            }
        } else if (model.canRetry) {
            OutlinedButton(model::retry, Modifier.heightIn(min = 48.dp)) { Text(label(R.string.retry)) }
        }
    }
}

private fun failureLabel(failure: Failure): Int = when (failure) {
    Failure.SETUP -> R.string.error_setup
    Failure.SIGN_IN -> R.string.error_sign_in
    Failure.SESSION -> R.string.error_session
    Failure.OFFLINE -> R.string.error_offline
    Failure.TIMEOUT -> R.string.error_timeout
    Failure.BUSY -> R.string.error_busy
    Failure.INVALID -> R.string.error_invalid
    Failure.SERVICE -> R.string.error_service
    Failure.MICROPHONE_PERMISSION -> R.string.error_mic_permission
    Failure.RECORDING -> R.string.error_recording
    Failure.NO_SPEECH -> R.string.error_no_speech
    Failure.PLAYBACK -> R.string.error_playback
    Failure.SPEECH -> R.string.error_speech
}

@Composable
private fun ReminderDraftBanner(draft: ValidatedReminderDraft, label: (Int) -> String) {
    val recurrenceLabel = when (draft.reminder.recurrence) {
        ReminderRecurrence.DAILY -> label(R.string.recurrence_daily)
        ReminderRecurrence.ONCE -> label(R.string.recurrence_once)
        ReminderRecurrence.WEEKLY -> label(R.string.recurrence_weekly)
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label(R.string.reminder_draft_title), style = MaterialTheme.typography.titleSmall)
            Text(
                String.format(
                    Locale.forLanguageTag(draft.locale),
                    label(R.string.reminder_draft_summary),
                    draft.reminder.medicineName,
                    draft.reminder.localTime,
                    recurrenceLabel,
                    draft.version,
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(draft.reminder.timezone, style = MaterialTheme.typography.bodyMedium)
            draft.reminder.scheduledDate?.let { date ->
                Text(date, style = MaterialTheme.typography.bodyMedium)
            }
            draft.reminder.instruction?.let { note ->
                Text(note, style = MaterialTheme.typography.bodyMedium)
            }
            Text(label(R.string.reminder_draft_note), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SignIn(model: CompanionModel, label: (Int) -> String) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !model.busy,
        label = { Text(label(R.string.email)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !model.busy,
        label = { Text(label(R.string.password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Button({ model.signIn(email, password); password = "" },
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = !model.busy && email.isNotBlank() && password.isNotEmpty()) { Text(label(R.string.sign_in)) }
}
