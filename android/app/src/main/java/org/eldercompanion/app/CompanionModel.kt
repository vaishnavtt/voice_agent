package org.eldercompanion.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eldercompanion.app.companion.EntranceSession
import org.eldercompanion.app.speech.Microphone
import org.eldercompanion.app.speech.Mouth
import org.eldercompanion.app.speech.Playback
import org.eldercompanion.app.speech.Recorder

internal data class Message(val user: Boolean, val text: String, val locale: String, val source: InputSource? = null)
internal enum class ActivityState { IDLE, SIGNING_IN, LISTENING, TRANSCRIBING, THINKING, SYNTHESIZING, SPEAKING, ERROR }

internal class CompanionModel @JvmOverloads constructor(
    application: Application,
    private val api: CompanionBackend = Api(),
    private val microphone: Recorder = Microphone(),
) : AndroidViewModel(application) {
    val entrance = EntranceSession()
    private val playback = Playback(application)
    private var token: String? = null
    private var conversationId = UUID.randomUUID()
    private var work: Job? = null
    private var recordingStop: AtomicBoolean? = null
    private var retry: (() -> Unit)? = null
    private var draftLocale: String? = null
    private var lastReply by mutableStateOf<Pair<String, String>?>(null)

    var locale by mutableStateOf("en-IN")
    var reducedMotion by mutableStateOf(false)
    var inConversation by mutableStateOf(false)
    var draft by mutableStateOf("")
        private set
    var draftSource by mutableStateOf(InputSource.TYPED)
        private set
    var history by mutableStateOf(emptyList<Message>())
        private set
    var activity by mutableStateOf(ActivityState.IDLE)
        private set
    var signedIn by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Failure?>(null)
        private set
    var elapsedSeconds by mutableIntStateOf(0)
        private set
    var muted by mutableStateOf(false)
        private set
    var paused by mutableStateOf(false)
        private set
    var mouth by mutableStateOf(Mouth.Closed)
        private set

    val busy get() = activity != ActivityState.IDLE && activity != ActivityState.ERROR
    val canRecord get() = signedIn && !busy && draft.isBlank()
    val canReplay get() = signedIn && !busy && !muted && lastReply != null
    val canRetry get() = failure != null && retry != null

    /** Shared request boundary for feature controllers. Keep the bearer inside the request. */
    suspend fun <T> withAuthenticatedSession(request: suspend (String) -> T): T =
        withContext(Dispatchers.Main.immediate) {
            val current = token ?: throw ApiFailure(Failure.SESSION)
            try {
                val value = request(current)
                if (token != current) throw ApiFailure(Failure.SESSION)
                value
            } catch (error: ApiFailure) {
                if (error.reason == Failure.SESSION && token == current) clearSession()
                throw error
            }
        }

    fun signIn(email: String, password: String) = start(ActivityState.SIGNING_IN) {
        token = api.signIn(email.trim(), password)
        conversationId = UUID.randomUUID()
        signedIn = true
    }

    fun editDraft(text: String) {
        if (busy || text.codePointCount(0, text.length) > 2000) return
        draft = text
        if (text.isBlank()) {
            draftSource = InputSource.TYPED
            draftLocale = null
        }
    }

    /** Accepts a recognized candidate into the editable draft. Send still requires a user tap. */
    fun prepareConfirmedInput(text: String, source: InputSource, inputLocale: String): Boolean {
        if (!signedIn || work != null || draft.isNotBlank()) return false
        return prepareDraft(text, source, inputLocale)
    }

    private fun prepareDraft(text: String, source: InputSource, inputLocale: String): Boolean {
        val value = text.trim()
        if (value.isEmpty() || value.codePointCount(0, value.length) > 2000 ||
            inputLocale !in setOf("en-IN", "ml-IN")) return false
        draft = value
        draftSource = source
        draftLocale = inputLocale
        inConversation = true
        return true
    }

    fun send() {
        if (!signedIn) return
        val text = draft.trim()
        if (text.isBlank()) return
        val language = draftLocale ?: locale
        val source = draftSource
        start(ActivityState.THINKING, ::send) {
            val reply = withAuthenticatedSession { api.send(it, conversationId, text, language, source) }
            history = (history + listOf(Message(true, text, language, source), Message(false, reply, language))).takeLast(12)
            clearDraft()
            lastReply = reply to language
            retry = ::replay
            if (!muted) speak(reply, language)
        }
    }

    fun microphoneDenied() {
        if (busy) return
        retry = null
        failure = Failure.MICROPHONE_PERMISSION
        activity = ActivityState.ERROR
    }

    fun record() {
        if (!canRecord || work != null) return
        val stop = AtomicBoolean()
        recordingStop = stop
        elapsedSeconds = 0
        val language = locale
        start(ActivityState.LISTENING) {
            val audio = try {
                microphone.record(stop) { elapsedSeconds = it }
            } catch (error: CancellationException) {
                throw error
            } catch (_: SecurityException) {
                throw ApiFailure(Failure.MICROPHONE_PERMISSION)
            } catch (_: RuntimeException) {
                throw ApiFailure(Failure.RECORDING)
            }
            if (audio.isEmpty()) throw ApiFailure(Failure.NO_SPEECH)
            activity = ActivityState.TRANSCRIBING
            val recognized = withAuthenticatedSession { api.transcribe(it, audio, language) }
            if (!prepareDraft(recognized, InputSource.VOICE, language)) throw ApiFailure(Failure.INVALID)
        }
    }

    fun stopRecording() {
        if (activity == ActivityState.LISTENING) recordingStop?.set(true)
    }

    fun replay() {
        if (!signedIn) return
        val (text, language) = lastReply ?: return
        if (!muted) start(ActivityState.SYNTHESIZING, ::replay) { speak(text, language) }
    }

    private suspend fun speak(text: String, language: String) {
        var remaining = text.trim()
        while (remaining.isNotEmpty() && !muted) {
            val characters = remaining.codePointCount(0, remaining.length)
            val end = remaining.offsetByCodePoints(0, minOf(1000, characters))
            val breakAt = if (end < remaining.length) remaining.lastIndexOf(' ', end - 1) else -1
            val split = if (breakAt > end / 2) breakAt else end
            activity = ActivityState.SYNTHESIZING
            val audio = withAuthenticatedSession { api.synthesize(it, remaining.substring(0, split), language) }
            activity = ActivityState.SPEAKING
            try {
                playback.play(audio, { mouth = it }) {
                    work?.cancel()
                    mouth = Mouth.Closed
                    failure = Failure.PLAYBACK
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: RuntimeException) {
                throw ApiFailure(Failure.PLAYBACK)
            }
            remaining = remaining.substring(split).trimStart()
        }
    }

    fun toggleMute() {
        muted = !muted
        if (muted && activity in setOf(ActivityState.SPEAKING, ActivityState.SYNTHESIZING)) cancel()
    }

    fun togglePause() {
        if (activity != ActivityState.SPEAKING) return
        try {
            playback.pause(!paused)
            paused = !paused
            if (paused) mouth = Mouth.Closed
        } catch (_: RuntimeException) {
            failure = Failure.PLAYBACK
            work?.cancel()
        }
    }

    fun retry() {
        if (failure != null && work == null) retry?.invoke()
    }

    fun cancel() {
        work?.cancel()
        failure = null
        retry = null
        mouth = Mouth.Closed
        paused = false
        activity = ActivityState.IDLE
    }

    fun leaveConversation() {
        cancel()
        inConversation = false
    }

    fun onBackground() {
        entrance.finish()
        if (work != null) cancel()
    }

    fun signOut() {
        cancel()
        clearSession()
    }

    private fun clearDraft() {
        draft = ""
        draftSource = InputSource.TYPED
        draftLocale = null
    }

    private fun clearSession() {
        token = null
        signedIn = false
        conversationId = UUID.randomUUID()
        history = emptyList()
        lastReply = null
        retry = null
        clearDraft()
    }

    private fun start(phase: ActivityState, retryAction: (() -> Unit)? = null, operation: suspend () -> Unit) {
        if (work != null) return
        activity = phase
        failure = null
        retry = retryAction
        work = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                operation()
            } catch (error: ApiFailure) {
                failure = error.reason
            } finally {
                work = null
                recordingStop = null
                mouth = Mouth.Closed
                paused = false
                activity = if (failure == null) ActivityState.IDLE else ActivityState.ERROR
            }
        }
        work?.start()
    }
}
