package org.eldercompanion.app

import org.eldercompanion.app.companion.ConversationReply
import org.eldercompanion.app.companion.ReminderProposalAction
import org.eldercompanion.app.companion.ReminderProposalValidator
import org.eldercompanion.app.speech.SpeechAudio
import org.eldercompanion.app.speech.VisemeCue
import org.eldercompanion.app.speech.WaveAudio
import org.eldercompanion.app.speech.WordCue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.UUID
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

internal enum class Failure {
    SETUP, SIGN_IN, SESSION, OFFLINE, TIMEOUT, BUSY, INVALID, SERVICE,
    MICROPHONE_PERMISSION, RECORDING, NO_SPEECH, PLAYBACK, SPEECH,
}
internal enum class InputSource(val wireValue: String) { TYPED("typed"), VOICE("voice"), HANDWRITING("handwriting") }
internal class ApiFailure(val reason: Failure) : Exception()

internal data class ConfirmedReminderReceipt(
    val id: String, val ownerId: String, val date: String, val enabled: Boolean,
    val confirmedAtMillis: Long, val version: Int, val medicineName: String,
    val time: java.time.LocalTime, val timezone: String, val recurrence: String, val instructions: String?,
)

internal interface CompanionBackend {
    suspend fun signIn(email: String, password: String): String
    suspend fun signOut(token: String) = Unit
    suspend fun send(token: String, id: UUID, text: String, locale: String, source: InputSource): ConversationReply
    suspend fun transcribe(token: String, wav: ByteArray, locale: String): String
    suspend fun synthesize(token: String, text: String, locale: String): SpeechAudio
    suspend fun confirmReminder(token: String, draftId: UUID, version: Int, conversation: UUID): ConfirmedReminderReceipt =
        throw ApiFailure(Failure.SERVICE)
    suspend fun cancelReminderDraft(token: String, draftId: UUID, version: Int, conversation: UUID) {
        throw ApiFailure(Failure.SERVICE)
    }
}

internal class Api : CompanionBackend {
    private val client = OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val json = "application/json".toMediaType()

    override suspend fun confirmReminder(
        token: String, draftId: UUID, version: Int, conversation: UUID,
    ): ConfirmedReminderReceipt {
        val body = JSONObject().put("version", version).put("confirmed", true)
            .put("conversation_id", conversation.toString())
        val request = backend(token, "/v1/action-drafts/$draftId/confirm")
            .post(body.toString().toRequestBody(json)).build()
        val response = execute(request, onError = ::reminderFailure)
        return try {
            check(response.getString("status") in setOf("confirmed", "already_confirmed"))
            val record = response.getJSONObject("reminder")
            ConfirmedReminderReceipt(
                UUID.fromString(record.getString("id")).toString(),
                UUID.fromString(record.getString("owner_id")).toString(),
                java.time.LocalDate.parse(record.getString("date")).toString(),
                record.getBoolean("enabled"),
                java.time.OffsetDateTime.parse(record.getString("confirmed_at")).toInstant().toEpochMilli(),
                record.getInt("version"),
                record.getString("medicine_name"),
                java.time.LocalTime.parse(record.getString("time")),
                record.getString("timezone"),
                record.getString("recurrence"),
                record.opt("instructions") as? String,
            )
        } catch (_: Exception) {
            throw ApiFailure(Failure.SERVICE)
        }
    }

    override suspend fun cancelReminderDraft(token: String, draftId: UUID, version: Int, conversation: UUID) {
        val body = JSONObject().put("version", version).put("conversation_id", conversation.toString())
        val request = backend(token, "/v1/action-drafts/$draftId/cancel")
            .post(body.toString().toRequestBody(json)).build()
        if (execute(request, onError = ::reminderFailure).optString("status") != "cancelled") {
            throw ApiFailure(Failure.SERVICE)
        }
    }

    override suspend fun signIn(email: String, password: String): String {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) {
            throw ApiFailure(Failure.SETUP)
        }
        val data = JSONObject().put("email", email).put("password", password)
        val url = BuildConfig.SUPABASE_URL.trimEnd('/')
        val request = Request.Builder().url("$url/auth/v1/token?grant_type=password")
            .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .post(data.toString().toRequestBody(json)).build()
        val response = execute(request) { status, _ ->
            when (status) {
                400, 401, 403 -> Failure.SIGN_IN
                429 -> Failure.BUSY
                else -> Failure.SERVICE
            }
        }
        return response.optString("access_token").ifBlank { throw ApiFailure(Failure.SERVICE) }
    }

    override suspend fun signOut(token: String) {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) return
        val url = BuildConfig.SUPABASE_URL.trimEnd('/')
        val request = Request.Builder().url("$url/auth/v1/logout?scope=local")
            .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null)).build()
        runCatching { execute(request) { _, _ -> Failure.SESSION } }
    }

    override suspend fun send(token: String, id: UUID, text: String, locale: String,
                              source: InputSource): ConversationReply {
        val data = JSONObject().put("text", text).put("locale", locale).put("source", source.wireValue)
        val request = backend(token, "/v1/conversations/$id/messages")
            .post(data.toString().toRequestBody(json)).build()
        val response = execute(request, onError = ::backendFailure)
        return decodeConversationReply(response, id, locale)
    }

    internal fun decodeConversationReply(
        response: JSONObject, expectedConversationId: UUID, expectedLocale: String,
    ): ConversationReply {
        val reply = response.opt("reply_text") as? String
        if (response.optString("conversation_id") != expectedConversationId.toString() ||
            response.optString("locale") != expectedLocale || !response.has("action") ||
            reply.isNullOrBlank() || reply.length > 6000
        ) throw ApiFailure(Failure.SERVICE)
        if (response.isNull("action")) return ConversationReply(replyText = reply, action = null)
        val actionJson = response.optJSONObject("action") ?: throw ApiFailure(Failure.SERVICE)
        val action = decodeReminderAction(actionJson) ?: throw ApiFailure(Failure.SERVICE)
        return ConversationReply(replyText = reply, action = action)
    }

    private fun decodeReminderAction(actionJson: JSONObject): ReminderProposalAction? {
        val type = actionJson.opt("type") as? String ?: return null
        val draftIdRaw = actionJson.opt("draft_id") as? String ?: return null
        val version = exactInt(actionJson.opt("version")) ?: return null
        val requiresConfirmation = actionJson.opt("requires_confirmation") as? Boolean ?: return null
        val expiresAtRaw = actionJson.opt("expires_at") as? String ?: return null
        val reminderJson = actionJson.optJSONObject("reminder") ?: return null
        val medicineName = reminderJson.opt("medicine_name") as? String ?: return null
        val localTime = reminderJson.opt("local_time") as? String ?: return null
        val timezone = reminderJson.opt("timezone") as? String ?: return null
        val recurrence = reminderJson.opt("recurrence") as? String ?: return null
        val scheduledDate = reminderJson.optNullableStringOrInvalid("scheduled_date") ?: return null
        val instruction = reminderJson.optNullableStringOrInvalid("instruction") ?: return null
        return ReminderProposalValidator.parseAndValidate(
            type = type,
            draftIdRaw = draftIdRaw,
            version = version,
            requiresConfirmation = requiresConfirmation,
            expiresAtRaw = expiresAtRaw,
            medicineNameRaw = medicineName,
            localTimeRaw = localTime,
            timezoneRaw = timezone,
            recurrenceRaw = recurrence,
            scheduledDateRaw = scheduledDate.value,
            instructionRaw = instruction.value,
        )
    }

    private fun exactInt(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
        else -> null
    }

    private class OptionalField(val value: String?)

    private fun JSONObject.optNullableStringOrInvalid(key: String): OptionalField? {
        if (!has(key) || isNull(key)) return OptionalField(null)
        val text = opt(key) as? String ?: return null
        return OptionalField(text)
    }

    override suspend fun transcribe(token: String, wav: ByteArray, locale: String): String {
        val request = backend(token, "/v1/speech/transcriptions?locale=$locale")
            .post(wav.toRequestBody("audio/wav".toMediaType())).build()
        val response = execute(request, onError = ::speechFailure)
        val text = response.opt("text") as? String
        if (response.optString("locale") != locale || text.isNullOrBlank() ||
            text.codePointCount(0, text.length) > 2000) throw ApiFailure(Failure.INVALID)
        return text
    }

    override suspend fun synthesize(token: String, text: String, locale: String): SpeechAudio {
        val body = JSONObject().put("text", text).put("locale", locale)
        val request = backend(token, "/v1/speech/synthesis")
            .post(body.toString().toRequestBody(json)).build()
        val response = execute(request, limit = 5_000_000, onError = ::speechFailure)
        return withContext(Dispatchers.Default) { decodeSpeech(response, locale) }
    }

    private fun decodeSpeech(response: JSONObject, locale: String): SpeechAudio {
        if (response.optString("locale") != locale || response.optString("content_type") != "audio/wav") {
            throw ApiFailure(Failure.SPEECH)
        }
        val pcm = try {
            WaveAudio.decode(Base64.getDecoder().decode(response.optString("audio_base64")))
        } catch (_: IllegalArgumentException) {
            throw ApiFailure(Failure.SPEECH)
        }
        val visemes = response.optJSONArray("visemes")
        val words = response.optJSONArray("word_timings")
        return SpeechAudio(pcm, buildList {
            for (i in 0 until (visemes?.length() ?: 0).coerceAtMost(8000)) {
                val cue = visemes?.optJSONObject(i) ?: continue
                val offset = cue.optLong("offset_ms", -1)
                val id = cue.optInt("viseme_id", -1)
                if (offset >= 0 && id in 0..21) add(VisemeCue(offset, id))
            }
        }, buildList {
            for (i in 0 until (words?.length() ?: 0).coerceAtMost(1000)) {
                val cue = words?.optJSONObject(i) ?: continue
                val offset = cue.optLong("offset_ms", -1)
                val duration = cue.optLong("duration_ms", -1)
                if (offset >= 0 && duration >= 0) add(WordCue(offset, duration))
            }
        })
    }

    private fun backend(token: String, path: String): Request.Builder {
        val url = BuildConfig.API_BASE_URL.trimEnd('/')
        if (url.isBlank()) throw ApiFailure(Failure.SETUP)
        return Request.Builder().url(url + path).header("Authorization", "Bearer $token")
    }

    private fun backendFailure(status: Int, code: String?): Failure = when {
        code == "NO_SPEECH" -> Failure.NO_SPEECH
        status == 401 -> Failure.SESSION
        status in listOf(409, 429) -> Failure.BUSY
        status in listOf(413, 415, 422) -> Failure.INVALID
        status in listOf(408, 504) -> Failure.TIMEOUT
        else -> Failure.SERVICE
    }

    private fun speechFailure(status: Int, code: String?): Failure =
        backendFailure(status, code).let { if (it == Failure.SERVICE) Failure.SPEECH else it }

    private fun reminderFailure(status: Int, code: String?): Failure =
        if (code in setOf("STALE_DRAFT", "DRAFT_EXPIRED", "NOT_FOUND")) Failure.INVALID
        else backendFailure(status, code)

    private suspend fun execute(request: Request, limit: Long = 65_536,
                                onError: (Int, String?) -> Failure): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val reason = when (e) {
                        is InterruptedIOException -> Failure.TIMEOUT
                        is UnknownHostException, is NoRouteToHostException, is ConnectException -> Failure.OFFLINE
                        else -> Failure.SERVICE
                    }
                    continuation.resumeWithException(ApiFailure(reason))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val body = it.body ?: throw ApiFailure(Failure.SERVICE)
                            val source = body.source()
                            if (!it.isSuccessful) {
                                val code = if (!source.request(8193)) {
                                    runCatching { JSONObject(source.readUtf8()).optJSONObject("error")?.optString("code") }.getOrNull()
                                } else null
                                throw ApiFailure(onError(it.code, code))
                            }
                            if (source.request(limit + 1)) throw ApiFailure(Failure.SERVICE)
                            val raw = source.readUtf8()
                            continuation.resume(if (it.code == 204 && raw.isBlank()) JSONObject() else JSONObject(raw))
                        }
                    } catch (e: ApiFailure) {
                        continuation.resumeWithException(e)
                    } catch (_: JSONException) {
                        continuation.resumeWithException(ApiFailure(Failure.SERVICE))
                    } catch (_: InterruptedIOException) {
                        continuation.resumeWithException(ApiFailure(Failure.TIMEOUT))
                    } catch (_: IOException) {
                        continuation.resumeWithException(ApiFailure(Failure.SERVICE))
                    }
                }
            })
        }
}
