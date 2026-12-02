package org.eldercompanion.app

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.eldercompanion.app.healthcare.ProposalValidationResult
import org.eldercompanion.app.healthcare.ReminderProposalContract
import org.eldercompanion.app.healthcare.ValidatedReminderProposal
import org.json.JSONException
import org.json.JSONObject

internal enum class Failure { SETUP, SIGN_IN, SESSION, OFFLINE, TIMEOUT, BUSY, INVALID, SERVICE }
internal class ApiFailure(val reason: Failure) : Exception()
internal data class AuthSession(val accessToken: String, val userId: String, val expiresAtEpochSec: Long)
internal data class ConversationReply(val replyText: String, val proposal: ValidatedReminderProposal?)

internal class Api {
    private val client = OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val json = "application/json".toMediaType()

    suspend fun signIn(email: String, password: String): AuthSession {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) {
            throw ApiFailure(Failure.SETUP)
        }
        val data = JSONObject().put("email", email).put("password", password)
        val url = BuildConfig.SUPABASE_URL.trimEnd('/')
        val request = Request.Builder().url("$url/auth/v1/token?grant_type=password")
            .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .post(data.toString().toRequestBody(json)).build()
        val response = execute(request) { status ->
            when (status) {
                400, 401, 403 -> Failure.SIGN_IN
                429 -> Failure.BUSY
                else -> Failure.SERVICE
            }
        }
        val token = response.optString("access_token").ifBlank { throw ApiFailure(Failure.SERVICE) }
        val userId = response.optJSONObject("user")?.optString("id").orEmpty()
            .ifBlank { throw ApiFailure(Failure.SERVICE) }
        val nowSec = System.currentTimeMillis() / 1000L
        val expiresAt = response.optLong("expires_at", 0L).takeIf { it > 0L }
            ?: (nowSec + response.optLong("expires_in", 3600L))
        return AuthSession(token, userId, expiresAt)
    }

    suspend fun signOut(token: String) {
        if (BuildConfig.SUPABASE_URL.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) return
        val url = BuildConfig.SUPABASE_URL.trimEnd('/')
        val request = Request.Builder().url("$url/auth/v1/logout")
            .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .header("Authorization", "Bearer $token")
            .post("{}".toRequestBody(json)).build()
        runCatching { execute(request) { Failure.SERVICE } }
    }

    suspend fun send(token: String, id: UUID, text: String, locale: String): ConversationReply {
        val url = BuildConfig.API_BASE_URL.trimEnd('/')
        if (url.isBlank()) throw ApiFailure(Failure.SETUP)
        val data = JSONObject().put("text", text).put("locale", locale).put("source", "typed")
        val request = Request.Builder().url("$url/v1/conversations/$id/messages")
            .header("Authorization", "Bearer $token")
            .post(data.toString().toRequestBody(json)).build()
        val response = execute(request) { status ->
            when (status) {
                401 -> Failure.SESSION
                409, 429 -> Failure.BUSY
                413, 415, 422 -> Failure.INVALID
                504 -> Failure.TIMEOUT
                else -> Failure.SERVICE
            }
        }
        val reply = response.opt("reply_text") as? String
        if (response.optString("conversation_id") != id.toString() ||
            response.optString("locale") != locale || !response.has("action") ||
            reply.isNullOrBlank() || reply.length > 6000
        ) throw ApiFailure(Failure.SERVICE)
        val proposal = if (response.isNull("action")) {
            null
        } else {
            val actionJson = response.optJSONObject("action") ?: throw ApiFailure(Failure.SERVICE)
            when (val parsed = ReminderProposalContract.parseAndValidate(actionJson)) {
                is ProposalValidationResult.Valid -> parsed.proposal
                is ProposalValidationResult.Invalid -> null
            }
        }
        return ConversationReply(reply, proposal)
    }

    private suspend fun execute(request: Request, onError: (Int) -> Failure): JSONObject =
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
                            if (!it.isSuccessful) throw ApiFailure(onError(it.code))
                            val body = it.body ?: throw ApiFailure(Failure.SERVICE)
                            val source = body.source()
                            if (source.request(65_537)) throw ApiFailure(Failure.SERVICE)
                            continuation.resume(JSONObject(source.readUtf8()))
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
