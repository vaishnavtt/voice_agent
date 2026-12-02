package org.eldercompanion.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking

/** Debug-only test APK probe for the host loopback server. */
class TransportSmoke : Instrumentation() {
    private var mode: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        mode = arguments?.getString("mode")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        if (mode == "arrival") {
            val check = runCatching { captureArrival(this) }
            result.putString("stream", check.fold(
                onSuccess = { "PASS: $it\n" },
                onFailure = { "FAIL: ${it.javaClass.simpleName}: ${it.message}\n" },
            ))
            finish(if (check.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
            return
        }
        if (mode == "portrait") {
            val check = runCatching { capturePortrait() }
            result.putString("stream", if (check.isSuccess) "PASS: Captured the companion view.\n"
                else "FAIL: ${check.exceptionOrNull()?.message}\n")
            finish(if (check.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
            return
        }
        if (BuildConfig.API_BASE_URL != "http://localhost:8000") {
            result.putString("stream", "Smoke requires the default localhost API.\n")
            finish(Activity.RESULT_CANCELED, result)
            return
        }
        if (mode == "companion") {
            val check = runCatching { runBlocking { verifyCompanion(targetContext) } }
            result.putString("stream", check.fold(
                onSuccess = { "PASS: $it\n" },
                onFailure = { "FAIL: ${it.javaClass.simpleName}: ${it.message}\n" },
            ))
            finish(if (check.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
            return
        }
        val failure = runBlocking {
            try {
                Api().send("rejected-smoke-token", UUID.randomUUID(), "Synthetic test", "en-IN", InputSource.TYPED)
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

    private fun capturePortrait() {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        waitForIdleSync()
        lateinit var bitmap: Bitmap
        runOnMainSync {
            val view = activity.window.decorView
            check(view.width > 0 && view.height > 0)
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
        }
        try {
            File(targetContext.cacheDir, "companion-portrait-test.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
            runOnMainSync { activity.finish() }
        }
    }
}
