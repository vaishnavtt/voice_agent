package org.eldercompanion.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.eldercompanion.app.companion.ConversationReply
import org.eldercompanion.app.companion.DraftRejectionReason
import org.eldercompanion.app.companion.HandoffOutcome
import org.eldercompanion.app.companion.ReminderDraftReceiver
import org.eldercompanion.app.companion.ReminderRecurrence
import org.eldercompanion.app.companion.ReminderSchedulingResult
import org.eldercompanion.app.companion.ValidatedReminderDraft
import org.eldercompanion.app.speech.Microphone
import org.eldercompanion.app.speech.Mouth
import org.eldercompanion.app.speech.Recorder
import org.eldercompanion.app.speech.SPEECH_RATE
import org.eldercompanion.app.speech.WaveAudio
import org.json.JSONObject

internal fun fixtureToken(): String {
    val payload = JSONObject()
        .put("iss", "https://test.supabase.co/auth/v1")
        .put("aud", "authenticated").put("role", "authenticated")
        .put("sub", "f932441f-317c-4769-9155-0dfaf35bda11")
        .put("exp", System.currentTimeMillis() / 1000L + 300).toString()
    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray())
    return "e30.$encoded.fixtureSignature"
}

private suspend fun waitUntil(description: String, condition: () -> Boolean) {
    val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
    while (!condition()) {
        check(android.os.SystemClock.elapsedRealtime() < deadline) { description }
        delay(16)
    }
}

internal suspend fun verifyCompanion(context: Context): String = withContext(Dispatchers.Main) {
    val api = Api()
    val testToken = fixtureToken()
    val samples = ShortArray(SPEECH_RATE / 3) { if (it % 32 < 16) -5500 else 5500 }
    val wav = WaveAudio.encode(samples, samples.size)
    val unauthorized = runCatching { api.transcribe("invalid", wav, "en-IN") }.exceptionOrNull()
    check((unauthorized as? ApiFailure)?.reason == Failure.SESSION) { "Speech authentication" }
    check(api.transcribe(testToken, wav, "en-IN") == "Good morning") { "English transcription fixture" }
    val sent = mutableListOf<Pair<UUID, InputSource>>()
    var offline = false
    val backend = object : CompanionBackend by api {
        override suspend fun signIn(email: String, password: String) = testToken
        override suspend fun signOut(token: String) = Unit
        override suspend fun send(token: String, id: UUID, text: String, locale: String, source: InputSource): ConversationReply {
            if (offline) throw ApiFailure(Failure.OFFLINE)
            sent.add(id to source)
            return api.send(token, id, text, locale, source)
        }
    }
    val model = CompanionModel(context.applicationContext as Application, backend, Recorder { stop, elapsed ->
        elapsed(1)
        while (!stop.get()) delay(15)
        wav
    })
    try {
        model.signIn("fixture", "fixture")
        waitUntil("fixture sign-in did not complete") { model.signedIn && !model.busy }
        model.microphoneDenied()
        check(model.activity == ActivityState.ERROR && model.failure == Failure.MICROPHONE_PERMISSION)
        model.locale = "ml-IN"
        model.record()
        model.record()
        check(model.activity == ActivityState.LISTENING && model.elapsedSeconds == 1)
        model.stopRecording()
        waitUntil("editable Malayalam transcript was missing") { !model.busy && model.draft == "നമസ്കാരം" }
        check(model.draftSource == InputSource.VOICE && model.history.isEmpty())
        model.editDraft("നമസ്കാരം!")
        model.send()
        check(model.activity == ActivityState.THINKING)
        waitUntil("first playback did not start") { model.activity == ActivityState.SPEAKING }
        check(model.mouth == Mouth.Closed) { "Mouth opened before audio and through initial silence" }
        waitUntil("Malayalam amplitude did not open the mouth") { model.mouth.opening > .1f }
        model.togglePause()
        delay(150)
        check(model.paused && model.mouth == Mouth.Closed) { "Paused mouth should close" }
        model.togglePause()
        waitUntil("mouth did not resume with playback") { model.mouth.opening > .1f }
        model.cancel()
        check(model.activity == ActivityState.IDLE && model.mouth == Mouth.Closed)
        delay(180)
        check(model.history.first().text == "നമസ്കാരം!")

        model.locale = "en-IN"
        model.editDraft("Good morning")
        model.send()
        waitUntil("English playback did not start") { model.activity == ActivityState.SPEAKING }
        waitUntil("English viseme did not drive playback") { model.mouth.opening > .1f }
        waitUntil("mouth did not close during playback silence") {
            model.activity == ActivityState.SPEAKING && model.mouth == Mouth.Closed
        }
        waitUntil("playback did not finish") { model.activity == ActivityState.IDLE }
        check(model.mouth == Mouth.Closed)
        check(model.history.last().text == "Fixture context entries: 3")
        check(sent.map { it.second } == listOf(InputSource.VOICE, InputSource.TYPED))
        check(sent.map { it.first }.distinct().size == 1)

        model.replay()
        waitUntil("replay did not start") { model.activity == ActivityState.SPEAKING }
        model.cancel()
        check(sent.size == 2 && model.mouth == Mouth.Closed)
        delay(180)

        model.record()
        check(model.activity == ActivityState.LISTENING)
        model.onBackground()
        delay(50)
        check(model.activity == ActivityState.IDLE && model.mouth == Mouth.Closed)
        check(model.prepareConfirmedInput("Typed from a handwriting fixture", InputSource.HANDWRITING, "en-IN"))
        offline = true
        model.send()
        waitUntil("offline state was not shown") { model.activity == ActivityState.ERROR }
        check(model.failure == Failure.OFFLINE && model.draftSource == InputSource.HANDWRITING)
        check(model.draft.isNotBlank() && model.canRetry)
        model.toggleMute()
        offline = false
        model.retry()
        waitUntil("confirmed handwriting did not join the conversation") { model.activity == ActivityState.IDLE }
        check(sent.map { it.first }.distinct().size == 1 && sent.last().second == InputSource.HANDWRITING)
        check(model.history.last().text == "Fixture context entries: 5")

        model.editDraft("Unsaved fixture text")
        model.signOut()
        check(!model.signedIn && model.history.isEmpty() && model.draft.isEmpty() && !model.canReplay)
        val signedOut = runCatching { model.withAuthenticatedSession { error("Unexpected bearer") } }.exceptionOrNull()
        check((signedOut as? ApiFailure)?.reason == Failure.SESSION)
        model.signIn("fixture", "fixture")
        waitUntil("fixture re-sign-in did not complete") { model.signedIn && !model.busy }
        model.editDraft("First message of a new session")
        model.send()
        waitUntil("fresh fixture conversation did not complete") { model.activity == ActivityState.IDLE }
        check(sent.last().first != sent.first().first && model.history.last().text == "Fixture context entries: 1")
    } finally {
        model.cancel()
    }

    verifyReminderDecodeAndMultimodalHandoff(context, api, testToken, wav)

    val microphone = if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED) {
        withTimeout(5000) {
            coroutineScope {
                val stop = AtomicBoolean()
                launch { delay(550); stop.set(true) }
                val captured = Microphone().record(stop) {}
                if (captured.isNotEmpty()) check(WaveAudio.decode(captured).isNotEmpty())
            }
        }
        "AudioRecord opened and released"
    } else "AudioRecord permission unavailable"
    "HTTP speech/auth; cross-mode context; reminder handoff and result fixtures (en/ml); session clearing and fresh conversation; playback/viseme and amplitude; silence/pause/cancel; offline/retry; $microphone."
}

private suspend fun verifyReminderDecodeAndMultimodalHandoff(
    context: Context,
    api: Api,
    testToken: String,
    wav: ByteArray,
) {
    // 1. Invalid JSON action payloads must be rejected by Api.decodeConversationReply.
    val checkCid = UUID.randomUUID()
    val validActionJson = JSONObject()
        .put("type", "create_reminder")
        .put("draft_id", UUID.randomUUID().toString())
        .put("version", 1)
        .put("requires_confirmation", true)
        .put("expires_at", "2099-12-02T15:45:00Z")
        .put("reminder", JSONObject()
            .put("medicine_name", "Demo Medicine A")
            .put("local_time", "20:00")
            .put("timezone", "Asia/Kolkata")
            .put("recurrence", "daily")
            .put("scheduled_date", JSONObject.NULL)
            .put("instruction", JSONObject.NULL))
    fun envelope(action: Any?) = JSONObject()
        .put("request_id", UUID.randomUUID().toString())
        .put("conversation_id", checkCid.toString())
        .put("reply_text", "Please confirm.")
        .put("locale", "en-IN")
        .put("action", action ?: JSONObject.NULL)

    check(api.decodeConversationReply(envelope(validActionJson), checkCid, "en-IN").action != null)
    val badCases = listOf(
        JSONObject(validActionJson.toString()).put("type", "delete_reminder"),
        JSONObject(validActionJson.toString()).put("requires_confirmation", false),
        JSONObject(validActionJson.toString()).put("version", 0),
        JSONObject(validActionJson.toString()).put(
            "reminder",
            JSONObject(validActionJson.getJSONObject("reminder").toString()).put("medicine_name", "medicine"),
        ),
        JSONObject(validActionJson.toString()).put(
            "reminder",
            JSONObject(validActionJson.getJSONObject("reminder").toString()).put("local_time", "8:00"),
        ),
    )
    for (bad in badCases) {
        val failed = runCatching { api.decodeConversationReply(envelope(bad), checkCid, "en-IN") }.exceptionOrNull()
        check((failed as? ApiFailure)?.reason == Failure.SERVICE) { "Expected SERVICE rejection for invalid action" }
    }

    // 2. Multimodal English & Malayalam voice -> handwriting -> healthcare handoff over real HTTP fixture.
    for (locale in listOf("en-IN", "ml-IN")) {
        val voiceUtterance = if (locale == "en-IN") {
            "Remind me to take my medicine daily at 8 PM."
        } else {
            "രാത്രി 8 മണിക്ക് എന്റെ മരുന്ന് കഴിക്കാൻ ഓർമ്മിപ്പിക്കുക"
        }
        val handwritingText = if (locale == "en-IN") {
            "Demo Medicine A"
        } else {
            "ഡെമോ മെഡിസിൻ എ, എല്ലാ ദിവസവും"
        }
        val expectedMedicine = if (locale == "en-IN") "Demo Medicine A" else "ഡെമോ മെഡിസിൻ എ"

        val delivered = mutableListOf<ValidatedReminderDraft>()
        val conversationIds = mutableListOf<UUID>()
        val sources = mutableListOf<InputSource>()
        val backend = object : CompanionBackend by api {
            override suspend fun signIn(email: String, password: String) = testToken
            override suspend fun signOut(token: String) = Unit
            override suspend fun transcribe(token: String, wav: ByteArray, locale: String) = voiceUtterance
            override suspend fun send(
                token: String,
                id: UUID,
                text: String,
                locale: String,
                source: InputSource,
            ): ConversationReply {
                conversationIds.add(id)
                sources.add(source)
                return api.send(token, id, text, locale, source)
            }
        }
        val model = CompanionModel(
            context.applicationContext as Application,
            backend,
            Recorder { stop, elapsed ->
                elapsed(1)
                while (!stop.get()) delay(15)
                wav
            },
            ReminderDraftReceiver { delivered.add(it) },
        )
        try {
            model.locale = locale
            model.signIn("fixture", "fixture")
            waitUntil("reminder fixture sign-in did not complete") { model.signedIn && !model.busy }

            // Voice turn asks for medicine name; playback still runs cleanly and no proposal exists yet.
            model.record()
            model.stopRecording()
            waitUntil("voice reminder draft missing ($locale)") { !model.busy && model.draft == voiceUtterance }
            model.send()
            waitUntil("voice clarification playback did not start ($locale)") { model.activity == ActivityState.SPEAKING }
            waitUntil("voice clarification playback did not finish ($locale)") { model.activity == ActivityState.IDLE }
            check(model.pendingReminderDraft == null && delivered.isEmpty())

            // Confirmed handwriting turn continues the same conversation and delivers validated proposal to healthcare handoff.
            check(model.prepareConfirmedInput(handwritingText, InputSource.HANDWRITING, locale))
            model.send()
            waitUntil("handwriting reminder proposal playback did not start ($locale)") {
                model.activity == ActivityState.SPEAKING
            }
            waitUntil("handwriting reminder proposal playback did not finish ($locale)") {
                model.activity == ActivityState.IDLE
            }
            check(conversationIds.distinct().size == 1)
            check(sources == listOf(InputSource.VOICE, InputSource.HANDWRITING))
            check(delivered.size == 1)
            val v1 = delivered.single()
            check(v1.conversationId == conversationIds.first())
            check(v1.ownerUserId == UUID.fromString("f932441f-317c-4769-9155-0dfaf35bda11"))
            check(v1.version == 1 && v1.requiresConfirmation)
            check(v1.reminder.medicineName == expectedMedicine)
            check(v1.reminder.localTime == "20:00")
            check(v1.reminder.recurrence == ReminderRecurrence.DAILY)
            check(model.pendingReminderDraft == v1)

            // English flow also verifies v2 revision + stale v1 rejection.
            if (locale == "en-IN") {
                model.editDraft("Change it to 9 PM")
                model.send()
                waitUntil("updated reminder playback did not finish") { model.activity == ActivityState.IDLE }
                check(delivered.size == 2)
                val v2 = delivered.last()
                check(v2.draftId == v1.draftId && v2.version == 2 && v2.reminder.localTime == "21:00")
                check(
                    model.validateReminderDraftForConfirmation(v1) ==
                        HandoffOutcome.Rejected(DraftRejectionReason.STALE_VERSION),
                )
                check(model.validateReminderDraftForConfirmation(v2) == HandoffOutcome.Accepted(v2))
                check(model.reportReminderSchedulingResult(v2, ReminderSchedulingResult.Failed))
                check(model.pendingReminderDraft == v2)
                val scheduled = model.confirmHealthcareDraft(v2)
                check(scheduled.isScheduled && scheduled.triggerAtMillis != null) {
                    "Room/AlarmManager result: ${scheduled.status}; grant notification and exact alarm permissions"
                }
                val receipt = api.confirmReminder(testToken, v2.draftId, v2.version, v2.conversationId)
                val result = ReminderSchedulingResult.Scheduled(receipt.id)
                check(model.pendingReminderDraft == null && model.reminderSchedulingResult == result)
                check(!model.reportReminderSchedulingResult(v2, result))
                val dao = org.eldercompanion.app.healthcare.HealthcareDatabase.getInstance(context).healthcareDao()
                val saved = checkNotNull(dao.getReminderForOwner(receipt.id, receipt.ownerId))
                check(saved.medicineName == expectedMedicine && saved.reminderTime == "21:00")
                check(dao.getReminderForOwner(receipt.id, UUID.randomUUID().toString()) == null)
            } else {
                model.cancelHealthcareDraft(v1)
                check(model.pendingReminderDraft == null && model.reminderSchedulingResult == ReminderSchedulingResult.Cancelled)
            }
            model.signOut()
            check(model.pendingReminderDraft == null && model.reminderSchedulingResult == null)
        } finally {
            model.cancel()
        }
    }
}
