package org.eldercompanion.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class Message(val user: Boolean, val text: String)

internal class CompanionModel : ViewModel() {
    private val api = Api()
    private var token: String? = null
    private var conversationId = UUID.randomUUID()
    private var work: Job? = null

    var locale by mutableStateOf("en-IN")
    var reducedMotion by mutableStateOf(false)
    var inConversation by mutableStateOf(false)
    var draft by mutableStateOf("")
    var history by mutableStateOf(emptyList<Message>())
        private set
    var busy by mutableStateOf(false)
        private set
    var signedIn by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Failure?>(null)
        private set

    fun signIn(email: String, password: String) = start {
        token = api.signIn(email.trim(), password)
        conversationId = UUID.randomUUID()
        signedIn = true
    }

    fun send() {
        val accessToken = token ?: return
        val text = draft.trim()
        if (text.isEmpty() || text.length > 2000) return
        val language = locale
        start {
            val reply = api.send(accessToken, conversationId, text, language)
            history = (history + listOf(Message(true, text), Message(false, reply))).takeLast(12)
            draft = ""
        }
    }

    fun cancel() {
        work?.cancel()
        failure = null
    }

    fun signOut() {
        cancel()
        clearSession()
    }

    private fun clearSession() {
        token = null
        signedIn = false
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
