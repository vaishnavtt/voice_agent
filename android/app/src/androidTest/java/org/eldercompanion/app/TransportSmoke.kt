package org.eldercompanion.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.util.UUID
import kotlinx.coroutines.runBlocking

/** Debug-only test APK probe for the host loopback server. */
class TransportSmoke : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        if (BuildConfig.API_BASE_URL != "http://localhost:8000") {
            result.putString("stream", "Smoke requires the default localhost API.\n")
            finish(Activity.RESULT_CANCELED, result)
            return
        }
        val failure = runBlocking {
            try {
                Api().send("rejected-smoke-token", UUID.randomUUID(), "Synthetic test", "en-IN")
                null
            } catch (error: ApiFailure) {
                error.reason
            }
        }
        val passed = failure == Failure.SESSION
        result.putString("stream", if (passed) "PASS: Android reached FastAPI and invalid access was rejected.\n"
            else "FAIL: Expected an authentication rejection, got $failure.\n")
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }
}
