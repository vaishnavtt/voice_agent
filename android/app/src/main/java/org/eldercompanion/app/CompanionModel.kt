package org.eldercompanion.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.eldercompanion.app.healthcare.ValidatedReminderProposal

internal enum class AppScreen { HOME, CONVERSATION, WRITE, REMINDERS, HELP }
internal data class Message(val user: Boolean, val text: String)

internal class CompanionModel : ViewModel() {
    private val api = Api()
    private var session: AuthSession? = null
    private var conversationId = UUID.randomUUID()
    private var work: Job? = null

    var locale by mutableStateOf("en-IN")
    var reducedMotion by mutableStateOf(false)
    var currentScreen by mutableStateOf(AppScreen.HOME)
    var draft by mutableStateOf("")
    var history by mutableStateOf(emptyList<Message>())
        private set
    var busy by mutableStateOf(false)
        private set
    var signedIn by mutableStateOf(false)
        private set
    var ownerId by mutableStateOf<String?>(null)
        private set
    var pendingProposal by mutableStateOf<ValidatedReminderProposal?>(null)
        private set
    var failure by mutableStateOf<Failure?>(null)
        private set

    fun signIn(email: String, password: String) = start {
        val newSession = api.signIn(email.trim(), password)
        session = newSession
        ownerId = newSession.userId
        conversationId = UUID.randomUUID()
        signedIn = true
    }

    fun send() {
        val activeSession = session ?: return
        val nowSec = System.currentTimeMillis() / 1000L
        if (nowSec >= activeSession.expiresAtEpochSec) {
            clearSession()
            failure = Failure.SESSION
            return
        }
        val text = draft.trim()
        if (text.isEmpty() || text.length > 2000) return
        val language = locale
        start {
            val reply = api.send(activeSession.accessToken, conversationId, text, language)
            history = (history + listOf(Message(true, text), Message(false, reply.replyText))).takeLast(12)
            draft = ""
            if (reply.proposal != null) {
                pendingProposal = reply.proposal
            }
        }
    }

    fun submitHandwriting(text: String) {
        draft = text.take(2000)
        currentScreen = AppScreen.CONVERSATION
        if (signedIn && draft.isNotBlank()) {
            send()
        }
    }

    fun clearPendingProposal() {
        pendingProposal = null
    }

    fun cancel() {
        work?.cancel()
        failure = null
    }

    fun signOut() {
        val activeToken = session?.accessToken
        cancel()
        clearSession()
        if (activeToken != null) {
            viewModelScope.launch { api.signOut(activeToken) }
        }
    }

    private fun clearSession() {
        session = null
        ownerId = null
        signedIn = false
        pendingProposal = null
        conversationId = UUID.randomUUID()
        history = emptyList()
        draft = ""
    }

    private fun start(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        work = viewModelScope.launch {
            try {
                operation()
            } catch (error: ApiFailure) {
                if (error.reason == Failure.SESSION) clearSession()
                failure = error.reason
            } finally {
                busy = false
            }
        }
    }
}
